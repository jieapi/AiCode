package com.aicode.feature.plugin.domain

/**
 * 宿主支持的插件 hook 事件；清单 `contributes.hooks[].event` 只能取这里的值。
 *
 * 本枚举是事件名、模式与文档说明的唯一事实源：派发引擎按 [event] 索引插件 handler，
 * `scripts/sync-hook-events.mjs` 从这里生成 JSON Schema 的 `hookEvent` 枚举与文档事件表，
 * 清单解析按 [mode] 校验声明。新增事件只需加一项并重跑同步脚本。
 */
enum class HookEventSpec(
    val event: String,
    val mode: String = PluginHookModes.OBSERVE,
    /** 是否也推给可见的插件页面（`aicode.events.on`）。 */
    val deliverToPage: Boolean = false,
    /** 文档事件表中的「时机」列。 */
    val summary: String
) {
    APP_STARTED("app.started", summary = "App 主进程启动完成时；用于常驻插件初始化"),
    APP_FOREGROUND_CHANGED(
        "app.foreground.changed",
        deliverToPage = true,
        summary = "App 进程在前台与后台之间切换；不是页面打开、关闭或 App 退出"
    ),
    WORKSPACE_CHANGED(
        "workspace.changed",
        deliverToPage = true,
        summary = "当前工作区身份变化；同一工作区重连、刷新或重复选择不触发"
    ),

    CHAT_SESSION_CREATED(
        "chat.session.created",
        deliverToPage = true,
        summary = "使用者显式新建会话或插件调用 `chat.createSession`，成功写入后触发；不含空会话复用、启动补建及子代理创建"
    ),
    CHAT_SESSION_SELECTED(
        "chat.session.selected",
        deliverToPage = true,
        summary = "切换到当前工作区的另一可读取会话；重复选中不触发"
    ),
    CHAT_SESSION_DELETED(
        "chat.session.deleted",
        deliverToPage = true,
        summary = "会话删除成功后触发：本地会话级联删除的子会话逐个通知（含空会话回收与删除工作区时的会话清理）；外部会话源提供的会话被宿主删除时也会通知（`sessionSource=external`）"
    ),
    CHAT_SESSION_REWOUND(
        "chat.session.rewound",
        deliverToPage = true,
        summary = "使用者把会话回退到某条消息并实际执行回退后触发；`option` 为实际回退范围：`code`（仅回退代码）、`conversation`（仅回退会话）或 `both`（两者）；外部会话仅回退会话时为 `conversation`"
    ),
    CHAT_MODEL_CHANGED(
        "chat.model.changed",
        deliverToPage = true,
        summary = "使用者改动同一会话绑定的供应商或模型，成功写入后触发；本地会话与外部会话源提供的会话都会触发，不含默认模型补齐、Key 切换及切换会话"
    ),
    CHAT_REASONING_EFFORT_CHANGED(
        "chat.reasoning_effort.changed",
        deliverToPage = true,
        summary = "使用者改动同一会话的思考强度，成功写入后触发；本地会话与外部会话源提供的会话都会触发"
    ),
    CHAT_MODE_CHANGED(
        "chat.mode.changed",
        deliverToPage = true,
        summary = "会话模式实际变化；AI 申请退出 PLAN 时等待使用者批准，拒绝或取消不会触发"
    ),
    CHAT_MESSAGES_CHANGED(
        "chat.messages.changed",
        deliverToPage = true,
        summary = "新消息成功落库后按会话合并通知，不含流式增量、历史导入、编辑、删除与回退"
    ),
    CHAT_QUEUE_CHANGED(
        "chat.queue.changed",
        deliverToPage = true,
        summary = "会话待执行消息入队、取消或编辑后触发；不携带消息正文，队列详情通过 `chat.listQueuedMessages` 查询"
    ),
    CHAT_MESSAGE_EDITED(
        "chat.message.edited",
        deliverToPage = true,
        summary = "使用者编辑消息正文后触发；本地会话与外部会话源提供的会话都会触发，外部会话 `content` 携带编辑后的正文"
    ),
    CHAT_MESSAGES_DELETED(
        "chat.messages.deleted",
        deliverToPage = true,
        summary = "使用者删除消息后触发；删除用户消息时，其后的整轮消息一并计入；本地会话与外部会话源提供的会话都会触发"
    ),
    CHAT_APPROVAL_CHANGED(
        "chat.approval.changed",
        deliverToPage = true,
        summary = "聊天中的工具授权、提问或计划审批进入待处理状态、处理完毕或取消；不含插件私有授权"
    ),

    PLUGIN_INSTALLED("plugin.installed", summary = "插件安装或版本替换完成后；只通知该插件自身"),
    PLUGIN_UNINSTALLED("plugin.uninstalled", summary = "插件卸载生效前；安装目录与数据目录仍可访问"),
    PLUGIN_ENABLED("plugin.enabled", summary = "插件启用生效后；只通知该插件自身"),
    PLUGIN_DISABLED("plugin.disabled", summary = "插件停用生效前；此时插件仍可运行"),

    PROVIDER_MODEL_ADDED("provider.model.added", summary = "使用者在供应商设置里给本插件注册的供应商添加了模型；只发给提供该供应商的插件"),
    PROVIDER_MODEL_REMOVED("provider.model.removed", summary = "使用者在供应商设置里删除了本插件注册的供应商的模型；只发给提供该供应商的插件"),

    AGENT_RUN_STARTED("agent.run.started", summary = "一轮对话开始处理时"),
    AGENT_RUN_FINISHED("agent.run.finished", summary = "一轮对话结束时；内置及插件工作流均会报告成功、失败或取消"),
    AGENT_REQUEST_STARTED("agent.request.started", summary = "一次模型请求即将发出时"),
    AGENT_REQUEST_FINISHED("agent.request.finished", summary = "一次模型响应结束；成功、失败或取消都会发出"),
    AGENT_TOOL_STARTED("agent.tool.started", summary = "一次工具调用真正开始执行时"),
    AGENT_TOOL_FINISHED("agent.tool.finished", summary = "一次工具调用结束；成功或失败"),
    AGENT_COMPACTION("agent.compaction", summary = "上下文被压缩时"),

    AGENT_TOOL_BEFORE("agent.tool.before", PluginHookModes.TRANSFORM, summary = "一次工具调用执行前；可拒绝或改写参数，改写后重新走完整权限判断"),
    AGENT_TOOL_AFTER("agent.tool.after", PluginHookModes.TRANSFORM, summary = "一次工具调用成功结束后；可改写结果的 `data`"),
    AGENT_HTTP_BEFORE("agent.http.before", PluginHookModes.TRANSFORM, summary = "每次实际发出 provider HTTP 请求前；可改写 URL、headers 与 JSON body"),
    CHAT_MESSAGE_DISPLAY(
        "chat.message.display",
        PluginHookModes.TRANSFORM,
        summary = "本机原生聊天中已经完成、可读的助手消息的显示转换；只允许 `transform`，返回值只用于聊天界面投影"
    ),
    AGENT_PERMISSION_REVIEW(
        "agent.permission.review",
        PluginHookModes.REVIEW,
        summary = "宿主判定需要使用者确认后、弹窗前的代审核；返回 allow / deny / pass"
    ),

    BACKUP_EXPORT_BEFORE("backup.export.before", summary = "一次备份准备写入归档前；需声明 `contributes.backup` 并由使用者授权"),
    BACKUP_IMPORT_FINISHED("backup.import.finished", summary = "一次还原完成、插件区段已解到暂存目录后；需声明 `contributes.backup` 并由使用者授权");

    companion object {
        /** 全部事件名；清单解析据此校验 `event`。 */
        val ALL_EVENTS: Set<String> = entries.map { it.event }.toSet()

        /** 只允许 `mode: "transform"` 的事件。 */
        val TRANSFORM_EVENTS: Set<String> = entries.filter { it.mode == PluginHookModes.TRANSFORM }.map { it.event }.toSet()

        /** 只允许 `mode: "review"` 的事件。 */
        val REVIEW_EVENTS: Set<String> = entries.filter { it.mode == PluginHookModes.REVIEW }.map { it.event }.toSet()

        /** 涉及备份文件与使用者数据的事件；声明这些事件必须同时声明 contributes.backup。 */
        val BACKUP_EVENTS: Set<String> = entries.filter {
            it == BACKUP_EXPORT_BEFORE || it == BACKUP_IMPORT_FINISHED
        }.map { it.event }.toSet()

        fun byEvent(event: String): HookEventSpec? = entries.firstOrNull { it.event == event }
    }
}
