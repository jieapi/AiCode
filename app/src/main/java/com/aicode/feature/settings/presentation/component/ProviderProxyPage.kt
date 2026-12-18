package com.aicode.feature.settings.presentation.component

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.aicode.feature.settings.data.repository.ProxyConfig
import com.aicode.feature.settings.domain.model.ProxyType
import com.aicode.feature.settings.presentation.SettingsViewModel
import compose.icons.FeatherIcons
import compose.icons.feathericons.ArrowLeft
import androidx.compose.ui.res.stringResource
import com.aicode.R
import com.aicode.core.ui.settingsPageBackground

/** 提供商类型选择底部弹窗，样式与主题选择弹窗一致。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProviderProxyPage(
    config: ProxyConfig,
    testState: SettingsViewModel.ProxyTestUiState,
    onBack: () -> Unit,
    onSetEnabled: (Boolean) -> Unit,
    onSetType: (ProxyType) -> Unit,
    onSetHost: (String) -> Unit,
    onSetPort: (Int) -> Unit,
    onSetUsername: (String) -> Unit,
    onSetPassword: (String) -> Unit,
    onTestProxy: (String) -> Unit
) {
    Scaffold(
        containerColor = settingsPageBackground(),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.proxy_title)) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = settingsPageBackground(),
                    titleContentColor = MaterialTheme.colorScheme.onBackground
                ),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(FeatherIcons.ArrowLeft, contentDescription = stringResource(R.string.common_back))
                    }
                }
            )
        }
    ) { padding ->
        ProxySection(
            config = config,
            testState = testState,
            onTestProxy = onTestProxy,
            onSetEnabled = onSetEnabled,
            onSetType = onSetType,
            onSetHost = onSetHost,
            onSetPort = onSetPort,
            onSetUsername = onSetUsername,
            onSetPassword = onSetPassword,
            onSetNoProxy = {},
            showNoProxy = false,
            modifier = Modifier.padding(padding)
        )
    }
}
