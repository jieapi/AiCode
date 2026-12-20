package com.aicode.feature.settings.presentation.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.aicode.R
import com.aicode.core.net.DEFAULT_GITHUB_MIRROR
import com.aicode.core.net.isValidGitHubMirror
import com.aicode.core.theme.Spacing
import com.aicode.core.ui.AdaptiveModalBottomSheet
import com.aicode.core.ui.AppTextField
import compose.icons.FeatherIcons
import compose.icons.feathericons.Check

/**
 * GitHub 加速镜像选择弹层，样式与代理类型 / 语言 / 下载源的单选弹层一致：
 * 点内置节点即保存并关闭；「自定义」在下方展开前缀输入框（留空 = 直连），
 * 键盘「完成」或「保存」落盘后关闭，下滑即取消。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GitHubMirrorSheet(
    current: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState()
    var text by remember(current) { mutableStateOf(current) }
    var customMode by remember(current) { mutableStateOf(current.trim() != DEFAULT_GITHUB_MIRROR) }
    var focusInput by remember { mutableStateOf(false) }
    val trimmed = text.trim()
    val valid = isValidGitHubMirror(text)
    val inputFocus = remember { FocusRequester() }

    fun save(value: String) {
        onConfirm(value)
        onDismiss()
    }

    AdaptiveModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(bottom = Spacing.xl)
        ) {
            Text(
                text = stringResource(R.string.settings_github_mirror),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(horizontal = Spacing.lg)
                    .padding(bottom = Spacing.md)
            )

            SelectionRow(
                label = stringResource(R.string.github_mirror_preset_v6),
                selected = !customMode,
                onClick = { save(DEFAULT_GITHUB_MIRROR) }
            )
            SelectionRow(
                label = stringResource(R.string.github_mirror_preset_custom),
                selected = customMode,
                // 从内置切到自定义才清空输入并拉起键盘；已是自定义时保留现有值
                onClick = if (customMode) {
                    null
                } else {
                    {
                        customMode = true
                        text = ""
                        focusInput = true
                    }
                }
            )

            if (customMode) {
                Column(
                    modifier = Modifier
                        .padding(horizontal = Spacing.lg)
                        .padding(top = Spacing.sm)
                ) {
                    AppTextField(
                        value = text,
                        onValueChange = { text = it },
                        placeholder = stringResource(R.string.github_mirror_input_hint),
                        isError = !valid,
                        supportingText = if (valid) {
                            null
                        } else {
                            { Text(stringResource(R.string.github_mirror_invalid)) }
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Uri,
                            imeAction = ImeAction.Done
                        ),
                        keyboardActions = KeyboardActions(onDone = { if (valid) save(trimmed) }),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(inputFocus)
                    )
                    Spacer(modifier = Modifier.height(Spacing.sm))
                    Button(
                        onClick = { save(trimmed) },
                        enabled = valid,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(stringResource(R.string.common_save))
                    }
                }
                LaunchedEffect(focusInput) {
                    if (focusInput) inputFocus.requestFocus()
                }
            }
        }
    }
}

/** 单选行：与 SourceSelectionSheet / ProxyTypeSelectionSheet 同款，选中项主题色加粗并打勾；[onClick] 为 null 时不可点。 */
@Composable
private fun SelectionRow(
    label: String,
    selected: Boolean,
    onClick: (() -> Unit)?
) {
    val row: @Composable () -> Unit = {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.lg, vertical = Spacing.md),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                modifier = Modifier.weight(1f)
            )
            if (selected) {
                Icon(
                    imageVector = FeatherIcons.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
    if (onClick != null) {
        Surface(onClick = onClick, color = Color.Transparent, content = row)
    } else {
        Surface(color = Color.Transparent, content = row)
    }
}
