package com.aicode.feature.agent.presentation.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aicode.feature.agent.domain.dashboard.DashboardRefreshReason
import com.aicode.feature.agent.presentation.dashboard.ChatPluginDashboardsViewModel

/** 输入框上方的插件自定义面板列表，排在供应商面板之后；每个面板一张卡片，展开态互不影响。 */
@Composable
internal fun PluginDashboardBars(
    maxExpandedBodyHeight: Dp,
    forceCollapse: Boolean,
    modifier: Modifier = Modifier
) {
    val viewModel: ChatPluginDashboardsViewModel = hiltViewModel()
    val items by viewModel.items.collectAsStateWithLifecycle()
    val languageTag = LocalConfiguration.current.locales[0].toLanguageTag()

    items.forEach { item ->
        key(item.definition.key) {
            ProviderDashboardBar(
                title = item.definition.title.resolve(languageTag),
                state = item.state,
                onRefresh = { viewModel.refresh(DashboardRefreshReason.MANUAL, only = item.definition.key) },
                onRefreshByButton = { viewModel.refresh(DashboardRefreshReason.BUTTON, only = item.definition.key) },
                busy = item.busy,
                onSubmit = { actionId, formValues -> viewModel.submit(item.definition.key, actionId, formValues) },
                maxExpandedBodyHeight = maxExpandedBodyHeight,
                forceCollapse = forceCollapse,
                modifier = modifier
            )
        }
    }
}
