package com.aicode.feature.plugin.presentation

import com.aicode.core.plugin.PluginTextEdit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class PluginUiActionRunnerTest {

    @Test
    fun nonObjectResultHasNoEdits() {
        assertEquals(emptyList<PluginTextEdit>(), parsePluginUiEdits(null))
        assertEquals(emptyList<PluginTextEdit>(), parsePluginUiEdits(JsonPrimitive("text")))
    }

    @Test
    fun missingOrNullEditsFieldHasNoEdits() {
        assertEquals(emptyList<PluginTextEdit>(), parsePluginUiEdits(buildJsonObject { put("message", "ok") }))
        assertEquals(
            emptyList<PluginTextEdit>(),
            parsePluginUiEdits(buildJsonObject { put("edits", JsonNull) })
        )
    }

    @Test
    fun validEditsAreParsedInOrder() {
        val result = buildJsonObject {
            put("message", "done")
            put("edits", JsonArray(listOf(edit(1, 1, 1, 5, "hello"), edit(3, 2, 4, 1, ""))))
        }

        assertEquals(
            listOf(PluginTextEdit(1, 1, 1, 5, "hello"), PluginTextEdit(3, 2, 4, 1, "")),
            parsePluginUiEdits(result)
        )
    }

    @Test
    fun editsFieldOfWrongTypeIsRejected() {
        assertNull(parsePluginUiEdits(buildJsonObject { put("edits", JsonPrimitive("x")) }))
        assertNull(
            parsePluginUiEdits(
                buildJsonObject { put("edits", JsonArray(listOf(JsonPrimitive(1)))) }
            )
        )
    }

    @Test
    fun stringLineNumbersAreRejected() {
        val result = buildJsonObject {
            put(
                "edits",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("startLine", JsonPrimitive("1"))
                            put("startColumn", JsonPrimitive(1))
                            put("endLine", JsonPrimitive(1))
                            put("endColumn", JsonPrimitive(2))
                            put("newText", "a")
                        }
                    )
                )
            )
        }

        assertNull(parsePluginUiEdits(result))
    }

    @Test
    fun nonPositiveOrReversedRangeIsRejected() {
        val zeroBased = buildJsonObject { put("edits", JsonArray(listOf(edit(0, 1, 1, 2, "a")))) }
        val reversed = buildJsonObject { put("edits", JsonArray(listOf(edit(2, 1, 1, 9, "a")))) }
        val sameLineReversed = buildJsonObject { put("edits", JsonArray(listOf(edit(1, 5, 1, 2, "a")))) }

        assertNull(parsePluginUiEdits(zeroBased))
        assertNull(parsePluginUiEdits(reversed))
        assertNull(parsePluginUiEdits(sameLineReversed))
    }

    @Test
    fun tooManyEditsAreRejected() {
        val result = buildJsonObject {
            put("edits", JsonArray(List(101) { edit(1, 1, 1, 2, "a") }))
        }

        assertNull(parsePluginUiEdits(result))
    }

    private fun edit(startLine: Int, startColumn: Int, endLine: Int, endColumn: Int, newText: String): JsonObject =
        buildJsonObject {
            put("startLine", startLine)
            put("startColumn", startColumn)
            put("endLine", endLine)
            put("endColumn", endColumn)
            put("newText", newText)
        }
}
