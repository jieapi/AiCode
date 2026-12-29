package com.aicode.core.util

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertTrue
import org.junit.Test

class CancellationSafeTailTest {

    @Test
    fun runsBlockWhenCoroutineActive() = runBlocking {
        var ran = false
        runCancellationSafeTail { ran = true }
        assertTrue(ran)
    }

    @Test
    fun runsBlockWhenCoroutineAlreadyCancelled() = runBlocking {
        var ran = false
        val job = launch {
            try {
                awaitCancellation()
            } finally {
                runCancellationSafeTail { ran = true }
            }
        }
        yield()
        job.cancelAndJoin()
        assertTrue(ran)
    }
}
