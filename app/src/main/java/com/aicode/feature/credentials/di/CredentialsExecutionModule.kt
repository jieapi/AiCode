package com.aicode.feature.credentials.di

import com.aicode.feature.credentials.domain.repository.CredentialRepository
import com.aicode.feature.execution.domain.SshCredentialSource
import com.aicode.feature.execution.domain.SshGitCredential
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

@Module
@InstallIn(SingletonComponent::class)
object CredentialsExecutionModule {

    @Provides
    @Singleton
    fun provideSshCredentialSource(impl: RepositorySshCredentialSource): SshCredentialSource = impl
}
