package dev.codex.integrations

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal val transport = OkHttpClient.Builder()
    .callTimeout(90, TimeUnit.SECONDS)
    .readTimeout(45, TimeUnit.SECONDS)
    .followRedirects(false).followSslRedirects(false)
    .retryOnConnectionFailure(false).build()

internal val publicWeb = transport.newBuilder().dns(object : Dns {
    override fun lookup(hostname: String) = Dns.SYSTEM.lookup(hostname).also { addresses ->
        if (addresses.any { ip ->
                ip.isSiteLocalAddress || ip.isLoopbackAddress || ip.isMulticastAddress ||
                    ip.isLinkLocalAddress || ip.isAnyLocalAddress ||
                    (ip.address.size == 16 && (ip.address.first().toInt() and 254) == 252)
            }) throw UnknownHostException("Public internet addresses only")
    }
}).build()

internal fun safeUrl(raw: String, loopback: Boolean = false, query: Boolean = false): HttpUrl {
    val url = raw.toHttpUrl()
    require(url.isHttps || (loopback && url.host in setOf("127.0.0.1", "localhost", "::1"))) { "HTTPS required" }
    require(url.username.isEmpty() && url.password.isEmpty() && url.fragment == null && (query || url.query == null)) {
        "Use a plain endpoint and store credentials separately"
    }
    return url
}

internal fun Request.Builder.bearer(secret: String): Request.Builder = apply {
    if (secret.isNotBlank()) {
        require(secret.all { it.code in 33..126 }) { "Invalid access token format" }
        header("Authorization", "Bearer $secret")
    }
}

internal fun JsonObject.body() = toString().toRequestBody("application/json; charset=utf-8".toMediaType())
internal fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.need(key: String) = requireNotNull(str(key)?.takeIf { it.isNotBlank() }) { "Missing $key" }
internal fun Response.requireSuccess() { check(isSuccessful) { "HTTP $code" } }
internal fun Response.bytes(limit: Int = 1_048_576): ByteArray {
    requireSuccess()
    val src = checkNotNull(body).source()
    check(!src.request(limit.toLong() + 1)) { "Response size exceeds limit" }
    return src.readByteArray()
}
internal fun Response.text(limit: Int = 1_048_576) = bytes(limit).toString(Charsets.UTF_8)
internal fun parse(raw: String): JsonElement {
    var level = 0
    var quoted = false
    var escaped = false
    for (ch in raw) {
        if (escaped) escaped = false
        else if (quoted && ch == '\\') escaped = true
        else if (ch == '"') quoted = !quoted
        else if (!quoted && (ch == '[' || ch == '{')) require(++level <= 48) { "JSON nesting limit" }
        else if (!quoted && (ch == ']' || ch == '}')) level--
    }
    return try { Json.parseToJsonElement(raw) } catch (_: IllegalArgumentException) { error("Malformed JSON") }
}

/** Consume the whole response in the callback so cancellation interrupts blocked body reads. */
internal suspend fun <T> OkHttpClient.exchange(request: Request, read: (Response) -> T): T =
    suspendCancellableCoroutine { continuation ->
        val call = newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWithException(IOException("Network request failed (${e.javaClass.simpleName})"))
            }
            override fun onResponse(call: Call, response: Response) {
                try {
                    continuation.resume(response.use(read))
                } catch (e: IOException) {
                    onFailure(call, e)
                } catch (e: Exception) {
                    continuation.resumeWithException(e)
                }
            }
        })
    }
