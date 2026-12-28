package com.aicode.feature.settings.data.repository

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.aicode.core.theme.AppThemePreset
import com.aicode.core.theme.PreparedThemePack
import com.aicode.core.theme.STARTUP_THEME_ICON_KEYS
import com.aicode.core.theme.ThemeFileIconEntry
import com.aicode.core.theme.ThemeIconEntry
import com.aicode.core.theme.ThemeIconRole
import com.aicode.core.theme.ThemeIconSet
import com.aicode.core.theme.ThemePackAssetReader
import com.aicode.core.theme.ThemePackIcon
import com.aicode.core.theme.ThemePackSlot
import com.aicode.core.theme.ThemeProviderIconEntry
import com.aicode.core.theme.ThemePackSpec
import com.aicode.core.theme.THEME_ICON_KEYS
import com.aicode.core.theme.isDynamicColorSupported
import com.aicode.core.theme.themePackColor
import com.aicode.core.ui.WindowWidthClass
import com.aicode.core.ui.windowWidthClassOf
import com.aicode.core.util.FileLogger
import com.aicode.feature.plugin.data.PluginRegistryStore
import com.aicode.feature.settings.domain.model.AppThemeMode
import com.aicode.feature.terminal.domain.model.TerminalThemePreset
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonIgnoreUnknownKeys

@OptIn(ExperimentalSerializationApi::class)
@JsonIgnoreUnknownKeys
@Serializable
internal data class ThemePackSelection(
    val packs: Map<ThemePackSlot, PreparedThemePack> = emptyMap(),
    val backgroundOpacity: Float? = null
) {
    fun applying(pack: PreparedThemePack, slots: Set<ThemePackSlot>): ThemePackSelection {
        val supplied = slots.filter(pack.spec::supplies)
        return copy(
            packs = packs + supplied.associateWith { pack.copy(spec = pack.spec.forSlot(it)) },
            backgroundOpacity = backgroundOpacity.takeUnless { ThemePackSlot.BACKGROUND in supplied }
        )
    }

    fun reconcile(pluginId: String, available: Map<String, PreparedThemePack>): ThemePackSelection = copy(
        packs = packs.mapNotNull { (slot, old) ->
            if (old.pluginId != pluginId) slot to old
            else available[old.themeId]?.takeIf { it.spec.supplies(slot) }?.let { slot to it.copy(spec = it.spec.forSlot(slot)) }
        }.toMap(),
        backgroundOpacity = backgroundOpacity.takeIf {
            val old = packs[ThemePackSlot.BACKGROUND]
            old == null || old.pluginId != pluginId || available[old.themeId]?.spec?.background != null
        }
    )

    fun reset(slot: ThemePackSlot): ThemePackSelection = copy(
        packs = packs - slot,
        backgroundOpacity = if (slot == ThemePackSlot.BACKGROUND) null else backgroundOpacity
    )
}

@Serializable
internal data class PendingThemeChange(
    val id: String,
    val pluginId: String,
    val previousRevision: String,
    val nextRevision: String?,
    val selection: ThemePackSelection
) {
    fun wasCommitted(enabled: Boolean, currentRevision: String?): Boolean = if (nextRevision == null) {
        !enabled || currentRevision != previousRevision
    } else {
        enabled && currentRevision == nextRevision
    }
}

internal data class AppearanceConfiguration(
    val mode: AppThemeMode,
    val presetId: String?,
    val dynamicColor: Boolean,
    val selection: ThemePackSelection,
    val backgroundPath: String?,
    val backgroundAlpha: Float,
    val startupBackgroundPath: String?,
    val terminalThemeId: String? = null,
    val personalBackgroundPath: String? = null
) {
    fun wholeThemePack(dynamicColorActive: Boolean): PreparedThemePack? {
        val appPack = selection.packs[ThemePackSlot.APP] ?: return null
        if (dynamicColorActive || backgroundPath == null) return null
        if (ThemePackSlot.entries.any { slot ->
            val pack = selection.packs[slot]
            pack == null || pack.key != appPack.key || pack.revision != appPack.revision
        }) return null
        val opacity = selection.packs[ThemePackSlot.BACKGROUND]?.spec?.background?.opacity
        return appPack.takeIf { backgroundAlpha == opacity }
    }

    fun usesDefaultSources(dynamicColorActive: Boolean): Boolean =
        selection.packs.isEmpty() && !dynamicColorActive &&
            AppThemePreset.findById(presetId).id == AppThemePreset.DEFAULT.id &&
            TerminalThemePreset.findById(terminalThemeId ?: TerminalThemePreset.FOLLOW_APP.id).id == TerminalThemePreset.FOLLOW_APP.id &&
            backgroundPath == null

    companion object {
        val Default = AppearanceConfiguration(
            AppThemeMode.AUTO, null, false, ThemePackSelection(), null,
            BackgroundSettingsRepository.DEFAULT_ALPHA, null
        )
    }
}

@Singleton
class ThemePackRepository @Inject constructor(@param:ApplicationContext private val context: Context) {
    private val root = File(context.filesDir, "appearance-packs")
    private val registryFile = File(context.filesDir, "plugin-registry.json")
    private val mutex = Mutex()
    private var recovered = false
    private val resolvedJournal = MutableStateFlow<Pair<String, ThemePackSelection>?>(null)

    private companion object {
        val PENDING = stringPreferencesKey("theme_pack_pending")
        const val DETAIL_FILE = "pack.json"
        const val BACKGROUND_FILE = "background.png"
        const val STARTUP_BACKGROUND_FILE = "background-preview.png"
        const val TAG = "ThemePackRepository"
        const val MAX_STARTUP_BACKGROUND_EDGE = 480
        val WIDE_STARTUP_ICON_KEYS = setOf("navigation.browser", "navigation.settings", "drawer.search")
        val PLUGIN_ID = Regex("^[a-z][a-z0-9-]{0,31}\\.[a-z][a-z0-9-]{0,31}$")
        val THEME_ID = Regex("^[A-Za-z][A-Za-z0-9_-]{0,63}$")
        val REVISION = Regex("^[a-f0-9-]{36}$")
    }

    internal val preferences = flow {
        mutex.withLock { recoverLocked() }
        emitAll(combine(context.themeDataStore.data, resolvedJournal) { prefs, resolved ->
            if (resolved != null && prefs[PENDING] == resolved.first) {
                prefs.toMutablePreferences().also { writeSelection(it, resolved.second) }
            } else prefs
        })
    }.flowOn(Dispatchers.IO)

    internal val appearanceFlow = preferences.map(::configuration)
        .distinctUntilChanged()
        .flowOn(Dispatchers.IO)

    private fun configuration(prefs: Preferences): AppearanceConfiguration {
        val selected = readSelection(prefs).let { stored ->
            stored.copy(packs = stored.packs.filterValues {
                packDir(it.pluginId, it.revision, it.themeId)?.resolve(DETAIL_FILE)?.isFile == true
            })
        }
        val background = selected.packs[ThemePackSlot.BACKGROUND]
        val packagedImage = background?.let { asset(it, it.spec.background?.file) }
        val activeSelection = if (background != null && packagedImage == null) {
            selected.reset(ThemePackSlot.BACKGROUND)
        } else selected
        val personalImage = prefs[BACKGROUND_IMAGE_KEY]
        val activePersonalImage = personalImage.takeUnless { prefs[PERSONAL_BACKGROUND_HIDDEN_KEY] == true }
        val personalAlpha = (prefs[BACKGROUND_ALPHA_KEY] ?: BackgroundSettingsRepository.DEFAULT_ALPHA)
            .coerceIn(BackgroundSettingsRepository.MIN_ALPHA, BackgroundSettingsRepository.MAX_ALPHA)
        return AppearanceConfiguration(
            mode = prefs.appThemeMode(),
            presetId = prefs[THEME_PRESET_KEY],
            dynamicColor = prefs[DYNAMIC_COLOR_KEY] == true,
            selection = activeSelection,
            backgroundPath = packagedImage?.absolutePath ?: activePersonalImage,
            backgroundAlpha = if (packagedImage != null) {
                selected.backgroundOpacity ?: background?.spec?.background?.opacity ?: personalAlpha
            } else personalAlpha,
            startupBackgroundPath = if (packagedImage != null) background?.let { asset(it, STARTUP_BACKGROUND_FILE)?.absolutePath } else null,
            terminalThemeId = prefs[TERMINAL_THEME_KEY],
            personalBackgroundPath = personalImage
        )
    }

    internal fun terminalPack(prefs: Preferences): PreparedThemePack? = readSelection(prefs).packs[ThemePackSlot.TERMINAL]
        ?.takeIf { packDir(it.pluginId, it.revision, it.themeId)?.resolve(DETAIL_FILE)?.isFile == true }

    internal fun editorPack(prefs: Preferences): PreparedThemePack? = readSelection(prefs).packs[ThemePackSlot.EDITOR]
        ?.takeIf { packDir(it.pluginId, it.revision, it.themeId)?.resolve(DETAIL_FILE)?.isFile == true }

    internal fun startupIconSet(selection: ThemePackSelection, dark: Boolean, widthDp: Int): ThemeIconSet {
        val keys = if (windowWidthClassOf(widthDp) == WindowWidthClass.EXPANDED) {
            STARTUP_THEME_ICON_KEYS + WIDE_STARTUP_ICON_KEYS
        } else STARTUP_THEME_ICON_KEYS
        return iconSet(selection, dark, keys)
    }

    private fun iconSet(selection: ThemePackSelection, dark: Boolean, preload: Set<String>): ThemeIconSet {
        val pack = selection.packs[ThemePackSlot.ICONS]
        val entries = pack?.spec?.icons.orEmpty()
        val glyphs = pack?.spec?.glyphs.orEmpty()
        val providerIcons = pack?.spec?.providerIcons.orEmpty().mapNotNull { icon ->
            val file = pack?.let { asset(it, icon.file, checkExists = false) } ?: return@mapNotNull null
            ThemeProviderIconEntry(icon.keywords, ThemeIconEntry(file = file))
        }
        val fileIcons = pack?.spec?.fileIcons.orEmpty().mapNotNull { icon ->
            val file = pack?.let { asset(it, icon.file, checkExists = false) } ?: return@mapNotNull null
            ThemeFileIconEntry(
                entry = ThemeIconEntry(file = file),
                extensions = icon.extensions.toSet(),
                names = icon.names.toSet(),
                directory = icon.directory
            )
        }
        val colors = pack?.spec?.iconColors?.let { if (dark) it.dark else it.light }
        fun entryOf(icon: ThemePackIcon, preloadBitmap: Boolean): ThemeIconEntry {
            val file = pack?.let { asset(it, icon.file, checkExists = false) }
            val tint = if (dark) icon.darkColor else icon.lightColor
            val bitmap = if (preloadBitmap) decode(file) else null
            return ThemeIconEntry(bitmap = bitmap, file = file, tint = tint?.let(::themePackColor))
        }
        return ThemeIconSet(
            entries = entries.filterKeys { it in THEME_ICON_KEYS }.mapValues { (key, icon) ->
                entryOf(icon, preloadBitmap = key in preload)
            },
            glyphs = glyphs.mapValues { (_, icon) -> entryOf(icon, preloadBitmap = false) },
            providerIcons = providerIcons,
            fileIcons = fileIcons,
            colors = mapOf(
                ThemeIconRole.NORMAL to colors?.normal,
                ThemeIconRole.MUTED to colors?.muted,
                ThemeIconRole.SELECTED to colors?.selected
            ).mapNotNull { (key, value) -> value?.let { key to themePackColor(it) } }.toMap()
        )
    }

    internal fun startupBackground(config: AppearanceConfiguration): ImageBitmap? =
        if (config.backgroundAlpha > 0f) decode(config.startupBackgroundPath?.let(::File)) else null

    fun prepare(pluginId: String, revision: String, root: File, packs: Map<String, ThemePackSpec>): Map<String, PreparedThemePack> {
        if (packs.isEmpty()) return emptyMap()
        val generation = generationDir(pluginId, revision) ?: throw IOException("Invalid theme revision")
        try {
            return packs.mapValues { (themeId, spec) ->
                val dir = packDir(pluginId, revision, themeId) ?: throw IOException("Invalid theme ID")
                if (!dir.mkdirs()) throw IOException("Unable to prepare theme assets")
                val normalized = spec.copy(
                    icons = spec.icons.entries.withIndex().associate { (index, entry) ->
                        val name = entry.value.file?.let { path ->
                            "icon-$index.png".also { target ->
                                val source = ThemePackAssetReader.iconAsset(root, path)
                                val bitmap = readImage(source, icon = true)
                                try { writeImage(bitmap, File(dir, target), 96) } finally { bitmap.recycle() }
                            }
                        }
                        entry.key to entry.value.copy(file = name)
                    },
                    glyphs = spec.glyphs.entries.withIndex().associate { (index, entry) ->
                        val name = entry.value.file?.let { path ->
                            "glyph-$index.png".also { target ->
                                val source = ThemePackAssetReader.iconAsset(root, path)
                                val bitmap = readImage(source, icon = true)
                                try { writeImage(bitmap, File(dir, target), 96) } finally { bitmap.recycle() }
                            }
                        }
                        entry.key to entry.value.copy(file = name)
                    },
                    providerIcons = spec.providerIcons.mapIndexed { index, icon ->
                        val name = "provider-$index.png".also { target ->
                            val source = ThemePackAssetReader.iconAsset(root, icon.file)
                            val bitmap = readImage(source, icon = true)
                            try { writeImage(bitmap, File(dir, target), 96) } finally { bitmap.recycle() }
                        }
                        icon.copy(file = name)
                    },
                    fileIcons = spec.fileIcons.mapIndexed { index, icon ->
                        val name = "file-$index.png".also { target ->
                            val source = ThemePackAssetReader.iconAsset(root, icon.file)
                            val bitmap = readImage(source, icon = true)
                            try { writeImage(bitmap, File(dir, target), 96) } finally { bitmap.recycle() }
                        }
                        icon.copy(file = name)
                    },
                    background = spec.background?.let { background ->
                        val bitmap = readImage(ThemePackAssetReader.backgroundAsset(root, background.file), icon = false)
                        try {
                            writeImage(bitmap, File(dir, BACKGROUND_FILE), 1440)
                            writeImage(bitmap, File(dir, STARTUP_BACKGROUND_FILE), MAX_STARTUP_BACKGROUND_EDGE)
                        } finally { bitmap.recycle() }
                        background.copy(file = BACKGROUND_FILE)
                    }
                )
                val prepared = PreparedThemePack(pluginId, themeId, revision, normalized)
                File(dir, DETAIL_FILE).writeText(Json.encodeToString(prepared))
                prepared
            }
        } catch (e: Exception) {
            generation.deleteRecursively()
            throw if (e is IOException) e else IOException("Unable to prepare theme assets", e)
        }
    }

    fun loadPrepared(pluginId: String, revision: String, themeId: String): PreparedThemePack? {
        val file = packDir(pluginId, revision, themeId)?.resolve(DETAIL_FILE) ?: return null
        return runCatching { Json.decodeFromString<PreparedThemePack>(file.readText()) }.getOrNull()
            ?.takeIf { it.pluginId == pluginId && it.revision == revision && it.themeId == themeId }
    }

    fun prunePrepared(pluginId: String, keepRevision: String?) {
        if (!PLUGIN_ID.matches(pluginId)) return
        runCatching {
            val dir = File(root, pluginId)
            if (keepRevision == null) dir.deleteRecursively()
            else dir.listFiles().orEmpty().filter { REVISION.matches(it.name) && it.name != keepRevision }.forEach { it.deleteRecursively() }
        }
    }

    fun pruneStalePrepared(installed: Map<String, String>) {
        root.listFiles().orEmpty().filter { PLUGIN_ID.matches(it.name) }.forEach {
            prunePrepared(it.name, installed[it.name])
        }
    }

    suspend fun <T> commitPluginChange(pluginId: String, available: Map<String, PreparedThemePack>, commit: () -> T): T =
        withContext(NonCancellable + Dispatchers.IO) {
            mutex.withLock {
                requireRecoveredLocked()
                val previous = readSelection(context.themeDataStore.data.first())
                val next = previous.reconcile(pluginId, available)
                if (next == previous) return@withLock commit()
                val previousRevision = previous.packs.values.first { it.pluginId == pluginId }.revision
                val pending = PendingThemeChange(
                    UUID.randomUUID().toString(), pluginId, previousRevision, available.values.firstOrNull()?.revision, next
                )
                val encoded = Json.encodeToString(pending)
                context.themeDataStore.edit { it[PENDING] = encoded }
                val result = try {
                    commit()
                } catch (e: Exception) {
                    finishChange(encoded, previous)
                    throw e
                }
                finishChange(encoded, next)
                result
            }
        }

    private suspend fun finishChange(encoded: String, selection: ThemePackSelection) {
        // 插件记录已决定使用哪一代资源，界面不应等第二次写盘才切换。
        resolvedJournal.value = encoded to selection
        recovered = try {
            context.themeDataStore.edit {
                writeSelection(it, selection)
                it.remove(PENDING)
            }
            true
        } catch (e: IOException) {
            FileLogger.w(TAG, "Appearance transaction will be recovered", e)
            false
        }
    }

    private suspend fun recoverLocked() {
        if (recovered) return
        val prefs = context.themeDataStore.data.first()
        val encoded = prefs[PENDING]
        if (encoded != null) {
            val resolved = resolvedJournal.value?.takeIf { it.first == encoded }?.second
            val pending = decodeValue<PendingThemeChange>(encoded)
            val selection = if (resolved != null) resolved else if (pending != null) {
                val store = PluginRegistryStore(registryFile)
                val record = store.load().firstOrNull { it.id == pending.pluginId }
                when {
                    store.loadFailed || record == null -> readSelection(prefs).reconcile(pending.pluginId, emptyMap())
                    pending.wasCommitted(record.enabled, record.installRevision) -> pending.selection
                    else -> readSelection(prefs)
                }
            } else readSelection(prefs)
            finishChange(encoded, selection)
        } else recovered = true
    }

    private suspend fun requireRecoveredLocked() {
        recoverLocked()
        if (!recovered) throw IOException("Pending appearance transaction could not be saved")
    }

    suspend fun apply(pack: PreparedThemePack, slots: Set<ThemePackSlot>) {
        editAppearance { prefs ->
            writeSelection(prefs, readSelection(prefs).applying(pack, slots))
            if (ThemePackSlot.APP in slots && pack.spec.supplies(ThemePackSlot.APP) && isDynamicColorSupported) {
                prefs.remove(DYNAMIC_COLOR_KEY)
            }
        }
    }

    internal suspend fun useBuiltInIcons() {
        editAppearance { resetSelection(it, ThemePackSlot.ICONS) }
    }

    internal suspend fun useBuiltInEditorTheme() {
        editAppearance { resetSelection(it, ThemePackSlot.EDITOR) }
    }

    internal suspend fun selectBackground(usePersonal: Boolean) {
        editAppearance { prefs ->
            resetSelection(prefs, ThemePackSlot.BACKGROUND)
            if (usePersonal) prefs.remove(PERSONAL_BACKGROUND_HIDDEN_KEY)
            else prefs[PERSONAL_BACKGROUND_HIDDEN_KEY] = true
        }
    }

    internal suspend fun resetSources() {
        editAppearance { it.resetAppearanceSourcePreferences() }
    }

    internal fun resetSelection(prefs: MutablePreferences, slot: ThemePackSlot) {
        writeSelection(prefs, readSelection(prefs).reset(slot))
    }

    internal suspend fun editAppearance(update: (MutablePreferences) -> Unit) = mutex.withLock {
        requireRecoveredLocked()
        context.themeDataStore.edit(update)
    }

    internal fun setBackgroundOpacity(prefs: MutablePreferences, alpha: Float) {
        val selection = readSelection(prefs)
        if (selection.packs[ThemePackSlot.BACKGROUND] != null) {
            writeSelection(prefs, selection.copy(backgroundOpacity = alpha))
        } else prefs[BACKGROUND_ALPHA_KEY] = alpha
    }

    private fun readSelection(prefs: Preferences): ThemePackSelection =
        decodeValue<ThemePackSelection>(prefs[THEME_PACK_SELECTION_KEY]) ?: ThemePackSelection()

    private fun writeSelection(prefs: MutablePreferences, selection: ThemePackSelection) {
        if (selection == ThemePackSelection()) prefs.remove(THEME_PACK_SELECTION_KEY)
        else prefs[THEME_PACK_SELECTION_KEY] = Json.encodeToString(selection)
    }

    private inline fun <reified T> decodeValue(value: String?): T? = try {
        value?.let { Json.decodeFromString<T>(it) }
    } catch (_: SerializationException) {
        null
    }

    private fun generationDir(pluginId: String, revision: String): File? =
        if (PLUGIN_ID.matches(pluginId) && REVISION.matches(revision)) File(root, "$pluginId/$revision") else null

    private fun packDir(pluginId: String, revision: String, themeId: String): File? =
        generationDir(pluginId, revision)?.takeIf { THEME_ID.matches(themeId) }?.resolve(themeId)

    private fun asset(pack: PreparedThemePack, name: String?, checkExists: Boolean = true): File? = name
        ?.takeIf { '/' !in it && '\\' !in it && it.endsWith(".png") }
        ?.let { packDir(pack.pluginId, pack.revision, pack.themeId)?.resolve(it) }
        ?.takeUnless { checkExists && !it.isFile }

    private fun decode(file: File?): ImageBitmap? = file?.let {
        runCatching { BitmapFactory.decodeFile(it.absolutePath)?.asImageBitmap() }.getOrNull()
    }

    private fun readImage(file: File, icon: Boolean): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        val maxEdge = if (icon) 256 else 8192
        val validType = bounds.outMimeType == "image/png" || bounds.outMimeType == "image/webp" ||
            (!icon && bounds.outMimeType == "image/jpeg")
        if (!validType || width !in 1..maxEdge || height !in 1..maxEdge || width.toLong() * height > 24_000_000L) {
            throw IOException("Invalid theme image: ${file.name}")
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = if (icon) 1 else sampleSize(width, height, 1440) }
        val bitmap = BitmapFactory.decodeFile(file.absolutePath, opts) ?: throw IOException("Unable to decode ${file.name}")
        if (icon && !bitmap.hasAlpha()) {
            bitmap.recycle()
            throw IOException("Theme icons must support transparency: ${file.name}")
        }
        return bitmap
    }

    private fun writeImage(bitmap: Bitmap, target: File, maxEdge: Int) {
        val scale = maxEdge.toFloat() / maxOf(bitmap.width, bitmap.height)
        val scaled = if (scale >= 1f) bitmap else Bitmap.createScaledBitmap(
            bitmap, (bitmap.width * scale).toInt().coerceAtLeast(1), (bitmap.height * scale).toInt().coerceAtLeast(1), true
        )
        try {
            target.outputStream().use {
                if (!scaled.compress(Bitmap.CompressFormat.PNG, 100, it)) throw IOException("Unable to encode ${target.name}")
            }
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    }

    private fun sampleSize(width: Int, height: Int, edge: Int): Int {
        var size = 1
        while (maxOf(width, height) / size > edge * 2) size *= 2
        return size
    }
}
