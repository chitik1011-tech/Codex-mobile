package dev.codex.providers

import dev.codex.core.*
import kotlinx.serialization.json.*
import okhttp3.HttpUrl

internal fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.num(key: String) = (get(key) as? JsonPrimitive)?.intOrNull
internal fun JsonObject.obj(key: String) = get(key) as? JsonObject
internal fun JsonObject.list(key: String) = (get(key) as? JsonArray)?.map { it.jsonObject }.orEmpty()
internal fun json(vararg fields: Pair<String, Any?>): JsonObject = buildJsonObject {
    fields.forEach { (name, value) ->
        when (value) {
            null -> Unit
            is JsonElement -> put(name, value)
            is String -> put(name, value)
            is Number -> put(name, value)
            is Boolean -> put(name, value)
            else -> error("Unsupported field type")
        }
    }
}

internal val ProviderProfile.adapter: ProtocolAdapter get() = when (protocol) {
    Protocol.CHAT -> ChatCompletions
    Protocol.RESPONSES -> Responses
    Protocol.ANTHROPIC -> Anthropic
    Protocol.GEMINI -> Gemini
}

internal interface ProtocolAdapter {
    fun url(profile: ProviderProfile): HttpUrl
    fun body(profile: ProviderProfile, messages: List<Message>, tools: List<ToolSpec>): JsonObject
    fun parse(value: JsonObject, output: Output)
}

internal fun ProviderProfile.path(path: String) = endpoint().newBuilder().addPathSegments(path).build()
internal fun ProviderProfile.reasoning() = effort.trim().takeIf { it.isNotEmpty() && it != "default" }
internal val Message.mimeType get() = image!!.substringAfter("data:").substringBefore(';')
internal val Message.base64 get() = image!!.substringAfter(',')
internal fun List<Message>.system() = filter { it.role == "system" }.joinToString("\n") { it.text }.ifEmpty { null }
internal fun List<Message>.dialog(key: String, model: String, blocks: (Message) -> List<JsonObject>): JsonArray {
    val turns = mutableListOf<JsonObject>()
    val parts = mutableListOf<JsonObject>()
    var previous = ""
    fun flush() {
        if (parts.isNotEmpty()) turns += json("role" to previous, key to JsonArray(parts.toList()))
        parts.clear()
    }
    for (message in this) {
        if (message.role == "system") continue
        val role = if (message.role == "assistant") model else "user"
        if (previous != role) flush()
        previous = role
        parts += blocks(message)
    }
    flush()
    return JsonArray(turns)
}

/** One accumulator per HTTP request. Partial or malformed calls never reach the runtime. */
internal class Output {
    class Partial {
        var id: String? = null
        var name = ""
        val args = StringBuilder()
        var signature: String? = null
        var requireArguments: Boolean = false
    }
    private val calls = sortedMapOf<Int, Partial>()
    val text = StringBuilder()
    var inputTokens = 0
    var outputTokens = 0
    var complete = false
    var limitReached = false
    fun partial(index: Int = calls.size): Partial {
        require(index in 0..4096 && (calls.size < 128 || index in calls)) { "Too many tool calls" }
        return calls.getOrPut(index) { Partial() }
    }
    fun usage(usage: JsonObject?) {
        if (usage == null) return
        inputTokens = usage.num("input_tokens") ?: usage.num("prompt_tokens") ?: usage.num("promptTokenCount") ?: inputTokens
        outputTokens = usage.num("output_tokens") ?: usage.num("completion_tokens")
            ?: usage.num("candidatesTokenCount")?.plus(usage.num("thoughtsTokenCount") ?: 0) ?: outputTokens
    }
    // Some compatible servers omit a finish reason for plain text. Tool calls need explicit completion.
    fun chatDone() {
        if (calls.isEmpty()) complete = true
    }
    fun reply(tools: List<ToolSpec>): Reply {
        check(complete) { "Incomplete provider response" }
        check(!limitReached) { "Output token limit reached" }
        check(text.isNotEmpty() || calls.isNotEmpty()) { "Provider returned no text or tool calls" }
        val finished = calls.values.map { part ->
            require(tools.any { it.name == part.name }) { "Model requested an unavailable tool" }
            require(!part.requireArguments || part.args.isNotBlank()) { "Missing function arguments" }
            val arguments = if (part.args.isEmpty()) json() else parseObject(part.args.toString())
            CallSpec(part.id?.takeIf(String::isNotBlank) ?: "call_" + java.util.UUID.randomUUID(), part.name, arguments, part.signature)
        }
        require(finished.distinctBy { it.id }.size == finished.size) { "Duplicate call ID" }
        return Reply(Message("assistant", text.toString(), finished), inputTokens, outputTokens)
    }
}

/** Parser errors normally include a fragment of the received document. Keep it out of history. */
internal fun parseObject(raw: String): JsonObject = try {
    Json.parseToJsonElement(raw).jsonObject
} catch (_: IllegalArgumentException) {
    error("Malformed provider JSON")
}
