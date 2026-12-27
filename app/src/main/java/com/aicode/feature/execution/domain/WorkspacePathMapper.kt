package com.aicode.feature.execution.domain
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.io.File
import java.nio.file.FileSystemLoopException
import java.nio.file.Files
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import com.aicode.core.util.FileLogger

/**
 * 在「容器内路径」与「宿主真实路径」之间互转，让 AI 只看到 / 只使用容器路径。
 *
 * 背景：容器是 PRoot 以当前 profile 的 rootfs 目录为根（`-r rootfs`）跑起来的，
 * 当前工作区目录又被 bind 成容器内的 [CONTAINER_ROOT]（`~/workspace`，展开为 `$HOME/workspace`）。因此「容器内路径」到「宿主真实文件」有两条确定映射：
 * - `~/workspace[/…]` → 宿主工作区目录（写它即写宿主，且容器内可见——bind mount）；
 * - 其它容器绝对路径 `/etc/…`、`/root/…` → 当前 profile rootfs 目录下对应文件（与终端在容器里看到的完全是同一批文件）。
 *
 * 这样文件类工具（read/write/edit）无需进 PRoot 即可读写整个容器文件系统，与 `execute_command` 看到的一致。
 *
 * **profile 感知**：rootfs 目录随当前选中 profile 变化（内置 Alpine 用 filesDir/rootfs，自定义用 filesDir/rootfs_<id>）。
 * [currentProfile] 缓存自 [ContainerSettings]，避免同步读 DataStore；启动首帧为内置 Alpine，等同改动前。
 *
 * 用本映射器统一：
 * - 工具入参（AI 给的路径）经 [toHostFile] 落到宿主真实文件；
 * - 工具回显/返回的路径经 [toContainerPath] 还原成容器视角（`~/workspace/…` 或 `/etc/…`），对 AI 只暴露容器路径。
 */
@Singleton
class WorkspacePathMapper @Inject constructor(
    private val activeWorkspace: ActiveWorkspacePathSource,
    private val containerInstaller: ContainerInstaller,
    private val containerSettingsRepository: ContainerSettings,
    private val pathHomeResolver: PathHomeResolver
) {
    companion object {
        /** AI 看到的工作区根路径。用 `~` 形式让提示词/工具描述更自然，内部用 [resolvedContainerRoot] 展开后匹配。 */
        const val CONTAINER_ROOT = "~/workspace"
        /** AI 配置目录在容器内的路径，绑定到宿主 [ContainerInstaller.aicodeDir]（独立于 rootfs）。 */
        const val AICODE_ROOT = "/root/.aicode"

        /** 本地所有工作区根目录在容器内的固定路径，绑定到宿主 [ContainerInstaller.projectsDir]。 */
        const val PROJECTS_ROOT = "/root/projects"

        /**
         * 文件树「+」挂载的本机文件夹在容器内的统一挂载根。
         *
         * 每个宿主目录挂到 `/mnt/<名称>`（重名自动加 `-2` 后缀），由 [registerLocalFolder]
         * 登记宿主路径与挂载路径的对应关系；容器 argv 也按同一张表追加 `-b` 绑定，
         * 让文件工具与容器 shell 看到同一个路径。
         */
        const val LOCAL_MOUNT_ROOT = "/mnt"

        /** 已登记的本机文件夹挂载：宿主绝对路径 → 容器挂载路径。 */
        private val localFolderMountTable = ConcurrentHashMap<String, String>()

        /** 去尾斜杠的宿主绝对路径；根目录归一为 `/`。 */
        fun normalizeLocalFolderHostPath(hostPath: String): String =
            File(hostPath).absolutePath.replace('\\', '/').trimEnd('/').ifEmpty { "/" }

        /** 登记一个本机文件夹挂载；同一宿主路径重复登记会替换其挂载路径。 */
        fun registerLocalFolder(hostPath: String, containerPath: String) {
            val host = normalizeLocalFolderHostPath(hostPath)
            val container = normalizeContainerMountPath(containerPath) ?: return
            localFolderMountTable[host] = container
        }

        fun unregisterLocalFolder(hostPath: String) {
            val host = normalizeLocalFolderHostPath(hostPath)
            localFolderMountTable.remove(host)
        }

        /** 当前已登记的本机文件夹挂载（宿主路径, 容器挂载路径），按挂载路径由短到长排列（父挂载在前）。 */
        fun localFolderMounts(): List<Pair<String, String>> =
            localFolderMountTable.entries
                .sortedBy { it.value.length }
                .map { it.key to it.value }

        /** 宿主路径对应的容器挂载路径；未登记返回 null。 */
        fun localFolderContainerPath(hostPath: String): String? {
            val host = normalizeLocalFolderHostPath(hostPath)
            return localFolderMountTable[host]
        }

        /** [path] 是否落在本机文件夹挂载路径下（含挂载根自身）。 */
        fun isLocalFolderContainerPath(path: String): Boolean = findLocalFolderMount(path) != null

        /** 容器挂载路径 → 宿主绝对路径；不是已登记挂载路径时返回 null。 */
        fun localFolderHostPath(path: String): String? {
            val (host, rest) = findLocalFolderMount(path) ?: return null
            if (rest.isEmpty()) return host
            return host.trimEnd('/') + "/" + rest
        }

        /** 返回 (宿主路径, 挂载路径内的相对部分)；取最长匹配的挂载路径。 */
        private fun findLocalFolderMount(path: String): Pair<String, String>? {
            val normalized = path.trimEnd('/').ifEmpty { "/" }
            val entry = localFolderMountTable.entries
                .filter { normalized == it.value || normalized.startsWith("${it.value}/") }
                .maxByOrNull { it.value.length } ?: return null
            val rest = normalized.removePrefix(entry.value).trimStart('/')
            return entry.key to rest
        }

        /** 宿主路径落在已登记挂载下时还原为容器挂载路径；未登记返回 null。 */
        internal fun localFolderContainerPathForHost(abs: String): String? {
            val normalized = abs.trimEnd('/').ifEmpty { "/" }
            val matched = localFolderMountTable.entries
                .filter { normalized == it.key || normalized.startsWith("${it.key.trimEnd('/')}/") }
                .maxByOrNull { it.key.length } ?: return null
            val rest = normalized.removePrefix(matched.key).trimStart('/')
            return if (rest.isEmpty()) matched.value else "${matched.value}/$rest"
        }

        private fun normalizeContainerMountPath(path: String): String? {
            val normalized = path.trim().replace('\\', '/').trimEnd('/')
            return normalized.takeIf {
                it.startsWith("$LOCAL_MOUNT_ROOT/") && it.length > LOCAL_MOUNT_ROOT.length + 1
            }
        }
    }

    /**
     * 当前选中的 profile（缓存，避免同步读 DataStore）。启动首帧为内置 Alpine，等同改动前。
     * 远程模式下回退到默认本地容器，因为路径映射只服务本地容器文件系统，远程 profile 无本地 rootfs。
     */
    @Volatile
    private var currentProfile: ContainerProfile = ContainerProfile.BUILTIN_ALPINE

    init {
        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                combine(
                    containerSettingsRepository.activeProfileFlow,
                    containerSettingsRepository.defaultContainerIdFlow
                ) { active, _ -> active }.collect { active ->
                    currentProfile = containerSettingsRepository.resolveLocalRuntimeProfile(active)
                }
            }.onFailure { FileLogger.w("WorkspacePathMapper", "收集 profile 变化失败", it) }
        }
    }

    /** 当前工作区在宿主上的根目录。 */
    private fun hostRoot(): File = File(activeWorkspace.currentPath())

    /** [CONTAINER_ROOT] 展开后的绝对路径（`$HOME/workspace`），供路径匹配使用。home 未就绪时回退 `/root`。 */
    private fun resolvedContainerRoot(): String =
        pathHomeResolver.home().trimEnd('/') + "/workspace"

    /** 容器 rootfs 在宿主上的根目录（容器内 `/` 即此目录，随当前 profile 变化）。 */
    private fun rootfsRoot(): File = containerInstaller.rootfsDirFor(currentProfile)

    /** AI 配置目录在宿主上的根（容器内 `/root/.aicode` 即此目录，独立于 rootfs）。 */
    private fun aicodeRoot(): File = containerInstaller.aicodeDir

    /** 本地内部工作区根（容器内 `/root/projects` 即此目录），含各工作区与其下的 git 工作树。 */
    private fun projectsRoot(): File = containerInstaller.projectsDir

    /**
     * 把 AI 提供的路径解析为宿主真实文件。兼容以下写法：
     * - 容器绝对路径 `~/workspace[/…]`（或展开后的 `$HOME/workspace[/…]`）→ 映射到宿主工作区；
     * - 容器绝对路径 `/root/.aicode[/…]` → 映射到宿主 AI 配置目录（skill / mcp.json，独立于 rootfs）；
     * - 其它容器绝对路径 `/etc/…`、`/root/…` → 映射到 rootfs 内对应文件（容器系统文件）；
     * - 相对路径 `src/Main.kt` → 挂到宿主工作区根下；
     *
     * `/root/.aicode` 必须先于通用 `/`→rootfs 规则匹配，否则会落到 rootfs 内的临时副本（升级即丢）。
     */
    fun toHostFile(path: String): File = toHostFile(path, hostRoot())

    /**
     * 使用显式工作区根解析路径，供固定工作区快照的调用方（如后台 watcher）避免重读
     * [ActiveWorkspacePathSource.currentPath]；调用方需保证 [workspacePath] 非空。
     */
    fun toHostFile(path: String, workspacePath: String): File =
        toHostFile(path, File(workspacePath))

    private fun toHostFile(path: String, root: File): File {
        val wsRoot = resolvedContainerRoot()
        val p = pathHomeResolver.expandHome(path.trim())
        localFolderHostPath(p)?.let { return File(it) }
        val file = when {
            p == wsRoot || p == "$wsRoot/" || p == CONTAINER_ROOT || p == "$CONTAINER_ROOT/" -> root
            p.startsWith("$wsRoot/") -> File(root, p.removePrefix("$wsRoot/"))
            p == AICODE_ROOT || p == "$AICODE_ROOT/" -> aicodeRoot()
            p.startsWith("$AICODE_ROOT/") -> File(aicodeRoot(), p.removePrefix("$AICODE_ROOT/"))
            p == PROJECTS_ROOT || p == "$PROJECTS_ROOT/" -> projectsRoot()
            p.startsWith("$PROJECTS_ROOT/") -> File(projectsRoot(), p.removePrefix("$PROJECTS_ROOT/"))
            else -> mountedHostFile(p)
                ?: if (p.startsWith("/")) File(rootfsRoot(), p.removePrefix("/")) else File(root, p)
        }
        return file
    }

    fun resolveFile(path: String, followFinalLink: Boolean = true): File {
        val expanded = pathHomeResolver.expandHome(path.trim())
        val absolute = if (expanded.startsWith("/")) expanded else "${resolvedContainerRoot()}/$expanded"
        val pending = ArrayDeque(absolute.split('/').filter { it.isNotEmpty() })
        var current = "/"
        var links = 0
        while (pending.isNotEmpty()) {
            val part = pending.removeFirst()
            when (part) {
                "." -> continue
                ".." -> {
                    current = current.substringBeforeLast('/', "").ifEmpty { "/" }
                    continue
                }
            }
            val candidate = current.trimEnd('/') + "/" + part
            val file = toHostFile(candidate)
            if ((followFinalLink || pending.isNotEmpty()) && Files.isSymbolicLink(file.toPath())) {
                if (++links > 40) throw FileSystemLoopException(path)
                val target = Files.readSymbolicLink(file.toPath()).toString()
                if (target.startsWith("/")) current = "/"
                // 先解析链接目标，再处理后续路径，避免提前归一化 .. 改变链接语义。
                target.split('/').filter { it.isNotEmpty() }.asReversed().forEach(pending::addFirst)
            } else {
                current = candidate
            }
        }
        return toHostFile(current)
    }

    fun resolveHostFile(file: File, followFinalLink: Boolean = true): File {
        val path = toContainerPath(file.absolutePath)
        if (path == file.absolutePath) return file
        return resolveFile(path, followFinalLink)
    }

    /**
     * 把宿主路径还原为容器路径：
     * - 位于工作区内 → `~/workspace/…`；
     * - 位于 AI 配置目录内 → `/root/.aicode/…`；
     * - 位于 rootfs 内 → 去掉 rootfs 前缀的容器绝对路径（如 `/etc/apk/repositories`）；
     * - 其余原样返回（极少出现）。
     *
     * 工作区在 `filesDir/projects`、AI 配置在 `filesDir/aicode`、rootfs 在 `filesDir/rootfs`，三者互不重叠，
     * 判断顺序无歧义。
     */
    fun toContainerPath(hostPath: String): String {
        val rootPath = hostRoot().absolutePath.replace('\\', '/')
        val projectsPath = projectsRoot().absolutePath.replace('\\', '/')
        val aicodePath = aicodeRoot().absolutePath.replace('\\', '/')
        val rootfsPath = rootfsRoot().absolutePath.replace('\\', '/')
        val abs = File(hostPath).absolutePath.replace('\\', '/')
        val raw = hostPath.trim().replace('\\', '/')
        val resolvedWs = resolvedContainerRoot().replace('\\', '/')
        return when {
            abs == rootPath -> CONTAINER_ROOT
            abs.startsWith("$rootPath/") -> CONTAINER_ROOT + "/" + abs.removePrefix("$rootPath/")
            // 展开后的 $HOME/workspace 形式也还原为 ~/workspace（bind mount 路径可能以绝对形式出现）
            raw == resolvedWs || abs == resolvedWs -> CONTAINER_ROOT
            raw.startsWith("$resolvedWs/") -> CONTAINER_ROOT + "/" + raw.removePrefix("$resolvedWs/")
            abs.startsWith("$resolvedWs/") -> CONTAINER_ROOT + "/" + abs.removePrefix("$resolvedWs/")
            abs == projectsPath -> PROJECTS_ROOT
            abs.startsWith("$projectsPath/") -> PROJECTS_ROOT + "/" + abs.removePrefix("$projectsPath/")
            abs == aicodePath -> AICODE_ROOT
            abs.startsWith("$aicodePath/") -> AICODE_ROOT + "/" + abs.removePrefix("$aicodePath/")
            abs == rootfsPath -> "/"
            abs.startsWith("$rootfsPath/") -> "/" + abs.removePrefix("$rootfsPath/")
            else -> WorkspacePathMapper.localFolderContainerPathForHost(abs) ?: mountedContainerPath(abs) ?: hostPath
        }
    }

    /**
     * 当前 profile 的额外挂载（[ContainerProfile.extraBindings]，格式 `本地源:容器目标`）解析为
     * (宿主源, 展开并去尾斜杠的容器目标)，按容器目标长度降序（最长前缀优先，避免嵌套挂载歧义）。
     * 文件工具不进 PRoot，若不在此映射，挂载路径会被兜底落到 rootfs 内部，
     * 与容器内 shell（proot `-b` bind mount）看到的不一致。
     */
    private fun extraMounts(): List<Pair<String, String>> =
        currentProfile.extraBindings.mapNotNull { binding ->
            val idx = binding.indexOf(':')
            val src = (if (idx >= 0) binding.substring(0, idx) else binding).trim()
            val dstRaw = if (idx >= 0) binding.substring(idx + 1) else binding
            val dst = pathHomeResolver.expandHome(dstRaw.trim()).trimEnd('/')
            if (src.isEmpty() || dst.isEmpty()) null else src to dst
        }.sortedByDescending { it.second.length }

    /** [p]（已展开的容器路径）落在某额外挂载目标下时，映射到宿主源真实文件；否则 null。 */
    private fun mountedHostFile(p: String): File? {
        for ((src, dst) in extraMounts()) {
            when {
                p == dst || p == "$dst/" -> return File(src)
                p.startsWith("$dst/") -> return File(src, p.removePrefix("$dst/"))
            }
        }
        return null
    }

    /** 宿主 [abs] 落在某额外挂载源下时，还原为容器目标路径；否则 null。 */
    private fun mountedContainerPath(abs: String): String? {
        for ((src, dst) in extraMounts()) {
            val srcAbs = File(src).absolutePath
            when {
                abs == srcAbs -> return dst
                abs.startsWith("$srcAbs/") -> return "$dst/" + abs.removePrefix("$srcAbs/")
            }
        }
        return null
    }
}
