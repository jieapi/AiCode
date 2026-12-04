package com.aicode.feature.agent.presentation.component

import com.aicode.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 工具（及动作）→ 运行状态文案的归类。
 *
 * 这张表决定了聊天里"正在做什么"说的是不是人话：键必须与 ToolRegistry 注册名一致（忽略大小写），
 * 同一个工具的不同动作要分开说（给子代理发消息不是创建子代理），未归类的（自定义工具、工具名缺失）
 * 必须落到通用兜底，不能猜错场景。
 */
class ToolRunningLabelTest {

    @Test
    fun fileTools_mapToTheirOwnScenario() {
        assertEquals(R.string.chat_status_reading_file, toolRunningLabelRes("readFile"))
        assertEquals(R.string.chat_status_editing_file, toolRunningLabelRes("editFile"))
        assertEquals(R.string.chat_status_writing_file, toolRunningLabelRes("writeFile"))
        assertEquals(R.string.chat_status_listing_dir, toolRunningLabelRes("list"))
        assertEquals(R.string.chat_status_sending_file, toolRunningLabelRes("sendFile"))
        assertEquals(R.string.chat_status_viewing_image, toolRunningLabelRes("viewImage"))
        assertEquals(R.string.chat_status_generating_image, toolRunningLabelRes("generateImage"))
    }

    @Test
    fun workspaceSearch_isNotWebSearch() {
        // search 是容器内 ripgrep 搜文本，与联网无关
        assertEquals(R.string.chat_status_searching_files, toolRunningLabelRes("search"))
        assertEquals(R.string.chat_status_searching_web, toolRunningLabelRes("websearch"))
        assertEquals(R.string.chat_status_fetching_page, toolRunningLabelRes("webFetch"))
        assertEquals(R.string.chat_status_browsing_web, toolRunningLabelRes("browser"))
    }

    @Test
    fun shellTools_nameTheirOwnTarget() {
        assertEquals(R.string.chat_status_running_command, toolRunningLabelRes("bash"))
        assertEquals(
            R.string.chat_status_running_command,
            toolRunningLabelRes("terminal", """{"action":"start"}""")
        )
        assertEquals(
            R.string.chat_status_using_terminal,
            toolRunningLabelRes("terminal", """{"action":"read"}""")
        )
        assertEquals(R.string.chat_status_running_system_command, toolRunningLabelRes("Shizuku"))
    }

    @Test
    fun subagentTool_labelsFollowItsAction() {
        assertEquals(R.string.chat_status_starting_subagent, toolRunningLabelRes("task"))
        assertEquals(
            R.string.chat_status_starting_subagent,
            toolRunningLabelRes("task", """{"action":"create"}""")
        )
        assertEquals(
            R.string.chat_status_messaging_subagent,
            toolRunningLabelRes("task", """{"action":"send"}""")
        )
        assertEquals(
            R.string.chat_status_reading_subagent,
            toolRunningLabelRes("task", """{"action":"read"}""")
        )
        assertEquals(
            R.string.chat_status_stopping_subagent,
            toolRunningLabelRes("task", """{"action":"stop"}""")
        )
        assertEquals(
            R.string.chat_status_deleting_subagent,
            toolRunningLabelRes("task", """{"action":"del"}""")
        )
        assertEquals(
            R.string.chat_status_listing_subagents,
            toolRunningLabelRes("task", """{"action":"list"}""")
        )
        assertEquals(R.string.chat_status_reporting_parent, toolRunningLabelRes("messageParent"))
    }

    @Test
    fun memoryTool_distinguishesReadsFromWrites() {
        assertEquals(
            R.string.chat_status_reading_memory,
            toolRunningLabelRes("memory", """{"action":"read"}""")
        )
        assertEquals(
            R.string.chat_status_reading_memory,
            toolRunningLabelRes("memory", """{"action":"list"}""")
        )
        assertEquals(
            R.string.chat_status_writing_memory,
            toolRunningLabelRes("memory", """{"action":"save"}""")
        )
        assertEquals(
            R.string.chat_status_writing_memory,
            toolRunningLabelRes("memory", """{"action":"edit"}""")
        )
        assertEquals(
            R.string.chat_status_deleting_memory,
            toolRunningLabelRes("memory", """{"action":"delete"}""")
        )
    }

    @Test
    fun configAndInteractionTools_haveTheirOwnLabels() {
        assertEquals(R.string.chat_status_loading_skill, toolRunningLabelRes("loadSkill"))
        assertEquals(R.string.chat_status_switching_mode, toolRunningLabelRes("planMode"))
        assertEquals(R.string.chat_status_configuring_mcp, toolRunningLabelRes("manageMcp"))
        assertEquals(R.string.chat_status_updating_goal, toolRunningLabelRes("goalStatus"))
        assertEquals(R.string.chat_status_updating_todo, toolRunningLabelRes("todo"))
        assertEquals(R.string.chat_status_asking_user, toolRunningLabelRes("askUserQuestion"))
    }

    @Test
    fun everyBuiltInTool_hasItsOwnLabel() {
        // 与 ToolRegistry 注册名同步：新增内置工具若忘了进归类表，会在这里失败而不是静默落到「正在调用工具」
        listOf(
            "Bash", "editFile", "writeFile", "readFile", "list", "sendFile", "viewImage",
            "search", "websearch", "webfetch", "browser", "terminal", "Shizuku",
            "askUserQuestion", "todo", "task", "memory", "messageParent",
            "generateImage", "loadSkill", "planMode", "manageMcp", "goalStatus",
        ).forEach { name ->
            assertNotEquals(name, R.string.chat_status_calling_tool, toolRunningLabelRes(name))
        }
    }

    @Test
    fun dynamicTools_areGroupedByNamespace() {
        assertEquals(R.string.chat_status_calling_mcp_tool, toolRunningLabelRes("mcp__filesystem__read"))
        assertEquals(R.string.chat_status_calling_plugin_tool, toolRunningLabelRes("plugin__sample__search"))
        assertEquals(R.string.chat_status_calling_tool, toolRunningLabelRes("custom_tool"))
    }

    @Test
    fun malformedArgs_fallBackToTheToolDefault() {
        // 参数还在流式（残缺 JSON）或缺参数时，按工具名的默认动作说，不猜
        assertEquals(R.string.chat_status_starting_subagent, toolRunningLabelRes("task", """{"action":"""))
        assertEquals(R.string.chat_status_starting_subagent, toolRunningLabelRes("task", null))
        assertEquals(R.string.chat_status_reading_memory, toolRunningLabelRes("memory", "not json"))
    }

    @Test
    fun unknownOrMissingTool_fallsBackToGenericLabel() {
        // 自定义工具、工具名缺失：一律「正在调用工具」，不猜具体场景
        listOf("", null).forEach { name ->
            assertEquals("$name", R.string.chat_status_calling_tool, toolRunningLabelRes(name))
        }
    }

    @Test
    fun toolPreparation_showsProgressWhileWaitingForArguments() {
        assertTrue(shouldShowToolPreparation(
            preparingTool = "editFile", isBusy = true,
            isCompacting = false, awaitingUserInput = false,
        ))
    }

    @Test
    fun toolPreparation_doesNotCompeteWithUserInputOrCompaction() {
        assertFalse(shouldShowToolPreparation("editFile", true, false, true))
        assertFalse(shouldShowToolPreparation("editFile", true, true, false))
    }

    @Test
    fun toolPreparation_isHiddenWhenNoToolIsPreparingOrTaskFinished() {
        assertFalse(shouldShowToolPreparation(null, true, false, false))
        assertFalse(shouldShowToolPreparation("editFile", false, false, false))
    }

    @Test
    fun matchingIsCaseInsensitive() {
        assertEquals(toolRunningLabelRes("editfile"), toolRunningLabelRes("EditFile"))
        assertEquals(toolRunningLabelRes("bash"), toolRunningLabelRes("BASH"))
        assertEquals(toolRunningLabelRes("shizuku"), toolRunningLabelRes("Shizuku"))
    }
}