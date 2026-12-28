package com.aicode.feature.browser.presentation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DividerDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aicode.R
import com.aicode.core.theme.Spacing
import compose.icons.FeatherIcons
import compose.icons.feathericons.ArrowLeft
import compose.icons.feathericons.ChevronLeft
import compose.icons.feathericons.ChevronRight
import compose.icons.feathericons.Globe
import compose.icons.feathericons.Menu
import compose.icons.feathericons.Plus
import compose.icons.feathericons.RefreshCw
import compose.icons.feathericons.X
import com.aicode.core.ui.AppIcon

/** 顶部栏展示状态：标签页标识、标题、地址、加载态与地址栏编辑态。 */
internal data class BrowserTopBarState(
    val tabId: String,
    val title: String,
    val url: String,
    val loading: Boolean,
    val isEditing: Boolean,
    val embedded: Boolean
)

/** 底部操作栏展示状态：导航可用性、标签页数量与设置激活态。 */
internal data class BrowserBottomBarState(
    val canGoBack: Boolean,
    val canGoForward: Boolean,
    val tabsCount: Int,
    val hasActiveSettings: Boolean,
    val embedded: Boolean
)

/**
 * 顶部栏独立组件：将输入态和文字变化隔离在此处，避免打字导致整屏重组卡顿。
 */
@Composable
internal fun BrowserTopBar(
    state: BrowserTopBarState,
    onEditingChange: (Boolean) -> Unit,
    onNavigateBack: () -> Unit,
    onReload: () -> Unit,
    onNavigate: (String) -> Unit
) {
    val (tabId, title, url, loading, isEditing, embedded) = state
    var addressInput by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(url))
    }
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current

    // 标签页切换或新建时，重置输入框内容
    LaunchedEffect(tabId) {
        addressInput = TextFieldValue(url, selection = TextRange(0, url.length))
    }

    // 当非编辑态下 URL 变更时同步
    LaunchedEffect(url, isEditing) {
        if (!isEditing) {
            addressInput = TextFieldValue(url, selection = TextRange(0, url.length))
        }
    }

    // 处理编辑态切换聚焦与键盘
    LaunchedEffect(isEditing) {
        if (isEditing) {
            addressInput = TextFieldValue(url, selection = TextRange(0, url.length))
            try {
                focusRequester.requestFocus()
            } catch (_: Exception) {}
        } else {
            focusManager.clearFocus()
            keyboardController?.hide()
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .padding(horizontal = Spacing.xs),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // 左侧：返回 / 取消编辑
                IconButton(onClick = {
                    if (isEditing) {
                        onEditingChange(false)
                    } else {
                        onNavigateBack()
                    }
                }) {
                    AppIcon(
                        if (isEditing || embedded) FeatherIcons.X else FeatherIcons.ArrowLeft,
                        contentDescription = stringResource(
                            if (isEditing || embedded) R.string.common_close else R.string.common_back
                        )
                    )
                }

                // 中间：标题与输入胶囊框
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.7f))
                        .clickable(!isEditing) { onEditingChange(true) }
                        .padding(horizontal = Spacing.sm),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (!isEditing) {
                        val displayTitle = when {
                            title.isNotBlank() -> title
                            url.isNotBlank() -> url.removePrefix("https://").removePrefix("http://")
                            else -> stringResource(R.string.browser_title)
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            AppIcon(
                                FeatherIcons.Globe,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(Modifier.width(Spacing.xs))
                            Text(
                                text = displayTitle,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = if (title.isNotBlank() || url.isNotBlank()) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    } else {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            AppIcon(
                                FeatherIcons.Globe,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(Modifier.width(Spacing.xs))
                            BasicTextField(
                                value = addressInput,
                                onValueChange = { addressInput = it },
                                modifier = Modifier
                                    .weight(1f)
                                    .focusRequester(focusRequester),
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodyMedium.copy(
                                    color = MaterialTheme.colorScheme.onSurface
                                ),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                                keyboardActions = KeyboardActions(onGo = {
                                    val input = addressInput.text.trim()
                                    if (input.isNotEmpty()) {
                                        onEditingChange(false)
                                        onNavigate(input)
                                    }
                                }),
                                decorationBox = { innerTextField ->
                                    if (addressInput.text.isEmpty()) {
                                        Text(
                                            text = stringResource(R.string.browser_address_hint),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    innerTextField()
                                }
                            )
                            if (addressInput.text.isNotEmpty()) {
                                IconButton(
                                    onClick = { addressInput = TextFieldValue("") },
                                    modifier = Modifier.size(24.dp)
                                ) {
                                    AppIcon(
                                        FeatherIcons.X,
                                        contentDescription = stringResource(R.string.common_clear),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // 右侧：刷新按钮
                IconButton(
                    onClick = onReload,
                    enabled = !loading,
                    modifier = Modifier.size(40.dp)
                ) {
                    if (loading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary
                        )
                    } else {
                        AppIcon(
                            FeatherIcons.RefreshCw,
                            contentDescription = stringResource(R.string.browser_reload),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            AnimatedVisibility(
                visible = loading,
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp),
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

/**
 * 底部操作栏独立组件
 */
@Composable
internal fun BrowserBottomBar(
    state: BrowserBottomBarState,
    onGoBack: () -> Unit,
    onGoForward: () -> Unit,
    onNewTab: () -> Unit,
    onOpenTabs: () -> Unit,
    onOpenMenu: () -> Unit
) {
    val (canGoBack, canGoForward, tabsCount, hasActiveSettings, embedded) = state
    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 3.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
        ) {
            HorizontalDivider(
                thickness = 0.5.dp,
                color = DividerDefaults.color.copy(alpha = 0.5f)
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .padding(horizontal = Spacing.md),
                horizontalArrangement = Arrangement.SpaceAround,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // 1. 后退
                IconButton(
                    onClick = onGoBack,
                    enabled = canGoBack
                ) {
                    AppIcon(
                        FeatherIcons.ChevronLeft,
                        contentDescription = stringResource(R.string.browser_back),
                        modifier = Modifier.size(24.dp)
                    )
                }

                // 2. 前进
                IconButton(
                    onClick = onGoForward,
                    enabled = canGoForward
                ) {
                    AppIcon(
                        FeatherIcons.ChevronRight,
                        contentDescription = stringResource(R.string.browser_forward),
                        modifier = Modifier.size(24.dp)
                    )
                }

                // 3. 新建标签页
                IconButton(onClick = onNewTab) {
                    AppIcon(
                        FeatherIcons.Plus,
                        contentDescription = stringResource(R.string.browser_new_tab),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(24.dp)
                    )
                }

                // 4. 标签页管理按钮（数字方框徽标）
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .border(
                            1.8.dp,
                            MaterialTheme.colorScheme.onSurfaceVariant,
                            RoundedCornerShape(7.dp)
                        )
                        .clickable(onClick = onOpenTabs),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "$tabsCount",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // 5. 更多更改菜单（三条杠图标）
                IconButton(onClick = onOpenMenu) {
                    Box {
                        AppIcon(
                            FeatherIcons.Menu,
                            contentDescription = stringResource(R.string.browser_menu),
                            tint = if (hasActiveSettings) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(23.dp)
                        )
                    }
                }
            }
        }
    }
}
