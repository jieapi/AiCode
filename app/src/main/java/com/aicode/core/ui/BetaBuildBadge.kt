package com.aicode.core.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.aicode.R
import com.aicode.core.theme.Radius
import com.aicode.core.theme.Spacing

@Composable
fun BetaBuildBadge(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val isBeta = remember(context) { context.applicationContext.packageName.endsWith(".beta") }
    if (!isBeta) return

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(Radius.pill),
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f)
    ) {
        Text(
            text = stringResource(R.string.common_beta),
            modifier = Modifier.padding(horizontal = Spacing.sm, vertical = Spacing.xs),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1
        )
    }
}
