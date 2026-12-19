package com.aicode.feature.settings.di

import com.aicode.feature.execution.domain.SshTuning
import com.aicode.feature.settings.data.repository.GeneralSettingsRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

/** 把「偏好设置」里的 SSH 调优项按 execution 端口暴露。 */
@Singleton
class PreferenceSshTuning @Inject constructor(
    repository: GeneralSettingsRepository
) : SshTuning {

    override val sftpChannelLimit: Flow<Int> = repository.sftpChannelLimitFlow
}

@Module
@InstallIn(SingletonComponent::class)
object SettingsExecutionModule {

    @Provides
    @Singleton
    fun provideSshTuning(impl: PreferenceSshTuning): SshTuning = impl
}
