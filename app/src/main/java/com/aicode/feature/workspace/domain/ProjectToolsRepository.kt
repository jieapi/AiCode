package com.aicode.feature.workspace.domain

import com.aicode.core.util.FileLogger
import com.aicode.feature.plugin.domain.PluginContent
import com.aicode.feature.plugin.domain.PluginManager
import com.aicode.feature.plugin.domain.PluginWorkspaceTool
import com.aicode.feature.workspace.domain.repository.WorkspaceRepository
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import com.aicode.feature.execution.domain.ProjectAicodeRoot

/**
 * 项目已启用工具项条目（保存在 `<workspace>/.aicode/tools.json` 中）。
 */
@Serializable
data class ProjectToolItem(
    val toolKey: String,
    val pluginId: String,
    val localId: String,
    val title: String,
    val description: String = "",
    val icon: String = "play",
    val category: String = "通用"
)

@Serializable
internal data class ProjectToolsFile(
    val tools: List<ProjectToolItem> = emptyList()
)

/**
 * 当前项目的工具箱管理器：负责读取、持久化 `<workspace>/.aicode/tools.json`，
 * 并与已安装的插件做动态对账。
 */
@Singleton
class ProjectToolsRepository @Inject constructor(
    private val projectAicodeRoot: ProjectAicodeRoot,
    private val pluginManager: PluginManager,
    private val workspaceRepository: WorkspaceRepository
) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _tools = MutableStateFlow<List<ProjectToolItem>>(emptyList())
    val tools: StateFlow<List<ProjectToolItem>> = _tools.asStateFlow()

    /** 最近一次成功解析出的 tools.json 内容；null 表示尚未成功加载过，此时拒绝写入以免覆盖磁盘内容。 */
    @Volatile
    private var lastLoaded: List<ProjectToolItem>? = null

    init {
        scope.launch { reload() }
        // 插件启停、安装卸载或更新后自动对账。安装记录读完之前 plugins 为空只代表「还没加载」，
        // 此时对账会把用户配置全部清掉，必须等 isLoaded 之后再对账。
        scope.launch {
            pluginManager.plugins
                .combine(pluginManager.isLoaded) { _, loaded -> loaded }
                .collect { loaded -> if (loaded) reload() }
        }
        // 切换工作区后 tools.json 换文件，必须跟着重读
        scope.launch {
            workspaceRepository.current
                .map { it?.path }
                .distinctUntilChanged()
                .collect { reload() }
        }
    }

    private fun configFile(): File = File(projectAicodeRoot.current(), CONFIG_FILE)

    /** 重新加载当前工作区的工具配置；解析失败时保留旧缓存并直接返回，不落盘。 */
    suspend fun reload() = withContext(Dispatchers.IO) {
        val file = configFile()
        val loaded = runCatching {
            if (file.isFile) {
                json.decodeFromString<ProjectToolsFile>(file.readText()).tools
            } else {
                emptyList()
            }
        }.onFailure {
            FileLogger.w(TAG, "读取 tools.json 失败: ${it.message}")
        }.getOrNull() ?: return@withContext
        // 插件暂时未就绪（开发插件重建、登记中或启动早期）时只在展示层隐藏其工具，不写回删除：
        // 配置保留在磁盘，插件恢复启用后 plugins 变化会再次触发 reload 把工具显示回来。
        lastLoaded = loaded
        _tools.value = visibleTools(loaded)
    }

    /** 按当前启用插件过滤展示列表；插件安装记录尚未读完时原样返回。 */
    private fun visibleTools(items: List<ProjectToolItem>): List<ProjectToolItem> {
        if (!pluginManager.isLoaded.value) return items
        val activeKeys = pluginManager.activeWorkspaceTools().mapTo(HashSet()) { it.key }
        return items.filter { it.toolKey in activeKeys }
    }

    /** 向当前项目添加一个工具；以最近一次成功加载的列表为基底，尚未成功加载时中止。 */
    suspend fun addTool(tool: PluginWorkspaceTool, languageTag: String = "zh-CN") = withContext(Dispatchers.IO) {
        val base = lastLoaded
        if (base == null) {
            FileLogger.w(TAG, "tools.json 尚未成功加载，已拒绝添加工具以免覆盖磁盘内容")
            return@withContext
        }
        val current = base.toMutableList()
        if (current.none { it.toolKey == tool.key }) {
            current.add(
                ProjectToolItem(
                    toolKey = tool.key,
                    pluginId = tool.pluginId,
                    localId = tool.localId,
                    title = tool.title.resolve(languageTag),
                    description = tool.description.resolve(languageTag),
                    icon = tool.icon,
                    category = tool.category
                )
            )
            save(current)
        }
    }

    /** 从当前项目移除工具；以最近一次成功加载的列表为基底，尚未成功加载时中止。 */
    suspend fun removeTool(toolKey: String) = withContext(Dispatchers.IO) {
        val base = lastLoaded
        if (base == null) {
            FileLogger.w(TAG, "tools.json 尚未成功加载，已拒绝移除工具以免覆盖磁盘内容")
            return@withContext
        }
        save(base.filterNot { it.toolKey == toolKey })
    }

    private fun save(items: List<ProjectToolItem>) {
        if (write(items)) {
            lastLoaded = items
            _tools.value = visibleTools(items)
        }
    }

    private fun write(items: List<ProjectToolItem>): Boolean = runCatching {
        val file = configFile()
        file.parentFile?.mkdirs()
        file.writeText(json.encodeToString(ProjectToolsFile(items)))
    }.onFailure {
        FileLogger.e(TAG, "写入 tools.json 失败", it)
    }.isSuccess

    companion object {
        private const val TAG = "ProjectToolsRepo"
        private const val CONFIG_FILE = "tools.json"
    }
}
