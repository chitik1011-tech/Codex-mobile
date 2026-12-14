package dev.codex.integrations

import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.File
import java.util.Base64

class GitHubDeviceFlow {
    suspend fun authorize(clientId: String, scope: String = "", showCode: (code: String, uri: String) -> Unit): String {
        require(clientId.matches(Regex("[a-zA-Z0-9_-]{5,100}"))) { "Invalid client ID" }
        suspend fun post(path: String, body: FormBody.Builder): JsonObject {
            val request = Request.Builder().url("https://github.com/login/$path")
                .header("Accept", "application/json").post(body.add("client_id", clientId).build()).build()
            return transport.exchange(request) { parse(it.text(16384)).jsonObject }
        }
        val start = post("device/code", FormBody.Builder().apply { if (scope.isNotBlank()) add("scope", scope) })
        val uri = start.need("verification_uri")
        require(uri == "https://github.com/login/device")
        showCode(start.need("user_code"), uri)
        var interval = start.need("interval").toLong().coerceIn(5, 120)
        return withTimeout(start.need("expires_in").toLong().coerceIn(1, 1800) * 1000) {
            var token: String? = null
            while (token == null) {
                delay(interval * 1000)
                val result = post("oauth/access_token", FormBody.Builder()
                    .add("device_code", start.need("device_code"))
                    .add("grant_type", "urn:ietf:params:oauth:grant-type:device_code"))
                when (result.str("error")) {
                    "authorization_pending" -> Unit
                    "slow_down" -> interval += 5
                    null -> token = result.need("access_token")
                    else -> error("GitHub device authorization declined or expired")
                }
            }
            token
        }
    }
}

internal fun validRepo(value: String): String {
    require(value.matches(Regex("[A-Za-z0-9-]{1,100}/[A-Za-z0-9_.-]{1,100}")) &&
        value.substringAfter('/') !in listOf(".", "..")) { "Expected owner/repository" }
    return value
}

internal fun validPath(path: String): String {
    require(path.length in 1..1024 && path.none { it.isISOControl() || it == '\\' } &&
        path.split('/').none { it.isBlank() || it.lowercase() in listOf(".", "..", ".git") }) { "Invalid path" }
    return path
}

internal fun fileIn(root: File, path: String): File {
    val file = File(root.canonicalFile, validPath(path))
    require(file.canonicalFile == file && file.toPath().startsWith(root.canonicalFile.toPath())) { "Unsafe path" }
    return file
}

internal fun validBranch(value: String): String {
    require(value.matches(Regex("[a-zA-Z0-9_./-]{1,220}")) && ".." !in value) { "Invalid branch name" }
    return validPath(value)
}

internal fun JsonObject.numeric(key: String) = need(key).toLong().also { require(it > 0) }
internal fun JsonObject.repo() = validRepo(need("repo"))
internal fun JsonObject.branch() = validBranch(need("branch"))

internal class GitHub(
    private val token: String,
    private val client: OkHttpClient = transport,
    private val base: HttpUrl = "https://api.github.com/".toHttpUrl()
) {
    private fun request(path: String, query: Map<String, String?> = emptyMap(), accept: String = "application/vnd.github+json"): Request.Builder {
        val url = base.newBuilder().addPathSegments(path).apply {
            for ((k, v) in query) if (v != null) addQueryParameter(k, v)
        }.build()
        return Request.Builder().url(url).bearer(token).header("Accept", accept).header("User-Agent", "Codex-Mobile-Independent")
    }

    suspend fun api(path: String, data: JsonObject? = null, method: String = "POST", query: Map<String, String?> = emptyMap()): JsonElement {
        val req = request(path, query).apply { if (data != null) method(method, data.body()) }.build()
        return client.exchange(req) { if (it.code == 204) buildJsonObject { put("status", "unchanged") } else parse(it.text(6_000_000)) }
    }

    suspend fun read(a: JsonObject): String {
        val page = (a.str("page") ?: "1").toInt().coerceIn(1, 10000)
        val query = mapOf("page" to page.toString(), "per_page" to "20")
        val action = a.need("action")
        if (action == "account") return compact(api("user"))
        if (action == "repos") return compact(api("user/repos", query = query))
        val repo = "repos/${a.repo()}"
        val result = when (action) {
            "commits" -> api("$repo/commits", query = query + ("sha" to a.str("branch")?.let(::validBranch)))
            "branches", "issues", "pulls" -> api("$repo/$action", query = query)
            "issue" -> api("$repo/issues/${a.numeric("id")}")
            "runs", "artifacts" -> {
                val key = if (action == "runs") "workflow_runs" else action
                api("$repo/actions/$action", query = query).jsonObject.getValue(key)
            }
            "jobs" -> api("$repo/actions/runs/${a.numeric("id")}/jobs", query = query).jsonObject.getValue("jobs")
            "files" -> {
                val path = a.str("path")?.takeIf(String::isNotEmpty)?.let { "/" + validPath(it) }.orEmpty()
                val response = api("$repo/contents$path", query = mapOf("ref" to a.str("branch")?.let(::validBranch)))
                if (response is JsonObject && response.str("encoding") == "base64") {
                    val text = Base64.getMimeDecoder().decode(response.str("content").orEmpty()).toString(Charsets.UTF_8)
                    return "sha=${response.need("sha")}\n$text".take(50000)
                }
                response
            }
            "diff" -> {
                val req = request("$repo/pulls/${a.numeric("id")}", accept = "application/vnd.github.diff").build()
                return client.exchange(req) { it.text().take(50000) }
            }
            else -> error("Unknown GitHub query")
        }
        return compact(result)
    }

    private fun compact(result: JsonElement): String {
        val keys = setOf("id", "login", "name", "full_name", "private", "default_branch", "path", "sha", "type", "number",
            "title", "body", "html_url", "state", "status", "conclusion", "head_branch", "expired", "size_in_bytes")
        fun one(obj: JsonObject) = buildJsonObject {
            obj.filterKeys { it in keys }.forEach { (k, v) -> put(k, v) }
            (obj["commit"] as? JsonObject)?.str("message")?.let { put("message", it.take(2048)) }
        }
        return (if (result is JsonArray) JsonArray(result.map { one(it.jsonObject) }) else one(result.jsonObject)).toString().take(50000)
    }

    suspend fun write(a: JsonObject): String {
        require(token.isNotBlank()) { "Connect GitHub first" }
        val action = a.need("action")
        if (action == "create_repo") return compact(api("user/repos", buildJsonObject {
            put("name", a.need("name")); put("private", true); put("auto_init", true)
        }))
        val repo = "repos/${a.repo()}"
        if (action == "put_file") ensurePublishable(a.need("path"))
        val branch = if (action == "create_issue") "" else a.branch()
        val result = when (action) {
            "put_file" -> api("$repo/contents/${validPath(a.need("path"))}", buildJsonObject {
                put("message", a.need("message")); put("branch", branch)
                put("content", Base64.getEncoder().encodeToString(requireNotNull(a.str("content")).toByteArray()))
                a.str("sha")?.let { put("sha", it) }
            }, "PUT").jsonObject.getValue("commit")
            "branch" -> {
                val sha = api("$repo/git/ref/heads/${validBranch(a.need("base"))}").jsonObject.getValue("object").jsonObject.need("sha")
                api("$repo/git/refs", buildJsonObject { put("ref", "refs/heads/$branch"); put("sha", sha) })
            }
            "merge" -> api("$repo/merges", buildJsonObject { put("base", a.need("base")); put("head", branch) })
            "pull_request", "create_issue" -> {
                val isPr = action == "pull_request"
                api("$repo/" + if (isPr) "pulls" else "issues", buildJsonObject {
                    if (isPr) { put("base", a.need("base")); put("head", branch) }
                    put("title", a.need("title")); put("body", a.str("body").orEmpty())
                })
            }
            else -> error("Unknown GitHub mutation")
        }
        return compact(result)
    }

    suspend fun artifact(a: JsonObject, root: File): String {
        val id = a.numeric("id")
        val path = "repos/${a.repo()}/actions/artifacts/$id/zip"
        val download = client.exchange(request(path).build()) { response ->
            check(response.code == 302) { "Artifact unavailable (HTTP ${response.code})" }
            safeUrl(checkNotNull(response.header("Location")), query = true)
        }
        // A signed URL is a separate origin. Never forward the GitHub credential.
        val dest = fileIn(root, "artifact-$id.zip")
        publicWeb.exchange(Request.Builder().url(download).build()) { response ->
            response.requireSuccess()
            check(dest.createNewFile()) { "File already exists" }
            try {
                response.body!!.byteStream().use { input -> dest.outputStream().use { out ->
                    val block = ByteArray(32768)
                    var total = 0L
                    while (true) {
                        val size = input.read(block)
                        if (size < 0) break
                        total += size
                        require(total <= 256L * 1024 * 1024) { "Archive larger than 256 MiB" }
                        out.write(block, 0, size)
                    }
                } }
            } catch (failure: Exception) {
                dest.delete()
                throw failure
            }
        }
        return dest.name
    }
}
