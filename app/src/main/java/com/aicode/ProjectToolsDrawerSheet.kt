package com.aicode

import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import com.aicode.core.ui.EndDrawerState
import com.aicode.core.ui.drawerWidth
import com.aicode.feature.plugin.presentation.drawer.ProjectToolsDrawer
import com.aicode.feature.plugin.presentation.drawer.ProjectToolsViewModel
import com.aicode.feature.settings.presentation.component.settingsPageBackground
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** 右侧「项目工具」抽屉的整页内容。 */
@Composable
internal fun ProjectToolsDrawerSheet(
    projectToolsViewModel: ProjectToolsViewModel,
    listState: LazyListState,
    navController: NavHostController,
    rightDrawerState: EndDrawerState,
    scope: CoroutineScope,
    onToolDetailOpened: () -> Unit
) {
    ModalDrawerSheet(
        drawerShape = RectangleShape,
        drawerContainerColor = settingsPageBackground(),
        drawerTonalElevation = 0.dp,
        modifier = Modifier.width(drawerWidth())
    ) {
        val tools by projectToolsViewModel.projectTools.collectAsStateWithLifecycle()
        val activeTools by projectToolsViewModel.activePluginTools.collectAsStateWithLifecycle()
        val toolsMap = remember(activeTools) { activeTools.associateBy { it.key } }

        ProjectToolsDrawer(
            workspacePath = projectToolsViewModel.currentWorkspacePath,
            tools = tools,
            pluginToolsMap = toolsMap,
            listState = listState,
            onOpenToolDetail = { tool, item ->
                onToolDetailOpened()
                scope.launch { rightDrawerState.close() }
                projectToolsViewModel.selectTool(tool)
                navController.navigate("plugin_tool_detail/${tool.key}")
            },
            onOpenAllTools = {
                scope.launch { rightDrawerState.close() }
                navController.navigate("plugin_all_tools")
            }
        )
    }
}
