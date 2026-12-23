package com.aicode.feature.plugin.presentation

import com.aicode.core.plugin.LocalizedText
import com.aicode.core.plugin.PluginPage
import com.aicode.feature.plugin.runtime.PluginDevPageServerState
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginWebSecurityTest {

    @Test
    fun htmlResponseCarriesContentSecurityPolicy() {
        assertEquals(HTML_CONTENT_SECURITY_POLICY, contentSecurityPolicyForMime("text/html"))
    }

    @Test
    fun nonHtmlResponsesDoNotCarryContentSecurityPolicy() {
        assertNull(contentSecurityPolicyForMime("text/css"))
        assertNull(contentSecurityPolicyForMime("application/javascript"))
        assertNull(contentSecurityPolicyForMime("application/json"))
        assertNull(contentSecurityPolicyForMime("image/png"))
        assertNull(contentSecurityPolicyForMime("application/octet-stream"))
    }

    @Test
    fun contentSecurityPolicyBlocksRemoteScriptsAndFrames() {
        assertTrue(
            HTML_CONTENT_SECURITY_POLICY.contains(
                "script-src 'self' appassets.androidplatform.net 'unsafe-inline' 'unsafe-eval'"
            )
        )
        assertFalse(HTML_CONTENT_SECURITY_POLICY.contains("script-src 'self' appassets.androidplatform.net https:"))
        assertTrue(HTML_CONTENT_SECURITY_POLICY.contains("frame-src 'none'"))
        assertTrue(HTML_CONTENT_SECURITY_POLICY.contains("object-src 'none'"))
        assertTrue(HTML_CONTENT_SECURITY_POLICY.contains("base-uri 'none'"))
        assertTrue(HTML_CONTENT_SECURITY_POLICY.contains("frame-ancestors 'none'"))
    }

    @Test
    fun contentSecurityPolicyKeepsRequiredSources() {
        assertTrue(
            HTML_CONTENT_SECURITY_POLICY.contains(
                "default-src 'self' appassets.androidplatform.net data: blob:"
            )
        )
        assertTrue(
            HTML_CONTENT_SECURITY_POLICY.contains(
                "style-src 'self' appassets.androidplatform.net 'unsafe-inline' https: data:"
            )
        )
        assertTrue(
            HTML_CONTENT_SECURITY_POLICY.contains(
                "img-src 'self' appassets.androidplatform.net data: blob: https:"
            )
        )
        assertTrue(
            HTML_CONTENT_SECURITY_POLICY.contains(
                "font-src 'self' appassets.androidplatform.net data: https:"
            )
        )
        assertTrue(
            HTML_CONTENT_SECURITY_POLICY.contains(
                "media-src 'self' appassets.androidplatform.net data: blob: https:"
            )
        )
        assertTrue(
            HTML_CONTENT_SECURITY_POLICY.contains(
                "connect-src 'self' appassets.androidplatform.net http: https:"
            )
        )
    }

    @Test
    fun mainFrameFromVirtualOriginIsTrusted() {
        assertTrue(isTrustedBridgeFrame(true, "https", "appassets.androidplatform.net", -1))
        assertTrue(isTrustedBridgeFrame(true, "HTTPS", "AppAssets.AndroidPlatform.Net", 443))
    }

    @Test
    fun subFramesAreRejected() {
        assertFalse(isTrustedBridgeFrame(false, "https", "appassets.androidplatform.net", -1))
        assertFalse(isTrustedBridgeFrame(false, "https", "appassets.androidplatform.net", 443))
    }

    @Test
    fun foreignOriginsAreRejected() {
        assertFalse(isTrustedBridgeFrame(true, "http", "appassets.androidplatform.net", -1))
        assertFalse(isTrustedBridgeFrame(true, "https", "evil.example", -1))
        assertFalse(isTrustedBridgeFrame(true, "https", "appassets.androidplatform.net.evil.example", -1))
        assertFalse(isTrustedBridgeFrame(true, "https", "appassets.androidplatform.net", 8443))
        assertFalse(isTrustedBridgeFrame(true, "https", "appassets.androidplatform.net", 80))
    }

    @Test
    fun missingOriginIsRejected() {
        assertFalse(isTrustedBridgeFrame(true, null, null, -1))
        assertFalse(isTrustedBridgeFrame(true, "about", "", -1))
    }

    @Test
    fun runningPageDevServerOriginIsTrustedOnlyForItsOwnPort() {
        assertFalse(isTrustedBridgeFrame(true, "http", "127.0.0.1", 5173))
        PluginDevPageServerState.put("dev-community.demo-kit", createTempDir(prefix = "dev-page"), 5173)
        try {
            assertTrue(isTrustedBridgeFrame(true, "http", "127.0.0.1", 5173))
            assertTrue(isTrustedBridgeFrame(true, "HTTP", "127.0.0.1", 5173))
            assertFalse(isTrustedBridgeFrame(false, "http", "127.0.0.1", 5173))
            assertFalse(isTrustedBridgeFrame(true, "http", "127.0.0.1", 5174))
            assertFalse(isTrustedBridgeFrame(true, "https", "127.0.0.1", 5173))
            assertFalse(isTrustedBridgeFrame(true, "http", "localhost", 5173))
        } finally {
            PluginDevPageServerState.clear()
        }
    }

    @Test
    fun devServerPortDriftKeepsBridgeTrusted() {
        val dir = createTempDir(prefix = "dev-page")
        PluginDevPageServerState.put("dev-community.demo-kit", dir, 5173)
        assertTrue(isTrustedBridgeFrame(true, "http", "127.0.0.1", 5173))
        PluginDevPageServerState.put("dev-community.demo-kit", dir, 5174)
        try {
            assertTrue(isTrustedBridgeFrame(true, "http", "127.0.0.1", 5174))
            assertFalse(isTrustedBridgeFrame(true, "http", "127.0.0.1", 5173))
        } finally {
            PluginDevPageServerState.clear()
        }
    }

    @Test
    fun bridgeAllowedOriginRulesDelegateTrustToFrameCheck() {
        assertEquals(setOf("*"), PluginWebBridgeInstaller.ALLOWED_ORIGIN_RULES)
    }

    @Test
    fun pageUrlUsesDevServerOnlyWhenPageSourceExists() {
        val dir = createTempDir(prefix = "dev-page")
        try {
            val page = PluginPage(
                pluginId = "dev-community.demo-kit", localId = "config",
                title = LocalizedText(mapOf("default" to "Config")), slot = null,
                pageFile = "dist/pages/config.html", icon = "settings", installDir = dir
            )
            assertEquals(PluginWebViewFactory.PAGE_BASE_URL + "dist/pages/config.html", PluginWebViewFactory.pageUrl(page))
            PluginDevPageServerState.put(page.pluginId, dir, 5173)
            assertEquals(PluginWebViewFactory.PAGE_BASE_URL + "dist/pages/config.html", PluginWebViewFactory.pageUrl(page))
            File(dir, "src/pages").mkdirs()
            File(dir, "src/pages/config.html").writeText("<!doctype html>")
            assertEquals("http://127.0.0.1:5173/config.html", PluginWebViewFactory.pageUrl(page))
        } finally {
            PluginDevPageServerState.clear()
            dir.deleteRecursively()
        }
    }

    @Test
    fun pageUrlResolvesPageSourceInSubDirectory() {
        val dir = createTempDir(prefix = "dev-page")
        try {
            File(dir, "src/pages/settings/advanced").mkdirs()
            File(dir, "src/pages/settings/advanced/config.html").writeText("<!doctype html>")
            PluginDevPageServerState.put("dev-community.demo-kit", dir, 5173)
            val page = PluginPage(
                pluginId = "dev-community.demo-kit", localId = "config",
                title = LocalizedText(mapOf("default" to "Config")), slot = null,
                pageFile = "dist/pages/config.html", icon = "settings", installDir = dir
            )
            assertEquals("http://127.0.0.1:5173/settings/advanced/config.html", PluginWebViewFactory.pageUrl(page))
        } finally {
            PluginDevPageServerState.clear()
            dir.deleteRecursively()
        }
    }

    @Test
    fun pageUrlIgnoresNonHtmlAndMissingPages() {
        val dir = createTempDir(prefix = "dev-page")
        try {
            File(dir, "src/pages").mkdirs()
            File(dir, "src/pages/config.html").writeText("<!doctype html>")
            PluginDevPageServerState.put("dev-community.demo-kit", dir, 5173)
            val page = PluginPage(
                pluginId = "dev-community.demo-kit", localId = "config",
                title = LocalizedText(mapOf("default" to "Config")), slot = null,
                pageFile = "dist/pages/missing.html", icon = "settings", installDir = dir
            )
            assertEquals(PluginWebViewFactory.PAGE_BASE_URL + "dist/pages/missing.html", PluginWebViewFactory.pageUrl(page))
        } finally {
            PluginDevPageServerState.clear()
            dir.deleteRecursively()
        }
    }
}
