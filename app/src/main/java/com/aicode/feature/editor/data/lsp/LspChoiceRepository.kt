package com.aicode.feature.editor.data.lsp

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.aicode.core.datastore.preferencesCorruptionHandler
import com.aicode.core.util.FileLogger
import com.aicode.feature.editor.domain.lsp.LspServerSpec
import com.aicode.core.workspace.model.WorkspaceRef
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

private const val TAG = "LspChoiceRepository"

private val Context.lspChoiceDataStore by preferencesDataStore(
    name = "lsp_choices",
    corruptionHandler = preferencesCorruptionHandler
)

/**
 * 用户明确选择的插件 LSP server 记录。
 *
 * 只按工作区 [WorkspaceRef] + 语言保存；[pluginRevision] 是插件安装修订号，
 * 修订号变化意味着插件代码已不同，必须让用户重新确认，绝不沿用旧的第三方授权。
 */
@Serializable
data class LspServerChoice(
    val backendInstanceId: String,
    val workspaceId: String,
    val languageId: String,
    val serverId: String,
    val pluginRevision: String? = null,
    val chosenAt: Long = 0
) {
    fun matches(spec: LspServerSpec): Boolean =
        serverId == spec.id &&
            languageId == spec.languageId &&
            pluginRevision == spec.pluginRevision

    companion object {
        fun keyOf(ref: WorkspaceRef, languageId: String): String =
            "${ref.stableKey}\u0000$languageId"
    }

    val key: String get() = keyOf(WorkspaceRef(backendInstanceId, workspaceId), languageId)
}

/** 宿主私有选择持久化：只存用户确认过的插件选择。 */
@Singleton
class LspChoiceRepository @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    private companion object {
        val CHOICES_KEY = stringPreferencesKey("server_choices_json")
        val json = Json { ignoreUnknownKeys = true }
        val serializer = ListSerializer(LspServerChoice.serializer())
        const val MAX_CHOICES = 200
    }

    suspend fun choiceFor(ref: WorkspaceRef, languageId: String): LspServerChoice? {
        val key = LspServerChoice.keyOf(ref, languageId)
        return readChoices()?.firstOrNull { it.key == key }
    }

    /** 用户选择一条插件服务器；同一工作区/语言只保留一个选择。 */
    suspend fun saveChoice(ref: WorkspaceRef, languageId: String, spec: LspServerSpec) {
        val choice = LspServerChoice(
            backendInstanceId = ref.backendInstanceId,
            workspaceId = ref.workspaceId,
            languageId = languageId,
            serverId = spec.id,
            pluginRevision = spec.pluginRevision,
            chosenAt = System.currentTimeMillis()
        )
        context.lspChoiceDataStore.edit { prefs ->
            val current = readChoices(prefs[CHOICES_KEY]) ?: return@edit
            val kept = current
                .filterNot { it.key == choice.key }
                .takeLast(MAX_CHOICES - 1)
            prefs[CHOICES_KEY] = json.encodeToString(serializer, kept + choice)
        }
    }

    private suspend fun readChoices(): List<LspServerChoice>? =
        readChoices(context.lspChoiceDataStore.data.first()[CHOICES_KEY])

    /** 键不存在视为空列表；解析失败返回 null，写路径必须中止，否则会把用户已确认的选择覆盖掉。 */
    private fun readChoices(raw: String?): List<LspServerChoice>? {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString(serializer, raw) }.getOrElse {
            FileLogger.w(TAG, "LSP 服务器选择记录解析失败", it)
            null
        }
    }
}