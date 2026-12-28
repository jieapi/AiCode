package com.aicode.core.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.aicode.core.theme.ThemeIconEntry
import com.aicode.core.theme.ThemeIconSet
import com.aicode.core.theme.ThemePackAssetReader
import compose.icons.FeatherIcons
import compose.icons.feathericons.Search
import compose.icons.feathericons.Trash2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppIconResolutionTest {
    private val slot = ThemeIconEntry(tint = Color(0xFF111111))
    private val glyph = ThemeIconEntry(tint = Color(0xFF222222))
    private val fallback = ThemeIconEntry(tint = Color(0xFF333333))

    private val icons = ThemeIconSet(
        entries = mapOf("settings.general" to slot),
        glyphs = mapOf("search" to glyph, ThemePackAssetReader.GLYPH_FALLBACK_KEY to fallback)
    )

    @Test
    fun slotKeyOverridesGlyphAndFallback() {
        assertEquals(slot, selectThemeIconEntry(icons, "settings.general", "search"))
        assertEquals(glyph, selectThemeIconEntry(icons, "settings.other", "search"))
        assertEquals(fallback, selectThemeIconEntry(icons, "settings.other", "trash-2"))
        assertNull(selectThemeIconEntry(ThemeIconSet(), "settings.general", "search"))
    }

    @Test
    fun explicitTintWinsThenBitmapKeepsOriginalColors() {
        val caller = Color(0xFF444444)
        val role = Color(0xFF555555)
        assertEquals(slot.tint, resolveThemeIconTint(slot, hasBitmap = true, role, caller))
        assertEquals(Color.Unspecified, resolveThemeIconTint(ThemeIconEntry(), hasBitmap = true, role, caller))
        assertEquals(role, resolveThemeIconTint(ThemeIconEntry(), hasBitmap = false, role, caller))
        assertEquals(caller, resolveThemeIconTint(ThemeIconEntry(), hasBitmap = false, null, caller))
        assertEquals(caller, resolveThemeIconTint(null, hasBitmap = false, null, caller))
    }

    @Test
    fun featherVectorsResolveToNormalizedGlyphNames() {
        assertEquals("search", themeGlyphId(FeatherIcons.Search))
        assertEquals("trash-2", themeGlyphId(FeatherIcons.Trash2))
        val custom = ImageVector.Builder(
            name = "Search",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).build()
        assertNull(themeGlyphId(custom))
    }
}
