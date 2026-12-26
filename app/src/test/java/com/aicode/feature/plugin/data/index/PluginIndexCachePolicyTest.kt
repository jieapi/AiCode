package com.aicode.feature.plugin.data.index

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginIndexCachePolicyTest {

    @Test
    fun cacheRemainsFreshForOneHour() {
        val now = PLUGIN_INDEX_CACHE_TTL_MS * 3

        assertTrue(isPluginIndexCacheFresh(now - PLUGIN_INDEX_CACHE_TTL_MS + 1, now))
        assertFalse(isPluginIndexCacheFresh(now - PLUGIN_INDEX_CACHE_TTL_MS, now))
        assertFalse(isPluginIndexCacheFresh(0, now))
    }

    @Test
    fun futureTimestampsAreNotFresh() {
        val now = maxOf(
            PLUGIN_INDEX_CACHE_TTL_MS,
            PLUGIN_LOGO_CACHE_TTL_MS,
            PLUGIN_REPO_STATS_CACHE_TTL_MS
        ) * 3
        val future = now + 1

        assertFalse(isPluginIndexCacheFresh(future, now))
        assertFalse(isPluginLogoCacheFresh(future, now))
        assertFalse(isPluginRepoStatsCacheFresh(future, now))
    }
}
