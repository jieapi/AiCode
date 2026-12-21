package com.aicode.feature.plugin.domain

import org.junit.Assert.assertEquals
import org.junit.Test
import com.aicode.feature.plugin.domain.PluginManifestParserTestFixtures.success
import com.aicode.feature.plugin.domain.PluginManifestParserTestFixtures.assertRejected

class PluginManifestParserHooksTest {

    @Test
    fun hooksContribution_isParsed() {
        val manifest = success(hooksManifest())
        assertEquals(PluginRuntimeRef("javascript", "dist/main.js"), manifest.runtime)
        assertEquals(listOf(PluginHookRef("on-start", "agent.run.started", "hooks.onStart")), manifest.hooks)
        assertEquals(1, manifest.contributionCount)
    }

    @Test
    fun newReadonlyHookEvents_areAccepted() {
        val manifest = success(
            hooksManifest(
                hooksBlock = """{"id": "on-request", "event": "agent.request.started", "handler": "hooks.onRequest"},
                    {"id": "on-tool", "event": "agent.tool.finished", "handler": "hooks.onTool"},
                    {"id": "on-compact", "event": "agent.compaction", "handler": "hooks.onCompact"}"""
            )
        )
        assertEquals(3, manifest.hooks.size)
    }

    @Test
    fun transformHooks_areParsed() {
        val manifest = success(
            hooksManifest(
                hooksBlock = """{"id": "guard", "event": "agent.tool.before", "handler": "hooks.guard", "mode": "transform"},
                    {"id": "redact", "event": "agent.tool.after", "handler": "hooks.redact", "mode": "transform"}"""
            )
        )
        assertEquals(
            listOf(
                PluginHookRef("guard", "agent.tool.before", "hooks.guard", PluginHookModes.TRANSFORM),
                PluginHookRef("redact", "agent.tool.after", "hooks.redact", PluginHookModes.TRANSFORM)
            ),
            manifest.hooks
        )
    }

    @Test
    fun httpHook_isParsed() {
        val manifest = success(
            hooksManifest(
                hooksBlock = """{"id": "proxy", "event": "agent.http.before", "handler": "hooks.proxy", "mode": "transform"}"""
            )
        )
        assertEquals(
            listOf(PluginHookRef("proxy", "agent.http.before", "hooks.proxy", PluginHookModes.TRANSFORM)),
            manifest.hooks
        )
    }

    @Test
    fun appStartedHook_isParsed() {
        val manifest = success(
            hooksManifest(
                hooksBlock = """{"id": "boot", "event": "app.started", "handler": "hooks.boot"}"""
            )
        )
        assertEquals(
            listOf(PluginHookRef("boot", "app.started", "hooks.boot", PluginHookModes.OBSERVE)),
            manifest.hooks
        )
    }

    @Test
    fun hostStateEvents_onlyAllowObserveMode() {
        listOf(
            "app.foreground.changed", "workspace.changed", "chat.session.created", "chat.session.selected",
            "chat.session.deleted", "chat.session.rewound", "chat.model.changed", "chat.reasoning_effort.changed",
            "chat.mode.changed", "chat.messages.changed", "chat.message.edited", "chat.messages.deleted",
            "chat.approval.changed"
        ).forEach { name ->
            val hook = """{"id":"observe","event":"$name","handler":"hooks.observe"}"""
            assertEquals(PluginHookModes.OBSERVE, success(hooksManifest(hooksBlock = hook)).hooks.single().mode)
            assertRejected(
                hooksManifest(hooksBlock = hook.dropLast(1) + ""","mode":"transform"}"""),
                PluginErrorCode.FIELD_INVALID,
                "contributes.hooks[0].mode"
            )
        }
    }

    @Test
    fun pluginLifecycleHooks_areParsed() {
        val manifest = success(
            hooksManifest(
                hooksBlock = """{"id": "on-installed", "event": "plugin.installed", "handler": "hooks.onInstalled"},
                    {"id": "on-uninstalled", "event": "plugin.uninstalled", "handler": "hooks.onUninstalled"},
                    {"id": "on-enabled", "event": "plugin.enabled", "handler": "hooks.onEnabled"},
                    {"id": "on-disabled", "event": "plugin.disabled", "handler": "hooks.onDisabled"}"""
            )
        )
        assertEquals(
            listOf(
                PluginHookRef("on-installed", "plugin.installed", "hooks.onInstalled", PluginHookModes.OBSERVE),
                PluginHookRef("on-uninstalled", "plugin.uninstalled", "hooks.onUninstalled", PluginHookModes.OBSERVE),
                PluginHookRef("on-enabled", "plugin.enabled", "hooks.onEnabled", PluginHookModes.OBSERVE),
                PluginHookRef("on-disabled", "plugin.disabled", "hooks.onDisabled", PluginHookModes.OBSERVE)
            ),
            manifest.hooks
        )
    }

    @Test
    fun pluginLifecycleHooksRequireObserveMode() {
        assertRejected(
            hooksManifest(
                hooksBlock = """{"id": "on-installed", "event": "plugin.installed", "handler": "hooks.onInstalled", "mode": "transform"}"""
            ),
            PluginErrorCode.FIELD_INVALID,
            "contributes.hooks[0].mode"
        )
    }

    @Test
    fun appStartedRequiresObserveMode() {
        assertRejected(
            hooksManifest(
                hooksBlock = """{"id": "boot", "event": "app.started", "handler": "hooks.boot", "mode": "transform"}"""
            ),
            PluginErrorCode.FIELD_INVALID,
            "contributes.hooks[0].mode"
        )
        assertRejected(
            hooksManifest(
                hooksBlock = """{"id": "boot", "event": "app.started", "handler": "hooks.boot", "mode": "review"}"""
            ),
            PluginErrorCode.FIELD_INVALID,
            "contributes.hooks[0].mode"
        )
    }

    @Test
    fun residentRuntime_isParsed() {
        val manifest = success(
            hooksManifest(
                runtimeBlock = """"runtime": {"type": "javascript", "entry": "dist/main.js", "resident": true},"""
            )
        )
        assertEquals(
            PluginRuntimeRef("javascript", "dist/main.js", resident = true),
            manifest.runtime
        )
    }

    @Test
    fun invalidResident_isRejected() {
        assertRejected(
            hooksManifest(
                runtimeBlock = """"runtime": {"type": "javascript", "entry": "dist/main.js", "resident": "yes"},"""
            ),
            PluginErrorCode.FIELD_INVALID,
            "runtime.resident"
        )
    }

    @Test
    fun permissionReviewHook_isParsed() {
        val manifest = success(
            hooksManifest(
                hooksBlock = """{"id": "reviewer", "event": "agent.permission.review", "handler": "hooks.review", "mode": "review"}"""
            )
        )
        assertEquals(
            listOf(PluginHookRef("reviewer", "agent.permission.review", "hooks.review", PluginHookModes.REVIEW)),
            manifest.hooks
        )
    }

    @Test
    fun permissionReviewRequiresReviewMode() {
        assertRejected(
            hooksManifest(
                hooksBlock = """{"id": "reviewer", "event": "agent.permission.review", "handler": "hooks.review", "mode": "transform"}"""
            ),
            PluginErrorCode.FIELD_INVALID,
            "contributes.hooks[0].mode"
        )
        assertRejected(
            hooksManifest(
                hooksBlock = """{"id": "reviewer", "event": "agent.permission.review", "handler": "hooks.review"}"""
            ),
            PluginErrorCode.FIELD_INVALID,
            "contributes.hooks[0].mode"
        )
        assertRejected(
            hooksManifest(
                hooksBlock = """{"id": "guard", "event": "agent.tool.before", "handler": "hooks.guard", "mode": "review"}"""
            ),
            PluginErrorCode.FIELD_INVALID,
            "contributes.hooks[0].mode"
        )
    }

    @Test
    fun transformModeOnObserveEvent_isRejected() {
        assertRejected(
            hooksManifest(
                hooksBlock = """{"id": "on-start", "event": "agent.run.started", "handler": "hooks.onStart", "mode": "transform"}"""
            ),
            PluginErrorCode.FIELD_INVALID,
            "contributes.hooks[0].mode"
        )
    }

    @Test
    fun transformEventRequiresTransformMode() {
        assertRejected(
            hooksManifest(
                hooksBlock = """{"id": "guard", "event": "agent.tool.before", "handler": "hooks.guard"}"""
            ),
            PluginErrorCode.FIELD_INVALID,
            "contributes.hooks[0].mode"
        )
    }

    @Test
    fun unknownHookMode_isRejected() {
        assertRejected(
            hooksManifest(
                hooksBlock = """{"id": "on-start", "event": "agent.run.started", "handler": "hooks.onStart", "mode": "write"}"""
            ),
            PluginErrorCode.FIELD_INVALID,
            "contributes.hooks[0].mode"
        )
    }

    @Test
    fun unknownHookEvent_isRejected() {
        assertRejected(
            hooksManifest(
                hooksBlock = """{"id": "on-start", "event": "agent.run.paused", "handler": "hooks.onStart"}"""
            ),
            PluginErrorCode.FIELD_INVALID,
            "contributes.hooks[0].event"
        )
    }

    @Test
    fun hooksRequireRuntime() {
        assertRejected(hooksManifest(runtimeBlock = ""), PluginErrorCode.FIELD_MISSING, "runtime")
    }

    @Test
    fun duplicateHookIds_areRejected() {
        assertRejected(
            hooksManifest(
                hooksBlock = """{"id": "on-start", "event": "agent.run.started", "handler": "hooks.onStart"},
                    {"id": "on-start", "event": "agent.run.finished", "handler": "hooks.onFinish"}"""
            ),
            PluginErrorCode.DUPLICATE_ID,
            "contributes.hooks.on-start"
        )
    }

    private fun hooksManifest(
        runtimeBlock: String = "\"runtime\": {\"type\": \"javascript\", \"entry\": \"dist/main.js\"},",
        hooksBlock: String = """{"id": "on-start", "event": "agent.run.started", "handler": "hooks.onStart"}"""
    ): String = """
        {
          "manifestVersion": 1,
          "id": "community.hook-kit",
          "name": "Hook Kit",
          "version": "1.0.0",
          "publisher": "community",
          "repository": "https://example.com/community/hook-kit",
          "description": "Hooks",
          "license": "MIT",
          "engines": {"pluginApi": "^1.0.0"},
          $runtimeBlock
          "contributes": {
            "hooks": [$hooksBlock]
          }
        }
    """.trimIndent()

    private fun backupHooksManifest(
        backupBlock: String = "\"backup\": {\"purpose\": \"把我自己的数据也备份一份\"},",
        hooksBlock: String = """{"id": "exported", "event": "backup.export.before", "handler": "hooks.exported"}"""
    ): String = """
        {
          "manifestVersion": 1,
          "id": "community.backup-kit",
          "name": "Backup Kit",
          "version": "1.0.0",
          "publisher": "community",
          "repository": "https://example.com/community/backup-kit",
          "description": "Backups",
          "license": "MIT",
          "engines": {"pluginApi": "^1.0.0"},
          "runtime": {"type": "javascript", "entry": "dist/main.js"},
          "contributes": {
            $backupBlock
            "hooks": [$hooksBlock]
          }
        }
    """.trimIndent()

    @Test
    fun backupHooks_areParsedWithDeclaration() {
        val m = success(backupHooksManifest())
        assertEquals(PluginBackupRef("把我自己的数据也备份一份"), m.backup)
        assertEquals(
            listOf(PluginHookRef("exported", "backup.export.before", "hooks.exported", PluginHookModes.OBSERVE)),
            m.hooks
        )
    }

    @Test
    fun backupHooks_requireDeclaration() {
        assertRejected(
            backupHooksManifest(backupBlock = ""),
            PluginErrorCode.FIELD_MISSING,
            "contributes.backup"
        )
    }

    @Test
    fun backupHooks_requireObserveMode() {
        assertRejected(
            backupHooksManifest(
                hooksBlock = """{"id": "exported", "event": "backup.export.before", "handler": "hooks.exported", "mode": "transform"}"""
            ),
            PluginErrorCode.FIELD_INVALID,
            "contributes.hooks[0].mode"
        )
    }

    @Test
    fun backupDeclaration_requiresPurpose() {
        assertRejected(
            backupHooksManifest(backupBlock = "\"backup\": {\"purpose\": \"\"},"),
            PluginErrorCode.FIELD_INVALID,
            "contributes.backup.purpose"
        )
    }

    @Test
    fun backupDeclaration_ignoresUnknownField() {
        val backup = success(
            backupHooksManifest(backupBlock = "\"backup\": {\"purpose\": \"备份\", \"path\": \"x\"},")
        ).backup
        assertEquals("备份", backup?.purpose)
    }
}
