package com.aicode.feature.settings.presentation.component

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.aicode.R
import com.aicode.core.theme.AppThemePreset
import com.aicode.core.theme.PreparedThemePack
import com.aicode.core.theme.Radius
import com.aicode.core.theme.Spacing
import com.aicode.core.ui.AppIcon
import com.aicode.core.theme.ThemeIconRole
import com.aicode.core.theme.ThemePackSlot
import com.aicode.core.theme.isDynamicColorSupported
import com.aicode.core.theme.semanticColors
import com.aicode.core.theme.themePackColor
import com.aicode.core.ui.ContentWidth
import com.aicode.feature.plugin.domain.PluginTheme
import com.aicode.feature.settings.data.repository.AppearanceConfiguration
import com.aicode.feature.terminal.domain.model.TerminalThemePreset
import compose.icons.FeatherIcons
import compose.icons.feathericons.Check
import compose.icons.feathericons.ChevronDown
import compose.icons.feathericons.Menu
import compose.icons.feathericons.MoreVertical
import compose.icons.feathericons.Plus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.aicode.core.ui.SettingsDivider
import com.aicode.core.ui.SettingsGroup
import com.aicode.core.ui.SettingsGroupHeader
import com.aicode.core.ui.SettingsRow

@Composable
internal fun ThemePackSettingsSection(
    themes: List<PluginTheme>,
    loaded: Boolean,
    appearance: AppearanceConfiguration,
    terminalTheme: TerminalThemePreset,
    pluginNames: Map<String, String>,
    busy: Boolean,
    onSelectTheme: (PluginTheme, Set<ThemePackSlot>) -> Unit,
    onSelectAppPreset: (String) -> Unit,
    onUseDynamicColor: () -> Unit,
    onUseBuiltInIcons: () -> Unit,
    onSelectTerminalPreset: (String) -> Unit,
    onUseBuiltInEditorTheme: () -> Unit,
    onSelectBackground: (Boolean) -> Unit
) {
    val availableThemes = if (loaded) themes else emptyList()
    val names = if (loaded) pluginNames else emptyMap()
    val dynamicColorSupported = isDynamicColorSupported
    val dynamicColorActive = dynamicColorSupported && appearance.dynamicColor
    val wholePack = appearance.wholeThemePack(dynamicColorActive)
    val wholePackSummary = when {
        wholePack != null -> themePackSourceName(wholePack, names, loaded, availableThemes)
        appearance.usesDefaultSources(dynamicColorActive) -> stringResource(R.string.appearance_pack_default)
        else -> stringResource(R.string.appearance_pack_custom)
    }
    val packs = appearance.selection.packs
    val backgroundPath = appearance.backgroundPath
    val personalBackgroundPath = appearance.personalBackgroundPath

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier
                .widthIn(max = ContentWidth.readable)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = Spacing.lg)
                .padding(top = Spacing.md, bottom = Spacing.xl),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            SettingsGroup {
                ThemePackDropdown(
                    title = stringResource(R.string.appearance_pack_title),
                    summary = wholePackSummary,
                    busy = busy,
                    options = availableThemes.map { theme ->
                        themePackOption(theme, names, wholePack) {
                            onSelectTheme(theme, ThemePackSlot.entries.filter(theme.spec::supplies).toSet())
                        }
                    }
                )
                ThemePackSlot.entries.forEach { slot ->
                    SettingsDivider()
                    val pack = when (slot) {
                        ThemePackSlot.APP -> packs[slot].takeUnless { dynamicColorActive }
                        ThemePackSlot.BACKGROUND -> packs[slot].takeIf {
                            backgroundPath != null && backgroundPath != personalBackgroundPath
                        }
                        else -> packs[slot]
                    }
                    val builtInOptions = when (slot) {
                        ThemePackSlot.APP -> buildList {
                            val preset = AppThemePreset.findById(appearance.presetId)
                            AppThemePreset.ALL_PRESETS.forEach { option ->
                                add(ThemePackOption(
                                    title = stringResource(option.nameRes),
                                    selected = pack == null && !dynamicColorActive && preset.id == option.id
                                ) { onSelectAppPreset(option.id) })
                            }
                            if (dynamicColorSupported) {
                                add(ThemePackOption(
                                    title = stringResource(R.string.theme_dynamic_color),
                                    selected = dynamicColorActive,
                                    onSelect = onUseDynamicColor
                                ))
                            }
                        }
                        ThemePackSlot.ICONS -> listOf(ThemePackOption(
                            title = stringResource(R.string.appearance_pack_icons_builtin),
                            selected = pack == null,
                            onSelect = onUseBuiltInIcons
                        ))
                        ThemePackSlot.TERMINAL -> {
                            val preset = TerminalThemePreset.findById(appearance.terminalThemeId.orEmpty())
                            TerminalThemePreset.ALL_PRESETS.map { option ->
                                ThemePackOption(
                                    title = stringResource(option.nameRes),
                                    selected = pack == null && preset.id == option.id
                                ) { onSelectTerminalPreset(option.id) }
                            }
                        }
                        ThemePackSlot.EDITOR -> listOf(ThemePackOption(
                            title = stringResource(R.string.appearance_pack_editor_builtin),
                            selected = pack == null,
                            onSelect = onUseBuiltInEditorTheme
                        ))
                        ThemePackSlot.BACKGROUND -> buildList {
                            add(ThemePackOption(
                                title = stringResource(R.string.appearance_pack_background_none),
                                selected = backgroundPath == null
                            ) { onSelectBackground(false) })
                            if (personalBackgroundPath != null) {
                                add(ThemePackOption(
                                    title = stringResource(R.string.appearance_pack_background_personal),
                                    selected = backgroundPath == personalBackgroundPath
                                ) { onSelectBackground(true) })
                            }
                        }
                    }
                    val summary = if (pack != null) {
                        themePackSourceName(pack, names, loaded, availableThemes)
                    } else {
                        builtInOptions.first { it.selected }.title
                    }
                    val pluginOptions = availableThemes.filter { it.spec.supplies(slot) }.map { theme ->
                        themePackOption(theme, names, pack) { onSelectTheme(theme, setOf(slot)) }
                    }
                    ThemePackDropdown(
                        title = stringResource(slot.labelRes),
                        summary = summary,
                        busy = busy,
                        options = builtInOptions + pluginOptions
                    )
                }
            }
            if (!loaded || availableThemes.isEmpty()) {
                Text(
                    text = stringResource(if (!loaded) R.string.appearance_pack_loading else R.string.appearance_pack_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            SettingsGroupHeader(stringResource(R.string.appearance_pack_current_preview))
            ThemePackCurrentPreview(appearance, terminalTheme)
        }
    }
}

@Composable
private fun ThemePackCurrentPreview(appearance: AppearanceConfiguration, terminalTheme: TerminalThemePreset) {
    val appColors = MaterialTheme.colorScheme
    val terminal = remember(appColors, terminalTheme) {
        TerminalThemePreset.resolve(
            preset = terminalTheme,
            isDark = appColors.background.luminance() < 0.5f,
            backgroundArgb = appColors.background.toArgb(),
            foregroundArgb = appColors.onBackground.toArgb(),
            cursorArgb = appColors.primary.toArgb()
        )
    }
    val backgroundPath = (appearance.startupBackgroundPath ?: appearance.backgroundPath)
        ?.takeIf { appearance.backgroundAlpha > 0f }

    SettingsGroup {
        Column(
            modifier = Modifier.fillMaxWidth().padding(Spacing.lg),
            verticalArrangement = Arrangement.spacedBy(Spacing.lg)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Text(stringResource(R.string.appearance_pack_slot_app), style = MaterialTheme.typography.titleSmall)
                ThemePreviewSwatches(
                    listOf(
                        appColors.background, appColors.surface, appColors.surfaceVariant, appColors.primary,
                        appColors.secondary, appColors.tertiary, appColors.onSurface, appColors.onSurfaceVariant,
                        appColors.outline, appColors.outlineVariant
                    )
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Text(stringResource(R.string.appearance_pack_slot_icons), style = MaterialTheme.typography.titleSmall)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(appColors.background, RoundedCornerShape(Radius.md))
                        .padding(vertical = Spacing.sm),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AppIcon(
                        themeKey = "chat.menu",
                        imageVector = FeatherIcons.Menu,
                        contentDescription = stringResource(R.string.chat_open_sidebar),
                        tint = appColors.onSurfaceVariant
                    )
                    AppIcon(
                        themeKey = "chat.new",
                        imageVector = FeatherIcons.Plus,
                        contentDescription = stringResource(R.string.chat_new_session),
                        tint = appColors.onSurfaceVariant
                    )
                    AppIcon(
                        themeKey = "chat.overflow",
                        imageVector = FeatherIcons.MoreVertical,
                        contentDescription = stringResource(R.string.common_more),
                        tint = appColors.onSurfaceVariant
                    )
                    AppIcon(
                        themeKey = "chat.overflow",
                        imageVector = FeatherIcons.MoreVertical,
                        contentDescription = stringResource(R.string.appearance_pack_preview_active_menu),
                        tint = appColors.primary,
                        role = ThemeIconRole.SELECTED
                    )
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Text(stringResource(R.string.appearance_pack_slot_terminal), style = MaterialTheme.typography.titleSmall)
                ThemePreviewSwatches(listOf(Color(terminal.background), Color(terminal.foreground), Color(terminal.cursor)))
                ThemePreviewSwatches(terminal.ansiColors.map { Color(it) }, maxItemsPerRow = 8)
            }
            val editorPack = appearance.selection.packs[ThemePackSlot.EDITOR]?.spec?.editor
            if (editorPack != null) {
                val isDark = appColors.background.luminance() < 0.5f
                val palette = if (isDark) editorPack.dark else editorPack.light
                if (palette != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        Text(stringResource(R.string.appearance_pack_slot_editor), style = MaterialTheme.typography.titleSmall)
                        ThemePreviewSwatches(
                            listOfNotNull(
                                palette.background, palette.foreground, palette.comment, palette.string,
                                palette.keyword, palette.number, palette.function, palette.type,
                                palette.variable, palette.constant, palette.operator, palette.selection
                            ).map(::themePackColor)
                        )
                    }
                }
            }
            if (backgroundPath != null) {
                val bitmap by key(backgroundPath) {
                    produceState<ImageBitmap?>(null) {
                        value = withContext(Dispatchers.IO) { decodeBackgroundBitmap(backgroundPath, 480, 240) }
                    }
                }
                bitmap?.let {
                    val label = stringResource(R.string.appearance_pack_slot_background)
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        Text(label, style = MaterialTheme.typography.titleSmall)
                        Image(
                            bitmap = it,
                            contentDescription = label,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(120.dp)
                                .clip(RoundedCornerShape(Radius.md)),
                            contentScale = ContentScale.Crop
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ThemePreviewSwatches(colors: List<Color>, maxItemsPerRow: Int = colors.size) {
    val shape = RoundedCornerShape(Radius.xs)
    FlowRow(
        maxItemsInEachRow = maxItemsPerRow,
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
        verticalArrangement = Arrangement.spacedBy(Spacing.xs)
    ) {
        colors.forEach { color ->
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .background(color, shape)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
            )
        }
    }
}

private data class ThemePackOption(
    val title: String,
    val selected: Boolean,
    val detail: String? = null,
    val onSelect: () -> Unit
)

@Composable
private fun ThemePackDropdown(
    title: String,
    summary: String,
    busy: Boolean,
    options: List<ThemePackOption>
) {
    val enabled = !busy && options.isNotEmpty()
    var expanded by remember(enabled) { mutableStateOf(false) }
    Box {
        SettingsRow(
            title = title,
            subtitle = summary,
            enabled = enabled,
            modifier = Modifier.clickable(enabled = enabled, role = Role.Button) { expanded = true },
            trailing = {
                AppIcon(
                    imageVector = FeatherIcons.ChevronDown,
                    contentDescription = null,
                    tint = MaterialTheme.semanticColors.subtleText,
                    modifier = Modifier.size(18.dp)
                )
            }
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(option.title)
                            option.detail?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    },
                    onClick = {
                        expanded = false
                        option.onSelect()
                    },
                    enabled = enabled,
                    modifier = Modifier.semantics { selected = option.selected },
                    trailingIcon = if (option.selected) {
                        {
                            AppIcon(
                                imageVector = FeatherIcons.Check,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    } else null
                )
            }
        }
    }
}

@Composable
private fun themePackOption(
    theme: PluginTheme,
    pluginNames: Map<String, String>,
    selectedPack: PreparedThemePack?,
    onSelect: () -> Unit
): ThemePackOption = ThemePackOption(
    title = pluginNames[theme.pluginId] ?: theme.spec.name,
    selected = selectedPack?.matches(theme) == true,
    detail = stringResource(R.string.appearance_pack_option_detail, theme.spec.name, theme.key),
    onSelect = onSelect
)

@Composable
private fun themePackSourceName(
    pack: PreparedThemePack,
    pluginNames: Map<String, String>,
    loaded: Boolean,
    availableThemes: List<PluginTheme>
): String {
    val name = pluginNames[pack.pluginId] ?: pack.spec.name
    return if (loaded && availableThemes.none(pack::matches)) {
        stringResource(R.string.appearance_pack_source_unavailable, name)
    } else name
}

private fun PreparedThemePack.matches(theme: PluginTheme): Boolean =
    key == theme.key && revision == theme.installRevision

private val ThemePackSlot.labelRes: Int
    get() = when (this) {
        ThemePackSlot.APP -> R.string.appearance_pack_slot_app
        ThemePackSlot.ICONS -> R.string.appearance_pack_slot_icons
        ThemePackSlot.TERMINAL -> R.string.appearance_pack_slot_terminal
        ThemePackSlot.EDITOR -> R.string.appearance_pack_slot_editor
        ThemePackSlot.BACKGROUND -> R.string.appearance_pack_slot_background
    }
