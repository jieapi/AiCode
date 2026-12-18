package com.aicode.feature.agent.domain.container

import com.aicode.core.util.FileLogger
import com.aicode.feature.settings.data.repository.ExecutionMode

/**
 * 插件 LSP 子进程启动器：构造最小 PRoot 调用，并校验命令、参数、工作区与可执行文件路径。
 */
internal class LspProcessLauncher(
    private val context: android.content.Context,
    private val containerInstaller: ContainerInstaller,
    private val resolveEffectiveRuntime: (ContainerProfile) -> ContainerRuntime,
    private val logTag: String
) {
    companion object {
        /**
         * 插件 LSP 允许的固定 PATH 目录（顺序与 buildLspEnv 的 PATH 一致）。
         */
        private val LSP_TRUSTED_PATH_DIRS = listOf(
            "/root/go/bin",
            "/root/.local/bin",
            "/usr/local/bin",
            "/usr/bin",
            "/bin",
            "/usr/sbin",
            "/sbin"
        )

        /**
         * LSP 子进程只继承这些 Android/动态链接器所需变量；App 进程中的代理、git 凭据等一概不传。
         */
        /**
         * 禁止把通用解释器/启动器直接作为插件 LSP 命令：否则插件可用 `env/sh/python -c` 绕过
         * “只运行已安装 server 二进制”的约束。语言服务应安装为带 shebang 的可执行文件。
         * 版本化 python3.x / nodejs 等由前缀判断覆盖。
         */
        private val LSP_FORBIDDEN_LAUNCHERS = setOf(
            "sh", "bash", "dash", "ash", "zsh", "ksh", "csh", "tcsh", "fish",
            "busybox", "env", "python", "python2", "python3", "perl", "ruby",
            "node", "nodejs", "deno", "bun", "php", "lua", "luajit", "java",
            "mono", "dotnet", "uv", "uvx", "npm", "npx", "pnpm", "yarn", "go"
        )

        private val LSP_INHERITED_SYSTEM_ENV = listOf(
            "ANDROID_ROOT",
            "ANDROID_DATA",
            "ANDROID_ART_ROOT",
            "ANDROID_I18N_ROOT",
            "ANDROID_TZDATA_ROOT",
            "ANDROID_RUNTIME_ROOT",
            "ANDROID_STORAGE",
            "BOOTCLASSPATH",
            "DEX2OATBOOTCLASSPATH"
        )
    }

    /**
     * LSP 专用 stdio 启动：只构造最小的 PRoot 调用，刻意不复用 [startStdioProcess] 的
     * profile.extraBindings / extraArgs / profile.env / 代理鉴权环境。
     *
     * 用固定 PATH 执行容器内已安装程序（如 gopls），不挂载 App 资产；固定工作区绑定
     * `/root/workspace`，不追加用户 profile 绑定，也不注入会话凭据。调用方必须保证容器
     * 已就绪、工作区路径已做过上层语义校验。
     */
    fun startLspStdioProcess(
        program: String,
        programArgs: List<String>,
        projectPath: String,
        profile: ContainerProfile
    ): Process {
        val invocation = buildLspInvocation(program, programArgs, projectPath, profile)
        val processBuilder = buildLspProcessBuilder(invocation)
        // stdout 是 LSP Content-Length 帧，stderr 由协议层单独消费，不能合并。
        processBuilder.redirectErrorStream(false)
        FileLogger.i(logTag, "启动 LSP PRoot 进程：profile=${profile.id}")
        return processBuilder.start()
    }

    /**
     * 构造 LSP 专用 PRoot 调用。与通用容器调用隔离，安全边界由本方法自行保证：
     * - 只使用固定 ROOTFS + 固定绑定，不读取 profile.extraBindings/extraArgs；
     * - 插件命令必须是 bare PATH 名或 trusted 绝对路径，禁止 cwd 相对执行；
     * - 固定 PATH/HOME/TMPDIR/LANG；不注入代理、git、MCP 或会话凭据。
     */
    private fun buildLspInvocation(
        program: String,
        programArgs: List<String>,
        projectPath: String,
        profile: ContainerProfile
    ): ProotInvocation {
        if (profile.mode == ExecutionMode.REMOTE_SSH || profile.rootfsSource is RootfsSource.RemoteSsh) {
            throw IllegalArgumentException("LSP_REMOTE_UNSUPPORTED")
        }
        if (profile.runtime != ContainerRuntime.PROOT || resolveEffectiveRuntime(profile) != ContainerRuntime.PROOT) {
            throw IllegalArgumentException("LSP_RUNTIME_UNSUPPORTED")
        }
        if (!containerInstaller.isInstalledFor(profile)) {
            throw IllegalArgumentException("LSP_CONTAINER_NOT_READY")
        }
        if (program.isBlank() || '\n' in program || '\u0000' in program) {
            throw IllegalArgumentException("LSP_COMMAND_INVALID")
        }

        val rootfs = containerInstaller.rootfsDirFor(profile).canonicalFile
        val appFiles = context.filesDir.canonicalFile
        val workspace = validateLspWorkspace(projectPath, appFiles, rootfs)

        // 先把 bare PATH 名解析成 rootfs 内已校验的绝对 guest 路径，避免 exec 时再次搜索 PATH。
        val resolvedProgram = validateGuestProgram(rootfs, program)
        if (programArgs.any(::isUnsafeLspArg)) {
            throw IllegalArgumentException("LSP_COMMAND_INVALID")
        }
        // 校验 /bin/sh 自身不会经符号链接落到工作区/已 bind 目录；执行仍保留 /bin/sh 以维持
        // BusyBox 等按 argv[0] 选择 applet 的语义。
        if (resolveGuestExecutable(rootfs, "/bin/sh") == null) {
            throw IllegalArgumentException("LSP_SHELL_INVALID")
        }
        // 所有失败可能发生在创建 guest 占位目录之前；成功路径才写空 /root/workspace。
        ensureGuestWorkspaceTarget(rootfs)

        val argv = mutableListOf(
            containerInstaller.prootBin.absolutePath,
            "-r", rootfs.absolutePath,
            "-b", "/dev",
            "-b", "/proc",
            "-b", "/sys",
            "-b", "/system",
            "-0",
            "-b", "${workspace.absolutePath}:/root/workspace",
            "-w", "/root/workspace"
        )
        argv.add("--kill-on-exit")
        argv.add("/bin/sh")
        argv.add("-c")
        argv.add("exec \"\$0\" \"\$@\"")
        argv.add(resolvedProgram)
        argv.addAll(programArgs)
        return ProotInvocation(argv, buildLspEnv(profile))
    }

    /** LSP 专用固定环境：只带 PRoot 运行必需项，不继承 profile.env / 代理 / git 凭据。 */
    private fun buildLspEnv(profile: ContainerProfile): Map<String, String> {
        val tmp = containerInstaller.prootTmpDirFor(profile).apply { mkdirs() }
        val base = mutableMapOf(
            "PROOT_TMP_DIR" to tmp.absolutePath,
            "PROOT_LOADER" to containerInstaller.prootLoader.absolutePath,
            "PROOT_LOADER_32" to containerInstaller.prootLoader32.absolutePath,
            "LD_LIBRARY_PATH" to "/system/lib64:/system/lib",
            // 固定可信 PATH：显式排除 "."、工作区及 App 私有配置目录；包含常见用户安装目录。
            "PATH" to "/root/go/bin:/root/.local/bin:/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin",
            "HOME" to "/root",
            "TMPDIR" to "/tmp",
            "LANG" to "C.UTF-8"
        )
        return base
    }

    /** LSP 进程只继承 Android/动态链接器需要的少量系统变量，不继承 App 进程里的代理/凭据环境。 */
    private fun buildLspProcessBuilder(invocation: ProotInvocation): ProcessBuilder {
        val processBuilder = ProcessBuilder(invocation.argv)
        val environment = processBuilder.environment()
        environment.clear()
        for (key in LSP_INHERITED_SYSTEM_ENV) {
            System.getenv(key)?.let { environment[key] = it }
        }
        environment.putAll(invocation.env)
        return processBuilder
    }

    /** 校验 LSP 工作区：真实目录、绝对路径、不含 bind 分隔符，且不能是容器/私有资产目录本身或其祖先。 */
    private fun validateLspWorkspace(
        projectPath: String,
        appFiles: java.io.File,
        rootfs: java.io.File
    ): java.io.File {
        if (projectPath.isBlank() || !projectPath.startsWith("/") ||
            ':' in projectPath || '\n' in projectPath || '\u0000' in projectPath
        ) {
            throw IllegalArgumentException("LSP_WORKSPACE_INVALID")
        }
        val workspace = java.io.File(projectPath).canonicalFile
        if (!workspace.isDirectory || workspace.path == "/" || workspace == appFiles) {
            throw IllegalArgumentException("LSP_WORKSPACE_INVALID")
        }
        val aicodeDir = containerInstaller.aicodeDir.canonicalFile
        for (dir in listOf(rootfs, aicodeDir)) {
            if (workspace == dir || workspace.path.startsWith(dir.path + java.io.File.separator)) {
                throw IllegalArgumentException("LSP_WORKSPACE_INVALID")
            }
        }
        // 工作区不能是 App filesDir 的祖先（例如直接选 filesDir），否则会把容器/配置整体暴露给 LSP。
        if (appFiles.path.startsWith(workspace.path + java.io.File.separator)) {
            throw IllegalArgumentException("LSP_WORKSPACE_INVALID")
        }
        return workspace
    }

    /**
     * 确保 guest `/root/workspace` 是 rootfs 内的真实目录，不能是符号链接。PRoot 对 guest 绑定目标
     * 做 canonicalize，若目标是符号链接会把工作区 bind 到链接指向的位置（例如 /etc），造成宿主
     * workspace URI 与 guest 实际路径错位。目录不存在时创建空占位，不改动其中任何已有内容。
     */
    private fun ensureGuestWorkspaceTarget(rootfs: java.io.File) {
        val rootHome = java.io.File(rootfs, "root")
        if (java.nio.file.Files.exists(rootHome.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            if (!isRealDirectory(rootHome)) throw IllegalArgumentException("LSP_WORKSPACE_TARGET_INVALID")
        } else if (!rootHome.mkdir()) {
            throw IllegalArgumentException("LSP_WORKSPACE_TARGET_INVALID")
        }
        val workspace = java.io.File(rootHome, "workspace")
        if (java.nio.file.Files.exists(workspace.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            if (!isRealDirectory(workspace) ||
                !workspace.canonicalPath.startsWith(rootfs.path + java.io.File.separator)
            ) {
                throw IllegalArgumentException("LSP_WORKSPACE_TARGET_INVALID")
            }
        } else if (!workspace.mkdir()) {
            throw IllegalArgumentException("LSP_WORKSPACE_TARGET_INVALID")
        }
    }

    /**
     * 插件 LSP 命令校验：只允许 bare name（按固定 PATH 查找）或 trusted 目录下的绝对 guest 路径。
     * 返回已解析、确认可执行的精确 guest 绝对路径；调用方必须 exec 该路径，不能再次用 bare name
     * 搜索 PATH。父级/最终符号链接全部按容器语义逐段解析，最终目标不得落在用户工作区、已另行
     * bind 的系统目录或 App 私有配置目录。
     */
    private fun validateGuestProgram(rootfs: java.io.File, program: String): String {
        if (program.startsWith("-")) throw IllegalArgumentException("LSP_COMMAND_INVALID")
        val trustedPrefixes = listOf(
            "/usr/local/bin/", "/usr/bin/", "/bin/", "/usr/sbin/", "/sbin/",
            "/root/go/bin/", "/root/.local/bin/"
        )
        val isBare = '/' !in program
        if (isBare) {
            if (!isSafeSinglePathComponent(program) || program.startsWith(".")) {
                throw IllegalArgumentException("LSP_COMMAND_INVALID")
            }
            for (dir in LSP_TRUSTED_PATH_DIRS) {
                val guestPath = "$dir/$program"
                if (!guestEntryExists(rootfs, guestPath)) continue
                // 第一个命中项若解析失败/越界，直接拒绝，不继续搜索后续 PATH，保持 execvp 的“首个命中”语义。
                return requireSafeExecutable(rootfs, guestPath)
            }
            throw IllegalArgumentException("LSP_COMMAND_MISSING")
        }

        if (!program.startsWith("/") || ".." in program.split('/') ||
            trustedPrefixes.none { program.startsWith(it) }
        ) {
            throw IllegalArgumentException("LSP_COMMAND_INVALID")
        }
        if (!guestEntryExists(rootfs, program)) {
            throw IllegalArgumentException("LSP_COMMAND_MISSING")
        }
        return requireSafeExecutable(rootfs, program)
    }

    /** 解析后拒绝 shell/解释器/包管理器类启动器，避免插件借 trusted 程序执行任意命令。 */
    private fun requireSafeExecutable(rootfs: java.io.File, guestPath: String): String {
        val resolved = resolveGuestExecutable(rootfs, guestPath)
            ?: throw IllegalArgumentException("LSP_COMMAND_INVALID")
        val name = resolved.substringAfterLast('/')
        val forbidden = name in LSP_FORBIDDEN_LAUNCHERS ||
            name.startsWith("python") ||
            name.startsWith("node") ||
            name.startsWith("perl") ||
            name.startsWith("ruby") ||
            name.startsWith("php") ||
            name.startsWith("busybox") ||
            name.startsWith("env")
        if (forbidden) throw IllegalArgumentException("LSP_COMMAND_INVALID")
        return resolved
    }

    /** 插件参数不得引用 cwd 相对路径、用户工作区、临时目录或已另 bind 的系统/配置目录。 */
    private fun isUnsafeLspArg(argument: String): Boolean {
        if (argument.isEmpty()) return false
        if (argument.contains('\n') || argument.contains('\u0000')) return true
        val normalized = argument.replace('\\', '/')
        if (normalized == "." || normalized == ".." ||
            normalized.startsWith("./") || normalized.startsWith("../") ||
            "../" in normalized || "/root/workspace/" in normalized ||
            normalized == "/root/workspace"
        ) {
            return true
        }
        val protectedPrefixes = listOf(
            "/dev/", "/proc/", "/sys/", "/system/", "/root/.aicode/",
            "/tmp/", "/sdcard/", "/storage/"
        )
        return protectedPrefixes.any { normalized.startsWith(it) }
    }

    private fun guestEntryExists(rootfs: java.io.File, guestPath: String): Boolean {
        val path = java.io.File(rootfs, guestPath.trimStart('/')).toPath()
        return java.nio.file.Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS) ||
            java.nio.file.Files.isSymbolicLink(path)
    }

    /**
     * 逐段解析 guest 路径：绝对 symlink 从 rootfs 根重新开始，相对 symlink 相对当前父目录；
     * 最终必须是 rootfs 内可执行普通文件，且不落在受保护 guest 前缀。失败/循环返回 null。
     */
    private fun resolveGuestExecutable(rootfs: java.io.File, guestPath: String): String? {
        if (!guestPath.startsWith("/")) return null
        val pending = ArrayDeque<String>()
        for (part in guestPath.trimStart('/').split('/')) {
            if (part.isNotEmpty()) pending.addLast(part)
        }
        val resolved = ArrayList<String>()
        var steps = 0
        while (pending.isNotEmpty()) {
            if (++steps > 64) return null
            val part = pending.removeFirst()
            when (part) {
                "." -> continue
                ".." -> {
                    if (resolved.isEmpty()) return null
                    resolved.removeAt(resolved.lastIndex)
                }
                else -> {
                    val candidateParts = resolved + part
                    val candidateGuest = "/" + candidateParts.joinToString("/")
                    val hostPath = java.io.File(rootfs, candidateGuest.trimStart('/'))
                    val path = hostPath.toPath()
                    if (!java.nio.file.Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                        return null
                    }
                    if (java.nio.file.Files.isSymbolicLink(path)) {
                        val target = java.nio.file.Files.readSymbolicLink(path).toString()
                        if (target.startsWith("/")) resolved.clear()
                        val targetParts = target.trimStart('/').split('/').filter { it.isNotEmpty() }
                        for (index in targetParts.indices.reversed()) pending.addFirst(targetParts[index])
                        continue
                    }
                    if (pending.isEmpty()) {
                        if (isProtectedGuestPath(candidateGuest)) return null
                        return if (java.nio.file.Files.isRegularFile(path) &&
                            java.nio.file.Files.isExecutable(path)
                        ) {
                            candidateGuest
                        } else {
                            null
                        }
                    }
                    if (!java.nio.file.Files.isDirectory(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                        return null
                    }
                    resolved.add(part)
                }
            }
        }
        return null
    }

    /** 工作区与已 bind 的 /dev /proc /sys /system、App 配置目录、临时目录不得作为最终可执行目标。 */
    private fun isProtectedGuestPath(guestPath: String): Boolean {
        val path = "/" + guestPath.trimStart('/')
        val prefixes = listOf(
            "/root/workspace/",
            "/dev/",
            "/proc/",
            "/sys/",
            "/system/",
            "/root/.aicode/",
            "/tmp/",
            "/sdcard/",
            "/storage/"
        )
        return prefixes.any { path == it.trimEnd('/') || path.startsWith(it) }
    }

    private fun isSafeSinglePathComponent(name: String): Boolean =
        name.isNotEmpty() && name != "." && name != ".." &&
            '/' !in name && '\\' !in name && ':' !in name &&
            '\n' !in name && '\u0000' !in name

    /** 不跟随符号链接的真实目录判断。 */
    private fun isRealDirectory(file: java.io.File): Boolean = runCatching {
        java.nio.file.Files.readAttributes(
            file.toPath(),
            java.nio.file.attribute.BasicFileAttributes::class.java,
            java.nio.file.LinkOption.NOFOLLOW_LINKS
        ).isDirectory
    }.getOrDefault(false)
}
