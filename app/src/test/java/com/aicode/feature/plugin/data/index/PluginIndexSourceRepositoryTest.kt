package com.aicode.feature.plugin.data.index

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 插件索引来源的持久化保护。
 *
 * 回归点：`sources_json` 解析失败曾被当成空列表写回，进商店页自动打的 `markFetched` 会把用户自定义源清空。
 * 现在读不出来就不写；正常数据照常更新。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
class PluginIndexSourceRepositoryTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun `解析失败的存储不被 markFetched 覆盖，合法数据照常更新`() = runTest {
        // DataStore 委托是进程级单例，多个用例共用同一文件，故串在一个方法里按顺序断言。
        val repo = PluginIndexSourceRepository(context)

        val broken = "{not json"
        context.pluginIndexDataStore.edit { it[PluginIndexSourceRepository.KEY] = broken }
        repo.markFetched(PluginIndexDefaults.OFFICIAL_ID, 1L)
        repo.setCustomSources(listOf("https://mirror.example.com/index.json"))
        assertEquals(broken, context.pluginIndexDataStore.data.first()[PluginIndexSourceRepository.KEY])

        context.pluginIndexDataStore.edit { it.remove(PluginIndexSourceRepository.KEY) }
        repo.setCustomSources(listOf("https://mirror.example.com/index.json"))
        val stored = context.pluginIndexDataStore.data.first()[PluginIndexSourceRepository.KEY]
        assertTrue(stored != null && stored != broken)
        val custom = repo.sources.first().filterNot { it.official }
        assertEquals(listOf("https://mirror.example.com/index.json"), custom.map { it.indexUrl })

        repo.markFetched(custom.single().id, 42L)
        assertEquals(42L, repo.sources.first().first { it.indexUrl == custom.single().indexUrl }.lastFetchedAt)
    }
}
