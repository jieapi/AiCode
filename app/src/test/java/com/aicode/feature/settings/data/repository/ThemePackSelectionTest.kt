package com.aicode.feature.settings.data.repository

import androidx.datastore.preferences.core.mutablePreferencesOf
import com.aicode.core.theme.AppThemePreset
import com.aicode.core.theme.PreparedThemePack
import com.aicode.core.theme.ThemePackApp
import com.aicode.core.theme.ThemePackBackground
import com.aicode.core.theme.ThemePackEditor
import com.aicode.core.theme.ThemePackEditorColors
import com.aicode.core.theme.ThemePackIcon
import com.aicode.core.theme.ThemePackSeed
import com.aicode.core.theme.ThemePackSlot
import com.aicode.core.theme.ThemePackSpec
import com.aicode.core.theme.ThemePackTerminal
import com.aicode.feature.settings.domain.model.AppThemeMode
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemePackSelectionTest {
    private val a = pack("demo.first", "first")
    private val b = pack("demo.second", "second")

    @Test
    fun sameNamedPacksCanBeMixedAndOnlyReplaceSelectedSlots() {
        val selection = ThemePackSelection()
            .applying(a, setOf(ThemePackSlot.ICONS, ThemePackSlot.TERMINAL))
            .applying(b, setOf(ThemePackSlot.TERMINAL, ThemePackSlot.BACKGROUND))

        assertEquals("demo.first:same", selection.packs.getValue(ThemePackSlot.ICONS).key)
        assertEquals("demo.second:same", selection.packs.getValue(ThemePackSlot.TERMINAL).key)
        assertEquals("demo.second:same", selection.packs.getValue(ThemePackSlot.BACKGROUND).key)
        assertNull(selection.packs.getValue(ThemePackSlot.TERMINAL).spec.background)
        assertEquals(selection, Json.decodeFromString<ThemePackSelection>(Json.encodeToString(selection)))
    }

    @Test
    fun builtInAppPaletteAndPackIconsCanBeSelectedIndependently() {
        val appOnly = ThemePackSelection().applying(a, setOf(ThemePackSlot.APP))
        assertNull(appOnly.packs[ThemePackSlot.ICONS])

        val builtInAppWithPackIcons = appOnly.applying(a, setOf(ThemePackSlot.ICONS)).reset(ThemePackSlot.APP)
        assertNull(builtInAppWithPackIcons.packs[ThemePackSlot.APP])
        assertEquals(a.spec.icons, builtInAppWithPackIcons.packs.getValue(ThemePackSlot.ICONS).spec.icons)
        assertTrue(builtInAppWithPackIcons.reset(ThemePackSlot.ICONS).packs.isEmpty())
    }

    @Test
    fun disablingOnePackLeavesOtherSelections() {
        val selection = ThemePackSelection()
            .applying(a, setOf(ThemePackSlot.ICONS, ThemePackSlot.BACKGROUND))
            .copy(backgroundOpacity = 0.1f)
            .applying(b, setOf(ThemePackSlot.TERMINAL))
            .reconcile(a.pluginId, emptyMap())

        assertEquals(setOf(ThemePackSlot.TERMINAL), selection.packs.keys)
        assertEquals(b.key, selection.packs.getValue(ThemePackSlot.TERMINAL).key)
        assertNull(selection.backgroundOpacity)
    }

    @Test
    fun wholeSelectionOfPartialPackPreservesUnprovidedSourcesAndBackgroundOpacity() {
        val partial = b.copy(spec = b.spec.copy(app = null, terminal = null, editor = null, background = null))
        val allSlots = ThemePackSlot.entries.toSet()
        val selection = ThemePackSelection().applying(a, allSlots).copy(backgroundOpacity = 0.1f)
            .applying(partial, allSlots)
        assertEquals(b.key, selection.packs.getValue(ThemePackSlot.ICONS).key)
        assertTrue((allSlots - ThemePackSlot.ICONS).all { selection.packs[it]?.key == a.key })
        assertEquals(0.1f, requireNotNull(selection.backgroundOpacity), 0f)
        assertNull(selection.applying(b, setOf(ThemePackSlot.BACKGROUND)).backgroundOpacity)
    }

    @Test
    fun wholePackSummaryRequiresTheSameEffectivePackInAllFiveSlots() {
        val selection = ThemePackSelection().applying(a, ThemePackSlot.entries.toSet())
        val appearance = AppearanceConfiguration.Default.copy(
            selection = selection,
            backgroundPath = "background.png",
            backgroundAlpha = a.spec.background!!.opacity
        )
        assertEquals(a.key, appearance.wholeThemePack(dynamicColorActive = false)?.key)
        assertNull(appearance.wholeThemePack(dynamicColorActive = true))
        assertNull(appearance.copy(backgroundAlpha = 0.1f).wholeThemePack(dynamicColorActive = false))
        assertNull(appearance.copy(backgroundPath = null).wholeThemePack(dynamicColorActive = false))
        val mixed = appearance.copy(selection = selection.applying(b, setOf(ThemePackSlot.TERMINAL)))
        assertNull(mixed.wholeThemePack(dynamicColorActive = false))
        assertNull(appearance.copy(selection = selection.reset(ThemePackSlot.ICONS)).wholeThemePack(dynamicColorActive = false))
    }

    @Test
    fun defaultSummaryAllowsInactiveSavedBackgroundButNotCustomSources() {
        val defaults = AppearanceConfiguration.Default.copy(personalBackgroundPath = "my-photo.png")
        assertTrue(defaults.usesDefaultSources(dynamicColorActive = false))
        assertFalse(defaults.usesDefaultSources(dynamicColorActive = true))
        assertFalse(defaults.copy(presetId = AppThemePreset.COFFEE.id).usesDefaultSources(dynamicColorActive = false))
        assertFalse(defaults.copy(terminalThemeId = "dracula").usesDefaultSources(dynamicColorActive = false))
        assertFalse(defaults.copy(backgroundPath = "my-photo.png").usesDefaultSources(dynamicColorActive = false))
    }

    @Test
    fun resetKeepsTheModeAndPhotoButClearsThemeSelectionsAndOverrides() {
        val selected = ThemePackSelection().applying(a, ThemePackSlot.entries.toSet())
        val prefs = mutablePreferencesOf(
            THEME_PACK_SELECTION_KEY to Json.encodeToString(selected),
            THEME_MODE_KEY to AppThemeMode.DARK.name,
            THEME_PRESET_KEY to AppThemePreset.COFFEE.id,
            DYNAMIC_COLOR_KEY to true,
            TERMINAL_THEME_KEY to "dracula",
            BACKGROUND_ALPHA_KEY to 0.1f,
            BACKGROUND_IMAGE_KEY to "my-photo.png"
        )
        prefs.resetAppearanceSourcePreferences()
        assertEquals(AppThemeMode.DARK, prefs.appThemeMode())
        assertEquals("my-photo.png", prefs[BACKGROUND_IMAGE_KEY])
        assertEquals(true, prefs[PERSONAL_BACKGROUND_HIDDEN_KEY])
        assertNull(prefs[THEME_PACK_SELECTION_KEY])
        assertNull(prefs[THEME_PRESET_KEY])
        assertNull(prefs[DYNAMIC_COLOR_KEY])
        assertNull(prefs[TERMINAL_THEME_KEY])
        assertNull(prefs[BACKGROUND_ALPHA_KEY])
    }

    @Test
    fun removedPersonalIconsDoNotDiscardSavedPackSelections() {
        val selection = ThemePackSelection().applying(a, setOf(ThemePackSlot.ICONS))
        val serialized = Json.encodeToString(selection).replaceFirst(
            "{", """{"icons":{"chat.menu":{"lightColor":"#CC5500"}},"""
        )
        assertEquals(selection, Json.decodeFromString<ThemePackSelection>(serialized))
    }

    @Test
    fun updatingSelectedPackKeepsOnlySlotsStillProvidedAndNoOthersActivate() {
        val replacement = a.copy(revision = "replacement", spec = a.spec.copy(background = null))
        val selection = ThemePackSelection()
            .applying(a, setOf(ThemePackSlot.ICONS, ThemePackSlot.BACKGROUND))
            .copy(backgroundOpacity = 0.1f)
            .reconcile(a.pluginId, mapOf(a.themeId to replacement))

        assertEquals(setOf(ThemePackSlot.ICONS), selection.packs.keys)
        assertEquals(replacement.revision, selection.packs.getValue(ThemePackSlot.ICONS).revision)
        assertNull(selection.backgroundOpacity)
    }

    @Test
    fun pendingUpdateRequiresMatchingCommittedRevision() {
        val pending = PendingThemeChange("update", a.pluginId, a.revision, "new", ThemePackSelection())
        assertFalse(pending.wasCommitted(enabled = true, currentRevision = a.revision))
        assertFalse(pending.wasCommitted(enabled = false, currentRevision = "new"))
        assertTrue(pending.wasCommitted(enabled = true, currentRevision = "new"))
    }

    @Test
    fun pendingRemovalRecognizesDisableUninstallAndReplacement() {
        val pending = PendingThemeChange("remove", a.pluginId, a.revision, null, ThemePackSelection())
        assertFalse(pending.wasCommitted(enabled = true, currentRevision = a.revision))
        assertTrue(pending.wasCommitted(enabled = false, currentRevision = a.revision))
        assertTrue(pending.wasCommitted(enabled = false, currentRevision = null))
        assertTrue(pending.wasCommitted(enabled = true, currentRevision = "replacement"))
    }

    private fun pack(id: String, revision: String) = PreparedThemePack(
        pluginId = id,
        themeId = "same",
        revision = revision,
        spec = ThemePackSpec(
            schemaVersion = 1,
            name = "Same name",
            app = ThemePackApp(seed("#FFFFFF"), seed("#222222")),
            icons = mapOf("chat.menu" to ThemePackIcon(file = "menu.png")),
            terminal = ThemePackTerminal("#000000", "#FFFFFF", "#FFFFFF", List(16) { "#FFFFFF" }),
            editor = ThemePackEditor(light = editorColors(), dark = editorColors("#111111")),
            background = ThemePackBackground("background.png")
        )
    )

    private fun editorColors(background: String = "#FFFFFF") = ThemePackEditorColors(
        background = background,
        foreground = if (background == "#FFFFFF") "#111111" else "#EEEEEE",
        comment = "#666666",
        string = "#008000",
        keyword = "#0000FF",
        number = "#A31515",
        function = "#795E26",
        type = "#267F99",
        variable = "#001080",
        constant = "#0070C1",
        operator = "#000000"
    )

    private fun seed(color: String) = ThemePackSeed(color, color, color, color, color, color, color, color, color, color)
}
