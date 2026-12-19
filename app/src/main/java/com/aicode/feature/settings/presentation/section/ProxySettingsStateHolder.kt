package com.aicode.feature.settings.presentation.section

import android.content.Context
import com.aicode.core.net.AppProxy
import com.aicode.core.net.ProxyConfig
import com.aicode.feature.settings.data.repository.ProxySettingsRepository
import com.aicode.core.net.ProxyType
import com.aicode.feature.settings.presentation.SettingsViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.android.scopes.ViewModelScoped
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@ViewModelScoped
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ProxySettingsStateHolder @Inject constructor(
    @ApplicationContext private val context: Context,
    private val proxySettingsRepository: ProxySettingsRepository
) : SectionStateHolder() {
    // ── 全局代理 ──

    /** 全局代理配置快照（SharedPreferences 即时读写，改即对新连接生效）。 */
    val proxyConfig: StateFlow<ProxyConfig> = proxySettingsRepository.config

    private val _proxyTestState = MutableStateFlow<SettingsViewModel.ProxyTestUiState>(SettingsViewModel.ProxyTestUiState.Idle)
    val proxyTestState: StateFlow<SettingsViewModel.ProxyTestUiState> = _proxyTestState.asStateFlow()

    fun setProxyEnabled(enabled: Boolean) = proxySettingsRepository.setEnabled(enabled)
    fun setProxyType(type: ProxyType) = proxySettingsRepository.setType(type)
    fun setProxyHost(host: String) = proxySettingsRepository.setHost(host)
    fun setProxyPort(port: Int) = proxySettingsRepository.setPort(port)
    fun setProxyUsername(username: String) = proxySettingsRepository.setUsername(username)
    fun setProxyPassword(password: String) = proxySettingsRepository.setPassword(password)
    fun setProxyNoProxy(noProxy: String) = proxySettingsRepository.setNoProxy(noProxy)

    fun testProxy(probeUrl: String) = testProxy(proxySettingsRepository.config.value, probeUrl)

    /** 测任意一份代理配置（供提供商代理独立页复用表单态配置）。 */
    fun testProxy(cfg: ProxyConfig, probeUrl: String) {
        if (_proxyTestState.value is SettingsViewModel.ProxyTestUiState.Testing) return
        _proxyTestState.value = SettingsViewModel.ProxyTestUiState.Testing
        viewModelScope.launch {
            val result = AppProxy.testProxy(context, cfg, probeUrl)
            _proxyTestState.value = if (result.ok) {
                SettingsViewModel.ProxyTestUiState.Success(result.message)
            } else {
                SettingsViewModel.ProxyTestUiState.Error(result.message)
            }
        }
    }
}
