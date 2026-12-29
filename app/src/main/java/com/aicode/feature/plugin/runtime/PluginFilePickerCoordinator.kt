package com.aicode.feature.plugin.runtime

import android.net.Uri
import com.aicode.feature.plugin.domain.PluginHostException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 插件文件选择器的宿主协调器：插件侧 [pick] 挂起等待结果，
 * 根界面的 [com.aicode.feature.plugin.presentation.PluginFilePickerHost] 观察 [pending] 拉起系统选择器并回传 URI。
 */
@Singleton
class PluginFilePickerCoordinator @Inject constructor() {

    class Request internal constructor(
        val id: String,
        val mimeTypes: List<String>,
        val multiple: Boolean
    ) {
        internal val result = CompletableDeferred<List<Uri>>()
        internal val launched = AtomicBoolean(false)
    }

    private val lock = Any()
    private val _pending = MutableStateFlow<Request?>(null)
    val pending: StateFlow<Request?> = _pending.asStateFlow()

    /** 发起一次选择并挂起等待；用户取消返回空列表，超时或无界面时抛 [PluginHostException]。 */
    suspend fun pick(mimeTypes: List<String>, multiple: Boolean): List<Uri> {
        val request = Request(UUID.randomUUID().toString(), mimeTypes, multiple)
        synchronized(lock) {
            if (_pending.value != null) {
                throw PluginHostException("FILE_PICKER_BUSY", "another file picker is already open")
            }
            _pending.value = request
        }
        return try {
            withTimeoutOrNull(PICK_TIMEOUT_MS) { request.result.await() }
                ?: throw PluginHostException("FILE_PICKER_TIMEOUT", "file picker timed out")
        } finally {
            synchronized(lock) {
                if (_pending.value === request) _pending.value = null
            }
        }
    }

    /** 界面取走尚未拉起的请求；同一请求只返回一次（界面重建时不重复弹出选择器）。 */
    fun takeForLaunch(id: String): Request? {
        val request = synchronized(lock) { _pending.value } ?: return null
        if (request.id != id) return null
        return if (request.launched.compareAndSet(false, true)) request else null
    }

    /** 系统选择器返回结果；空列表表示用户取消。 */
    fun deliver(uris: List<Uri>) {
        val request = synchronized(lock) { _pending.value } ?: return
        request.result.complete(uris)
    }

    /** 选择器无法拉起。 */
    fun fail(code: String, message: String) {
        val request = synchronized(lock) { _pending.value } ?: return
        request.result.completeExceptionally(PluginHostException(code, message))
    }

    private companion object {
        const val PICK_TIMEOUT_MS = 120_000L
    }
}
