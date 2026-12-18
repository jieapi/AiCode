package com.aicode.feature.editor.domain.lsp

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

internal data class LspNegotiatedCapabilities(
    val textSync: LspTextSyncOptions,
    val capabilities: LspCapabilities
)

internal object LspCapabilityNegotiator {

    fun initializeParams(
        rootUri: String,
        workspaceName: String,
        initializationOptions: JsonObject?
    ): JsonObject = buildJsonObject {
        put("processId", JsonNull)
        put("clientInfo", buildJsonObject {
            put("name", "AiCode")
            put("version", "1")
        })
        put("rootUri", rootUri)
        put("workspaceFolders", buildJsonArray {
            add(buildJsonObject {
                put("uri", rootUri)
                put("name", workspaceName)
            })
        })
        put("capabilities", clientCapabilities())
        if (initializationOptions != null) put("initializationOptions", initializationOptions)
    }

    fun negotiate(
        serverCapabilities: JsonObject,
        preferPullDiagnostics: Boolean
    ): LspNegotiatedCapabilities {
        val encodingElement = serverCapabilities["positionEncoding"]
        if (encodingElement != null && encodingElement !is JsonNull) {
            val encoding = encodingElement.asStringOrNull()
                ?: throw LspException("initialize capabilities.positionEncoding 不是字符串")
            if (encoding != "utf-16") {
                throw LspException("LSP server 要求不支持的 positionEncoding=$encoding，仅支持 utf-16")
            }
        }

        val textSync = parseTextSync(serverCapabilities)
        val completionTriggers = (serverCapabilities["completionProvider"] as? JsonObject)
            ?.arrayOrNull("triggerCharacters")
            ?.mapNotNull { it.asStringOrNull() }
            ?.toSet()
            ?: emptySet()
        val capabilities = LspCapabilities(
            completion = serverCapabilities["completionProvider"] is JsonObject,
            hover = isProviderEnabled(serverCapabilities["hoverProvider"]),
            definition = isProviderEnabled(serverCapabilities["definitionProvider"]),
            pullDiagnostics = preferPullDiagnostics && serverCapabilities["diagnosticProvider"] is JsonObject,
            completionTriggers = completionTriggers
        )
        return LspNegotiatedCapabilities(textSync = textSync, capabilities = capabilities)
    }

    private fun parseTextSync(serverCapabilities: JsonObject): LspTextSyncOptions {
        val sync = serverCapabilities["textDocumentSync"]
        if (sync is JsonPrimitive) {
            val kind = LspSyncKind.fromWire(sync.intOrNull)
            return LspTextSyncOptions(
                openClose = kind != LspSyncKind.None,
                change = kind,
                save = false,
                saveIncludeText = false
            )
        }
        if (sync is JsonObject) {
            val change = LspSyncKind.fromWire(sync.int("change"))
            val saveElement = sync["save"]
            val save = saveElement is JsonObject ||
                (saveElement is JsonPrimitive && saveElement.contentOrNull == "true")
            val includeText = (saveElement as? JsonObject)?.boolean("includeText") == true
            return LspTextSyncOptions(
                openClose = sync.boolean("openClose") == true,
                change = change,
                save = save,
                saveIncludeText = includeText
            )
        }
        return LspTextSyncOptions(false, LspSyncKind.None, false, false)
    }

    private fun isProviderEnabled(element: JsonElement?): Boolean = when (element) {
        null, JsonNull -> false
        is JsonPrimitive -> element.contentOrNull != "false"
        is JsonObject -> true
        is JsonArray -> false
    }

    private fun clientCapabilities(): JsonObject = buildJsonObject {
        putJsonObject("workspace") {
            put("applyEdit", false)
            put("configuration", true)
            put("workspaceFolders", true)
            putJsonObject("didChangeConfiguration") { put("dynamicRegistration", false) }
            putJsonObject("symbol") { put("dynamicRegistration", false) }
            putJsonObject("executeCommand") { put("dynamicRegistration", false) }
            putJsonObject("diagnostics") { put("refreshSupport", true) }
        }
        putJsonObject("textDocument") {
            putJsonObject("synchronization") {
                put("dynamicRegistration", false)
                put("willSave", false)
                put("willSaveWaitUntil", false)
                put("didSave", true)
            }
            putJsonObject("completion") {
                put("dynamicRegistration", false)
                put("contextSupport", true)
                putJsonObject("completionItem") {
                    put("snippetSupport", false)
                    put("insertReplaceSupport", true)
                    putJsonArray("documentationFormat") { add("plaintext") }
                }
            }
            putJsonObject("hover") {
                put("dynamicRegistration", false)
                putJsonArray("contentFormat") { add("plaintext") }
            }
            putJsonObject("definition") {
                put("dynamicRegistration", false)
                put("linkSupport", true)
            }
            putJsonObject("diagnostic") {
                put("dynamicRegistration", false)
                put("relatedDocumentSupport", false)
            }
            putJsonObject("publishDiagnostics") {
                put("versionSupport", true)
                put("relatedInformation", false)
            }
        }
        putJsonObject("general") {
            putJsonArray("positionEncodings") { add("utf-16") }
        }
    }
}
