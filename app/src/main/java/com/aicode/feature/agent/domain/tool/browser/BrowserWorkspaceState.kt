package com.aicode.feature.agent.domain.tool.browser

import com.aicode.feature.workspace.domain.model.WorkspaceRef
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll

class BrowserWorkspaceToken internal constructor(internal val workspaceRef: WorkspaceRef? = null)

internal class StaleBrowserWorkspaceException : CancellationException("Browser workspace changed")

@Singleton
class BrowserWorkspaceState @Inject constructor() {
    internal val lock = Any()
    private val _token = MutableStateFlow<BrowserWorkspaceToken?>(BrowserWorkspaceToken())
    internal val token = _token.asStateFlow()
    private val _backendChanges = MutableStateFlow(0L)
    internal val backendChanges = _backendChanges.asStateFlow()
    internal var backendGeneration = 0L
        private set
    private val operations = mutableSetOf<Job>()
    private var cleanupPending = false
    private var clearTabs: (suspend () -> Unit)? = null

    internal fun changeBackend(publish: () -> Unit) = synchronized(lock) {
        invalidate()
        backendGeneration++
        publish()
        _backendChanges.value = backendGeneration
    }

    internal fun invalidate() = synchronized(lock) {
        if (_token.value != null) {
            cleanupPending = true
            _token.value = null
        }
    }

    internal fun activate(ref: WorkspaceRef?) = synchronized(lock) {
        check(!cleanupPending)
        if (_token.value == null) _token.value = BrowserWorkspaceToken(ref)
    }

    internal fun registerTabCleanup(clear: suspend () -> Unit) = synchronized(lock) {
        clearTabs = clear
    }

    internal suspend fun drainAndClear() {
        val jobs = synchronized(lock) {
            if (!cleanupPending) return
            operations.toList()
        }
        jobs.forEach { it.cancel(StaleBrowserWorkspaceException()) }
        jobs.joinAll()
        synchronized(lock) { clearTabs }?.invoke()
        synchronized(lock) { cleanupPending = false }
    }

    internal fun requireCurrent(expected: BrowserWorkspaceToken?) {
        if (!isCurrent(expected)) throw StaleBrowserWorkspaceException()
    }

    internal fun isCurrent(expected: BrowserWorkspaceToken?): Boolean =
        expected != null && token.value === expected

    internal suspend fun <T> withOperation(expected: BrowserWorkspaceToken?, block: suspend () -> T): T = coroutineScope {
        val job = coroutineContext.job
        synchronized(lock) {
            requireCurrent(expected)
            operations.add(job)
        }
        // Keep the operation registered until its structured children and cancellation cleanup finish.
        job.invokeOnCompletion { synchronized(lock) { operations.remove(job) } }
        block().also { requireCurrent(expected) }
    }
}
