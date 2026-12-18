package com.aicode.feature.plugin.domain.manifest

import com.aicode.feature.plugin.domain.PluginErrorCode
import com.aicode.feature.plugin.domain.PluginOverlayRef
import com.aicode.feature.plugin.domain.PluginOverlaySnap
import com.aicode.feature.plugin.domain.PluginOverlaySurfaceRef
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

private val OVERLAY_KEYS = setOf("purpose", "surfaces")
private val OVERLAY_SURFACE_KEYS = setOf("id", "page", "width", "height", "draggable", "snap")
private const val MAX_OVERLAY_PURPOSE = 200
private const val MAX_OVERLAY_SURFACES = 3
private const val MIN_OVERLAY_EDGE = 48
private const val MAX_OVERLAY_WIDTH = 720
private const val MAX_OVERLAY_HEIGHT = 1200

internal class OverlayManifestParser(ctx: ManifestReaderContext) : ManifestSectionParser(ctx) {
    fun readOverlay(raw: JsonElement?, path: String): PluginOverlayRef? {
        if (raw == null) return null
        val obj = raw as? JsonObject ?: return null.also { invalid(path) }
        var ok = true
        val purpose = obj["purpose"]?.stringOrNull()?.trim()
        if (purpose.isNullOrEmpty() || purpose.length > MAX_OVERLAY_PURPOSE) {
            invalid("$path.purpose")
            ok = false
        }
        val surfaces = mutableListOf<PluginOverlaySurfaceRef>()
        val rawSurfaces = obj["surfaces"]
        if (rawSurfaces != null) {
            val array = rawSurfaces as? JsonArray
            if (array == null) {
                invalid("$path.surfaces")
                ok = false
            } else if (array.size > MAX_OVERLAY_SURFACES) {
                invalid("$path.surfaces")
                ok = false
            } else {
                val seen = mutableSetOf<String>()
                array.forEachIndexed { index, element ->
                    val itemPath = "$path.surfaces[$index]"
                    val item = element as? JsonObject
                    if (item == null) {
                        invalid(itemPath)
                        ok = false
                        return@forEachIndexed
                    }
                    val id = item["id"]?.stringOrNull()?.takeIf { LOCAL_ID.matches(it) }
                    if (id == null || !seen.add(id)) {
                        invalid("$itemPath.id")
                        ok = false
                    }
                    val page = item["page"]?.stringOrNull()?.trim()
                    val isHtml = page != null && (
                        page.endsWith(".html", ignoreCase = true) || page.endsWith(".htm", ignoreCase = true)
                        )
                    if (page == null || !isSafeRelativePath(page) || !isHtml) {
                        invalid("$itemPath.page")
                        ok = false
                    }
                    val widthRaw = item["width"]
                    val width = if (widthRaw == null) {
                        240
                    } else {
                        (widthRaw as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
                            ?: run { invalid("$itemPath.width"); ok = false; 0 }
                    }
                    val heightRaw = item["height"]
                    val height = if (heightRaw == null) {
                        320
                    } else {
                        (heightRaw as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
                            ?: run { invalid("$itemPath.height"); ok = false; 0 }
                    }
                    if (width !in MIN_OVERLAY_EDGE..MAX_OVERLAY_WIDTH ||
                        height !in MIN_OVERLAY_EDGE..MAX_OVERLAY_HEIGHT
                    ) {
                        invalid("$itemPath.size")
                        ok = false
                    }
                    val draggableRaw = item["draggable"]
                    val draggable = if (draggableRaw == null) {
                        true
                    } else {
                        (draggableRaw as? JsonPrimitive)?.booleanOrNull
                            ?: run { invalid("$itemPath.draggable"); ok = false; false }
                    }
                    val snapRaw = item["snap"]
                    val snap = if (snapRaw == null) {
                        PluginOverlaySnap.NONE
                    } else {
                        (snapRaw as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                            ?.takeIf { it in PluginOverlaySnap.ALL }
                            ?: run { invalid("$itemPath.snap"); ok = false; PluginOverlaySnap.NONE }
                    }
                    if (id != null && page != null) {
                        surfaces += PluginOverlaySurfaceRef(id, page, width, height, draggable, snap)
                    }
                }
            }
        }
        if (surfaces.isEmpty()) {
            invalid("$path.surfaces")
            ok = false
        }
        return if (ok && purpose != null) PluginOverlayRef(purpose, surfaces) else null
    }
}
