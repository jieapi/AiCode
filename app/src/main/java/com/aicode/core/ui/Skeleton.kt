package com.aicode.core.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aicode.core.theme.Radius
import com.aicode.core.theme.Spacing

/** 骨架屏流光一个周期的时长：比微交互慢，加载态本身不该成为视觉焦点。 */
private const val SHIMMER_PERIOD_MS = 1400

/**
 * 骨架屏的流光进度。界面不可见或系统关闭动画时不注册帧回调，停在静止底色上。
 */
@Composable
internal fun rememberShimmerProgress(): State<Float> {
    val transition = rememberInfiniteTransition(label = "skeleton-shimmer")
    return transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(SHIMMER_PERIOD_MS, easing = LinearEasing)
        ),
        label = "skeleton-shimmer-progress"
    )
}

/**
 * 骨架占位块：底色上一道高光从左到右反复扫过。进度只在 drawWithCache 里读取，
 * 不触发重组与重测。
 */
@Composable
internal fun SkeletonBox(
    width: Dp?,
    fraction: Float?,
    height: Dp,
    shape: Shape,
    animate: Boolean
) {
    val progress = if (animate) rememberShimmerProgress() else rememberUpdatedState(-1f)
    val base = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.10f)
    val highlight = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.18f)
    val modifier = when {
        width != null -> Modifier.size(width, height)
        fraction != null -> Modifier.fillMaxWidth(fraction).height(height)
        else -> Modifier.fillMaxWidth().height(height)
    }
    Box(
        modifier = modifier
            .clip(shape)
            .drawWithCache {
                val band = size.width * 0.6f
                val travel = size.width + band
                onDrawWithContent {
                    drawRect(base)
                    val x = progress.value * travel - band
                    drawRect(
                        brush = Brush.linearGradient(
                            colors = listOf(Color.Transparent, highlight, Color.Transparent),
                            start = Offset(x, 0f),
                            end = Offset(x + band, size.height)
                        )
                    )
                }
            }
    )
}

/**
 * 与会话列表行同构的骨架：圆形头像位 + 两行长短交错的占位条。
 */
@Composable
fun SessionListSkeleton(rows: Int, modifier: Modifier = Modifier) {
    val animate = motionEnabled()
    val rounded = androidx.compose.foundation.shape.RoundedCornerShape(Radius.sm)
    Column(modifier = modifier.fillMaxWidth()) {
        repeat(rows) { index ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.md, vertical = Spacing.sm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SkeletonBox(width = 36.dp, fraction = null, height = 36.dp, shape = CircleShape, animate = animate)
                Spacer(Modifier.width(Spacing.md))
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    SkeletonBox(
                        width = null,
                        fraction = if (index % 2 == 0) 0.72f else 0.5f,
                        height = 12.dp,
                        shape = rounded,
                        animate = animate
                    )
                    SkeletonBox(width = null, fraction = 0.36f, height = 10.dp, shape = rounded, animate = animate)
                }
            }
        }
    }
}

/**
 * 与插件商店行同构的骨架：圆角图标位 + 名称、作者与版本、描述三行 + 行尾箭头位。
 *
 * [fillHeight] 为 true 时按调用方给的最大高度自动算行数，把整屏铺满；否则固定画 [rows] 行。
 */
@Composable
fun PluginStoreSkeleton(
    rows: Int,
    modifier: Modifier = Modifier,
    fillHeight: Boolean = false
) {
    val animate = motionEnabled()
    val rounded = androidx.compose.foundation.shape.RoundedCornerShape(Radius.sm)
    val iconShape = androidx.compose.foundation.shape.RoundedCornerShape(Radius.mdLarge)
    if (fillHeight) {
        BoxWithConstraints(modifier = modifier) {
            val rowHeightPx = with(LocalDensity.current) { PLUGIN_STORE_SKELETON_ROW_HEIGHT.toPx() }
            val count = (constraints.maxHeight / rowHeightPx).toInt().coerceIn(3, 14)
            PluginStoreSkeletonRows(count, animate, rounded, iconShape)
        }
    } else {
        Column(modifier = modifier.fillMaxWidth()) {
            PluginStoreSkeletonRows(rows, animate, rounded, iconShape)
        }
    }
}

/** 单行骨架的高度：44dp 图标加上下各 12dp 内边距。 */
private val PLUGIN_STORE_SKELETON_ROW_HEIGHT = 68.dp

@Composable
private fun PluginStoreSkeletonRows(
    rows: Int,
    animate: Boolean,
    rounded: Shape,
    iconShape: Shape
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        repeat(rows) { index ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.lg, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SkeletonBox(width = 44.dp, fraction = null, height = 44.dp, shape = iconShape, animate = animate)
                Spacer(Modifier.width(Spacing.md))
                Column(modifier = Modifier.weight(1f)) {
                    SkeletonBox(
                        width = null,
                        fraction = if (index % 3 == 0) 0.28f else 0.4f,
                        height = 14.dp,
                        shape = rounded,
                        animate = animate
                    )
                    Spacer(Modifier.height(6.dp))
                    SkeletonBox(width = null, fraction = 0.22f, height = 11.dp, shape = rounded, animate = animate)
                    Spacer(Modifier.height(6.dp))
                    SkeletonBox(
                        width = null,
                        fraction = if (index % 2 == 0) 0.82f else 0.64f,
                        height = 11.dp,
                        shape = rounded,
                        animate = animate
                    )
                }
                Spacer(Modifier.width(Spacing.sm))
                SkeletonBox(width = 18.dp, fraction = null, height = 18.dp, shape = rounded, animate = animate)
            }
        }
    }
}
