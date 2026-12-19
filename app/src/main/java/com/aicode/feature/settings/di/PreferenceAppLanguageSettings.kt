package com.aicode.feature.settings.di

import com.aicode.feature.agent.domain.preferences.AppLanguageSettings
import com.aicode.feature.settings.data.repository.LanguageSettingsRepository
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

/** 把应用语言设置按 agent 侧端口暴露。 */
@Singleton
class PreferenceAppLanguageSettings @Inject constructor(
    private val repository: LanguageSettingsRepository
) : AppLanguageSettings {

    override val languageFlow: Flow<String?> = repository.languageFlow

    override fun getLanguageSync(): String? = repository.getLanguageSync()
}
