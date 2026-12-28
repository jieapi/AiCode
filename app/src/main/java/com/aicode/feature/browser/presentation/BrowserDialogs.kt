package com.aicode.feature.browser.presentation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aicode.R
import com.aicode.core.theme.Spacing
import com.aicode.core.theme.semanticColors
import com.aicode.core.ui.AdaptiveModalBottomSheet
import com.aicode.core.ui.AppSwitch
import com.aicode.core.ui.AppTextField
import com.aicode.core.ui.dialogTextFieldColors
import com.aicode.feature.agent.domain.tool.browser.BrowserDialog
import com.aicode.feature.agent.domain.tool.browser.BrowserSslWarning
import com.aicode.feature.agent.domain.tool.browser.BrowserUserAgentPreset
import com.aicode.core.ui.SettingsDivider
import com.aicode.core.ui.SettingsGroup
import com.aicode.core.ui.SettingsRow
import compose.icons.FeatherIcons
import compose.icons.feathericons.ArrowLeft
import compose.icons.feathericons.Check
import compose.icons.feathericons.Code
import compose.icons.feathericons.Globe
import compose.icons.feathericons.Monitor
import compose.icons.feathericons.Moon
import compose.icons.feathericons.Sliders
import compose.icons.feathericons.Smartphone
import compose.icons.feathericons.Sun
import compose.icons.feathericons.Tablet
import com.aicode.core.ui.AppIcon

/** 菜单抽屉展示状态：夜间模式、开发者工具与浏览器标识。 */
internal data class BrowserMenuSheetState(
    val nightMode: Boolean,
    val devToolsOpen: Boolean,
    val userAgentPreset: BrowserUserAgentPreset,
    val customUserAgent: String
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BrowserMenuSheet(
    menuState: BrowserMenuSheetState,
    sheetState: androidx.compose.material3.SheetState,
    onDismiss: () -> Unit,
    onToggleNightMode: () -> Unit,
    onToggleDevTools: () -> Unit,
    onSelectUaPreset: (BrowserUserAgentPreset) -> Unit
) {
    val (nightMode, devToolsOpen, userAgentPreset, customUserAgent) = menuState
    // 菜单层级：0 = 一级主菜单，1 = 二级 UA 场景选择菜单
    var menuLevel by rememberSaveable { mutableStateOf(0) }

    AdaptiveModalBottomSheet(
        onDismissRequest = {
            menuLevel = 0
            onDismiss()
        },
        sheetState = sheetState,
        containerColor = MaterialTheme.semanticColors.pageBackground
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Spacing.md)
                .padding(bottom = Spacing.xl)
        ) {
            // 顶部标题栏
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = Spacing.sm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (menuLevel == 1) {
                    IconButton(
                        onClick = { menuLevel = 0 },
                        modifier = Modifier.size(32.dp)
                    ) {
                        AppIcon(
                            FeatherIcons.ArrowLeft,
                            contentDescription = stringResource(R.string.common_back),
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Spacer(Modifier.width(Spacing.xs))
                }
                Text(
                    text = stringResource(
                        if (menuLevel == 1) R.string.browser_ua_section else R.string.browser_menu_title
                    ),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            if (menuLevel == 0) {
                // 一级菜单：单行按钮列表（夜间模式、开发者工具、浏览器标识）
                val uaIcon: ImageVector = when (userAgentPreset) {
                    BrowserUserAgentPreset.DEFAULT -> FeatherIcons.Globe
                    BrowserUserAgentPreset.ANDROID_PHONE -> FeatherIcons.Smartphone
                    BrowserUserAgentPreset.ANDROID_TABLET -> FeatherIcons.Tablet
                    BrowserUserAgentPreset.DESKTOP_PC -> FeatherIcons.Monitor
                    BrowserUserAgentPreset.IPHONE -> FeatherIcons.Smartphone
                    BrowserUserAgentPreset.IPAD -> FeatherIcons.Tablet
                    BrowserUserAgentPreset.CUSTOM -> FeatherIcons.Sliders
                }

                SettingsGroup {
                    // 1. 夜间模式
                    SettingsRow(
                        icon = if (nightMode) FeatherIcons.Moon else FeatherIcons.Sun,
                        title = stringResource(R.string.browser_night_mode_title),
                        trailing = {
                            AppSwitch(
                                checked = nightMode,
                                onCheckedChange = { onToggleNightMode() }
                            )
                        }
                    )

                    SettingsDivider()

                    // 2. 开发者工具
                    SettingsRow(
                        icon = FeatherIcons.Code,
                        title = stringResource(R.string.browser_devtools_title),
                        trailing = {
                            AppSwitch(
                                checked = devToolsOpen,
                                onCheckedChange = { onToggleDevTools() }
                            )
                        }
                    )

                    SettingsDivider()

                    // 3. 浏览器标识 (UA) - 单行按钮，点击展开二级菜单
                    SettingsRow(
                        icon = uaIcon,
                        title = stringResource(R.string.browser_ua_section),
                        trailing = {
                            Text(
                                text = stringResource(userAgentPreset.titleRes),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        },
                        onClick = { menuLevel = 1 }
                    )
                }
            } else {
                // 二级菜单：选择 User-Agent 场景
                SettingsGroup {
                    val presets = BrowserUserAgentPreset.entries
                    presets.forEachIndexed { index, preset ->
                        if (index > 0) SettingsDivider()
                        val selected = preset == userAgentPreset
                        val icon: ImageVector = when (preset) {
                            BrowserUserAgentPreset.DEFAULT -> FeatherIcons.Globe
                            BrowserUserAgentPreset.ANDROID_PHONE -> FeatherIcons.Smartphone
                            BrowserUserAgentPreset.ANDROID_TABLET -> FeatherIcons.Tablet
                            BrowserUserAgentPreset.DESKTOP_PC -> FeatherIcons.Monitor
                            BrowserUserAgentPreset.IPHONE -> FeatherIcons.Smartphone
                            BrowserUserAgentPreset.IPAD -> FeatherIcons.Tablet
                            BrowserUserAgentPreset.CUSTOM -> FeatherIcons.Sliders
                        }
                        val subtitle = if (preset == BrowserUserAgentPreset.CUSTOM && customUserAgent.isNotBlank()) {
                            customUserAgent
                        } else {
                            stringResource(preset.descRes)
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    menuLevel = 0
                                    onSelectUaPreset(preset)
                                }
                                .padding(horizontal = Spacing.lg, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AppIcon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(Spacing.md))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(preset.titleRes),
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = subtitle,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (selected) {
                                Spacer(Modifier.width(Spacing.sm))
                                AppIcon(
                                    imageVector = FeatherIcons.Check,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun BrowserCustomUaDialog(
    initialValue: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var uaText by rememberSaveable { mutableStateOf(initialValue) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(text = stringResource(R.string.browser_ua_custom_dialog_title))
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                AppTextField(
                    value = uaText,
                    onValueChange = { uaText = it },
                    placeholder = stringResource(R.string.browser_ua_custom_input_hint),
                    singleLine = false,
                    maxLines = 5,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 80.dp),
                    textStyle = MaterialTheme.typography.bodyMedium,
                    colors = dialogTextFieldColors()
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(uaText.trim()) },
                enabled = uaText.isNotBlank()
            ) {
                Text(stringResource(R.string.common_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel))
            }
        }
    )
}

/**
 * SSL 证书警告对话框：展示目标主机与证书错误原因（点击原因可展开证书详情）。
 * 确认后继续加载，勾选「本次浏览过程中不再询问」时该主机在当前浏览会话内直接放行。
 */
@Composable
internal fun BrowserSslWarningDialog(
    warning: BrowserSslWarning,
    onCancel: () -> Unit,
    onConfirm: (rememberHost: Boolean) -> Unit
) {
    var rememberHost by remember(warning) { mutableStateOf(false) }
    var showDetails by remember(warning) { mutableStateOf(false) }
    val validity = listOf(warning.validFrom, warning.validTo)
        .filter { it.isNotBlank() }
        .joinToString(" - ")

    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(text = stringResource(R.string.browser_ssl_warning_title)) },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = stringResource(R.string.browser_ssl_warning_connection, warning.host),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(Spacing.xs))
                Text(
                    text = warning.reason,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    textDecoration = TextDecoration.Underline,
                    modifier = Modifier.clickable { showDetails = !showDetails }
                )
                if (showDetails) {
                    Spacer(modifier = Modifier.height(Spacing.sm))
                    if (warning.issuedTo.isNotBlank()) {
                        CertDetailLine(stringResource(R.string.browser_ssl_cert_issued_to, warning.issuedTo))
                    }
                    if (warning.issuedBy.isNotBlank()) {
                        CertDetailLine(stringResource(R.string.browser_ssl_cert_issued_by, warning.issuedBy))
                    }
                    if (validity.isNotBlank()) {
                        CertDetailLine(stringResource(R.string.browser_ssl_cert_validity, validity))
                    }
                }
                Spacer(modifier = Modifier.height(Spacing.md))
                Text(
                    text = stringResource(R.string.browser_ssl_warning_continue),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(Spacing.xs))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { rememberHost = !rememberHost },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = rememberHost,
                        onCheckedChange = { rememberHost = it }
                    )
                    Text(
                        text = stringResource(R.string.browser_ssl_warning_remember_session),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(rememberHost) }) {
                Text(stringResource(R.string.common_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel) {
                Text(stringResource(R.string.common_cancel))
            }
        }
    )
}

@Composable
private fun CertDetailLine(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

/**
 * 网页弹出的 alert/confirm/prompt。只在浏览器面板可见时展示，且必须由用户显式选择：
 * 点击外部不关闭，否则 JsResult 一直悬空，页面 JS 会持续阻塞到 30 秒超时。
 */
@Composable
internal fun BrowserJsDialog(
    dialog: BrowserDialog,
    onResolve: (accept: Boolean, text: String?) -> Unit
) {
    var text by remember(dialog) { mutableStateOf(dialog.defaultValue.orEmpty()) }

    val title = when (dialog.type) {
        "confirm" -> stringResource(R.string.browser_dialog_confirm_title)
        "prompt" -> stringResource(R.string.browser_dialog_prompt_title)
        else -> stringResource(R.string.browser_dialog_alert_title)
    }

    AlertDialog(
        onDismissRequest = { },
        title = { Text(text = title) },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = dialog.message,
                    style = MaterialTheme.typography.bodyMedium
                )
                if (dialog.type == "prompt") {
                    Spacer(modifier = Modifier.height(Spacing.sm))
                    AppTextField(
                        value = text,
                        onValueChange = { text = it },
                        singleLine = false,
                        modifier = Modifier.fillMaxWidth(),
                        textStyle = MaterialTheme.typography.bodyMedium,
                        colors = dialogTextFieldColors()
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onResolve(true, text) }) {
                Text(stringResource(R.string.common_confirm))
            }
        },
        dismissButton = if (dialog.type == "alert") {
            null
        } else {
            {
                TextButton(onClick = { onResolve(false, null) }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        }
    )
}
