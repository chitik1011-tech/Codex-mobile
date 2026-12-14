package dev.codex.mobile.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

import androidx.compose.ui.platform.LocalUriHandler
import dev.codex.integrations.McpServer
import dev.codex.integrations.McpTransport
import dev.codex.integrations.PluginConfig
import dev.codex.core.ToolSpec
import kotlinx.serialization.json.*

@Composable internal fun Plugins(s: UiState, send: Dispatch, nav: (Pane) -> Unit) {
    val p = s.plugins
    var serverId by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var search by remember(p.searchUrl) { mutableStateOf(p.searchUrl) }
    var client by remember { mutableStateOf("") }
    var transport by remember { mutableStateOf(McpTransport.HTTP) }
    var error by remember { mutableStateOf("") }
    val uriHandler = LocalUriHandler.current
    fun configure(change: () -> PluginConfig) {
        try { send(Action.Configure(change())); error = "" }
        catch (_: IllegalArgumentException) { error = "Check the URL, unique server ID and tool limits." }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Heading("Built-in tools")
        Turn("Filesystem", p.filesystemEnabled) { configure { p.copy(filesystemEnabled = it) } }
        Turn("Code editor", p.editorEnabled) { configure { p.copy(editorEnabled = it) } }
        Turn("Terminal", p.terminalEnabled) { configure { p.copy(terminalEnabled = it) } }
        Turn("HTTP client", p.httpEnabled) { configure { p.copy(httpEnabled = it) } }
        HorizontalDivider()
        Turn("GitHub", p.githubEnabled) { configure { p.copy(githubEnabled = it) } }
        if (p.githubEnabled) {
            Turn("Git", p.gitEnabled) { configure { p.copy(gitEnabled = it) } }
            Turn("Allow GitHub writes", p.githubWrite) { configure { p.copy(githubWrite = it) } }
            Label(if (s.githubConnected) "GitHub credential saved · use Account to verify" else "For private repositories, add a fine-grained token or sign in.")
            Credential("github", "Personal access token", send)
            Field("GitHub OAuth client ID", client) { client = it }
            OutlinedButton({ send(Action.Authorize(client.trim())) }, enabled = client.isNotBlank()) { Text("Sign in with device code") }
            if (s.deviceCode.isNotBlank()) {
                Code(s.deviceCode)
                TextButton({ runCatching { uriHandler.openUri(s.deviceUrl) }.onFailure { error = "Open github.com/login/device in your browser." } },
                    enabled = s.deviceUrl == "https://github.com/login/device") { Text("Open GitHub in browser") }
            }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                Button({ nav(Pane.TOOLS) }) { Text("Open GitHub & tools") }
                if (s.githubConnected) TextButton({
                    send(Action.Invoke("github_read", buildJsonObject { put("action", "account") }.toString()))
                    nav(Pane.TOOLS)
                }, enabled = !s.busy) { Text("Account") }
            }
        }
        HorizontalDivider()
        Heading("Web search")
        Field("Search endpoint (GET, q parameter)", search) { search = it }
        OutlinedButton({ configure { p.copy(searchUrl = search.trim()) } }) { Text(if (search.isBlank()) "Disable search" else "Save endpoint") }
        if (p.searchUrl.isNotEmpty()) Credential("search", "Bearer token for " + p.searchUrl, send)
        HorizontalDivider()
        Heading("MCP servers")
        Label("Only explicitly enabled tools are shared with the model. MCP calls require confirmation.")
        if (error.isNotBlank()) Text(error, color = palette.error)
        p.servers.forEach { server ->
            key(server.id, server.url) {
                Turn(server.id, server.enabled) { enabled -> configure { p.copy(servers = p.servers.map { if (it.id == server.id) it.copy(enabled = enabled) else it }) } }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (server.transportType == McpTransport.STDIO) Label("STDIO · ")
                    else Choice(server.transportType.name, listOf("HTTP", "SSE")) { value ->
                        configure { p.copy(servers = p.servers.map { if (it.id == server.id) it.copy(transportType = McpTransport.valueOf(value)) else it }) }
                    }
                    Label(server.url)
                }
                if (server.transportType != McpTransport.STDIO) {
                    Credential("headers:" + server.id, "Custom headers JSON (optional)", send)
                    Credential("mcp:" + server.id, "Bearer token (optional)", send)
                }
                Row {
                    OutlinedButton({ send(Action.Discover(server.id)) }, enabled = server.enabled) { Text("Discover tools") }
                    TextButton({ configure { p.remove(server.id) } }) { Text("Remove") }
                }
                (server.allowedTools + s.discovered[server.id].orEmpty()).distinct().forEach { name ->
                    Turn(name, name in server.allowedTools) { allow ->
                        configure {
                            val allowed = if (allow) server.allowedTools + name else server.allowedTools - name
                            p.copy(servers = p.servers.map { if (it.id == server.id) server.copy(allowedTools = allowed) else it })
                        }
                    }
                }
                HorizontalDivider()
            }
        }
        Field("Server ID (1–16 characters)", serverId) { serverId = it }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Label("Transport", Modifier.weight(1f))
            Choice(transport.name, McpTransport.entries.map { it.name }) { transport = McpTransport.valueOf(it); url = "" }
        }
        when (transport) {
            McpTransport.STDIO -> if (s.stdioServers.isEmpty()) Label("No bundled MCP executables in this build.")
                else Choice(url.ifBlank { "Select bundled process" }, s.stdioServers) { url = it }
            else -> Field(if (transport == McpTransport.HTTP) "Streamable HTTP URL" else "Legacy SSE URL", url) { url = it }
        }
        OutlinedButton({ configure { p.install(McpServer(serverId.trim(), url.trim(), transportType = transport)) } },
            enabled = serverId.isNotBlank() && url.isNotBlank() && (transport != McpTransport.STDIO || url in s.stdioServers)) { Text("Install MCP server") }
        HorizontalDivider()
        Label("Configuration excludes credentials.")
        Row {
            TextButton({ send(Action.ImportPlugins) }) { Text("Import JSON") }
            TextButton({ send(Action.ExportPlugins) }) { Text("Export JSON") }
        }
    }
}

@Composable private fun Credential(id: String, hint: String, send: Dispatch) {
    var token by remember(id, hint) { mutableStateOf("") }
    var clear by remember { mutableStateOf(false) }
    Field(hint, token, secret = true) { token = it }
    Row {
        TextButton({ send(Action.Secret(id, token.trim())); token = "" }, enabled = token.isNotBlank()) { Text(if (id.startsWith("headers:")) "Save headers" else "Save token") }
        TextButton({ clear = true }) { Text("Clear") }
    }
    if (clear) Verify("Remove stored credential?", hint, "Remove", { clear = false }) { clear = false; send(Action.Secret(id, "")) }
}

@Composable internal fun Tools(s: UiState, send: Dispatch, nav: (Pane) -> Unit) {
    val tools = s.tools.sortedBy { !it.name.startsWith("github_") }
    var selected by rememberSaveable { mutableStateOf("github_read") }
    val current = tools.find { it.name == selected } ?: tools.firstOrNull()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (current != null) Choice(current.name, tools.map { it.name }) { selected = it } else Label("No tools enabled")
            Spacer(Modifier.weight(1f))
            TextButton({ nav(Pane.PLUGINS) }) { Text("Plugins") }
        }
        if (s.plugins.githubEnabled && s.plugins.gitEnabled) GitPanel(s, send)
        if (s.toolResult.isNotEmpty()) { Heading("Result"); Code(s.toolResult) }
        HorizontalDivider(color = palette.outlineVariant)
        if (current != null) key(current.name) { ToolForm(current, send) }
    }
}

@Composable private fun ToolForm(spec: ToolSpec, send: Dispatch) {
    val props = spec.schema["properties"]?.jsonObject.orEmpty()
    val required = spec.schema["required"]?.jsonArray.orEmpty().map { it.jsonPrimitive.content }
    val input = remember { mutableStateMapOf<String, String>() }
    val actions = when (spec.name) {
        "github_read" -> listOf("repos", "account", "branches", "commits", "files", "issues", "issue", "pulls", "diff", "runs", "jobs", "artifacts")
        "github_write" -> listOf("create_repo", "put_file", "branch", "merge", "pull_request", "create_issue")
        else -> emptyList()
    }
    var error by remember { mutableStateOf("") }
    Label(spec.description)
    if (actions.isNotEmpty()) Choice(input["action"] ?: actions.first(), actions) { input["action"] = it }
    props.forEach { (field, descriptor) ->
        if (field != "action" || actions.isEmpty()) {
            val type = descriptor.jsonObject["type"]?.jsonPrimitive?.content ?: "string"
            val name = field + (if (field in required) " *" else "") + if (type == "string") "" else " (" + type + ")"
            Field(name, input[field].orEmpty(), lines = if (field in listOf("content", "body", "text", "patch", "arguments")) 8 else 1) { input[field] = it }
        }
    }
    if (error.isNotBlank()) Text(error, color = palette.error)
    Button({
        try {
            val args = buildJsonObject {
                props.forEach { (field, descriptor) ->
                    val raw = input[field] ?: if (field == "action") actions.firstOrNull().orEmpty() else ""
                    if (raw.isNotEmpty() || field in required) {
                        val type = descriptor.jsonObject["type"]?.jsonPrimitive?.content
                        put(field, if (type == null || type == "string") JsonPrimitive(raw) else Json.parseToJsonElement(raw))
                    }
                }
            }
            error = ""; send(Action.Invoke(spec.name, args.toString()))
        } catch (_: IllegalArgumentException) { error = "Use valid JSON for numbers, booleans, arrays and objects." }
    }) { Text("Run " + spec.name) }
}

@Composable private fun GitPanel(s: UiState, send: Dispatch) {
    val git = s.git
    var repo by rememberSaveable(s.project, git?.repo) { mutableStateOf(git?.repo.orEmpty()) }
    var branch by rememberSaveable(s.project, git?.branch) { mutableStateOf(git?.branch.orEmpty()) }
    var message by rememberSaveable(s.project, git?.head) { mutableStateOf("") }
    var title by rememberSaveable(s.project) { mutableStateOf("") }
    var base by rememberSaveable(s.project) { mutableStateOf("main") }
    var selected by remember(git?.changed) { mutableStateOf(emptySet<String>()) }
    var lookup by remember(s.project) { mutableStateOf("") }
    val branches = remember(s.toolResult, lookup, repo) {
        if (lookup != repo || lookup.isBlank()) emptyList() else runCatching {
            Json.parseToJsonElement(s.toolResult).jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content }
        }.getOrDefault(emptyList())
    }
    fun invoke(tool: String, args: JsonObjectBuilder.() -> Unit = {}) {
        send(Action.Invoke(tool, buildJsonObject {
            put("repo", repo.trim())
            put("branch", branch.trim())
            args()
        }.toString()))
    }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(palette.primaryContainer).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Heading("Source control")
        if (git == null) Field("Owner/repository", repo) { repo = it }
        else Label(git.repo + " · " + git.branch + " · " + git.head.take(8) + if (git.pending) " · Push pending" else "")
        Field("Branch", branch) { branch = it }
        Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            TextButton({ lookup = repo; invoke("github_read") { put("action", "branches") } }, enabled = repo.isNotBlank()) { Text("List branches") }
            if (branches.isNotEmpty()) Choice("Select branch", branches) { branch = it }
            if (git == null) TextButton({ invoke("git_clone") }, enabled = branch.isNotBlank() && repo.isNotBlank()) { Text("Clone") }
            else if (git.branch != branch) {
                TextButton({ invoke("git_switch") }, enabled = branch.isNotBlank() && !git.pending) { Text("Switch branch") }
                if (s.tools.any { it.name == "github_write" }) {
                    TextButton({ invoke("github_write") {
                        put("action", "branch"); put("base", git.branch)
                    } }, enabled = branch.isNotBlank() && !git.pending) { Text("Create on GitHub") }
                }
            }
            else {
                TextButton({ invoke("git_fetch") }) { Text("Fetch") }
                TextButton({ invoke("git_pull") }, enabled = !git.pending) { Text("Pull") }
                TextButton({ send(Action.Refresh) }) { Text("Refresh") }
            }
        }
        if (git != null && git.branch == branch) {
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                TextButton({ lookup = ""; invoke("github_read") { put("action", "commits") } }) { Text("Commits") }
                TextButton({ lookup = ""; invoke("github_read") { put("action", "issues") } }) { Text("Issues") }
                TextButton({ lookup = ""; invoke("github_read") { put("action", "pulls") } }) { Text("Pull requests") }
                TextButton({ lookup = ""; invoke("github_read") { put("action", "runs") } }) { Text("Actions") }
            }
            Label(if (git.changed.isEmpty()) "Working tree clean" else git.changed.size.toString() + " changed paths")
            val canWrite = s.tools.any { it.name == "git_commit" }
            git.changed.entries.take(100).forEach { (path, kind) ->
                if (canWrite) Turn(kind + "  " + path, path in selected) { on ->
                    selected = if (on) selected + path else selected - path
                } else Label(kind + "  " + path)
            }
            if (git.changed.size > 100) Label("First 100 paths shown. Use git_commit below for other paths.")
            if (canWrite) {
                Label("Commit uploads the selected files to GitHub. Push advances the branch.")
                Field("Commit message", message) { message = it }
                Row {
                    TextButton({ invoke("git_commit") {
                        put("message", message.trim())
                        putJsonArray("paths") { selected.forEach { add(it) } }
                    } }, enabled = selected.size in 1..50 && message.isNotBlank()) { Text("Commit (" + selected.size + ")") }
                    TextButton({ invoke("git_push") }, enabled = git.pending) { Text("Push") }
                }
                Field("Base branch", base) { base = it }
                Field("Pull request title", title) { title = it }
                TextButton({ invoke("github_write") {
                    put("action", "pull_request"); put("base", base.trim()); put("title", title.trim())
                } }, enabled = !git.pending && title.isNotBlank() && base.isNotBlank() && base != branch) { Text("Create pull request") }
            } else Label("To publish, add a GitHub credential and enable GitHub writes in Plugins.")
        }
    }
}
