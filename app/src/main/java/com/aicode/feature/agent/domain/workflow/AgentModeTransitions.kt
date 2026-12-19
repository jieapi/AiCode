package com.aicode.feature.agent.domain.workflow

import android.content.Context
import com.aicode.R
import com.aicode.feature.agent.domain.model.AgentContext
import com.aicode.feature.agent.domain.model.AgentMode
import com.aicode.feature.agent.domain.prompt.SystemPromptProvider
import com.aicode.feature.agent.domain.tool.ToolCall
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.JsonPrimitive
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 模式切换的规则与文案：planMode 工具进出 PLAN、界面外部切换时的上下文回写，
 * 随最新用户消息注入的模式提醒（按会话去重），以及写入工具结果 / 通知的模式切换说明。
 */
@Singleton
class AgentModeTransitions @Inject constructor(
    private val promptProvider: SystemPromptProvider,
    @param:ApplicationContext private val appContext: Context
) {
    private companion object {
        const val MODE_REMINDER_PLAN_FILE = "agent/plan-mode.md"
        const val MODE_REMINDER_AUTO_FILE = "agent/auto-mode.md"
        val LEADING_COMMENT = Regex("(?s)^\\s*<!--.*?-->\\s*")
    }

    /**
     * 每会话「上次已注入模式提醒的模式」。模式提醒只在变化时注入，避免每轮把同一段文本
     * 重复拼到最新用户消息上——那样下一轮重建历史时该位置（Anthropic 缓存断点）内容不一致，
     * 会白白丢掉一段前缀缓存。进程内缓存，重启后首轮再注入一次（无害）。
     */
    private val lastInjectedMode = ConcurrentHashMap<String, AgentMode>()

    /** 界面手动切换模式后的上下文回写：进入 PLAN 记住当前模式，离开 PLAN 清掉回退目标。 */
    fun applyExternalModeChange(context: AgentContext, newMode: AgentMode): AgentContext {
        val previousMode = context.mode
        return if (newMode == AgentMode.PLAN) {
            context.withMode(
                mode = AgentMode.PLAN,
                modeBeforePlan = if (previousMode != AgentMode.PLAN) previousMode else context.modeBeforePlan
            )
        } else {
            context.withMode(mode = newMode, modeBeforePlan = null)
        }
    }

    /** planMode 工具成功后的模式变化：进入 PLAN 时记住当前模式，退出时恢复到它（AUTO→PLAN 的规划往返结束后回到 AUTO 而非 BUILD）。 */
    fun checkAndUpdateMode(toolCall: ToolCall, isError: Boolean, currentContext: AgentContext): Pair<AgentContext, Boolean> {
        if (toolCall.name == "planMode" && !isError) {
            val action = (toolCall.arguments["action"] as? JsonPrimitive)?.content?.trim()?.lowercase()
                ?: toolCall.arguments["action"]?.toString()?.replace("\"", "")?.trim()?.lowercase()
            when (action) {
                "enter" -> if (currentContext.mode != AgentMode.PLAN) {
                    return currentContext.withMode(
                        mode = AgentMode.PLAN,
                        modeBeforePlan = currentContext.mode
                    ) to true
                }
                "exit" -> if (currentContext.mode == AgentMode.PLAN) {
                    return currentContext.withMode(
                        mode = currentContext.modeBeforePlan ?: AgentMode.BUILD,
                        modeBeforePlan = null
                    ) to true
                }
            }
        }
        return currentContext to false
    }

    /**
     * 当前模式提醒：随最新用户消息注入（借鉴 opencode SessionReminders 的思路）。
     * 模式提示词不进 system——一旦切换就要重建 system、打断前缀缓存；
     * 改为消息级提醒：每次用户请求拼在最新用户消息末尾，位置在消息流尾部，前缀保持稳定。
     */
    fun buildModeReminder(mode: AgentMode): String? = when (mode) {
        AgentMode.PLAN -> promptProvider.resolvePrompt(MODE_REMINDER_PLAN_FILE)
            .replace(LEADING_COMMENT, "")
            .trim()
            .let { "【模式提醒】$it" }
        AgentMode.AUTO -> promptProvider.resolvePrompt(MODE_REMINDER_AUTO_FILE)
            .replace(LEADING_COMMENT, "")
            .trim()
            .let { "【模式提醒】$it" }
        AgentMode.BUILD -> null
    }

    /** 取本次应注入的模式提醒：仅当模式与上次注入时不同（含首次）才返回文本并记录，否则为 null。 */
    fun takeModeReminderIfChanged(sessionId: String?, mode: AgentMode): String? {
        if (sessionId == null) return buildModeReminder(mode)
        if (lastInjectedMode[sessionId] == mode) return null
        lastInjectedMode[sessionId] = mode
        return buildModeReminder(mode)
    }

    /** 工具调用成功后写入 planMode 结果 data 的模式状态通知（当轮即可见）。 */
    fun buildModeSwitchNotice(mode: AgentMode): String = when (mode) {
        AgentMode.PLAN -> promptProvider.resolvePrompt(MODE_REMINDER_PLAN_FILE)
            .replace(LEADING_COMMENT, "")
            .trim()
        AgentMode.BUILD -> "【模式切换】" + appContext.getString(R.string.plan_mode_approved_build)
        AgentMode.AUTO -> "【模式切换】" + appContext.getString(R.string.plan_mode_approved_auto)
    }

    /** 界面手动切换时写入模式通知 detail 的提示，区分计划审批与用户直接切换。 */
    fun buildExternalModeSwitchNotice(mode: AgentMode): String = when (mode) {
        AgentMode.PLAN -> promptProvider.resolvePrompt(MODE_REMINDER_PLAN_FILE)
            .replace(LEADING_COMMENT, "")
            .trim()
        AgentMode.BUILD -> "【模式切换】" + appContext.getString(R.string.plan_mode_external_build)
        AgentMode.AUTO -> "【模式切换】" + appContext.getString(R.string.plan_mode_external_auto)
    }

    /** 退出 PLAN 的计划审批被驳回时，写回 planMode 工具结果的说明文案。 */
    fun planRefinementRequestedMessage(): String = appContext.getString(R.string.plan_mode_refinement_requested)
}
