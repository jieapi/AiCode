package com.aicode.feature.editor.presentation

import com.aicode.feature.plugin.presentation.PluginTextEdit
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 把插件动作返回的文本修改路由回发起动作的编辑器实例。
 *
 * 编辑器页面创建时注册会话、离开时注销；动作异步返回时按会话 ID 找到原实例，
 * 并用动作发起时的文档版本拒绝过期写入（动作期间用户或 AI 已经改过内容）。
 */
@Singleton
class EditorEditSessionRegistry @Inject constructor() {

    class Session(
        val currentVersion: () -> Long,
        val apply: (List<PluginTextEdit>) -> Boolean
    )

    enum class ApplyResult { APPLIED, NO_SESSION, STALE, INVALID }

    private val sessions = ConcurrentHashMap<String, Session>()

    fun register(sessionId: String, session: Session) {
        sessions[sessionId] = session
    }

    fun unregister(sessionId: String) {
        sessions.remove(sessionId)
    }

    fun apply(sessionId: String?, expectedVersion: Long?, edits: List<PluginTextEdit>): ApplyResult {
        val session = sessionId?.let { sessions[it] } ?: return ApplyResult.NO_SESSION
        if (expectedVersion != session.currentVersion()) {
            return ApplyResult.STALE
        }
        return if (session.apply(edits)) ApplyResult.APPLIED else ApplyResult.INVALID
    }
}