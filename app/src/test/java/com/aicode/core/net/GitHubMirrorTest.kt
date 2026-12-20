package com.aicode.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubMirrorTest {

    private val original =
        "https://github.com/jieapi/aicode/releases/download/v1.12.0-rc4/aicode-arm64-v1.12.0-rc4.apk"

    // ---- isValidGitHubMirror ----

    @Test
    fun isValidGitHubMirror_acceptsHttpAndHttps() {
        assertTrue(isValidGitHubMirror("https://cdn.gh-proxy.com/"))
        assertTrue(isValidGitHubMirror("http://127.0.0.1:8080/gh"))
        assertTrue(isValidGitHubMirror("  https://cdn.gh-proxy.com/  "))
    }

    @Test
    fun isValidGitHubMirror_blankMeansDirect() {
        assertTrue(isValidGitHubMirror(""))
        assertTrue(isValidGitHubMirror("   "))
    }

    @Test
    fun isValidGitHubMirror_rejectsOtherSchemesAndCredentialHosts() {
        assertFalse(isValidGitHubMirror("cdn.gh-proxy.com/"))
        assertFalse(isValidGitHubMirror("ftp://example.com/"))
        assertFalse(isValidGitHubMirror("file:///tmp/"))
        assertFalse(isValidGitHubMirror("https://user:pw@mirror.example.com/"))
        assertFalse(isValidGitHubMirror("https:///no-host"))
    }

    @Test
    fun isValidGitHubMirror_acceptsUrlPlaceholderTemplate() {
        assertTrue(isValidGitHubMirror("https://my-proxy.example.com/fetch?url={url}"))
    }

    // ---- applyGitHubMirror ----

    @Test
    fun applyGitHubMirror_prefixConcat() {
        assertEquals(
            "https://cdn.gh-proxy.com/$original",
            applyGitHubMirror(original, "https://cdn.gh-proxy.com/")
        )
        assertEquals(
            "https://cdn.gh-proxy.com/$original",
            applyGitHubMirror(original, "https://cdn.gh-proxy.com")
        )
    }

    @Test
    fun applyGitHubMirror_urlPlaceholder() {
        assertEquals(
            "https://my-proxy.example.com/fetch?url=$original",
            applyGitHubMirror(original, "https://my-proxy.example.com/fetch?url={url}")
        )
    }

    @Test
    fun applyGitHubMirror_blankOrInvalidFallsBackToDirect() {
        assertEquals(original, applyGitHubMirror(original, ""))
        assertEquals(original, applyGitHubMirror(original, "   "))
        assertEquals(original, applyGitHubMirror(original, "cdn.gh-proxy.com/"))
        assertEquals(original, applyGitHubMirror(original, "https://user:pw@mirror.example.com/"))
    }

    @Test
    fun applyGitHubMirror_coversRawAndAssetHosts() {
        val raw = "https://raw.githubusercontent.com/jieapi/aicode/main/data/providers.json"
        assertEquals("https://v6.gh-proxy.org/$raw", applyGitHubMirror(raw, DEFAULT_GITHUB_MIRROR))
        val asset = "https://objects.githubusercontent.com/out/1"
        assertEquals("https://v6.gh-proxy.org/$asset", applyGitHubMirror(asset, DEFAULT_GITHUB_MIRROR))
        val codeload = "https://codeload.github.com/jieapi/aicode/zip/refs/heads/main"
        assertEquals("https://v6.gh-proxy.org/$codeload", applyGitHubMirror(codeload, DEFAULT_GITHUB_MIRROR))
    }

    @Test
    fun applyGitHubMirror_leavesNonGithubHostsUntouched() {
        val api = "https://api.github.com/repos/jieapi/aicode/releases"
        assertEquals(api, applyGitHubMirror(api, DEFAULT_GITHUB_MIRROR))
        val other = "https://avatars.githubusercontent.com/u/1"
        assertEquals(other, applyGitHubMirror(other, DEFAULT_GITHUB_MIRROR))
        val example = "https://example.com/index.json"
        assertEquals(example, applyGitHubMirror(example, DEFAULT_GITHUB_MIRROR))
    }

    @Test
    fun applyGitHubMirror_defaultMirrorIsUsable() {
        assertEquals("https://v6.gh-proxy.org/$original", applyGitHubMirror(original, DEFAULT_GITHUB_MIRROR))
        assertTrue(isValidGitHubMirror(DEFAULT_GITHUB_MIRROR))
    }

    // ---- isGitHubRateLimited ----

    @Test
    fun isGitHubRateLimited_onlyWhenExhausted() {
        assertTrue(isGitHubRateLimited(403, "0"))
        assertTrue(isGitHubRateLimited(429, "0"))
        assertFalse(isGitHubRateLimited(403, "12"))
        assertFalse(isGitHubRateLimited(403, null))
        assertFalse(isGitHubRateLimited(200, "0"))
        assertFalse(isGitHubRateLimited(404, "0"))
    }
}
