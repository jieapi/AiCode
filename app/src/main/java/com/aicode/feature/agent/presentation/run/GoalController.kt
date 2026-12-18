package com.aicode.feature.agent.presentation.run

import com.aicode.feature.agent.data.local.entity.ChatSessionEntity
import com.aicode.feature.agent.domain.container.BackendExecutionContext
import com.aicode.feature.agent.domain.model.AgentMode
import com.aicode.feature.agent.domain.model.GoalStatus
import com.aicode.feature.agent.domain.session.MessagePersistenceUseCase
import com.aicode.feature.agent.domain.session.SessionUseCase
import com.aicode.feature.agent.presentation.MessageRole
import com.aicode.feature.plugin.runtime.PluginObservationEvents
import com.aicode.feature.settings.data.repository.GeneralSettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * /goal 的持续目标控制器：目标文本、暂停/恢复/清除与轮次结束后的续跑判定。
 *
 * 运行上下文解析、拒绝运行与续跑入队仍由 [AgentRunManager] 执行，这里只经构造时注入的回调进入。
 */
internal class GoalController(
    private val scope: CoroutineScope,
    private val sessionUseCase: SessionUseCase,
    private val messagePersistenceUseCase: MessagePersistenceUseCase,
    private val generalSettingsRepository: GeneralSettingsRepository,
    private val pluginObservations: PluginObservationEvents,
    private val resolveRunContext: suspend (sessionId: String) -> RunContext?,
    private val rejectRun: (sessionId: String) -> Job,
    private val enqueueGoalTurn: (sessionId: String, workspacePath: String, prompt: String) -> Unit,
    private val hasQueuedRequests: (sessionId: String) -> Boolean
) {

    private val goalEmptyTurnCounts = ConcurrentHashMap<String, Int>()

    /** /goal：管理指定会话的持续目标。 */
    fun setSessionGoal(sessionId: String, rawArgs: String) {
        scope.launch {
            val runContext = resolveRunContext(sessionId)
            if (runContext == null) {
                rejectRun(sessionId)
                return@launch
            }
            var followUp: (() -> Unit)? = null
            withContext(BackendExecutionContext.bind(runContext.backend, runContext.workspace)) {
                handleSetSessionGoal(sessionId, rawArgs, runContext.workspacePath) { goalPrompt, root ->
                    followUp = { enqueueGoalTurn(sessionId, root, goalPrompt) }
                }
            }
            followUp?.invoke()
        }
    }

    fun setGoalPaused(sessionId: String, paused: Boolean) {
        scope.launch {
            val runContext = resolveRunContext(sessionId)
            if (runContext == null) {
                rejectRun(sessionId)
                return@launch
            }
            withContext(BackendExecutionContext.bind(runContext.backend, runContext.workspace)) {
                if (paused) {
                    pauseGoal(sessionId)
                } else {
                    var followUp: (() -> Unit)? = null
                    resumeGoal(sessionId) { goalPrompt, root ->
                        followUp = { enqueueGoalTurn(sessionId, root, goalPrompt) }
                    }
                    followUp?.invoke()
                }
            }
        }
    }

    fun clearGoal(sessionId: String) {
        scope.launch {
            val runContext = resolveRunContext(sessionId)
            if (runContext == null) {
                rejectRun(sessionId)
                return@launch
            }
            withContext(BackendExecutionContext.bind(runContext.backend, runContext.workspace)) {
                clearGoalInternal(sessionId)
            }
        }
    }

    suspend fun handleSetSessionGoal(
        sessionId: String,
        rawArgs: String,
        workspacePath: String = "",
        onStartTurn: (prompt: String, workspacePath: String) -> Unit
    ) {
        val session = sessionUseCase.getSessionById(sessionId) ?: return
        val resolvedRoot = BackendExecutionContext.binding()?.workspace?.path
            ?: workspacePath.ifBlank { session.workspacePath }
        val arg = rawArgs.trim()
        when {
            arg.isEmpty() -> persistGoalNotice(sessionId, goalSummary(session))
            arg.equals("clear", ignoreCase = true) || arg.equals("off", ignoreCase = true) -> clearGoalInternal(sessionId)
            arg.equals("pause", ignoreCase = true) -> pauseGoal(sessionId)
            arg.equals("resume", ignoreCase = true) -> resumeGoal(sessionId) { prompt, _ ->
                onStartTurn(prompt, resolvedRoot)
            }
            else -> setGoalText(sessionId, session, arg) { prompt, _ ->
                onStartTurn(prompt, resolvedRoot)
            }
        }
    }

    fun resetGoalEmptyTurns(sessionId: String) {
        goalEmptyTurnCounts.remove(sessionId)
    }

    fun clearGoalEmptyTurns() {
        goalEmptyTurnCounts.clear()
    }

    suspend fun maybeQueueGoalContinuation(sessionId: String, isGoalTurn: Boolean, hadActivity: Boolean) {
        val session = sessionUseCase.getSessionById(sessionId) ?: return
        val goal = session.goal?.takeIf { it.isNotBlank() } ?: return
        if (session.goalStatus != GoalStatus.ACTIVE.name) return
        if (hasQueuedRequests(sessionId)) return
        if (isGoalTurn) {
            if (hadActivity) {
                goalEmptyTurnCounts.remove(sessionId)
            } else {
                val n = (goalEmptyTurnCounts[sessionId] ?: 0) + 1
                if (n >= MAX_GOAL_EMPTY_TURNS) {
                    goalEmptyTurnCounts.remove(sessionId)
                    sessionUseCase.updateGoalStatus(sessionId, GoalStatus.BLOCKED)
                    persistGoalNotice(
                        sessionId,
                        "目标自主循环连续 $MAX_GOAL_EMPTY_TURNS 轮无进展，已置为「受阻」并停止。可 `/goal resume` 继续或 `/goal clear` 清除。"
                    )
                    return
                }
                goalEmptyTurnCounts[sessionId] = n
            }
        }
        val maxTurns = generalSettingsRepository.goalMaxTurns()
        val maxTokens = generalSettingsRepository.goalMaxTokens()
        val usedTokens = (session.totalInputTokens - session.goalStartInputTokens).coerceAtLeast(0) +
            (session.totalOutputTokens - session.goalStartOutputTokens).coerceAtLeast(0)
        if (session.goalTurnCount >= maxTurns || usedTokens >= maxTokens) {
            sessionUseCase.updateGoalStatus(sessionId, GoalStatus.EXHAUSTED)
            persistGoalNotice(
                sessionId,
                "目标自主循环已达预算上限（轮次上限 $maxTurns 轮 / token 预算 $maxTokens），已停止。" +
                    "可 `/goal resume` 继续或 `/goal clear` 清除。"
            )
            return
        }
        sessionUseCase.incrementGoalTurn(sessionId)
        enqueueGoalTurn(sessionId, session.workspacePath, buildGoalPrompt(goal, session.goalTurnCount + 1))
    }

    private fun goalSummary(session: ChatSessionEntity): String {
        val goal = session.goal?.takeIf { it.isNotBlank() }
            ?: return "当前会话未设定目标。用 `/goal <目标>` 设定后，AI 会自主循环推进直到达成、受阻或预算耗尽。"
        val status = session.goalStatus
            ?.let { runCatching { GoalStatus.valueOf(it) }.getOrNull() }
            ?: GoalStatus.ACTIVE
        val statusLabel = when (status) {
            GoalStatus.ACTIVE -> "进行中"
            GoalStatus.PAUSED -> "已暂停"
            GoalStatus.COMPLETED -> "已完成"
            GoalStatus.BLOCKED -> "受阻"
            GoalStatus.EXHAUSTED -> "预算耗尽"
        }
        return "当前目标（$statusLabel，已续跑 ${session.goalTurnCount} 轮）：\n$goal"
    }

    private suspend fun setGoalText(
        sid: String,
        session: ChatSessionEntity,
        text: String,
        onStartTurn: (prompt: String, workspacePath: String) -> Unit
    ) {
        val goalText = text.trim().take(MAX_GOAL_CHARS)
        if (goalText.isEmpty()) return
        resetGoalEmptyTurns(sid)
        val workspaceRef = pluginObservations.captureWorkspaceRef()
        sessionUseCase.setGoal(sid, goalText, session.totalInputTokens, session.totalOutputTokens)
        if (runCatching { AgentMode.valueOf(session.mode) }.getOrNull() == AgentMode.PLAN) {
            sessionUseCase.updateMode(sid, AgentMode.BUILD.name)?.let { previous ->
                pluginObservations.modeChanged(sid, previous.name, AgentMode.BUILD.name, source = "goal", workspaceRef = workspaceRef)
            }
        }
        persistGoalNotice(
            sid,
            "已设定目标：$goalText\nAI 将自主循环推进（工具自动放行、PLAN 停用），直到达成、受阻或预算耗尽。" +
                "可随时 `/goal pause` / `/goal resume` / `/goal clear`。"
        )
        onStartTurn(buildGoalPrompt(goalText, 1), session.workspacePath)
    }

    private suspend fun clearGoalInternal(sid: String) {
        resetGoalEmptyTurns(sid)
        sessionUseCase.setGoal(sid, null, 0, 0)
        persistGoalNotice(sid, "已清除当前目标。")
    }

    private suspend fun pauseGoal(sid: String) {
        val session = sessionUseCase.getSessionById(sid) ?: return
        if (session.goal.isNullOrBlank()) {
            persistGoalNotice(sid, "当前会话未设定目标。")
            return
        }
        sessionUseCase.updateGoalStatus(sid, GoalStatus.PAUSED)
        persistGoalNotice(sid, "目标已暂停。用 `/goal resume` 继续。")
    }

    private suspend fun resumeGoal(
        sid: String,
        onStartTurn: (prompt: String, workspacePath: String) -> Unit
    ) {
        val session = sessionUseCase.getSessionById(sid) ?: return
        val goal = session.goal?.takeIf { it.isNotBlank() }
        if (goal == null) {
            persistGoalNotice(sid, "当前会话未设定目标。")
            return
        }
        sessionUseCase.updateGoalStatus(sid, GoalStatus.ACTIVE)
        persistGoalNotice(sid, "目标已恢复，继续自主循环。")
        onStartTurn(buildGoalPrompt(goal, session.goalTurnCount + 1), session.workspacePath)
    }

    private fun buildGoalPrompt(goal: String, turn: Int): String =
        "【目标自主循环 · 第 $turn 轮】继续推进目标：$goal\n" +
            "按系统提示中的完成审计与受阻审计规则决定是否调用 goalStatus；未达成则直接继续下一步。"

    private suspend fun persistGoalNotice(sid: String, text: String) {
        sessionUseCase.touch(sid, messagePersistenceUseCase.nextTimestamp())
        messagePersistenceUseCase.persist(sid, MessageRole.ASSISTANT, text, isContextExcluded = true)
    }

    private companion object {
        const val MAX_GOAL_EMPTY_TURNS = 3
        const val MAX_GOAL_CHARS = 2000
    }
}
