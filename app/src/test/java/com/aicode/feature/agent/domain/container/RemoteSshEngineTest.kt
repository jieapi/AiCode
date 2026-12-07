package com.aicode.feature.agent.domain.container

import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.InterruptedIOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import net.schmizz.sshj.connection.channel.direct.Session
import net.schmizz.sshj.connection.channel.direct.Signal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class RemoteSshEngineTest {

    private val connection = mockk<RemoteSshConnection>(relaxed = true)

    @Before
    fun setUp() {
        every { connection.isConnected() } returns true
    }

    @Test
    fun normalOutputEmitsLinesThenExit() {
        every { connection.startExecSession(any()) } returns outputSession("hello\nworld\n", 0)

        runBlocking {
            val events = RemoteSshEngine(connection)
                .runCommandStream("echo hello", null, 5_000)
                .toList()

            assertEquals(
                listOf(
                    CommandEvent.Line("hello"),
                    CommandEvent.Line("world"),
                    CommandEvent.Exit(0)
                ),
                events
            )
        }
    }

    @Test
    fun cancelSilentCommandReturnsQuicklyAndNextCommandRunsOnSameConnection() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val silent = silentSession(entered, release, closed)
        every { connection.startExecSession(any()) } returnsMany listOf(silent, outputSession("done\n", 0))
        val engine = RemoteSshEngine(connection)

        runBlocking {
            val job = launch(Dispatchers.IO) {
                engine.runCommandStream("sleep 60", null, 60_000).collect { }
            }
            var cancelled = false
            try {
                assertTrue("stdout read did not start", entered.await(3, TimeUnit.SECONDS))
                cancelled = withTimeoutOrNull(3_000) { job.cancelAndJoin(); true } ?: false
            } finally {
                release.countDown()
                withTimeoutOrNull(3_000) { job.cancelAndJoin() }
            }

            assertTrue("cancelAndJoin did not finish within 3s", cancelled)
            assertTrue("session close was not attempted", closed.await(3, TimeUnit.SECONDS))
            assertFalse("collection job is still active after cancel", job.isActive)

            val next = engine.runCommandStream("echo done", null, 5_000).toList()
            assertEquals(
                listOf(CommandEvent.Line("done"), CommandEvent.Exit(0)),
                next
            )
            verify(exactly = 2) { connection.startExecSession(any()) }
            verify(exactly = 1) { silent.signal(Signal.TERM) }
            coVerify(exactly = 0) { connection.disconnect() }
        }
    }

    @Test
    fun cancelsWhileWaitingForCapturedStderr() = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val session = outputSession("partial\n", 0)
        every { session.errorStream } returns BlockingInputStream(entered, release)
        every { connection.startExecSession(any()) } returns session
        val job = launch(Dispatchers.IO) {
            RemoteSshEngine(connection).runCommandSyncIfReady("sleep 60", null, 60_000)
        }
        try {
            assertTrue("stderr read did not start", entered.await(3, TimeUnit.SECONDS))
            assertTrue(withTimeoutOrNull(3_000) { job.cancelAndJoin(); true } ?: false)
            verify(exactly = 1) { session.signal(Signal.TERM) }
            verify(exactly = 1) { session.close() }
        } finally {
            release.countDown()
            job.cancelAndJoin()
        }
    }

    @Test
    fun timeoutEmitsExitNullEvenWhenCloseBlocks() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val closed = CountDownLatch(1)
        every { connection.startExecSession(any()) } returns silentSession(entered, release, closed)
        val engine = RemoteSshEngine(connection)
        val events = CopyOnWriteArrayList<CommandEvent>()

        runBlocking {
            val job = launch(Dispatchers.IO) {
                engine.runCommandStream("sleep 60", null, 200).collect { events += it }
            }
            try {
                assertTrue("stdout read did not start", entered.await(3, TimeUnit.SECONDS))
                assertTrue(
                    "timeout did not finish while close handshake blocks",
                    withTimeoutOrNull(3_000) { job.join(); true } ?: false
                )
            } finally {
                release.countDown()
                withTimeoutOrNull(3_000) { job.cancelAndJoin() }
            }

            assertTrue("session close was not attempted", closed.await(3, TimeUnit.SECONDS))
            assertTrue(
                "missing timeout notice: $events",
                events.any { it is CommandEvent.Line && it.text.contains("超时") }
            )
            assertEquals(CommandEvent.Exit(null), events.last())
            coVerify(exactly = 0) { connection.disconnect() }
        }
    }

    private fun outputSession(output: String, status: Int): Session.Command {
        val session = mockk<Session.Command>(relaxed = true)
        every { session.isOpen } returns true
        every { session.exitStatus } returns status
        every { session.inputStream } returns ByteArrayInputStream(output.toByteArray())
        every { session.errorStream } returns ByteArrayInputStream(ByteArray(0))
        return session
    }

    private fun silentSession(
        entered: CountDownLatch,
        release: CountDownLatch,
        closed: CountDownLatch
    ): Session.Command {
        val session = mockk<Session.Command>(relaxed = true)
        every { session.isOpen } returns true
        every { session.exitStatus } returns null
        every { session.inputStream } returns BlockingInputStream(entered, release)
        every { session.errorStream } returns ByteArrayInputStream(ByteArray(0))
        every { session.close() } answers {
            closed.countDown()
            awaitOrInterrupt(release)
        }
        return session
    }

    /** stdout 永久阻塞，只有线程被中断时才返回（抛出 [InterruptedIOException]）。 */
    private class BlockingInputStream(
        private val entered: CountDownLatch,
        private val release: CountDownLatch
    ) : InputStream() {
        override fun read(): Int = blockingRead()

        override fun read(b: ByteArray, off: Int, len: Int): Int = blockingRead()

        private fun blockingRead(): Int {
            entered.countDown()
            awaitOrInterrupt(release)
            return -1
        }
    }
}

/** 模拟 close 握手：阻塞到 latch 释放，可被线程中断打断。 */
private fun awaitOrInterrupt(latch: CountDownLatch) {
    try {
        latch.await()
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        throw InterruptedIOException("interrupted")
    }
}