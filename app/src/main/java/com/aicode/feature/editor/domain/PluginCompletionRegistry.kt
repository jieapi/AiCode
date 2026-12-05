package com.aicode.feature.editor.domain

import com.aicode.core.util.FileLogger
import com.aicode.feature.plugin.domain.PluginCompletion
import com.aicode.feature.plugin.domain.PluginManager
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 读取启用插件提供的补全词表。
 *
 * 词表很小，按文件修改时间缓存；插件停用后 [PluginManager.activeCompletions] 不再返回它，
 * 缓存留着也不影响结果。读取或解析失败只让这份词表失效，不影响编辑器打开文件。
 */
@Singleton
class PluginCompletionRegistry @Inject constructor(
    private val pluginManager: PluginManager
) {

    private val json = Json { ignoreUnknownKeys = false }
    private val cache = LinkedHashMap<String, List<String>>()

    /** 当前文件匹配到的插件补全词，去重后返回。 */
    fun wordsFor(path: String): List<String> {
        val matched = pluginManager.activeCompletions().filter { it.matches(path) }
        if (matched.isEmpty()) return emptyList()
        val words = LinkedHashSet<String>()
        for (completion in matched) {
            words += cachedWords(completion)
            if (words.size >= MAX_TOTAL_WORDS) break
        }
        return words.take(MAX_TOTAL_WORDS).toList()
    }

    private fun cachedWords(completion: PluginCompletion): List<String> {
        val file = completion.wordsFile
        val key = "${completion.key}@${completion.pluginVersion}:${file.lastModified()}:${file.length()}"
        synchronized(cache) {
            cache[key]?.let { return it }
            if (cache.size >= MAX_CACHE_ENTRIES) cache.clear()
        }
        val words = runCatching {
            val text = file.readText()
            val parsed = json.decodeFromString<CompletionFile>(text)
            parsed.words.asSequence()
                .map(String::trim)
                .filter { it.length in 1..MAX_WORD_LENGTH }
                .filter { word -> word.none { it.isWhitespace() || it.isISOControl() } }
                .distinct()
                .take(MAX_WORDS_PER_FILE)
                .toList()
        }.onFailure {
            FileLogger.w(TAG, "读取插件补全词表失败: ${completion.key}", it)
        }.getOrDefault(emptyList())
        synchronized(cache) { cache[key] = words }
        return words
    }

    @Serializable
    private data class CompletionFile(val words: List<String>)

    private companion object {
        const val TAG = "PluginCompletionRegistry"
        const val MAX_WORD_LENGTH = 64
        const val MAX_WORDS_PER_FILE = 2_000
        const val MAX_TOTAL_WORDS = 3_000
        const val MAX_CACHE_ENTRIES = 32
    }
}