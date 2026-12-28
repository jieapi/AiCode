package com.aicode.feature.git.presentation.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aicode.core.theme.semanticColors
import com.aicode.R
import com.aicode.core.theme.Spacing
import compose.icons.FeatherIcons
import compose.icons.feathericons.Archive
import compose.icons.feathericons.Check
import compose.icons.feathericons.DownloadCloud
import compose.icons.feathericons.Plus
import compose.icons.feathericons.UploadCloud
import com.aicode.core.ui.AppIcon

/** 主操作：提交。有已暂存改动且已配置署名才可用。 */
@Composable
internal fun CommitPanel(
    commitEnabled: Boolean,
    hasIdentity: Boolean,
    onCommit: () -> Unit
) {
    Column(modifier = Modifier.padding(top = Spacing.md)) {
        FilledTonalButton(
            onClick = onCommit,
            enabled = commitEnabled,
            modifier = Modifier
                .fillMaxWidth()
                .height(46.dp),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.filledTonalButtonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.50f),
                disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
            )
        ) {
            AppIcon(FeatherIcons.Check, contentDescription = null, modifier = Modifier.size(17.dp))
            Spacer(Modifier.width(Spacing.xs))
            Text(
                text = stringResource(R.string.git_commit_changes),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (!hasIdentity) {
            // 禁用原因提示：用户不知道按钮为什么不可点时给出指引
            Text(
                text = stringResource(R.string.git_commit_needs_identity),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
        }
    }
}

/** 次级操作：暂存全部 / 储藏 / 拉取 / 推送。 */
@Composable
internal fun StatusActionsRow(
    busy: Boolean,
    hasRemote: Boolean,
    hasChanges: Boolean,
    onStageAll: () -> Unit,
    onStashOpen: () -> Unit,
    onPull: () -> Unit,
    onPush: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = Spacing.md),
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
    ) {
        ActionButton(
            label = stringResource(R.string.git_stage_all),
            icon = FeatherIcons.Plus,
            enabled = !busy && hasChanges,
            onClick = onStageAll,
            modifier = Modifier.weight(1f)
        )
        ActionButton(
            label = stringResource(R.string.git_tab_stash),
            icon = FeatherIcons.Archive,
            enabled = !busy,
            onClick = onStashOpen,
            modifier = Modifier.weight(1f)
        )
        ActionButton(
            label = stringResource(R.string.git_pull),
            icon = FeatherIcons.DownloadCloud,
            enabled = !busy && hasRemote,
            onClick = onPull,
            modifier = Modifier.weight(1f)
        )
        ActionButton(
            label = stringResource(R.string.git_push),
            icon = FeatherIcons.UploadCloud,
            enabled = !busy && hasRemote,
            onClick = onPush,
            modifier = Modifier.weight(1f)
        )
    }
}

/** 次级操作按钮：柔和背景微卡片按钮，12dp 圆角。 */
@Composable
private fun ActionButton(
    label: String,
    icon: ImageVector,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bgColor = if (enabled) {
        MaterialTheme.semanticColors.buttonMutedBg
    } else {
        MaterialTheme.semanticColors.mutedSurface.copy(alpha = 0.5f)
    }
    val contentColor = if (enabled) {
        MaterialTheme.colorScheme.onSurface
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.40f)
    }

    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(40.dp),
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = bgColor,
            contentColor = contentColor,
            disabledContainerColor = bgColor,
            disabledContentColor = contentColor
        ),
        contentPadding = PaddingValues(horizontal = Spacing.sm)
    ) {
        AppIcon(icon, contentDescription = null, modifier = Modifier.size(15.dp))
        Spacer(Modifier.width(Spacing.xs))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
