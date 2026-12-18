package com.aicode.navigation

import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import com.aicode.feature.browser.presentation.BrowserScreen
import com.aicode.feature.browser.presentation.BrowserViewModel
import com.aicode.feature.credentials.presentation.component.CredentialScreen
import com.aicode.feature.credentials.presentation.CredentialViewModel
import com.aicode.feature.git.presentation.GitViewModel
import com.aicode.feature.git.presentation.component.GitScreen
import com.aicode.feature.terminal.presentation.TerminalViewModel
import com.aicode.feature.terminal.presentation.component.TerminalScreen

/** 终端 / 浏览器 / Git / 凭据四个全屏工具路由。 */
internal fun NavGraphBuilder.toolsNavGraph(
    navController: NavHostController,
    openFile: (String, Int) -> Unit
) {
    composable("terminal") { entry ->
        val terminalViewModel: TerminalViewModel = hiltViewModel()
        TerminalScreen(
            viewModel = terminalViewModel,
            onNavigateBack = {
                // 退场期间仍可能收到点击，不能弹出已经成为当前页的聊天首页。
                if (navController.currentBackStackEntry === entry) {
                    navController.popBackStack()
                }
            }
        )
    }
    composable("browser") {
        val browserViewModel: BrowserViewModel = hiltViewModel()
        BrowserScreen(
            browserManager = browserViewModel.browserManager,
            onNavigateBack = { navController.popBackStack() }
        )
    }
    composable("git") {
        val gitViewModel: GitViewModel = hiltViewModel()
        GitScreen(
            viewModel = gitViewModel,
            onNavigateToCredentials = { navController.navigate("credentials") },
            onNavigateBack = { navController.popBackStack() },
            onOpenFile = { path -> openFile(path, 0) }
        )
    }
    composable("credentials") {
        val credentialViewModel: CredentialViewModel = hiltViewModel()
        CredentialScreen(
            viewModel = credentialViewModel,
            onNavigateBack = { navController.popBackStack() }
        )
    }
}
