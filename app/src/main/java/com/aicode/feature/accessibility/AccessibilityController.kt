package com.aicode.feature.accessibility

import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.aicode.core.util.FileLogger
import com.aicode.feature.agent.domain.root.RootManager
import com.aicode.feature.agent.domain.root.RootState
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 开启无障碍服务的结果。
 *
 * 区分「真开起来了」与「只是把你送到了系统设置页」很重要：UI 要据结果给不同提示，
 * 工具要据结果决定回报成功还是让 AI 继续等用户操作。
 */
enum class AccessibilityEnableResult {
    /** 本来就连着，无需动作。 */
    ALREADY_ENABLED,

    /** 通过 root 写 secure settings 后系统已绑定成功。 */
    ENABLED_BY_ROOT,

    /** 已写入系统设置但系统迟迟没绑定（部分 ROM 需要用户手动确认或重启服务）。 */
    BIND_TIMEOUT,

    /** 没有 root，已跳到系统无障碍设置页，等用户手动开启。 */
    NEEDS_USER_ACTION
}

/**
 * 无障碍服务的开关与状态门面。
 *
 * 统一 Android 的限制：应用不能自己打开无障碍服务，只有两条路——
 * 1. 有 root：直接改 `secure.enabled_accessibility_services` / `accessibility_enabled`；
 * 2. 没 root：只能把用户送到系统设置页。
 *
 * 设置页与 `Accessibility` 工具都走这里，避免两处各写一套 secure settings 拼装逻辑。
 */
@Singleton
class AccessibilityController @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val rootManager: RootManager
) {
    companion object {
        private const val TAG = "AccessibilityController"

        /** 服务组件全名，写入 secure settings 必须是 `<包名>/<服务全类名>`。 */
        const val SERVICE_CLASS = "com.aicode.feature.accessibility.AiAccessibilityService"

        /** 写入后等系统绑定服务的轮询次数与间隔（系统绑定是异步的）。 */
        private const val BIND_POLL_TIMES = 10
        private const val BIND_POLL_INTERVAL_MS = 300L

        /** secure settings 读写超时（毫秒），root 调用不应长时间挂住 UI。 */
        private const val SETTINGS_TIMEOUT_MS = 8_000L
    }

    /** 无障碍服务是否已连接（由 [AccessibilityBridge] 随服务生命周期驱动）。 */
    val enabled: StateFlow<Boolean> = AccessibilityBridge.connected

    /** 本应用无障碍服务的组件名，形如 `com.aicode/com.aicode.feature.accessibility.AiAccessibilityService`。 */
    val componentName: String get() = "${context.packageName}/$SERVICE_CLASS"

    /** root 是否可用（只读缓存状态；需要精确结果时先 [RootManager.refreshState]）。 */
    val rootState: RootState get() = rootManager.lastKnownState

    /** 开启无障碍服务：优先 root 直写，没有 root 则跳系统设置页。 */
    suspend fun enable(): AccessibilityEnableResult {
        if (AccessibilityBridge.isConnected) return AccessibilityEnableResult.ALREADY_ENABLED

        if (rootManager.refreshState() == RootState.READY) {
            val current = readEnabledServices()
            val services = if (current.isBlank() || current == "null") {
                componentName
            } else if (current.split(':').any { it.equals(componentName, ignoreCase = true) }) {
                current
            } else {
                "$current:$componentName"
            }
            rootManager.runCommand(
                "settings put secure enabled_accessibility_services '$services'; " +
                    "settings put secure accessibility_enabled 1",
                timeoutMs = SETTINGS_TIMEOUT_MS
            )
            if (awaitServiceBinding()) {
                FileLogger.d(TAG, "已通过 root 开启无障碍服务")
                return AccessibilityEnableResult.ENABLED_BY_ROOT
            }
            FileLogger.w(TAG, "已写入 secure settings，但服务未在预期时间内绑定")
            return AccessibilityEnableResult.BIND_TIMEOUT
        }

        openSettings()
        return AccessibilityEnableResult.NEEDS_USER_ACTION
    }

    /**
     * 关闭无障碍服务。
     *
     * 返回 true 表示已通过 root 摘掉本组件；false 表示没有 root，
     * 只能打开设置页让用户手动关闭。
     */
    suspend fun disable(): Boolean {
        val component = componentName
        if (rootManager.refreshState() == RootState.READY) {
            val current = readEnabledServices()
            val remaining = current
                .split(':')
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.equals(component, ignoreCase = true) }
                .joinToString(":")
            rootManager.runCommand(
                "settings put secure enabled_accessibility_services '$remaining'; " +
                    if (remaining.isEmpty()) "settings put secure accessibility_enabled 0" else "true",
                timeoutMs = SETTINGS_TIMEOUT_MS
            )
            FileLogger.d(TAG, "已通过 root 关闭无障碍服务")
            return true
        }
        openSettings()
        return false
    }

    /** 打开系统无障碍设置页（没有 root 时唯一可行的路径）。 */
    fun openSettings() {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            FileLogger.w(TAG, "打开无障碍设置页失败", e)
        }
    }

    private suspend fun readEnabledServices(): String =
        rootManager.runCommand(
            "settings get secure enabled_accessibility_services",
            timeoutMs = SETTINGS_TIMEOUT_MS
        ).output.trim()

    private suspend fun awaitServiceBinding(): Boolean {
        repeat(BIND_POLL_TIMES) {
            delay(BIND_POLL_INTERVAL_MS)
            if (AccessibilityBridge.isConnected) return true
        }
        return false
    }
}