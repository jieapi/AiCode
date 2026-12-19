package com.aicode.feature.agent.presentation.component

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.mutableStateMapOf

/**
 * 聊天列表的进程内 UI 状态：工具卡片、整轮折叠与思考卡片的展开覆盖，以及思考耗时。
 *
 * 放在 ViewModel 生命周期内而不是组合里：窄窗下打开设置 / 终端 / Git / 编辑器都是全屏路由，
 * 聊天页整棵组合被 dispose，`remember` 的 map 会一起丢——展开过的工具一离开视线就缩回默认态。
 * 这里按 App 进程的内存保留，会话间互不影响（key 取消息 id，全局唯一），不落盘。
 */
internal class ChatExpansionState {
    /** 工具调用（分组头与单条工具卡片）的手动展开态：key = 分组 key 或单条消息 id。 */
    val toolExpansionOverrides = mutableStateMapOf<String, Boolean>()

    /** 整轮任务折叠（外层「执行中 / 已完成」头）的手动展开态：key = `turn:<轮首消息 id>`。 */
    val turnExpansionOverrides = mutableStateMapOf<String, Boolean>()

    /** 思考过程展开态的手动选择：key = 助手消息 id。 */
    val reasoningExpansionOverrides = mutableStateMapOf<String, Boolean>()

    /** 思考过程耗时（毫秒）：key = 助手消息 id，供落库后的卡片展示。 */
    val reasoningDurations = mutableStateMapOf<String, Long>()

    /** 会话 id → 轮首消息 id → 整轮 key；只缓存最近几个会话。 */
    val turnMessageKeys: MutableMap<String, MutableMap<String, String>> =
        object : LinkedHashMap<String, MutableMap<String, String>>(16, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, MutableMap<String, String>>?
            ): Boolean = size > MAX_CACHED_TURN_KEY_SESSIONS
        }

    /** 思考卡片内部滚动位置：key = 助手消息 id；只保留最近若干条。 */
    val reasoningScrollStates: MutableMap<String, LazyListState> =
        object : LinkedHashMap<String, LazyListState>(32, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, LazyListState>?
            ): Boolean = size > MAX_REASONING_SCROLL_STATES
        }

    /** 记录一次工具卡片的手动展开/收起（取值由调用方按当前可见态取反后传入）。 */
    fun setToolExpanded(key: String, expanded: Boolean) {
        toolExpansionOverrides[key] = expanded
    }

    /** 记录一次整轮折叠的手动展开/收起。 */
    fun setTurnExpanded(key: String, expanded: Boolean) {
        turnExpansionOverrides[key] = expanded
    }

    /** 记录一次思考卡片的展开/收起。 */
    fun setReasoningExpanded(messageId: String, expanded: Boolean) {
        reasoningExpansionOverrides[messageId] = expanded
    }

    private companion object {
        const val MAX_CACHED_TURN_KEY_SESSIONS = 8
        const val MAX_REASONING_SCROLL_STATES = 24
    }
}
