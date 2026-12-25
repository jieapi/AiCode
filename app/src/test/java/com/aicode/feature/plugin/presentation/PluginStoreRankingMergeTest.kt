package com.aicode.feature.plugin.presentation

import com.aicode.feature.plugin.data.index.PluginIndexPlugin
import com.aicode.feature.plugin.data.index.PluginIndexSource
import com.aicode.feature.plugin.data.index.PluginStoreRankSlot
import com.aicode.feature.plugin.data.index.PluginStoreRanking
import com.aicode.feature.plugin.data.index.PluginStoreRankingPeriod
import com.aicode.core.plugin.LocalizedText
import org.junit.Assert.assertEquals
import org.junit.Test

class PluginStoreRankingMergeTest {

    @Test
    fun sameIdUsesHigherPrioritySourceAndItsScore() {
        val official = item("official", "demo.same")
        val preferredCustom = item("first", "demo.custom")
        val other = item("second", "demo.other")
        val items = listOf(official, item("first", "demo.same"), preferredCustom, item("second", "demo.custom"), other)
        val rankings = mapOf(
            "official" to ranking("demo.same" to 1.0),
            "first" to ranking("demo.same" to 9.0, "demo.custom" to 2.0),
            "second" to ranking("demo.custom" to 8.0, "demo.other" to 5.0)
        )
        val catalog = rankedStoreCatalog(items, rankings)

        assertEquals(listOf(official, preferredCustom, other), catalog)
        assertEquals(listOf(1.0, 2.0, 5.0), catalog.map { rankings[it.source.id]?.scores?.get(it.plugin.id) })
    }

    @Test
    fun sourcesWithoutRankingDoNotBorrowScoresOrJoinTheLeaderboard() {
        val items = listOf(item("a", "demo.same"), item("a", "demo.unranked"), item("b", "demo.same"))
        val catalog = rankedStoreCatalog(items, mapOf("b" to ranking("demo.same" to 9.0)))

        assertEquals(emptyList<PluginStoreItem>(), catalog)
    }

    @Test
    fun leaderboardOnlyShowsMatchingIdsAndIncludesUnscoredEntries() {
        val fresh = item("a", "demo.new")
        val old = item("a", "demo.old")
        val items = listOf(fresh, old, item("a", "demo.unlisted"), item("b", "demo.unranked"))
        val ranking = ranking("demo.removed" to 5.0, "demo.old" to 4.0, "demo.new" to null)
        val entries = computeTrendingEntries(items, mapOf("a" to ranking), 0L)

        assertEquals(listOf(
            PluginStoreTrendingEntry(old.storeItemKey(), 1, PluginStoreRankSlot.TREND),
            PluginStoreTrendingEntry(fresh.storeItemKey(), 2)
        ), entries)
        assertEquals(items, PluginStoreUiState(items = items, trendingEntries = entries).items)
    }

    @Test
    fun singleSourceSelectsPublishedRecommendationsByTime() {
        val items = (1..12).map { item("official", "demo.p%02d".format(it)) }
        val scores = items.mapIndexed { i, item -> item.plugin.id to (12 - i).toDouble() }
        val ranking = ranking(*scores.toTypedArray()).copy(
            periods = listOf(
                PluginStoreRankingPeriod(0L, listOf("demo.p12", "demo.p11", "demo.p10", "demo.p09")),
                PluginStoreRankingPeriod(21_600_000L, listOf("demo.p07", "demo.p08", "demo.p09", "demo.p10"))
            ),
            recommendationPriorities = scores.associate { it.first to listOf(0L, 0L) }
        )
        val snapshots = mapOf("official" to ranking)

        assertEquals(
            PluginStoreTrendingEntry("official:demo.p12", 3, PluginStoreRankSlot.RECOMMENDATION),
            computeTrendingEntries(items, snapshots, 21_599_999L)[2]
        )
        assertEquals(
            PluginStoreTrendingEntry("official:demo.p07", 3, PluginStoreRankSlot.RECOMMENDATION),
            computeTrendingEntries(items, snapshots, 21_600_000L)[2]
        )
        // 跨天后找不到当前时段，沿用最近一个时段的推荐安排。
        assertEquals(
            PluginStoreTrendingEntry("official:demo.p07", 3, PluginStoreRankSlot.RECOMMENDATION),
            computeTrendingEntries(items, snapshots, 43_200_000L)[2]
        )
    }

    @Test
    fun multipleSourcesUseTheSamePublishedPrioritiesRegardlessOfLoadOrder() {
        val first = (1..8).map { item("first", "demo.p%02d".format(it)) }
        val second = (9..12).map { item("second", "demo.p%02d".format(it)) }
        val firstScores = first.mapIndexed { i, item -> item.plugin.id to (12 - i).toDouble() }
        val secondScores = second.mapIndexed { i, item -> item.plugin.id to (4 - i).toDouble() }
        val rankings = linkedMapOf(
            "first" to ranking(*firstScores.toTypedArray()),
            "second" to ranking(*secondScores.toTypedArray()).copy(
                recommendationPriorities = secondScores.associate { (id, _) ->
                    id to listOf(if (id == "demo.p12") 300_000L else 0L)
                }
            )
        )
        val order = computeTrendingEntries(first + second, rankings, 0L)

        assertEquals(PluginStoreTrendingEntry("second:demo.p12", 3, PluginStoreRankSlot.RECOMMENDATION), order[2])
        assertEquals(order, computeTrendingEntries(first + second, rankings.entries.reversed().associate { it.toPair() }, 0L))
        assertEquals(12, order.toSet().size)
    }

    @Test
    fun trendingOrderDoesNotReorderOrDeduplicateTheFullCatalog() {
        val official = item("official", "demo.same")
        val custom = item("custom", "demo.same")
        val other = item("custom", "demo.other")
        val catalog = listOf(official, custom, other)
        val state = PluginStoreUiState(
            items = catalog,
            trendingEntries = listOf(
                PluginStoreTrendingEntry(other.storeItemKey(), 1, PluginStoreRankSlot.TREND),
                PluginStoreTrendingEntry(official.storeItemKey(), 2)
            )
        )

        assertEquals(catalog, state.items)
        assertEquals(listOf(other, official), state.trendingItems)
        assertEquals(emptyList<PluginStoreItem>(), state.copy(trendingEntries = emptyList()).trendingItems)
    }

    @Test
    fun trendingItemsReflectCurrentInstallStateWithoutChangingSource() {
        val official = item("official", "demo.same").copy(installedVersion = "1.0.0", updateAvailable = true)
        val custom = item("custom", "demo.same")
        val state = PluginStoreUiState(
            items = listOf(official, custom),
            trendingEntries = listOf(PluginStoreTrendingEntry(official.storeItemKey(), 1, PluginStoreRankSlot.RECOMMENDATION))
        )

        assertEquals(listOf(official), state.trendingItems)
        assertEquals(emptyList<PluginStoreItem>(), state.copy(items = listOf(custom)).trendingItems)
    }

    @Test
    fun scoreForOldRepositoryIsIgnored() {
        val catalog = listOf(item("a", "demo.same", "https://github.com/Owner/current.git/"))
        val ranking = ranking("demo.same" to 9.0).copy(repositories = mapOf("demo.same" to "owner/previous"))

        assertEquals(emptyList<PluginStoreItem>(), rankedStoreCatalog(catalog, mapOf("a" to ranking)))
        assertEquals(
            catalog,
            rankedStoreCatalog(catalog, mapOf("a" to ranking.copy(repositories = mapOf("demo.same" to "owner/current"))))
        )
    }

    private fun item(source: String, id: String, repository: String = "https://github.com/demo/plugins") =
        PluginStoreItem(
            plugin = PluginIndexPlugin(id, LocalizedText.single(id), LocalizedText.single(id), "demo", repository),
            source = PluginIndexSource(source, source, "https://example.test/$source/index.json", false),
            installedVersion = null,
            updateAvailable = false,
            compatible = true,
            official = false
        )

    private fun ranking(vararg scores: Pair<String, Double?>) = PluginStoreRanking(
        scores = scores.toMap(),
        generatedAt = 0L,
        repositories = scores.associate { it.first to "demo/plugins" },
        periods = listOf(PluginStoreRankingPeriod(0L, emptyList())),
        recommendationPriorities = scores.associate { it.first to listOf(0L) }
    )
}
