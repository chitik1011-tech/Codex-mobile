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
    val fallback: String = ""
) {
    fun validate(requireModel: Boolean = true) {
        endpoint()
        require(name.isNotBlank()) { "Enter a provider name" }
        require(!requireModel || model.isNotBlank()) { "Enter a model ID" }
        require(maxOutput > 0 && context > maxOutput) { "Context must exceed the positive output token limit" }
        require(timeout in 1..3600) { "Timeout must be 1–3600 seconds" }
        if (auth == Auth.CUSTOM_HEADER) {
            require(authHeaderName.matches(Regex("^[A-Za-z0-9-]+$"))) { "Invalid authentication header name" }
            require(authHeaderName.lowercase() !in setOf("host", "content-length", "transfer-encoding", "connection", "proxy-authorization")) {
                "Authentication header cannot override a transport header"
            }
        }
        require(temperature == null || temperature in 0.0..2.0) { "Temperature must be 0–2" }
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
            ProviderProfile("OpenAI", "https://api.openai.com/v1", "gpt-5-mini", Protocol.RESPONSES, images = true),
            ProviderProfile("Anthropic", "https://api.anthropic.com/v1", "claude-sonnet-4-6", Protocol.ANTHROPIC, Auth.API_KEY, images = true),
            ProviderProfile("Google Gemini", "https://generativelanguage.googleapis.com/v1beta", "gemini-2.5-flash", Protocol.GEMINI, Auth.GOOGLE, images = true),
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
