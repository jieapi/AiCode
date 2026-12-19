package com.aicode.feature.settings.di

import com.aicode.feature.settings.data.repository.KeepaliveSettingsRepository
import com.aicode.feature.terminal.domain.KeepalivePreferences
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

/** 把「后台保活」开关按 terminal 侧端口暴露。 */
@Singleton
class PreferenceKeepalivePreferences @Inject constructor(
    private val repository: KeepaliveSettingsRepository
) : KeepalivePreferences {

    override val enabledFlow: Flow<Boolean> = repository.enabledFlow

    override suspend fun isEnabled(): Boolean = repository.isEnabled()
}
