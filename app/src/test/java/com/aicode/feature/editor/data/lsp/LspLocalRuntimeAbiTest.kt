package com.aicode.feature.editor.data.lsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LspLocalRuntimeAbiTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `reads elf machine for arm64 and x86_64`() {
        val arm = temp.newFile("arm.elf").apply { writeBytes(elfHeader(machine = 183)) }
        val x64 = temp.newFile("x64.elf").apply { writeBytes(elfHeader(machine = 62)) }

        assertEquals(183, readElfMachine(arm) ?: -1)
        assertEquals(62, readElfMachine(x64) ?: -1)
    }

    @Test
    fun `rejects non elf32 and big endian headers`() {
        val elf32 = temp.newFile("arm32.elf").apply {
            writeBytes(elfHeader(machine = 40, elfClass = 1))
        }
        val bigEndian = temp.newFile("be.elf").apply {
            writeBytes(elfHeader(machine = 183, data = 2))
        }
        val text = temp.newFile("text.bin").apply { writeText("not an elf") }

        assertNull(readElfMachine(elf32))
        assertNull(readElfMachine(bigEndian))
        assertNull(readElfMachine(text))
    }

    @Test
    fun `matches host abi case insensitively`() {
        assertTrue(hasAbi(arrayOf("x86_64", "arm64-v8a"), "arm64-v8a", "aarch64"))
        assertTrue(hasAbi(arrayOf("ARM64-V8A"), "arm64-v8a"))
        assertTrue(hasAbi(arrayOf("x86_64"), "x86_64"))
        assertFalse(hasAbi(arrayOf("x86", "armeabi-v7a"), "arm64-v8a", "x86_64"))
    }

    private fun elfHeader(machine: Int, elfClass: Int = 2, data: Int = 1): ByteArray {
        val header = ByteArray(20)
        header[0] = 0x7f
        header[1] = 'E'.code.toByte()
        header[2] = 'L'.code.toByte()
        header[3] = 'F'.code.toByte()
        header[4] = elfClass.toByte()
        header[5] = data.toByte()
        header[18] = (machine and 0xff).toByte()
        header[19] = ((machine ushr 8) and 0xff).toByte()
        return header
    }
}
