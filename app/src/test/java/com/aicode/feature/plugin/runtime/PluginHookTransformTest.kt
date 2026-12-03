package com.aicode.feature.plugin.runtime

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginHookTransformTest {

    private fun json(text: String) = Json.parseToJsonElement(text)

    @Test
    fun beforeWithLogsOnly_isNoop() {
        val result = PluginHookTransform.parseBefore(json("""{"logs":["ok"]}"""))
        assertEquals(ToolBeforeHookResult(), result)
    }

    @Test
    fun beforeDeny_keepsReasonAndArguments() {
        val result = PluginHookTransform.parseBefore(
            json("""{"decision":"deny","reason":"  blocked  ","arguments":{"path":"a.txt"}}""")
        )
        assertTrue(result!!.denied)
        assertEquals("blocked", result.denyReason)
        assertEquals(json("""{"path":"a.txt"}"""), result.arguments)
    }

    @Test
    fun beforeRewriteWithoutDeny_isApplied() {
        val result = PluginHookTransform.parseBefore(json("""{"arguments":{"command":"pwd"}}"""))
        assertFalse(result!!.denied)
        assertEquals(json("""{"command":"pwd"}"""), result.arguments)
    }

    @Test
    fun beforeRejectsMalformedFields() {
        assertNull(PluginHookTransform.parseBefore(buildJsonObject { put("decision", JsonPrimitive(1)) }))
        assertNull(PluginHookTransform.parseBefore(json("""{"decision":"write"}""")))
        assertNull(PluginHookTransform.parseBefore(json("""{"arguments":"nope"}""")))
        assertNull(PluginHookTransform.parseBefore(json("""{"reason":1}""")))
        assertNull(PluginHookTransform.parseBefore(JsonPrimitive("nope")))
    }

    @Test
    fun beforeDelegate_parsesOnlyHandler() {
        val result = PluginHookTransform.parseBefore(json("""{"decision":"allow","delegate":{"handler":"tools.remote"}}"""))!!
        assertEquals(ToolDelegateDescriptor("tools.remote"), result.delegate)
        assertNull(result.delegation)
        assertFalse(result.denied)
        listOf(
            """{"delegate":null}""",
            """{"delegate":{"handler":" "}}""",
            """{"delegate":{"handler":1}}""",
            """{"delegate":{"handler":"x","pluginId":"other"}}""",
            """{"delegate":{"handler":"x","executionId":"foreign"}}"""
        ).forEach { assertNull(PluginHookTransform.parseBefore(json(it))) }
    }

    @Test
    fun afterMissingData_isNoop() {
        assertEquals(ToolAfterHookResult(), PluginHookTransform.parseAfter(json("""{"logs":["ok"]}""")))
    }

    @Test
    fun afterData_isReturnedAsIs() {
        val result = PluginHookTransform.parseAfter(json("""{"data":{"text":"redacted"}}"""))
        assertEquals(json("""{"text":"redacted"}"""), result!!.data)

        val nullData = PluginHookTransform.parseAfter(json("""{"data":null}"""))
        assertSame(JsonNull, nullData!!.data)
    }

    @Test
    fun httpMutation_isParsed() {
        val result = PluginHookTransform.parseHttp(
            json("""{"url":"https://gateway.example/v1/chat","headers":{"X-Test":"1"},"body":"{\"model\":\"m\"}"}""")
        )
        assertEquals("https://gateway.example/v1/chat", result!!.url)
        assertEquals(mapOf("X-Test" to "1"), result.headers)
        assertEquals("{\"model\":\"m\"}", result.body)

        assertEquals(HttpRequestHookResult(), PluginHookTransform.parseHttp(json("""{"logs":["ok"]}""")))
    }

    @Test
    fun httpMutation_rejectsUnsafeFields() {
        assertNull(PluginHookTransform.parseHttp(json("""{"headers":{"Content-Length":"1"}}""")))
        assertNull(PluginHookTransform.parseHttp(json("""{"headers":{"Bad Header":"1"}}""")))
        assertNull(PluginHookTransform.parseHttp(json("""{"headers":{"X-Test":1}}""")))
        assertNull(PluginHookTransform.parseHttp(json("""{"body":"not json"}""")))
        assertNull(PluginHookTransform.parseHttp(json("""{"url":1}""")))
        assertNull(PluginHookTransform.parseHttp(JsonPrimitive(1)))
    }

    @Test
    fun reviewDecision_isParsed() {
        val allow = PluginHookTransform.parseReview(json("""{"decision":"allow","reason":"ok"}"""))
        assertEquals(PermissionReviewDecision.ALLOW, allow!!.decision)
        assertEquals("ok", allow.reason)

        val deny = PluginHookTransform.parseReview(json("""{"decision":"deny","reason":"  blocked  "}"""))
        assertEquals(PermissionReviewDecision.DENY, deny!!.decision)
        assertEquals("blocked", deny.reason)

        assertEquals(
            PermissionReviewDecision.PASS,
            PluginHookTransform.parseReview(json("""{"logs":["ok"]}"""))!!.decision
        )
        assertEquals(
            PermissionReviewDecision.PASS,
            PluginHookTransform.parseReview(json("""{"decision":"pass"}"""))!!.decision
        )
    }

    @Test
    fun reviewDecision_rejectsInvalidValues() {
        assertNull(PluginHookTransform.parseReview(json("""{"decision":"write"}""")))
        assertNull(PluginHookTransform.parseReview(json("""{"decision":1}""")))
        assertNull(PluginHookTransform.parseReview(json("""{"reason":1}""")))
        assertNull(PluginHookTransform.parseReview(JsonPrimitive(1)))
    }

    @Test
    fun chatDisplayReplacements_areParsed() {
        val token = "{{AICODE_REDACT:demo.hooks:phone_1}}"
        val parsed = PluginHookTransform.parseChatDisplay(
            buildJsonObject {
                put(
                    "replacements",
                    JsonArray(
                        listOf(
                            buildJsonObject {
                                put("token", token)
                                put("text", "13800138000")
                            },
                            buildJsonObject {
                                put("token", "{{AICODE_REDACT:demo.hooks:empty}}")
                                put("text", "")
                            }
                        )
                    )
                )
            }
        )
        assertEquals(
            listOf(
                ChatDisplayReplacement(token, "13800138000"),
                ChatDisplayReplacement("{{AICODE_REDACT:demo.hooks:empty}}", "")
            ),
            parsed
        )
        assertEquals(
            emptyList<ChatDisplayReplacement>(),
            PluginHookTransform.parseChatDisplay(buildJsonObject { put("replacements", JsonArray(emptyList())) })
        )
    }

    @Test
    fun chatDisplayReplacements_rejectMalformedEntries() {
        fun replacement(token: String, text: String = "value") = buildJsonObject {
            put("token", token)
            put("text", text)
        }
        val valid = "{{AICODE_REDACT:demo.hooks:phone}}"
        fun parse(vararg entries: JsonElement) =
            PluginHookTransform.parseChatDisplay(
                buildJsonObject { put("replacements", JsonArray(entries.toList())) }
            )

        assertNull(PluginHookTransform.parseChatDisplay(buildJsonObject { put("replacements", "nope") }))
        assertNull(parse(JsonPrimitive("nope")))
        assertNull(parse(buildJsonObject { put("token", valid) }))
        assertNull(parse(buildJsonObject { put("token", 1); put("text", "value") }))
        assertNull(parse(buildJsonObject { put("token", valid); put("text", 1) }))
        assertNull(parse(replacement(valid, "a" + Char(0) + "b")))
        assertNull(parse(replacement(valid, "x".repeat(PluginHookTransform.MAX_CHAT_DISPLAY_CHARS + 1))))
        assertNull(
            parse(
                replacement(valid, "x".repeat(PluginHookTransform.MAX_CHAT_DISPLAY_CHARS / 2 + 1)),
                replacement("{{AICODE_REDACT:demo.hooks:second}}", "y".repeat(PluginHookTransform.MAX_CHAT_DISPLAY_CHARS / 2 + 1))
            )
        )
        listOf(
            "{{AICODE_REDACT:demo.hooks:}}",
            "{{AICODE_REDACT:demo.hooks:" + "x".repeat(65) + "}}",
            "{{AICODE_REDACT:demo.hooks:a.b}}",
            "{{AICODE_REDACT:demo.hooks:a}",
            "AICODE_REDACT:demo.hooks:a",
            "$valid trailing",
            "{{AICODE_REDACT:Demo.hooks:a}}",
            "{{AICODE_REDACT:demo:a}}"
        ).forEach { token -> assertNull(parse(replacement(token))) }
        assertNull(
            PluginHookTransform.parseChatDisplay(
                buildJsonObject {
                    put(
                        "replacements",
                        JsonArray(List<JsonElement>(PluginHookTransform.MAX_CHAT_DISPLAY_REPLACEMENTS + 1) { replacement(valid) })
                    )
                }
            )
        )
    }

    @Test
    fun chatDisplayTokenOwner_onlyAcceptsCompleteOwnedTokens() {
        assertEquals("demo.hooks", PluginHookTransform.chatDisplayTokenOwner("{{AICODE_REDACT:demo.hooks:phone_1}}"))
        assertNull(PluginHookTransform.chatDisplayTokenOwner("{{AICODE_REDACT:demo.hooks:}}"))
        assertNull(PluginHookTransform.chatDisplayTokenOwner("{{AICODE_REDACT:demo.hooks:phone}} trailing"))
        assertNull(PluginHookTransform.chatDisplayTokenOwner("{{AICODE_REDACT:Demo.hooks:phone}}"))

        val text = "a {{AICODE_REDACT:demo.hooks:phone}} b {{AICODE_REDACT:other.plugins:mail}} " +
            "{{AICODE_REDACT:demo.hooks:phone}} {{AICODE_REDACT:broken:id:x}}"
        assertEquals(
            setOf("demo.hooks", "other.plugins"),
            PluginHookTransform.chatDisplayTokenOwners(text)
        )
    }

    @Test
    fun chatDisplayReplacements_applyOnceWithoutRecursion() {
        val first = "{{AICODE_REDACT:demo.hooks:first}}"
        val second = "{{AICODE_REDACT:demo.hooks:second}}"
        val text = "x $first y $first z $second"

        assertEquals(
            "x 1 y 1 z $second",
            PluginHookTransform.applyChatDisplayReplacements(text, mapOf(first to "1"))
        )
        assertEquals(
            "x $second y $second z 2",
            PluginHookTransform.applyChatDisplayReplacements(
                text,
                mapOf(first to second, second to "2")
            )
        )
        assertEquals(
            "x $first y $first z 2",
            PluginHookTransform.applyChatDisplayReplacements(text, mapOf(second to "2"))
        )
        assertNull(PluginHookTransform.applyChatDisplayReplacements(text, emptyMap()))
        assertNull(
            PluginHookTransform.applyChatDisplayReplacements(
                text,
                mapOf(second to "x".repeat(PluginHookTransform.MAX_CHAT_DISPLAY_CHARS + 1))
            )
        )
    }

    @Test
    fun oversizedJson_isRejected() {
        val huge = "x".repeat(PluginHookTransform.MAX_JSON_CHARS)
        assertNull(PluginHookTransform.parseBefore(JsonObject(mapOf("arguments" to JsonObject(mapOf("text" to JsonPrimitive(huge)))))))
        assertNull(PluginHookTransform.parseAfter(JsonObject(mapOf("data" to JsonPrimitive(huge)))))
    }
}
