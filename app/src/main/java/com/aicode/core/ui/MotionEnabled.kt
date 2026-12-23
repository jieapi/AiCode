package com.aicode.core.ui

import android.content.ContentResolver
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState

/**
 * 当前界面是否允许播放动画。宿主在界面被抽屉遮挡等「看不见」的场景下把它置为 false，
 * 其中的无限动画随之停止、过渡直接呈现终态。
 */
val LocalAnimationsEnabled = compositionLocalOf { true }

/**
 * 界面当前是否应该播放动画：宿主声明可见，且界面处于 RESUMED。
 *
 * 只看界面自身的状态，不读取系统设置；需要同时尊重系统「移除动画」的过渡用 [motionEnabledWithSystem]。
 */
@Composable
fun motionEnabled(): Boolean {
    if (!LocalAnimationsEnabled.current) return false
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    return lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
}

/**
 * [motionEnabled] 再叠加系统的动画开关。时长型动画（tween）由 Compose 自动按系统设置缩放，
 * 这里显式判断，是为了让弹簧动画、无限动画和直接返回过渡规格的封装也能同样停下来。
 */
@Composable
fun motionEnabledWithSystem(): Boolean = motionEnabled() && systemAnimationsEnabled()

@Composable
private fun systemAnimationsEnabled(): Boolean {
    val resolver = LocalContext.current.contentResolver
    var enabled by remember(resolver) {
        mutableStateOf(animatorScale(resolver) > 0f)
    }
    DisposableEffect(resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                enabled = animatorScale(resolver) > 0f
            }
        }
        val uri = Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE)
        resolver.registerContentObserver(uri, false, observer)
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    return enabled
}

private fun animatorScale(resolver: ContentResolver): Float =
    Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
