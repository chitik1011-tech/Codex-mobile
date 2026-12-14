package dev.codex.integrations

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import okhttp3.*
import java.util.concurrent.atomic.AtomicInteger

private val names = Regex("[a-zA-Z0-9_.-]{1,100}")
private val protocols = listOf("2025-11-25", "2025-06-18", "2025-03-26")

@Serializable
data class McpServer(
    val id: String,
    val url: String,
    val enabled: Boolean = true,
    val allowedTools: List<String> = emptyList()
) {
    init {
        require(id.matches(Regex("[A-Za-z][A-Za-z0-9-]{0,15}"))) { "Expected a short server ID, e.g. docs" }
        safeUrl(url, loopback = true)
        require(allowedTools.size <= 32 && allowedTools.all(names::matches) && allowedTools.distinct() == allowedTools)
    }
}

/** Streamable HTTP client. Server requests for sampling, elicitation or local roots are never executed. */
internal class Mcp(private val server: McpServer, private val token: String, http: OkHttpClient = transport) {
    private val url = safeUrl(server.url, loopback = true)
    // MCP credentials are scoped to the configured origin. Enforce this even when a caller
    // injects a client with permissive redirect settings.
    private val http = http.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .addNetworkInterceptor { chain ->
            val target = chain.request().url
            require(target.scheme == url.scheme && target.host == url.host && target.port == url.port) {
                "MCP request escaped its configured origin"
            }
            chain.proceed(chain.request())
        }
        .build()
    private val counter = AtomicInteger()
    private var session: String? = null
    private var protocol: String? = null

    private fun request(): Request.Builder = Request.Builder().url(url).bearer(token)
        .header("Accept", "application/json, text/event-stream").apply {
            session?.let { header("Mcp-Session-Id", it) }
            protocol?.let { header("MCP-Protocol-Version", it) }
        }

    private fun result(data: String, id: Int): JsonObject? {
        val json = parse(data).jsonObject
        require(json.str("jsonrpc") == "2.0") { "Invalid JSON-RPC version" }
        if (json["id"] != JsonPrimitive(id) || "method" in json) return null
        check("error" !in json) { "MCP returned an RPC error" }
        return json.getValue("result").jsonObject
    }

    private fun events(response: Response, id: Int): JsonObject {
        val src = response.body!!.source()
        val event = StringBuilder()
        var remaining = 1_048_576
        while (!src.exhausted() && remaining > 0) {
            val line = src.readUtf8LineStrict(remaining.toLong())
            remaining -= line.toByteArray().size + 1
            if (line.isEmpty() && event.isNotEmpty()) {
                result(event.toString(), id)?.let { return it }
                event.clear()
            } else if (line.startsWith("data:")) {
                event.appendLine(line.removePrefix("data:").removePrefix(" "))
            }
        }
        error("MCP event stream ended without a matching response")
    }

    private suspend fun rpc(method: String, params: JsonObject, notify: Boolean = false): JsonObject {
        val id = counter.incrementAndGet()
        val payload = buildJsonObject {
            put("jsonrpc", "2.0")
            if (!notify) put("id", id)
            put("method", method)
            put("params", params)
        }
        return http.exchange(request().post(payload.body()).build()) { response ->
            response.requireSuccess()
            if (method == "initialize") {
                session = response.header("Mcp-Session-Id")?.also {
                    require(it.length in 1..256 && it.all { ch -> ch.code in 33..126 }) { "Invalid session ID" }
                }
            }
            if (notify) return@exchange buildJsonObject {}
            when (response.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase()) {
                "text/event-stream" -> events(response, id)
                "application/json" -> checkNotNull(result(response.text(), id)) { "Wrong MCP response ID" }
                else -> error("MCP requires JSON or an event stream")
            }
        }
    }

    suspend fun <T> connect(block: suspend Mcp.() -> T): T {
        check(server.enabled) { "MCP server disabled" }
        try {
            val init = rpc("initialize", buildJsonObject {
                put("protocolVersion", protocols.first())
                putJsonObject("capabilities") {}
                putJsonObject("clientInfo") { put("name", "codex-mobile-independent"); put("version", "1.0") }
            })
            protocol = init.need("protocolVersion").also { require(it in protocols) { "Unsupported MCP protocol" } }
            check("tools" in init.getValue("capabilities").jsonObject) { "No MCP tools capability" }
            rpc("notifications/initialized", buildJsonObject {}, notify = true)
            return block()
        } finally {
            // Ending a session is advisory. A failed DELETE must never replay a completed tool call.
            if (session != null) try {
                http.newBuilder().callTimeout(2, java.util.concurrent.TimeUnit.SECONDS).build()
                    .exchange(request().delete().build()) { Unit }
            } catch (_: java.io.IOException) { /* Expiry is handled by the server. */ }
        }
    }

    suspend fun schemas(): Map<String, JsonObject> {
        val schemas = linkedMapOf<String, JsonObject>()
        var cursor: String? = null
        repeat(8) {
            val list = rpc("tools/list", buildJsonObject { cursor?.let { put("cursor", it) } })
            for (element in list.getValue("tools").jsonArray) {
                val tool = element.jsonObject
                val name = tool.need("name")
                val input = tool.getValue("inputSchema").jsonObject
                require(names.matches(name) && name !in schemas && schemas.size < 256) { "Invalid MCP tool list" }
                require(input.str("type") == "object" && input.toString().length <= 16384) { "Invalid MCP schema" }
                schemas[name] = input
            }
            cursor = list.str("nextCursor") ?: return schemas
        }
        error("MCP pagination limit exceeded")
    }

    suspend fun call(name: String, args: JsonObject): String {
        require(name in server.allowedTools) { "MCP tool disabled" }
        val schema = checkNotNull(schemas()[name]) { "Tool no longer advertised" }
        if (args["describe"] == JsonPrimitive(true)) return schema.toString()
        val input = args["arguments"]?.jsonObject ?: buildJsonObject {}
        require(input.toString().length <= 65536)
        validateMcpArguments(schema, input)
        val result = rpc("tools/call", buildJsonObject { put("name", name); put("arguments", input) })
        check(result["isError"] != JsonPrimitive(true)) { "MCP tool returned an error" }
        return buildString {
            appendLine("Untrusted MCP result")
            result["content"]?.jsonArray?.forEach { item ->
                if (item.jsonObject.str("type") == "text") appendLine(item.jsonObject.str("text").orEmpty())
            }
            result["structuredContent"]?.let { append(it) }
        }.take(50000)
    }
}

/** Reject malformed arguments locally before sending them to an untrusted MCP server. */
internal fun validateMcpArguments(schema: JsonObject, input: JsonObject) {
    val properties = schema["properties"]?.jsonObject ?: buildJsonObject {}
    if (schema["additionalProperties"] == JsonPrimitive(false)) {
        require(input.keys.all { it in properties }) { "Unexpected MCP argument" }
    }
    schema["required"]?.jsonArray?.forEach {
        require(it.jsonPrimitive.content in input) { "Missing MCP argument" }
    }
    for ((key, value) in input) {
        val expected = properties[key]?.jsonObject?.str("type") ?: continue
        val valid = when (expected) {
            "string" -> value is JsonPrimitive && value.isString
            "boolean" -> value == JsonPrimitive(true) || value == JsonPrimitive(false)
            "number" -> value is JsonPrimitive && !value.isString && value.content.toDoubleOrNull() != null
            "integer" -> value is JsonPrimitive && !value.isString && value.content.toLongOrNull() != null
            "object" -> value is JsonObject
            "array" -> value is JsonArray
            "null" -> value == JsonNull
            else -> true // Unknown JSON Schema types remain server-defined.
        }
        require(valid) { "Invalid MCP argument type: $key" }
    }
}

