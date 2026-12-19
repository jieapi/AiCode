package com.aicode.feature.agent.presentation.run

import com.aicode.feature.agent.presentation.QueuedRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * 会话请求队列：按会话保存待执行的请求，提供入队、取出队首、删除、排序、改写与清空。
 *
 * 纯状态机，不决定何时出队——准入与消费时机由 [AgentRunManager] 掌握，这里只保证队列本身的原子更新。
 */
internal class RequestQueue {
    private val _requests = MutableStateFlow<Map<String, List<QueuedRequest>>>(emptyMap())

    val requests: StateFlow<Map<String, List<QueuedRequest>>> = _requests.asStateFlow()

    fun head(sessionId: String): QueuedRequest? = _requests.value[sessionId]?.firstOrNull()

    fun find(sessionId: String, id: String): QueuedRequest? =
        _requests.value[sessionId]?.firstOrNull { it.id == id }

    fun add(sessionId: String, request: QueuedRequest) {
        _requests.update { all -> all + (sessionId to ((all[sessionId] ?: emptyList()) + request)) }
    }

    fun remove(sessionId: String, id: String) {
        _requests.update { all ->
            val queue = all[sessionId] ?: return@update all
            all + (sessionId to queue.filterNot { it.id == id })
        }
    }

    fun move(sessionId: String, fromIndex: Int, toIndex: Int) {
        _requests.update { all ->
            val queue = all[sessionId] ?: return@update all
            if (fromIndex !in queue.indices || toIndex !in queue.indices || fromIndex == toIndex) return@update all
            all + (sessionId to queue.toMutableList().apply { add(toIndex, removeAt(fromIndex)) })
        }
    }

    fun updateText(sessionId: String, id: String, newText: String) {
        val text = newText.trim()
        if (text.isEmpty()) return
        _requests.update { all ->
            val queue = all[sessionId] ?: return@update all
            all + (
                sessionId to queue.map { req ->
                    if (req.id != id) req
                    else req.copy(request = text, modelRequest = syncModelRequest(req, text))
                }
                )
        }
    }

    fun clear(sessionId: String) {
        _requests.update { it - sessionId }
    }

    fun clearAll() {
        _requests.value = emptyMap()
    }

    private fun syncModelRequest(req: QueuedRequest, newText: String): String {
        if (req.modelRequest == req.request) return newText
        val prefix = req.request.trimEnd()
        return if (req.modelRequest.startsWith(prefix)) {
            newText.trimEnd() + req.modelRequest.removePrefix(prefix)
        } else {
            newText
        }
    }
}
