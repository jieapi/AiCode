package com.aicode.feature.settings.presentation.section

import com.aicode.core.net.DEFAULT_GITHUB_MIRROR
import com.aicode.feature.settings.data.repository.GitHubMirrorSettingsRepository
import dagger.hilt.android.scopes.ViewModelScoped
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** GitHub 加速镜像（偏好设置 → 网络）：更新包、插件商店、仓库数据与插件进程共用，空串表示直连。 */
@ViewModelScoped
class GitHubMirrorStateHolder @Inject constructor(
    private val repository: GitHubMirrorSettingsRepository
) : SectionStateHolder() {
    private val _mirror = MutableStateFlow(DEFAULT_GITHUB_MIRROR)
    val mirror: StateFlow<String> = _mirror.asStateFlow()

    override fun onAttached() {
        viewModelScope.launch {
            repository.mirror.collect { _mirror.value = it }
        }
    }

    fun setMirror(value: String) {
        viewModelScope.launch { repository.setMirror(value) }
    }
}
