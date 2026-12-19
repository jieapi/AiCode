package com.aicode.feature.agent.presentation.run

import android.content.Context
import com.aicode.R
import com.aicode.feature.agent.domain.model.AgentMode
import com.aicode.feature.agent.domain.model.ChatSession
import com.aicode.feature.agent.domain.model.GoalStatus
import com.aicode.feature.agent.domain.preferences.AgentRuntimeSettings
import com.aicode.feature.agent.domain.session.ChatObservationEvents
import com.aicode.feature.agent.domain.session.MessagePersistenceUseCase
import com.aicode.feature.agent.domain.session.SessionUseCase
import com.aicode.feature.agent.domain.model.MessageRole
import com.aicode.feature.execution.domain.BackendExecutionContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * /goal 的持续目标协调器：目标文本、暂停/恢复/清除与轮次结束后的续跑判定。
 *
 * 运行上下文解析、拒绝运行与续跑入队仍由 [AgentRunManager] 执行，这里只经构造时注入的回调进入。
 */
internal class GoalCoordinator(
    private val context: Context,
    private val scope: CoroutineScope,
    private val sessionUseCase: SessionUseCase,
    private val messagePersistenceUseCase: MessagePersistenceUseCase,
    private val generalSettingsRepository: AgentRuntimeSettings,
    private val observationEvents: ChatObservationEvents,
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
        if (session.goalStatus != GoalStatus.ACTIVE) return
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
                        context.getString(R.string.goal_blocked_no_progress_notice, MAX_GOAL_EMPTY_TURNS) +
                            context.getString(R.string.goal_resume_or_clear_hint)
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
                context.getString(R.string.goal_budget_exhausted_notice, maxTurns, maxTokens) +
                    context.getString(R.string.goal_resume_or_clear_hint)
            )
            return
        }
        sessionUseCase.incrementGoalTurn(sessionId)
        enqueueGoalTurn(sessionId, session.workspacePath, buildGoalPrompt(goal, session.goalTurnCount + 1))
    }

    private fun goalSummary(session: ChatSession): String {
        val goal = session.goal?.takeIf { it.isNotBlank() }
            ?: return context.getString(R.string.goal_not_set_hint)
        val status = session.goalStatus ?: GoalStatus.ACTIVE
        val statusLabel = when (status) {
            GoalStatus.ACTIVE -> context.getString(R.string.goal_status_active)
            GoalStatus.PAUSED -> context.getString(R.string.goal_status_paused)
            GoalStatus.COMPLETED -> context.getString(R.string.goal_status_completed)
            GoalStatus.BLOCKED -> context.getString(R.string.goal_status_blocked)
            GoalStatus.EXHAUSTED -> context.getString(R.string.goal_status_exhausted)
        }
        return context.getString(R.string.goal_summary_current, statusLabel, session.goalTurnCount, goal)
    }

    private suspend fun setGoalText(
        sid: String,
        session: ChatSession,
        text: String,
        onStartTurn: (prompt: String, workspacePath: String) -> Unit
    ) {
        val goalText = text.trim().take(MAX_GOAL_CHARS)
        if (goalText.isEmpty()) return
        resetGoalEmptyTurns(sid)
        val workspaceRef = observationEvents.captureWorkspaceRef()
        sessionUseCase.setGoal(sid, goalText, session.totalInputTokens, session.totalOutputTokens)
        if (session.mode == AgentMode.PLAN) {
            sessionUseCase.updateMode(sid, AgentMode.BUILD.name)?.let { previous ->
                observationEvents.modeChanged(sid, previous.name, AgentMode.BUILD.name, source = "goal", workspaceRef = workspaceRef)
            }
        }
        persistGoalNotice(
            sid,
            context.getString(R.string.goal_set_notice, goalText) + context.getString(R.string.goal_commands_hint)
        )
        onStartTurn(buildGoalPrompt(goalText, 1), session.workspacePath)
    }

    private suspend fun clearGoalInternal(sid: String) {
        resetGoalEmptyTurns(sid)
        sessionUseCase.setGoal(sid, null, 0, 0)
        persistGoalNotice(sid, context.getString(R.string.goal_cleared_notice))
    }

    private suspend fun pauseGoal(sid: String) {
        val session = sessionUseCase.getSessionById(sid) ?: return
        if (session.goal.isNullOrBlank()) {
            persistGoalNotice(sid, context.getString(R.string.goal_not_set_notice))
            return
        }
        sessionUseCase.updateGoalStatus(sid, GoalStatus.PAUSED)
        persistGoalNotice(sid, context.getString(R.string.goal_paused_notice))
    }

    private suspend fun resumeGoal(
        sid: String,
        onStartTurn: (prompt: String, workspacePath: String) -> Unit
    ) {
        val session = sessionUseCase.getSessionById(sid) ?: return
        val goal = session.goal?.takeIf { it.isNotBlank() }
        if (goal == null) {
            persistGoalNotice(sid, context.getString(R.string.goal_not_set_notice))
            return
        }
        sessionUseCase.updateGoalStatus(sid, GoalStatus.ACTIVE)
        persistGoalNotice(sid, context.getString(R.string.goal_resumed_notice))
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
