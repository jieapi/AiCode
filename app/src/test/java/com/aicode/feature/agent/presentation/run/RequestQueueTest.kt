package com.aicode.feature.agent.presentation.run

import com.aicode.feature.agent.presentation.QueuedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RequestQueueTest {

    private fun request(id: String, text: String, modelRequest: String = text) = QueuedRequest(
        id = id,
        request = text,
        modelRequest = modelRequest,
        currentFile = null,
        selectedCode = null,
        projectRoot = ""
    )

    @Test
    fun addRemoveAndClearAreScopedPerSession() {
        val queue = RequestQueue()
        queue.add("s1", request("a", "A"))
        queue.add("s1", request("b", "B"))
        queue.add("s2", request("c", "C"))

        assertEquals(listOf("a", "b"), queue.requests.value["s1"]?.map { it.id })
        assertEquals("a", queue.head("s1")?.id)
        assertEquals("C", queue.find("s2", "c")?.request)

        queue.remove("s1", "a")
        assertEquals("b", queue.head("s1")?.id)
        assertNull(queue.find("s1", "a"))

        queue.clear("s2")
        assertNull(queue.head("s2"))
        assertEquals("b", queue.head("s1")?.id)

        queue.clearAll()
        assertNull(queue.head("s1"))
    }

    @Test
    fun moveReordersWithinSessionAndIgnoresOutOfRange() {
        val queue = RequestQueue()
        listOf("a", "b", "c").forEach { queue.add("s", request(it, it)) }

        queue.move("s", 0, 2)
        assertEquals(listOf("b", "c", "a"), queue.requests.value["s"]?.map { it.id })

        queue.move("s", 5, 0)
        queue.move("s", 1, 1)
        assertEquals(listOf("b", "c", "a"), queue.requests.value["s"]?.map { it.id })
    }

    @Test
    fun updateTextKeepsModelRequestSuffixAndIgnoresBlank() {
        val queue = RequestQueue()
        queue.add("s", request("a", "hello", modelRequest = "hello\n\n<extra>"))

        queue.updateText("s", "a", "  hi  ")
        val updated = requireNotNull(queue.find("s", "a"))
        assertEquals("hi", updated.request)
        assertEquals("hi\n\n<extra>", updated.modelRequest)

        queue.updateText("s", "a", "   ")
        assertEquals("hi", queue.find("s", "a")?.request)
    }
}
