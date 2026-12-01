package com.aicove.feature.agent.domain.provider

import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response

class ThinkingSignatureErrorTest {

    private val sourceIds = List(30) { "m$it" }

    @Test
    fun parses_message_position_and_maps_to_source_id() {
        val body = """{"error":{"type":"invalid_request_error","message":"messages.19.content.0: Invalid `signature` in `thinking` block (request_id: chatcmpl-x)"}}"""

        val error = thinkingSignatureError(body, sourceIds)

        assertNotNull(error)
        assertEquals("m19", error!!.fromMessageId)
    }

    @Test
    fun falls_back_to_strip_all_when_upstream_masks_position() {
        val body = """{"error":{"message":"***.***.content.0: Invalid `signature` in `thinking` block"}}"""

        val error = thinkingSignatureError(body, sourceIds)

        assertNotNull(error)
        assertNull(error!!.fromMessageId)
    }

    @Test
    fun keeps_original_exception_as_cause() {
        val body = """messages.1.content.0: Invalid `signature` in `thinking` block"""
        val origin = RuntimeException("HTTP 400")

        val error = thinkingSignatureError(body, sourceIds, origin)

        assertSame(origin, error!!.cause)
    }

    @Test
    fun maps_http_400_signature_error_without_losing_cause() {
        val body = """{"error":{"message":"messages.2.content.0: Invalid `signature` in `thinking` block"}}"""
        val http = HttpException(Response.error<Any>(400, body.toResponseBody(null)))

        val error = http.asThinkingSignatureInvalid(sourceIds)

        assertNotNull(error)
        assertEquals("m2", error!!.fromMessageId)
        assertSame(http, error.cause)
    }

    @Test
    fun ignores_other_400_bodies() {
        val body = """{"error":{"message":"thinking.type.disabled is not supported for this model"}}"""

        assertNull(thinkingSignatureError(body, sourceIds))
    }

    @Test
    fun falls_back_when_index_out_of_range() {
        val body = """messages.999.content.0: Invalid `signature` in `thinking` block"""

        val error = thinkingSignatureError(body, sourceIds)

        assertNotNull(error)
        assertNull(error!!.fromMessageId)
    }
}