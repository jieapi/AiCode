package com.aicode.feature.plugin.runtime

import com.aicode.feature.agent.domain.tool.question.AskUserQuestionManager
import com.aicode.feature.agent.domain.tool.question.PendingUserQuestion
import com.aicode.feature.agent.domain.tool.question.QuestionItem
import com.aicode.feature.agent.domain.tool.question.QuestionOption
import com.aicode.feature.agent.domain.tool.question.SingleAnswer
import com.aicode.feature.agent.domain.tool.question.UserQuestionAnswer
import com.aicode.feature.plugin.data.PluginRecord
import com.aicode.feature.plugin.domain.InstalledPlugin
import com.aicode.feature.plugin.domain.LocalizedText
import com.aicode.feature.plugin.domain.PluginContent
import com.aicode.feature.plugin.domain.PluginExternalSessionDefinition
import com.aicode.feature.plugin.domain.PluginExternalSessionHandlersRef
import com.aicode.feature.plugin.domain.PluginHostException
import com.aicode.feature.plugin.domain.PluginManager
import com.aicode.feature.plugin.domain.PluginRuntime
import com.aicode.feature.agent.domain.session.external.ExternalSessionSummary
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ExternalSessionQuestionServiceTest {

    private val pluginId = "demo.remote"
    private val sourceId = "harness"
    private val sourceKey = "$pluginId:$sourceId"
    private val sessionId = "s1"
    private val compositeId = ExternalSessionSummary.compositeId(sourceKey, sessionId)

    private data class TestSession(
        val pluginId: String = "demo.remote",
        val sourceId: String = "harness",
        val sessionId: String = "s1"
    )

    private fun definition(
        pluginId: String = this.pluginId,
        localId: String = sourceId
    ): PluginExternalSessionDefinition = PluginExternalSessionDefinition(
        pluginId = pluginId,
        localId = localId,
        title = LocalizedText.single("Remote Harness"),
        description = LocalizedText.single("Remote sessions"),
        handlers = PluginExternalSessionHandlersRef(readMessages = "sessions.readMessages"),
        runtime = PluginRuntime(
            pluginId = pluginId,
            type = "javascript",
            installDir = File("/tmp/$pluginId"),
            entryFile = File("/tmp/$pluginId/index.js"),
            command = listOf("node", "index.js")
        ),
        pluginVersion = "1.0.0"
    )

    private fun plugin(
        id: String = pluginId,
        active: Boolean = true,
        installRevision: String = "rev-1",
        sources: List<PluginExternalSessionDefinition> = listOf(definition(id))
    ): InstalledPlugin = mockk {
        every { this@mockk.id } returns id
        every { isActive } returns active
        every { content } returns PluginContent(sessions = sources)
        every { record } returns PluginRecord(
            id = id,
            version = "1.0.0",
            enabled = active,
            installedAt = 1L,
            origin = "local",
            archiveSha256 = "archive-$installRevision",
            manifestSha256 = "manifest-$installRevision",
            installRevision = installRevision
        )
    }

    private fun pluginManager(state: MutableStateFlow<List<InstalledPlugin>>): PluginManager = mockk {
        every { ensureLoaded() } just Runs
        every { this@mockk.plugins } returns state
    }

    private fun pluginManager(plugins: List<InstalledPlugin>): PluginManager =
        pluginManager(MutableStateFlow(plugins))

    private fun summary(session: TestSession): ExternalSessionSummary =
        ExternalSessionSummary(
            id = ExternalSessionSummary.compositeId(
                "${session.pluginId}:${session.sourceId}",
                session.sessionId
            ),
            sessionId = session.sessionId,
            sourceKey = "${session.pluginId}:${session.sourceId}",
            sourceTitle = "Remote Harness",
            pluginId = session.pluginId,
            pluginName = if (session.pluginId == pluginId) "Demo Remote" else "Other Plugin",
            pluginVersion = "1.0.0",
            title = "Remote ${session.sessionId}"
        )

    private fun storeWith(sessions: List<TestSession>): ExternalSessionStore {
        val store = ExternalSessionStore()
        sessions.groupBy { it.pluginId to it.sourceId }.forEach { (source, group) ->
            store.upsert(
                pluginId = source.first,
                sourceId = source.second,
                sessions = group.map(::summary)
            )
        }
        return store
    }

    private fun service(
        store: ExternalSessionStore = storeWith(listOf(TestSession())),
        plugins: List<InstalledPlugin> = listOf(plugin())
    ): ExternalSessionQuestionService = ExternalSessionQuestionService(pluginManager(plugins), store)

    private fun service(
        store: ExternalSessionStore,
        pluginState: MutableStateFlow<List<InstalledPlugin>>
    ): ExternalSessionQuestionService =
        ExternalSessionQuestionService(pluginManager(pluginState), store)

    private fun defaultQuestions(): JsonArray = buildJsonArray {
        add(buildJsonObject {
            put("question", "Pick one")
            put("header", "Choice")
            put("multiSelect", false)
            put("options", buildJsonArray {
                add(buildJsonObject {
                    put("label", "A")
                    put("description", "alpha")
                })
                add(buildJsonObject {
                    put("label", "B")
                    put("description", "beta")
                })
            })
        })
    }

    private fun otherQuestions(): JsonArray = buildJsonArray {
        add(buildJsonObject {
            put("question", "Pick another")
            put("header", "Other")
            put("options", buildJsonArray {
                add(buildJsonObject {
                    put("label", "X")
                    put("description", "x")
                })
                add(buildJsonObject {
                    put("label", "Y")
                    put("description", "y")
                })
            })
        })
    }

    private fun params(
        requestId: String = "req-1",
        session: String = compositeId,
        timeoutMs: Long? = null,
        questions: JsonArray = defaultQuestions()
    ): JsonObject = buildJsonObject {
        put("sessionId", session)
        put("requestId", requestId)
        put("questions", questions)
        timeoutMs?.let { put("timeoutMs", it) }
    }

    private fun answer(
        question: String = "Pick one",
        selected: List<String> = listOf("A"),
        customText: String? = null
    ): UserQuestionAnswer = UserQuestionAnswer(
        listOf(SingleAnswer(question = question, selected = selected, customText = customText))
    )

    private fun resultOf(element: JsonElement): JsonObject = element.jsonObject

    @Test
    fun requestQuestion_returnsAnswerAndExposesOpaqueLocalId() = runTest {
        val service = service()
        val deferred = async { service.requestQuestion(pluginId, params()) }
        runCurrent()

        val pending = service.pendingQuestions.value.single()
        assertTrue(pending.id.startsWith("extq-"))
        assertNotEquals("req-1", pending.id)
        assertEquals(pluginId, pending.pluginId)
        assertEquals("Demo Remote", pending.pluginName)
        assertEquals(compositeId, pending.sessionId)
        assertEquals("Pick one", pending.questions.single().question)
        assertEquals("Choice", pending.questions.single().header)
        assertEquals(listOf("A", "B"), pending.questions.single().options.map { it.label })

        assertTrue(service.resolve(pending.id, compositeId, answer()))
        val result = resultOf(deferred.await())
        assertEquals("answered", result.string("status"))
        val answerJson = result["answers"]!!.jsonArray.single().jsonObject
        assertEquals("Pick one", answerJson.string("question"))
        assertEquals("A", answerJson["selected"]!!.jsonArray.single().jsonPrimitive.content)
        assertTrue(service.pendingQuestions.value.isEmpty())
        assertFalse(service.resolve(pending.id, compositeId, answer()))
    }

    @Test
    fun multiSelectAndCustomTextAreReturned() = runTest {
        val service = service()
        val questions = buildJsonArray {
            add(buildJsonObject {
                put("question", "Pick many")
                put("header", "Multi")
                put("multiSelect", true)
                put("options", buildJsonArray {
                    add(buildJsonObject { put("label", "A") })
                    add(buildJsonObject { put("label", "B") })
                })
            })
        }
        val pendingRequest = async {
            service.requestQuestion(pluginId, params(questions = questions))
        }
        runCurrent()

        val pending = service.pendingQuestions.value.single()
        assertTrue(service.resolve(
            pending.id,
            compositeId,
            answer(
                question = "Pick many",
                selected = listOf("A", "B"),
                customText = "custom answer"
            )
        ))
        val result = resultOf(pendingRequest.await())
        val answerJson = result["answers"]!!.jsonArray.single().jsonObject
        assertEquals(
            listOf("A", "B"),
            answerJson["selected"]!!.jsonArray.map { it.jsonPrimitive.content }
        )
        assertEquals("custom answer", answerJson.string("customText"))
    }

    @Test
    fun requestQuestion_rejectsForeignUnregisteredAndInactiveTargets() = runTest {
        val foreignStore = storeWith(listOf(TestSession(pluginId = "other.plugin")))
        val foreignService = service(store = foreignStore)
        val foreignError = runCatching {
            foreignService.requestQuestion(pluginId, params(session = "other.plugin:harness|s1"))
        }.exceptionOrNull()
        assertEquals("SESSION_FORBIDDEN", (foreignError as PluginHostException).code)

        val missingError = runCatching {
            service(store = ExternalSessionStore()).requestQuestion(pluginId, params())
        }.exceptionOrNull()
        assertEquals("SESSION_NOT_FOUND", (missingError as PluginHostException).code)

        val inactiveError = runCatching {
            service(plugins = listOf(plugin(active = false))).requestQuestion(pluginId, params())
        }.exceptionOrNull()
        assertEquals("PLUGIN_INACTIVE", (inactiveError as PluginHostException).code)
    }

    @Test
    fun requestQuestion_rejectsRawSessionId() = runTest {
        val error = runCatching {
            service().requestQuestion(pluginId, params(session = "s1"))
        }.exceptionOrNull()
        assertEquals("PARAM_INVALID", (error as PluginHostException).code)
    }

    @Test
    fun duplicateRequestIdIsRejectedWhilePendingAndDeduplicatedAfterCompletion() = runTest {
        val service = service()
        val first = async { service.requestQuestion(pluginId, params()) }
        runCurrent()

        val duplicate = runCatching {
            service.requestQuestion(pluginId, params(questions = otherQuestions()))
        }.exceptionOrNull()
        assertEquals("REQUEST_EXISTS", (duplicate as PluginHostException).code)
        assertEquals(1, service.pendingQuestions.value.size)

        val pending = service.pendingQuestions.value.single()
        assertTrue(service.resolve(pending.id, compositeId, answer()))
        assertEquals("answered", resultOf(first.await()).string("status"))

        val replayed = resultOf(service.requestQuestion(pluginId, params()))
        assertEquals("already_resolved", replayed.string("status"))
        assertEquals("answered", replayed.string("previousStatus"))
        assertFalse("answers" in replayed)
        assertTrue(service.pendingQuestions.value.isEmpty())
    }

    @Test
    fun secondQuestionForSameSessionIsRejectedUntilCurrentResolves() = runTest {
        val service = service()
        val first = async { service.requestQuestion(pluginId, params(requestId = "req-1")) }
        runCurrent()

        val error = runCatching {
            service.requestQuestion(pluginId, params(requestId = "req-2"))
        }.exceptionOrNull()
        assertEquals("QUESTION_PENDING", (error as PluginHostException).code)

        val pending = service.pendingQuestions.value.single()
        assertTrue(service.resolve(pending.id, compositeId, answer()))
        first.await()

        val next = async { service.requestQuestion(pluginId, params(requestId = "req-2")) }
        runCurrent()
        assertTrue(service.resolve(service.pendingQuestions.value.single().id, compositeId, answer()))
        assertEquals("answered", resultOf(next.await()).string("status"))
    }

    @Test
    fun pendingQuestionsAreSelectedByExternalSessionWithoutCrossTalk() = runTest {
        val store = storeWith(listOf(TestSession(), TestSession(sessionId = "s2")))
        val service = service(store = store)
        val s2Composite = ExternalSessionSummary.compositeId(sourceKey, "s2")

        val first = async { service.requestQuestion(pluginId, params(requestId = "req-1")) }
        val second = async {
            service.requestQuestion(pluginId, params(requestId = "req-2", session = s2Composite))
        }
        runCurrent()

        assertEquals(2, service.pendingQuestions.value.size)
        assertNotNull(service.pendingForSession(compositeId))
        assertNotNull(service.pendingForSession(s2Composite))

        val firstPending = service.pendingForSession(compositeId)!!
        assertTrue(service.resolve(firstPending.id, compositeId, answer()))
        assertNull(service.pendingForSession(compositeId))
        assertNotNull(service.pendingForSession(s2Composite))

        val secondPending = service.pendingForSession(s2Composite)!!
        assertTrue(
            service.resolve(
                secondPending.id,
                s2Composite,
                answer(question = "Pick one", selected = listOf("B"))
            )
        )
        assertEquals("answered", resultOf(first.await()).string("status"))
        assertEquals("answered", resultOf(second.await()).string("status"))
        assertTrue(service.pendingQuestions.value.isEmpty())
    }

    @Test
    fun cancelQuestionCancelsOnceAndDoesNotOverrideAnswer() = runTest {
        val service = service()
        val pendingRequest = async { service.requestQuestion(pluginId, params()) }
        runCurrent()
        val pending = service.pendingQuestions.value.single()

        val cancelled = resultOf(
            service.cancelQuestion(
                pluginId,
                buildJsonObject {
                    put("sessionId", compositeId)
                    put("requestId", "req-1")
                }
            )
        )
        assertEquals("cancelled", cancelled.string("status"))
        assertTrue(cancelled["cancelled"]!!.jsonPrimitive.boolean)
        assertEquals("cancelled", resultOf(pendingRequest.await()).string("status"))
        assertFalse(service.resolve(pending.id, compositeId, answer()))

        val repeated = resultOf(
            service.cancelQuestion(
                pluginId,
                buildJsonObject {
                    put("sessionId", compositeId)
                    put("requestId", "req-1")
                }
            )
        )
        assertEquals("cancelled", repeated.string("status"))
        assertFalse(repeated["cancelled"]!!.jsonPrimitive.boolean)
        assertTrue(service.pendingQuestions.value.isEmpty())

        val answeredRequest = async {
            service.requestQuestion(pluginId, params(requestId = "req-2"))
        }
        runCurrent()
        assertTrue(service.resolve(service.pendingQuestions.value.single().id, compositeId, answer()))
        answeredRequest.await()
        val afterAnswer = resultOf(
            service.cancelQuestion(
                pluginId,
                buildJsonObject {
                    put("sessionId", compositeId)
                    put("requestId", "req-2")
                }
            )
        )
        assertEquals("answered", afterAnswer.string("status"))
        assertFalse(afterAnswer["cancelled"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun concurrentCancelOnlyReportsActualWithdrawOnce() = runTest {
        val service = service()
        val pendingRequest = async { service.requestQuestion(pluginId, params()) }
        runCurrent()
        val cancelParams = buildJsonObject {
            put("sessionId", compositeId)
            put("requestId", "req-1")
        }
        val first = async { resultOf(service.cancelQuestion(pluginId, cancelParams)) }
        val second = async { resultOf(service.cancelQuestion(pluginId, cancelParams)) }
        runCurrent()

        val results = listOf(first.await(), second.await())
        assertEquals(1, results.count { it["cancelled"]!!.jsonPrimitive.boolean })
        assertTrue(results.all { it.string("status") == "cancelled" })
        assertEquals("cancelled", resultOf(pendingRequest.await()).string("status"))
    }

    @Test
    fun timeoutCompletesPendingAndReturnsTimeout() = runTest {
        val service = service()
        val pendingRequest = async {
            service.requestQuestion(pluginId, params(timeoutMs = 5_000))
        }
        runCurrent()
        assertNotNull(service.pendingForSession(compositeId))

        advanceTimeBy(5_001)
        runCurrent()

        val result = resultOf(pendingRequest.await())
        assertEquals("timeout", result.string("status"))
        assertTrue(service.pendingQuestions.value.isEmpty())

        val cancel = resultOf(
            service.cancelQuestion(
                pluginId,
                buildJsonObject {
                    put("sessionId", compositeId)
                    put("requestId", "req-1")
                }
            )
        )
        assertEquals("timeout", cancel.string("status"))
        assertFalse(cancel["cancelled"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun sessionRemovalAndPluginDeactivationRevokePending() = runTest {
        val store = storeWith(listOf(TestSession()))
        val service = service(store = store)
        val sessionRequest = async { service.requestQuestion(pluginId, params(requestId = "req-1")) }
        runCurrent()

        service.revokeSession(compositeId, reason = "session_lost")
        val sessionResult = resultOf(sessionRequest.await())
        assertEquals("cancelled", sessionResult.string("status"))
        assertEquals("session_lost", sessionResult.string("reason"))
        assertTrue(service.pendingQuestions.value.isEmpty())

        service.revokePlugin(pluginId, reason = "plugin_inactive")
        val pluginRequest = async { service.requestQuestion(pluginId, params(requestId = "req-2")) }
        runCurrent()
        service.revokePlugin(pluginId)
        val pluginResult = resultOf(pluginRequest.await())
        assertEquals("cancelled", pluginResult.string("status"))
        assertEquals("plugin_inactive", pluginResult.string("reason"))
    }

    @Test
    fun revokeMissingSessionsOnlyCancelsQuestionsForRemovedSessions() = runTest {
        val store = storeWith(listOf(TestSession(), TestSession(sessionId = "s2")))
        val service = service(store = store)
        val s2Composite = ExternalSessionSummary.compositeId(sourceKey, "s2")
        val first = async { service.requestQuestion(pluginId, params(requestId = "req-1")) }
        val second = async {
            service.requestQuestion(pluginId, params(requestId = "req-2", session = s2Composite))
        }
        runCurrent()

        store.remove(pluginId, sourceId, listOf(sessionId))
        service.revokeMissingSessions()

        val firstResult = resultOf(first.await())
        assertEquals("cancelled", firstResult.string("status"))
        assertEquals("session_lost", firstResult.string("reason"))
        assertNull(service.pendingForSession(compositeId))
        assertNotNull(service.pendingForSession(s2Composite))

        assertTrue(service.resolve(service.pendingForSession(s2Composite)!!.id, s2Composite, answer()))
        assertEquals("answered", resultOf(second.await()).string("status"))
    }

    @Test
    fun resolveRevalidatesOwnershipAndRejectsMalformedAnswers() = runTest {
        val store = storeWith(listOf(TestSession()))
        val service = service(store = store)

        val invalidRequest = async { service.requestQuestion(pluginId, params(requestId = "req-1")) }
        runCurrent()
        val invalidPending = service.pendingQuestions.value.single()
        assertFalse(service.resolve(invalidPending.id, compositeId, answer(question = "Wrong question")))
        assertFalse(service.resolve(invalidPending.id, compositeId, answer(selected = listOf("missing"))))
        assertFalse(service.resolve(invalidPending.id, compositeId, answer(selected = listOf("A", "B"))))
        assertEquals(1, service.pendingQuestions.value.size)
        assertTrue(service.resolve(invalidPending.id, compositeId, answer()))
        assertEquals("answered", resultOf(invalidRequest.await()).string("status"))

        val lostRequest = async { service.requestQuestion(pluginId, params(requestId = "req-2")) }
        runCurrent()
        val lostPending = service.pendingQuestions.value.single()
        store.remove(pluginId, sourceId, listOf(sessionId))
        assertFalse(service.resolve(lostPending.id, compositeId, answer()))
        val lostResult = resultOf(lostRequest.await())
        assertEquals("cancelled", lostResult.string("status"))
        assertEquals("session_lost", lostResult.string("reason"))
    }

    @Test
    fun resolveRequiresCurrentlySelectedExternalSession() = runTest {
        val service = service()
        val pendingRequest = async { service.requestQuestion(pluginId, params()) }
        runCurrent()
        val pending = service.pendingQuestions.value.single()

        assertFalse(service.resolve(pending.id, "other.plugin:harness|s1", answer()))
        assertEquals(1, service.pendingQuestions.value.size)
        assertTrue(service.resolve(pending.id, compositeId, answer()))
        assertEquals("answered", resultOf(pendingRequest.await()).string("status"))
    }

    @Test
    fun resolveRejectsChangedInstallGenerationAndSessionBackend() = runTest {
        val store = storeWith(listOf(TestSession()))
        val pluginState = MutableStateFlow(listOf(plugin(installRevision = "rev-1")))
        val service = service(store, pluginState)

        val pluginRequest = async { service.requestQuestion(pluginId, params(requestId = "req-1")) }
        runCurrent()
        val pluginPending = service.pendingQuestions.value.single()
        pluginState.value = listOf(plugin(installRevision = "rev-2"))
        assertFalse(service.resolve(pluginPending.id, compositeId, answer()))
        val pluginResult = resultOf(pluginRequest.await())
        assertEquals("cancelled", pluginResult.string("status"))
        assertEquals("plugin_changed", pluginResult.string("reason"))

        val sessionRequest = async { service.requestQuestion(pluginId, params(requestId = "req-2")) }
        runCurrent()
        val sessionPending = service.pendingQuestions.value.single()
        store.updateSummary(sourceKey, sessionId) { it.copy(backendId = "backend-2") }
        assertFalse(service.resolve(sessionPending.id, compositeId, answer()))
        val sessionResult = resultOf(sessionRequest.await())
        assertEquals("cancelled", sessionResult.string("status"))
        assertEquals("session_changed", sessionResult.string("reason"))
    }

    @Test
    fun revokingOldRequestDoesNotAffectNextRequestWithSameKey() = runTest {
        val service = service()
        val first = async { service.requestQuestion(pluginId, params()) }
        runCurrent()
        val firstPending = service.pendingQuestions.value.single()
        service.revokeSession(compositeId)
        assertEquals("cancelled", resultOf(first.await()).string("status"))

        val second = async { service.requestQuestion(pluginId, params()) }
        runCurrent()
        val secondPending = service.pendingQuestions.value.single()
        assertNotEquals(firstPending.id, secondPending.id)
        assertFalse(service.resolve(firstPending.id, compositeId, answer()))
        assertEquals(1, service.pendingQuestions.value.size)
        assertTrue(service.resolve(secondPending.id, compositeId, answer()))
        assertEquals("answered", resultOf(second.await()).string("status"))
    }

    @Test
    fun requestQuestion_validatesQuestionShapeAndTimeout() = runTest {
        val service = service()
        val invalidQuestions = listOf(
            JsonArray(emptyList()),
            buildJsonArray {
                add(buildJsonObject {
                    put("question", "Only one option")
                    put("options", buildJsonArray {
                        add(buildJsonObject { put("label", "A") })
                    })
                })
            },
            buildJsonArray {
                add(buildJsonObject {
                    put("question", "Duplicate")
                    put("options", buildJsonArray {
                        add(buildJsonObject { put("label", "A") })
                        add(buildJsonObject { put("label", "A") })
                    })
                })
            }
        )
        invalidQuestions.forEach { questions ->
            val error = runCatching {
                service.requestQuestion(pluginId, params(questions = questions))
            }.exceptionOrNull()
            assertEquals("PARAM_INVALID", (error as PluginHostException).code)
        }

        val timeoutError = runCatching {
            service.requestQuestion(
                pluginId,
                buildJsonObject {
                    put("sessionId", compositeId)
                    put("requestId", "req-timeout")
                    put("questions", defaultQuestions())
                    put("timeoutMs", "soon")
                }
            )
        }.exceptionOrNull()
        assertEquals("PARAM_INVALID", (timeoutError as PluginHostException).code)
        assertTrue(service.pendingQuestions.value.isEmpty())
    }

    @Test
    fun externalQuestionDoesNotInterfereWithLocalAskUserQuestionManager() = runTest {
        val localManager = AskUserQuestionManager(mockk<PluginObservationEvents>(relaxed = true))
        val localQuestion = PendingUserQuestion(
            id = "local-1",
            questions = listOf(
                QuestionItem(
                    question = "Local question",
                    header = "Local",
                    options = listOf(
                        QuestionOption("L1", "first"),
                        QuestionOption("L2", "second")
                    )
                )
            ),
            sessionId = "local-session"
        )
        val localDeferred = async { localManager.awaitAnswer(localQuestion) }
        runCurrent()
        assertEquals("local-1", localManager.pendingQuestion.value?.id)

        val service = service()
        val externalRequest = async { service.requestQuestion(pluginId, params()) }
        runCurrent()
        val externalPending = service.pendingQuestions.value.single()
        assertTrue(service.resolve(externalPending.id, compositeId, answer()))
        assertEquals("answered", resultOf(externalRequest.await()).string("status"))

        assertEquals("local-1", localManager.pendingQuestion.value?.id)
        localManager.resolve(
            "local-1",
            UserQuestionAnswer(listOf(SingleAnswer("Local question", listOf("L1"))))
        )
        assertEquals(1, localDeferred.await().answers.size)
        assertNull(localManager.pendingQuestion.value)
    }

    private fun JsonObject.string(key: String): String =
        this[key]!!.jsonPrimitive.content
}