package com.aicode.feature.plugin.domain

import android.content.Context
import com.aicode.core.theme.ThemePackSlot
import com.aicode.feature.execution.domain.ContainerInstaller
import com.aicode.feature.agent.domain.command.PluginSlashCommandContributions
import com.aicode.feature.agent.domain.mcp.McpServerConfig
import com.aicode.feature.agent.domain.mcp.PluginMcpContributions
import com.aicode.feature.agent.domain.skill.Skill
import com.aicode.feature.agent.domain.subagent.AgentDefinition
import com.aicode.feature.plugin.data.PluginDependencyStore
import com.aicode.feature.plugin.data.PluginPackageReader
import com.aicode.feature.plugin.data.PluginRecord
import com.aicode.feature.plugin.data.PluginRegistryStore
import com.aicode.feature.plugin.runtime.PluginDependencyPreparer
import com.aicode.feature.plugin.runtime.PluginDependencyResult
import com.aicode.feature.settings.data.repository.ThemePackRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class PluginStatus {
    OK,

    /** 安装目录或清单文件丢失。 */
    MISSING,

    /** 清单摘要与安装时记录不一致，或贡献文件缺失 / 无法解析。 */
    CORRUPTED,

    /** 清单不再通过校验（例如宿主插件 API 升级后不兼容）。 */
    INVALID
}

/** 已安装插件的运行视图：宿主记录 + 从安装目录读出的清单与贡献。 */
data class InstalledPlugin(
    val record: PluginRecord,
    val status: PluginStatus,
    val manifest: PluginManifest?,
    val content: PluginContent,
    val errors: List<PluginError> = emptyList()
) {
    val id: String get() = record.id

    /** 启用且状态正常、清单可读时，它声明的全部贡献都生效。 */
    val isActive: Boolean
        get() = record.enabled && status == PluginStatus.OK && manifest != null
}

/** 已通过校验、等待使用者确认安装的暂存包。 */
data class PluginPreview(
    val token: String,
    val manifest: PluginManifest,
    val content: PluginContent,
    /** 已安装的同 ID 插件版本；非空表示这次导入会替换它。 */
    val installedVersion: String?,
    /** 被替换安装的来源信息；新装时为 null，供界面判断来源是否变化。 */
    val installedSourceId: String? = null,
    val installedRepository: String? = null,
    val installedOfficial: Boolean? = null
)

sealed interface PluginPreviewResult {
    data class Ready(val preview: PluginPreview) : PluginPreviewResult
    data class Failed(val errors: List<PluginError>) : PluginPreviewResult
}

sealed interface PluginInstallResult {
    data class Installed(val pluginId: String) : PluginInstallResult
    data class Failed(val error: PluginError) : PluginInstallResult
}

/** 从开发目录登记开发插件的结果；失败时带上清单或贡献加载的具体错误。 */
sealed interface DevRegistrationResult {
    data class Registered(val plugin: InstalledPlugin) : DevRegistrationResult
    data class Failed(val errors: List<PluginError>) : DevRegistrationResult
}

/**
 * 插件的安装、启停与贡献聚合。
 *
 * 插件包与数据保存在容器内全局配置目录 `~/.aicode/plugins`（宿主侧为 [ContainerInstaller.aicodeDir]，
 * 由 PRoot 绑定到容器内 `/root/.aicode`），本地容器里的命令可以直接访问插件文件与将来的依赖。
 * 安装记录留在宿主私有目录，不随包进入容器，避免容器内进程改写启停状态。SSH 模式下插件仍只在手机端。
 *
 * 本类保留门面与公共 API：安装/校验见 `PluginManagerInstall.kt`，启停/注册与存储维护见
 * `PluginManagerRegistry.kt`，贡献聚合见 `PluginManagerContributions.kt`。
 */
@Singleton
class PluginManager internal constructor(
    internal val rootDir: File,
    internal val hostApi: SemVer,
    internal val clock: () -> Long,
    internal val registryFile: File = File(rootDir, "registry.json"),
    internal val legacyRootDir: File? = null,
    internal val dependencyPreparer: PluginDependencyPreparer? = null,
    internal val themePackRepository: ThemePackRepository? = null,
    internal val stagingDir: File = File(rootDir, "staging")
) : PluginSlashCommandContributions, PluginMcpContributions {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        installer: ContainerInstaller,
        dependencyPreparer: PluginDependencyPreparer,
        themePackRepository: ThemePackRepository
    ) : this(
        File(installer.aicodeDir, PLUGINS_DIR),
        PluginApi.VERSION,
        System::currentTimeMillis,
        File(context.filesDir, REGISTRY_FILE),
        File(context.filesDir, PLUGINS_DIR),
        dependencyPreparer,
        themePackRepository,
        File(context.filesDir, "plugin-staging")
    )

    internal val installedDir = File(rootDir, "installed")
    internal val dataRoot = File(rootDir, "data")
    internal val store = PluginRegistryStore(registryFile)
    internal val reader = PluginPackageReader()
    internal val dependencyStore = PluginDependencyStore(rootDir)

    internal val mutex = Mutex()
    internal val loadLock = Any()

    @Volatile
    internal var loaded = false

    internal val _plugins = MutableStateFlow<List<InstalledPlugin>>(emptyList())
    val plugins: StateFlow<List<InstalledPlugin>> = _plugins.asStateFlow()

    override val changes: Flow<Unit> = plugins.map { Unit }

    override val activeServerConfigChanges: Flow<List<McpServerConfig>> = plugins
        .map { list -> list.filter { it.isActive }.flatMap { it.content.mcp }.map { it.config } }
        .distinctUntilChanged()

    internal val _isLoaded = MutableStateFlow(false)

    /** 安装记录是否已从磁盘读完。读完之前 [plugins] 为空不代表没有插件，界面据此避免闪一下空状态。 */
    val isLoaded: StateFlow<Boolean> = _isLoaded.asStateFlow()

    internal val revisionCounter = AtomicLong(0)

    /** 插件集合每变化一次递增，供提示词缓存等据此失效。 */
    val revision: Long get() = revisionCounter.get()

    internal val staged = ConcurrentHashMap<String, StagedPackage>()

    /** 首次调用时从磁盘读取安装记录；会做文件 IO，调用方不要放在主线程。 */
    fun activeMcpServers(): List<PluginMcpServer> = collectActiveMcpServers()

    override fun activeServerConfigs(): List<McpServerConfig> = activeMcpServers().map { it.config }

    fun activeHooks(): List<PluginHook> = collectActiveHooks()

    fun ensureLoaded() {
        if (loaded) return
        synchronized(loadLock) {
            if (loaded) return
            migrateLegacyRoot()
            // 进程重启后不可能存在进行中的安装，暂存目录里的都是残留
            cleanup { deleteTree(stagingDir) }
            val legacyStaging = File(rootDir, "staging")
            if (legacyStaging != stagingDir) cleanup { deleteTree(legacyStaging) }
            dependencyStore.cleanupStaging()
            val registry = loadRecords()
            val recovered = !registry.failed && recoverInterruptedInstall(registry.records)
            publish(registry.records.map { loadInstalled(it) })
            migrateLegacyDependencies()
            // registry 或事务恢复失败时保留目录，避免把待恢复的备份当成孤儿。
            if (recovered) sweepOrphans(registry.records)
            loaded = true
            _isLoaded.value = true
        }
    }

    /** 重新读取安装记录与清单；只更新界面快照，不重启已启用的插件运行时。 */
    suspend fun refresh() = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoaded()
            val loaded = loadRecords()
            val recovered = !loaded.failed && recoverInterruptedInstall(loaded.records)
            publish(loaded.records.map { loadInstalled(it) })
            migrateLegacyDependencies()
            if (recovered) sweepOrphans(loaded.records)
        }
    }

    /** 当前生效的插件技能：插件启用即可用。 */
    fun activeSkills(): List<Skill> = collectActiveSkills()

    /** 全部已读出的插件技能，不论插件是否启用。供设置页全量展示使用。 */
    fun allSkills(): List<Skill> = collectAllSkills()

    /** 当前生效的插件子代理定义，条件同 [activeSkills]。 */
    fun activeAgents(): List<AgentDefinition> = collectActiveAgents()

    /**
     * 全部已读出的插件子代理定义，不论插件是否启用。已经派出去的子会话要靠它还原自己的提示词与工具集，
     * 停用只该拦住新的派发。
     */
    fun allAgents(): List<AgentDefinition> = collectAllAgents()

    /** 当前生效的插件语言包；编辑器注册 TextMate 语法时使用。 */
    fun activeLanguages(): List<PluginLanguage> = collectActiveLanguages()

    /** 当前生效的插件补全词表；编辑器打开文件时按扩展名 / 文件名筛选。 */
    fun activeCompletions(): List<PluginCompletion> = collectActiveCompletions()

    /** 当前生效的插件工作区工具：插件启用即可用。 */
    fun activeWorkspaceTools(): List<PluginWorkspaceTool> = collectActiveWorkspaceTools()

    /** 全部插件声明的工作区工具，供全部工具库展示添加。 */
    fun allWorkspaceTools(): List<PluginWorkspaceTool> = collectAllWorkspaceTools()

    /** 当前生效的自定义面板：插件启用即可用。 */
    fun activeDashboards(): List<PluginDashboard> = collectActiveDashboards()

    /** 插件专属数据目录，对应桥里的 `data://` 根。 */
    fun dataDirFor(pluginId: String): File = File(dataRoot, pluginId)

    /** 开发者侧载目录，容器内对应 `~/.aicode/plugin-dev`。 */
    val devDir: File
        get() = File(rootDir.parentFile ?: rootDir, DEV_DIR).apply { mkdirs() }

    /**
     * 在本地容器、插件安装目录里准备依赖；长操作不持锁，失败时保留未准备状态。
     * 没有运行时的纯声明式插件与没有依赖声明的运行时直接视为无需准备。
     */
    suspend fun prepareDependencies(id: String): PluginDependencyResult = preparePluginDependencies(id)

    /** 读取并校验 [input] 中的插件包，通过后按独立 token 暂存等待 [install] 或 [discard]。 */
    suspend fun preview(input: InputStream): PluginPreviewResult = stagePreview(input)

    /** 放弃一个待确认的暂存包。 */
    suspend fun discard(token: String): Boolean = discardStaged(token)

    /**
     * 安装暂存包。插件清单里的贡献随启用生效，安装不再逐项授权。
     * 新装插件默认停用；同 ID、同类型的更新保留启用状态。来源记录为本次安装的来源。
     */
    suspend fun install(
        token: String,
        origin: PluginInstallOrigin = PluginInstallOrigin()
    ): PluginInstallResult = commitStagedInstall(token, origin)

    suspend fun uninstall(id: String): Boolean = removeInstalled(id)

    suspend fun setEnabled(id: String, enabled: Boolean): Boolean = setPluginEnabled(id, enabled)

    suspend fun applyTheme(theme: PluginTheme, slots: Set<ThemePackSlot>): Boolean =
        applyPluginTheme(theme, slots)

    /** 从开发目录登记开发插件，使用带前缀的独立 ID，不影响同清单 ID 的正式插件。 */
    suspend fun registerDevelopment(dirName: String): DevRegistrationResult = registerDevDirectory(dirName)

    /** 开发目录保存后直接重读清单与贡献，不重新打包也不触碰正式安装目录。 */
    suspend fun reloadDevelopment(dirName: String): Boolean = reloadDevDirectory(dirName)

    internal fun publish(next: List<InstalledPlugin>) {
        _plugins.value = next.sortedBy { it.id }
        revisionCounter.incrementAndGet()
    }

    companion object {
        internal const val TAG = "PluginManager"
        internal const val REPLACED_SUFFIX = ".replaced"
        private const val PLUGINS_DIR = "plugins"
        private const val DEV_DIR = "plugin-dev"
        private const val REGISTRY_FILE = "plugin-registry.json"
    }
}
