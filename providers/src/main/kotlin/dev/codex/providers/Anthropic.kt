package dev.codex.providers

import dev.codex.core.*
import kotlinx.serialization.json.*

internal object Anthropic : ProtocolAdapter {
    override fun url(profile: ProviderProfile) = profile.path("messages")
    override fun body(profile: ProviderProfile, messages: List<Message>, tools: List<ToolSpec>) = with(profile) {
        val config = json("effort" to reasoning(), "format" to if (structured) json(
            "type" to "json_schema", "schema" to json("type" to "object", "additionalProperties" to false,
                "properties" to json("answer" to json("type" to "string")), "required" to JsonArray(listOf(JsonPrimitive("answer"))))
        ) else null)
        json(
            "model" to model, "stream" to streaming, "temperature" to temperature, "max_tokens" to maxOutput,
            "speed" to if (speed == "priority") "fast" else null,
            "output_config" to config.takeIf { it.isNotEmpty() }, "system" to messages.system(),
            "messages" to messages.dialog("content", "assistant") { m -> buildList {
                if (m.role == "tool") {
                    add(json("type" to "tool_result", "tool_use_id" to m.callId, "content" to m.text))
                } else {
                    if (m.image != null) add(json("type" to "image", "source" to json(
                        "type" to "base64", "media_type" to m.mimeType, "data" to m.base64)))
                    if (m.text.isNotEmpty()) add(json("type" to "text", "text" to m.text))
                    m.calls.forEach { add(json("type" to "tool_use", "id" to it.id, "name" to it.name, "input" to it.args)) }
                }
            } },
            "tools" to if (tools.isEmpty()) null else JsonArray(tools.map {
                json("name" to it.name, "description" to it.description, "input_schema" to it.schema)
            })
        )
    }
    override fun parse(value: JsonObject, output: Output) {
        val usage = value.obj("usage") ?: value.obj("message")?.obj("usage")
        output.usage(usage)
        if (usage?.num("input_tokens") != null) {
            output.inputTokens += (usage.num("cache_creation_input_tokens") ?: 0) + (usage.num("cache_read_input_tokens") ?: 0)
        }
        val index = value.num("index") ?: 0
        val delta = value.obj("delta")
        when (value.text("stop_reason") ?: delta?.text("stop_reason")) {
            "max_tokens", "model_context_window_exceeded" -> output.limitReached = true
            "pause_turn", "refusal" -> error("Provider stopped generation")
        }
        fun block(i: Int, item: JsonObject) {
            when (item.text("type")) {
                "text" -> output.text.append(item.text("text").orEmpty())
                "tool_use" -> output.partial(i).apply {
                    id = item.text("id")
                    name = item.text("name").orEmpty()
                    item.obj("input")?.takeIf { it.isNotEmpty() }?.let { args.append(it) }
                }
            }
        }
        when (value.text("type")) {
            "message" -> {
                value.list("content").forEachIndexed(::block)
                output.complete = true
            }
            "content_block_start" -> value.obj("content_block")?.let { block(index, it) }
            "content_block_delta" -> when (delta?.text("type")) {
                "text_delta" -> output.text.append(delta.text("text").orEmpty())
                "input_json_delta" -> output.partial(index).args.append(delta.text("partial_json").orEmpty())
            }
            "message_stop" -> output.complete = true
        }
    }
}
