package com.aicode.feature.plugin.presentation

import com.aicode.feature.plugin.data.PluginStoreSettingsRepository
import com.aicode.feature.plugin.data.index.PluginIndexSourceRepository
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * 插件商店设置状态：索引仓库地址与下载镜像输入框的内存值、停顿后防抖落盘，以及关闭设置弹层时的立即落盘。
 *
 * 不持有协程作用域：初始值加载由 ViewModel 调用 [observe] 启动；其余动作经 [scope] 参数在调用方作用域执行。
 */
class PluginIndexSettingsState @Inject constructor(
    private val indexSourceRepository: PluginIndexSourceRepository,
    private val storeSettingsRepository: PluginStoreSettingsRepository
) {
    /** 插件设置里的索引仓库输入框内容，一行一个地址。 */
    private val _indexSourceText = MutableStateFlow("")
    val indexSourceText: StateFlow<String> = _indexSourceText.asStateFlow()

    /** 插件设置里的镜像加速地址；只作用于 GitHub 托管的索引与插件包。 */
    private val _downloadMirror = MutableStateFlow("")
    val downloadMirror: StateFlow<String> = _downloadMirror.asStateFlow()

    private var indexSourceSaveJob: Job? = null
    private var downloadMirrorSaveJob: Job? = null

    /** 从持久化读取初始值；输入框已有内容时不覆盖。 */
    fun observe(scope: CoroutineScope) {
        scope.launch {
            val urls = indexSourceRepository.customIndexUrls.first()
            if (_indexSourceText.value.isEmpty()) _indexSourceText.value = urls.joinToString("\n")
        }
        scope.launch {
            if (_downloadMirror.value.isEmpty()) {
                _downloadMirror.value = storeSettingsRepository.downloadMirror.first()
            }
        }
    }

    /** 索引仓库按输入行保存；停顿后再落盘，避免每个按键都写一次 DataStore。 */
    fun setIndexSourceText(text: String, scope: CoroutineScope) {
        _indexSourceText.value = text
        indexSourceSaveJob?.cancel()
        indexSourceSaveJob = scope.launch(Dispatchers.IO) {
            delay(SETTINGS_SAVE_DEBOUNCE_MS)
            indexSourceRepository.setCustomSources(text.lines())
        }
    }

    fun setDownloadMirror(text: String, scope: CoroutineScope) {
        _downloadMirror.value = text
        downloadMirrorSaveJob?.cancel()
        downloadMirrorSaveJob = scope.launch(Dispatchers.IO) {
            delay(SETTINGS_SAVE_DEBOUNCE_MS)
            storeSettingsRepository.setDownloadMirror(text)
        }
    }

    /** 关闭插件设置弹层时立即落盘，避免刚改完就切走而丢掉暂停写入。 */
    fun save(scope: CoroutineScope) {
        indexSourceSaveJob?.cancel()
        downloadMirrorSaveJob?.cancel()
        scope.launch(Dispatchers.IO) {
            indexSourceRepository.setCustomSources(_indexSourceText.value.lines())
            storeSettingsRepository.setDownloadMirror(_downloadMirror.value)
        }
    }

    private companion object {
        const val SETTINGS_SAVE_DEBOUNCE_MS = 500L
    }
}
