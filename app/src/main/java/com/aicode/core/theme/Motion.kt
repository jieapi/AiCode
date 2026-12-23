package com.aicode.core.theme

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween

/**
 * 全局动效规格，与 [Spacing]、[Radius] 同为设计 token。
 *
 * 时长沿用全应用既有的取值：微交互 150ms、常规淡入 200ms、面板展开 220ms；整页切换的时长见
 * [com.aicode.core.ui.PAGE_MOTION_MS]。弹簧参数取 Material 3 Expressive 的快速空间 / 效果动效，
 * 与系统组件的手感一致；不要在业务代码里另写 tween / spring 参数。
 */
object Motion {
    /** 按钮、图标、箭头等微交互。 */
    const val DURATION_SHORT_MS = 150

    /** 常规淡入淡出、透明度与颜色过渡。 */
    const val DURATION_MEDIUM_MS = 200

    /** 面板展开、抽屉、弹层进场。 */
    const val DURATION_LONG_MS = 220

    /** 面板退场：比进场短，不让用户等动画结束。 */
    const val DURATION_EXIT_MS = 140

    /** 面板收起的布局动画；与淡出同时结束。 */
    const val DURATION_COLLAPSE_MS = 180

    /** 整页切换、侧栏宽度补间、抽屉收尾等需要被看清的位移。 */
    const val DURATION_EMPHASIS_MS = 260

    /** 位置、尺寸、缩放等改变边界的空间动效：带一点回弹，落位有分量。 */
    fun <T> spatial(): SpringSpec<T> = spring(
        dampingRatio = 0.8f,
        stiffness = 380f
    )

    /** 颜色、透明度等不改变边界的效果动效：无回弹，避免颜色过冲。 */
    fun <T> effects(): SpringSpec<T> = spring(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMediumLow
    )

    /** 临界阻尼的空间弹簧：缩放、位移到位即可，不需要回弹的场合。 */
    fun <T> settled(): SpringSpec<T> = spring(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMedium
    )

    /** 淡入淡出与颜色过渡的时长曲线。 */
    fun <T> fade(): TweenSpec<T> = tween(DURATION_MEDIUM_MS)
}
