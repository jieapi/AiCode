package com.aicode.feature.plugin.domain

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * 宿主派发给插件的只读事件；payload 由 kotlinx.serialization 生成，字段名即协议。
 *
 * [spec] 没有 backing field，不进 payload；事件名由序列化的 `event` 判别键给出。
 * `chat.*` 事件共用 [ChatEvent] 的会话身份字段，全部扁平输出以保持与历史 payload 一致。
 */
@Serializable
sealed interface PluginObserveEvent {
    /** 路由与模式校验用的事件规格。 */
    val spec: HookEventSpec

    @Serializable
    @SerialName("app.started")
    data class AppStarted(
        val launchId: String,
        val startedAt: Long,
        val appVersion: String,
        val process: String = "main"
    ) : PluginObserveEvent {
        override val spec get() = HookEventSpec.APP_STARTED
    }

    @Serializable
    @SerialName("app.foreground.changed")
    data class AppForegroundChanged(val isForeground: Boolean) : PluginObserveEvent {
        override val spec get() = HookEventSpec.APP_FOREGROUND_CHANGED
    }

    /** 两个 key 都是工作区稳定键的 SHA-256，不含路径；[backendId] 在没有工作区时为 null。 */
    @Serializable
    @SerialName("workspace.changed")
    data class WorkspaceChanged(
        val previousWorkspaceKey: String?,
        val workspaceKey: String?,
        val backendId: String?
    ) : PluginObserveEvent {
        override val spec get() = HookEventSpec.WORKSPACE_CHANGED
    }

    @Serializable
    @SerialName("plugin.installed")
    data class PluginInstalled(
        val pluginId: String,
        val version: String,
        val installedAt: Long,
        val previousVersion: String?
    ) : PluginObserveEvent {
        override val spec get() = HookEventSpec.PLUGIN_INSTALLED
    }

    @Serializable
    @SerialName("plugin.uninstalled")
    data class PluginUninstalled(val pluginId: String, val version: String) : PluginObserveEvent {
        override val spec get() = HookEventSpec.PLUGIN_UNINSTALLED
    }

    @Serializable
    @SerialName("plugin.enabled")
    data class PluginEnabled(val pluginId: String, val version: String) : PluginObserveEvent {
        override val spec get() = HookEventSpec.PLUGIN_ENABLED
    }

    @Serializable
    @SerialName("plugin.disabled")
    data class PluginDisabled(val pluginId: String, val version: String) : PluginObserveEvent {
        override val spec get() = HookEventSpec.PLUGIN_DISABLED
    }

    @Serializable
    @SerialName("provider.model.added")
    data class ProviderModelAdded(val providerId: String, val model: String, val source: String = "user") : PluginObserveEvent {
        override val spec get() = HookEventSpec.PROVIDER_MODEL_ADDED
    }

    @Serializable
    @SerialName("provider.model.removed")
    data class ProviderModelRemoved(val providerId: String, val model: String, val source: String = "user") : PluginObserveEvent {
        override val spec get() = HookEventSpec.PROVIDER_MODEL_REMOVED
    }
}

/** `chat.*` 事件共用的会话身份：[sessionSource] 取 `local` / `external`，后两者仅外部会话有值。 */
@Serializable
sealed class ChatEvent : PluginObserveEvent {
    abstract val sessionId: String
    abstract val sessionSource: String
    abstract val pluginId: String?
    abstract val sourceKey: String?

    /** 归属补查把事件判定为外部会话时替换身份字段。 */
    abstract fun withIdentity(sessionSource: String, pluginId: String?, sourceKey: String?): ChatEvent

    @Serializable
    @SerialName("chat.session.created")
    data class SessionCreated(
        override val sessionId: String,
        override val sessionSource: String,
        override val pluginId: String?,
        override val sourceKey: String?,
        /** `user` 或 `plugin`。 */
        val source: String
    ) : ChatEvent() {
        override val spec get() = HookEventSpec.CHAT_SESSION_CREATED
        override fun withIdentity(sessionSource: String, pluginId: String?, sourceKey: String?) =
            copy(sessionSource = sessionSource, pluginId = pluginId, sourceKey = sourceKey)
    }

    @Serializable
    @SerialName("chat.session.selected")
    data class SessionSelected(
        override val sessionId: String,
        override val sessionSource: String,
        override val pluginId: String?,
        override val sourceKey: String?
    ) : ChatEvent() {
        override val spec get() = HookEventSpec.CHAT_SESSION_SELECTED
        override fun withIdentity(sessionSource: String, pluginId: String?, sourceKey: String?) =
            copy(sessionSource = sessionSource, pluginId = pluginId, sourceKey = sourceKey)
    }

    @Serializable
    @SerialName("chat.session.deleted")
    data class SessionDeleted(
        override val sessionId: String,
        override val sessionSource: String,
        override val pluginId: String?,
        override val sourceKey: String?
    ) : ChatEvent() {
        override val spec get() = HookEventSpec.CHAT_SESSION_DELETED
        override fun withIdentity(sessionSource: String, pluginId: String?, sourceKey: String?) =
            copy(sessionSource = sessionSource, pluginId = pluginId, sourceKey = sourceKey)
    }

    @Serializable
    @SerialName("chat.session.rewound")
    data class SessionRewound(
        override val sessionId: String,
        override val sessionSource: String,
        override val pluginId: String?,
        override val sourceKey: String?,
        val messageId: String,
        /** `code` / `conversation` / `both`。 */
        val option: String
    ) : ChatEvent() {
        override val spec get() = HookEventSpec.CHAT_SESSION_REWOUND
        override fun withIdentity(sessionSource: String, pluginId: String?, sourceKey: String?) =
            copy(sessionSource = sessionSource, pluginId = pluginId, sourceKey = sourceKey)
    }

    @Serializable
    @SerialName("chat.model.changed")
    data class ModelChanged(
        override val sessionId: String,
        override val sessionSource: String,
        override val pluginId: String?,
        override val sourceKey: String?,
        val previousProviderId: String?,
        val previousModel: String?,
        val providerId: String,
        val model: String
    ) : ChatEvent() {
        override val spec get() = HookEventSpec.CHAT_MODEL_CHANGED
        override fun withIdentity(sessionSource: String, pluginId: String?, sourceKey: String?) =
            copy(sessionSource = sessionSource, pluginId = pluginId, sourceKey = sourceKey)
    }

    @Serializable
    @SerialName("chat.reasoning_effort.changed")
    data class ReasoningEffortChanged(
        override val sessionId: String,
        override val sessionSource: String,
        override val pluginId: String?,
        override val sourceKey: String?,
        val previousEffort: String?,
        val effort: String
    ) : ChatEvent() {
        override val spec get() = HookEventSpec.CHAT_REASONING_EFFORT_CHANGED
        override fun withIdentity(sessionSource: String, pluginId: String?, sourceKey: String?) =
            copy(sessionSource = sessionSource, pluginId = pluginId, sourceKey = sourceKey)
    }

    @Serializable
    @SerialName("chat.mode.changed")
    data class ModeChanged(
        override val sessionId: String,
        override val sessionSource: String,
        override val pluginId: String?,
        override val sourceKey: String?,
        val previousMode: String,
        val mode: String,
        /** `user` / `agent` / `goal`。 */
        val source: String
    ) : ChatEvent() {
        override val spec get() = HookEventSpec.CHAT_MODE_CHANGED
        override fun withIdentity(sessionSource: String, pluginId: String?, sourceKey: String?) =
            copy(sessionSource = sessionSource, pluginId = pluginId, sourceKey = sourceKey)
    }

    @Serializable
    @SerialName("chat.messages.changed")
    data class MessagesChanged(
        override val sessionId: String,
        override val sessionSource: String,
        override val pluginId: String?,
        override val sourceKey: String?
    ) : ChatEvent() {
        override val spec get() = HookEventSpec.CHAT_MESSAGES_CHANGED
        override fun withIdentity(sessionSource: String, pluginId: String?, sourceKey: String?) =
            copy(sessionSource = sessionSource, pluginId = pluginId, sourceKey = sourceKey)
    }

    /** 待执行消息队列变化只携带会话身份，详情通过宿主 API 查询。 */
    @Serializable
    @SerialName("chat.queue.changed")
    data class QueueChanged(
        override val sessionId: String,
        override val sessionSource: String,
        override val pluginId: String?,
        override val sourceKey: String?
    ) : ChatEvent() {
        override val spec get() = HookEventSpec.CHAT_QUEUE_CHANGED
        override fun withIdentity(sessionSource: String, pluginId: String?, sourceKey: String?) =
            copy(sessionSource = sessionSource, pluginId = pluginId, sourceKey = sourceKey)
    }

    @Serializable
    @SerialName("chat.message.edited")
    data class MessageEdited(
        override val sessionId: String,
        override val sessionSource: String,
        override val pluginId: String?,
        override val sourceKey: String?,
        val messageId: String,
        val content: String?
    ) : ChatEvent() {
        override val spec get() = HookEventSpec.CHAT_MESSAGE_EDITED
        override fun withIdentity(sessionSource: String, pluginId: String?, sourceKey: String?) =
            copy(sessionSource = sessionSource, pluginId = pluginId, sourceKey = sourceKey)
    }

    @Serializable
    @SerialName("chat.messages.deleted")
    data class MessagesDeleted(
        override val sessionId: String,
        override val sessionSource: String,
        override val pluginId: String?,
        override val sourceKey: String?,
        val messageIds: List<String>
    ) : ChatEvent() {
        override val spec get() = HookEventSpec.CHAT_MESSAGES_DELETED
        override fun withIdentity(sessionSource: String, pluginId: String?, sourceKey: String?) =
            copy(sessionSource = sessionSource, pluginId = pluginId, sourceKey = sourceKey)
    }

    @Serializable
    @SerialName("chat.approval.changed")
    data class ApprovalChanged(
        override val sessionId: String,
        override val sessionSource: String,
        override val pluginId: String?,
        override val sourceKey: String?,
        val requestId: String,
        /** `tool` / `question` / `plan`。 */
        val kind: String,
        /** `pending` / `resolved` / `cancelled`。 */
        val status: String
    ) : ChatEvent() {
        override val spec get() = HookEventSpec.CHAT_APPROVAL_CHANGED
        override fun withIdentity(sessionSource: String, pluginId: String?, sourceKey: String?) =
            copy(sessionSource = sessionSource, pluginId = pluginId, sourceKey = sourceKey)
    }
}
