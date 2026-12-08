package com.aicode.feature.plugin.domain

import com.aicode.feature.editor.domain.lsp.LspServerSpec
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * 把启用插件声明的 `contributes.languageServers` 汇成编辑器可用的本地 LSP 描述。
 *
 * [servers] 在首次收集时于 IO 线程完成安装记录加载，再跟随 [PluginManager.plugins] 发布
 * 新快照。停用、卸载、版本替换与开发侧载重载都会通过该 StateFlow 触发更新；没有
 * `installRevision` 的旧记录无法确认当前内容，直接跳过（fail closed）。
 *
 * 插件 ID 由宿主生成的 `<pluginId>:<localId>` 组成，插件无法跨插件占用同一 ID。
 * 这里只发布描述，不安装、不联网、不启动进程；命令交给
 * execve 而不是 shell 拼接，但 PATH 中的本地进程仍属于使用者在选用时授权的范围。
 */
@Singleton
class LspPluginRegistry @Inject constructor(
    private val pluginManager: PluginManager
) {

    val servers: Flow<List<LspServerSpec>> = flow {
        withContext(Dispatchers.IO) { pluginManager.ensureLoaded() }
        emitAll(
            pluginManager.plugins
                .map { plugins -> buildServers(plugins) }
                .distinctUntilChanged()
        )
    }.flowOn(Dispatchers.IO)

    /**
     * 以当前插件快照同步复核一条描述。Flow 可能有投递延迟，会话代理在把文档发给
     * LSP server 前应调用本方法；插件已停用、卸载、替换或描述过期时返回 false。
     *
     * 只按 `<pluginId>:<localId>` 定位并比较执行描述与安装 revision，不重建全部
     * spec、不比较本地化显示名，避免语言区域变化错误地使授权失效。
     */
    fun isCurrent(spec: LspServerSpec): Boolean {
        val pluginId = spec.id.substringBefore(':', missingDelimiterValue = "")
        val localId = spec.id.substringAfter(':', missingDelimiterValue = "")
        if (pluginId.isEmpty() || localId.isEmpty() || spec.id.count { it == ':' } != 1) return false
        val plugin = pluginManager.plugins.value.firstOrNull { it.id == pluginId } ?: return false
        if (!plugin.isActive) return false
        val revision = plugin.record.installRevision?.takeIf { it.isNotBlank() } ?: return false
        if (spec.pluginRevision != revision) return false
        val server = plugin.content.languageServers.firstOrNull { it.localId == localId } ?: return false
        return spec.languageId == server.languageId &&
            spec.extensions == server.extensions.toSet() &&
            spec.filenames == server.filenames.toSet() &&
            spec.command == server.command &&
            spec.initializationOptions == server.initializationOptions &&
            spec.settings == server.settings
    }

    private fun buildServers(plugins: List<InstalledPlugin>): List<LspServerSpec> {
        val languageTag = Locale.getDefault().toLanguageTag()
        val result = mutableListOf<LspServerSpec>()
        for (plugin in plugins) {
            if (!plugin.isActive) continue
            val revision = plugin.record.installRevision?.takeIf { it.isNotBlank() } ?: continue
            for (server in plugin.content.languageServers) {
                result += LspServerSpec(
                    id = server.key,
                    name = server.name.resolve(languageTag),
                    languageId = server.languageId,
                    extensions = server.extensions.toSet(),
                    filenames = server.filenames.toSet(),
                    command = server.command,
                    initializationOptions = server.initializationOptions,
                    settings = server.settings,
                    pluginRevision = revision,
                    install = server.install
                )
            }
        }
        return result.sortedBy { it.id }
    }
}