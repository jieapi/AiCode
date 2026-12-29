package com.aicode.core.util

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/**
 * 取消路径上的收尾执行：未取消时在 [NonCancellable] 下挂起执行，已取消时就地阻塞执行。
 *
 * 已取消的协程在 finally / catch 里再做 `withContext` 挂起，恢复点会被调度器用
 * JobCancellationException 覆盖并重新进入状态机；ART 解释执行时带着未消化的异常解析类型，
 * 触发 `AssertNoPendingException` 直接 abort（debug 包必现）。
 */
suspend fun runCancellationSafeTail(block: suspend () -> Unit) {
    if (currentCoroutineContext().isActive) {
        withContext(NonCancellable) { block() }
    } else {
        runBlocking(NonCancellable) { block() }
    }
}
