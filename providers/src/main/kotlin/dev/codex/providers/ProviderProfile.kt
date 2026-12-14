package dev.codex.providers

import kotlinx.serialization.Serializable
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@Serializable enum class Protocol { RESPONSES, CHAT, ANTHROPIC, GEMINI }
@Serializable enum class Auth { BEARER, API_KEY, GOOGLE, CUSTOM_HEADER, NONE }

/** Capability switches describe the selected model. Credentials stay outside the profile. */
@Serializable
data class ProviderProfile(
    val name: String,
    val baseUrl: String,
    val model: String,
    val protocol: Protocol = Protocol.CHAT,
    val auth: Auth = Auth.BEARER,
    /** Header name and prefix for providers with a non-standard API-key header. */
    val authHeaderName: String = "X-API-Key",
    val authPrefix: String = "",
    val context: Int = 32768,
    val maxOutput: Int = 4096,
    val temperature: Double? = null,
    val effort: String = "",
    val timeout: Int = 120,
    val streaming: Boolean = true,
    val tools: Boolean = true,
    val images: Boolean = false,
    val structured: Boolean = false,
    val fallback: String = "",
    val speed: String = "default",
    val discovered: DiscoveredModel? = null
) {
    val efforts: List<String> get() = knownEfforts().orEmpty()
    val speeds: List<String> get() = knownSpeeds()
    val supportsFast: Boolean get() = "priority" in speeds

    /** Never transfer a paid override, an unrecognized effort or another provider's metadata. */
    fun selectModel(id: String, catalog: List<DiscoveredModel> = emptyList()): ProviderProfile {
        val updated = copy(model = id.trim())
        val info = catalog.firstOrNull { it.matches(updated) } ?: discovered?.takeIf { it.matches(updated) }
        val next = updated.copy(discovered = info)
        val limit = minOf(context, info?.context ?: context)
        return next.copy(
            effort = effort.takeIf { it in next.efforts || (model == next.model && next.knownEfforts() == null) }.orEmpty(),
            speed = if (model == next.model && speed in next.speeds) speed else "default",
            tools = tools && info?.tools != false,
            images = images && info?.images != false,
            structured = structured && info?.structured != false,
            context = limit,
            maxOutput = minOf(maxOutput, info?.maxOutput ?: maxOutput, if (maxOutput < limit) limit else maxOf(1, limit / 2))
        )
    }

    fun validate(requireModel: Boolean = true) {
        endpoint()
        require(name.isNotBlank()) { "Enter a provider name" }
        require(!requireModel || model.isNotBlank()) { "Enter a model ID" }
        require(maxOutput > 0 && context > maxOutput) { "Context must exceed the positive output token limit" }
        require(speed in speeds) { "Speed is unavailable for this model and endpoint" }
        knownEfforts()?.let { allowed ->
            reasoning()?.let { require(it in allowed) { "Unsupported reasoning effort for this model" } }
        }
        discovered?.takeIf { it.matches(this) }?.let { info ->
            require(!tools || info.tools != false) { "This model does not support tools" }
            require(!images || info.images != false) { "This model does not support images" }
            require(!structured || info.structured != false) { "This model does not support JSON output" }
            require(context <= (info.context ?: Int.MAX_VALUE)) { "Context exceeds the model limit" }
            require(maxOutput <= (info.maxOutput ?: Int.MAX_VALUE)) { "Output exceeds the model limit" }
        }
        require(timeout in 1..3600) { "Timeout must be 1–3600 seconds" }
        if (auth == Auth.CUSTOM_HEADER) {
            require(authHeaderName.matches(Regex("^[A-Za-z0-9-]+$"))) { "Invalid authentication header name" }
            require(authHeaderName.lowercase() !in setOf("host", "content-length", "transfer-encoding", "connection", "proxy-authorization")) {
                "Authentication header cannot override a transport header"
            }
        }
        require(temperature == null || temperature in 0.0..2.0) { "Temperature must be 0–2" }
        if (temperature != null) {
            if (protocol == Protocol.ANTHROPIC) {
                require(temperature <= 1 && !model.startsWith("claude-opus-4-7") && !model.startsWith("claude-opus-4-8") &&
                    !Regex("^claude-[a-z]+-5(-|$)").containsMatchIn(model)) { "Clear temperature or choose a supported value for this Claude model" }
            }
            if (host == "api.openai.com" && protocol in setOf(Protocol.RESPONSES, Protocol.CHAT) &&
                (model.startsWith("gpt-5") || model.startsWith("gpt-6") || Regex("^o[1-9]").containsMatchIn(model))) {
                require("none" in efforts && (reasoning() == "none" || reasoning() == null && Regex("^gpt-5[.][124]").containsMatchIn(model))) {
                    "Clear temperature when using a reasoning model"
                }
            }
        }
    }

    internal fun endpoint(): HttpUrl {
        val url = requireNotNull(baseUrl.trim().trimEnd('/').toHttpUrlOrNull()) { "Invalid API base URL" }
        require(url.isHttps || url.host in setOf("localhost", "127.0.0.1", "::1")) { "Use HTTPS outside localhost" }
        require(url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null) {
            "Use the key or header fields for credentials. Provide only the API base URL."
        }
        return url
    }

    companion object {
        val presets = listOf(
            ProviderProfile("OpenAI", "https://api.openai.com/v1", "gpt-5.4-mini", Protocol.RESPONSES, images = true),
            ProviderProfile("OpenAI Chat", "https://api.openai.com/v1", "gpt-5.4-mini", Protocol.CHAT, images = true),
            ProviderProfile("Azure OpenAI", "", "", Protocol.RESPONSES, Auth.CUSTOM_HEADER, authHeaderName = "api-key"),
            ProviderProfile("Anthropic", "https://api.anthropic.com/v1", "claude-sonnet-4-6", Protocol.ANTHROPIC, Auth.API_KEY, images = true),
            ProviderProfile("Google Gemini", "https://generativelanguage.googleapis.com/v1beta", "gemini-3.5-flash-lite", Protocol.GEMINI, Auth.GOOGLE, images = true),
            ProviderProfile("OpenRouter", "https://openrouter.ai/api/v1", "openai/gpt-5-mini"),
            ProviderProfile("DeepSeek", "https://api.deepseek.com", "deepseek-flash"),
            ProviderProfile("Groq", "https://api.groq.com/openai/v1", ""),
            ProviderProfile("xAI", "https://api.x.ai/v1", ""),
            ProviderProfile("Mistral", "https://api.mistral.ai/v1", "mistral-small-latest"),
            ProviderProfile("Together AI", "https://api.together.ai/v1", ""),
            ProviderProfile("Fireworks AI", "https://api.fireworks.ai/inference/v1", ""),
            ProviderProfile("Ollama", "http://127.0.0.1:11434/v1", "", auth = Auth.NONE),
            ProviderProfile("LM Studio", "http://127.0.0.1:1234/v1", "", auth = Auth.NONE),
            ProviderProfile("OpenAI-compatible", "", "")
        )
    }
}
