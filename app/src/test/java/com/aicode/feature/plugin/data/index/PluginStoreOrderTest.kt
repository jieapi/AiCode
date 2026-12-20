package com.aicode.feature.plugin.data.index

import android.content.Context
import com.aicode.core.net.GitHubApi
import com.aicode.core.net.GitHubMirrorLookup
import com.aicode.core.net.GitHubTokenLookup
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PluginStoreOrderTest {
    @get:Rule
    val temp = TemporaryFolder()

    private object NoToken : GitHubTokenLookup {
        override suspend fun tokenFor(host: String): String? = null
    }

    private val official = PluginIndexDefaults.official

    private val cacheDir: File
        get() = File(temp.root, "plugin-index-cache/${official.id}/data")

    private val cacheFile: File
        get() = File(cacheDir, "stats.json")

    @Test
    fun reusesFreshRankingUnlessForced() = runBlocking {
        val expected = setOf("demo.second", "demo.first")
        val requests = CopyOnWriteArrayList<Request>()
        val client = client(mirror = "https://mirror.example/", onRequest = { requests += it })

        assertNull(client.readCachedStoreRanking(official)?.scores?.keys)
        assertEquals(List(3) { expected }, List(3) { async { client.fetchStoreRanking(official)?.scores?.keys } }.awaitAll())
        assertEquals(expected, client.readCachedStoreRanking(official)?.scores?.keys)
        assertEquals(expected, client.fetchStoreRanking(official)?.scores?.keys)
        assertEquals(1, requests.size)
        assertEquals("GET", requests.single().method)
        assertEquals(
            "https://mirror.example/https://raw.githubusercontent.com/jieapi/AiCode-Plugins-Store/data/stats.json",
            requests.single().url.toString()
        )
        assertTrue(cacheFile.isFile)

        assertEquals(expected, client.fetchStoreRanking(official, forceRefresh = true)?.scores?.keys)
        assertEquals(2, requests.size)
        assertTrue(requests.last().cacheControl.noCache)

        assertTrue(cacheFile.setLastModified(System.currentTimeMillis() - 3_601_000L))
        assertEquals(expected, client.fetchStoreRanking(official)?.scores?.keys)
        assertEquals(3, requests.size)
    }

    @Test
    fun failedRefreshFallsBackWithoutReplacingValidCache() = runBlocking {
        var status = 503
        var body = ""
        val client = client(status = { status }, body = { body })
        val cached = stats(
            generatedAt = Instant.now().minusSeconds(60 * 3600L).toString(),
            pluginIds = listOf("demo.cached")
        )
        cacheDir.mkdirs()
        cacheFile.writeText(cached)

        assertEquals(setOf("demo.cached"), client.fetchStoreRanking(official, forceRefresh = true)?.scores?.keys)
        status = 200
        for (invalid in invalidSnapshots()) {
            body = invalid
            assertEquals(setOf("demo.cached"), client.fetchStoreRanking(official, forceRefresh = true)?.scores?.keys)
            assertEquals(cached, cacheFile.readText())
        }
    }

    @Test
    fun rejectsInvalidSnapshotsWithoutUsableCache() = runBlocking {
        var status = 404
        var body = ""
        val client = client(status = { status }, body = { body })

        assertNull(client.fetchStoreRanking(official)?.scores?.keys)
        status = 200
        for ((index, invalid) in invalidSnapshots().withIndex()) {
            body = invalid
            assertNull("Invalid snapshot $index", client.fetchStoreRanking(official, forceRefresh = true))
            assertNull(client.readCachedStoreRanking(official))
            assertFalse(cacheFile.exists())
        }
    }

    @Test
    fun readsCustomGithubRankingFromItsOwnDataBranch() = runBlocking {
        val source = PluginIndexSource(
            "custom", "Custom", "https://raw.githubusercontent.com/Demo/plugins/main/projects/list.json?token=fixture", false
        )
        val requests = CopyOnWriteArrayList<Request>()
        val client = client(onRequest = { requests += it })
        val ranking = client.fetchStoreRanking(source)

        assertEquals("https://raw.githubusercontent.com/Demo/plugins/data/stats.json", requests.single().url.toString())
        assertEquals(setOf("demo.second", "demo.first"), ranking?.scores?.keys)
        assertEquals(mapOf("demo.second" to 2.1, "demo.first" to null), ranking?.scores)
        assertEquals(mapOf("demo.first" to "demo/first", "demo.second" to "demo/other"), ranking?.repositories)
        assertNull(client.readCachedStoreRanking(official))
        assertEquals(ranking, client.readCachedStoreRanking(source))
    }

    @Test
    fun rejectsAFormerV2Snapshot() = runBlocking {
        val generatedAt = Instant.now()
        val client = client(body = {
            """{"schema_version":2,"generated_at":"$generatedAt","order":["demo.first"],"plugins":{"demo.first":{"score":1.0}}}"""
        })

        assertNull(client.fetchStoreRanking(official))
        assertNull(client.readCachedStoreRanking(official))
    }

    @Test
    fun readsV3RecommendationPeriodsAndPrioritiesFromTheSourceCache() = runBlocking {
        val source = PluginIndexSource(
            "custom", "Custom", "https://raw.githubusercontent.com/Demo/plugins/main/index.json", false
        )
        val starts = recommendationStarts()
        val pluginIds = listOf("demo.second", "demo.first", "demo.third", "demo.fourth")
        val recommendations = listOf(
            listOf("demo.first", "demo.second", "demo.fourth", "demo.third"),
            listOf("demo.second", "demo.first"),
            emptyList(),
            listOf("demo.second")
        )
        val body = stats(
            generatedAt = starts.first().toString(),
            pluginIds = pluginIds,
            priorities = mapOf("demo.first" to "[-1000000000, 0, 7, 1000000000]"),
            periods = starts.zip(recommendations).joinToString(prefix = "[", postfix = "]") { (start, ids) ->
                period(start, ids.joinToString(prefix = "[", postfix = "]") { "\"$it\"" })
            }
        )
        val client = client(body = { body })
        val expected = PluginStoreRanking(
            scores = mapOf("demo.second" to 2.1, "demo.first" to null, "demo.third" to null, "demo.fourth" to null),
            generatedAt = starts.first().toEpochMilli(),
            repositories = pluginIds.associateWith { if (it == "demo.second") "demo/other" else "demo/${it.substringAfter('.')}" },
            periods = starts.zip(recommendations) { start, ids -> PluginStoreRankingPeriod(start.toEpochMilli(), ids) },
            recommendationPriorities = pluginIds.associateWith {
                if (it == "demo.first") listOf(-1_000_000_000L, 0L, 7L, 1_000_000_000L) else List(4) { 0L }
            }
        )

        assertEquals(expected, client.fetchStoreRanking(source))
        assertEquals(expected, client.readCachedStoreRanking(source))
        assertNull(client.readCachedStoreRanking(official))
    }

    @Test
    fun acceptsOnlyTheRemainingWindowsWhenGeneratedPartwayThroughTheDay() = runBlocking {
        val starts = recommendationStarts()
        var body = ""
        val client = client(body = { body })
        for (first in 1..3) {
            val remaining = starts.drop(first)
            body = stats(
                generatedAt = remaining.first().plusSeconds(90).toString(),
                periods = remaining.joinToString(prefix = "[", postfix = "]") { period(it) }
            )

            val ranking = client.fetchStoreRanking(official, forceRefresh = true)
            assertEquals(
                remaining.map { PluginStoreRankingPeriod(it.toEpochMilli(), listOf("demo.first")) },
                ranking?.periods
            )
            assertEquals(setOf("demo.first", "demo.second"), ranking?.recommendationPriorities?.keys)
            assertEquals(List(remaining.size) { 0L }, ranking?.recommendationPriorities?.get("demo.first"))
        }
    }

    @Test
    fun githubRawLinkUsesTheSameRankingAddress() = runBlocking {
        val source = PluginIndexSource(
            "custom", "Custom", "https://github.com/Demo/plugins/raw/refs/heads/main/index.json?raw=1", false
        )
        val requests = CopyOnWriteArrayList<Request>()
        val client = client(onRequest = { requests += it })

        assertEquals(setOf("demo.second", "demo.first"), client.fetchStoreRanking(source)?.scores?.keys)
        assertEquals("https://raw.githubusercontent.com/Demo/plugins/data/stats.json", requests.single().url.toString())
    }

    @Test
    fun skipsIndexAddressesThatDoNotIdentifyAGithubRawFile() = runBlocking {
        val requests = CopyOnWriteArrayList<Request>()
        val client = client(onRequest = { requests += it })
        val indexes = listOf(
            "https://index.example/projects/index.json",
            "https://github.com/Demo/plugins/blob/main/index.json",
            "https://raw.githubusercontent.com.example/Demo/plugins/main/index.json",
            "https://raw.githubusercontent.com/Demo%2Fother/plugins/main/index.json"
        )
        indexes.forEachIndexed { i, url ->
            val source = PluginIndexSource("custom-$i", "Custom", url, false)
            assertNull(client.fetchStoreRanking(source, forceRefresh = true))
        }
        assertTrue(requests.isEmpty())
    }

    @Test
    fun missingDataRankingDoesNotTryOldPathsOrReadOldCache() = runBlocking {
        val oldCache = File(cacheDir.parentFile, "stats.json")
        cacheDir.mkdirs()
        oldCache.writeText(stats())
        cacheFile.writeText(stats())
        val requests = CopyOnWriteArrayList<Request>()
        val client = client(status = { 404 }, onRequest = { requests += it })

        assertNull(client.fetchStoreRanking(official, forceRefresh = true))
        assertNull(client.readCachedStoreRanking(official))
        assertNull(client.fetchStoreRanking(official))
        assertEquals(
            "https://raw.githubusercontent.com/jieapi/AiCode-Plugins-Store/data/stats.json",
            requests.single().url.toString()
        )
    }

    @Test
    fun missingRankingProbeIsReusedUntilForced() = runBlocking {
        val requests = CopyOnWriteArrayList<Request>()
        val client = client(status = { 404 }, onRequest = { requests += it })
        assertNull(client.fetchStoreRanking(official))
        assertNull(client.fetchStoreRanking(official))
        assertEquals(1, requests.size)
        assertNull(client.fetchStoreRanking(official, forceRefresh = true))
        assertEquals(2, requests.size)
    }

    @Test
    fun olderResponseDoesNotReplaceNewerCachedRanking() = runBlocking {
        val cachedAt = Instant.now().minusSeconds(60)
        val cached = stats(generatedAt = cachedAt.toString(), pluginIds = listOf("demo.cached"))
        cacheDir.mkdirs()
        cacheFile.writeText(cached)
        val client = client(body = { stats(generatedAt = cachedAt.minusSeconds(60).toString()) })

        assertEquals(setOf("demo.cached"), client.fetchStoreRanking(official, forceRefresh = true)?.scores?.keys)
        assertEquals(cached, cacheFile.readText())
    }

    @Test
    fun recentlyWrittenCacheStillExpiresByGenerationTime() = runBlocking {
        val client = client(status = { 404 })
        cacheDir.mkdirs()
        cacheFile.writeText(stats(generatedAt = Instant.now().minusSeconds(72 * 3600L + 60).toString()))

        assertNull(client.readCachedStoreRanking(official)?.scores?.keys)
        assertNull(client.fetchStoreRanking(official)?.scores?.keys)
    }

    @Test
    fun boundsTheResponseAndCacheSize() = runBlocking {
        val oversized = stats() + " ".repeat(PluginIndexClient.MAX_INDEX_BYTES.toInt())
        val client = client(body = { oversized })

        assertNull(client.fetchStoreRanking(official)?.scores?.keys)
        cacheDir.mkdirs()
        cacheFile.writeText(oversized)
        assertNull(client.readCachedStoreRanking(official)?.scores?.keys)
    }

    @Test
    fun permitsSmallClockSkewAndAnEmptyCatalog() = runBlocking {
        val client = client(body = {
            stats(generatedAt = Instant.now().plusSeconds(60).toString(), pluginIds = emptyList())
        })

        assertEquals(emptySet<String>(), client.fetchStoreRanking(official)?.scores?.keys)
        assertEquals(emptySet<String>(), client.readCachedStoreRanking(official)?.scores?.keys)
    }

    private fun invalidSnapshots(): List<String> = listOf(
        "{",
        stats(schemaVersion = 1),
        """{"schema_version":2,"generated_at":"${Instant.now()}","plugins":{}}""",
        stats(generatedAt = "2026-02-30T00:00:00Z"),
        stats(generatedAt = Instant.now().atOffset(ZoneOffset.ofHours(1)).toString()),
        stats(generatedAt = Instant.now().minusSeconds(72 * 3600L + 60).toString()),
        stats(generatedAt = Instant.now().plusSeconds(6 * 60L).toString()),
        stats(pluginIds = listOf("../not-a-plugin-id")),
        stats(pluginIds = (1..5_001).map { "demo.p$it" }),
        stats().replace("\"repository\":\"demo/first\",", ""),
        stats().replace("\"score\":null,", ""),
        stats().replace("\"score\":2.1", "\"score\":-2.1"),
        stats().replace("\"score\":2.1", "\"score\":\"2.1\""),
        stats().replace("\"repository\":\"demo/first\"", "\"repository\":\"https://example.com/foo\"")
    ) + invalidRecommendationSnapshots()

    private fun invalidRecommendationSnapshots(): List<String> {
        val starts = recommendationStarts()
        val start = starts.last()
        fun snapshot(periods: String? = "[${period(start)}]", priorities: String? = null) = stats(
            generatedAt = start.plusSeconds(60).toString(),
            pluginIds = listOf("demo.first", "demo.second", "demo.third", "demo.fourth", "demo.fifth"),
            priorities = priorities?.let { mapOf("demo.first" to it) }.orEmpty(),
            periods = periods ?: "null"
        )
        return listOf(
            snapshot(periods = "[]"),
            snapshot(periods = "{}"),
            snapshot(periods = "null"),
            stats(
                generatedAt = starts.first().toString(),
                periods = (starts + start.plusSeconds(6 * 3600L))
                    .joinToString(prefix = "[", postfix = "]") { period(it) }
            ),
            stats(
                generatedAt = starts.first().toString(),
                periods = "[${period(starts.first())}]"
            ),
            stats(
                generatedAt = starts.first().toString(),
                periods = listOf(starts[0], starts[2], starts[2], starts[3])
                    .joinToString(prefix = "[", postfix = "]") { period(it) }
            ),
            snapshot(periods = "[${period(start.minusSeconds(6 * 3600L))}]"),
            snapshot(periods = "[${period(start.plusSeconds(6 * 3600L))}]"),
            snapshot(periods = "[${period(start.plusSeconds(60))}]"),
            snapshot(periods = "[${period(start.plusNanos(1))}]"),
            snapshot(periods = "[${period(start, offset = ZoneOffset.ofHours(8))}]"),
            snapshot(periods = "[{\"starts_at\":\"$start\"}]"),
            snapshot(periods = "[${period(start, """["demo.unknown"]""")}]"),
            snapshot(periods = "[${period(start, """["demo.first","demo.first"]""")}]"),
            snapshot(periods = "[${period(start, """["demo.first","demo.second","demo.third","demo.fourth","demo.fifth"]""")}]"),
            snapshot(periods = null, priorities = "[1]")
        ) + listOf(
            "[]", "[1,2]", "1", "null", "[null]", "[1.5]", "[\"1\"]", "[+1]", "[01]",
            "[1000000001]", "[-1000000001]", "[9223372036854775808]"
        ).map { snapshot(priorities = it) }
    }

    private fun recommendationStarts(): List<Instant> {
        val start = Instant.now().atOffset(ZoneOffset.UTC).toLocalDate().minusDays(2)
            .atTime(20, 0).toInstant(ZoneOffset.UTC)
        return List(4) { start.plusSeconds(it * 6 * 3600L) }
    }

    private fun period(
        startsAt: Instant,
        recommendations: String = """["demo.first"]""",
        offset: ZoneOffset = ZoneOffset.UTC
    ): String = """{"starts_at":"${startsAt.atOffset(offset)}","recommendations":$recommendations}"""

    private fun stats(
        schemaVersion: Int = 3,
        generatedAt: String = Instant.now().toString(),
        pluginIds: List<String> = listOf("demo.first", "demo.second"),
        priorities: Map<String, String> = emptyMap(),
        periods: String? = null
    ): String {
        val generated = runCatching { Instant.parse(generatedAt) }.getOrElse { Instant.now() }
        val start = Instant.ofEpochMilli(pluginStorePeriodStart(generated.toEpochMilli()))
        val periodSeconds = 6 * 3600L
        val remaining = 4 - (Math.floorMod(start.epochSecond - 20 * 3600L, 24 * 3600L) / periodSeconds).toInt()
        val schedule = periods ?: List(remaining) { i ->
            period(start.plusSeconds(i * periodSeconds), if ("demo.first" in pluginIds) "[\"demo.first\"]" else "[]")
        }.joinToString(prefix = "[", postfix = "]")
        val plugins = pluginIds.joinToString(prefix = "{", postfix = "}") { id ->
            val score = if (id == "demo.second") "2.1" else "null"
            val repository = if (id == "demo.second") "demo/other" else "demo/${id.substringAfter('.')}"
            val recommendation = priorities[id] ?: List(remaining) { 0 }.joinToString(prefix = "[", postfix = "]")
            """"$id":{"score":$score,"repository":"$repository","recommendation":$recommendation}"""
        }
        return """{"schema_version":$schemaVersion,"generated_at":"$generatedAt","plugins":$plugins,"periods":$schedule}"""
    }

    private fun client(
        mirror: String = "",
        status: () -> Int = { 200 },
        body: () -> String = { stats() },
        onRequest: (Request) -> Unit = {}
    ): PluginIndexClient {
        val context = mockk<Context>()
        every { context.filesDir } returns temp.root
        every { context.cacheDir } returns temp.root
        val mirrorLookup = object : GitHubMirrorLookup {
            override val mirror = flowOf(mirror)
        }
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            onRequest(request)
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(status())
                .message("test response")
                .body(body().toResponseBody())
                .build()
        }.build()
        return PluginIndexClient(context, http, mirrorLookup, GitHubApi(NoToken))
    }
}
