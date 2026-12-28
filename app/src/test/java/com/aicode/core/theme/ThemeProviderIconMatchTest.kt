package com.aicode.core.theme

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ThemeProviderIconMatchTest {
    private val kimi = ThemeIconEntry(file = File("kimi.png"))
    private val deepseek = ThemeIconEntry(file = File("deepseek.png"))

    private val icons = ThemeIconSet(
        providerIcons = listOf(
            ThemeProviderIconEntry(listOf("kimi", "moonshot"), kimi),
            ThemeProviderIconEntry(listOf("deepseek", "深度求索"), deepseek)
        )
    )

    @Test
    fun matchesAnyKeywordCaseInsensitively() {
        assertEquals(kimi, icons.findProviderIcon(listOf("Kimi K2")))
        assertEquals(kimi, icons.findProviderIcon(listOf("Moonshot AI")))
        assertEquals(deepseek, icons.findProviderIcon(listOf("https://api.deepseek.com/v1")))
        assertEquals(deepseek, icons.findProviderIcon(listOf("深度求索")))
        assertNull(icons.findProviderIcon(listOf("other")))
        assertNull(ThemeIconSet().findProviderIcon(listOf("kimi")))
    }

    @Test
    fun earlierEntryWinsWhenMultipleMatch() {
        val overlap = ThemeIconSet(
            providerIcons = listOf(
                ThemeProviderIconEntry(listOf("kimi"), deepseek),
                ThemeProviderIconEntry(listOf("kimi", "moonshot"), kimi)
            )
        )
        assertEquals(deepseek, overlap.findProviderIcon(listOf("Kimi K2")))
    }
}
