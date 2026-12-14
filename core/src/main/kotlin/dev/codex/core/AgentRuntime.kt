package dev.codex.core

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Runs bounded model/tool turns for one task. The caller owns persistence and the user interface;
 * cancellation of the calling coroutine stops the current model request or tool between calls.
 */
class AgentRuntime(
    private val model: Model,
    tools: Collection<Tool>,
    private val policy: AgentPolicy = AgentPolicy(),
    private val onEvent: suspend (AgentEvent) -> Unit = {}
) {
    private val toolsByName = tools.associateBy { it.spec.name }.also {
        require(it.size == tools.size) { "Tool names must be unique" }
    }

    suspend fun run(
        prompt: String,
        history: List<Message> = emptyList()
    ): AgentResult {
        require(prompt.isNotBlank()) { "Prompt must not be blank" }
        require(history.size <= policy.maxHistoryMessages) { "History exceeds configured limit" }
        val messages = history.toMutableList()
        messages += Message(role = "user", text = prompt)
        val seenCallIds = mutableSetOf<String>()
        var toolCount = 0

        repeat(policy.maxModelTurns) { turn ->
            currentCoroutineContext().ensureActive()
            var streamedChars = 0
            val reply = model.complete(messages, toolsByName.values.map { it.spec }) { delta ->
                currentCoroutineContext().ensureActive()
                streamedChars += delta.length
                require(streamedChars <= policy.maxAssistantCharsPerTurn) { "Assistant output limit reached" }
                onEvent(AgentEvent.Text(delta))
            }
            currentCoroutineContext().ensureActive()
            messages += reply.message
            if (reply.message.calls.isEmpty()) {
                onEvent(AgentEvent.Completed(turn + 1, toolCount))
                return AgentResult(messages.toList(), reply.message, turn + 1, toolCount)
            }

            val calls = reply.message.calls
            require(calls.size <= policy.maxCallsPerTurn) { "Too many tool calls in one turn" }
            // Validate the entire batch before performing any side effects.
            calls.forEach { call ->
                require(call.id.isNotBlank() && seenCallIds.add(call.id)) { "Duplicate or empty tool call ID" }
            }
            for (call in calls) {
                currentCoroutineContext().ensureActive()
                val tool = toolsByName[call.name]
                if (tool == null) {
                    messages += Message(role = "tool", text = "Tool unavailable", callId = call.id, name = call.name)
                    onEvent(AgentEvent.ToolFinished(call.id, call.name, false))
                    continue
                }
                toolCount++
                if (toolCount > policy.maxTotalToolCalls) error("Task tool-call limit reached")
                val approved = policy.authorize(tool.spec, call.args)
                if (!approved) {
                    messages += Message(role = "tool", text = "Action denied by permission policy", callId = call.id, name = call.name)
                    onEvent(AgentEvent.ToolFinished(call.id, call.name, false))
                    continue
                }
                onEvent(AgentEvent.ToolStarted(call.id, call.name, tool.spec.risk))
                val output = try {
                    tool.run(call.args).take(policy.maxToolOutputChars)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    "Tool failed: " + (failure.message ?: failure::class.simpleName ?: "unknown error")
                }
                messages += Message(role = "tool", text = output, callId = call.id, name = call.name)
                onEvent(AgentEvent.ToolFinished(call.id, call.name, true))
                require(messages.size <= policy.maxHistoryMessages) { "Task history limit reached" }
            }
        }
        error("Model turn limit reached")
    }
}

data class AgentPolicy(
    val maxModelTurns: Int = 12,
    val maxCallsPerTurn: Int = 8,
    val maxTotalToolCalls: Int = 40,
    val maxHistoryMessages: Int = 256,
    val maxAssistantCharsPerTurn: Int = 100_000,
    val maxToolOutputChars: Int = 24_000,
    val authorize: suspend (ToolSpec, kotlinx.serialization.json.JsonObject) -> Boolean = { spec, _ -> spec.risk == Risk.READ }
) {
    init {
        require(maxModelTurns in 1..100)
        require(maxCallsPerTurn in 1..64)
        require(maxTotalToolCalls in 1..500)
        require(maxHistoryMessages in 2..10_000)
        require(maxAssistantCharsPerTurn in 1..1_000_000)
        require(maxToolOutputChars in 1..1_000_000)
    }
}

sealed interface AgentEvent {
    data class Text(val delta: String) : AgentEvent
    data class ToolStarted(val callId: String, val name: String, val risk: Risk) : AgentEvent
    data class ToolFinished(val callId: String, val name: String, val executed: Boolean) : AgentEvent
    data class Completed(val modelTurns: Int, val toolCalls: Int) : AgentEvent
}

data class AgentResult(
    val messages: List<Message>,
    val finalMessage: Message,
    val modelTurns: Int,
    val toolCalls: Int
)
