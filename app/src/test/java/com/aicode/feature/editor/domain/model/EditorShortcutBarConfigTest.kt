package com.aicode.feature.editor.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorShortcutBarConfigTest {

    @Test
    fun defaultConfigHasOneGroupWithActionsAndSymbols() {
        val config = EditorShortcutBarConfig.default()
        assertEquals(1, config.groups.size)

        val group = config.groups.single()
        assertEquals(EditorShortcutBarConfig.DEFAULT_GROUP_ID, group.id)
        assertEquals("", group.name)
        assertEquals(3 + EditorShortcutBarConfig.DEFAULT_SYMBOLS.size, group.items.size)
        assertEquals(
            listOf(
                EditorShortcutActionKind.CURSOR_LEFT,
                EditorShortcutActionKind.CURSOR_RIGHT,
                EditorShortcutActionKind.INDENT
            ),
            group.items.take(3).map { it.action.kind }
        )
        assertEquals(
            EditorShortcutBarConfig.DEFAULT_SYMBOLS,
            group.items.drop(3).map { it.action.text }
        )
    }

    @Test
    fun encodeAndDecodeKeepCustomGroups() {
        val config = EditorShortcutBarConfig(
            groups = listOf(
                EditorShortcutBarGroup(
                    id = "group-1",
                    name = "编辑",
                    items = listOf(
                        EditorShortcutBarItem(
                            id = "item-1",
                            title = "复制整行",
                            action = EditorShortcutAction(EditorShortcutActionKind.COPY),
                            longPressAction = EditorShortcutAction(
                                EditorShortcutActionKind.COPY_LINE
                            )
                        )
                    )
                )
            )
        )

        val decoded = EditorShortcutBarConfig.decode(EditorShortcutBarConfig.encode(config))

        assertEquals(config, decoded)
    }

    @Test
    fun legacyOrderMigratesToDefaultGroupAndSkipsHiddenItems() {
        val legacy = listOf(
            "cursor_left",
            "symbol:{",
            "symbol:}",
            "indent",
            "unknown"
        ).joinToString("\n")

        val config = EditorShortcutBarConfig.fromLegacyOrder(
            raw = legacy,
            hiddenIds = setOf("symbol:}")
        )

        val items = config?.groups?.single()?.items.orEmpty()
        assertEquals(3, items.size)
        assertEquals(
            listOf(
                EditorShortcutActionKind.CURSOR_LEFT,
                EditorShortcutActionKind.INSERT_TEXT,
                EditorShortcutActionKind.INDENT
            ),
            items.map { it.action.kind }
        )
        assertEquals("{", items[1].action.text)
        assertTrue(items.all { it.id.startsWith("legacy-") })
    }

    @Test
    fun sanitizeDropsBrokenItemsAndFixesIds() {
        val dirty = EditorShortcutBarConfig(
            groups = listOf(
                EditorShortcutBarGroup(
                    id = "",
                    name = "  编辑  ",
                    items = listOf(
                        EditorShortcutBarItem(
                            id = "blank",
                            action = EditorShortcutAction(EditorShortcutActionKind.INSERT_TEXT)
                        ),
                        EditorShortcutBarItem(
                            id = "duplicate",
                            action = EditorShortcutAction(
                                EditorShortcutActionKind.COPY,
                                text = "ignored"
                            )
                        ),
                        EditorShortcutBarItem(
                            id = "duplicate",
                            action = EditorShortcutAction(EditorShortcutActionKind.CUT)
                        )
                    )
                )
            )
        )

        val clean = dirty.sanitized()
        val group = clean.groups.single()

        assertNotEquals("", group.id)
        assertEquals("编辑", group.name)
        assertEquals(1, group.items.size)
        assertEquals(EditorShortcutActionKind.COPY, group.items.single().action.kind)
        assertEquals("", group.items.single().action.text)
    }

    @Test
    fun decodeReturnsNullForInvalidJson() {
        assertNull(EditorShortcutBarConfig.decode("{not-json"))
    }
}
