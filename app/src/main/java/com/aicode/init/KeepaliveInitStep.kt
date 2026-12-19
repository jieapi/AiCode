package com.aicode.init

import com.aicode.AIEditorApp
import com.aicode.core.util.FileLogger
import com.aicode.feature.terminal.service.KeepaliveWorker
import com.aicode.feature.terminal.service.TerminalKeepaliveService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** 启动保活开关监听、网络恢复重连与 SSH 连接期间的保活会话同步。 */
class KeepaliveInitStep(private val appScope: CoroutineScope) : AppInitStep {
    override fun execute(app: AIEditorApp) {
        // 连接与同步的「跟随当前工作区」由 RemoteRepository 内部监听工作区变化自动执行（启动注入即就绪）：
        // 工作区就绪/切换时，自动断开非当前工作区的挂载，连接当前工作区里勾了「应用启动时自动连接」的挂载。
        // 后台保活常驻通知的唯一反应器：监听开关，启停 TerminalKeepaliveService 的常驻模式。
        // 既覆盖设置页实时切换，也覆盖冷启动恢复。仅在「由开变关」时发 disable，
        // 避免为关闭而凭空拉起从未开过的 Service。
        appScope.launch {
            var last: Boolean? = null
            app.keepaliveSettings.enabledFlow.distinctUntilChanged().collect { enabled ->
                if (enabled) {
                    TerminalKeepaliveService.enablePersistent(app)
                    // WorkManager 兜底：周期检查服务存活，被杀后自动拉起。
                    KeepaliveWorker.schedule(app)
                } else if (last == true) {
                    TerminalKeepaliveService.disablePersistent(app)
                    KeepaliveWorker.cancel(app)
                }
                last = enabled
            }
        }
        // 网络恢复或切换链路时立即重连 SSH，不等 supervisor 轮询（并带动远端工作区刷新）。
        // 网络切换的瞬间先中断旧网络上的在途建连；SharedFlow 事件只负责随后重连。
        app.networkConnectivityObserver.onNetworkChanged = {
            app.remoteSshConnection.cancelInFlightConnect()
        }
        appScope.launch {
            // 用 collectLatest：网络再次变化时立即取消上一次重连块，先中断卡在旧网络上的建连。
            app.networkConnectivityObserver.recovered.collectLatest {
                app.remoteSshConnection.cancelInFlightConnect()
                runCatching { app.remoteSshConnection.tryReconnectIfDisconnected() }
                    .onFailure { error ->
                        if (error !is CancellationException) {
                            FileLogger.w(AIEditorApp.TAG, "网络恢复后重连 SSH 失败", error)
                        }
                    }
            }
        }
        // 远程 SSH 连接期间维持前台服务：否则远程模式下的空闲会话切后台会被冻结、连接被切断。
        // 用会话计数（而非用户常驻开关）表达，连接断开即释放，不影响用户对保活开关的选择。
        appScope.launch {
            app.remoteSshConnection.connectionState.collect {
                app.syncSshKeepalive()
            }
        }
    }
}
