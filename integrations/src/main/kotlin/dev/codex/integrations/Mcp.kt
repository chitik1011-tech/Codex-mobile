package dev.codex.integrations

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import okhttp3.*
import java.util.concurrent.atomic.AtomicInteger
import java.io.File
import kotlinx.coroutines.*
import okio.BufferedSource
import okio.buffer
import okio.source

private val names = Regex("[a-zA-Z0-9_.-]{1,100}")
private val protocols = listOf("2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05")

@Serializable enum class McpTransport { HTTP, SSE, STDIO }

@Serializable
data class McpServer(
    val id: String,
    val url: String,
    val enabled: Boolean = true,
    val allowedTools: List<String> = emptyList(),
    val transportType: McpTransport = McpTransport.HTTP
) {
    init {
        require(id.matches(Regex("[A-Za-z][A-Za-z0-9-]{0,15}"))) { "Expected a short server ID, e.g. docs" }
        if (transportType == McpTransport.STDIO) require(nativeName.matches(url)) else safeUrl(url, loopback = true)
        require(allowedTools.size <= 32 && allowedTools.all(names::matches) && allowedTools.distinct() == allowedTools)
    }
}

private val nativeName = Regex("libmcp_[a-zA-Z0-9_]{1,40}[.]so")

/** Only signed, packaged executables are selectable. No paths, arguments or shell from configuration. */
fun stdioServers(directory: String): List<String> {
    if (directory.isBlank()) return emptyList()
    val root = File(directory).canonicalFile
    return root.listFiles().orEmpty().filter {
        nativeName.matches(it.name) && it.canonicalFile == it && it.isFile && it.canExecute() && !it.canWrite()
    }.map { it.name }.sorted()
}

fun parseMcpHeaders(raw: String): Map<String, String> {
    if (raw.isBlank()) return emptyMap()
    require(raw.length <= 16384) { "Header size limit" }
    val obj = parse(raw) as? JsonObject ?: error("Use a JSON object for MCP headers")
    val reserved = setOf("host", "content-length", "transfer-encoding", "connection", "proxy-authorization",
        "mcp-session-id", "mcp-protocol-version", "content-type", "accept", "upgrade", "origin", "trailer")
    require(obj.size <= 32 && obj.keys.distinctBy { it.lowercase() }.size == obj.size) { "Too many or duplicate headers" }
    return obj.mapValues { (key, value) ->
        require(key.matches(Regex("[A-Za-z0-9_-]{1,100}")) && key.lowercase() !in reserved) { "Invalid MCP header name" }
        require(value is JsonPrimitive && value.isString && value.content.all { it.code in 32..126 }) { "Invalid MCP header value" }
        value.content
    }
}

/** Streamable HTTP client. Server requests for sampling, elicitation or local roots are never executed. */
internal class Mcp(
    private val server: McpServer,
    private val token: String,
    http: OkHttpClient = transport,
    private val headers: String = "",
    private val nativeDir: String = "",
    private val workspace: File? = null
) {
    private val url by lazy { safeUrl(server.url, loopback = true) }
    private val custom = parseMcpHeaders(headers)
    private var endpoint: HttpUrl? = null
    private var input: BufferedSource? = null
    private var process: Process? = null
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

    private fun request(): Request.Builder = Request.Builder().url(endpoint ?: url).apply {
        custom.forEach { (k, v) -> header(k, v) }
    }.bearer(token)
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

    private fun events(src: BufferedSource, id: Int): JsonObject {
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
        if (server.transportType == McpTransport.STDIO) {
            val writer = checkNotNull(process).outputStream
            writer.write((payload.toString() + "\n").toByteArray())
            writer.flush()
            if (notify) return buildJsonObject {}
            val src = checkNotNull(input)
            var remaining = 1_048_576L
            while (remaining > 0) {
                val row = src.readUtf8LineStrict(remaining)
                remaining -= row.toByteArray().size + 1
                result(row, id)?.let { return it }
            }
            error("MCP stdio output limit")
        }
        if (server.transportType == McpTransport.SSE) {
            http.exchange(request().post(payload.body()).build()) { it.requireSuccess() }
            return if (notify) buildJsonObject {} else events(checkNotNull(input), id)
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
                "text/event-stream" -> events(response.body!!.source(), id)
                "application/json" -> checkNotNull(result(response.text(), id)) { "Wrong MCP response ID" }
                else -> error("MCP requires JSON or an event stream")
            }
        }
    }

    suspend fun <T> connect(block: suspend Mcp.() -> T): T {
        check(server.enabled) { "MCP server disabled" }
        return withTimeout(90_000) {
            withContext(Dispatchers.IO) {
                when (server.transportType) {
                    McpTransport.HTTP -> negotiate(block)
                    McpTransport.SSE -> legacy(block)
                    McpTransport.STDIO -> stdio(block)
                }
            }
        }
    }

    private suspend fun <T> legacy(block: suspend Mcp.() -> T): T = coroutineScope {
        val call = http.newCall(request().header("Accept", "text/event-stream").build())
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { call.cancel() }
        }
        try {
            call.execute().use { response ->
                response.requireSuccess()
                check(response.body?.contentType()?.subtype == "event-stream") { "Expected SSE endpoint event" }
                val src = checkNotNull(response.body).source()
                input = src
                var kind = ""
                var destination = ""
                var remaining = 8192L
                while (remaining > 0) {
                    val line = src.readUtf8LineStrict(remaining)
                    remaining -= line.toByteArray().size + 1
                    when {
                        line.startsWith("event:") -> kind = line.substringAfter(':').trim()
                        line.startsWith("data:") -> destination = line.substringAfter(':').trim()
                        line.isEmpty() && kind == "endpoint" -> break
                        line.isEmpty() -> { kind = ""; destination = "" }
                    }
                }
                require(kind == "endpoint" && destination.isNotBlank() && remaining > 0) { "Missing MCP POST endpoint" }
                val target = requireNotNull(url.resolve(destination)) { "Invalid MCP POST endpoint" }
                require(target.host == url.host && target.port == url.port && target.scheme == url.scheme &&
                    target.username.isEmpty() && target.password.isEmpty() && target.fragment == null) { "MCP endpoint origin mismatch" }
                endpoint = target
                negotiate(block)
            }
        } catch (_: java.io.IOException) {
            ensureActive()
            error("MCP event stream disconnected")
        } finally {
            watcher.cancel()
            endpoint = null
            input = null
        }
    }

    private suspend fun <T> stdio(block: suspend Mcp.() -> T): T = coroutineScope {
        require(server.url in stdioServers(nativeDir)) { "Bundled MCP process unavailable" }
        val child = ProcessBuilder(File(nativeDir, server.url).absolutePath)
            .directory(requireNotNull(workspace)).apply { environment().clear() }.start()
        process = child
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { child.destroyForcibly() }
        }
        val drain = launch { child.errorStream.use { stream ->
            val buffer = ByteArray(4096)
            try { while (isActive && stream.read(buffer) >= 0) Unit } catch (_: java.io.IOException) { }
        } }
        try {
            child.inputStream.source().buffer().use {
                input = it
                negotiate(block)
            }
        } finally {
            watcher.cancel()
            child.destroyForcibly()
            drain.cancel()
            input = null
            process = null
        }
    }

    private suspend fun <T> negotiate(block: suspend Mcp.() -> T): T {
        try {
            val init = rpc("initialize", buildJsonObject {
                put("protocolVersion", if (server.transportType == McpTransport.SSE) protocols.last() else protocols.first())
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
