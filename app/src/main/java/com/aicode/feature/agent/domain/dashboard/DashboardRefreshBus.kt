package com.aicode.feature.agent.domain.dashboard

import com.aicode.feature.agent.domain.provider.model.DashboardContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/** 一次面板自动刷新：时机与当时的会话上下文。 */
data class DashboardRefreshEvent(
    val reason: DashboardRefreshReason,
    val context: DashboardContext
)

/**
 * 面板自动刷新时机的进程内广播：聊天页里的面板 ViewModel 发出，工具栏卡片弹层等其他订阅者
 * 跟随重拉。聊天页与根布局拿到的 ViewModel 实例可能不同，所以经单例总线而非实例流传递。
 */
@Singleton
class DashboardRefreshBus @Inject constructor() {
    private val _events = MutableSharedFlow<DashboardRefreshEvent>(extraBufferCapacity = 32)
    val events: SharedFlow<DashboardRefreshEvent> = _events.asSharedFlow()

    fun publish(event: DashboardRefreshEvent) {
        _events.tryEmit(event)
    }
}
