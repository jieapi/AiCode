package com.aicode.feature.plugin.data.index

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PluginStoreRotationTest {

    @Test
    fun smallStoreUsesOnlyTrendScoreAndStableIdTieBreak() {
        val scores = linkedMapOf("z" to null, "b" to 1.0, "a" to 1.0, "x" to 2.0, "n" to null)

        val order = rankPluginStore(scores, mapOf("z" to 100L))

        assertEquals(listOf("x", "a", "b", "n", "z"), order.map { it.pluginId })
        assertEquals(listOf("x", "a", "b"), order.filter { it.slot == PluginStoreRankSlot.TREND }.map { it.pluginId })
        assertEquals(listOf("n", "z"), order.filter { it.slot == null }.map { it.pluginId })
    }

    @Test
    fun recommendationsAppearAtThirdFifthSeventhAndNinth() {
        val scores = catalog()
        val recommendations = listOf("p12", "p11", "p10", "p09")
        val entries = rankPluginStore(scores, emptyMap(), recommendations)
        val order = entries.map { it.pluginId }

        assertEquals(recommendations, listOf(order[2], order[4], order[6], order[8]))
        assertEquals(recommendations, entries.filter { it.slot == PluginStoreRankSlot.RECOMMENDATION }.map { it.pluginId })
        assertEquals((1..6).map { "p%02d".format(it) }, entries.filter { it.slot == PluginStoreRankSlot.TREND }.map { it.pluginId })
        assertEquals(scores.keys, order.toSet())
        assertFalse(entries.drop(10).any { it.slot != null })
    }

    @Test
    fun combinedRankingUsesPublishedPriorityWithoutDeviceHistory() {
        val scores = catalog()
        val priorities = scores.keys.associateWith { id -> if (id == "p12") 200_000L else 0L }
        val first = rankPluginStore(scores, priorities)
        val reversed = rankPluginStore(scores.entries.reversed().associate { it.toPair() }, priorities)

        assertEquals(first, reversed)
        assertEquals(listOf("p12", "p07", "p08", "p09"), first.filter { it.slot == PluginStoreRankSlot.RECOMMENDATION }.map { it.pluginId })
    }

    @Test
    fun candidatesWithNoScoreAndTheLowestScoreBreakPriorityTiesById() {
        val trend = listOf("p07", "p08", "p09")
        val expectedLast = mapOf("q-new" to "p12", "a-new" to "a-new")
        for ((unscored, last) in expectedLast) {
            val scores = catalog() + (unscored to null)
            val tied = (trend + "p12" + unscored).toSet()
            val priorities = scores.keys.associateWith { if (it in tied) 1L else 0L }

            val entries = rankPluginStore(scores, priorities)

            assertEquals(trend + last, entries.filter { it.slot == PluginStoreRankSlot.RECOMMENDATION }.map { it.pluginId })
        }
    }

    @Test
    fun filteredOutRecommendationsDoNotCreateMissingOrDuplicateEntries() {
        val scores = catalog() - "p12"
        val entries = rankPluginStore(scores, emptyMap(), listOf("p12", "p11", "p10", "p09"))
        val order = entries.map { it.pluginId }

        assertEquals(listOf("p11", "p10", "p09"), listOf(order[2], order[4], order[6]))
        assertEquals(listOf("p11", "p10", "p09"), entries.filter { it.slot == PluginStoreRankSlot.RECOMMENDATION }.map { it.pluginId })
        assertFalse(entries.any { it.pluginId == "p07" && it.slot != null })
        assertEquals(scores.keys, order.toSet())
        assertEquals(scores.size, order.size)
    }

    @Test
    fun unscoredFillersDoNotGetTrendTagsWhenThereAreTooFewScoredEntries() {
        val scores = catalog().mapValues { (id, score) -> score.takeIf { id == "p01" || id == "p02" } }
        val entries = rankPluginStore(scores, emptyMap(), listOf("p12", "p11", "p10", "p09"))

        assertEquals(listOf("p01", "p02"), entries.filter { it.slot == PluginStoreRankSlot.TREND }.map { it.pluginId })
        assertEquals(4, entries.take(10).count { it.slot == null })
        assertFalse(entries.drop(10).any { it.slot != null })
    }

    @Test
    fun expiredRecommendationsLeaveOnlyTrendTagsWithinTheFrontTen() {
        val entries = rankPluginStore(catalog(), emptyMap())

        assertEquals(6, entries.count { it.slot == PluginStoreRankSlot.TREND })
        assertFalse(entries.any { it.slot == PluginStoreRankSlot.RECOMMENDATION })
        assertFalse(entries.drop(10).any { it.slot != null })
    }

    @Test
    fun periodBoundariesMatchBeijing0400AndEverySixHours() {
        val start = Instant.parse("2026-12-12T20:00:00Z").toEpochMilli()
        val next = Instant.parse("2026-12-13T02:00:00Z").toEpochMilli()

        assertEquals(start, pluginStorePeriodStart(start))
        assertEquals(start, pluginStorePeriodStart(next - 1))
        assertEquals(next, pluginStorePeriodStart(next))
        assertEquals(next, nextPluginStorePeriod(start))
    }

    private fun catalog(): Map<String, Double?> = (1..12).associate { "p%02d".format(it) to (13 - it).toDouble() }
}
