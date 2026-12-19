package com.aicode.feature.settings.presentation.section

import android.content.Context
import com.aicode.core.util.LogLevel
import com.aicode.feature.agent.domain.repository.ChatSessionRepository
import com.aicode.feature.settings.data.repository.LogSettingsRepository
import com.aicode.feature.settings.presentation.SettingsLogViewer
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.android.scopes.ViewModelScoped
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import javax.inject.Inject

@ViewModelScoped
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class LogSettingsStateHolder @Inject constructor(
    @ApplicationContext private val context: Context,
    private val logSettingsRepository: LogSettingsRepository,
    private val chatSessionRepository: ChatSessionRepository
) : SectionStateHolder() {
    private val _logLevel = MutableStateFlow(LogLevel.VERBOSE)
    val logLevel: StateFlow<LogLevel> = _logLevel.asStateFlow()

    internal lateinit var logViewer: SettingsLogViewer
        private set

    override fun onAttached() {
        logViewer = SettingsLogViewer(context, chatSessionRepository, viewModelScope)
        viewModelScope.launch {
            logSettingsRepository.levelFlow.collectLatest {
                _logLevel.value = it
            }
        }
    }

    fun setLogLevel(level: LogLevel) {
        viewModelScope.launch {
            logSettingsRepository.setLevel(level)
        }
    }
}
