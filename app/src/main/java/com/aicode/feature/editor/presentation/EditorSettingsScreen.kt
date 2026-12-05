package com.aicode.feature.editor.presentation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aicode.R
import com.aicode.core.theme.Spacing
import com.aicode.core.ui.AppSwitch
import com.aicode.feature.editor.data.MAX_EDITOR_FONT_SIZE_SP
import com.aicode.feature.editor.data.MIN_EDITOR_FONT_SIZE_SP
import com.aicode.feature.editor.domain.model.EditorThemePreset
import com.aicode.feature.editor.domain.model.paletteFor
import compose.icons.FeatherIcons
import compose.icons.feathericons.ArrowLeft
import kotlin.math.roundToInt

/**
 * 独立的编辑器设置页：字体大小、代码提示、自动换行、三个显示开关与配色主题。
 * 值变化即时写入 [EditorSettingsRepository]，编辑器页通过 settingsFlow 自动响应。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun EditorSettingsScreen(
    onBack: () -> Unit,
    viewModel: EditorSettingsViewModel = hiltViewModel()
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val packActive = settings.packEditorTheme?.paletteFor(dark) != null

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.editor_settings)) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onBackground
                ),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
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
                .padding(vertical = Spacing.md)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.lg, vertical = Spacing.sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.editor_font_size),
                    style = MaterialTheme.typography.bodyLarge
                )
                Text(
                    text = stringResource(R.string.editor_font_size_value, settings.fontSizeSp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Slider(
                value = settings.fontSizeSp.toFloat(),
                onValueChange = { viewModel.setFontSize(it.roundToInt()) },
                valueRange = MIN_EDITOR_FONT_SIZE_SP.toFloat()..MAX_EDITOR_FONT_SIZE_SP.toFloat(),
                steps = MAX_EDITOR_FONT_SIZE_SP - MIN_EDITOR_FONT_SIZE_SP - 1,
                modifier = Modifier.padding(horizontal = Spacing.lg)
            )

            SettingSwitchRow(
                label = stringResource(R.string.editor_completion),
                checked = settings.completionEnabled,
                onCheckedChange = viewModel::setCompletionEnabled
            )
            SettingSwitchRow(
                label = stringResource(R.string.editor_lsp),
                checked = settings.lspEnabled,
                onCheckedChange = viewModel::setLspEnabled
            )
            SettingSwitchRow(
                label = stringResource(R.string.editor_word_wrap),
                checked = settings.wordWrap,
                onCheckedChange = viewModel::setWordWrap
            )
            SettingSwitchRow(
                label = stringResource(R.string.editor_show_indent_guide),
                checked = settings.showIndentGuide,
                onCheckedChange = viewModel::setShowIndentGuide
            )
            SettingSwitchRow(
                label = stringResource(R.string.editor_show_wrap_arrow),
                checked = settings.showWrapArrow,
                onCheckedChange = viewModel::setShowWrapArrow
            )
            SettingSwitchRow(
                label = stringResource(R.string.editor_show_whitespace),
                checked = settings.showWhitespace,
                onCheckedChange = viewModel::setShowWhitespace
            )

            Text(
                text = stringResource(R.string.editor_theme_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.md)
            )
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.lg),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                if (packActive) {
                    FilterChip(
                        selected = true,
                        onClick = {},
                        enabled = false,
                        label = { Text(settings.packThemeName.orEmpty()) }
                    )
                }
                EditorThemePreset.ALL_PRESETS.forEach { preset ->
                    FilterChip(
                        selected = !packActive && settings.theme.id == preset.id,
                        onClick = { viewModel.setThemeId(preset.id) },
                        label = { Text(stringResource(preset.nameRes)) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = Spacing.lg, vertical = Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(end = Spacing.md)
        )
        AppSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
