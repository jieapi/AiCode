package com.aicode.feature.editor.domain.lsp

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LspClientTest {

    @Test
    fun initializeDeclaresOnlyUtf16AndStaticReadOnlyCapabilities() = runClient { server, client ->
        val initialize = server.awaitMethod("initialize")
        val params = initialize.objectOrNull("params")!!
        val capabilities = params.objectOrNull("capabilities")!!
        val workspace = capabilities.objectOrNull("workspace")!!

        assertEquals(JsonPrimitive(true), workspace["workspaceFolders"])
        assertEquals(true, (workspace["configuration"] as JsonPrimitive).boolean)
        assertEquals(false, (workspace["applyEdit"] as JsonPrimitive).boolean)
        assertEquals(false, workspace.objectOrNull("executeCommand")!!.boolean("dynamicRegistration"))

        val textDocument = capabilities.objectOrNull("textDocument")!!
        assertEquals(false, textDocument.objectOrNull("diagnostic")!!.boolean("dynamicRegistration"))
        assertEquals(false, textDocument.objectOrNull("completion")!!.boolean("dynamicRegistration"))
        assertEquals(
            true,
            textDocument.objectOrNull("completion")!!
                .objectOrNull("completionItem")!!.boolean("insertReplaceSupport")
        )
        val positionEncodings = capabilities.objectOrNull("general")!!
            .arrayOrNull("positionEncodings")!!
            .map { it.jsonPrimitive.content }
        assertEquals(listOf("utf-16"), positionEncodings)

        assertEquals("test", params.arrayOrNull("workspaceFolders")!![0].jsonObject.string("name"))
        assertTrue(workspace["workspaceFolders"] is JsonPrimitive)
        assertTrue(client.capabilities.completion)
        assertTrue(client.capabilities.hover)
        assertTrue(client.capabilities.definition)
        assertTrue(client.capabilities.pullDiagnostics)
        assertEquals(setOf(".", ":"), client.capabilities.completionTriggers)
        server.awaitMethod("initialized")
    }

    @Test
    fun explicitNonUtf16PositionEncodingFailsInitialization() = runBlocking {
        val process = FakeLspProcess()
        val server = FakeLspServer(process)
        val job = server.start(this) { message ->
            if (message.string("method") == "initialize") {
                server.respond(
                    message["id"],
                    buildJsonObject {
                        put("capabilities", buildJsonObject { put("positionEncoding", "utf-8") })
                    }
                )
            }
        }
        try {
            val error = runCatching {
                withTimeout(5_000) { LspClient.start(process, ROOT_URI, "test") }
            }.exceptionOrNull()
            assertTrue(error is LspException)
            assertTrue(error!!.message!!.contains("positionEncoding"))
            assertTrue(process.waitFor(2, TimeUnit.SECONDS))
        } finally {
            job.cancelAndJoin()
            process.closeServerSide()
        }
    }

    @Test
    fun initializeWithoutCapabilitiesFailsInsteadOfBecomingReady() = runBlocking {
        val process = FakeLspProcess()
        val server = FakeLspServer(process)
        val job = server.start(this) { message ->
            if (message.string("method") == "initialize") {
                server.respond(message["id"], buildJsonObject { })
            }
        }
        try {
            val error = runCatching {
                withTimeout(5_000) { LspClient.start(process, ROOT_URI, "test") }
            }.exceptionOrNull()
            assertTrue(error is LspException)
            assertTrue(error!!.message!!.contains("capabilities"))
            assertTrue(process.waitFor(2, TimeUnit.SECONDS))
        } finally {
            job.cancelAndJoin()
            process.closeServerSide()
        }
    }

    @Test
    fun incrementalSyncIsOrderedBeforeRequestsAndVersionsGrowAcrossReopen() = runClient(
        onMessage = { server, message ->
            if (message.string("method") == "textDocument/completion") {
                server.respond(message["id"], JsonArray(emptyList()))
            }
        }
    ) { server, client ->
        val v1 = client.open(DOC_URI, "kotlin", "fun main() {}\n")
        val v2 = client.change(DOC_URI, "fun main() { println(1) }\n")
        assertEquals(1, v1)
        assertTrue(v2 > v1)

        val didOpen = server.awaitMethod("textDocument/didOpen")
        assertEquals(v1, didOpen.objectOrNull("params")!!.objectOrNull("textDocument")!!.int("version"))
        assertEquals(
            "fun main() {}\n",
            didOpen.objectOrNull("params")!!.objectOrNull("textDocument")!!.string("text")
        )

        val didChange = server.awaitMethod("textDocument/didChange")
        val changeParams = didChange.objectOrNull("params")!!
        assertEquals(v2, changeParams.objectOrNull("textDocument")!!.int("version"))
        val change = changeParams.arrayOrNull("contentChanges")!![0].jsonObject
        assertNotNull(change.objectOrNull("range"))
        assertEquals(" println(1) ", change.string("text"))

        val completion = async { client.complete(DOC_URI, LspPosition(0, 11)) }
        server.awaitMethod("textDocument/completion")
        assertTrue(completion.await().isEmpty())

        val methods = server.snapshot().mapNotNull { it.string("method") }
        assertTrue(methods.indexOf("textDocument/didChange") < methods.indexOf("textDocument/completion"))

        client.closeDocument(DOC_URI)
        server.awaitMethod("textDocument/didClose")
        val v3 = client.open(DOC_URI, "kotlin", "again")
        assertTrue(v3 > v2)
    }

    @Test
    fun fullSyncSendsWholeTextWithoutRange() = runClient(
        capabilities = defaultCapabilities(
            sync = buildJsonObject {
                put("openClose", true)
                put("change", 1)
                put("save", true)
            }
        )
    ) { server, client ->
        client.open(DOC_URI, "kotlin", "old")
        client.change(DOC_URI, "new 😀")
        server.awaitMethod("textDocument/didOpen")
        val change = server.awaitMethod("textDocument/didChange")
            .objectOrNull("params")!!.arrayOrNull("contentChanges")!![0].jsonObject
        assertNull(change["range"])
        assertEquals("new 😀", change.string("text"))
    }

    @Test
    fun saveCarriesExactSnapshotOnlyWhenServerRequestsText() = runClient { server, client ->
        val version = client.open(DOC_URI, "kotlin", "editor text")
        client.save(DOC_URI, "saved 😀 snapshot")
        val saved = server.awaitMethod("textDocument/didSave")
            .objectOrNull("params")!!
        assertEquals("saved 😀 snapshot", saved.string("text"))
        assertEquals(version + 1, client.change(DOC_URI, "changed"))
    }

    @Test
    fun saveOmitsTextWhenIncludeTextIsFalse() = runClient(
        capabilities = defaultCapabilities(
            sync = buildJsonObject {
                put("openClose", true)
                put("change", 2)
                put("save", true)
            }
        )
    ) { server, client ->
        client.open(DOC_URI, "kotlin", "text")
        client.save(DOC_URI, "saved")
        val saved = server.awaitMethod("textDocument/didSave").objectOrNull("params")!!
        assertNull(saved["text"])
    }

    @Test
    fun completionParsesPlainInsertReplaceListDefaultsAndSkipsSnippets() {
        val calls = AtomicInteger()
        val replaceRange = range(0, 0, 0, 12)
        val insertRange = range(0, 0, 0, 3)
        val listResult = buildJsonObject {
            put("isIncomplete", false)
            putJsonObject("itemDefaults") {
                put("insertText", "defaultText")
                put("insertTextFormat", 1)
                put("editRange", range(0, 0, 0, 1))
            }
            putJsonArray("items") {
                add(buildJsonObject {
                    put("label", "default")
                    put("detail", "default detail")
                    put("sortText", "1")
                })
                add(buildJsonObject {
                    put("label", "explicit")
                    put("insertText", "explicitText")
                })
                add(buildJsonObject {
                    put("label", "replace")
                    put("textEdit", buildJsonObject {
                        put("newText", "replacement")
                        put("insert", insertRange)
                        put("replace", replaceRange)
                    })
                    putJsonArray("additionalTextEdits") {
                        add(buildJsonObject {
                            put("range", range(1, 0, 1, 2))
                            put("newText", "extra")
                        })
                    }
                })
                add(buildJsonObject {
                    put("label", "snippet")
                    put("insertTextFormat", 2)
                    put("insertText", "\${1:wrong}")
                })
                add(buildJsonObject {
                    put("label", "commandItem")
                    put("insertText", "commandText")
                    put("command", buildJsonObject {
                        put("title", "run")
                        put("command", "should.not.run")
                    })
                })
            }
        }
        val arrayResult = buildJsonArray {
            add(buildJsonObject {
                put("label", "arrayItem")
                put("insertText", "arrayText")
            })
        }

        runClient(onMessage = { server, message ->
            if (message.string("method") == "textDocument/completion") {
                val call = calls.incrementAndGet()
                server.respond(message["id"], if (call == 1) listResult else arrayResult)
            }
        }) { _, client ->
            client.open(DOC_URI, "kotlin", "text")
            val first = client.complete(DOC_URI, LspPosition(0, 1))
            assertEquals(4, first.size)
            val byLabel = first.associateBy { it.label }

            val default = byLabel.getValue("default")
            assertEquals("defaultText", default.insertText)
            assertEquals("defaultText", default.textEdit!!.newText)
            assertEquals(LspPosition(0, 1), default.textEdit!!.range.end)
            assertEquals("default detail", default.detail)
            assertEquals("1", default.sortText)

            val explicit = byLabel.getValue("explicit")
            assertEquals("explicitText", explicit.insertText)
            assertEquals("explicitText", explicit.textEdit!!.newText)

            val replace = byLabel.getValue("replace")
            assertEquals("replacement", replace.textEdit!!.newText)
            assertEquals(LspPosition(0, 12), replace.textEdit!!.range.end)
            assertEquals(1, replace.additionalTextEdits.size)
            assertEquals("extra", replace.additionalTextEdits[0].newText)
            assertNull(replace.insertText)

            assertFalse(byLabel.containsKey("snippet"))
            assertEquals("commandText", byLabel.getValue("commandItem").insertText)

            val second = client.complete(DOC_URI, LspPosition(0, 2), ".")
            assertEquals(listOf("arrayItem"), second.map { it.label })
        }
    }

    @Test
    fun hoverUsesPlainTextAndDefinitionParsesLocationsAndLinks() = runClient(
        onMessage = { server, message ->
            when (message.string("method")) {
                "textDocument/hover" -> server.respond(
                    message["id"],
                    buildJsonObject {
                        put("contents", buildJsonObject {
                            put("kind", "plaintext")
                            put("value", "hover text")
                        })
                    }
                )
                "textDocument/definition" -> server.respond(
                    message["id"],
                    buildJsonArray {
                        add(buildJsonObject {
                            put("uri", "file:///workspace/def.kt")
                            put("range", range(1, 2, 1, 8))
                        })
                        add(buildJsonObject {
                            put("targetUri", "file:///workspace/link.kt")
                            put("targetRange", range(2, 0, 4, 0))
                            put("targetSelectionRange", range(2, 1, 2, 3))
                        })
                    }
                )
            }
        }
    ) { _, client ->
        client.open(DOC_URI, "kotlin", "text")
        assertEquals("hover text", client.hover(DOC_URI, LspPosition(0, 0)))
        val locations = client.definition(DOC_URI, LspPosition(0, 0))
        assertEquals(2, locations.size)
        assertEquals("file:///workspace/def.kt", locations[0].uri)
        assertEquals(LspRange(LspPosition(1, 2), LspPosition(1, 8)), locations[0].range)
        assertEquals("file:///workspace/link.kt", locations[1].uri)
        assertEquals(LspRange(LspPosition(2, 1), LspPosition(2, 3)), locations[1].range)
    }

    @Test
    fun diagnosticsPushCarriesVersionAndRefreshIsARequest() = runClient { server, client ->
        client.open(DOC_URI, "kotlin", "text")
        val push = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(3_000) { client.diagnostics.first() }
        }
        server.notify(
            "textDocument/publishDiagnostics",
            buildJsonObject {
                put("uri", DOC_URI)
                put("version", 7)
                putJsonArray("diagnostics") {
                    add(buildJsonObject {
                        put("range", range(0, 0, 0, 2))
                        put("severity", 1)
                        put("message", "push error")
                        put("source", "test")
                        put("code", 42)
                    })
                }
            }
        )
        val diagnostics = push.await()
        assertEquals(DOC_URI, diagnostics.uri)
        assertEquals(7, diagnostics.version)
        assertEquals(1, diagnostics.items.size)
        assertEquals("push error", diagnostics.items[0].message)
        assertEquals("42", diagnostics.items[0].code)

        val refresh = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(3_000) { client.diagnosticRefresh.first { it > 0 } }
        }
        server.request(900, "workspace/diagnostic/refresh", null)
        val response = server.awaitResponse(900)
        assertTrue(response["result"] is JsonNull)
        assertTrue(refresh.await() > 0)
    }

    @Test
    fun pullDiagnosticsUsesResultIdAndRefreshInvalidatesIt() {
        val calls = AtomicInteger()
        val requests = CopyOnWriteArrayList<JsonObject>()
        runClient(onMessage = { server, message ->
            if (message.string("method") == "textDocument/diagnostic") {
                requests += message
                when (calls.incrementAndGet()) {
                    1 -> server.respond(message["id"], fullDiagnosticReport("r1", "first"))
                    2 -> server.respond(
                        message["id"],
                        buildJsonObject {
                            put("kind", "unchanged")
                            put("resultId", "r1")
                        }
                    )
                    else -> server.respond(message["id"], fullDiagnosticReport("r2", "refreshed"))
                }
            }
        }) { server, client ->
            client.open(DOC_URI, "kotlin", "text")
            val first = client.pullDiagnostics(DOC_URI)
            assertEquals(listOf("first"), first!!.map { it.message })
            assertNull(client.pullDiagnostics(DOC_URI))

            val refresh = async(start = CoroutineStart.UNDISPATCHED) {
                withTimeout(3_000) { client.diagnosticRefresh.first { it > 0 } }
            }
            server.request(901, "workspace/diagnostic/refresh", null)
            server.awaitResponse(901)
            refresh.await()

            val third = client.pullDiagnostics(DOC_URI)
            assertEquals(listOf("refreshed"), third!!.map { it.message })
            assertEquals(3, requests.size)
            assertNull(requests[0].objectOrNull("params")!!["previousResultId"])
            assertEquals("r1", requests[1].objectOrNull("params")!!.string("previousResultId"))
            assertNull(requests[2].objectOrNull("params")!!["previousResultId"])
        }
    }

    @Test
    fun workspaceConfigurationFoldersAndApplyEditAreHandledSafely() {
        val settings = buildJsonObject {
            putJsonObject("ty") {
                put("enabled", true)
                putJsonObject("nested") { put("x", 1) }
            }
            put("other", "value")
        }
        runClient(settings = settings) { server, client ->
            client.open(DOC_URI, "kotlin", "text")
            server.request(
                1_001,
                "workspace/configuration",
                buildJsonObject {
                    putJsonArray("items") {
                        add(buildJsonObject { put("section", "ty") })
                        add(buildJsonObject { put("section", "ty.nested") })
                        add(buildJsonObject { })
                        add(buildJsonObject {
                            put("section", "ty")
                            put("scopeUri", "file:///not-this-workspace")
                        })
                        add(buildJsonObject {
                            put("section", "ty")
                            put("scopeUri", ROOT_URI)
                        })
                        add(buildJsonObject {
                            put("section", "ty")
                            put("scopeUri", DOC_URI)
                        })
                    }
                }
            )
            val configuration = server.awaitResponse(1_001)["result"]!!.jsonArray
            assertEquals(settings.objectOrNull("ty"), configuration[0])
            assertEquals(
                settings.objectOrNull("ty")!!.objectOrNull("nested"),
                configuration[1]
            )
            assertEquals(settings, configuration[2])
            assertTrue(configuration[3] is JsonNull)
            assertEquals(settings.objectOrNull("ty"), configuration[4])
            assertEquals(settings.objectOrNull("ty"), configuration[5])

            server.request(1_002, "workspace/workspaceFolders", null)
            val folders = server.awaitResponse(1_002)["result"]!!.jsonArray
            assertEquals(ROOT_URI, folders[0].jsonObject.string("uri"))
            assertEquals("test", folders[0].jsonObject.string("name"))

            server.request(1_003, "workspace/applyEdit", buildJsonObject { })
            val applyResult = server.awaitResponse(1_003)["result"]!!.jsonObject
            assertEquals(false, (applyResult["applied"] as JsonPrimitive).boolean)
            assertNotNull(applyResult.string("failureReason"))

            server.request(1_004, "workspace/executeCommand", buildJsonObject { })
            val error = server.awaitResponse(1_004)["error"]!!.jsonObject
            assertEquals(-32601, error.int("code"))
        }
    }

    @Test
    fun closingDocumentClearsPendingAndSendsCancel() = runClient { server, client ->
        client.open(DOC_URI, "kotlin", "text")
        val pending = async { runCatching { client.complete(DOC_URI, LspPosition(0, 0)) } }
        val completion = server.awaitMethod("textDocument/completion")

        client.closeDocument(DOC_URI)
        val failure = pending.await().exceptionOrNull()
        assertTrue(failure is LspException)

        val cancel = server.awaitMethod("\$/cancelRequest")
        assertEquals(
            completion["id"]!!.jsonPrimitive.content,
            cancel.objectOrNull("params")!!["id"]!!.jsonPrimitive.content
        )
    }

    @Test
    fun callerCancellationSendsCancelWithoutWaitingForResponse() = runClient { server, client ->
        client.open(DOC_URI, "kotlin", "text")
        val job = launch { client.hover(DOC_URI, LspPosition(0, 0)) }
        server.awaitMethod("textDocument/hover")
        job.cancel()
        job.join()
        server.awaitMethod("\$/cancelRequest")
    }

    @Test
    fun eofFailsPendingAndCompletesTermination() = runClient { server, client ->
        client.open(DOC_URI, "kotlin", "text")
        val pending = async { runCatching { client.hover(DOC_URI, LspPosition(0, 0)) } }
        server.awaitMethod("textDocument/hover")
        server.closeStdout()
        assertTrue(pending.await().isFailure)
        withTimeout(3_000) { client.terminated.await() }
        assertFalse(server.process.isAlive)
    }

    @Test
    fun malformedFrameFailsPendingAndTerminates() = runClient { server, client ->
        client.open(DOC_URI, "kotlin", "text")
        val pending = async { runCatching { client.hover(DOC_URI, LspPosition(0, 0)) } }
        server.awaitMethod("textDocument/hover")
        server.sendRaw("Content-Length: nope\r\n\r\n".toByteArray(Charsets.US_ASCII))
        assertTrue(pending.await().isFailure)
        withTimeout(3_000) { client.terminated.await() }
    }

    @Test
    fun stopAndWaitersUnblockWithinBoundWhenServerStopsReadingStdin() = runClient { server, client ->
        client.open(DOC_URI, "kotlin", "text")
        server.awaitMethod("textDocument/didOpen")
        server.process.blockClientWrites()

        val pending = async(start = CoroutineStart.UNDISPATCHED) {
            runCatching { client.hover(DOC_URI, LspPosition(0, 0)) }
        }
        assertTrue(server.process.awaitClientWriteBlocked(2_000))

        val startedAt = System.nanoTime()
        withTimeout(7_000) { client.stop() }
        val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000
        assertTrue("stop took ${elapsedMs}ms", elapsedMs < 6_000)
        assertTrue(pending.await().isFailure)
        assertFalse(server.process.isAlive)
        assertTrue(client.terminated.isCompleted)
    }

    private fun fullDiagnosticReport(resultId: String, message: String): JsonObject = buildJsonObject {
        put("kind", "full")
        put("resultId", resultId)
        putJsonArray("items") {
            add(buildJsonObject {
                put("range", range(0, 0, 0, 1))
                put("severity", 2)
                put("message", message)
            })
        }
    }

    private fun runClient(
        capabilities: JsonObject = defaultCapabilities(),
        positionEncoding: String? = null,
        settings: JsonObject = JsonObject(emptyMap()),
        preferPullDiagnostics: Boolean = true,
        onMessage: suspend (FakeLspServer, JsonObject) -> Unit = { _, _ -> },
        block: suspend CoroutineScope.(FakeLspServer, LspClient) -> Unit
    ) = runBlocking {
        val process = FakeLspProcess()
        val server = FakeLspServer(process)
        val initializeResult = buildJsonObject {
            put("capabilities", buildJsonObject {
                for ((key, value) in capabilities) put(key, value)
                if (positionEncoding != null) put("positionEncoding", positionEncoding)
            })
        }
        val serverJob = server.start(this) { message ->
            when (message.string("method")) {
                "initialize" -> server.respond(message["id"], initializeResult)
                "shutdown" -> server.respond(message["id"], JsonNull)
                "exit" -> process.markExited()
                else -> onMessage(server, message)
            }
        }
        var client: LspClient? = null
        try {
            val started = withTimeout(8_000) {
                LspClient.start(
                    process = process,
                    rootUri = ROOT_URI,
                    workspaceName = "test",
                    settings = settings,
                    preferPullDiagnostics = preferPullDiagnostics
                )
            }
            client = started
            this.block(server, started)
        } finally {
            runCatching { client?.stop() }
            process.closeServerSide()
            serverJob.cancelAndJoin()
        }
    }

    private fun defaultCapabilities(
        sync: JsonElement = buildJsonObject {
            put("openClose", true)
            put("change", 2)
            putJsonObject("save") { put("includeText", true) }
        }
    ): JsonObject = buildJsonObject {
        putJsonObject("completionProvider") {
            putJsonArray("triggerCharacters") {
                add(".")
                add(":")
            }
        }
        put("hoverProvider", true)
        put("definitionProvider", buildJsonObject { })
        put("textDocumentSync", sync)
        putJsonObject("diagnosticProvider") {
            put("interFileDependencies", false)
            put("workspaceDiagnostics", false)
        }
    }

    private fun range(startLine: Int, startChar: Int, endLine: Int, endChar: Int): JsonObject =
        buildJsonObject {
            putJsonObject("start") {
                put("line", startLine)
                put("character", startChar)
            }
            putJsonObject("end") {
                put("line", endLine)
                put("character", endChar)
            }
        }

    private fun JsonObject.string(name: String): String? =
        (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.int(name: String): Int? =
        (this[name] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull

    private fun JsonObject.boolean(name: String): Boolean? =
        (this[name] as? JsonPrimitive)?.takeIf { !it.isString }?.boolean

    private fun JsonObject.objectOrNull(name: String): JsonObject? = this[name] as? JsonObject

    private fun JsonObject.arrayOrNull(name: String): JsonArray? = this[name] as? JsonArray

    private companion object {
        const val ROOT_URI = "file:///workspace"
        const val DOC_URI = "file:///workspace/main.kt"
    }
}