package com.aicode.feature.editor.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.aicode.core.datastore.preferencesCorruptionHandler
import com.aicode.core.theme.ThemePackEditor
import com.aicode.core.theme.ThemePackSlot
import com.aicode.feature.editor.domain.model.EditorShortcutBarConfig
import com.aicode.feature.editor.domain.model.EditorShortcutBarGroup
import com.aicode.feature.editor.domain.model.EditorThemePreset
import com.aicode.feature.settings.data.repository.ThemePackRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import javax.inject.Inject
import javax.inject.Singleton

private val Context.editorSettingsDataStore by preferencesDataStore(
    name = "editor_prefs",
    corruptionHandler = preferencesCorruptionHandler
)

const val MIN_EDITOR_FONT_SIZE_SP = 10
const val MAX_EDITOR_FONT_SIZE_SP = 28
const val DEFAULT_EDITOR_FONT_SIZE_SP = 14

/** 编辑器可持久化的显示设置。 */
data class EditorSettings(
    val fontSizeSp: Int = DEFAULT_EDITOR_FONT_SIZE_SP,
    val wordWrap: Boolean = false,
    val showIndentGuide: Boolean = true,
    val showWrapArrow: Boolean = false,
    val showWhitespace: Boolean = false,
    val completionEnabled: Boolean = true,
    /** 是否为支持的语言启动本地 LSP；首次读取 DataStore 前 [loaded] 为 false。 */
    val lspEnabled: Boolean = true,
    val themeId: String = EditorThemePreset.FOLLOW_APP.id,
    /** 当前主题包对编辑器配色的覆盖；选择内置预设后清空。 */
    val packThemeName: String? = null,
    val packEditorTheme: ThemePackEditor? = null,
    /** 快捷功能栏的多分组配置；读取失败或首次使用时为默认配置。 */
    val shortcutBarConfig: EditorShortcutBarConfig = EditorShortcutBarConfig.default(),
    /** 当前展示的分组 id；指向不存在的分组时回落到第一组。 */
    val activeShortcutGroupId: String? = null,
    /** 已读到真实持久化值；false 表示仍是内存默认值，UI 不应据此启动 LSP。 */
    val loaded: Boolean = false
) {
    val theme: EditorThemePreset
        get() = EditorThemePreset.findById(themeId)

    val activeShortcutGroup: EditorShortcutBarGroup
        get() = shortcutBarConfig.groupById(activeShortcutGroupId) ?: shortcutBarConfig.groups.first()

    val shortcutBarItemCount: Int
        get() = shortcutBarConfig.groups.sumOf { it.items.size }
}

/** 持久化编辑器的显示、补全与配色偏好，跨会话保留。 */
@Singleton
class EditorSettingsRepository @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val themePacks: ThemePackRepository
) {
    private companion object {
        val FONT_SIZE_KEY = intPreferencesKey("font_size_sp")
        val WORD_WRAP_KEY = booleanPreferencesKey("word_wrap")
        val SHOW_INDENT_GUIDE_KEY = booleanPreferencesKey("show_indent_guide")
        val SHOW_WRAP_ARROW_KEY = booleanPreferencesKey("show_wrap_arrow")
        val SHOW_WHITESPACE_KEY = booleanPreferencesKey("show_whitespace")
        val COMPLETION_ENABLED_KEY = booleanPreferencesKey("completion_enabled")
        val LSP_ENABLED_KEY = booleanPreferencesKey("lsp_enabled")
        val THEME_ID_KEY = stringPreferencesKey("theme_id")
        val SHORTCUT_BAR_CONFIG_KEY = stringPreferencesKey("shortcut_bar_config")
        val SHORTCUT_BAR_ACTIVE_GROUP_KEY = stringPreferencesKey("shortcut_bar_active_group")
        // 上一版单分组快捷栏的键，只读用于迁移。
        val LEGACY_SYMBOL_BAR_ORDER_KEY = stringPreferencesKey("symbol_bar_order")
        val LEGACY_SYMBOL_BAR_HIDDEN_IDS_KEY = stringSetPreferencesKey("symbol_bar_hidden_ids")
    }

    val settingsFlow: Flow<EditorSettings> =
        combine(context.editorSettingsDataStore.data, themePacks.preferences) { prefs, appearance ->
            val pack = themePacks.editorPack(appearance)
            val shortcutBarConfig = EditorShortcutBarConfig.decode(prefs[SHORTCUT_BAR_CONFIG_KEY])
                ?: EditorShortcutBarConfig.fromLegacyOrder(
                    raw = prefs[LEGACY_SYMBOL_BAR_ORDER_KEY],
                    hiddenIds = prefs[LEGACY_SYMBOL_BAR_HIDDEN_IDS_KEY].orEmpty()
                )
                ?: EditorShortcutBarConfig.default()
            val activeGroupId = prefs[SHORTCUT_BAR_ACTIVE_GROUP_KEY]
                ?.takeIf { id -> shortcutBarConfig.groups.any { it.id == id } }
                ?: shortcutBarConfig.groups.first().id
            EditorSettings(
                fontSizeSp = prefs[FONT_SIZE_KEY] ?: DEFAULT_EDITOR_FONT_SIZE_SP,
                wordWrap = prefs[WORD_WRAP_KEY] ?: false,
                showIndentGuide = prefs[SHOW_INDENT_GUIDE_KEY] ?: true,
                showWrapArrow = prefs[SHOW_WRAP_ARROW_KEY] ?: false,
                showWhitespace = prefs[SHOW_WHITESPACE_KEY] ?: false,
                completionEnabled = prefs[COMPLETION_ENABLED_KEY] ?: true,
                lspEnabled = prefs[LSP_ENABLED_KEY] ?: true,
                themeId = prefs[THEME_ID_KEY] ?: EditorThemePreset.FOLLOW_APP.id,
                packThemeName = pack?.spec?.name,
                packEditorTheme = pack?.spec?.editor,
                shortcutBarConfig = shortcutBarConfig,
                activeShortcutGroupId = activeGroupId,
                loaded = true
            )
        }

    suspend fun setFontSize(sp: Int) {
        val clamped = sp.coerceIn(MIN_EDITOR_FONT_SIZE_SP, MAX_EDITOR_FONT_SIZE_SP)
        context.editorSettingsDataStore.edit { it[FONT_SIZE_KEY] = clamped }
    }

    suspend fun setWordWrap(enabled: Boolean) {
        context.editorSettingsDataStore.edit { it[WORD_WRAP_KEY] = enabled }
    }

    suspend fun setShowIndentGuide(enabled: Boolean) {
        context.editorSettingsDataStore.edit { it[SHOW_INDENT_GUIDE_KEY] = enabled }
    }

    suspend fun setShowWrapArrow(enabled: Boolean) {
        context.editorSettingsDataStore.edit { it[SHOW_WRAP_ARROW_KEY] = enabled }
    }

    suspend fun setShowWhitespace(enabled: Boolean) {
        context.editorSettingsDataStore.edit { it[SHOW_WHITESPACE_KEY] = enabled }
    }

    suspend fun setCompletionEnabled(enabled: Boolean) {
        context.editorSettingsDataStore.edit { it[COMPLETION_ENABLED_KEY] = enabled }
    }

    suspend fun setLspEnabled(enabled: Boolean) {
        context.editorSettingsDataStore.edit { it[LSP_ENABLED_KEY] = enabled }
    }

    suspend fun setThemeId(themeId: String) {
        val resolved = EditorThemePreset.findById(themeId).id
        themePacks.editAppearance { themePacks.resetSelection(it, ThemePackSlot.EDITOR) }
        context.editorSettingsDataStore.edit { it[THEME_ID_KEY] = resolved }
    }

    suspend fun setShortcutBarConfig(config: EditorShortcutBarConfig) {
        context.editorSettingsDataStore.edit {
            it[SHORTCUT_BAR_CONFIG_KEY] = EditorShortcutBarConfig.encode(config)
        }
    }

    suspend fun setActiveShortcutGroup(groupId: String) {
        context.editorSettingsDataStore.edit {
            it[SHORTCUT_BAR_ACTIVE_GROUP_KEY] = groupId
        }
    }
}
