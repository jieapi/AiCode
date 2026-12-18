package com.aicode.feature.plugin.domain

import com.aicode.feature.plugin.PluginFixtures
import org.junit.Assert.assertTrue

internal object PluginManifestParserTestFixtures {

    fun parse(text: String) = PluginManifestParser.parse(text)

    fun success(text: String): PluginManifest {
        val result = parse(text)
        check(result is ManifestParseResult.Success) { "应解析成功: $result" }
        return result.manifest
    }

    fun errors(text: String): List<PluginError> {
        val result = parse(text)
        check(result is ManifestParseResult.Failure) { "应解析失败" }
        return result.errors
    }

    fun assertRejected(text: String, code: PluginErrorCode, detail: String? = null) {
        val found = errors(text)
        assertTrue(
            "期望 $code${detail?.let { "($it)" }.orEmpty()}，实际 $found",
            found.any { it.code == code && (detail == null || it.detail == detail) }
        )
    }

    val base = PluginFixtures.manifest(pluginApi = "^1.0.0")
}
