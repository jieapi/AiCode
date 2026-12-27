package com.aicode.feature.plugin.domain

import com.aicode.feature.agent.domain.hook.AgentObserveEvent
import java.io.File
import kotlin.reflect.KClass
import kotlinx.serialization.InternalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.serializerOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [HookEventSpec] 是事件名、模式与文档的唯一事实源：每个事件恰好对应一个可序列化事件类，枚举与 JSON Schema 对账。 */
class HookEventSpecTest {

    /** 每个事件规格对应的唯一事件类；序列化后的 `event` 判别键必须等于规格的事件名。 */
    private val EVENT_CLASSES: Map<HookEventSpec, KClass<*>> = mapOf(
        HookEventSpec.APP_STARTED to PluginObserveEvent.AppStarted::class,
        HookEventSpec.APP_FOREGROUND_CHANGED to PluginObserveEvent.AppForegroundChanged::class,
        HookEventSpec.WORKSPACE_CHANGED to PluginObserveEvent.WorkspaceChanged::class,
        HookEventSpec.PLUGIN_INSTALLED to PluginObserveEvent.PluginInstalled::class,
        HookEventSpec.PLUGIN_UNINSTALLED to PluginObserveEvent.PluginUninstalled::class,
        HookEventSpec.PLUGIN_ENABLED to PluginObserveEvent.PluginEnabled::class,
        HookEventSpec.PLUGIN_DISABLED to PluginObserveEvent.PluginDisabled::class,
        HookEventSpec.PROVIDER_MODEL_ADDED to PluginObserveEvent.ProviderModelAdded::class,
        HookEventSpec.PROVIDER_MODEL_REMOVED to PluginObserveEvent.ProviderModelRemoved::class,
        HookEventSpec.CHAT_SESSION_CREATED to ChatEvent.SessionCreated::class,
        HookEventSpec.CHAT_SESSION_SELECTED to ChatEvent.SessionSelected::class,
        HookEventSpec.CHAT_SESSION_DELETED to ChatEvent.SessionDeleted::class,
        HookEventSpec.CHAT_SESSION_REWOUND to ChatEvent.SessionRewound::class,
        HookEventSpec.CHAT_MODEL_CHANGED to ChatEvent.ModelChanged::class,
        HookEventSpec.CHAT_REASONING_EFFORT_CHANGED to ChatEvent.ReasoningEffortChanged::class,
        HookEventSpec.CHAT_MODE_CHANGED to ChatEvent.ModeChanged::class,
        HookEventSpec.CHAT_MESSAGES_CHANGED to ChatEvent.MessagesChanged::class,
        HookEventSpec.CHAT_QUEUE_CHANGED to ChatEvent.QueueChanged::class,
        HookEventSpec.CHAT_MESSAGE_EDITED to ChatEvent.MessageEdited::class,
        HookEventSpec.CHAT_MESSAGES_DELETED to ChatEvent.MessagesDeleted::class,
        HookEventSpec.CHAT_APPROVAL_CHANGED to ChatEvent.ApprovalChanged::class,
        HookEventSpec.AGENT_RUN_STARTED to AgentObserveEvent.RunStarted::class,
        HookEventSpec.AGENT_RUN_FINISHED to AgentObserveEvent.RunFinished::class,
        HookEventSpec.AGENT_REQUEST_STARTED to AgentObserveEvent.RequestStarted::class,
        HookEventSpec.AGENT_REQUEST_FINISHED to AgentObserveEvent.RequestFinished::class,
        HookEventSpec.AGENT_TOOL_STARTED to AgentObserveEvent.ToolStarted::class,
        HookEventSpec.AGENT_TOOL_FINISHED to AgentObserveEvent.ToolFinished::class,
        HookEventSpec.AGENT_COMPACTION to AgentObserveEvent.Compaction::class
    )

    /** 可写事件：payload 由调用方按需构造，没有只读事件类。 */
    private val WRITABLE = setOf(
        HookEventSpec.AGENT_TOOL_BEFORE,
        HookEventSpec.AGENT_TOOL_AFTER,
        HookEventSpec.AGENT_HTTP_BEFORE,
        HookEventSpec.CHAT_MESSAGE_DISPLAY,
        HookEventSpec.AGENT_PERMISSION_REVIEW
    )

    /** 没有只读事件类的事件：可写 hook 由调用方按需构造 payload，备份事件由备份服务直接调用插件。 */
    private val WITHOUT_EVENT_CLASS = WRITABLE + setOf(
        HookEventSpec.BACKUP_EXPORT_BEFORE,
        HookEventSpec.BACKUP_IMPORT_FINISHED
    )

    @OptIn(InternalSerializationApi::class)
    @Test
    fun everySpecMapsToExactlyOneEventClassWithMatchingDiscriminator() {
        assertEquals(
            "事件规格必须恰好落在「有事件类」或「无事件类」之一",
            HookEventSpec.entries.toSet(),
            EVENT_CLASSES.keys + WITHOUT_EVENT_CLASS
        )
        assertTrue("同一规格不能同时出现在两张表里", EVENT_CLASSES.keys.intersect(WITHOUT_EVENT_CLASS).isEmpty())
        assertEquals("两个规格不能共用一个事件类", EVENT_CLASSES.size, EVENT_CLASSES.values.toSet().size)
        assertTrue("可写事件都不该是 observe 模式", WRITABLE.all { it.mode != PluginHookModes.OBSERVE })
        assertTrue(
            "备份事件是 observe 模式但不经只读事件类派发",
            HookEventSpec.BACKUP_EVENTS.all { event -> HookEventSpec.byEvent(event)!!.mode == PluginHookModes.OBSERVE }
        )

        for ((spec, klass) in EVENT_CLASSES) {
            @Suppress("UNCHECKED_CAST")
            val serializer: KSerializer<*> = (klass as KClass<Any>).serializerOrNull()
                ?: throw AssertionError("${klass.simpleName} 不是 @Serializable 类型")
            assertEquals(
                "${spec.name} 的事件名与 ${klass.simpleName} 的 @SerialName 不一致",
                spec.event,
                serializer.descriptor.serialName
            )
        }
    }

    @Test
    fun allEventsMatchPluginSchemaHookEventEnum() {
        val schema = listOf(File("plugins/schema/plugin.schema.json"), File("../plugins/schema/plugin.schema.json"))
            .firstOrNull { it.isFile }
            ?: throw AssertionError("找不到 plugins/schema/plugin.schema.json，工作目录: ${File(".").absolutePath}")
        val enum = Json.parseToJsonElement(schema.readText()).jsonObject.getValue("\$defs").jsonObject
            .getValue("hookEvent").jsonObject.getValue("enum").jsonArray
            .map { it.jsonPrimitive.content }

        assertEquals("HookEventSpec 与 JSON Schema 的 hookEvent 枚举不一致", HookEventSpec.entries.map { it.event }, enum)
        assertEquals(HookEventSpec.ALL_EVENTS, enum.toSet())
    }

    @Test
    fun modeSetsAndLookupAreConsistent() {
        assertEquals(HookEventSpec.entries.size, HookEventSpec.ALL_EVENTS.size)
        assertFalse(HookEventSpec.TRANSFORM_EVENTS.isEmpty())
        assertFalse(HookEventSpec.REVIEW_EVENTS.isEmpty())
        assertEquals(
            HookEventSpec.entries.filter { it.mode == PluginHookModes.TRANSFORM }.map { it.event }.toSet(),
            HookEventSpec.TRANSFORM_EVENTS
        )
        assertEquals(
            HookEventSpec.entries.filter { it.mode == PluginHookModes.REVIEW }.map { it.event }.toSet(),
            HookEventSpec.REVIEW_EVENTS
        )
        assertEquals(
            setOf(HookEventSpec.BACKUP_EXPORT_BEFORE.event, HookEventSpec.BACKUP_IMPORT_FINISHED.event),
            HookEventSpec.BACKUP_EVENTS
        )
        assertTrue(HookEventSpec.BACKUP_EVENTS.intersect(HookEventSpec.TRANSFORM_EVENTS).isEmpty())
        for (spec in HookEventSpec.entries) {
            assertEquals(spec, HookEventSpec.byEvent(spec.event))
        }
        assertNull(HookEventSpec.byEvent("not.an.event"))
    }
}
