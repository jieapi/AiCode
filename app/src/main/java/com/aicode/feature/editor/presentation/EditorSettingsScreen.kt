package com.aicode.feature.editor.presentation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aicode.R
import com.aicode.core.theme.Spacing
import com.aicode.core.theme.semanticColors
import com.aicode.core.ui.AppSwitch
import com.aicode.feature.editor.data.EditorSettings
import com.aicode.feature.editor.data.EditorSettingsRepository
import com.aicode.feature.editor.data.MAX_EDITOR_FONT_SIZE_SP
import com.aicode.feature.editor.data.MIN_EDITOR_FONT_SIZE_SP
import com.aicode.feature.editor.domain.model.EditorThemePreset
import com.aicode.feature.editor.domain.model.paletteFor
import com.aicode.core.ui.SettingsDivider
import com.aicode.core.ui.SettingsGroup
import com.aicode.core.ui.SettingsGroupHeader
import com.aicode.core.ui.SettingsRow
import com.aicode.core.ui.settingsPageBackground
import compose.icons.FeatherIcons
import compose.icons.feathericons.ArrowLeft
import compose.icons.feathericons.Check
import kotlin.math.roundToInt
import com.aicode.core.ui.AppIcon

/**
 * 独立的编辑器设置页：字体大小、代码提示、自动换行、显示开关、快捷功能栏与配色主题。
 * 值变化即时写入 [EditorSettingsRepository]，编辑器页通过 settingsFlow 自动响应。
 */
@Composable
fun EditorSettingsScreen(
    onBack: () -> Unit,
    viewModel: EditorSettingsViewModel = hiltViewModel()
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    var showShortcutBar by rememberSaveable { mutableStateOf(false) }

    BackHandler(enabled = showShortcutBar) { showShortcutBar = false }

    if (showShortcutBar) {
        EditorShortcutBarSettingsScreen(
            settings = settings,
            onBack = { showShortcutBar = false },
            onSaveConfig = viewModel::saveShortcutBarConfig,
            onSelectGroup = viewModel::selectShortcutBarGroup
        )
    } else {
        EditorSettingsRootScreen(
            settings = settings,
            onBack = onBack,
            onOpenShortcutBar = { showShortcutBar = true },
            viewModel = viewModel
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditorSettingsRootScreen(
    settings: EditorSettings,
    onBack: () -> Unit,
    onOpenShortcutBar: () -> Unit,
    viewModel: EditorSettingsViewModel
) {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val packActive = settings.packEditorTheme?.paletteFor(dark) != null

    Scaffold(
        containerColor = settingsPageBackground(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.editor_settings)) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = settingsPageBackground(),
                    titleContentColor = MaterialTheme.colorScheme.onBackground
                ),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        AppIcon(
                            FeatherIcons.ArrowLeft,
                            contentDescription = stringResource(R.string.common_back)
                        )
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = Spacing.lg)
                .padding(bottom = Spacing.xl),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            SettingsGroupHeader(text = stringResource(R.string.editor_settings_group_display))
            SettingsGroup {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Spacing.lg)
                        .padding(top = 11.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = stringResource(R.string.editor_font_size),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = stringResource(
                                R.string.editor_font_size_value,
                                settings.fontSizeSp
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.semanticColors.subtleText
                        )
                    }
                    Slider(
                        value = settings.fontSizeSp.toFloat(),
                        onValueChange = { viewModel.setFontSize(it.roundToInt()) },
                        valueRange = MIN_EDITOR_FONT_SIZE_SP.toFloat()..MAX_EDITOR_FONT_SIZE_SP.toFloat(),
                        steps = MAX_EDITOR_FONT_SIZE_SP - MIN_EDITOR_FONT_SIZE_SP - 1,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                SettingsDivider()
                SwitchRow(
                    label = stringResource(R.string.editor_word_wrap),
                    checked = settings.wordWrap,
                    onCheckedChange = viewModel::setWordWrap
                )
                SettingsDivider()
                SwitchRow(
                    label = stringResource(R.string.editor_show_indent_guide),
                    checked = settings.showIndentGuide,
                    onCheckedChange = viewModel::setShowIndentGuide
                )
                SettingsDivider()
                SwitchRow(
                    label = stringResource(R.string.editor_show_wrap_arrow),
                    checked = settings.showWrapArrow,
                    onCheckedChange = viewModel::setShowWrapArrow
                )
                SettingsDivider()
                SwitchRow(
                    label = stringResource(R.string.editor_show_whitespace),
                    checked = settings.showWhitespace,
                    onCheckedChange = viewModel::setShowWhitespace
                )
            }

            SettingsGroupHeader(text = stringResource(R.string.editor_settings_group_editing))
            SettingsGroup {
                SwitchRow(
                    label = stringResource(R.string.editor_completion),
                    checked = settings.completionEnabled,
                    onCheckedChange = viewModel::setCompletionEnabled
                )
                SettingsDivider()
                SwitchRow(
                    label = stringResource(R.string.editor_lsp),
                    checked = settings.lspEnabled,
                    onCheckedChange = viewModel::setLspEnabled
                )
                SettingsDivider()
                SettingsRow(
                    title = stringResource(R.string.editor_shortcut_bar_title),
                    subtitle = stringResource(
                        R.string.editor_shortcut_groups_and_items,
                        settings.shortcutBarConfig.groups.size,
                        settings.shortcutBarItemCount
                    ),
                    onClick = onOpenShortcutBar
                )
            }

            SettingsGroupHeader(text = stringResource(R.string.editor_theme_title))
            SettingsGroup(modifier = Modifier.selectableGroup()) {
                if (packActive) {
                    SettingsRow(
                        title = settings.packThemeName.orEmpty(),
                        subtitle = stringResource(R.string.editor_theme_from_pack),
                        trailing = { SelectedMark() }
                    )
                    SettingsDivider()
                }
                EditorThemePreset.ALL_PRESETS.forEachIndexed { index, preset ->
                    if (index > 0) SettingsDivider()
                    val selected = !packActive && settings.theme.id == preset.id
                    SettingsRow(
                        title = stringResource(preset.nameRes),
                        modifier = Modifier.selectable(
                            selected = selected,
                            role = Role.RadioButton
                        ) { viewModel.setThemeId(preset.id) },
                        trailing = { if (selected) SelectedMark() }
                    )
                }
            }
        }
    }
}

@Composable
private fun SwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    SettingsRow(
        title = label,
        trailing = {
            AppSwitch(checked = checked, onCheckedChange = onCheckedChange)
        }
    )
}

@Composable
private fun SelectedMark() {
    AppIcon(
        imageVector = FeatherIcons.Check,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.primary,
        modifier = Modifier.size(20.dp)
    )
}
