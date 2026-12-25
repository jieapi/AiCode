package com.aicode.feature.agent.presentation.component

import androidx.compose.animation.core.InfiniteRepeatableSpec
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.rememberUpdatedState
import com.aicode.core.ui.motionEnabled

/** 聊天区被抽屉遮挡等「看不见」的场景下由宿主置为 false；与系统动画开关、生命周期叠加。 */
internal val LocalChatAnimationsEnabled = compositionLocalOf { true }

/** 聊天区当前是否应该播放动画：宿主声明可见、界面 RESUMED、系统未关闭动画。 */
@Composable
internal fun chatAnimationsEnabled(): Boolean = LocalChatAnimationsEnabled.current && motionEnabled()

@Composable
internal fun rememberChatInfiniteFloat(
    initialValue: Float,
    targetValue: Float,
    animationSpec: InfiniteRepeatableSpec<Float>,
    label: String,
    enabled: Boolean = true,
    pausedValue: Float = initialValue
): State<Float> {
    if (!enabled || !chatAnimationsEnabled()) return rememberUpdatedState(pausedValue)
    val transition = rememberInfiniteTransition(label = label)
    return transition.animateFloat(
        initialValue = initialValue,
        targetValue = targetValue,
        animationSpec = animationSpec,
        label = "$label-value"
    )
}
