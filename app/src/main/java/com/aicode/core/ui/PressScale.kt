package com.aicode.core.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import com.aicode.core.theme.Motion

/**
 * 按下时轻微缩小、松手回弹的触屏反馈，是桌面端「悬停上浮」在触屏上的等价物。
 *
 * 只改绘制层的缩放，不触发布局与重组扩散：按压状态由 [interactionSource] 驱动，
 * 缩放值只在 graphicsLayer 的 lambda 里读取。传入 [interactionSource] 时与该组件的
 * clickable 共用同一来源，不会多出一套手势识别。
 */
fun Modifier.pressScale(
    interactionSource: MutableInteractionSource,
    pressedScale: Float = 0.97f
): Modifier = composed {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale = animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = Motion.spatial(),
        label = "pressScale"
    )
    graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
    }
}

@Composable
fun rememberPressInteraction(): MutableInteractionSource = remember { MutableInteractionSource() }
