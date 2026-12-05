package com.aicode.feature.editor.domain.lsp

import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 纯 JVM 的 Process 替身：client 侧 stdin/stdout/stderr 都是管道，
 * 测试 server 直接读写管道，不启动任何外部进程。
 */
class FakeLspProcess : Process() {

    private val toClient = PipedOutputStream()
    private val fromClient = PipedOutputStream()
    private val stderrOut = PipedOutputStream()
    private val clientIn = PipedInputStream(toClient, 256 * 1024)
    private val clientErr = PipedInputStream(stderrOut, 64 * 1024)
    val serverIn = PipedInputStream(fromClient, 256 * 1024)
    val serverOut = toClient
    val serverErr = stderrOut

    private val exited = AtomicBoolean(false)
    private val exitLatch = CountDownLatch(1)
    private val writeBlocked = AtomicBoolean(false)
    private val writerBlockedLatch = CountDownLatch(1)
    private val releaseWrites = CountDownLatch(1)

    private val gatedClientOutput = object : OutputStream() {
        override fun write(byte: Int) {
            awaitWriteGate()
            fromClient.write(byte)
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            awaitWriteGate()
            fromClient.write(buffer, offset, length)
        }

        override fun flush() {
            awaitWriteGate()
            fromClient.flush()
        }

        override fun close() {
            releaseWrites.countDown()
            runCatching { fromClient.close() }
        }
    }

    override fun getInputStream(): InputStream = clientIn

    override fun getOutputStream(): OutputStream = gatedClientOutput

    override fun getErrorStream(): InputStream = clientErr

    fun blockClientWrites() {
        writeBlocked.set(true)
    }

    fun releaseClientWrites() {
        writeBlocked.set(false)
        releaseWrites.countDown()
    }

    fun awaitClientWriteBlocked(timeoutMs: Long = 2_000): Boolean =
        writerBlockedLatch.await(timeoutMs, TimeUnit.MILLISECONDS)

    private fun awaitWriteGate() {
        if (!writeBlocked.get()) return
        writerBlockedLatch.countDown()
        releaseWrites.await()
    }

    override fun waitFor(): Int {
        exitLatch.await()
        return 0
    }

    override fun waitFor(timeout: Long, unit: TimeUnit): Boolean =
        exitLatch.await(timeout, unit)

    override fun exitValue(): Int =
        if (exited.get()) 0 else throw IllegalThreadStateException("still running")

    override fun destroy() {
        releaseClientWrites()
        markExited()
        runCatching { fromClient.close() }
    }

    override fun destroyForcibly(): Process {
        destroy()
        return this
    }

    override fun isAlive(): Boolean = !exited.get()

    fun markExited() {
        if (exited.compareAndSet(false, true)) exitLatch.countDown()
    }

    fun closeServerSide() {
        releaseClientWrites()
        runCatching { serverIn.close() }
        runCatching { serverOut.close() }
        runCatching { serverErr.close() }
        runCatching { fromClient.close() }
        runCatching { stderrOut.close() }
        runCatching { toClient.close() }
        runCatching { clientIn.close() }
        runCatching { clientErr.close() }
    }
}

class FakeLspServer(val process: FakeLspProcess) {

    private val reader = LspFrameReader(process.serverIn)
    private val writeLock = Any()
    private val messages = CopyOnWriteArrayList<JsonObject>()

    @Volatile
    var handlerFailure: Throwable? = null

    fun start(scope: CoroutineScope, handler: suspend (JsonObject) -> Unit): Job {
        return scope.launch(Dispatchers.IO) {
            try {
                while (true) {
                    val body = reader.readFrame() ?: break
                    val message = decodeLspMessage(body)
                    messages += message
                    try {
                        handler(message)
                    } catch (t: Throwable) {
                        handlerFailure = t
                    }
                }
            } catch (_: Throwable) {
                // 管道关闭或测试主动关闭 stdout 都会走到这里。
            }
        }
    }

    fun send(message: JsonObject) {
        synchronized(writeLock) {
            writeLspFrame(process.serverOut, message)
        }
    }

    fun sendRaw(bytes: ByteArray) {
        synchronized(writeLock) {
            process.serverOut.write(bytes)
            process.serverOut.flush()
        }
    }

    fun notify(method: String, params: JsonObject?) {
        send(
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("method", method)
                if (params != null) put("params", params)
            }
        )
    }

    fun request(id: Int, method: String, params: JsonObject?) {
        send(
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                put("method", method)
                if (params != null) put("params", params)
            }
        )
    }

    fun respond(id: JsonElement?, result: JsonElement) {
        send(
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id ?: JsonNull)
                put("result", result)
            }
        )
    }

    fun respondError(id: JsonElement?, code: Int, message: String) {
        send(
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id ?: JsonNull)
                put("error", buildJsonObject {
                    put("code", code)
                    put("message", message)
                })
            }
        )
    }

    fun closeStdout() {
        runCatching { process.serverOut.close() }
    }

    fun snapshot(): List<JsonObject> = messages.toList()

    suspend fun awaitMessage(
        timeoutMs: Long = 3_000,
        predicate: (JsonObject) -> Boolean
    ): JsonObject = try {
        withTimeout(timeoutMs) {
            while (true) {
                messages.firstOrNull(predicate)?.let { return@withTimeout it }
                delay(5)
            }
            @Suppress("UNREACHABLE_CODE")
            error("unreachable")
        }
    } catch (e: TimeoutCancellationException) {
        val seen = messages.joinToString { message ->
            message.string("method") ?: "response(${message["id"]}): $message"
        }
        throw AssertionError("等待 LSP 消息超时; 已收到: [$seen]", e)
    }

    suspend fun awaitMethod(method: String, timeoutMs: Long = 3_000): JsonObject =
        awaitMessage(timeoutMs) { it.string("method") == method }

    suspend fun awaitResponse(id: Int, timeoutMs: Long = 3_000): JsonObject =
        awaitMessage(timeoutMs) { message ->
            message.string("method") == null &&
                (message["id"] as? kotlinx.serialization.json.JsonPrimitive)?.content == id.toString()
        }
}