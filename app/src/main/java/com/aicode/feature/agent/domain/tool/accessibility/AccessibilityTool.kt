package com.aicode.feature.agent.domain.tool.accessibility

import android.content.Context
import android.content.Intent
import android.os.Build
import com.aicode.core.util.FileLogger
import com.aicode.feature.accessibility.AccessibilityBridge
import com.aicode.feature.accessibility.AccessibilityController
import com.aicode.feature.accessibility.AccessibilityEnableResult
import com.aicode.feature.accessibility.AiAccessibilityService
import com.aicode.feature.accessibility.ScreenCaptureProvider
import com.aicode.feature.agent.domain.model.AgentImage
import com.aicode.feature.agent.domain.tool.AgentTool
import com.aicode.feature.agent.domain.tool.ParameterType
import com.aicode.feature.agent.domain.tool.PendingToolPermission
import com.aicode.feature.agent.domain.tool.ToolCapability
import com.aicode.feature.agent.domain.tool.ToolParameter
import com.aicode.feature.agent.domain.tool.ToolPermissionPolicy
import com.aicode.feature.agent.domain.tool.ToolResult
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import javax.inject.Inject

/**
 * 无障碍（AccessibilityService）工具：让 AI 读取界面结构并执行点击/输入/滑动等操作。
 *
 * 与 `Browser` 工具的区别：`Browser` 只作用于内置 WebView 面板，本工具作用于**整个手机界面**
 * ——任何 App、系统设置页、弹窗都能读能点，是「AI 操作手机」的通用通道。
 *
 * 前提是用户在系统设置里开启本应用的无障碍服务（Android 不允许应用自行开启，除非有 root，
 * 故 [ACTION_ENABLE] 会先用 root 写入 secure settings，失败再跳到系统设置页）。
 */
class AccessibilityTool @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val accessibilityController: AccessibilityController,
    private val screenCaptureProvider: ScreenCaptureProvider
) : AgentTool() {

    private companion object {
        const val TAG = "AccessibilityTool"

        const val ACTION_STATUS = "status"
        const val ACTION_DUMP = "dump"
        const val ACTION_SCREENSHOT = "screenshot"
        const val ACTION_CLICK = "click"
        const val ACTION_LONG_CLICK = "long_click"
        const val ACTION_SET_TEXT = "set_text"
        const val ACTION_SWIPE = "swipe"
        const val ACTION_SCROLL = "scroll"
        const val ACTION_GLOBAL = "global"
        const val ACTION_LAUNCH = "launch"
        const val ACTION_ENABLE = "enable"
        const val ACTION_DISABLE = "disable"

        val ACTIONS = listOf(
            ACTION_STATUS,
            ACTION_DUMP,
            ACTION_SCREENSHOT,
            ACTION_CLICK,
            ACTION_LONG_CLICK,
            ACTION_SET_TEXT,
            ACTION_SWIPE,
            ACTION_SCROLL,
            ACTION_GLOBAL,
            ACTION_LAUNCH,
            ACTION_ENABLE,
            ACTION_DISABLE
        )

        /** 打开系统无障碍设置页前的轮询参数已收敛到 [AccessibilityController]。 */
        const val LONG_CLICK_MS = 800L
    }

    override val name = "Accessibility"

    override val description =
        "通过无障碍服务读取并操作整个手机界面（不限于本应用）：dump 导出当前界面节点树，" +
            "screenshot 截图看画面（无障碍截屏被系统拒绝时自动回退 root / Shizuku 的 screencap），" +
            "click/long_click 按文本、资源 id 或坐标点击，set_text 输入文本，" +
            "swipe/scroll 滚动，global 执行返回/主页/最近任务等全局动作，launch 启动指定应用，" +
            "enable/disable 开启或关闭无障碍服务。需用户已开启本应用的无障碍服务。"

    override val permissionPolicy = ToolPermissionPolicy.ASK
    override val capabilities = setOf(ToolCapability.USER_INTERACTION)

    override val parameters: Map<String, ToolParameter> = mapOf(
        "action" to ToolParameter(
            name = "action",
            type = ParameterType.STRING,
            description = "要执行的动作。status=查看服务状态；dump=导出界面节点树；screenshot=截图；" +
                "click=点击；long_click=长按；set_text=输入文本；swipe=滑动；scroll=滚动；" +
                "global=全局动作；launch=启动应用；enable=开启无障碍服务；disable=关闭无障碍服务。",
            required = true,
            enum = ACTIONS
        ),
        "text" to ToolParameter(
            name = "text",
            type = ParameterType.STRING,
            description = "用于定位节点的文本（匹配节点 text 或 contentDescription）。click/long_click/set_text/scroll 使用。",
            required = false
        ),
        "viewId" to ToolParameter(
            name = "viewId",
            type = ParameterType.STRING,
            description = "用于定位节点的资源 id，形如 `com.android.settings:id/search`。优先级高于 text。",
            required = false
        ),
        "exact" to ToolParameter(
            name = "exact",
            type = ParameterType.BOOLEAN,
            description = "text 是否精确匹配（默认 false，即包含匹配且忽略大小写）。",
            required = false
        ),
        "value" to ToolParameter(
            name = "value",
            type = ParameterType.STRING,
            description = "set_text 要写入的文本。",
            required = false
        ),
        "x" to ToolParameter(
            name = "x",
            type = ParameterType.INTEGER,
            description = "起点 x 坐标（click 可直接只给 x/y 做坐标点按；swipe 为起点）。",
            required = false
        ),
        "y" to ToolParameter(
            name = "y",
            type = ParameterType.INTEGER,
            description = "起点 y 坐标。",
            required = false
        ),
        "x2" to ToolParameter(
            name = "x2",
            type = ParameterType.INTEGER,
            description = "swipe 终点 x 坐标。",
            required = false
        ),
        "y2" to ToolParameter(
            name = "y2",
            type = ParameterType.INTEGER,
            description = "swipe 终点 y 坐标。",
            required = false
        ),
        "durationMs" to ToolParameter(
            name = "durationMs",
            type = ParameterType.INTEGER,
            description = "手势时长（毫秒），swipe 默认 300，click 默认 60。",
            required = false
        ),
        "direction" to ToolParameter(
            name = "direction",
            type = ParameterType.STRING,
            description = "scroll 方向：down（向下翻，看后面的内容）或 up（向上翻）。",
            required = false,
            enum = listOf("down", "up")
        ),
        "global" to ToolParameter(
            name = "global",
            type = ParameterType.STRING,
            description = "global 动作名：back / home / recents / notifications / quick_settings / power_dialog / lock_screen / screenshot。",
            required = false,
            enum = listOf(
                "back", "home", "recents", "notifications",
                "quick_settings", "power_dialog", "lock_screen", "screenshot"
            )
        ),
        "packageName" to ToolParameter(
            name = "packageName",
            type = ParameterType.STRING,
            description = "launch 要启动的应用包名，如 `com.android.settings`。",
            required = false
        ),
        "maxDepth" to ToolParameter(
            name = "maxDepth",
            type = ParameterType.INTEGER,
            description = "dump 的节点树最大深度，默认 12，上限 40。",
            required = false
        ),
        "maxNodes" to ToolParameter(
            name = "maxNodes",
            type = ParameterType.INTEGER,
            description = "dump 的最大节点数，默认 400，上限 2000。节点太多会截断。",
            required = false
        )
    )

    // ------------------------------------------------------------ 权限弹窗

    override fun buildPermissionRequest(
        callId: String,
        args: Map<String, JsonElement>,
        argsPreview: String
    ): PendingToolPermission {
        val action = args.string("action")?.lowercase() ?: ACTION_STATUS
        val summary = when (action) {
            ACTION_DUMP -> "读取当前界面结构"
            ACTION_SCREENSHOT -> "截取当前屏幕"
            ACTION_CLICK -> "点击界面元素"
            ACTION_LONG_CLICK -> "长按界面元素"
            ACTION_SET_TEXT -> "向界面输入框写入文本"
            ACTION_SWIPE -> "在界面上滑动"
            ACTION_SCROLL -> "滚动界面"
            ACTION_GLOBAL -> "执行全局动作：${args.string("global") ?: "back"}"
            ACTION_LAUNCH -> "启动应用：${args.string("packageName") ?: "未知"}"
            ACTION_ENABLE -> "开启无障碍服务"
            ACTION_DISABLE -> "关闭无障碍服务"
            else -> "查询无障碍服务状态"
        }
        val target = args.string("viewId")?.let { "id=$it" }
            ?: args.string("text")?.let { "text=\"$it\"" }
            ?: args.int("x")?.let { x -> "坐标 ($x, ${args.int("y") ?: "?"})" }
        return PendingToolPermission(
            id = callId,
            toolName = name,
            title = "确认操作手机界面",
            summary = summary,
            details = buildString {
                append("通过无障碍服务操作整个手机界面（不限于本应用）。")
                if (target != null) append("\n目标：$target")
            },
            argsPreview = argsPreview
        )
    }

    // ------------------------------------------------------------ 执行

    override suspend fun execute(args: Map<String, JsonElement>): ToolResult {
        val action = args.string("action")?.lowercase() ?: ACTION_STATUS
        return try {
            when (action) {
                ACTION_ENABLE -> enableService()
                ACTION_DISABLE -> disableService()
                ACTION_STATUS -> status()
                ACTION_LAUNCH -> launchApp(args)
                ACTION_DUMP -> withService { it.dumpTree(maxDepth = args.int("maxDepth") ?: 12, maxNodes = args.int("maxNodes") ?: 400) }
                ACTION_SCREENSHOT -> screenshot()
                ACTION_CLICK -> click(args)
                ACTION_LONG_CLICK -> longClick(args)
                ACTION_SET_TEXT -> setText(args)
                ACTION_SWIPE -> swipe(args)
                ACTION_SCROLL -> scroll(args)
                ACTION_GLOBAL -> globalAction(args)
                else -> ToolResult.Error(
                    "未知 action：$action。可用值：${ACTIONS.joinToString("/")}",
                    code = "ACCESSIBILITY_BAD_ACTION"
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FileLogger.e(TAG, "无障碍操作失败: action=$action", e)
            ToolResult.Error("无障碍操作失败：${e.message}", code = "ACCESSIBILITY_FAILED")
        }
    }

    private fun status(): ToolResult {
        val service = AccessibilityBridge.service()
            ?: return ToolResult.Success(
                JsonPrimitive(
                    buildString {
                        appendLine("无障碍服务：未开启")
                        appendLine()
                        appendLine("开启方式（任选其一）：")
                        appendLine("1. 设置页「软件权限 → 无障碍控制」打开右侧开关；")
                        appendLine("2. 调用本工具的 action=enable：有 root 时自动写入系统设置并生效；")
                        appendLine("3. 手动到「设置 → 无障碍 → 已下载的服务 / 已安装的服务」中开启「AiCode 界面控制」；")
                        appendLine("4. 用 Root 工具执行：")
                        append("   settings put secure enabled_accessibility_services ${accessibilityController.componentName}")
                    }
                )
            )
        val packageName = service.activePackageName()
        return ToolResult.Success(
            JsonPrimitive(
                service.describeStatus() + "\n" +
                    if (packageName == null) "\n提示：当前活动窗口取不到包名，可能停在锁屏或系统权限弹窗上。" else ""
            )
        )
    }

    private suspend fun withService(block: suspend (AiAccessibilityService) -> String): ToolResult {
        val service = AccessibilityBridge.service()
            ?: return ToolResult.Error(
                "无障碍服务未开启。请先调用 action=enable，或让用户在系统设置中开启本应用的无障碍服务。",
                code = "ACCESSIBILITY_NOT_ENABLED"
            )
        return ToolResult.Success(JsonPrimitive(block(service)))
    }

    /**
     * 截屏：无障碍拿不到就让 [ScreenCaptureProvider] 回退到 root / Shizuku。
     *
     * 不少 ROM 会拒绝无障碍截屏，此时节点文本仍能读，但画面看不到——回退链保证「要么有图，
     * 要么给出可执行的替代建议」，不让能力静默失效。
     */
    private suspend fun screenshot(): ToolResult {
        val capture = screenCaptureProvider.capture()
            ?: return ToolResult.Error(
                buildString {
                    appendLine("截屏失败：无障碍截屏被系统拒绝（或不可用），root 与 Shizuku 通道也没拿到图。")
                    appendLine("可选做法：")
                    appendLine("1. 让用户开启 Shizuku 授权（设置 → 软件权限 → Shizuku）；")
                    appendLine("2. 已 root 时用 Root 工具直接跑 screencap 并把图带回（注意路径要可读）；")
                    append("3. 改用 action=dump 只读界面文本。")
                },
                code = "ACCESSIBILITY_SCREENSHOT_FAILED"
            )
        val data = JsonPrimitive(
            "已截屏（来源：${capture.source.label}）：${capture.width}×${capture.height}，文件 ${capture.file.absolutePath}"
        )
        return ToolResult.Success(
            data,
            images = listOf(
                AgentImage(mimeType = "image/jpeg", base64Data = capture.base64Data, path = capture.file.absolutePath)
            )
        )
    }

    private suspend fun click(args: Map<String, JsonElement>): ToolResult {
        val service = AccessibilityBridge.service()
            ?: return ToolResult.Error("无障碍服务未开启。请先调用 action=enable。", code = "ACCESSIBILITY_NOT_ENABLED")
        val x = args.float("x")
        val y = args.float("y")
        if (x != null && y != null && args.string("text").isNullOrBlank() && args.string("viewId").isNullOrBlank()) {
            val ok = service.tap(x, y, args.long("durationMs") ?: 60L)
            return if (ok) ToolResult.Success(JsonPrimitive("已点击坐标 ($x, $y)。"))
            else ToolResult.Error("坐标点击手势被系统取消。", code = "ACCESSIBILITY_GESTURE_CANCELLED")
        }
        val node = service.findNode(
            text = args.string("text"),
            viewId = args.string("viewId"),
            exact = args.boolean("exact") ?: false
        ) ?: return notFound(args)
        val ok = service.click(node)
        return if (ok) {
            ToolResult.Success(
                JsonPrimitive("已点击节点：${node.describeBrief()}")
            )
        } else {
            ToolResult.Error("点击未生效（节点不可点击且坐标手势被取消）。", code = "ACCESSIBILITY_CLICK_FAILED")
        }
    }

    private suspend fun longClick(args: Map<String, JsonElement>): ToolResult {
        val service = AccessibilityBridge.service()
            ?: return ToolResult.Error("无障碍服务未开启。请先调用 action=enable。", code = "ACCESSIBILITY_NOT_ENABLED")
        val bounds = android.graphics.Rect()
        val node = service.findNode(
            text = args.string("text"),
            viewId = args.string("viewId"),
            exact = args.boolean("exact") ?: false
        ) ?: return notFound(args)
        node.getBoundsInScreen(bounds)
        if (bounds.width() <= 0 || bounds.height() <= 0) {
            return ToolResult.Error("节点没有可点击区域。", code = "ACCESSIBILITY_NODE_NO_BOUNDS")
        }
        val ok = service.tap(
            bounds.centerX().toFloat(),
            bounds.centerY().toFloat(),
            args.long("durationMs") ?: LONG_CLICK_MS
        )
        return if (ok) ToolResult.Success(JsonPrimitive("已长按节点：${node.describeBrief()}"))
        else ToolResult.Error("长按手势被系统取消。", code = "ACCESSIBILITY_GESTURE_CANCELLED")
    }

    private suspend fun setText(args: Map<String, JsonElement>): ToolResult {
        val service = AccessibilityBridge.service()
            ?: return ToolResult.Error("无障碍服务未开启。请先调用 action=enable。", code = "ACCESSIBILITY_NOT_ENABLED")
        val value = args.string("value")
            ?: return ToolResult.Error("set_text 需要提供 value 参数。", code = "ACCESSIBILITY_MISSING_VALUE")
        val node = service.findNode(
            text = args.string("text"),
            viewId = args.string("viewId"),
            exact = args.boolean("exact") ?: false
        ) ?: return notFound(args)
        val ok = service.setText(node, value)
        return if (ok) ToolResult.Success(JsonPrimitive("已向节点写入文本：${node.describeBrief()}"))
        else ToolResult.Error(
            "写入失败：目标节点不是可编辑控件（常见于自定义输入框），可先 click 聚焦再用 Root 的 input 命令。",
            code = "ACCESSIBILITY_SET_TEXT_FAILED"
        )
    }

    private suspend fun swipe(args: Map<String, JsonElement>): ToolResult {
        val service = AccessibilityBridge.service()
            ?: return ToolResult.Error("无障碍服务未开启。请先调用 action=enable。", code = "ACCESSIBILITY_NOT_ENABLED")
        val x1 = args.float("x")
        val y1 = args.float("y")
        val x2 = args.float("x2")
        val y2 = args.float("y2")
        if (x1 == null || y1 == null || x2 == null || y2 == null) {
            return ToolResult.Error("swipe 需要 x / y / x2 / y2 四个坐标。", code = "ACCESSIBILITY_MISSING_COORDS")
        }
        val ok = service.swipe(x1, y1, x2, y2, args.long("durationMs") ?: 300L)
        return if (ok) ToolResult.Success(JsonPrimitive("已从 ($x1, $y1) 滑动到 ($x2, $y2)。"))
        else ToolResult.Error("滑动手势被系统取消。", code = "ACCESSIBILITY_GESTURE_CANCELLED")
    }

    private suspend fun scroll(args: Map<String, JsonElement>): ToolResult {
        val service = AccessibilityBridge.service()
            ?: return ToolResult.Error("无障碍服务未开启。请先调用 action=enable。", code = "ACCESSIBILITY_NOT_ENABLED")
        val direction = args.string("direction")?.lowercase() ?: "down"
        val node = if (args.string("text").isNullOrBlank() && args.string("viewId").isNullOrBlank()) {
            null
        } else {
            service.findNode(args.string("text"), args.string("viewId"), args.boolean("exact") ?: false)
        }
        val ok = service.scroll(direction, node)
        return if (ok) ToolResult.Success(JsonPrimitive("已向 $direction 滚动。"))
        else ToolResult.Error("没有可滚动的内容（或已到边界）。", code = "ACCESSIBILITY_SCROLL_NOOP")
    }

    private fun globalAction(args: Map<String, JsonElement>): ToolResult {
        val service = AccessibilityBridge.service()
            ?: return ToolResult.Error("无障碍服务未开启。请先调用 action=enable。", code = "ACCESSIBILITY_NOT_ENABLED")
        val name = args.string("global")?.lowercase() ?: "back"
        val action = when (name) {
            "back" -> AiAccessibilityService.GLOBAL_ACTION_BACK
            "home" -> AiAccessibilityService.GLOBAL_ACTION_HOME
            "recents" -> AiAccessibilityService.GLOBAL_ACTION_RECENTS
            "notifications" -> AiAccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> AiAccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
            "power_dialog" -> AiAccessibilityService.GLOBAL_ACTION_POWER_DIALOG
            "lock_screen" -> AiAccessibilityService.GLOBAL_ACTION_LOCK_SCREEN
            "screenshot" -> AiAccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT
            else -> return ToolResult.Error(
                "未知全局动作：$name。可用：back/home/recents/notifications/quick_settings/power_dialog/lock_screen/screenshot",
                code = "ACCESSIBILITY_BAD_GLOBAL_ACTION"
            )
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P && action >= AiAccessibilityService.GLOBAL_ACTION_LOCK_SCREEN) {
            return ToolResult.Error("锁屏/截屏全局动作需要 Android 9+。", code = "ACCESSIBILITY_UNSUPPORTED_API")
        }
        val ok = service.performGlobal(action)
        return if (ok) ToolResult.Success(JsonPrimitive("已执行全局动作：$name"))
        else ToolResult.Error("全局动作被系统拒绝：$name", code = "ACCESSIBILITY_GLOBAL_REJECTED")
    }

    private fun launchApp(args: Map<String, JsonElement>): ToolResult {
        val packageName = args.string("packageName")
            ?: return ToolResult.Error("launch 需要提供 packageName。", code = "ACCESSIBILITY_MISSING_PACKAGE")
        val intent = context.packageManager.getLaunchIntentForPackage(packageName)
            ?: return ToolResult.Error(
                "包 $packageName 没有可启动的入口（未安装或没有 Launcher Activity）。",
                code = "ACCESSIBILITY_APP_NOT_LAUNCHABLE"
            )
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            ToolResult.Success(JsonPrimitive("已启动 $packageName，可用 action=dump 查看界面。"))
        } catch (e: Exception) {
            FileLogger.e(TAG, "启动应用失败: $packageName", e)
            ToolResult.Error("启动失败：${e.message}", code = "ACCESSIBILITY_LAUNCH_FAILED")
        }
    }

    // ------------------------------------------------------------ 开关无障碍

    /**
     * 开启无障碍服务：有 root 直接写 secure settings（立即生效、无需用户点按），
     * 没有 root 则跳到系统无障碍设置页，由用户手动开启。
     *
     * 拼装与轮询统一在 [AccessibilityController]，设置页的无障碍开关复用同一套逻辑。
     */
    private suspend fun enableService(): ToolResult = when (accessibilityController.enable()) {
        AccessibilityEnableResult.ALREADY_ENABLED ->
            ToolResult.Success(JsonPrimitive("无障碍服务已在运行，无需重复开启。"))

        AccessibilityEnableResult.ENABLED_BY_ROOT ->
            ToolResult.Success(JsonPrimitive("已通过 root 开启无障碍服务，当前已连接。"))

        AccessibilityEnableResult.BIND_TIMEOUT -> ToolResult.Error(
            "已写入系统设置，但无障碍服务尚未绑定（系统可能拒绝或组件名不匹配）。" +
                "可稍后用 action=status 复查，或手动到系统设置开启。",
            code = "ACCESSIBILITY_BIND_TIMEOUT"
        )

        AccessibilityEnableResult.NEEDS_USER_ACTION -> ToolResult.Success(
            JsonPrimitive(
                buildString {
                    appendLine("未检测到可用 root，已打开系统无障碍设置页。")
                    appendLine("请用户在「已下载的服务 / 已安装的服务」中开启「AiCode 界面控制」，然后重试。")
                    append("也可用 Root 工具执行：settings put secure enabled_accessibility_services ${accessibilityController.componentName}")
                }
            )
        )
    }

    /** 关闭无障碍服务：有 root 从 secure settings 里摘掉本组件，否则只能引导用户手动关闭。 */
    private suspend fun disableService(): ToolResult =
        if (accessibilityController.disable()) {
            ToolResult.Success(JsonPrimitive("已通过 root 关闭无障碍服务。"))
        } else {
            ToolResult.Success(
                JsonPrimitive("未检测到可用 root，已打开系统无障碍设置页，请用户手动关闭「AiCode 界面控制」。")
            )
        }

    private fun notFound(args: Map<String, JsonElement>): ToolResult {
        val text = args.string("text")
        val viewId = args.string("viewId")
        return ToolResult.Error(
            "未找到匹配的界面节点（text=$text, viewId=$viewId）。先用 action=dump 看界面结构，再按真实文本/id 定位。",
            code = "ACCESSIBILITY_NODE_NOT_FOUND"
        )
    }
}

// ------------------------------------------------------------ 参数读取小工具

private fun Map<String, JsonElement>.string(key: String): String? =
    this[key]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }

private fun Map<String, JsonElement>.int(key: String): Int? =
    this[key]?.jsonPrimitive?.intOrNull

private fun Map<String, JsonElement>.long(key: String): Long? =
    this[key]?.jsonPrimitive?.longOrNull

private fun Map<String, JsonElement>.float(key: String): Float? =
    this[key]?.jsonPrimitive?.contentOrNull?.toFloatOrNull()

private fun Map<String, JsonElement>.boolean(key: String): Boolean? =
    this[key]?.jsonPrimitive?.booleanOrNull

/** 节点的一句话描述，用于工具结果回显（不给模型塞整棵树）。 */
private fun android.view.accessibility.AccessibilityNodeInfo.describeBrief(): String {
    val rect = android.graphics.Rect()
    getBoundsInScreen(rect)
    val className = className?.toString()?.substringAfterLast('.') ?: "?"
    val label = text?.toString()?.takeIf { it.isNotBlank() }
        ?: contentDescription?.toString()?.takeIf { it.isNotBlank() }
        ?: viewIdResourceName?.substringAfterLast('/')
        ?: "(无文本)"
    return "$className \"$label\" @[${rect.left},${rect.top}][${rect.right},${rect.bottom}]"
}