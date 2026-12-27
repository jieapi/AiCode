package com.aicode.feature.workspace.data.repository

import com.aicode.core.util.shellQuote
import com.aicode.core.workspace.model.Workspace
import com.aicode.feature.execution.domain.CommandEngine
import com.aicode.feature.execution.domain.ContainerInstaller
import com.aicode.feature.execution.domain.WorkspacePathMapper
import com.aicode.feature.workspace.domain.WORKTREES_DIR
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * git 工作树管理：在原工作区根的 [com.aicode.feature.workspace.domain.WORKTREES_DIR] 下创建 / 删除 linked worktree。
 *
 * 本地 PRoot 模式下项目根被绑定到容器内 [WorkspacePathMapper.PROJECTS_ROOT]，因此 git 命令
 * 必须走容器路径执行——git 会把这组路径写进 `.git` 文件的 gitdir 与主仓库的 worktrees 登记，
 * 而 `/root/projects/...` 在每个工作区容器里都有效；用 `/root/workspace` 会随当前工作区切换失效。
 * 远程 SSH 模式没有挂载层，直接使用服务器真实路径。
 */
@Singleton
class WorktreeManager @Inject constructor(
    private val containerInstaller: ContainerInstaller,
    private val commandEngine: CommandEngine
) {
    companion object {
        /**
         * 本地模式下同一宿主目录在容器内同时存在 `/root/workspace`（当前工作区）与
         * `/root/projects/<repo>` 两个路径，proot 的路径反解可能让 git 把 gitdir 记成
         * `/root/workspace/.git/worktrees/<name>`；切到工作树工作区后 `/root/workspace` 已指向
         * 工作树自身，该路径不再有效。统一改写为所有本地工作区容器都挂载的固定路径
         * `/root/projects/...`；已经建好的工作树在扫描时也由这里自愈。
         */
        internal fun normalizeLocalLinks(projectsRoot: File, repoDir: String, worktreeName: String) {
            val repo = File(projectsRoot, repoDir)
            val worktreeDir = File(File(repo, WORKTREES_DIR), worktreeName)
            val worktreeGitFile = File(worktreeDir, ".git")
            val backlinkFile = File(File(File(repo, ".git"), "worktrees"), "$worktreeName/gitdir")
            if (!worktreeGitFile.isFile || !backlinkFile.isFile) return
            val containerRepo = "${WorkspacePathMapper.PROJECTS_ROOT}/$repoDir"
            val expectedGitFile = "gitdir: $containerRepo/.git/worktrees/$worktreeName\n"
            val expectedBacklink = "$containerRepo/$WORKTREES_DIR/$worktreeName/.git\n"
            runCatching {
                if (worktreeGitFile.readText() != expectedGitFile) worktreeGitFile.writeText(expectedGitFile)
                if (backlinkFile.readText() != expectedBacklink) backlinkFile.writeText(expectedBacklink)
            }
        }
    }

    private data class CommandOutcome(val output: String, val exitCode: Int?)
    /** 创建工作树的失败原因；由调用方映射为界面文案。 */
    sealed interface Failure {
        data class GitOutput(val message: String) : Failure
        data class CommandUnavailable(val message: String) : Failure
        data object NotGitRepo : Failure
        data object NotRepoRoot : Failure
        data object NestedWorktree : Failure
        data object InvalidPath : Failure
    }

    /**
     * 校验工作区根是 git 仓库顶层，并创建工作树（新分支）。
     *
     * @return 失败原因；null 表示创建成功。
     */
    suspend fun createWorktree(
        parent: Workspace,
        isRemote: Boolean,
        name: String,
        branch: String
    ): Failure? {
        val repoPath = repoPathFor(parent.path, isRemote) ?: return Failure.InvalidPath
        val gitDir = "$repoPath/.git"
        val check = runCommand(
            "git -C ${shellQuote(repoPath)} rev-parse --show-prefix",
            projectPath = parent.path
        )
        if (check.exitCode == null) return Failure.CommandUnavailable(check.output.trim())
        if (check.exitCode != 0) return Failure.NotGitRepo
        if (check.output.trim().isNotEmpty()) return Failure.NotRepoRoot
        if (runCommand("test -d ${shellQuote(gitDir)}", projectPath = parent.path).exitCode != 0) {
            return Failure.NestedWorktree
        }
        val worktreePath = "$repoPath/$WORKTREES_DIR/$name"
        val result = runCommand(
            "git -C ${shellQuote(repoPath)} worktree add -b ${shellQuote(branch)} ${shellQuote(worktreePath)}",
            projectPath = parent.path
        )
        if (result.exitCode != 0) return Failure.GitOutput(result.output.trim())
        ensureExcluded(repoPath, parent.path)
        if (!isRemote) {
            val relativeRepo = runCatching {
                File(parent.path).relativeTo(containerInstaller.projectsDir).invariantSeparatorsPath
            }.getOrNull()
            if (relativeRepo != null) {
                normalizeLocalLinks(containerInstaller.projectsDir, relativeRepo, name)
            }
        }
        return null
    }

    /** 删除工作树（强制，分支保留）。登记已失效时先 prune 再清理残留目录。 */
    suspend fun removeWorktree(worktree: Workspace, isRemote: Boolean): Boolean {
        val parentPath = worktree.worktreeParentPath ?: return false
        val repoPath = repoPathFor(parentPath, isRemote) ?: return false
        val worktreePath = repoPathFor(worktree.path, isRemote) ?: return false
        val removed = runCommand(
            "git -C ${shellQuote(repoPath)} worktree remove --force ${shellQuote(worktreePath)}",
            projectPath = parentPath
        )
        if (removed.exitCode == 0) return true
        runCommand("git -C ${shellQuote(repoPath)} worktree prune", projectPath = parentPath)
        if (runCommand("test -d ${shellQuote(worktreePath)}", projectPath = parentPath).exitCode != 0) return true
        return runCommand("rm -rf -- ${shellQuote(worktreePath)}", projectPath = parentPath).exitCode == 0
    }

    /** 把宿主路径转换为 git 命令要操作的路径：本地为容器内固定路径，远程为真实路径。 */
    private fun repoPathFor(hostPath: String, isRemote: Boolean): String? {
        val normalized = hostPath.trimEnd('/')
        if (isRemote) return normalized.takeIf { it.isNotEmpty() }
        val root = containerInstaller.projectsDir.absolutePath.trimEnd('/')
        if (normalized == root || !normalized.startsWith("$root/")) return null
        val relative = normalized.removePrefix("$root/")
        return "${WorkspacePathMapper.PROJECTS_ROOT}/$relative"
    }

    private suspend fun ensureExcluded(repoPath: String, projectPath: String) {
        val excludeDir = "$repoPath/.git/info"
        val exclude = "$excludeDir/exclude"
        val pattern = shellQuote("$WORKTREES_DIR/")
        runCommand(
            "mkdir -p ${shellQuote(excludeDir)} && " +
                "(grep -qxF $pattern ${shellQuote(exclude)} 2>/dev/null || echo $pattern >> ${shellQuote(exclude)})",
            projectPath = projectPath
        )
    }

    private suspend fun runCommand(command: String, projectPath: String): CommandOutcome {
        val result = commandEngine.runCommandSyncUnbounded(command, projectPath)
        return CommandOutcome(result.output, result.exitCode)
    }
}
