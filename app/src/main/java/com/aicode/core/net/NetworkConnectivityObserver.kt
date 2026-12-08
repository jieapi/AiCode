package com.aicode.core.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.aicode.core.util.FileLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 全局默认网络的可用性监听。
 *
 * 网络恢复或切换到另一条链路（Wi-Fi ⇄ 移动网络）时推送 [recovered]，供 SSH、同步与 Agent 即时重连——
 * 此前项目没有任何网络状态监听，断线恢复只能等各处轮询，后台状态下窗口可达数十秒。
 * 切换网络同样需要重连：旧 TCP 通道的 NAT 映射已失效，继续使用只会表现为「连不上」。
 */
@Singleton
class NetworkConnectivityObserver @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    private val connectivityManager by lazy {
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    }

    private val _isOnline = MutableStateFlow(currentlyOnline()).also { NetworkStatus.update(it.value) }
    /** 当前默认网络是否具备互联网能力。 */
    val isOnline: StateFlow<Boolean> = _isOnline.asStateFlow()

    private val _recovered = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    /** 网络可用性发生变化（恢复 / 切换链路）时发射，消费方据此立即重建连接。 */
    val recovered: SharedFlow<Unit> = _recovered.asSharedFlow()

    /** 网络切换时的同步回调；用于先中断在途连接，再走 [recovered] 重建，避免事件缓冲错过取消时机。 */
    @Volatile
    var onNetworkChanged: (() -> Unit)? = null

    /** 上一次已知的默认网络，用于区分「同一网络重复回调」与「真的换网/恢复」。 */
    private var lastNetwork: Network? = connectivityManager.activeNetwork

    init {
        runCatching {
            connectivityManager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val changed = network != lastNetwork
                    lastNetwork = network
                    _isOnline.value = true
                    NetworkStatus.update(true)
                    if (changed) {
                        runCatching { onNetworkChanged?.invoke() }
                        val emitted = _recovered.tryEmit(Unit)
                        FileLogger.i(TAG, "默认网络可用，触发重连（event=$emitted）")
                    }
                }

                override fun onLost(network: Network) {
                    if (lastNetwork == network) lastNetwork = null
                    _isOnline.value = currentlyOnline()
                    NetworkStatus.update(_isOnline.value)
                    FileLogger.w(TAG, "默认网络断开，isOnline=${_isOnline.value}")
                }
            })
        }.onFailure { FileLogger.e(TAG, "注册网络回调失败", it) }
    }

    private fun currentlyOnline(): Boolean {
        val caps = connectivityManager.getNetworkCapabilities(connectivityManager.activeNetwork)
        return caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }

    private companion object {
        const val TAG = "NetworkConnectivity"
    }
}
