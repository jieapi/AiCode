package com.aicode.feature.workspace.data.repository

import com.aicode.core.workspace.model.WorkspaceType
import com.aicode.feature.workspace.domain.uniqueName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalWorkspacesMappingTest {

    private fun record(name: String, path: String) =
        WorkspaceRepositoryImpl.ExternalWorkspaceRecord(name, path, "content://tree/$path")

    @Test
    fun existingDirectory_isAvailable() {
        val ws = WorkspaceRepositoryImpl.mapExternalWorkspaces(
            listOf(record("proj", "/storage/emulated/0/proj")),
            isDir = { it == "/storage/emulated/0/proj" }
        )
        assertEquals(1, ws.size)
        assertTrue(ws[0].available)
        assertEquals(WorkspaceType.EXTERNAL_LOCAL, ws[0].type)
        assertEquals("/storage/emulated/0/proj", ws[0].path)
    }

    @Test
    fun missingDirectory_isUnavailableButKept() {
        val ws = WorkspaceRepositoryImpl.mapExternalWorkspaces(
            listOf(record("proj", "/storage/emulated/0/proj")),
            isDir = { false }
        )
        // 失联记录保留在列表（置灰而非消失），便于用户查看与移除
        assertEquals(1, ws.size)
        assertFalse(ws[0].available)
    }

    @Test
    fun mixedDirectories_keepOrderAndFlags() {
        val ws = WorkspaceRepositoryImpl.mapExternalWorkspaces(
            listOf(record("a", "/storage/emulated/0/a"), record("b", "/storage/emulated/0/b")),
            isDir = { it.endsWith("/a") }
        )
        assertEquals(listOf("a", "b"), ws.map { it.name })
        assertTrue(ws[0].available)
        assertFalse(ws[1].available)
    }

    @Test
    fun directoryRecovered_becomesAvailable() {
        var exists = false
        val ws = WorkspaceRepositoryImpl.mapExternalWorkspaces(
            listOf(record("proj", "/storage/emulated/0/proj")),
            isDir = { exists }
        )
        assertFalse(ws[0].available)
        // 目录恢复后再次映射应重新可用
        exists = true
        val again = WorkspaceRepositoryImpl.mapExternalWorkspaces(
            listOf(record("proj", "/storage/emulated/0/proj")),
            isDir = { exists }
        )
        assertTrue(again[0].available)
    }

    @Test
    fun emptyRecords_mapsToEmpty() {
        assertTrue(WorkspaceRepositoryImpl.mapExternalWorkspaces(emptyList(), isDir = { true }).isEmpty())
    }

    @Test
    fun uniqueName_bareWhenFree() {
        assertEquals("proj", uniqueName("proj", setOf("other")))
    }

    @Test
    fun uniqueName_appendsSuffixOnConflict() {
        assertEquals("proj (2)", uniqueName("proj", setOf("proj")))
        assertEquals("proj (3)", uniqueName("proj", setOf("proj", "proj (2)")))
    }

    @Test
    fun uniqueName_emptyBaseFallsBack() {
        // 与 Repository 调用处一致：name 为空白时由调用方保证非空
        assertEquals("", uniqueName("", emptySet()))
    }
}
