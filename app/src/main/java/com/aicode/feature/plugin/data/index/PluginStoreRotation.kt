package com.aicode.feature.plugin.data.index

private const val FRONT_SIZE = 10
private const val TREND_SIZE = 6
private val RECOMMENDATION_POSITIONS = listOf(2, 4, 6, 8)
private const val PERIOD_MS = 6 * 60 * 60 * 1000L
private const val PERIOD_OFFSET_MS = 2 * 60 * 60 * 1000L

internal enum class PluginStoreRankSlot { TREND, RECOMMENDATION }

internal data class PluginStoreRankEntry(val pluginId: String, val slot: PluginStoreRankSlot? = null)

internal fun pluginStorePeriodStart(now: Long): Long =
    now - Math.floorMod(now - PERIOD_OFFSET_MS, PERIOD_MS)

internal fun nextPluginStorePeriod(now: Long): Long = pluginStorePeriodStart(now) + PERIOD_MS

internal fun PluginStoreRanking.periodIndexAt(now: Long): Int =
    periods.indexOfLast { now >= it.startsAt && now - it.startsAt < PERIOD_MS }

/** 当前时段索引；数据未及时更新、跨天后找不到当前时段时，退回最近的一个时段。 */
internal fun PluginStoreRanking.periodIndexAtOrFallback(now: Long): Int {
    val index = periodIndexAt(now)
    if (index >= 0 || periods.isEmpty()) return index
    return if (now < periods.first().startsAt) 0 else periods.lastIndex
}

internal fun rankPluginStore(
    scores: Map<String, Double?>,
    priorities: Map<String, Long>,
    recommendations: List<String>? = null
): List<PluginStoreRankEntry> {
    val trend = scores.keys.sortedWith(compareByDescending<String> { scores[it] }.thenBy { it })
    if (trend.size <= FRONT_SIZE) {
        return trend.map { id ->
            PluginStoreRankEntry(id, PluginStoreRankSlot.TREND.takeIf { scores[id] != null })
        }
    }

    val scored = trend.takeWhile { scores[it] != null }
    val trendIds = scored.take(TREND_SIZE).toHashSet()
    val candidates = trend.filterNot { it in trendIds }
    val recommended = recommendations?.filter { it in scores } ?: run {
        if (priorities.isEmpty()) return@run emptyList()
        val heat = HashMap<String, Int>(scored.size)
        var first = 0
        while (first < scored.size) {
            var end = first + 1
            while (end < scored.size && scores[scored[end]] == scores[scored[first]]) end++
            val percentile = 2 * scored.size - first - end - 1
            for (index in first until end) heat[scored[index]] = percentile
            first = end
        }
        candidates.filter { it in priorities }.sortedWith(
            compareByDescending<String> { priorities.getValue(it) }
                .thenByDescending { heat[it] ?: 0 }
                .thenBy { it }
        ).take(RECOMMENDATION_POSITIONS.size)
    }
    val recommendedIds = recommended.toHashSet()
    val rest = trend.filterNot { it in recommendedIds }
    val frontSize = FRONT_SIZE - recommended.size
    return buildList(trend.size) {
        rest.take(frontSize).forEach { id ->
            add(PluginStoreRankEntry(id, PluginStoreRankSlot.TREND.takeIf { id in trendIds }))
        }
        recommended.forEachIndexed { index, id ->
            add(RECOMMENDATION_POSITIONS[index], PluginStoreRankEntry(id, PluginStoreRankSlot.RECOMMENDATION))
        }
        rest.drop(frontSize).forEach { id -> add(PluginStoreRankEntry(id)) }
    }
}
