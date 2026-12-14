package dev.codex.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AgentRuntimeTest {
    @Test fun toolResultFeedsNextModelTurn() = runBlocking {
        val tool = FakeTool("read", Risk.READ) { "file contents" }
        val model = ScriptedModel(
            Reply(Message("assistant", "", listOf(call("one", "read")))),
            Reply(Message("assistant", "finished"))
        )
        val runtime = AgentRuntime(model, listOf(tool))
        val result = runtime.run("inspect")

        assertEquals(2, result.modelTurns)
        assertEquals(1, result.toolCalls)
        assertEquals("finished", result.finalMessage.text)
        assertTrue(model.seen.any { messages -> messages.any { it.role == "tool" && it.text == "file contents" } })
        assertEquals(1, tool.calls)
    }

    @Test fun defaultPolicyDeniesWriteAndExecuteTools() = runBlocking {
        val write = FakeTool("write", Risk.WRITE) { "written" }
        val execute = FakeTool("exec", Risk.EXECUTE) { "ran" }
        val model = ScriptedModel(
            Reply(Message("assistant", "", listOf(call("w", "write"), call("e", "exec")))),
            Reply(Message("assistant", "stopped"))
        )
        val result = AgentRuntime(model, listOf(write, execute)).run("change files")

        assertEquals(0, write.calls)
        assertEquals(0, execute.calls)
        val toolReplies = result.messages.filter { it.role == "tool" }
        assertEquals(2, toolReplies.size)
        assertTrue(toolReplies.all { it.text.contains("denied") })
    }

    @Test fun duplicateIdsAreRejectedBeforeAnyToolSideEffect() = runBlocking {
        val tool = FakeTool("read", Risk.READ) { "read" }
        val model = ScriptedModel(Reply(Message("assistant", "", listOf(call("same", "read"), call("same", "read")))))

        expectFailure<IllegalArgumentException> { AgentRuntime(model, listOf(tool)).run("go") }
        assertEquals(0, tool.calls)
    }

    @Test fun perTurnToolCallLimitRejectsOversizedBatch() = runBlocking {
        val tool = FakeTool("read", Risk.READ) { "read" }
        val model = ScriptedModel(Reply(Message("assistant", "", listOf(call("1", "read"), call("2", "read")))))
        val runtime = AgentRuntime(model, listOf(tool), AgentPolicy(maxCallsPerTurn = 1))

        expectFailure<IllegalArgumentException> { runtime.run("go") }
        assertEquals(0, tool.calls)
    }

    @Test fun cancellationAfterModelReplyPreventsToolExecution() = runBlocking {
        val tool = FakeTool("read", Risk.READ) { "read" }
        val model = object : Model {
            override suspend fun complete(messages: List<Message>, tools: List<ToolSpec>, onText: suspend (String) -> Unit): Reply {
                currentCoroutineContext().cancel()
                return Reply(Message("assistant", "", listOf(call("1", "read"))))
            }
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val task = scope.async { AgentRuntime(model, listOf(tool)).run("go") }
            expectFailure<kotlinx.coroutines.CancellationException> { task.await() }
            assertEquals(0, tool.calls)
        } finally {
            scope.cancel()
        }
    }

    @Test fun unavailableToolProducesResultForModel() = runBlocking {
        val model = ScriptedModel(
            Reply(Message("assistant", "", listOf(call("missing-1", "not_installed")))),
            Reply(Message("assistant", "continue"))
        )
        val result = AgentRuntime(model, emptyList()).run("go")

        assertTrue(result.messages.any { it.role == "tool" && it.text == "Tool unavailable" })
        assertEquals("continue", result.finalMessage.text)
        assertFalse(result.messages.any { it.role == "tool" && it.name == "read" })
    }

    private class ScriptedModel(vararg replies: Reply) : Model {
        private val scripted = ArrayDeque(replies.toList())
        val seen = mutableListOf<List<Message>>()
        override suspend fun complete(messages: List<Message>, tools: List<ToolSpec>, onText: suspend (String) -> Unit): Reply {
            seen += messages.toList()
            val reply = scripted.removeFirst()
            if (reply.message.text.isNotEmpty()) onText(reply.message.text)
            return reply
        }
    }

    private class FakeTool(
        override val spec: ToolSpec = ToolSpec("tool", "", buildJsonObject {}, Risk.READ),
        private val result: suspend () -> String
    ) : Tool {
        constructor(name: String, risk: Risk, result: suspend () -> String) :
            this(ToolSpec(name, "", buildJsonObject {}, risk), result)
        var calls = 0
        override suspend fun run(args: kotlinx.serialization.json.JsonObject): String {
            calls++
            return result()
        }
    }

    private fun call(id: String, name: String) =
        CallSpec(id, name, buildJsonObject {})

    private suspend inline fun <reified T : Throwable> expectFailure(crossinline block: suspend () -> Unit) {
        try {
            block()
            fail("Expected ${T::class.java.simpleName}")
        } catch (failure: Throwable) {
            if (failure !is T) throw failure
        }
    }
}
