package dev.codex.providers

import dev.codex.core.*
import kotlinx.serialization.json.*

internal object Gemini : ProtocolAdapter {
    override fun url(profile: ProviderProfile) = with(profile) {
        val operation = if (streaming) ":streamGenerateContent" else ":generateContent"
        path("models").newBuilder().addPathSegment(model.removePrefix("models/") + operation).apply {
            if (streaming) addQueryParameter("alt", "sse")
        }.build()
    }
    override fun body(profile: ProviderProfile, messages: List<Message>, tools: List<ToolSpec>) = with(profile) {
        json(
            "systemInstruction" to messages.system()?.let { json("parts" to JsonArray(listOf(json("text" to it)))) },
            "generationConfig" to json("temperature" to temperature, "maxOutputTokens" to maxOutput,
                "responseMimeType" to if (structured) "application/json" else null,
                "thinkingConfig" to reasoning()?.let { json("thinkingLevel" to it.uppercase()) }),
            "contents" to messages.dialog("parts", "model") { m -> buildList {
                if (m.role == "tool") {
                    add(json("functionResponse" to json("name" to m.name, "response" to json("result" to m.text))))
                } else {
                    if (m.image != null) add(json("inlineData" to json("mimeType" to m.mimeType, "data" to m.base64)))
                    if (m.text.isNotEmpty()) add(json("text" to m.text))
                    m.calls.forEach { c -> add(json(
                        "functionCall" to json("name" to c.name, "args" to c.args),
                        "thoughtSignature" to c.signature?.takeUnless { it.startsWith("rs:") })) }
                }
            } },
            "tools" to if (tools.isEmpty()) null else buildJsonArray {
                add(json("functionDeclarations" to JsonArray(tools.map {
                    json("name" to it.name, "description" to it.description, "parametersJsonSchema" to it.schema)
                })))
            }
        )
    }
    override fun parse(value: JsonObject, output: Output) {
        output.usage(value.obj("usageMetadata"))
        val candidate = value.list("candidates").firstOrNull() ?: return
        when (candidate.text("finishReason")) {
            null -> Unit
            "STOP" -> output.complete = true
            "MAX_TOKENS" -> { output.complete = true; output.limitReached = true }
            else -> error("Provider stopped generation")
        }
        for (part in candidate.obj("content")?.list("parts").orEmpty()) {
            if (part.text("thought") == "true") continue
            output.text.append(part.text("text").orEmpty())
            part.obj("functionCall")?.let { call -> output.partial().apply {
                id = call.text("id")
                name = call.text("name").orEmpty()
                args.append(call.obj("args") ?: json())
                signature = part.text("thoughtSignature")
            } }
        }
    }
}
