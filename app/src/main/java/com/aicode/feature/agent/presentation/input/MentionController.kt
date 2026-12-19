package com.aicode.feature.agent.presentation.input

import com.aicode.feature.agent.domain.mention.FileMentionRepository
import com.aicode.feature.agent.domain.mention.FileMentionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 输入框 `@` 文件引用菜单的状态机：打开时拉取当前工作区清单，一次 `@` 会话内复用，
 * 关闭后丢弃清单，下次打开重新拉取以保证拿到最新文件列表。
 */
class MentionController(
    private val fileMentionRepository: FileMentionRepository,
    private val currentWorkspace: StateFlow<String>,
    private val scope: CoroutineScope
) {
    private val _state = MutableStateFlow<FileMentionState>(FileMentionState.Idle)

    /** 当前 `@` 菜单状态。 */
    val state: StateFlow<FileMentionState> = _state.asStateFlow()

    private var loadJob: Job? = null

    /** 打开 `@` 菜单：当前无清单时拉取一次；清单已就绪或正在加载时不重复拉取。 */
    fun request() {
        val current = _state.value
        if (current is FileMentionState.Ready || current is FileMentionState.Loading) return
        loadJob?.cancel()
        _state.value = FileMentionState.Loading
        loadJob = scope.launch {
            val result = fileMentionRepository.loadFiles(currentWorkspace.value)
            _state.value = when (result) {
                is FileMentionRepository.LoadResult.Success -> FileMentionState.Ready(result.files)
                FileMentionRepository.LoadResult.Unavailable -> FileMentionState.Unavailable
                is FileMentionRepository.LoadResult.Failed -> FileMentionState.Error(result.message)
            }
        }
    }

    /** 关闭 `@` 菜单：丢弃清单，下次打开重新拉取。 */
    fun dismiss() {
        loadJob?.cancel()
        loadJob = null
        _state.value = FileMentionState.Idle
    }

    /** 在已就绪的清单里匹配当前查询；未就绪返回空。 */
    fun match(query: String): List<String> {
        val files = (_state.value as? FileMentionState.Ready)?.files ?: return emptyList()
        return fileMentionRepository.match(files, query)
    }
}
