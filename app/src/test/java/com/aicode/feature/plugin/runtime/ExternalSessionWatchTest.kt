package com.aicode.feature.plugin.runtime

import com.aicode.feature.plugin.domain.PluginHostException
import com.aicode.feature.agent.domain.session.external.ExternalMessageBlock
import com.aicode.feature.agent.domain.session.external.ExternalSessionMessage
import com.aicode.feature.agent.domain.session.external.ExternalSessionWatchApply
import com.aicode.feature.agent.domain.session.external.ExternalSessionWatchEvent
import com.aicode.feature.agent.domain.session.external.ExternalSessionWatchState
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalSessionWatchTest {

    private val decoder = ExternalSessionMessageDecoder { obj ->
        val idElement = obj["id"] as? JsonPrimitive
        if (idElement == null || !idElement.isString) return@ExternalSessionMessageDecoder null
        val role = (obj["role"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: "assistant"
        val timestamp = (obj["createdAt"] as? JsonPrimitive)
            ?.takeIf { !it.isString }
            ?.longOrNull ?: 0L
        val blocks = (obj["blocks"] as? JsonArray)?.mapNotNull { element ->
            val block = element as? JsonObject ?: return@mapNotNull null
            val text = (block["text"] as? JsonPrimitive)?.content.orEmpty()
            when ((block["type"] as? JsonPrimitive)?.content) {
                "text" -> ExternalMessageBlock.Text(text)
                "reasoning" -> ExternalMessageBlock.Reasoning(text)
                else -> null
            }
        }.orEmpty()
        ExternalSessionMessage(id = idElement.content, role = role, blocks = blocks, timestamp = timestamp)
    }

    private fun message(
        id: String,
        text: String,
        role: String = "assistant",
        timestamp: Long = 1000L
    ): ExternalSessionMessage = ExternalSessionMessage(
        id = id,
        role = role,
        blocks = listOf(ExternalMessageBlock.Text(text)),
        timestamp = timestamp
    )

    private fun event(message: ExternalSessionMessage, cursor: String? = null): ExternalSessionWatchEvent =
        ExternalSessionWatchEvent(
            message = message,
            cursor = cursor?.let(::JsonPrimitive)
        )

    private fun textOf(message: ExternalSessionMessage): String =
        message.blocks.filterIsInstance<ExternalMessageBlock.Text>().joinToString("") { it.text }

    private fun eventOf(chunk: BinaryStreamChunk): ExternalSessionWatchEvent {
        val result = ExternalSessionWatchProtocol.parseChunk(chunk, decoder)
        assertTrue("expected event but got $result", result is ExternalSessionWatchParseResult.Event)
        return (result as ExternalSessionWatchParseResult.Event).event
    }

    @Test
    fun upsert_replacesSameIdInPlaceAndAppendsNewIds() {
        val state = ExternalSessionWatchState("demo.remote:harness", "s1")
        val epoch = state.beginEpoch()

        assertEquals(ExternalSessionWatchApply.ADDED, state.applyUpsert(epoch, event(message("m1", "v1"))))
        assertEquals(ExternalSessionWatchApply.ADDED, state.applyUpsert(epoch, event(message("m2", "a"))))
        assertEquals(ExternalSessionWatchApply.UPDATED, state.applyUpsert(epoch, event(message("m1", "v2"))))

        assertEquals(listOf("m1", "m2"), state.messages().map { it.id })
        assertEquals("v2", textOf(state.messages().first()))
        assertEquals(2, state.messages().size)
    }

    @Test
    fun identicalUpsert_isDuplicateAndKeepsWindowUnchanged() {
        val state = ExternalSessionWatchState("demo.remote:harness", "s1")
        val epoch = state.beginEpoch()
        state.applyUpsert(epoch, event(message("m1", "stable")))

        assertEquals(ExternalSessionWatchApply.DUPLICATE, state.applyUpsert(epoch, event(message("m1", "stable"))))
        assertEquals(1, state.messages().size)
        assertEquals("stable", textOf(state.messages().single()))
    }

    @Test
    fun missingMessageId_isInvalidAndDoesNotEnterWindow() {
        val state = ExternalSessionWatchState("demo.remote:harness", "s1")
        val epoch = state.beginEpoch()

        assertEquals(
            ExternalSessionWatchApply.INVALID,
            state.applyUpsert(epoch, event(message("", "no-id")))
        )
        assertTrue(state.messages().isEmpty())
    }

    @Test
    fun snapshot_replacesWindowAndKeepsFirstIdPosition() {
        val state = ExternalSessionWatchState("demo.remote:harness", "s1")
        val epoch = state.beginEpoch()
        state.applyUpsert(epoch, event(message("old", "stale")))

        val applied = state.applySnapshot(
            epoch = epoch,
            messages = listOf(
                message("m2", "snapshot-b"),
                message("m1", "snapshot-a"),
                message("m2", "snapshot-b2")
            ),
            watchCursor = JsonPrimitive("watch-1")
        )

        assertTrue(applied)
        assertEquals(listOf("m2", "m1"), state.messages().map { it.id })
        assertEquals("snapshot-b2", textOf(state.messages().first()))
        assertEquals(JsonPrimitive("watch-1"), state.lastCursor())
    }

    @Test
    fun snapshotWithoutWatchCursor_clearsOldCursor() {
        val state = ExternalSessionWatchState("demo.remote:harness", "s1")
        val epoch = state.beginEpoch()
        state.applyUpsert(epoch, event(message("m1", "one"), cursor = "old-cursor"))
        assertEquals(JsonPrimitive("old-cursor"), state.lastCursor())

        assertTrue(state.applySnapshot(epoch, listOf(message("m1", "snapshot")), watchCursor = null))
        assertNull(state.lastCursor())
    }

    @Test
    fun snapshotBoundary_appliesBufferedUpsertAfterSnapshotWithoutDuplicates() {
        val state = ExternalSessionWatchState("demo.remote:harness", "s1")
        val epoch = state.beginEpoch()

        assertTrue(state.applySnapshot(epoch, listOf(message("m1", "snapshot"))))
        assertEquals(
            ExternalSessionWatchApply.UPDATED,
            state.applyUpsert(epoch, event(message("m1", "accumulated"), cursor = "c1"))
        )
        assertEquals(
            ExternalSessionWatchApply.ADDED,
            state.applyUpsert(epoch, event(message("m2", "arrived-during-snapshot"), cursor = "c2"))
        )

        assertEquals(listOf("m1", "m2"), state.messages().map { it.id })
        assertEquals("accumulated", textOf(state.messages().first()))
        assertEquals(JsonPrimitive("c2"), state.lastCursor())
    }

    @Test
    fun olderPage_prependsUnknownIdsAndKeepsNewerContentForDuplicates() {
        val state = ExternalSessionWatchState("demo.remote:harness", "s1")
        val epoch = state.beginEpoch()
        state.applySnapshot(epoch, listOf(message("m1", "newer-m1"), message("m2", "m2")))

        val applied = state.applyOlderPage(
            epoch,
            listOf(message("m0", "m0"), message("m1", "stale-m1"), message("m2", "stale-m2"))
        )

        assertTrue(applied)
        assertEquals(listOf("m0", "m1", "m2"), state.messages().map { it.id })
        assertEquals("newer-m1", textOf(state.messages()[1]))
    }

    @Test
    fun snapshotPreservingExisting_keepsEarlierPagesAndWatchUpdatedBody() {
        val state = ExternalSessionWatchState("demo.remote:harness", "s1")
        val epoch = state.beginEpoch()
        state.applySnapshot(epoch, listOf(message("m2", "tail")))
        state.applyOlderPage(epoch, listOf(message("m0", "older-0"), message("m1", "older-1")))
        state.applyUpsert(epoch, event(message("m2", "watch-newer"), cursor = "c1"))

        assertTrue(
            state.applySnapshot(
                epoch,
                listOf(message("m1", "snapshot-stale-m1"), message("m2", "snapshot-stale-m2"), message("m3", "new")),
                watchCursor = JsonPrimitive("c2"),
                preserveExisting = true
            )
        )

        assertEquals(listOf("m0", "m1", "m2", "m3"), state.messages().map { it.id })
        assertEquals("snapshot-stale-m1", textOf(state.messages()[1]))
        assertEquals("watch-newer", textOf(state.messages()[2]))
        assertEquals(JsonPrimitive("c2"), state.lastCursor())
    }

    @Test
    fun replayOfSnapshotCursor_doesNotRollBackSnapshotBody() {
        val state = ExternalSessionWatchState("demo.remote:harness", "s1")
        val epoch = state.beginEpoch()
        state.applySnapshot(
            epoch,
            listOf(message("m1", "snapshot-newer")),
            watchCursor = JsonPrimitive("c10")
        )

        assertEquals(
            ExternalSessionWatchApply.REPLAYED,
            state.applyUpsert(epoch, event(message("m1", "stale-replay"), cursor = "c10"))
        )
        assertEquals("snapshot-newer", textOf(state.messages().single()))
    }

    @Test
    fun passiveBudget_overBudgetLeavesWindowAndCursorUntouched() {
        val state = ExternalSessionWatchState(
            "demo.remote:harness",
            "s1",
            maxPassiveUpdates = 2,
            maxPassiveChars = 1024 * 1024
        )
        val epoch = state.beginEpoch()

        assertEquals(ExternalSessionWatchApply.ADDED, state.applyUpsert(epoch, event(message("m1", "v1"), cursor = "c1")))
        assertEquals(
            ExternalSessionWatchApply.UPDATED,
            state.applyUpsert(epoch, event(message("m1", "accumulated"), cursor = "c2"))
        )
        assertEquals(
            ExternalSessionWatchApply.OVER_BUDGET,
            state.applyUpsert(epoch, event(message("m2", "third-update"), cursor = "c3"))
        )

        assertEquals(listOf("m1"), state.messages().map { it.id })
        assertEquals("accumulated", textOf(state.messages().single()))
        assertEquals(JsonPrimitive("c2"), state.lastCursor())

        assertTrue(state.applySnapshot(epoch, listOf(message("m1", "snapshot")), watchCursor = JsonPrimitive("c4")))
        assertEquals(
            ExternalSessionWatchApply.ADDED,
            state.applyUpsert(epoch, event(message("m2", "after-snapshot"), cursor = "c5"))
        )
    }

    @Test
    fun olderPage_doesNotConsumePassiveBudget() {
        val state = ExternalSessionWatchState(
            "demo.remote:harness",
            "s1",
            maxPassiveUpdates = 1,
            maxPassiveChars = 1024 * 1024
        )
        val epoch = state.beginEpoch()
        state.applySnapshot(epoch, listOf(message("m2", "tail")))

        assertTrue(
            state.applyOlderPage(
                epoch,
                listOf(message("m0", "older-0"), message("m1", "older-1"), message("m2", "stale"))
            )
        )
        assertEquals(listOf("m0", "m1", "m2"), state.messages().map { it.id })
        assertEquals("tail", textOf(state.messages().last()))

        assertEquals(
            ExternalSessionWatchApply.UPDATED,
            state.applyUpsert(epoch, event(message("m2", "live-update"), cursor = "c1"))
        )
        assertEquals(
            ExternalSessionWatchApply.OVER_BUDGET,
            state.applyUpsert(epoch, event(message("m3", "live-new"), cursor = "c2"))
        )
    }

    @Test
    fun replayedCursor_doesNotRollBackUpdatedBody() {
        val state = ExternalSessionWatchState("demo.remote:harness", "s1")
        val epoch = state.beginEpoch()
        state.applyUpsert(epoch, event(message("m1", "v1"), cursor = "c1"))
        state.applyUpsert(epoch, event(message("m1", "accumulated"), cursor = "c2"))

        assertEquals(
            ExternalSessionWatchApply.REPLAYED,
            state.applyUpsert(epoch, event(message("m1", "v1"), cursor = "c1"))
        )
        assertEquals("accumulated", textOf(state.messages().single()))
        assertEquals(JsonPrimitive("c2"), state.lastCursor())
    }

    @Test
    fun reconnect_replaysSameIdsWithoutDuplicatingAndRestoresLastCursor() {
        val state = ExternalSessionWatchState("demo.remote:harness", "s1")
        val epoch = state.beginEpoch()
        state.applyUpsert(epoch, event(message("m1", "one"), cursor = "c1"))
        state.applyUpsert(epoch, event(message("m2", "two"), cursor = "c2"))
        assertEquals(JsonPrimitive("c2"), state.lastCursor())

        assertEquals(
            ExternalSessionWatchApply.DUPLICATE,
            state.applyUpsert(epoch, event(message("m1", "one"), cursor = "c1"))
        )
        assertEquals(
            ExternalSessionWatchApply.DUPLICATE,
            state.applyUpsert(epoch, event(message("m2", "two"), cursor = "c2"))
        )

        assertEquals(listOf("m1", "m2"), state.messages().map { it.id })
        assertEquals(JsonPrimitive("c2"), state.lastCursor())
    }

    @Test
    fun cancel_rejectsLateSnapshotAndChunksUntilANewEpochStarts() {
        val state = ExternalSessionWatchState("demo.remote:harness", "s1")
        val oldEpoch = state.beginEpoch()
        state.applyUpsert(oldEpoch, event(message("m1", "before-cancel")))

        state.invalidate()

        assertFalse(state.applySnapshot(oldEpoch, listOf(message("late", "late"))))
        assertEquals(
            ExternalSessionWatchApply.STALE,
            state.applyUpsert(oldEpoch, event(message("late", "late")))
        )
        assertEquals(listOf("m1"), state.messages().map { it.id })

        val newEpoch = state.beginEpoch()
        assertEquals(
            ExternalSessionWatchApply.STALE,
            state.applyUpsert(oldEpoch, event(message("late", "late")))
        )
        assertEquals(
            ExternalSessionWatchApply.ADDED,
            state.applyUpsert(newEpoch, event(message("fresh", "fresh")))
        )
    }

    @Test
    fun sessionSwitchBackToA_dropsChunksFromThePreviousRun() {
        val stateA = ExternalSessionWatchState("demo.remote:harness", "a")
        val firstA = stateA.beginEpoch()
        stateA.applyUpsert(firstA, event(message("a1", "old-a"), cursor = "a-c1"))

        stateA.invalidate()
        val stateB = ExternalSessionWatchState("demo.remote:harness", "b")
        val epochB = stateB.beginEpoch()
        stateB.applyUpsert(epochB, event(message("b1", "b")))

        assertEquals(
            ExternalSessionWatchApply.STALE,
            stateA.applyUpsert(firstA, event(message("a2", "late-a"), cursor = "a-c2"))
        )

        val secondA = stateA.beginEpoch()
        stateA.applySnapshot(secondA, listOf(message("a1", "reloaded-a")), watchCursor = JsonPrimitive("a-c3"))
        assertEquals("reloaded-a", textOf(stateA.messages().single()))
        assertEquals(JsonPrimitive("a-c3"), stateA.lastCursor())
        assertEquals(listOf("b1"), stateB.messages().map { it.id })
    }

    @Test
    fun protocol_parsesUpsertChunksAndKeepsNextCursorSeparateFromWatchCursor() {
        val chunk = BinaryStreamChunk(
            meta = buildJsonObject {
                put("type", "upsert")
                put("cursor", buildJsonObject { put("seq", 7) })
                put(
                    "message",
                    buildJsonObject {
                        put("id", "m1")
                        put("role", "assistant")
                        put("createdAt", 1700000000000L)
                        put(
                            "blocks",
                            buildJsonArray {
                                add(buildJsonObject { put("type", "text"); put("text", "hello") })
                            }
                        )
                    }
                )
            }
        )

        val parsed = eventOf(chunk)
        assertEquals("m1", parsed.message.id)
        assertEquals(1700000000000L, parsed.message.timestamp)
        assertEquals("hello", textOf(parsed.message))
        assertEquals(buildJsonObject { put("seq", 7) }, parsed.cursor)

        assertIgnored("terminal", BinaryStreamChunk(
            meta = buildJsonObject {
                put("type", "upsert")
                put("message", buildJsonObject { put("id", "m1") })
            },
            terminal = true
        ))
        assertIgnored("empty", BinaryStreamChunk())
        assertIgnored("unsupported_type", BinaryStreamChunk(
            meta = buildJsonObject { put("type", "heartbeat") }
        ))
        assertIgnored("message_missing", BinaryStreamChunk(
            meta = buildJsonObject { put("type", "upsert") }
        ))
        assertIgnored("message_invalid", BinaryStreamChunk(
            meta = buildJsonObject {
                put("type", "upsert")
                put("message", buildJsonObject { put("role", "assistant") })
            }
        ))
        assertIgnored("type_missing", BinaryStreamChunk(
            meta = buildJsonObject {
                put("message", buildJsonObject { put("id", "m1") })
            }
        ))
        assertIgnored("message_id_missing", BinaryStreamChunk(
            meta = buildJsonObject {
                put("type", "upsert")
                put("message", buildJsonObject { put("id", " "); put("role", "assistant") })
            }
        ))
        assertIgnored("cursor_too_large", BinaryStreamChunk(
            meta = buildJsonObject {
                put("type", "upsert")
                put("cursor", JsonPrimitive("x".repeat(ExternalSessionWatchProtocol.MAX_CURSOR_JSON_CHARS + 1)))
                put("message", buildJsonObject { put("id", "m1") })
            }
        ))

        val page = buildJsonObject {
            put("nextCursor", JsonPrimitive("older-page"))
            put("watchCursor", buildJsonObject { put("seq", 9) })
        }
        assertEquals(
            buildJsonObject { put("seq", 9) },
            ExternalSessionWatchProtocol.readWatchCursor(page)
        )
        assertNull(
            ExternalSessionWatchProtocol.readWatchCursor(
                buildJsonObject { put("nextCursor", JsonPrimitive("older-page")) }
            )
        )
        assertNull(
            ExternalSessionWatchProtocol.readWatchCursor(
                buildJsonObject {
                    put("watchCursor", JsonPrimitive("x".repeat(ExternalSessionWatchProtocol.MAX_CURSOR_JSON_CHARS + 1)))
                }
            )
        )
    }

    @Test
    fun unavailableErrorsFallBackOnceAndTransientErrorsBackOff() {
        assertTrue(
            ExternalSessionWatchProtocol.shouldFallBackToHistory(
                PluginIpcUnavailableException("ipc missing")
            )
        )
        assertTrue(
            ExternalSessionWatchProtocol.shouldFallBackToHistory(
                PluginProcessException("HANDLER_NOT_FOUND", "missing")
            )
        )
        assertTrue(
            ExternalSessionWatchProtocol.shouldFallBackToHistory(
                PluginHostException("UNSUPPORTED_OPERATION", "missing")
            )
        )
        assertFalse(
            ExternalSessionWatchProtocol.shouldFallBackToHistory(
                PluginProcessException("PLUGIN_EXITED", "gone")
            )
        )

        assertEquals(0L, ExternalSessionWatchRetry.backoffMs(0))
        assertEquals(1_000L, ExternalSessionWatchRetry.backoffMs(1))
        assertEquals(2_000L, ExternalSessionWatchRetry.backoffMs(2))
        assertEquals(30_000L, ExternalSessionWatchRetry.backoffMs(10))
    }

    @Test
    fun buildArgs_passesOpaqueAfterCursorOnly() {
        val args = ExternalSessionWatchProtocol.buildArgs(
            sourceId = "harness",
            sourceKey = "demo.remote:harness",
            sessionId = "s1",
            afterCursor = JsonPrimitive("c9")
        )
        assertEquals("harness", (args["sourceId"] as JsonPrimitive).content)
        assertEquals("s1", (args["sessionId"] as JsonPrimitive).content)
        assertEquals(JsonPrimitive("c9"), args["afterCursor"])

        val noCursor = ExternalSessionWatchProtocol.buildArgs("harness", "demo.remote:harness", "s1")
        assertFalse(noCursor.containsKey("afterCursor"))
    }

    private fun assertIgnored(reason: String, chunk: BinaryStreamChunk) {
        val result = ExternalSessionWatchProtocol.parseChunk(chunk, decoder)
        assertTrue("expected ignored but got $result", result is ExternalSessionWatchParseResult.Ignored)
        assertEquals(reason, (result as ExternalSessionWatchParseResult.Ignored).ignoredReason)
    }
}