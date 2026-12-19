package com.aicode.feature.credentials.di

import com.aicode.feature.credentials.data.CredentialInjectSettingsRepository
import com.aicode.feature.credentials.domain.repository.CredentialRepository
import com.aicode.feature.execution.domain.SshCredentialSource
import com.aicode.feature.execution.domain.SshGitCredential
import com.aicode.feature.workspace.domain.CredentialInjectSettings
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/** 把 App 保存的全部 Git 凭据按 execution 自有模型提供给远程注入。 */
@Singleton
class RepositorySshCredentialSource @Inject constructor(
    private val repository: CredentialRepository
) : SshCredentialSource {

    override suspend fun gitCredentials(): List<SshGitCredential> =
        repository.getAll().first().map {
            SshGitCredential(host = it.host, username = it.username, token = it.token)
        }
}

/** 把「自动注入凭证」的服务器开关按 workspace 端口暴露。 */
@Singleton
class RepositoryCredentialInjectSettings @Inject constructor(
    private val repository: CredentialInjectSettingsRepository
) : CredentialInjectSettings {

    override fun serverKey(host: String, port: Int): String = repository.serverKey(host, port)

    override fun isAutoInjectEnabled(serverKey: String): Boolean = repository.isAutoInjectEnabled(serverKey)
}

@Module
@InstallIn(SingletonComponent::class)
object CredentialsExecutionModule {

    @Provides
    @Singleton
    fun provideSshCredentialSource(impl: RepositorySshCredentialSource): SshCredentialSource = impl

    @Provides
    @Singleton
    fun provideCredentialInjectSettings(impl: RepositoryCredentialInjectSettings): CredentialInjectSettings = impl
}
