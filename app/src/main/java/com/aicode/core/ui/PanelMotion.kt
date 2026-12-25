package com.aicode.core.ui

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.runtime.Composable
import com.aicode.core.theme.Motion

/**
 * 浮层面板（计划审批、待办、工具授权、附件、提问、状态条展开区）统一使用的进出场：
 * 淡入并自上而下展开、淡出并向上收起。退场比进场短，用户连续操作时不会被动画拖住。
 *
 * 系统关闭动画或界面不可见时直接呈现终态，与 Compose 对时长型动画的默认处理保持一致。
 */
@Composable
fun panelEnter(): EnterTransition =
    if (motionEnabledWithSystem()) {
        fadeIn(tween(Motion.DURATION_LONG_MS)) + expandVertically(tween(Motion.DURATION_LONG_MS))
    } else {
        EnterTransition.None
    }

@Composable
fun panelExit(): ExitTransition =
    if (motionEnabledWithSystem()) {
        fadeOut(tween(Motion.DURATION_EXIT_MS)) + shrinkVertically(tween(Motion.DURATION_COLLAPSE_MS))
    } else {
        ExitTransition.None
    }
