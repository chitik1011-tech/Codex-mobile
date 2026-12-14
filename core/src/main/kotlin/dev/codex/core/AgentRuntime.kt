package dev.codex.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonObject

/** A single caller owns each run. Child requests inherit the caller's cancellation. */
class AgentRuntime(
    private val model: Model,
    tools: Collection<Tool>,
    private val policy: AgentPolicy = AgentPolicy(),
    private val onEvent: suspend (AgentEvent) -> Unit = {}
) {
    private val toolsByName = tools.filter {
        policy.toolsEnabled && (!policy.planOnly || it.spec.risk == Risk.READ)
    }.let { available ->
        available.associateBy { it.spec.name }.also {
            require(it.size == available.size) { "Tool names must be unique" }
        }
    }

    suspend fun run(
        prompt: String,
        history: List<Message> = emptyList(),
        image: String? = null
    ): AgentResult {
        require(prompt.isNotBlank()) { "Prompt must not be blank" }
        val previous = compactHistory(history, policy.maxHistoryMessages - 1)
        val current = mutableListOf(Message(role = "user", text = prompt, image = image))
        val instructions = if (policy.planOnly) listOf(Message("system",
            "Plan mode. Investigate with the available read tools and propose steps. Do not make changes."
        )) else emptyList()
        val seenCallIds = mutableSetOf<String>()
        var toolCount = 0
        var input = 0
        var output = 0
        val specs = toolsByName.values.map { it.spec }
        repeat(policy.maxModelTurns) { turn ->
            currentCoroutineContext().ensureActive()
            val room = policy.maxHistoryMessages - current.size
            val remaining = policy.maxContextChars - current.sumOf { it.weight() }
            check(remaining >= 0 && room >= 0) { "Current task reached the context limit" }
            val messages = instructions + compactHistory(previous, room, remaining) + current
            var streamedChars = 0
            val reply = model.complete(messages, specs) { delta ->
                currentCoroutineContext().ensureActive()
                streamedChars += delta.length
                require(streamedChars <= policy.maxAssistantCharsPerTurn) { "Assistant output limit reached" }
                onEvent(AgentEvent.Text(delta))
            }
            currentCoroutineContext().ensureActive()
            val assistant = reply.message
            require(assistant.role == "assistant" && assistant.weight() <= policy.maxAssistantCharsPerTurn) {
                "Invalid or oversized assistant response"
            }
            input += reply.inputTokens.coerceAtLeast(0)
            output += reply.outputTokens.coerceAtLeast(0)
            current += assistant
            val calls = assistant.calls
            if (calls.isEmpty()) {
                onEvent(AgentEvent.Completed(turn + 1, toolCount))
                return AgentResult(previous + current, assistant, turn + 1, toolCount, input, output)
            }

            // Reject a malformed or over-budget batch before permitting its first mutation.
            require(calls.size <= policy.maxCallsPerTurn) { "Too many tool calls in one turn" }
            require(toolCount + calls.size <= policy.maxTotalToolCalls) { "Task tool-call limit reached" }
            require(current.size + calls.size <= policy.maxHistoryMessages) { "Task history limit reached" }
            calls.forEach { call ->
                require(call.id.isNotBlank() && seenCallIds.add(call.id)) { "Duplicate or empty tool call ID" }
            }
            check(turn + 1 < policy.maxModelTurns) { "Model turn limit reached" }
            toolCount += calls.size
            for (call in calls) {
                currentCoroutineContext().ensureActive()
                val (success, value) = execute(call)
                val text = value.take(policy.maxToolOutputChars)
                current += Message(role = "tool", text = text, callId = call.id, name = call.name)
                onEvent(AgentEvent.ToolFinished(call.id, call.name, success, text.take(512)))
            }
        }
        error("Model turn limit reached")
    }

    private suspend fun execute(call: CallSpec): Pair<Boolean, String> {
        val tool = toolsByName[call.name] ?: return false to "Tool unavailable"
        if (!policy.authorize(tool.spec, call.args)) return false to "Action denied by permission policy"
        currentCoroutineContext().ensureActive()
        onEvent(AgentEvent.ToolStarted(call.id, call.name, tool.spec.risk))
        currentCoroutineContext().ensureActive()
        return try {
            val result = tool.run(call.args)
            currentCoroutineContext().ensureActive()
            true to result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IllegalArgumentException) {
            false to "Tool rejected arguments. Check the schema, path and current file contents."
        } catch (_: Exception) {
            // Never forward arbitrary provider, plugin or filesystem exception text to a model.
            false to "Tool failed. Verify its prerequisites and available permissions."
        }
    }
}

private fun Message.weight(): Int = text.length + calls.sumOf {
    it.args.toString().length + it.name.length + it.id.length + it.signature.orEmpty().length
}

/** Retain complete user turns. A tool reply is invalid without its matching assistant call. */
fun compactHistory(messages: List<Message>, maxMessages: Int = 64, maxChars: Int = 180_000): List<Message> {
    require(maxMessages >= 0 && maxChars >= 0)
    if (messages.isEmpty() || maxMessages == 0) return emptyList()
    val system = messages.takeWhile { it.role == "system" }
    val prefix = system
    var chars = maxChars - prefix.sumOf { it.weight() }
    require(chars >= 0 && system.size <= maxMessages) { "Instructions exceed context budget" }
    var end = messages.size
    val result = ArrayDeque<Message>()
    for (start in messages.indices.reversed()) {
        if (messages[start].role != "user") continue
        val group = messages.subList(start, end)
        end = start
        val pending = mutableSetOf<String>()
        val valid = group.drop(1).all { item ->
            when (item.role) {
                "assistant" -> pending.isEmpty() && item.calls.all { pending.add(it.id) }
                "tool" -> item.callId?.let { pending.remove(it) } == true
                else -> false
            }
        } && pending.isEmpty()
        val count = maxMessages - prefix.size - result.size
        val keep = if (valid && group.size <= count && group.sumOf { it.weight() } <= chars) group else {
            // If a single long tool turn exceeds the budget retain the user's request and conclusion.
            val last = group.last()
            if (last.role != "assistant" || last.calls.isNotEmpty() || count < 2 ||
                group.first().weight() + last.weight() > chars) break
            listOf(group.first(), last)
        }
        for (message in keep.asReversed()) {
            result.addFirst(message)
            chars -= message.weight()
        }
        if (prefix.size + result.size >= maxMessages) break
    }
    return prefix + result
}

data class AgentPolicy(
    val maxModelTurns: Int = 12,
    val maxCallsPerTurn: Int = 8,
    val maxTotalToolCalls: Int = 40,
    val maxHistoryMessages: Int = 256,
    val maxAssistantCharsPerTurn: Int = 100_000,
    val maxToolOutputChars: Int = 24_000,
    val maxContextChars: Int = 180_000,
    val toolsEnabled: Boolean = true,
    val planOnly: Boolean = false,
    val authorize: suspend (ToolSpec, JsonObject) -> Boolean = { spec, _ -> spec.risk == Risk.READ }
) {
    init {
        require(maxModelTurns in 1..100)
        require(maxCallsPerTurn in 1..64)
        require(maxTotalToolCalls in 1..500)
        require(maxHistoryMessages in 2..10_000)
        require(maxAssistantCharsPerTurn in 1..1_000_000)
        require(maxToolOutputChars in 1..1_000_000)
        require(maxContextChars in 1..2_000_000)
    }
}

sealed interface AgentEvent {
    data class Text(val delta: String) : AgentEvent
    data class ToolStarted(val callId: String, val name: String, val risk: Risk) : AgentEvent
    data class ToolFinished(val callId: String, val name: String, val executed: Boolean, val detail: String = "") : AgentEvent
    data class Completed(val modelTurns: Int, val toolCalls: Int) : AgentEvent
}

data class AgentResult(
    val messages: List<Message>,
    val finalMessage: Message,
    val modelTurns: Int,
    val toolCalls: Int,
    val inputTokens: Int = 0,
    val outputTokens: Int = 0
)
