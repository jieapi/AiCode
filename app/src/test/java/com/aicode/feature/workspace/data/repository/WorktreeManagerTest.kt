package com.aicode.feature.workspace.data.repository

import com.aicode.core.workspace.model.Workspace
import com.aicode.core.workspace.model.WorkspaceType
import com.aicode.feature.execution.domain.CommandEngine
import com.aicode.feature.execution.domain.CommandResult
import com.aicode.feature.execution.domain.ContainerInstaller
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WorktreeManagerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val engine: CommandEngine = mockk()
    private val installer: ContainerInstaller = mockk()
    private val commands = mutableListOf<Pair<String, String>>()
    private lateinit var projectsDir: File

    private fun newManager(handler: (String) -> CommandResult = { CommandResult("", 0) }): WorktreeManager {
        projectsDir = tmp.newFolder()
        every { installer.projectsDir } returns projectsDir
        coEvery { engine.runCommandSyncUnbounded(any(), any(), any()) } answers {
            val command = firstArg<String>()
            val projectPath = secondArg<String>()
            commands += command to projectPath
            handler(command)
        }
        return WorktreeManager(installer, engine)
    }

    @Test
    fun createWorktree_local_usesContainerProjectsPath() = runTest {
        val manager = newManager()
        val parentDir = File(projectsDir, "my-repo").apply { mkdirs() }
        val parent = Workspace(name = "my-repo", path = parentDir.absolutePath)

        val failure = manager.createWorktree(parent, isRemote = false, name = "feat", branch = "feature-x")

        assertNull(failure)
        val add = commands.first { "worktree add" in it.first }
        assertEquals(
            "git -C '/root/projects/my-repo' worktree add -b 'feature-x' '/root/projects/my-repo/.worktrees/feat'",
            add.first
        )
        assertEquals(parentDir.absolutePath, add.second)
        assertTrue(commands.any { "grep -qxF '.worktrees/'" in it.first })
    }

    @Test
    fun createWorktree_local_normalizesLinksToProjectsRoot() = runTest {
        val manager = newManager()
        val parentDir = File(projectsDir, "my-repo").apply { mkdirs() }
        val gitDir = File(parentDir, ".git/worktrees/feat").apply { mkdirs() }
        File(gitDir, "gitdir").writeText("/root/workspace/.worktrees/feat/.git\n")
        val worktreeDir = File(parentDir, ".worktrees/feat").apply { mkdirs() }
        File(worktreeDir, ".git").writeText("gitdir: /root/workspace/.git/worktrees/feat\n")
        val parent = Workspace(name = "my-repo", path = parentDir.absolutePath)

        val failure = manager.createWorktree(parent, isRemote = false, name = "feat", branch = "feature-x")

        assertNull(failure)
        assertEquals(
            "gitdir: /root/projects/my-repo/.git/worktrees/feat\n",
            File(worktreeDir, ".git").readText()
        )
        assertEquals(
            "/root/projects/my-repo/.worktrees/feat/.git\n",
            File(gitDir, "gitdir").readText()
        )
    }

    @Test
    fun createWorktree_remote_usesRealServerPath() = runTest {
        val manager = newManager()
        val parent = Workspace(
            name = "my-repo",
            path = "/srv/projects/my-repo",
            type = WorkspaceType.REMOTE
        )

        val failure = manager.createWorktree(parent, isRemote = true, name = "wt", branch = "b")

        assertNull(failure)
        val add = commands.first { "worktree add" in it.first }
        assertEquals(
            "git -C '/srv/projects/my-repo' worktree add -b 'b' '/srv/projects/my-repo/.worktrees/wt'",
            add.first
        )
        assertEquals("/srv/projects/my-repo", add.second)
    }

    @Test
    fun createWorktree_notGitRepo_returnsReasonWithoutAdding() = runTest {
        val manager = newManager { command ->
            if ("rev-parse --show-prefix" in command) CommandResult("fatal: not a git repository", 128)
            else CommandResult("", 0)
        }
        val parentDir = File(projectsDir, "my-repo").apply { mkdirs() }
        val parent = Workspace(name = "my-repo", path = parentDir.absolutePath)

        val failure = manager.createWorktree(parent, isRemote = false, name = "feat", branch = "b")

        assertEquals(WorktreeManager.Failure.NotGitRepo, failure)
        assertFalse(commands.any { "worktree add" in it.first })
    }

    @Test
    fun createWorktree_gitWorktreeParent_rejected() = runTest {
        val manager = newManager { command ->
            when {
                "rev-parse --show-prefix" in command -> CommandResult("", 0)
                "test -d" in command -> CommandResult("", 1)
                else -> CommandResult("", 0)
            }
        }
        val parentDir = File(projectsDir, "repo").apply { mkdirs() }
        val parent = Workspace(name = "repo", path = parentDir.absolutePath)

        val failure = manager.createWorktree(parent, isRemote = false, name = "feat", branch = "b")

        assertEquals(WorktreeManager.Failure.NestedWorktree, failure)
        assertFalse(commands.any { "worktree add" in it.first })
    }

    @Test
    fun createWorktree_pathOutsideProjectsRejected() = runTest {
        val manager = newManager()
        val parent = Workspace(name = "external", path = "/storage/emulated/0/external")

        val failure = manager.createWorktree(parent, isRemote = false, name = "feat", branch = "b")

        assertEquals(WorktreeManager.Failure.InvalidPath, failure)
        assertTrue(commands.isEmpty())
    }

    @Test
    fun removeWorktree_local_removesFromContainerRepoPath() = runTest {
        val manager = newManager()
        val parentDir = File(projectsDir, "repo").apply { mkdirs() }
        val worktree = Workspace(
            name = "repo · wt",
            path = File(parentDir, ".worktrees/wt").absolutePath,
            worktreeParentPath = parentDir.absolutePath
        )

        val removed = manager.removeWorktree(worktree, isRemote = false)

        assertTrue(removed)
        val remove = commands.first { "worktree remove" in it.first }
        assertEquals(
            "git -C '/root/projects/repo' worktree remove --force '/root/projects/repo/.worktrees/wt'",
            remove.first
        )
        assertEquals(parentDir.absolutePath, remove.second)
    }
}
