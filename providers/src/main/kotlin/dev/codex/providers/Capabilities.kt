package dev.codex.providers

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Advisory data only. Catalog entries cannot supply a destination, headers, or a paid tier. */
@Serializable
data class DiscoveredModel(
    val id: String,
    val baseUrl: String,
    val protocol: Protocol,
    val efforts: List<String>? = null,
    val tools: Boolean? = null,
    val images: Boolean? = null,
    val structured: Boolean? = null,
    val context: Int? = null,
    val maxOutput: Int? = null
) {
    internal fun matches(p: ProviderProfile) = id == p.model && protocol == p.protocol && baseUrl == p.baseUrl
}

private val common = listOf("low", "medium", "high")
private val extended = common + "xhigh"
private val allLevels = listOf("none", "minimal") + extended + "max"
private val openAiFast = setOf(
    "gpt-6.3-astra", "gpt-6.2-astra", "gpt-6.2-sol", "gpt-6.1-terra", "gpt-6.1-sol",
    "gpt-6-luna", "gpt-6-astra", "gpt-6-sol", "gpt-5.6-sol", "gpt-5.6-terra", "gpt-5.6-luna",
    "gpt-5.5", "gpt-5.4", "gpt-5.4-mini", "gpt-5.2", "gpt-5.1", "gpt-4.1", "gpt-4.1-mini", "gpt-4o", "gpt-4o-mini"
)
private val openAiUltra = setOf("gpt-6.2-astra", "gpt-6.2-sol", "gpt-6-astra", "gpt-6.1-sol")
private val anthropicFast = setOf("claude-fable-5-2", "claude-mythos-5-2", "claude-opus-5-5")

internal val ProviderProfile.host get() = baseUrl.trim().toHttpUrlOrNull()?.host.orEmpty()
internal val ProviderProfile.azure get() = host.endsWith(".openai.azure.com") || host.endsWith(".services.ai.azure.com")
private val snapshot = Regex("-[0-9]{4}-[0-9]{2}-[0-9]{2}$")
private val ProviderProfile.family get() = model.removePrefix("models/").replace(snapshot, "")

internal fun ProviderProfile.knownSpeeds(): List<String> = buildList {
    add("default")
    if (host == "api.openai.com" && protocol in setOf(Protocol.CHAT, Protocol.RESPONSES)) {
        if (family in openAiFast) add("priority")
        if (protocol == Protocol.RESPONSES && family in openAiUltra) add("ultrafast")
    }
    if (host == "api.anthropic.com" && protocol == Protocol.ANTHROPIC && model in anthropicFast) add("priority")
}

/** null = unknown, advanced users may supply their server's own value. Empty = unsupported. */
internal fun ProviderProfile.knownEfforts(): List<String>? {
    discovered?.takeIf { it.matches(this) }?.efforts?.let { return it }
    return when (protocol) {
        Protocol.ANTHROPIC -> when (family) {
            in anthropicFast, "claude-haiku-5-5", "claude-sonnet-5-5", "claude-sonnet-5",
            "claude-opus-5", "claude-opus-4-8", "claude-opus-4-7", "claude-fable-5-1", "claude-mythos-5-1",
            "claude-fable-5", "claude-mythos-5" -> extended + "max"
            "claude-opus-4-6", "claude-sonnet-4-6" -> common + "max"
            "claude-opus-4-5" -> common
            else -> null
        }
        Protocol.GEMINI -> when (family) {
            "gemini-3.8-flash", "gemini-3.1-pro-preview" -> common
            "gemini-3.6-flash", "gemini-3.5-flash-lite", "gemini-3.1-flash-lite", "gemini-3-flash-preview" -> listOf("minimal") + common
            "gemini-3-pro-preview" -> listOf("low", "high")
            "gemini-2.5-pro", "gemini-2.5-flash", "gemini-2.5-flash-lite" -> emptyList() // thinkingBudget only
            else -> null
        }
        Protocol.RESPONSES, Protocol.CHAT -> when (family) {
            "gpt-6.3-astra", "gpt-6.2-astra", "gpt-6.2-sol", "gpt-6-astra", "gpt-6.1-sol" -> extended + "max"
            "gpt-6-sol", "gpt-6-luna", "gpt-6.1-terra", "gpt-5.6-sol", "gpt-5.6", "gpt-5.6-terra", "gpt-5.6-luna" -> listOf("none") + extended + "max"
            "gpt-5.3-codex", "gpt-5.2-codex", "gpt-5.1-codex-max" -> extended
            "gpt-5.5", "gpt-5.4", "gpt-5.4-mini", "gpt-5.4-nano", "gpt-5.2" -> listOf("none") + extended
            "gpt-5.1" -> listOf("none") + common
            "gpt-5", "gpt-5-mini", "gpt-5-nano" -> listOf("minimal") + common
            "gpt-5-codex", "gpt-5.1-codex", "o1", "o3", "o3-mini", "o4-mini", "gpt-oss:20b", "gpt-oss:120b" -> common
            "gpt-4o", "gpt-4o-mini", "gpt-4.1", "gpt-4.1-mini", "gpt-4.1-nano" -> emptyList()
            else -> null
        }
    }
}

internal fun ProviderProfile.requireToolSupport() {
    if (host == "api.openai.com" && protocol == Protocol.CHAT) {
        require(family !in setOf("gpt-6.1-terra", "gpt-6.1-sol", "gpt-6-astra")) { "Choose Responses for tools with this model" }
        require(family !in setOf("gpt-6-luna", "gpt-6-sol") || reasoning() == "none") {
            "Choose Responses or set reasoning to none for tool calls with this model"
        }
    }
}

private fun JsonObject.strings(key: String) = (get(key) as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }

internal fun ProviderProfile.discover(item: JsonObject, isGoogleList: Boolean): DiscoveredModel? {
    val id = if (isGoogleList) item.text("name")?.removePrefix("models/") else item.text("id")
    if (id == null || id.isBlank() || id.length > 1024 || id.any { it.isISOControl() }) return null
    if (protocol == Protocol.GEMINI && item.strings("supportedGenerationMethods")?.contains("generateContent") == false) return null
    val params = item.strings("supported_parameters")
    val reasoning = item.obj("reasoning")
    val caps = item.obj("capabilities")
    val levels = caps?.obj("effort")
    val options = when {
        levels?.text("supported") == "false" -> emptyList()
        levels != null -> allLevels.filter { levels.obj(it)?.text("supported") == "true" }.takeIf { it.isNotEmpty() }
        reasoning != null -> {
            val supported = when (reasoning["supported_efforts"]) {
                JsonNull -> allLevels
                else -> reasoning.strings("supported_efforts").orEmpty()
            }
            allLevels.filter { it in supported && (it != "none" || reasoning.text("mandatory") != "true") }
        }
        params != null && "reasoning" !in params && "reasoning_effort" !in params -> emptyList()
        else -> null
    }
    val input = (item.num("inputTokenLimit") ?: item.num("max_input_tokens"))?.takeIf { it > 0 }
    val output = (item.num("outputTokenLimit") ?: item.num("max_tokens")
        ?: item.obj("top_provider")?.num("max_completion_tokens"))?.takeIf { it > 0 }
    // A separate input limit is a conservative total budget until the engine knows actual output length.
    val total = item.num("context_length") ?: input
    return DiscoveredModel(
        id, baseUrl, protocol, options,
        tools = params?.contains("tools"),
        images = caps?.obj("image_input")?.text("supported")?.toBooleanStrictOrNull()
            ?: item.obj("architecture")?.strings("input_modalities")?.contains("image"),
        structured = caps?.obj("structured_outputs")?.text("supported")?.toBooleanStrictOrNull()
            ?: params?.let { "response_format" in it || "structured_outputs" in it },
        context = total?.takeIf { it > 1 }, maxOutput = output
    )
}
