package com.aicode.feature.agent.presentation.dashboard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aicode.core.util.FileLogger
import com.aicode.feature.agent.domain.dashboard.DashboardDefinition
import com.aicode.feature.agent.domain.dashboard.DashboardRefreshBus
import com.aicode.feature.agent.domain.dashboard.DashboardRefreshEvent
import com.aicode.feature.agent.domain.dashboard.DashboardRefreshReason
import com.aicode.feature.agent.domain.dashboard.DashboardSource
import com.aicode.feature.agent.domain.model.CallSummary
import com.aicode.feature.agent.domain.provider.model.DashboardContext
import com.aicode.feature.agent.domain.provider.model.ProviderDashboardState
import com.aicode.feature.agent.domain.repository.LlmCallRecordRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 输入框上方同时展示的插件面板上限：再多会挤占聊天区域，多余的仍可在插件停用其他面板后出现。 */
const val MAX_VISIBLE_PLUGIN_DASHBOARDS = 4

/** 一个插件面板的渲染快照。 */
data class PluginDashboardItem(
    val definition: DashboardDefinition,
    val state: ProviderDashboardState,
    val busy: Boolean
)

/**
 * 插件自定义面板的状态持有者：按面板 key 维护卡片状态，刷新与提交都经 [DashboardSource]。
 * 刷新时机由 ChatPluginDashboardEffects 在会话就绪 / LLM 返回 / 一轮结束等节点触发，这里只按 refreshOn 过滤。
 * 同时提供当前会话的模型调用聚合（[sessionSummary]），供应商脚本面板与插件面板共用它拼装上下文。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class ChatPluginDashboardsViewModel @Inject constructor(
    private val source: DashboardSource,
    callRecords: LlmCallRecordRepository,
    private val refreshBus: DashboardRefreshBus
) : ViewModel() {

    /** 面板自动刷新事件（含当时的会话上下文），供工具栏卡片弹层跟随重拉。 */
    val refreshEvents: SharedFlow<DashboardRefreshEvent> get() = refreshBus.events

    private val _states = MutableStateFlow<Map<String, ProviderDashboardState>>(emptyMap())
    private val _busy = MutableStateFlow<Set<String>>(emptySet())
    /** 曾经渲染出卡片、因此允许占位的面板；返回 null 隐藏后移出，再渲染出卡片时重新加入。 */
    private val revealed = mutableSetOf<String>()
    private var latestContext: DashboardContext = DashboardContext()
    private val sessionQuery = MutableStateFlow<String?>(null)

    /** 当前会话的模型调用聚合；未进入会话或该会话尚无记录时为 null。 */
    val sessionSummary: StateFlow<CallSummary?> = sessionQuery
        .flatMapLatest { id -> if (id.isNullOrBlank()) flowOf(null) else callRecords.getSessionSummary(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val definitions: StateFlow<List<DashboardDefinition>> = source.definitions
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val items: StateFlow<List<PluginDashboardItem>> = combine(definitions, _states, _busy) { defs, states, busy ->
        defs.map { def ->
            PluginDashboardItem(def, states[def.key] ?: ProviderDashboardState.Idle, def.key in busy)
        }
            // 面板默认不占位：首次渲染出卡片才显示，之后刷新中的加载 / 错误态保留位置，返回 null 隐藏后让位。
            .filter { it.definition.key in revealed }
            .take(MAX_VISIBLE_PLUGIN_DASHBOARDS)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        viewModelScope.launch {
            definitions.collect { defs ->
                val keys = defs.map { it.key }.toSet()
                _states.update { it.filterKeys { key -> key in keys } }
                _busy.update { it intersect keys }
                revealed.retainAll(keys)
            }
        }
    }

    /** 面板内按钮与手动刷新拿不到 ChatPanelState，由 Effects 每次组合回填最新上下文。 */
    fun updateContext(context: DashboardContext) {
        latestContext = context
    }

    /** 切换会话时切换聚合查询；传 null 清空。 */
    fun bindSession(sessionId: String?) {
        sessionQuery.value = sessionId
    }

    /** 按时机刷新面板；[only] 非空时只刷新该面板（手动 / 按钮触发）。 */
    fun refresh(reason: DashboardRefreshReason, context: DashboardContext = latestContext, only: String? = null) {
        latestContext = context
        if (only == null) refreshBus.publish(DashboardRefreshEvent(reason, context))
        definitions.value
            .filter { only == null || it.key == only }
            .filter { it.refreshesOn(reason) }
            .forEach { render(it, context, reason) }
    }

    fun submit(key: String, actionId: String, formValues: Map<String, Any>) {
        val definition = definitions.value.firstOrNull { it.key == key } ?: return
        if (key in _busy.value) return
        _busy.update { it + key }
        viewModelScope.launch {
            val next = try {
                source.action(definition, actionId, formValues, latestContext.copy(refreshReason = "button"))
                    ?.let { ProviderDashboardState.Success(it) } ?: ProviderDashboardState.Hidden
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                FileLogger.w(TAG, "插件面板提交失败 key=$key action=$actionId", e)
                ProviderDashboardState.Error(e.message ?: ACTION_FAILED)
            }
            _busy.update { it - key }
            applyState(key, next)
        }
    }

    private fun render(definition: DashboardDefinition, context: DashboardContext, reason: DashboardRefreshReason) {
        if (_states.value[definition.key] is ProviderDashboardState.Loading) return
        _states.update { it + (definition.key to ProviderDashboardState.Loading) }
        viewModelScope.launch {
            val next = try {
                source.render(definition, context.copy(refreshReason = reason.id))
                    ?.let { ProviderDashboardState.Success(it) } ?: ProviderDashboardState.Hidden
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                FileLogger.w(TAG, "插件面板渲染失败 key=${definition.key} reason=${reason.id}", e)
                ProviderDashboardState.Error(e.message ?: RENDER_FAILED)
            }
            applyState(definition.key, next)
        }
    }

    /** 成功渲染出卡片的面板进入占位名单，隐藏的移出；加载与错误态不改变名单。 */
    private fun applyState(key: String, state: ProviderDashboardState) {
        when (state) {
            is ProviderDashboardState.Success -> revealed += key
            ProviderDashboardState.Hidden -> revealed -= key
            else -> Unit
        }
        _states.update { it + (key to state) }
    }

    private companion object {
        const val TAG = "PluginDashboard"
        const val RENDER_FAILED = "DASHBOARD_RENDER_FAILED"
        const val ACTION_FAILED = "DASHBOARD_ACTION_FAILED"
    }
}
