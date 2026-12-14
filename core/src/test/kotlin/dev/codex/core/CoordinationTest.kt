package dev.codex.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class CoordinationTest {
    private val call = CallSpec("one", "edit", buildJsonObject {})
    private val invoking = Reply(Message("assistant", "", listOf(call)), 9, 2)
    private val done = Reply(Message("assistant", "done"), 11, 3)
    private var count = 0
    private val edit = object : Tool {
        override val spec = ToolSpec("edit", "", buildJsonObject {}, Risk.WRITE)
        override suspend fun run(args: JsonObject): String {
            count++
            error("private exception payload")
        }
    }
    private val scripted = Model { history, _, _ -> if (history.last().role == "user") invoking else done }

    @Test fun contextNeverStartsWithToolResponse() {
        val messages = listOf(Message("user", "a"), invoking.message, Message("tool", "output", callId = "one"),
            done.message, Message("user", "b"), done.message)
        assertEquals(messages, compactHistory(messages))
        assertEquals(listOf("a", "done", "b", "done"), compactHistory(messages, 4).map { it.text })
        assertEquals(messages.takeLast(2), compactHistory(messages.drop(1)))
        assertEquals(messages.takeLast(2), compactHistory(messages, maxChars = 5))
    }

    @Test fun failedToolReportsFailureWithoutLeakingException() = runBlocking {
        val events = mutableListOf<AgentEvent>()
        val result = AgentRuntime(scripted, listOf(edit), AgentPolicy { _, _ -> true }) { events.add(it) }.run("x")
        assertEquals(1, count)
        assertEquals(20, result.inputTokens)
        assertEquals(5, result.outputTokens)
        assertFalse(events.filterIsInstance<AgentEvent.ToolFinished>().single().executed)
        assertFalse(result.messages.any { "private" in it.text })
    }

    @Test fun planModeAndDisabledToolsEnforceAvailability() = runBlocking {
        for (policy in listOf(AgentPolicy(planOnly = true) { _, _ -> true },
            AgentPolicy(toolsEnabled = false) { _, _ -> true })) {
            val model = Model { history, tools, callback ->
                assertTrue(tools.isEmpty())
                if (policy.planOnly) assertEquals("system", history.first().role)
                scripted.complete(history, tools, callback)
            }
            val result = AgentRuntime(model, listOf(edit), policy).run("x", image = "data:image/png;base64,AA==")
            assertEquals("user", result.messages.first().role)
            assertNotNull(result.messages.first().image)
            assertEquals(0, count)
        }
    }

    @Test fun planRejectsMultipleActiveSteps() = runBlocking {
        var shown = ""
        val tool = planningTool { shown = it }
        val step = buildJsonObject { put("step", "Review"); put("status", "in_progress") }
        val bad = buildJsonObject { put("plan", JsonArray(listOf(step, step))) }
        assertTrue(runCatching { tool.run(bad) }.isFailure)
        assertEquals("", shown)
        tool.run(buildJsonObject { put("plan", JsonArray(listOf(step))) })
        assertTrue("Review" in shown)
    }

    private val batch = buildJsonObject {
        putJsonArray("tasks") {
            addJsonObject { put("task", "Read"); put("model", "one") }
            addJsonObject { put("task", "Review"); put("model", "two") }
        }
    }

    @Test fun workersHaveSeparateContextsAndRunConcurrently() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val first = Model { history, tools, _ ->
            assertTrue(tools.isEmpty())
            assertEquals("Read", history.single().text)
            gate.await()
            done
        }
        val second = Model { history, tools, _ ->
            assertTrue(tools.isEmpty())
            assertEquals("Review", history.single().text)
            gate.complete(Unit)
            done
        }
        val workers = mutableListOf<WorkerProgress>()
        val tool = delegateTool(mapOf("one" to first, "two" to second), listOf(edit)) { workers.add(it) }
        assertEquals(Risk.NETWORK, tool.spec.risk)
        withTimeout(5000L) { tool.run(batch) }
        assertEquals(2, workers.map { it.id }.distinct().size)
        assertEquals(2, workers.count { it.status == "Completed" })
    }

    @Test fun cancellationInterruptsBothChildren() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        var started = 0
        var stopped = 0
        val slow = Model { _, _, _ ->
            if (++started == 2) gate.complete(Unit)
            try { awaitCancellation() } finally { stopped++ }
        }
        val tool = delegateTool(mapOf("one" to slow, "two" to slow), emptyList())
        val job = launch { tool.run(batch) }
        withTimeout(5000L) { gate.await() }
        job.cancelAndJoin()
        assertEquals(2, stopped)
    }
}
