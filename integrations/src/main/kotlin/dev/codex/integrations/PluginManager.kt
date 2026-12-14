package dev.codex.integrations

import dev.codex.core.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.Request
import java.io.File
import java.security.MessageDigest

@Serializable
data class PluginConfig(
    val githubEnabled: Boolean = true,
    val githubWrite: Boolean = false,
    val gitEnabled: Boolean = true,
    val httpEnabled: Boolean = false,
    val searchUrl: String = "",
    val servers: List<McpServer> = emptyList(),
    val filesystemEnabled: Boolean = true,
    val terminalEnabled: Boolean = true,
    val editorEnabled: Boolean = true
) {
    init {
        if (searchUrl.isNotBlank()) safeUrl(searchUrl, loopback = true)
        require(servers.size <= 16 && servers.distinctBy { it.id }.size == servers.size) { "Check server IDs" }
        require(servers.sumOf { it.allowedTools.size } <= 64) { "Select at most 64 MCP tools" }
    }

    fun install(server: McpServer) = copy(servers = servers + server)
    fun remove(id: String) = copy(servers = servers.filterNot { it.id == id })
    fun export(): String = Json.encodeToString(this)

    companion object {
        fun importConfig(raw: String): PluginConfig {
            require(raw.length <= 131072)
            val parsed = Json.decodeFromJsonElement<PluginConfig>(parse(raw))
            // Imported tools require explicit local opt-in before use.
            return parsed.copy(githubWrite = false, httpEnabled = false, searchUrl = "",
                servers = parsed.servers.map { it.copy(enabled = false, allowedTools = emptyList()) })
        }
    }
}

private fun schema(vararg fields: String): JsonObject = buildJsonObject {
    put("type", "object")
    putJsonObject("properties") {
        for (field in fields) {
            val key = field.removeSuffix("?")
            putJsonObject(key) {
                when (key) {
                    "paths" -> { put("type", "array"); putJsonObject("items") { put("type", "string") } }
                    "resolutions", "arguments" -> put("type", "object")
                    "id", "page" -> put("type", "integer")
                    "describe" -> put("type", "boolean")
                    else -> put("type", "string")
                }
            }
        }
    }
    putJsonArray("required") { fields.filterNot { it.endsWith('?') }.forEach { add(it) } }
    put("additionalProperties", false)
}

private fun tool(
    name: String, risk: Risk, description: String, schema: JsonObject,
    runTool: suspend (JsonObject) -> String
): Tool = object : Tool {
    override val spec = ToolSpec(name, description, schema, risk)
    override suspend fun run(args: JsonObject): String = runTool(args)
}

private fun mcpName(server: String, tool: String): String {
    val simple = tool.replace(Regex("[^A-Za-z0-9_-]"), "_").take(28)
    val hash = MessageDigest.getInstance("SHA-256").digest(tool.toByteArray()).take(5)
        .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
    return "mcp_${server}_${simple}_$hash"
}

class PluginManager(
    private val root: File,
    private val config: PluginConfig,
    private val githubToken: String = "",
    private val mcpTokens: Map<String, String> = emptyMap(),
    private val searchToken: String = "",
    private val mcpHeaders: Map<String, String> = emptyMap(),
    private val nativeDir: String = ""
) {
    private fun client(server: McpServer) = Mcp(server, mcpTokens[server.id].orEmpty(),
        headers = mcpHeaders[server.id].orEmpty(), nativeDir = nativeDir, workspace = root)

    suspend fun status(): GitStatus? = if (config.githubEnabled && config.gitEnabled) Repository(root, GitHub("")).status() else null

    suspend fun discover(id: String): List<String> {
        val server = config.servers.single { it.id == id }
        return client(server).connect { schemas().keys.toList() }
    }

    fun tools(): List<Tool> = buildList {
        if (config.githubEnabled) {
            val github = GitHub(githubToken)
            add(tool("github_read", Risk.NETWORK,
                "GitHub action account, repos, branches, commits, files, issues, issue, pulls, diff, runs, jobs or artifacts. Provide repo owner/name except for account and repos. branch filters commits. id for issue, diff (PR number) and jobs (run ID).",
                schema("action", "repo?", "branch?", "path?", "id?", "page?"), github::read))
            add(tool("github_artifact", Risk.DESTRUCTIVE, "Download a GitHub Actions artifact as a zip to this project.",
                schema("repo", "id")) { github.artifact(it, root) })
            if (config.githubWrite && githubToken.isNotBlank()) {
                add(tool("github_write", Risk.DESTRUCTIVE,
                    "GitHub action create_repo(name, always private), put_file(branch,path,content,message,sha when replacing), branch(branch from base), merge(branch into base), pull_request(branch into base,title,body), create_issue(title,body). Provide repo owner/name except for create_repo.",
                    schema("action", "repo?", "name?", "path?", "branch?", "base?", "content?", "message?", "sha?", "title?", "body?"), github::write))
            }
            if (config.gitEnabled) {
                val repo = Repository(root, github)
                fun git(name: String, risk: Risk, description: String, vararg fields: String) =
                    tool(name, risk, "$description Use repo owner/name and branch.", schema("repo", "branch", *fields)) { repo.run(name, it) }
                add(git("git_clone", Risk.DESTRUCTIVE, "Clone a GitHub branch into the empty project."))
                add(tool("git_status", Risk.READ, "List changed workspace paths and pending GitHub commits.", schema()) {
                    repo.status()?.toString()?.take(50000) ?: "No GitHub checkout"
                })
                add(git("git_switch", Risk.DESTRUCTIVE, "Switch to another remote branch in a clean checkout."))
                add(git("git_fetch", Risk.NETWORK, "Fetch remote revision and list changed paths."))
                add(git("git_pull", Risk.DESTRUCTIVE, "Update workspace. Resolve conflicts via resolutions mapping paths to ours or theirs.", "resolutions?"))
                if (config.githubWrite && githubToken.isNotBlank()) {
                    add(git("git_commit", Risk.DESTRUCTIVE, "Upload explicit paths as Git objects and create a pending commit on GitHub.", "paths", "message"))
                    add(git("git_push", Risk.DESTRUCTIVE, "Fast-forward remote branch to pending commit."))
                }
            }
        }
        if (config.httpEnabled) {
            add(tool("http_get", Risk.NETWORK, "Read a public HTTPS URL, without credential forwarding.", schema("url")) {
                val url = safeUrl(it.need("url"), query = true)
                publicWeb.exchange(Request.Builder().url(url).build()) { response -> response.text().take(50000) }
            })
        }
        if (config.searchUrl.isNotBlank()) {
            add(tool("web_search", Risk.NETWORK, "Search configured web provider.", schema("query")) {
                val url = safeUrl(config.searchUrl, loopback = true).newBuilder().addQueryParameter("q", it.need("query")).build()
                val req = Request.Builder().url(url).bearer(searchToken).header("Accept", "application/json").build()
                transport.exchange(req) { response -> response.text().take(50000) }
            })
        }
        for (server in config.servers.filter { it.enabled }) {
            for (name in server.allowedTools) {
                add(tool(mcpName(server.id, name), Risk.DESTRUCTIVE,
                    "Remote MCP ${server.id} tool $name. Set describe=true for input schema. Set arguments object for execution.",
                    schema("describe?", "arguments?")) { args ->
                    client(server).connect { call(name, args) }
                })
            }
        }
    }
}
