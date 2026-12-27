package com.aicode.feature.workspace.data.repository

import android.content.Context
import com.aicode.feature.execution.domain.ExecutionBackend
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LocalWorkspaceAccessTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun listWorkspaces_discoversWorktreesUnderWorkspaceRoot() = runTest {
        val filesDir = tmp.newFolder("files")
        val projects = File(filesDir, "projects")
        val repo = File(projects, "repo").apply { mkdirs() }
        val worktree = File(repo, ".worktrees/feat").apply { mkdirs() }
        File(projects, "other").mkdirs()
        val context = mockk<Context>()
        every { context.filesDir } returns filesDir
        val access = LocalWorkspaceAccess(context) { emptyList() }

        val list = access.listWorkspaces(mockk<ExecutionBackend>(relaxed = true))

        assertEquals(listOf("other", "repo", "repo · feat"), list.map { it.name })
        val discovered = list.first { it.name == "repo · feat" }
        assertEquals(worktree.absolutePath, discovered.path)
        assertEquals(repo.absolutePath, discovered.worktreeParentPath)
        assertTrue(discovered.isWorktree)
    }

    @Test
    fun listWorkspaces_repairsMismatchedWorktreeLinks() = runTest {
        val filesDir = tmp.newFolder("files")
        val projects = File(filesDir, "projects")
        val repo = File(projects, "repo").apply { mkdirs() }
        val worktree = File(repo, ".worktrees/feat").apply { mkdirs() }
        File(worktree, ".git").writeText("gitdir: /root/workspace/.git/worktrees/feat\n")
        val gitDir = File(repo, ".git/worktrees/feat").apply { mkdirs() }
        File(gitDir, "gitdir").writeText("/root/workspace/.worktrees/feat/.git\n")
        val context = mockk<Context>()
        every { context.filesDir } returns filesDir
        val access = LocalWorkspaceAccess(context) { emptyList() }

        access.listWorkspaces(mockk<ExecutionBackend>(relaxed = true))

        assertEquals(
            "gitdir: /root/projects/repo/.git/worktrees/feat\n",
            File(worktree, ".git").readText()
        )
        assertEquals(
            "/root/projects/repo/.worktrees/feat/.git\n",
            File(gitDir, "gitdir").readText()
        )
    }
}
