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
    fun acceptsGlyphEntriesAndNormalizesKeys() {
        val root = temporary.newFolder()
        val spec = read(root, """"glyphs":{"Trash2":{"lightColor":"#010203"},"*":{"darkColor":"#040506"}}""")
        assertTrue(spec.supplies(ThemePackSlot.ICONS))
        assertEquals(setOf("trash-2", "*"), spec.glyphs.keys)
    }

    @Test
    fun rejectsInvalidOrDuplicateGlyphKeys() {
        val root = temporary.newFolder()
        val invalid = listOf(
            """"glyphs":{"bad/key":{"lightColor":"#010203"}}""",
            """"glyphs":{"not-an-icon":{"lightColor":"#010203"}}""",
            """"glyphs":{"trash-2":{}}""",
            """"glyphs":{"Trash2":{"lightColor":"#010203"},"trash-2":{"lightColor":"#030201"}}"""
        )
        invalid.forEach { entry -> assertThrows(IOException::class.java) { read(root, entry) } }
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
        assertThrows(IOException::class.java) { read(root, """"background":{"file":"background.png","opacity":0.21}""" ) }
        assertThrows(IOException::class.java) {
            read(root, """"terminal":{"background":"#000000","foreground":"#FFFFFF","cursor":"#FFFFFF","ansi":[]}""" )
        }
    }

    @Test
    fun validatesEditorPaletteAndBackgroundBrightness() {
        val root = temporary.newFolder()
        val spec = read(root, editorBody("#FFFFFF"))
        assertTrue(spec.supplies(ThemePackSlot.EDITOR))
        assertThrows(IOException::class.java) { read(root, editorBody("#000000")) }
    }

    private fun editorBody(background: String) = """"editor":{"light":{"background":"$background","foreground":"#111111","comment":"#666666","string":"#008000","keyword":"#0000FF","number":"#A31515","function":"#795E26","type":"#267F99","variable":"#001080","constant":"#0070C1","operator":"#000000"}}"""

    private fun read(root: File, body: String): ThemePackSpec {
        File(root, "theme.json").writeText("""{"schemaVersion":1,"name":"Example",$body}""")
        return ThemePackAssetReader.read(root, "theme.json")
    }
}