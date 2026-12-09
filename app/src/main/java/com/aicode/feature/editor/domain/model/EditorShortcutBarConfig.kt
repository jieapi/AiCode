package com.aicode.feature.editor.domain.model

import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 快捷栏按键可执行的动作；[EditorShortcutAction.text] 仅 [INSERT_TEXT] 使用。 */
@Serializable
enum class EditorShortcutActionKind {
    INSERT_TEXT,
    CURSOR_LEFT,
    CURSOR_RIGHT,
    CURSOR_UP,
    CURSOR_DOWN,
    LINE_START,
    LINE_END,
    DOC_START,
    DOC_END,
    SELECT_ALL,
    UNDO,
    REDO,
    INDENT,
    UNINDENT,
    COPY,
    CUT,
    PASTE,
    COPY_LINE,
    CUT_LINE,
    DUPLICATE_LINE,
    DELETE_LINE,
    CLEAR_LINE
}

@Serializable
data class EditorShortcutAction(
    val kind: EditorShortcutActionKind,
    val text: String = ""
)

@Serializable
data class EditorShortcutBarItem(
    val id: String,
    /** null 表示标题跟随动作名称本地化。 */
    val title: String? = null,
    val action: EditorShortcutAction,
    val longPressAction: EditorShortcutAction? = null
)

@Serializable
data class EditorShortcutBarGroup(
    val id: String,
    /** 空字符串表示内置「默认」分组，展示时按当前语言取默认名。 */
    val name: String,
    val items: List<EditorShortcutBarItem> = emptyList()
)

/** 编辑器底部快捷功能栏配置：多分组，每组一串可增删排序的按键。 */
@Serializable
data class EditorShortcutBarConfig(
    val version: Int = CURRENT_VERSION,
    val groups: List<EditorShortcutBarGroup> = listOf(defaultGroup())
) {
    fun groupById(id: String?): EditorShortcutBarGroup? =
        groups.firstOrNull { it.id == id } ?: groups.firstOrNull()

    /** 丢弃损坏项、补齐 id、保证至少一个分组；读取与写入前都经过这里。 */
    fun sanitized(): EditorShortcutBarConfig {
        val cleanedGroups = groups.mapNotNull { group ->
            val groupId = group.id.ifBlank { UUID.randomUUID().toString() }
            val items = group.items.mapNotNull { item ->
                val itemId = item.id.ifBlank { UUID.randomUUID().toString() }
                val action = item.action.sanitized() ?: return@mapNotNull null
                item.copy(
                    id = itemId,
                    title = item.title?.trim()?.takeIf { it.isNotEmpty() },
                    action = action,
                    longPressAction = item.longPressAction?.sanitized()
                )
            }.distinctBy { it.id }
            EditorShortcutBarGroup(
                id = groupId,
                name = group.name.trim(),
                items = items
            )
        }.distinctBy { it.id }
        return copy(
            version = CURRENT_VERSION,
            groups = cleanedGroups.ifEmpty { listOf(defaultGroup()) }
        )
    }

    companion object {
        const val CURRENT_VERSION = 1
        const val DEFAULT_GROUP_ID = "default"

        val DEFAULT_SYMBOLS = listOf(
            "{", "}", "(", ")", "[", "]", "<", ">",
            "=", "+", "-", "*", "/", "\\",
            ";", ":", ",", ".", "_", "\"", "'", "`",
            "|", "&", "!", "?", "@", "#", "$", "%"
        )

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        fun defaultGroup(): EditorShortcutBarGroup {
            val actions = listOf(
                Triple("cursor-left", EditorShortcutActionKind.CURSOR_LEFT, ""),
                Triple("cursor-right", EditorShortcutActionKind.CURSOR_RIGHT, ""),
                Triple("indent", EditorShortcutActionKind.INDENT, "")
            ).map { (key, kind, text) ->
                EditorShortcutBarItem(
                    id = "default-$key",
                    action = EditorShortcutAction(kind, text)
                )
            }
            val symbols = DEFAULT_SYMBOLS.mapIndexed { index, symbol ->
                EditorShortcutBarItem(
                    id = "default-symbol-$index",
                    action = EditorShortcutAction(EditorShortcutActionKind.INSERT_TEXT, symbol)
                )
            }
            return EditorShortcutBarGroup(
                id = DEFAULT_GROUP_ID,
                name = "",
                items = actions + symbols
            )
        }

        fun default(): EditorShortcutBarConfig = EditorShortcutBarConfig()

        fun decode(raw: String?): EditorShortcutBarConfig? {
            if (raw.isNullOrBlank()) return null
            return runCatching { json.decodeFromString<EditorShortcutBarConfig>(raw) }
                .getOrNull()
                ?.sanitized()
        }

        fun encode(config: EditorShortcutBarConfig): String =
            json.encodeToString(EditorShortcutBarConfig.serializer(), config.sanitized())

        /**
         * 上一版单分组快捷栏（`symbol_bar_order` + `symbol_bar_hidden_ids`）迁移为「默认」分组。
         * 没有旧顺序时返回 null，交给默认配置兜底。
         */
        fun fromLegacyOrder(raw: String?, hiddenIds: Set<String>): EditorShortcutBarConfig? {
            if (raw.isNullOrBlank()) return null
            val items = raw.lineSequence()
                .mapNotNull { legacyItem(it, hiddenIds) }
                .distinctBy { it.id }
                .toList()
            return EditorShortcutBarConfig(
                groups = listOf(
                    EditorShortcutBarGroup(
                        id = DEFAULT_GROUP_ID,
                        name = "",
                        items = items
                    )
                )
            )
        }

        private fun legacyItem(id: String, hiddenIds: Set<String>): EditorShortcutBarItem? {
            if (id in hiddenIds) return null
            val action = when (id) {
                "cursor_left" -> EditorShortcutAction(EditorShortcutActionKind.CURSOR_LEFT)
                "cursor_right" -> EditorShortcutAction(EditorShortcutActionKind.CURSOR_RIGHT)
                "indent" -> EditorShortcutAction(EditorShortcutActionKind.INDENT)
                else -> {
                    if (!id.startsWith("symbol:")) return null
                    val text = id.removePrefix("symbol:")
                    if (text !in DEFAULT_SYMBOLS) return null
                    EditorShortcutAction(EditorShortcutActionKind.INSERT_TEXT, text)
                }
            }
            return EditorShortcutBarItem(id = "legacy-$id", action = action)
        }
    }
}

private fun EditorShortcutAction.sanitized(): EditorShortcutAction? = when (kind) {
    EditorShortcutActionKind.INSERT_TEXT -> text.takeIf { it.isNotEmpty() }?.let { copy(text = it) }
    else -> copy(text = "")
}
