package com.aicode.feature.agent.presentation.input

import android.content.Context
import com.aicode.feature.agent.domain.model.AgentAttachment
import com.aicode.feature.agent.domain.session.ChatDraftPort
import com.aicode.feature.agent.presentation.component.PendingUploadAttachment
import com.aicode.feature.agent.presentation.component.toAgentAttachments
import com.aicode.feature.agent.presentation.component.toPendingAttachment
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 输入草稿存储：各会话各自的文本草稿与附件草稿，按会话持久化到磁盘（进程重启后仍保留），
 * 以内存流对外提供当前会话的草稿。文本草稿以前是全局单一一份，在 A 打了半截话切到 B 那半截话会跟着跑过去。
 */
@Singleton
@OptIn(ExperimentalCoroutinesApi::class)
class ChatDraftStore @Inject constructor(
    @param:ApplicationContext private val context: Context
) : ChatDraftPort {
    private val draftPrefs = context.getSharedPreferences("agent_input_drafts", Context.MODE_PRIVATE)
    private val _inputDrafts = MutableStateFlow<Map<String, String>>(
        draftPrefs.all.mapNotNull { (k, v) ->
            (v as? String)?.takeIf { it.isNotEmpty() }?.let { k to it }
        }.toMap()
    )
    val inputDrafts: StateFlow<Map<String, String>> = _inputDrafts.asStateFlow()

    private val attachmentDraftPrefs = context.getSharedPreferences("agent_input_attachment_drafts", Context.MODE_PRIVATE)
    private val attachmentDraftJson = Json { ignoreUnknownKeys = true }
    private val _attachmentDrafts = MutableStateFlow<Map<String, List<PendingUploadAttachment>>>(emptyMap())
    internal val attachmentDrafts: StateFlow<Map<String, List<PendingUploadAttachment>>> = _attachmentDrafts.asStateFlow()

    /** 从磁盘恢复上次进程留下的附件草稿；应在后台调度器上调用一次。 */
    suspend fun restoreAttachmentDrafts() = withContext(Dispatchers.IO) {
        val restored = attachmentDraftPrefs.all.mapNotNull { (k, v) ->
            val raw = (v as? String)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val list = runCatching {
                attachmentDraftJson.decodeFromString<List<AgentAttachment>>(raw)
            }.getOrNull()?.map { it.toPendingAttachment() }
            list?.takeIf { it.isNotEmpty() }?.let { k to it }
        }.toMap()
        if (restored.isNotEmpty()) {
            _attachmentDrafts.value = restored + _attachmentDrafts.value
        }
    }

    fun inputDraft(currentSessionId: StateFlow<String?>): Flow<String> = currentSessionId
        .flatMapLatest { id ->
            if (id == null) flowOf("") else _inputDrafts.map { it[id].orEmpty() }
        }

    internal fun attachmentDraft(currentSessionId: StateFlow<String?>): Flow<List<PendingUploadAttachment>> = currentSessionId
        .flatMapLatest { id ->
            if (id == null) flowOf(emptyList()) else _attachmentDrafts.map { it[id].orEmpty() }
        }

    override fun getText(sessionId: String): String = _inputDrafts.value[sessionId].orEmpty()

    fun updateText(sessionId: String, text: String) {
        val editor = draftPrefs.edit()
        if (text.isEmpty()) {
            _inputDrafts.value = _inputDrafts.value - sessionId
            editor.remove(sessionId)
        } else {
            _inputDrafts.value = _inputDrafts.value + (sessionId to text)
            editor.putString(sessionId, text)
        }
        editor.apply()
    }

    /** 已有内容非空时用空行隔开再追加。 */
    fun appendText(sessionId: String, text: String) {
        val existing = _inputDrafts.value[sessionId].orEmpty()
        val next = if (existing.isBlank()) text else existing.trimEnd() + "\n\n" + text
        updateText(sessionId, next)
    }

    fun clearText(sessionId: String) {
        _inputDrafts.value = _inputDrafts.value - sessionId
        draftPrefs.edit().remove(sessionId).apply()
        updateAttachments(sessionId, emptyList())
    }

    internal fun updateAttachments(sessionId: String, attachments: List<PendingUploadAttachment>) {
        val editor = attachmentDraftPrefs.edit()
        if (attachments.isEmpty()) {
            _attachmentDrafts.value = _attachmentDrafts.value - sessionId
            editor.remove(sessionId)
        } else {
            _attachmentDrafts.value = _attachmentDrafts.value + (sessionId to attachments)
            editor.putString(sessionId, attachmentDraftJson.encodeToString(attachments.toAgentAttachments()))
        }
        editor.apply()
    }

    internal fun addAttachment(sessionId: String, attachment: PendingUploadAttachment) {
        val next = _attachmentDrafts.value[sessionId].orEmpty() + attachment
        updateAttachments(sessionId, next)
    }

    internal fun removeAttachmentAt(sessionId: String, index: Int) {
        val current = _attachmentDrafts.value[sessionId].orEmpty()
        if (index !in current.indices) return
        updateAttachments(sessionId, current.filterIndexed { i, _ -> i != index })
    }
}
