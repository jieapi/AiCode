package com.aicode.feature.settings.data.repository

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import com.aicode.core.datastore.preferencesCorruptionHandler
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.screenOnDataStore by preferencesDataStore(
    name = "screen_on_prefs",
    corruptionHandler = preferencesCorruptionHandler
)

/**
 * 持久化「屏幕常亮」开关。默认关闭。
 *
 * When enabled, [com.aicode.MainActivity] listens to this switch and the AI run state, adding
 * [android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON] only while a conversation is running.
 * The flag only constrains the screen while the app is in the foreground and is dropped by the system
 * in the background, so unlike a wake lock it needs no manual release.
 * DataStore usage matches [KeepaliveSettingsRepository].
 */
@Singleton
class ScreenOnSettingsRepository @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    private companion object {
        val ENABLED_KEY = booleanPreferencesKey("screen_on_enabled")
    }

    /** 当前持久化的开关流；未设置时回退到 false（默认关闭，需手动开启）。 */
    val enabledFlow: Flow<Boolean> = context.screenOnDataStore.data.map { it[ENABLED_KEY] ?: false }

    /** 写入开关。窗口标志的增删由 [com.aicode.MainActivity] 监听本流统一完成。 */
    suspend fun setEnabled(enabled: Boolean) {
        context.screenOnDataStore.edit { it[ENABLED_KEY] = enabled }
    }

    /** 备份快照：当前屏幕常亮开关是否开启。 */
    suspend fun snapshot(): Boolean = enabledFlow.first()

    /** 从备份还原屏幕常亮开关。 */
    suspend fun restore(enabled: Boolean) = setEnabled(enabled)
}
