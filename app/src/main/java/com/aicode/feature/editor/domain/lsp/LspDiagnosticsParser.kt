package com.aicode.feature.editor.domain.lsp

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal object LspDiagnosticsParser {

    fun parseDiagnosticReport(
        uri: String,
        result: JsonElement?,
        pullResultIds: MutableMap<String, String>
    ): List<LspDiagnostic>? {
        if (result == null || result is JsonNull) return null
        if (result is JsonArray) {
            return result.mapNotNull { parseDiagnostic(it as? JsonObject) }
        }
        val report = result as? JsonObject ?: return null
        val kind = report.string("kind")
        if (kind == "unchanged") {
            report.string("resultId")?.let { pullResultIds[uri] = it }
            return null
        }
        if (kind != null && kind != "full") return null
        val items = report.arrayOrNull("items") ?: return null
        val resultId = report.string("resultId")
        if (resultId != null) pullResultIds[uri] = resultId else pullResultIds.remove(uri)
        return items.mapNotNull { parseDiagnostic(it as? JsonObject) }
    }

    fun parseDiagnostic(diagnostic: JsonObject?): LspDiagnostic? {
        if (diagnostic == null) return null
        val range = parseRange(diagnostic["range"] as? JsonObject) ?: return null
        val message = diagnostic.string("message") ?: return null
        val code = when (val raw = diagnostic["code"]) {
            is JsonPrimitive -> raw.content
            else -> null
        }
        return LspDiagnostic(
            range = range,
            severity = diagnostic.int("severity"),
            message = message,
            source = diagnostic.string("source"),
            code = code
        )
    }
}
