package com.aicode.core.theme

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ThemePackAssetReaderTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun acceptsAnIconOnlyTheme() {
        val root = temporary.newFolder()
        val spec = read(root, """"icons":{"chat.menu":{"lightColor":"#010203"}}""")
        assertEquals("Example", spec.name)
        assertTrue(spec.supplies(ThemePackSlot.ICONS))
        assertFalse(spec.supplies(ThemePackSlot.APP))
    }

    @Test
    fun rejectsUnknownFieldsAndEmptyOrInvalidColors() {
        val root = temporary.newFolder()
        val invalid = listOf(
            """"runtime":"run.js"""",
            """"iconColors":{}""",
            """"icons":{"bad/key":{"lightColor":"#010203"}}""",
            """"icons":{"chat.menu":{"lightColor":"#12010203"}}""",
            """"icons":{"chat.menu":{}}"""
        )
        invalid.forEach { entry -> assertThrows(IOException::class.java) { read(root, entry) } }
    }

    @Test
    fun rejectsUnsafeOrOutOfTreeImageReferences() {
        val root = temporary.newFolder()
        val outside = temporary.newFile("outside.png").apply { writeBytes(byteArrayOf(1)) }
        Files.createSymbolicLink(File(root, "link.png").toPath(), outside.toPath())
        for (path in listOf("../outside.png", "/outside.png", "https://example.invalid/p.png", "link.png")) {
            assertThrows(IOException::class.java) {
                read(root, """"icons":{"chat.menu":{"file":"$path"}}""")
            }
        }
    }

    @Test
    fun requiresSixteenAnsiColorsAndLimitsWallpaperOpacity() {
        val root = temporary.newFolder()
        File(root, "background.png").writeBytes(byteArrayOf(1))
        assertThrows(IOException::class.java) { read(root, """"background":{"file":"background.png","opacity":0.21}""") }
        assertThrows(IOException::class.java) {
            read(root, """"terminal":{"background":"#000000","foreground":"#FFFFFF","cursor":"#FFFFFF","ansi":[]}""")
        }
    }

    private fun read(root: File, body: String): ThemePackSpec {
        File(root, "theme.json").writeText("""{"schemaVersion":1,"name":"Example",$body}""")
        return ThemePackAssetReader.read(root, "theme.json")
    }
}
