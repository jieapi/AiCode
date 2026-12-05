package com.aicode.feature.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.util.Base64
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.aicode.core.util.FileLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.io.FileOutputStream
import java.lang.ref.WeakReference
import kotlin.coroutines.resume

/**
 * 无障碍服务的进程内连接点。
 *
 * [AiAccessibilityService] 是系统绑定的组件，实例由系统创建，无法通过 Hilt 注入；
 * 工具侧（[com.aicode.feature.agent.domain.tool.accessibility.AccessibilityTool]）通过本对象
 * 拿到当前实例。用弱引用避免服务销毁后桥把实例吊住。
 */
object AccessibilityBridge {
    private val _connected = MutableStateFlow(false)

    /** 无障碍服务是否已连接（用户在系统设置里开启后为 true）。 */
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    @Volatile
    private var ref: WeakReference<AiAccessibilityService>? = null

    fun attach(service: AiAccessibilityService) {
        ref = WeakReference(service)
        _connected.value = true
        FileLogger.d("AccessibilityBridge", "无障碍服务已连接")
    }

    fun detach(service: AiAccessibilityService? = null) {
        val current = ref?.get()
        if (service != null && current != null && current !== service) return
        ref = null
        _connected.value = false
        FileLogger.d("AccessibilityBridge", "无障碍服务已断开")
    }

    /** 当前服务实例；未开启无障碍时返回 null。 */
    fun service(): AiAccessibilityService? = ref?.get()

    val isConnected: Boolean get() = service() != null
}

/** 一张截图的内存表示。[file] 是落盘的 JPEG，[base64Data] 供模型直接看图。 */
data class ScreenshotCapture(
    val file: File,
    val base64Data: String,
    val width: Int,
    val height: Int
)

/**
 * 让 AI 能「看」和「点」手机界面的无障碍服务。
 *
 * 职责边界：本类只做无障碍 API 的封装（读窗口树、找节点、手势、全局动作、截图），
 * 能力暴露与权限确认由 `AccessibilityTool` 负责。
 *
 * 注意：服务开启后系统会持续投递事件，本服务不消费事件（[onAccessibilityEvent] 空实现）——
 * AI 需要界面状态时主动拉取窗口树，而不是靠事件流推断，避免事件风暴与状态不同步。
 */
class AiAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "AiAccessibilityService"

        const val GLOBAL_ACTION_BACK = 1
        const val GLOBAL_ACTION_HOME = 2
        const val GLOBAL_ACTION_RECENTS = 3
        const val GLOBAL_ACTION_NOTIFICATIONS = 4
        const val GLOBAL_ACTION_QUICK_SETTINGS = 5
        const val GLOBAL_ACTION_POWER_DIALOG = 6
        const val GLOBAL_ACTION_LOCK_SCREEN = 8
        const val GLOBAL_ACTION_TAKE_SCREENSHOT = 9

        private const val DEFAULT_DUMP_DEPTH = 12
        private const val DEFAULT_DUMP_NODES = 400
        private const val MAX_GESTURE_MS = 60_000L
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        // 服务重新绑定（用户重新开启）时重置能力探测：系统可能在本次会话里又给回了权限。
        screenshotCapabilityMissing = false
        AccessibilityBridge.attach(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // 事件流不消费：界面状态按需拉取（见类注释）。
    }

    override fun onInterrupt() {
        // 系统要求实现的空钩子：无长时操作需要中断。
    }

    override fun onUnbind(intent: Intent?): Boolean {
        AccessibilityBridge.detach(this)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        AccessibilityBridge.detach(this)
        super.onDestroy()
    }

    // ---------------------------------------------------------------- 查询

    /** 当前活动窗口所属包名；拿不到窗口时返回 null。 */
    fun activePackageName(): String? {
        val root = try {
            rootInActiveWindow
        } catch (e: Exception) {
            FileLogger.w(TAG, "读取活动窗口失败", e)
            null
        }
        return root?.packageName?.toString()
    }

    /** 一行状态摘要：连接状态、活动应用、可见窗口数、屏幕尺寸。 */
    fun describeStatus(): String {
        val root = try {
            rootInActiveWindow
        } catch (e: Exception) {
            FileLogger.w(TAG, "读取活动窗口失败", e)
            null
        }
        val windows = try {
            windows
        } catch (e: Exception) {
            emptyList()
        }
        val bounds = Rect()
        root?.getBoundsInScreen(bounds)
        return buildString {
            appendLine("无障碍服务：已连接")
            appendLine("活动窗口包名：${root?.packageName ?: "未知"}")
            appendLine("可见窗口数：${windows.size}")
            appendLine("活动窗口范围：${bounds.width()}×${bounds.height()} @ (${bounds.left},${bounds.top})")
            appendLine("Android：${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            append("截图能力：${if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) "可用" else "不可用（需 Android 11+）"}")
        }
    }

    /**
     * 把当前界面的无障碍树导出成缩进文本。
     *
     * 先导活动窗口，再把其余可见窗口（状态栏、输入法、悬浮窗）追加在后面并标注包名，
     * 这样 AI 能看到弹窗/键盘这类不在活动窗口里的内容。
     */
    fun dumpTree(
        maxDepth: Int = DEFAULT_DUMP_DEPTH,
        maxNodes: Int = DEFAULT_DUMP_NODES
    ): String {
        val builder = StringBuilder()
        val budget = DumpBudget(maxNodes.coerceIn(1, 2_000))
        val depthLimit = maxDepth.coerceIn(1, 40)

        val activeRoot = try {
            rootInActiveWindow
        } catch (e: Exception) {
            null
        }
        if (activeRoot == null) {
            return "当前没有活动窗口（可能屏幕已锁或在系统弹窗上）。"
        }
        builder.appendLine("== 活动窗口：${activeRoot.packageName ?: "未知"} ==")
        appendNode(builder, activeRoot, 0, depthLimit, budget)

        val others = try {
            windows
        } catch (e: Exception) {
            emptyList()
        }
        for (window in others) {
            if (budget.remaining <= 0) break
            val windowRoot = window.root ?: continue
            if (windowRoot == activeRoot) continue
            builder.appendLine()
            builder.appendLine("== 窗口 #${window.id}：${windowRoot.packageName ?: "未知"} ==")
            appendNode(builder, windowRoot, 0, depthLimit, budget)
        }

        if (budget.remaining <= 0) {
            builder.appendLine()
            builder.append("…（节点数达到上限 $maxNodes，已截断）")
        }
        return builder.toString()
    }

    /** 遍历时共享的节点预算：超过上限即停，避免大列表页面把结果撑爆。 */
    private class DumpBudget(var remaining: Int)

    private fun appendNode(
        builder: StringBuilder,
        node: AccessibilityNodeInfo,
        depth: Int,
        depthLimit: Int,
        budget: DumpBudget
    ) {
        if (budget.remaining <= 0) return
        budget.remaining--
        val rect = Rect()
        node.getBoundsInScreen(rect)
        val indent = "  ".repeat(depth)
        val className = node.className?.toString()?.substringAfterLast('.') ?: "?"
        builder.append(indent).append('[').append(className).append(']')
        node.viewIdResourceName?.let { builder.append(" id=").append(it.substringAfterLast('/')) }
        node.text?.toString()?.takeIf { it.isNotBlank() }?.let {
            builder.append(" text=\"").append(it.replace('\n', ' ')).append('"')
        }
        node.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let {
            builder.append(" desc=\"").append(it.replace('\n', ' ')).append('"')
        }
        node.hintText?.toString()?.takeIf { it.isNotBlank() }?.let {
            builder.append(" hint=\"").append(it.replace('\n', ' ')).append('"')
        }
        builder.append(" bounds=[${rect.left},${rect.top}][${rect.right},${rect.bottom}]")
        if (node.isClickable) builder.append(" clickable")
        if (node.isScrollable) builder.append(" scrollable")
        if (node.isEditable) builder.append(" editable")
        if (node.isCheckable) builder.append(if (node.isChecked) " checked" else " unchecked")
        if (!node.isEnabled) builder.append(" disabled")
        builder.appendLine()

        if (depth >= depthLimit) {
            if (node.childCount > 0) builder.appendLine("$indent  …（已达深度上限 $depthLimit）")
            return
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            appendNode(builder, child, depth + 1, depthLimit, budget)
            if (budget.remaining <= 0) return
        }
    }

    /** 按文本（[exact] 为 false 时包含匹配）、资源 id 定位节点；两者都给时优先资源 id。 */
    fun findNode(
        text: String?,
        viewId: String?,
        exact: Boolean = false
    ): AccessibilityNodeInfo? {
        val roots = collectRoots()
        val normalizedId = viewId?.let { if (it.contains(':')) it else null }
        for (root in roots) {
            if (!normalizedId.isNullOrBlank()) {
                root.findAccessibilityNodeInfosByViewId(normalizedId)
                    .firstOrNull { it.isVisibleToUser }
                    ?.let { return it }
            }
            val needle = text?.trim().orEmpty()
            if (needle.isEmpty()) continue
            if (!exact) {
                root.findAccessibilityNodeInfosByText(needle)
                    .firstOrNull { it.isVisibleToUser }
                    ?.let { return it }
            }
            findMatchingNode(root) { node ->
                val nodeText = node.text?.toString().orEmpty()
                val nodeDesc = node.contentDescription?.toString().orEmpty()
                if (exact) nodeText == needle || nodeDesc == needle
                else nodeText.contains(needle, ignoreCase = true) || nodeDesc.contains(needle, ignoreCase = true)
            }?.let { return it }
        }
        return null
    }

    /** 深度优先查找第一个满足条件的节点。[depth] 为递归深度，兼作防止异常深树爆栈的护栏。 */
    private fun findMatchingNode(
        node: AccessibilityNodeInfo,
        depth: Int = 0,
        predicate: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? {
        if (predicate(node)) return node
        if (depth > 40) return null
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            findMatchingNode(child, depth + 1, predicate)?.let { return it }
        }
        return null
    }

    /** 活动窗口 + 其余可见窗口的根节点，去重后返回。 */
    private fun collectRoots(): List<AccessibilityNodeInfo> {
        val result = mutableListOf<AccessibilityNodeInfo>()
        try {
            rootInActiveWindow?.let { result.add(it) }
        } catch (_: Exception) {
            // 服务刚启动/窗口切换瞬间可能抛异常，忽略。
        }
        try {
            windows.forEach { window ->
                window.root?.let { if (result.none { r -> r == it }) result.add(it) }
            }
        } catch (_: Exception) {
            // 同上。
        }
        return result
    }

    // ---------------------------------------------------------------- 动作

    /** 点击节点：先尝试无障碍点击，节点不可点时退化为坐标手势点按。 */
    suspend fun click(node: AccessibilityNodeInfo): Boolean {
        var target: AccessibilityNodeInfo? = node
        var guard = 0
        while (target != null && guard < 12) {
            if (target.isClickable && target.isEnabled) {
                if (target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                break
            }
            target = target.parent
            guard++
        }
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.width() <= 0 || rect.height() <= 0) return false
        return tap(rect.centerX().toFloat(), rect.centerY().toFloat(), 60L)
    }

    /** 在节点上写入文本（ACTION_SET_TEXT），节点须可编辑。 */
    fun setText(node: AccessibilityNodeInfo, value: String): Boolean {
        val target = if (node.isEditable) node else findMatchingNode(node) { it.isEditable }
        val editable = target ?: return false
        editable.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }
        return editable.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    /** 坐标点按 / 长按。[durationMs] 超过 500ms 视为长按。 */
    suspend fun tap(x: Float, y: Float, durationMs: Long = 60L): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(1L, MAX_GESTURE_MS))
        return dispatchGestureCompat(GestureDescription.Builder().addStroke(stroke).build())
    }

    /** 滑动：从 (x1,y1) 到 (x2,y2)，[durationMs] 默认 300ms。 */
    suspend fun swipe(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        durationMs: Long = 300L
    ): Boolean {
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(1L, MAX_GESTURE_MS))
        return dispatchGestureCompat(GestureDescription.Builder().addStroke(stroke).build())
    }

    /** 按方向滚动：优先对可滚动节点做 ACTION_SCROLL，找不到可滚动节点时用手势兜底。 */
    suspend fun scroll(direction: String, node: AccessibilityNodeInfo? = null): Boolean {
        val scrollable = node?.takeIf { it.isScrollable }
            ?: collectRoots().firstNotNullOfOrNull { findMatchingNode(it) { n -> n.isScrollable } }

        val action = when (direction.lowercase()) {
            "up", "backward", "back", "upward" -> AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            else -> AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        }
        if (scrollable != null && scrollable.performAction(action)) return true

        // 手势兜底：取活动窗口范围，竖直滑动半个屏。
        val rect = Rect()
        (rootInActiveWindow ?: return false).getBoundsInScreen(rect)
        val cx = rect.centerX().toFloat()
        val forward = action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        val fromY = if (forward) rect.height() * 0.75f else rect.height() * 0.25f
        val toY = if (forward) rect.height() * 0.25f else rect.height() * 0.75f
        return swipe(cx, rect.top + fromY, cx, rect.top + toY, 300L)
    }

    /** 全局动作（返回/主页/最近任务/通知栏/快捷设置/锁屏等）。 */
    fun performGlobal(action: Int): Boolean = performGlobalAction(action)

    private suspend fun dispatchGestureCompat(gesture: GestureDescription): Boolean =
        suspendCancellableCoroutine { cont ->
            val dispatched = try {
                dispatchGesture(
                    gesture,
                    object : GestureResultCallback() {
                        override fun onCompleted(description: GestureDescription?) {
                            if (cont.isActive) cont.resume(true)
                        }

                        override fun onCancelled(description: GestureDescription?) {
                            if (cont.isActive) cont.resume(false)
                        }
                    },
                    null
                )
            } catch (e: Exception) {
                FileLogger.w(TAG, "手势派发失败", e)
                false
            }
            if (!dispatched && cont.isActive) cont.resume(false)
        }

    // ---------------------------------------------------------------- 截图

    /**
     * 截屏并压成 JPEG。
     *
     * [maxWidth] 用于缩小体积（模型看图不必原分辨率），[quality] 是 JPEG 质量。
     * Android 11 以下系统不给无障碍服务截屏权限，返回 null。
     */
    /**
     * 系统拒绝截屏能力（未声明 canTakeScreenshot / 系统策略禁用）。
     *
     * 记住后不再每张图都去撞一次 SecurityException——那会每次写一大段栈，既刷日志也拖慢回退。
     */
    @Volatile
    private var screenshotCapabilityMissing = false

    suspend fun captureScreenshot(maxWidth: Int = 1080, quality: Int = 80): ScreenshotCapture? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        if (screenshotCapabilityMissing) return null
        val bitmap = takeScreenBitmap() ?: return null
        val scaled = scaleDown(bitmap, maxWidth)
        if (scaled !== bitmap) bitmap.recycle()

        val file = File(cacheDir, "a11y-shot-${System.currentTimeMillis()}.jpg")
        val bytes = try {
            FileOutputStream(file).use { out ->
                scaled.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(10, 100), out)
            }
            file.readBytes()
        } catch (e: Exception) {
            FileLogger.e(TAG, "保存截图失败", e)
            scaled.recycle()
            return null
        }
        val capture = ScreenshotCapture(
            file = file,
            base64Data = Base64.encodeToString(bytes, Base64.NO_WRAP),
            width = scaled.width,
            height = scaled.height
        )
        scaled.recycle()
        return capture
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun takeScreenBitmap(): Bitmap? = suspendCancellableCoroutine { cont ->
        val executor = ContextCompat.getMainExecutor(this)
        try {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                executor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        val buffer = screenshot.hardwareBuffer
                        val copy = try {
                            Bitmap.wrapHardwareBuffer(buffer, ColorSpace.get(ColorSpace.Named.SRGB))
                                ?.copy(Bitmap.Config.ARGB_8888, false)
                        } catch (e: Exception) {
                            FileLogger.w(TAG, "解码截图失败", e)
                            null
                        } finally {
                            buffer.close()
                        }
                        if (cont.isActive) cont.resume(copy)
                    }

                    override fun onFailure(errorCode: Int) {
                        FileLogger.w(TAG, "截屏失败，errorCode=$errorCode")
                        if (cont.isActive) cont.resume(null)
                    }
                }
            )
        } catch (e: SecurityException) {
            // 能力被系统拒绝（信息量就这一句，不打栈），后续直接走 root / Shizuku 回退。
            screenshotCapabilityMissing = true
            FileLogger.w(TAG, "系统拒绝无障碍截屏能力：${e.message}，后续改用 root / Shizuku")
            if (cont.isActive) cont.resume(null)
        } catch (e: Exception) {
            FileLogger.e(TAG, "调用截屏接口失败", e)
            if (cont.isActive) cont.resume(null)
        }
    }

    private fun scaleDown(bitmap: Bitmap, maxWidth: Int): Bitmap {
        if (maxWidth <= 0 || bitmap.width <= maxWidth) return bitmap
        val ratio = maxWidth.toFloat() / bitmap.width
        val height = (bitmap.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, maxWidth, height, true)
    }
}