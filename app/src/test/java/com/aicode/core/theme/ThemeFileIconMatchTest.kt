package com.aicode.core.theme

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ThemeFileIconMatchTest {
    private val folder = ThemeIconEntry(file = File("folder.png"))
    private val kotlin = ThemeIconEntry(file = File("kotlin.png"))
    private val docker = ThemeIconEntry(file = File("docker.png"))
    private val json = ThemeIconEntry(file = File("json.png"))

    private val icons = ThemeIconSet(
        fileIcons = listOf(
            ThemeFileIconEntry(entry = folder, directory = true),
            ThemeFileIconEntry(entry = json, extensions = setOf("json")),
            ThemeFileIconEntry(entry = kotlin, extensions = setOf("kt", "kts")),
            ThemeFileIconEntry(entry = docker, names = setOf("dockerfile"))
        )
    )

    @Test
    fun matchesDirectoryNameAndExtensionCaseInsensitively() {
        assertEquals(folder, icons.findFileIcon("src", isDirectory = true))
        assertEquals(kotlin, icons.findFileIcon("Main.KT", isDirectory = false))
        assertEquals(docker, icons.findFileIcon("Dockerfile", isDirectory = false))
        assertEquals(json, icons.findFileIcon("config.json", isDirectory = false))
        assertNull(icons.findFileIcon("README", isDirectory = false))
        assertNull(ThemeIconSet().findFileIcon("src", isDirectory = true))
    }

    @Test
    fun exactFileNameBeatsExtension() {
        val priority = ThemeIconSet(
            fileIcons = listOf(
                ThemeFileIconEntry(entry = json, extensions = setOf("json")),
                ThemeFileIconEntry(entry = kotlin, names = setOf("package.json"))
            )
        )
        assertEquals(kotlin, priority.findFileIcon("package.json", isDirectory = false))
    }
}
