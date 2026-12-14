package dev.codex.providers

import dev.codex.core.*
import kotlinx.serialization.json.*

private fun ToolSpec.definition() = json("name" to name, "description" to description, "parameters" to schema)
private fun Message.content(responses: Boolean): JsonElement = if (image == null) JsonPrimitive(text) else JsonArray(
    listOf(
        json("type" to if (responses) "input_text" else "text", "text" to text),
        if (responses) json("type" to "input_image", "image_url" to image)
        else json("type" to "image_url", "image_url" to json("url" to image))
    )
)

internal object ChatCompletions : ProtocolAdapter {
    override fun url(profile: ProviderProfile) = profile.path("chat/completions")
    override fun body(profile: ProviderProfile, messages: List<Message>, tools: List<ToolSpec>) = with(profile) {
        val openAI = host == "api.openai.com" || azure
        val router = host == "openrouter.ai"
        json(
            "model" to model,
            "stream" to streaming,
            "stream_options" to if (streaming && openAI) json("include_usage" to true) else null,
            "temperature" to temperature,
            (if (openAI) "max_completion_tokens" else "max_tokens") to maxOutput,
            "reasoning_effort" to if (router) null else reasoning(),
            "reasoning" to if (router) reasoning()?.let { json("effort" to it) } else null,
            "service_tier" to speed.takeUnless { it == "default" },
            "response_format" to if (structured) json("type" to "json_object") else null,
            "messages" to JsonArray(messages.map { m ->
                json("role" to m.role, "content" to m.content(false), "tool_call_id" to m.callId,
                    "tool_calls" to m.calls.takeIf { it.isNotEmpty() }?.let { calls ->
                        JsonArray(calls.map { c ->
                            json("type" to "function", "id" to c.id,
                                "function" to json("name" to c.name, "arguments" to c.args.toString()))
                        })
                    })
            }),
            "tools" to if (tools.isEmpty()) null else JsonArray(tools.map {
                json("type" to "function", "function" to it.definition())
            })
        )
    }

    override fun parse(value: JsonObject, output: Output) = with(output) {
        usage(value.obj("usage"))
        val choice = value.list("choices").firstOrNull() ?: return@with
        when (choice.text("finish_reason")) {
            "length" -> limitReached = true
            "content_filter", "error" -> error("Completion stopped by provider")
        }
        if (choice.text("finish_reason") in setOf("stop", "tool_calls", "function_call", "length")) complete = true
        val msg = choice.obj("delta") ?: choice.obj("message") ?: return@with
        text.append(msg.text("content") ?: msg.text("refusal").orEmpty())
        msg.list("tool_calls").forEachIndexed { index, call ->
            val part = partial(call.num("index") ?: index)
            part.requireArguments = true
            call.text("id")?.let { part.id = it }
            val function = call.obj("function") ?: return@forEachIndexed
            part.name += function.text("name").orEmpty()
            part.args.append(function.text("arguments").orEmpty())
        }
    }
}

internal object Responses : ProtocolAdapter {
    override fun url(profile: ProviderProfile) = profile.path("responses")
    override fun body(profile: ProviderProfile, messages: List<Message>, tools: List<ToolSpec>) = with(profile) {
        json(
            "model" to model, "store" to false, "stream" to streaming, "temperature" to temperature,
            "max_output_tokens" to maxOutput,
            "service_tier" to speed.takeUnless { it == "default" },
            "reasoning" to reasoning()?.let { json("effort" to it) },
            "include" to if (host == "api.openai.com" || azure || reasoning() != null)
                JsonArray(listOf(JsonPrimitive("reasoning.encrypted_content"))) else null,
            "text" to if (structured) json("format" to json("type" to "json_object")) else null,
            "input" to buildJsonArray {
                messages.forEach { m ->
                    if (m.role == "tool") {
                        add(json("type" to "function_call_output", "call_id" to m.callId, "output" to m.text))
                    } else {
                        if (m.text.isNotEmpty() || m.image != null) add(json("role" to m.role, "content" to m.content(true)))
                        for (call in m.calls) {
                            call.signature?.takeIf { it.startsWith("rs:") }?.let {
                                add(json("type" to "reasoning", "encrypted_content" to it.removePrefix("rs:"), "summary" to JsonArray(emptyList())))
                            }
                            add(json("type" to "function_call", "call_id" to call.id, "name" to call.name,
                                "arguments" to call.args.toString()))
                        }
                    }
                }
            },
            "tools" to if (tools.isEmpty()) null else JsonArray(tools.map {
                JsonObject(it.definition() + json("type" to "function", "strict" to false))
            })
        )
    }

    // response.completed is authoritative for tool arguments. Never execute intermediate deltas.
    override fun parse(value: JsonObject, output: Output) {
        val response = when (value.text("type")) {
            "response.output_text.delta", "response.refusal.delta" -> {
                output.text.append(value.text("delta").orEmpty())
                return
            }
            "response.completed" -> value.obj("response") ?: error("Missing completed response")
            "response.failed", "response.incomplete" -> error("Provider could not complete the response")
            else -> if (value["output"] != null) value else return
        }
        check(response.text("status") in setOf(null, "completed")) { "Incomplete response" }
        output.usage(response.obj("usage"))
        val needText = output.text.isEmpty()
        var reasoning: String? = null
        for (item in response.list("output")) {
            when (item.text("type")) {
                "reasoning" -> reasoning = item.text("encrypted_content")?.let { "rs:" + it }
                "message" -> if (needText) item.list("content").forEach {
                    output.text.append(it.text("text") ?: it.text("refusal").orEmpty())
                }
                "function_call" -> output.partial().apply {
                    check(item.text("status") in setOf(null, "completed")) { "Incomplete function call" }
                    requireArguments = true
                    id = item.text("call_id")?.takeIf { it.isNotBlank() } ?: error("Missing function call ID")
                    name = item.text("name").orEmpty()
                    args.append(item.text("arguments").orEmpty())
                    signature = reasoning
                    reasoning = null
                }
            }
        }
        output.complete = true
    }
}
