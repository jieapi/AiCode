package com.aicode.feature.workspace.domain.remote

import com.aicode.feature.workspace.domain.model.RemoteConnection
import com.aicode.feature.workspace.domain.model.RemoteMount
import com.aicode.feature.workspace.domain.model.RemoteProtocol
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import com.aicode.feature.execution.domain.RemoteAuth

/**
 * [SyncEngine] 全量同步的忽略规则（自定义忽略 + .gitignore）行为验证，
 * 用 fake [RemoteSyncClient] 断言被忽略的文件确实不会下载/上传。
 */
class SyncEngineIgnoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val remoteRoot = "/remote/ws"
    private val syncEngines = mutableListOf<SyncEngine>()

    @After
    fun tearDown() = runTest {
        syncEngines.forEach { it.shutdown() }
        syncEngines.clear()
    }

    private fun remoteOrphanTree() = mapOf(
        remoteRoot to listOf(RemoteFileInfo("deleted-dir", true, 0, 0)),
        "$remoteRoot/deleted-dir" to listOf(RemoteFileInfo("child.txt", false, 3, 0))
    )

    private fun newEngine(
        localRoot: File,
        ignoredPatternsStr: String = "",
        useGitIgnore: Boolean = false,
        client: FakeSyncClient,
        previouslySynced: Map<String, FileFingerprint> = emptyMap()
    ): SyncEngine {
        val connection = RemoteConnection(
            id = "c1", name = "test", protocol = RemoteProtocol.SFTP,
            host = "example.com", port = 22, username = "u"
        )
        val mount = RemoteMount(
            id = "m1", connectionId = "c1",
            remotePath = remoteRoot, localMountPath = localRoot.absolutePath
        )
        val indexStore = SyncIndexStore(File(tempFolder.root, "sync-index"))
        if (previouslySynced.isNotEmpty()) indexStore.save("m1", previouslySynced)
        return SyncEngine(mount, connection, client, RemoteAuth.Password("p"), ignoredPatternsStr, useGitIgnore, 50, indexStore)
            .also { syncEngines.add(it) }
    }

    @Test
    fun download_skips_custom_ignored_directories() = runTest {
        val client = FakeSyncClient(
            remoteFiles = mapOf(
                remoteRoot to listOf(
                    RemoteFileInfo("a.txt", false, 10, 0),
                    RemoteFileInfo("build", true, 0, 0),
                    RemoteFileInfo("b.log", false, 10, 0)
                ),
                "$remoteRoot/build" to listOf(RemoteFileInfo("out.log", false, 10, 0))
            )
        )
        newEngine(tempFolder.root, ignoredPatternsStr = "build", client = client).downloadWorkspace()

        assertEquals(listOf("$remoteRoot/a.txt", "$remoteRoot/b.log"), client.downloaded)
        assertFalse("$remoteRoot/build/out.log" in client.downloaded)
    }

    @Test
    fun download_applies_gitignore_star_ext() = runTest {
        tempFolder.newFile(".gitignore").writeText("*.log\n")
        val client = FakeSyncClient(
            remoteFiles = mapOf(
                remoteRoot to listOf(
                    RemoteFileInfo("a.txt", false, 10, 0),
                    RemoteFileInfo("debug.log", false, 10, 0),
                    RemoteFileInfo("src", true, 0, 0)
                ),
                "$remoteRoot/src" to listOf(
                    RemoteFileInfo("main.kt", false, 10, 0),
                    RemoteFileInfo("app.log", false, 10, 0)
                )
            )
        )
        newEngine(tempFolder.root, useGitIgnore = true, client = client).downloadWorkspace()

        assertEquals(listOf("$remoteRoot/a.txt", "$remoteRoot/src/main.kt"), client.downloaded)
        assertFalse("$remoteRoot/debug.log" in client.downloaded)
        assertFalse("$remoteRoot/src/app.log" in client.downloaded)
    }

    @Test
    fun download_applies_gitignore_multi_segment_pattern() = runTest {
        tempFolder.newFile(".gitignore").writeText("build/*.log\n")
        val client = FakeSyncClient(
            remoteFiles = mapOf(
                remoteRoot to listOf(RemoteFileInfo("build", true, 0, 0)),
                "$remoteRoot/build" to listOf(
                    RemoteFileInfo("out.log", false, 10, 0),
                    RemoteFileInfo("keep.txt", false, 10, 0)
                )
            )
        )
        newEngine(tempFolder.root, useGitIgnore = true, client = client).downloadWorkspace()

        assertEquals(listOf("$remoteRoot/build/keep.txt"), client.downloaded)
        assertFalse("$remoteRoot/build/out.log" in client.downloaded)
    }

    @Test
    fun upload_skips_custom_ignored_paths() = runTest {
        tempFolder.newFile("keep.txt").writeText("keep")
        File(tempFolder.newFolder("node_modules", "pkg"), "index.js").writeText("x")
        File(tempFolder.newFolder("dist"), "bundle.js").writeText("y")

        val client = FakeSyncClient()
        newEngine(tempFolder.root, ignoredPatternsStr = "node_modules,dist", client = client).uploadWorkspace()

        assertEquals(listOf("$remoteRoot/keep.txt"), client.uploaded)
        assertTrue(client.createdDirs.isEmpty())
    }

    @Test
    fun upload_applies_gitignore() = runTest {
        tempFolder.newFile(".gitignore").writeText("*.bak\n")
        tempFolder.newFile("real.txt").writeText("real")
        tempFolder.newFile("junk.bak").writeText("junk")
        tempFolder.newFolder("logs")
        File(tempFolder.root, "logs/debug.bak").writeText("d")

        val client = FakeSyncClient()
        newEngine(tempFolder.root, useGitIgnore = true, client = client).uploadWorkspace()

        assertEquals(setOf("$remoteRoot/.gitignore", "$remoteRoot/real.txt"), client.uploaded.toSet())
        assertEquals(listOf("$remoteRoot/logs"), client.createdDirs)
        assertFalse(client.uploaded.any { it.endsWith("junk.bak") || it.endsWith("debug.bak") })
    }

    @Test
    fun truncatedBatch_reconcilesFilesAndDeletesRemoteOrphans() = runTest {
        val current = tempFolder.newFile("current.txt").apply { writeText("current") }
        val client = FakeSyncClient(
            remoteFiles = remoteOrphanTree(),
            expectedUploadPath = "$remoteRoot/current.txt",
            expectedDeletePath = "$remoteRoot/deleted-dir"
        )
        val engine = newEngine(
            tempFolder.root,
            client = client,
            previouslySynced = mapOf("deleted-dir/child.txt" to FileFingerprint(3, 0))
        )

        engine.enqueueLocalChanges(
            (0..512).map { File(tempFolder.root, "change-$it.txt").absolutePath },
            truncated = true
        )

        assertTrue("remote orphan was not deleted", client.deletedSignal.await(5, TimeUnit.SECONDS))
        assertEquals(
            listOf("$remoteRoot/deleted-dir/child.txt", "$remoteRoot/deleted-dir"),
            client.deleted.filter { it == "$remoteRoot/deleted-dir/child.txt" || it == "$remoteRoot/deleted-dir" }
        )
        assertTrue("existing local file was not uploaded", client.uploadSignal.await(5, TimeUnit.SECONDS))
        assertTrue("$remoteRoot/current.txt" in client.uploaded)
        assertTrue(current.isFile)
    }

    @Test
    fun reconciliation_preservesRemoteOnlyFilesAndDirectories() = runTest {
        tempFolder.newFile("local.txt").writeText("local")
        val client = FakeSyncClient(
            remoteFiles = mapOf(
                remoteRoot to listOf(
                    RemoteFileInfo("remote-only.txt", false, 6, 0),
                    RemoteFileInfo("untracked-dir", true, 0, 0)
                ),
                "$remoteRoot/untracked-dir" to listOf(RemoteFileInfo("child.txt", false, 3, 0))
            ),
            expectedUploadPath = "$remoteRoot/local.txt"
        )
        val engine = newEngine(tempFolder.root, client = client)

        engine.requestFullReconciliation()

        assertTrue("local file was not synced", client.uploadSignal.await(5, TimeUnit.SECONDS))
        assertTrue(client.deleted.isEmpty())
    }

    @Test
    fun missingLocalRoot_retriesWithoutDeletingRemoteFiles() = runTest {
        val client = FakeSyncClient(
            remoteFiles = remoteOrphanTree(),
            expectedDeletePath = "$remoteRoot/deleted-dir"
        )
        val engine = newEngine(
            File(tempFolder.root, "missing-local-root"),
            client = client,
            previouslySynced = mapOf("deleted-dir/child.txt" to FileFingerprint(3, 0))
        )

        engine.requestFullReconciliation()

        assertTrue("reconciliation did not start", client.connectionChecked.await(5, TimeUnit.SECONDS))
        assertFalse("remote files were deleted without a readable local root", client.deletedSignal.await(250, TimeUnit.MILLISECONDS))
        assertTrue(client.deleted.isEmpty())
    }

    @Test
    fun queueOverflow_reconcilesFilesAndDeletesRemoteOrphans() = runTest {
        val busy = tempFolder.newFile("busy.txt").apply { writeText("busy") }
        val client = FakeSyncClient(
            remoteFiles = remoteOrphanTree(),
            blockedUploadPath = busy.absolutePath,
            expectedUploadPath = "$remoteRoot/busy.txt",
            expectedDeletePath = "$remoteRoot/deleted-dir"
        )
        val engine = newEngine(
            tempFolder.root,
            client = client,
            previouslySynced = mapOf("deleted-dir/child.txt" to FileFingerprint(3, 0))
        )

        engine.enqueueLocalChange(busy.absolutePath)
        assertTrue("sync worker did not start the blocking upload", client.uploadStarted.await(5, TimeUnit.SECONDS))
        try {
            repeat(4097) { engine.enqueueLocalChange(File(tempFolder.root, "missing-$it.txt").absolutePath) }
        } finally {
            client.allowBlockedUpload.countDown()
        }

        assertTrue("remote orphan was not deleted", client.deletedSignal.await(5, TimeUnit.SECONDS))
        assertEquals(
            listOf("$remoteRoot/deleted-dir/child.txt", "$remoteRoot/deleted-dir"),
            client.deleted.filter { it == "$remoteRoot/deleted-dir/child.txt" || it == "$remoteRoot/deleted-dir" }
        )
        assertTrue("existing local file was not uploaded", client.uploadSignal.await(5, TimeUnit.SECONDS))
        assertTrue("$remoteRoot/busy.txt" in client.uploaded)
    }

    @Test
    fun upload_rejected_file_does_not_reconnect_or_block_other_files() = runTest {
        tempFolder.newFile("rejected.txt").writeText("bad")
        tempFolder.newFile("normal.txt").writeText("ok")
        val client = FakeSyncClient(rejectedUpload = "$remoteRoot/rejected.txt")

        newEngine(tempFolder.root, client = client).uploadWorkspace()

        assertEquals(listOf("$remoteRoot/normal.txt"), client.uploaded)
        assertEquals(0, client.reconnects)
    }

    /** 记录调用轨迹的假客户端，不触网。 */
    private class FakeSyncClient(
        private val remoteFiles: Map<String, List<RemoteFileInfo>> = emptyMap(),
        private val rejectedUpload: String? = null,
        private val blockedUploadPath: String? = null,
        private val expectedUploadPath: String? = null,
        private val expectedDeletePath: String? = null
    ) : RemoteSyncClient {
        var reconnects = 0
        val downloaded = CopyOnWriteArrayList<String>()
        val uploaded = CopyOnWriteArrayList<String>()
        val createdDirs = CopyOnWriteArrayList<String>()
        val deleted = CopyOnWriteArrayList<String>()
        val deletedSignal = CountDownLatch(1)
        val uploadSignal = CountDownLatch(1)
        val uploadStarted = CountDownLatch(1)
        val allowBlockedUpload = CountDownLatch(1)
        val connectionChecked = CountDownLatch(1)
        private val blockUsed = AtomicBoolean(false)

        override suspend fun connect(host: String, port: Int, username: String, auth: RemoteAuth) = Unit
        override suspend fun disconnect() = Unit
        override suspend fun listFiles(remotePath: String): List<RemoteFileInfo> =
            remoteFiles[remotePath] ?: emptyList()
        override suspend fun downloadFile(remotePath: String, localPath: String) {
            downloaded += remotePath
        }
        override suspend fun uploadFile(localPath: String, remotePath: String) {
            if (remotePath == rejectedUpload) throw RemoteFileRejectedException("rejected")
            if (localPath == blockedUploadPath && blockUsed.compareAndSet(false, true)) {
                uploadStarted.countDown()
                allowBlockedUpload.await(5, TimeUnit.SECONDS)
            }
            uploaded += remotePath
            if (remotePath == expectedUploadPath) uploadSignal.countDown()
        }
        override suspend fun createDirectory(remotePath: String) {
            createdDirs += remotePath
        }
        override suspend fun delete(remotePath: String) {
            deleted += remotePath
            if (remotePath == expectedDeletePath) deletedSignal.countDown()
        }
        override suspend fun isConnected(): Boolean {
            connectionChecked.countDown()
            return true
        }
        override suspend fun reconnect(host: String, port: Int, username: String, auth: RemoteAuth) {
            reconnects++
        }
    }
}
