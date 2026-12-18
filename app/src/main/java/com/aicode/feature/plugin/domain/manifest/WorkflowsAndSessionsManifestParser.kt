package com.aicode.feature.plugin.domain.manifest

import com.aicode.feature.plugin.domain.LocalizedText
import com.aicode.feature.plugin.domain.PluginErrorCode
import com.aicode.feature.plugin.domain.PluginExternalSessionHandlersRef
import com.aicode.feature.plugin.domain.PluginExternalSessionRef
import com.aicode.feature.plugin.domain.PluginWorkflowCapabilitiesRef
import com.aicode.feature.plugin.domain.PluginWorkflowHandlersRef
import com.aicode.feature.plugin.domain.PluginWorkflowRef
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

private val WORKFLOW_KEYS = setOf("id", "title", "description", "capabilities", "handlers")
private val WORKFLOW_CAPABILITY_KEYS = setOf("streaming", "tools", "compaction", "titleGeneration", "attachments")
private val WORKFLOW_HANDLER_KEYS = setOf("startTurn", "cancelTurn", "compact", "generateTitle")
private val SESSION_KEYS = setOf("id", "title", "description", "handlers")
private val SESSION_HANDLER_KEYS = setOf(
    "refresh", "readMessages", "createSession", "deleteSession", "renameSession", "pinSession",
    "watchMessages", "readAttachment"
)
private const val MAX_WORKFLOWS = 32
private const val MAX_SESSIONS = 32

internal class WorkflowsAndSessionsManifestParser(ctx: ManifestReaderContext) : ManifestSectionParser(ctx) {
    /** 缺省视为空列表；每项声明插件提供的 Agent 工作流能力与 handler 映射。 */
    fun readWorkflows(raw: JsonElement?, path: String): List<PluginWorkflowRef>? {
        if (raw == null) return emptyList()
        val array = raw as? JsonArray ?: return null.also { invalid(path) }
        if (array.size > MAX_WORKFLOWS) return null.also { invalid(path) }
        val result = mutableListOf<PluginWorkflowRef>()
        var ok = true
        array.forEachIndexed { index, element ->
            val itemPath = "$path[$index]"
            val item = element as? JsonObject
            if (item == null) {
                invalid(itemPath)
                ok = false
                return@forEachIndexed
            }
            val idRaw = item["id"]
            val id = if (idRaw == null) {
                missing("$itemPath.id")
                ok = false
                null
            } else {
                idRaw.stringOrNull()?.takeIf { LOCAL_ID.matches(it) } ?: run {
                    invalid("$itemPath.id")
                    ok = false
                    null
                }
            }
            val titleRaw = item["title"]
            val title = if (titleRaw == null) {
                missing("$itemPath.title")
                ok = false
                null
            } else {
                parseLocalized(titleRaw, "$itemPath.title", MAX_NAME) ?: run {
                    ok = false
                    null
                }
            }
            val descRaw = item["description"]
            val description = if (descRaw != null) {
                parseLocalized(descRaw, "$itemPath.description", MAX_DESCRIPTION) ?: run {
                    ok = false
                    null
                }
            } else {
                LocalizedText.single("")
            }
            val capabilities = readWorkflowCapabilities(item["capabilities"], "$itemPath.capabilities")
            if (capabilities == null) ok = false
            val handlers = readWorkflowHandlers(item["handlers"], "$itemPath.handlers")
            if (handlers == null) ok = false

            if (ok && id != null && title != null && description != null && capabilities != null && handlers != null) {
                if (result.any { it.id == id }) {
                    err(PluginErrorCode.DUPLICATE_ID, "$path.$id")
                    ok = false
                } else {
                    result += PluginWorkflowRef(
                        id = id,
                        title = title,
                        description = description,
                        capabilities = capabilities,
                        handlers = handlers
                    )
                }
            }
        }
        return if (ok) result else null
    }


    private fun readWorkflowCapabilities(
        raw: JsonElement?,
        path: String
    ): PluginWorkflowCapabilitiesRef? {
        if (raw == null) return PluginWorkflowCapabilitiesRef()
        val obj = raw as? JsonObject ?: return null.also { invalid(path) }
        var ok = true

        fun readBool(key: String, defaultValue: Boolean): Boolean {
            val elem = obj[key] ?: return defaultValue
            val value = (elem as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
            if (value == null) {
                invalid("$path.$key")
                ok = false
                return defaultValue
            }
            return value
        }

        val streaming = readBool("streaming", true)
        val tools = readBool("tools", true)
        val compaction = readBool("compaction", false)
        val titleGeneration = readBool("titleGeneration", false)
        val attachments = readBool("attachments", false)

        return if (ok) {
            PluginWorkflowCapabilitiesRef(
                streaming = streaming,
                tools = tools,
                compaction = compaction,
                titleGeneration = titleGeneration,
                attachments = attachments
            )
        } else null
    }


    private fun readWorkflowHandlers(
        raw: JsonElement?,
        path: String
    ): PluginWorkflowHandlersRef? {
        if (raw == null) {
            missing(path)
            return null
        }
        val obj = raw as? JsonObject ?: return null.also { invalid(path) }
        var ok = true

        fun readRequiredHandler(key: String): String? {
            val elem = obj[key]
            if (elem == null) {
                missing("$path.$key")
                ok = false
                return null
            }
            val value = elem.stringOrNull()?.trim()?.takeIf { HANDLER_NAME.matches(it) }
            if (value == null) {
                invalid("$path.$key")
                ok = false
            }
            return value
        }

        fun readOptionalHandler(key: String): String? {
            val elem = obj[key] ?: return null
            val value = elem.stringOrNull()?.trim()?.takeIf { HANDLER_NAME.matches(it) }
            if (value == null) {
                invalid("$path.$key")
                ok = false
            }
            return value
        }

        val startTurn = readRequiredHandler("startTurn")
        val cancelTurn = readRequiredHandler("cancelTurn")
        val compact = readOptionalHandler("compact")
        val generateTitle = readOptionalHandler("generateTitle")

        return if (ok && startTurn != null && cancelTurn != null) {
            PluginWorkflowHandlersRef(
                startTurn = startTurn,
                cancelTurn = cancelTurn,
                compact = compact,
                generateTitle = generateTitle
            )
        } else null
    }

    /** 缺省视为空列表；每项声明插件提供的外部会话源及 handler 映射。 */
    fun readSessions(raw: JsonElement?, path: String): List<PluginExternalSessionRef>? {
        if (raw == null) return emptyList()
        val array = raw as? JsonArray ?: return null.also { invalid(path) }
        if (array.size > MAX_SESSIONS) return null.also { invalid(path) }
        val result = mutableListOf<PluginExternalSessionRef>()
        var ok = true
        array.forEachIndexed { index, element ->
            val itemPath = "$path[$index]"
            val item = element as? JsonObject
            if (item == null) {
                invalid(itemPath)
                ok = false
                return@forEachIndexed
            }
            val idRaw = item["id"]
            val id = if (idRaw == null) {
                missing("$itemPath.id")
                ok = false
                null
            } else {
                idRaw.stringOrNull()?.takeIf { LOCAL_ID.matches(it) } ?: run {
                    invalid("$itemPath.id")
                    ok = false
                    null
                }
            }
            val titleRaw = item["title"]
            val title = if (titleRaw == null) {
                missing("$itemPath.title")
                ok = false
                null
            } else {
                parseLocalized(titleRaw, "$itemPath.title", MAX_NAME) ?: run {
                    ok = false
                    null
                }
            }
            val descRaw = item["description"]
            val description = if (descRaw != null) {
                parseLocalized(descRaw, "$itemPath.description", MAX_DESCRIPTION) ?: run {
                    ok = false
                    null
                }
            } else {
                LocalizedText.single("")
            }
            val handlers = readSessionHandlers(item["handlers"], "$itemPath.handlers")
            if (handlers == null) ok = false

            if (ok && id != null && title != null && description != null && handlers != null) {
                if (result.any { it.id == id }) {
                    err(PluginErrorCode.DUPLICATE_ID, "$path.$id")
                    ok = false
                } else {
                    result += PluginExternalSessionRef(
                        id = id,
                        title = title,
                        description = description,
                        handlers = handlers
                    )
                }
            }
        }
        return if (ok) result else null
    }


    private fun readSessionHandlers(
        raw: JsonElement?,
        path: String
    ): PluginExternalSessionHandlersRef? {
        if (raw == null) {
            missing(path)
            return null
        }
        val obj = raw as? JsonObject ?: return null.also { invalid(path) }
        var ok = true

        fun readRequiredHandler(key: String): String? {
            val elem = obj[key]
            if (elem == null) {
                missing("$path.$key")
                ok = false
                return null
            }
            val value = elem.stringOrNull()?.trim()?.takeIf { HANDLER_NAME.matches(it) }
            if (value == null) {
                invalid("$path.$key")
                ok = false
            }
            return value
        }

        fun readOptionalHandler(key: String): String? {
            val elem = obj[key] ?: return null
            val value = elem.stringOrNull()?.trim()?.takeIf { HANDLER_NAME.matches(it) }
            if (value == null) {
                invalid("$path.$key")
                ok = false
            }
            return value
        }

        val refresh = readOptionalHandler("refresh")
        val readMessages = readRequiredHandler("readMessages")
        val createSession = readOptionalHandler("createSession")
        val deleteSession = readOptionalHandler("deleteSession")
        val renameSession = readOptionalHandler("renameSession")
        val pinSession = readOptionalHandler("pinSession")
        val watchMessages = readOptionalHandler("watchMessages")
        val readAttachment = readOptionalHandler("readAttachment")

        return if (ok && readMessages != null) {
            PluginExternalSessionHandlersRef(
                refresh = refresh,
                readMessages = readMessages,
                createSession = createSession,
                deleteSession = deleteSession,
                renameSession = renameSession,
                pinSession = pinSession,
                watchMessages = watchMessages,
                readAttachment = readAttachment
            )
        } else null
    }
}
