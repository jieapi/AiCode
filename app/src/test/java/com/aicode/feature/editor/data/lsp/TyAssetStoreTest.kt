package com.aicode.feature.editor.data.lsp

import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.GZIPOutputStream
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.tar.TarConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeTrue
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TyAssetStoreTest {
    @get:Rule
    val temp = TemporaryFolder()

    @After
    fun unlockTestDirectories() {
        // TyAssetStore 会把安装目录锁到 0555（运行时安全边界）；TemporaryFolder 清理前需恢复写权限。
        temp.root.walkBottomUp().forEach { file ->
            runCatching {
                file.setReadable(true, false)
                file.setExecutable(true, false)
                file.setWritable(true, false)
            }
        }
    }

    @Test
    fun `extracts the one fixed regular member`() {
        val archive = temp.newFile("ty.tar.gz")
        writeArchive(
            archive,
            listOf(
                Entry("ty-aarch64-unknown-linux-musl/", directory = true),
                Entry(TyAssetStore.MEMBER_NAME, bytes = "hello-ty".toByteArray())
            )
        )
        val destination = temp.newFile("ty")

        TyAssetStore.extractMember(archive, destination, TyAssetStore.MEMBER_NAME, 128)

        assertEquals("hello-ty", destination.readText())
    }

    @Test
    fun `rejects symlink member`() {
        val archive = temp.newFile("ty-symlink.tar.gz")
        writeArchive(
            archive,
            listOf(
                Entry(TyAssetStore.MEMBER_NAME, linkName = "/tmp/evil")
            )
        )
        val destination = temp.newFile("ty")

        assertThrows(IOException::class.java) {
            TyAssetStore.extractMember(archive, destination, TyAssetStore.MEMBER_NAME, 128)
        }
    }

    @Test
    fun `rejects duplicate and unexpected members`() {
        val duplicate = temp.newFile("ty-duplicate.tar.gz")
        writeArchive(
            duplicate,
            listOf(
                Entry(TyAssetStore.MEMBER_NAME, bytes = "a".toByteArray()),
                Entry(TyAssetStore.MEMBER_NAME, bytes = "b".toByteArray())
            )
        )
        assertThrows(IOException::class.java) {
            TyAssetStore.extractMember(
                duplicate,
                temp.newFile("out-1"),
                TyAssetStore.MEMBER_NAME,
                128
            )
        }

        val unexpected = temp.newFile("ty-unexpected.tar.gz")
        writeArchive(
            unexpected,
            listOf(
                Entry(TyAssetStore.MEMBER_NAME, bytes = "a".toByteArray()),
                Entry("extra", bytes = "b".toByteArray())
            )
        )
        assertThrows(IOException::class.java) {
            TyAssetStore.extractMember(
                unexpected,
                temp.newFile("out-2"),
                TyAssetStore.MEMBER_NAME,
                128
            )
        }
    }

    @Test
    fun `rejects decompressed size above limit`() {
        val archive = temp.newFile("ty-oversize.tar.gz")
        writeArchive(archive, listOf(Entry(TyAssetStore.MEMBER_NAME, bytes = ByteArray(129))))
        val destination = temp.newFile("ty")

        assertThrows(IOException::class.java) {
            TyAssetStore.extractMember(archive, destination, TyAssetStore.MEMBER_NAME, 128)
        }
    }

    @Test
    fun `installs the verified upstream ty asset`() {
        val asset = listOf(
            File("src/_armAssets/lsp/${TyAssetStore.ASSET_PATH.substringAfterLast('/')}"),
            File("app/src/_armAssets/lsp/${TyAssetStore.ASSET_PATH.substringAfterLast('/')}")
        ).firstOrNull { it.isFile }
        assumeTrue("ty asset not present in this test working directory", asset != null)
        val dir = temp.newFolder("installed-ty")

        val installed = asset!!.inputStream().use { TyAssetStore.install(it, dir) }

        assertEquals(TyAssetStore.BINARY_BYTES, installed.length())
        assertEquals(TyAssetStore.BINARY_SHA256, TyAssetStore.sha256(installed))
        assertTrue(installed.canRead())
        assertTrue(installed.canExecute())
    }

    @Test
    fun `failed install leaves an existing target untouched`() {
        val dir = temp.newFolder("lsp")
        val target = File(dir, TyAssetStore.FILE_NAME).apply { writeText("old-command") }

        assertThrows(IOException::class.java) {
            TyAssetStore.install(ByteArrayInputStream("not-a-gzip".toByteArray()), dir)
        }

        assertEquals("old-command", target.readText())
    }

    @Test
    fun `reads elf machine and arm abi`() {
        val arm = temp.newFile("arm.elf").apply {
            writeBytes(elfHeader(machine = 183))
        }
        val x64 = temp.newFile("x64.elf").apply {
            writeBytes(elfHeader(machine = 62))
        }
        val elf32 = temp.newFile("arm32.elf").apply {
            writeBytes(elfHeader(machine = 40, elfClass = 1))
        }

        assertEquals(183, readElfMachine(arm) ?: -1)
        assertEquals(62, readElfMachine(x64) ?: -1)
        assertNull(readElfMachine(elf32))
        assertTrue(hasArm64Abi(arrayOf("x86_64", "arm64-v8a")))
        assertTrue(!hasArm64Abi(arrayOf("x86_64", "x86")))
    }

    @Test
    fun `builtin spec pins command and settings`() {
        val spec = buildBuiltinTySpec()

        assertEquals("builtin:ty", spec.id)
        assertEquals("ty", spec.name)
        assertEquals("python", spec.languageId)
        assertEquals(setOf("py", "pyw", "pyi"), spec.extensions)
        assertEquals(listOf("/root/.aicode-lsp/ty", "server"), spec.command)
        assertNotNull(spec.initializationOptions)
        val init = spec.initializationOptions!!
        assertEquals("true", init["untrustedWorkspace"].toString())
        assertEquals("openFilesOnly", init["diagnosticMode"].toString().trim('"'))
        val ty = spec.settings["ty"]!!.let { it as kotlinx.serialization.json.JsonObject }
        assertEquals("openFilesOnly", ty["diagnosticMode"].toString().trim('"'))
        val completions = ty["completions"] as kotlinx.serialization.json.JsonObject
        assertEquals("false", completions["autoImport"].toString())
    }

    private fun elfHeader(machine: Int, elfClass: Int = 2): ByteArray {
        val header = ByteArray(20)
        header[0] = 0x7f
        header[1] = 'E'.code.toByte()
        header[2] = 'L'.code.toByte()
        header[3] = 'F'.code.toByte()
        header[4] = elfClass.toByte()
        header[5] = 1
        header[18] = (machine and 0xff).toByte()
        header[19] = ((machine ushr 8) and 0xff).toByte()
        return header
    }

    private fun writeArchive(archive: File, entries: List<Entry>) {
        GZIPOutputStream(FileOutputStream(archive)).use { gzip ->
            TarArchiveOutputStream(gzip).use { tar ->
                for (entry in entries) {
                    val tarEntry = if (entry.linkName != null) {
                        TarArchiveEntry(entry.name, TarConstants.LF_SYMLINK)
                    } else {
                        TarArchiveEntry(entry.name)
                    }
                    if (entry.directory) {
                        tarEntry.size = 0L
                    } else if (entry.bytes != null) {
                        tarEntry.size = entry.bytes.size.toLong()
                    }
                    entry.linkName?.let { tarEntry.linkName = it }
                    tar.putArchiveEntry(tarEntry)
                    if (entry.bytes != null && !entry.directory) tar.write(entry.bytes)
                    tar.closeArchiveEntry()
                }
            }
        }
    }

    private data class Entry(
        val name: String,
        val bytes: ByteArray? = null,
        val directory: Boolean = false,
        val linkName: String? = null
    )
}