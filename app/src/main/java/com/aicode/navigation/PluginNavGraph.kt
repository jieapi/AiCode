package com.aicode.navigation

import androidx.compose.material3.MaterialTheme
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.luminance
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import com.aicode.feature.plugin.presentation.PluginsViewModel
import com.aicode.feature.plugin.presentation.currentLanguageTag
import com.aicode.feature.plugin.presentation.drawer.AllToolsScreen
import com.aicode.feature.plugin.presentation.drawer.ProjectToolsViewModel
import com.aicode.feature.plugin.presentation.drawer.ToolDetailScreen
import com.aicode.feature.plugin.presentation.drawer.ToolUnavailableScreen

/** 插件工具相关路由：全部工具列表与工具详情。 */
internal fun NavGraphBuilder.pluginNavGraph(
    navController: NavHostController,
    projectToolsViewModel: ProjectToolsViewModel,
    pluginsViewModel: PluginsViewModel,
    returnFromToolDetail: () -> Unit
) {
    composable("plugin_all_tools") {
        val allTools by projectToolsViewModel.activePluginTools.collectAsStateWithLifecycle()
        val tools by projectToolsViewModel.projectTools.collectAsStateWithLifecycle()
        val enabledKeys = remember(tools) { tools.map { it.toolKey }.toSet() }

        AllToolsScreen(
            availableTools = allTools,
            enabledToolKeys = enabledKeys,
            onBack = { navController.popBackStack() },
            onAddTool = { tool -> projectToolsViewModel.addToolToProject(tool) },
            onRemoveTool = { tool -> projectToolsViewModel.removeToolFromProject(tool.key) },
            onViewDetail = { tool ->
                projectToolsViewModel.selectTool(tool)
                navController.navigate("plugin_tool_detail/${tool.key}")
            }
        )
    }
    composable("plugin_tool_detail/{toolKey}") { backStackEntry ->
        val toolKey = backStackEntry.arguments?.getString("toolKey").orEmpty()
        LaunchedEffect(toolKey) {
            projectToolsViewModel.selectToolByKey(toolKey)
        }
        val tool by projectToolsViewModel.selectedTool.collectAsStateWithLifecycle()

        BackHandler { returnFromToolDetail() }
        if (tool != null) {
            val languageTag = currentLanguageTag()
            val pageDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
            ToolDetailScreen(
                tool = tool!!,
                languageTag = languageTag,
                bridgeFactory = { page, post, onClose ->
                    pluginsViewModel.createWebBridge(
                        page = page,
                        pluginVersion = page.pluginVersion,
                        languageTag = languageTag,
                        theme = { if (pageDark) "dark" else "light" },
                        onClosePage = onClose,
                        post = post
                    )
                },
                onBack = returnFromToolDetail
            )
        } else {
            ToolUnavailableScreen(onBack = returnFromToolDetail)
        }
    }
}
