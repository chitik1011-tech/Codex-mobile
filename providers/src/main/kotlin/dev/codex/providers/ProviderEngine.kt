package dev.codex.providers

import dev.codex.core.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.JsonObject
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

private const val LIMIT = 16L * 1024 * 1024
private val sharedClient by lazy {
    OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).build()
}
private class HttpFailure(val status: Int) : IOException("Provider returned HTTP $status")

/** Thread-safe. Calls share sockets, never accumulators, cancellation or conversation state. */
class ProviderEngine(
    private val profile: ProviderProfile,
    private val apiKey: String = "",
    headers: Map<String, String> = emptyMap()
) : Model {
    private val headers = headers.toMap()
    private val client by lazy {
        sharedClient.newBuilder().apply {
            callTimeout(profile.timeout.toLong(), TimeUnit.SECONDS)
            readTimeout(profile.timeout.toLong(), TimeUnit.SECONDS)
        }.build()
    }

    suspend fun models(): List<String> = catalog().map { it.id }

    suspend fun catalog(): List<DiscoveredModel> = withContext(Dispatchers.IO) {
        profile.validate(requireModel = false)
        val models = sortedMapOf<String, DiscoveredModel>()
        val base = profile.path("models")
        var url = base
        val seen = mutableSetOf<String>()
        repeat(32) {
            val page = send(url) { parseObject(it.bounded()) }
            check(page["data"] is kotlinx.serialization.json.JsonArray || page["models"] is kotlinx.serialization.json.JsonArray) { "Unexpected model list" }
            for (field in listOf("data", "models")) {
                for (entry in page.list(field)) {
                    val model = profile.discover(entry, field == "models") ?: continue
                    models[model.id] = model
                    check(models.size <= 20_000) { "Provider catalog exceeds model limit" }
                }
            }
            val cursor = when (profile.protocol) {
                Protocol.GEMINI -> "pageToken" to page.text("nextPageToken")
                Protocol.ANTHROPIC -> "after_id" to page.text("last_id")?.takeIf { page.text("has_more") == "true" }
                else -> null
            } ?: return@withContext models.values.toList()
            val token = cursor.second?.takeIf { it.isNotBlank() && seen.add(it) } ?: return@withContext models.values.toList()
            url = base.newBuilder().addQueryParameter(cursor.first, token).build()
        }
        return@withContext models.values.toList()
    }

    override suspend fun complete(messages: List<Message>, tools: List<ToolSpec>, onText: suspend (String) -> Unit): Reply =
        withContext(Dispatchers.IO) { generate(messages, tools, onText) }

    private suspend fun generate(messages: List<Message>, tools: List<ToolSpec>, onText: suspend (String) -> Unit): Reply {
        profile.validate()
        for (m in messages) m.image?.let {
            require(profile.images && m.role == "user" && it.length <= LIMIT &&
                Regex("^data:image/(png|jpeg|webp|gif);base64,").containsMatchIn(it)) { "Unsupported image or images disabled" }
        }
        val input = if (profile.structured) listOf(Message("system", "Respond with a JSON object.")) + messages else messages
        val available = if (profile.tools) tools else emptyList()
        suspend fun attempt(p: ProviderProfile): Reply {
            p.validate()
            if (available.isNotEmpty()) p.requireToolSupport()
            val adapter = p.adapter
            val body = adapter.body(p, input, available)
            return send(adapter.url(p), body) { response ->
                val output = Output()
                suspend fun consume(data: String) {
                    val obj = parseObject(data)
                    check(obj["error"].let { it == null || it == kotlinx.serialization.json.JsonNull } && obj.text("type") != "error") { "Provider rejected the request" }
                    val before = output.text.length
                    adapter.parse(obj, output)
                    if (output.text.length > before) onText(output.text.substring(before))
                }
                if (response.contentType()?.subtype == "event-stream" ||
                    (p.streaming && response.contentType() == null && !response.source().rangeEquals(0, JSON_START))) {
                    response.events { event ->
                        if (event == "[DONE]") {
                            if (p.protocol == Protocol.CHAT) output.chatDone()
                            false
                        } else {
                            consume(event)
                            !(output.complete && p.protocol in setOf(Protocol.RESPONSES, Protocol.ANTHROPIC))
                        }
                    }
                } else consume(response.bounded())
                output.reply(available)
            }
        }
        return try {
            attempt(profile)
        } catch (e: HttpFailure) {
            val fallback = profile.fallback.trim()
            if (fallback.isEmpty() || fallback == profile.model || (e.status !in setOf(404, 408, 429) && e.status !in 500..599)) throw e
            currentCoroutineContext().ensureActive()
            attempt(profile.selectModel(fallback))
        }
    }

    private suspend fun <T> send(url: HttpUrl, body: JsonObject? = null, read: suspend (ResponseBody) -> T): T =
        withContext(Dispatchers.IO) {
            val builder = Request.Builder().url(url)
            if (body != null) builder.post(body.toString().toRequestBody("application/json".toMediaType()))
            if (profile.protocol == Protocol.ANTHROPIC) builder.header("anthropic-version", "2023-06-01")
            if (body != null && profile.streaming) builder.header("Accept", "text/event-stream")
            try {
                for ((k,v) in headers) {
                    require(k.lowercase() !in setOf("host", "content-length", "transfer-encoding", "connection", "proxy-authorization"))
                    builder.header(k,v)
                }
                if (apiKey.isNotBlank()) when (profile.auth) {
                    Auth.BEARER -> builder.header("Authorization", "Bearer " + apiKey.trim())
                    Auth.API_KEY -> builder.header("x-api-key", apiKey.trim())
                    Auth.GOOGLE -> builder.header("x-goog-api-key", apiKey.trim())
                    Auth.CUSTOM_HEADER -> builder.header(profile.authHeaderName.trim(), profile.authPrefix + apiKey.trim())
                    Auth.NONE -> Unit
                }
            } catch (_: IllegalArgumentException) { error("Invalid API key or header") }
            val call = client.newCall(builder.build())
            // A child on the IO dispatcher closes even a blocked streaming read on parent cancellation.
            val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
                try { awaitCancellation() } finally { call.cancel() }
            }
            try {
                ensureActive()
                call.execute().use { response ->
                    if (!response.isSuccessful) throw HttpFailure(response.code)
                    read(checkNotNull(response.body) { "Empty provider response" })
                }
            } catch (e: IOException) {
                ensureActive()
                if (e is HttpFailure) throw e
                throw IOException("Provider connection failed, timed out or was interrupted")
            } finally {
                watcher.cancel()
            }
        }
}

private val JSON_START = okio.ByteString.of(123.toByte())
private fun ResponseBody.bounded(): String {
    check(contentLength() <= LIMIT && !source().request(LIMIT + 1)) { "Provider response too large" }
    return source().readUtf8()
}
private suspend fun ResponseBody.events(receive: suspend (String) -> Boolean) {
    val row = StringBuilder()
    var remaining = LIMIT
    while (!source().exhausted()) {
        currentCoroutineContext().ensureActive()
        val end = source().indexOf('\n'.code.toByte(), 0, remaining)
        check(end >= 0) { "Provider stream too large or truncated" }
        val line = source().readUtf8LineStrict(end)
        remaining -= end + 1
        check(remaining >= 0) { "Provider stream too large" }
        if (line.isEmpty() && row.isNotEmpty()) {
            if (!receive(row.toString())) return
            row.setLength(0)
        } else if (line.startsWith("data:")) {
            if (row.isNotEmpty()) row.append('\n')
            row.append(line.substring(5).trimStart())
        }
    }
}
