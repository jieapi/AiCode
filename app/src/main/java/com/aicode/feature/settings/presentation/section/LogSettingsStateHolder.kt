package com.aicode.feature.settings.presentation.section

import android.content.Context
import com.aicode.core.util.LogLevel
import com.aicode.feature.agent.data.local.dao.ChatSessionDao
import com.aicode.feature.settings.data.repository.LogSettingsRepository
import com.aicode.feature.settings.presentation.SettingsLogViewer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class LogSettingsStateHolder(
    private val context: Context,
    private val logSettingsRepository: LogSettingsRepository,
    chatSessionDao: ChatSessionDao,
    private val viewModelScope: CoroutineScope
) {
    private val _logLevel = MutableStateFlow(LogLevel.VERBOSE)
    val logLevel: StateFlow<LogLevel> = _logLevel.asStateFlow()

    internal val logViewer = SettingsLogViewer(context, chatSessionDao, viewModelScope)

    init {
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
