package com.aicode.feature.editor.domain

import com.aicode.core.util.FileLogger
import com.aicode.feature.plugin.domain.PluginLanguage
import com.aicode.feature.plugin.domain.PluginManager
import io.github.rosemoe.sora.langs.textmate.registry.GrammarRegistry
import io.github.rosemoe.sora.langs.textmate.registry.model.GrammarDefinition
import javax.inject.Inject
import javax.inject.Singleton
import org.eclipse.tm4e.core.registry.IGrammarSource

/**
 * 把启用插件声明的 TextMate grammar 注册进 sora-editor 的全局语法表，并维护
 * 「扩展名 / 文件名 → scope」映射。
 *
 * 只能在 IO 线程调用 [refresh]：首次注册一种语法会把整套正则编译进内存。
 * 注册失败只影响这一种语言，调用方按纯文本降级。sora 没有卸载单个 grammar 的接口，
 * 因此插件停用后 grammar 仍留在注册表里，但不会再进入映射表。
 */
@Singleton
class PluginLanguageRegistry @Inject constructor(
    private val pluginManager: PluginManager
) {

    private val lock = Any()

    /** 已尝试过的「插件 + 版本」，避免 grammar 损坏时每次打开文件都重试。 */
    private val attempted = mutableSetOf<String>()

    /** scope 的当前占用者；内置语法可能已注册但没有占用记录。 */
    private val scopeOwners = mutableMapOf<String, String>()

    @Volatile
    private var extensionScopes: Map<String, String> = emptyMap()

    @Volatile
    private var fileScopes: Map<String, String> = emptyMap()

    /** 重新聚合启用插件并注册尚未加载的语法；插件停用后其映射随之移除。 */
    fun refresh() {
        val languages = pluginManager.activeLanguages()
            .sortedWith(compareBy({ it.pluginId }, { it.localId }))
        synchronized(lock) {
            val extensions = LinkedHashMap<String, String>()
            val files = HashMap<String, String>()
            languages.forEach { language ->
                val owner = "${language.key}@${language.pluginVersion}"
                if (!ensureRegistered(language, owner)) return@forEach
                language.extensions.forEach { extensions.putIfAbsent(it, language.scopeName) }
                language.filenames.forEach { files.putIfAbsent(it, language.scopeName) }
            }
            extensionScopes = extensions
            fileScopes = files
        }
    }

    /** 当前启用插件能高亮的文件；内置映射应在外层先查。 */
    fun scopeFor(path: String): String? {
        val fileName = path.substringAfterLast('/')
        val extension = fileName.substringAfterLast('.', "").lowercase()
        // 精确文件名比扩展名更具体，优先匹配（如 build.zig.zon）。
        return fileScopes[fileName]
            ?: if (extension.isEmpty()) null else extensionScopes[extension]
    }

    private fun ensureRegistered(language: PluginLanguage, owner: String): Boolean {
        val currentOwner = scopeOwners[language.scopeName]
        if (currentOwner == owner) return true
        // 不同插件不能占用同一 scope；同一插件升级版本时允许覆盖自己的 grammar。
        if (currentOwner != null && currentOwner.substringBeforeLast('@') != language.key) return false
        if (currentOwner == null && GrammarRegistry.getInstance().findGrammar(language.scopeName) != null) {
            return false
        }
        if (!attempted.add(owner)) return false
        return runCatching {
            GrammarRegistry.getInstance().loadGrammar(language.grammarDefinition())
            // 文件里的 scopeName 必须与清单一致，否则按 scope 创建语言时 sora 会抛异常。
            if (GrammarRegistry.getInstance().findGrammar(language.scopeName) == null) {
                FileLogger.w(TAG, "插件语法 scope 不匹配: ${language.key} (${language.scopeName})")
                false
            } else {
                scopeOwners[language.scopeName] = owner
                true
            }
        }.onFailure {
            FileLogger.w(TAG, "插件语法加载失败: ${language.key} (${language.scopeName})", it)
        }.getOrDefault(false)
    }

    private fun PluginLanguage.grammarDefinition(): GrammarDefinition = object : GrammarDefinition {
        // 必须显式指向扩展接收者：裸写 scopeName 会被解析成匿名对象自己的 getScopeName()，
        // 加载 grammar 时无限递归直到 StackOverflow。
        override fun getName(): String = this@grammarDefinition.localId
        override fun getLanguageConfiguration(): String? = null
        override fun getScopeName(): String = this@grammarDefinition.scopeName
        override fun getGrammar(): IGrammarSource = IGrammarSource.fromFile(this@grammarDefinition.grammarFile)
    }

    private companion object {
        const val TAG = "PluginLanguageRegistry"
    }
}