package com.aicode.feature.agent.presentation.run

import android.content.Context
import android.os.PowerManager
import com.aicode.core.util.FileLogger
import com.aicode.feature.terminal.service.TerminalKeepaliveService
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 运行期保活：有会话在执行时持有 CPU 唤醒锁，并以会话计数登记到终端常驻服务使其转为前台；
 * 全部会话结束后撤销登记，服务再按用户的常驻开关与剩余会话决定是否撤下通知。
 * 不借用用户的常驻开关表达运行期保活，避免 agent 运行中用户切换开关把运行期前台一并撤掉。
 */
@Singleton
class RunKeepalive @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val wakeLock by lazy {
        (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AiCode:AgentWorkflow")
            .apply { setReferenceCounted(false) }
    }

    private val holdLock = Any()

    /** 是否已向终端常驻服务登记本组件的会话。acquire 每轮 run 都会调用，登记必须幂等。 */
    private var sessionHeld = false

    private var wakeLockRenewJob: Job? = null

    fun acquire(hasActiveSessions: () -> Boolean) {
        synchronized(holdLock) {
            // 服务未运行说明上次登记被后台启动限制拒绝或在进程重启后丢失，重发即可补上。
            if (!sessionHeld || !TerminalKeepaliveService.isRunning(context)) {
                sessionHeld = true
                TerminalKeepaliveService.startSession(context, SESSION_KEY)
            }
        }
        if (!wakeLock.isHeld) {
            runCatching { wakeLock.acquire(KEEPALIVE_TIMEOUT_MS) }
                .onFailure { FileLogger.e(TAG, "acquire wakeLock failed", it) }
        }
        startWakeLockRenewal(hasActiveSessions)
    }

    fun release() {
        wakeLockRenewJob?.cancel()
        wakeLockRenewJob = null
        if (wakeLock.isHeld) {
            runCatching { wakeLock.release() }
                .onFailure { FileLogger.e(TAG, "release wakeLock failed", it) }
        }
        synchronized(holdLock) {
            if (sessionHeld) {
                sessionHeld = false
                TerminalKeepaliveService.stopSession(context, SESSION_KEY)
            }
        }
    }

    private fun startWakeLockRenewal(hasActiveSessions: () -> Boolean) {
        if (wakeLockRenewJob?.isActive == true) return
        wakeLockRenewJob = scope.launch {
            while (isActive) {
                delay(KEEPALIVE_TIMEOUT_MS - WAKE_LOCK_RENEW_MARGIN_MS)
                if (!hasActiveSessions()) break
                runCatching { wakeLock.acquire(KEEPALIVE_TIMEOUT_MS) }
                    .onFailure { FileLogger.e(TAG, "renew wakeLock failed", it) }
            }
        }
    }

    private companion object {
        // 日志标签沿用拆分前的名字，既有日志过滤仍能命中。
        const val TAG = "AgentRunManager"
        const val KEEPALIVE_TIMEOUT_MS = 60 * 60 * 1000L
        const val WAKE_LOCK_RENEW_MARGIN_MS = 10 * 60 * 1000L
        /** agent 运行期在保活服务里的会话 key，所有运行中的会话共用。 */
        const val SESSION_KEY = "agent"
    }
}
