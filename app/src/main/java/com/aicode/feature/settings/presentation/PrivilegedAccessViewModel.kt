package com.aicode.feature.settings.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aicode.feature.accessibility.AccessibilityController
import com.aicode.feature.accessibility.AccessibilityEnableResult
import com.aicode.feature.accessibility.ScreenCaptureProvider
import com.aicode.feature.agent.domain.root.RootManager
import com.aicode.feature.agent.domain.root.RootState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * 无障碍开关的结果，供设置页映射成提示文案。
 *
 * 用枚举而不是直接抛字符串：文案必须走 `strings.xml`（双语），ViewModel 里不硬编码中文。
 */
enum class AccessibilityToggleOutcome {
    /** 本来就连着。 */
    ALREADY_ENABLED,

    /** root 直写 secure settings 生效。 */
    ENABLED_BY_ROOT,

    /** 写进去了但系统没绑定，需要用户再确认或稍后重试。 */
    BIND_TIMEOUT,

    /** 无 root，已跳系统设置页。 */
    ENABLE_NEEDS_USER_ACTION,

    /** root 摘掉了本组件。 */
    DISABLED_BY_ROOT,

    /** 无 root，已跳系统设置页等用户手动关。 */
    DISABLE_NEEDS_USER_ACTION
}

/**
 * 「软件权限」页里 Root 与无障碍两项的状态与操作入口。
 *
 * 与 [ShizukuViewModel] 并列：Shizuku 走 binder 授权，这两项走 su 与 secure settings，
 * 状态来源不同，故单独一个 ViewModel，避免把三套生命周期混在一起。
 */
@HiltViewModel
class PrivilegedAccessViewModel @Inject constructor(
    private val rootManager: RootManager,
    private val accessibilityController: AccessibilityController,
    private val screenCaptureProvider: ScreenCaptureProvider
) : ViewModel() {

    val rootState: StateFlow<RootState> = rootManager.state

    /** 无障碍服务连接状态，由服务生命周期驱动，从系统设置页返回后自动更新。 */
    val accessibilityEnabled: StateFlow<Boolean> = accessibilityController.enabled

    private val _busy = MutableStateFlow(false)

    /** 探测 root / 开关无障碍进行中：UI 据此禁用点击并显示「处理中」。 */
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _outcome = MutableSharedFlow<AccessibilityToggleOutcome>(extraBufferCapacity = 1)
    val outcome: SharedFlow<AccessibilityToggleOutcome> = _outcome.asSharedFlow()

    /**
     * 设备里是否存在 su 可执行文件。
     *
     * 只做文件存在性检查，不执行命令——执行会触发 root 授权弹窗，不能在渲染时悄悄弹。
     */
    fun hasSuBinary(): Boolean = rootManager.findSuBinary() != null

    /** 探测 root（未 root 时也会确认一次，避免误报）；有 su 时会触发授权弹窗。 */
    fun requestRoot() {
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            try {
                rootManager.refreshState()
            } finally {
                _busy.value = false
            }
        }
    }

    /** 打开 root 管理应用（Magisk / KernelSU 等）的超级用户页面。 */
    fun openRootManager() {
        rootManager.openRootManager()
    }

    fun enableAccessibility() {
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            try {
                _outcome.emit(accessibilityController.enable().toOutcome())
            } finally {
                _busy.value = false
            }
        }
    }

    fun disableAccessibility() {
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            try {
                val closedByRoot = accessibilityController.disable()
                _outcome.emit(
                    if (closedByRoot) AccessibilityToggleOutcome.DISABLED_BY_ROOT
                    else AccessibilityToggleOutcome.DISABLE_NEEDS_USER_ACTION
                )
            } finally {
                _busy.value = false
            }
        }
    }

    /** 打开系统无障碍设置页（用户想手动确认/关闭时用）。 */
    fun openAccessibilitySettings() {
        accessibilityController.openSettings()
    }

    /** 当前保留的 AI 截图张数（每张约 100–400 KB，缓存在应用私有 cacheDir）。 */
    fun screenshotCount(): Int = screenCaptureProvider.captureFileCount()

    /** 清空全部 AI 截图，返回删除张数。 */
    fun clearScreenshots(): Int = screenCaptureProvider.clearAllCaptures()

    private fun AccessibilityEnableResult.toOutcome(): AccessibilityToggleOutcome = when (this) {
        AccessibilityEnableResult.ALREADY_ENABLED -> AccessibilityToggleOutcome.ALREADY_ENABLED
        AccessibilityEnableResult.ENABLED_BY_ROOT -> AccessibilityToggleOutcome.ENABLED_BY_ROOT
        AccessibilityEnableResult.BIND_TIMEOUT -> AccessibilityToggleOutcome.BIND_TIMEOUT
        AccessibilityEnableResult.NEEDS_USER_ACTION -> AccessibilityToggleOutcome.ENABLE_NEEDS_USER_ACTION
    }
}