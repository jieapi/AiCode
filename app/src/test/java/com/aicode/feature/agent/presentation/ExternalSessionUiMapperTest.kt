package com.aicode.feature.agent.presentation

import com.aicode.feature.agent.domain.session.external.ExternalAttachmentContext
import com.aicode.feature.agent.domain.session.external.ExternalMessageBlock
import com.aicode.feature.agent.domain.session.external.ExternalSessionMessage
import com.aicode.feature.agent.domain.session.external.ExternalSessionUsage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalSessionUiMapperTest {

    private fun message(block: ExternalMessageBlock.Attachment) = ExternalSessionMessage(
        id = "m1",
        role = "user",
        blocks = listOf(ExternalMessageBlock.Text("hello"), block)
    )

    @Test
    fun attachmentWithoutReadSupportFallsBackToText() {
        val result = ExternalSessionUiMapper.toUiMessages(
            message(ExternalMessageBlock.Attachment(name = "note.txt", size = 4, id = "a1"))
        ).single()

        assertTrue(result.attachments.isEmpty())
        assertTrue(result.content.contains("[附件：note.txt]"))
    }

    @Test
    fun attachmentWithoutIdentityFallsBackToTextEvenWhenSourceSupportsRead() {
        val context = ExternalAttachmentContext(
            sourceKey = "demo:harness",
            pluginId = "demo",
            sessionId = "demo:harness|s1",
            selectionToken = "token",
            readSupported = true
        )
        val result = ExternalSessionUiMapper.toUiMessages(
            message(ExternalMessageBlock.Attachment(name = "note.txt", size = 4)),
            context
        ).single()

        assertTrue(result.attachments.isEmpty())
        assertTrue(result.content.contains("[附件：note.txt]"))
    }

    @Test
    fun attachmentWithIdentityMapsToNativeCard() {
        val context = ExternalAttachmentContext(
            sourceKey = "demo:harness",
            pluginId = "demo",
            sessionId = "demo:harness|s1",
            selectionToken = "token",
            readSupported = true
        )
        val result = ExternalSessionUiMapper.toUiMessages(
            message(
                ExternalMessageBlock.Attachment(
                    name = "note.txt",
                    mimeType = "text/plain",
                    size = 4,
                    id = "a1"
                )
            ),
            context
        ).single()

        assertEquals("hello", result.content)
        val attachment = result.attachments.single()
        assertEquals("note.txt", attachment.fileName)
        assertEquals(4L, attachment.sizeBytes)
        assertEquals("demo:harness", attachment.externalSourceKey)
        assertEquals("demo", attachment.externalPluginId)
        assertEquals("demo:harness|s1", attachment.externalSessionId)
        assertEquals("m1", attachment.externalMessageId)
        assertEquals("a1", attachment.externalAttachmentId)
        assertEquals("token", attachment.externalSelectionToken)
        assertTrue(attachment.hasExternalSource)
        assertNull(attachment.localPath.takeIf { it.isNotBlank() })
    }

    @Test
    fun assistantMessageCarriesUsageIntoUiMessage() {
        val message = ExternalSessionMessage(
            id = "m2",
            role = "assistant",
            blocks = listOf(ExternalMessageBlock.Text("done")),
            timestamp = 1L,
            usage = ExternalSessionUsage(inputTokens = 9124, outputTokens = 2, cachedInputTokens = 8192)
        )

        val result = ExternalSessionUiMapper.toUiMessages(message).single()

        assertEquals(9124, result.inputTokens)
        assertEquals(2, result.outputTokens)
        assertEquals(8192, result.cachedInputTokens)
    }
}