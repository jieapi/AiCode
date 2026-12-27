package com.aicode.feature.workspace.data.repository

import android.content.Context
import com.aicode.core.util.FileLogger
import com.aicode.feature.execution.domain.ExecutionBackend
import com.aicode.core.workspace.model.Workspace
import com.aicode.feature.workspace.domain.WORKTREES_DIR
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.Comparator

/** 本地 PRoot 后端的工作区访问：目录固定在 `filesDir/projects` 下。 */
internal class LocalWorkspaceAccess(
    private val context: Context,
    private val externalWorkspaces: suspend () -> List<WorkspaceRepositoryImpl.ExternalWorkspaceRecord>
) : WorkspaceAccess {

    /**
     * 所有项目的父目录，固定用内部 filesDir（app 私有 ext4）。
     *
     * 必须是 ext4：外部私有目录（getExternalFilesDir）落在 emulated/FUSE 存储，内核拒绝
     * symlink()，npm/pnpm/yarn/git 建软链时会 `EACCES symlink` 而失败。filesDir 是 ext4，
     * symlink 原生可用，所有工具链零配置即可跑。对外可见性由 DocumentsProvider 暴露，不依赖物理位置。
     */
    private val projectsRoot: File by lazy {
        File(context.filesDir, "projects").apply { mkdirs() }
    }

    override suspend fun listWorkspaces(backend: ExecutionBackend): List<Workspace> {
        val topLevel = projectsRoot.listFiles { f -> f.isDirectory }
            ?.filter { it.name != WORKTREES_DIR }
            ?.sortedBy { it.name.lowercase() }
            ?: emptyList()
        val internal = topLevel.map { Workspace(name = it.name, path = it.absolutePath) }
        // 各工作区根下 `.worktrees/<name>` 是 git 工作树，作为独立工作区列出并记录所属主工作区。
        val worktrees = topLevel.flatMap { repo ->
            File(repo, WORKTREES_DIR)
                .listFiles { f -> f.isDirectory }
                ?.sortedBy { it.name.lowercase() }
                ?.map { wt ->
                    WorktreeManager.normalizeLocalLinks(projectsRoot, repo.name, wt.name)
                    Workspace(
                        name = "${repo.name} · ${wt.name}",
                        path = wt.absolutePath,
                        worktreeParentPath = repo.absolutePath
                    )
                }
                .orEmpty()
        }
        // 外部本地工作区：失联（目录被移动/删除）时保留记录并标记不可用，目录恢复后自动重新可用
        val external = WorkspaceRepositoryImpl.mapExternalWorkspaces(externalWorkspaces()) { File(it).isDirectory }
        return internal + worktrees + external
    }

    override suspend fun createWorkspace(
        backend: ExecutionBackend,
        name: String,
        existingNames: Set<String>,
        checkCurrent: suspend () -> Unit
    ): Workspace? {
        val dir = File(projectsRoot, name)
        if (dir.exists() || existingNames.any { it == name }) {
            FileLogger.w(WORKSPACE_TAG, "新建工作区失败：已存在 '$name'")
            return null
        }
        if (!dir.mkdirs()) {
            FileLogger.e(WORKSPACE_TAG, "新建工作区失败：无法创建目录 ${dir.absolutePath}")
            return null
        }
        return Workspace(name = name, path = dir.absolutePath)
    }

    override suspend fun deleteWorkspace(
        backend: ExecutionBackend,
        target: Workspace,
        checkCurrent: suspend () -> Unit
    ): Boolean {
        val dir = File(target.path).toPath()
        if (dir.parent != projectsRoot.toPath() || !Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) return false
        return backendCall {
            Files.walk(dir).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) } }
            true
        } == true
    }

    override fun fallbackPath(): String = projectsRoot.absolutePath

    /** 创建回退工作区目录；目录已存在或创建成功时返回 true。 */
    fun createFallbackDirectory(name: String): Boolean {
        val dir = File(projectsRoot, name)
        return dir.isDirectory || dir.mkdirs()
    }
}
