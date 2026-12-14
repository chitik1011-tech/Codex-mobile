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
            Label(if (s.githubConnected) "GitHub connected" else "For private repositories, add a fine-grained token or sign in.")
            Credential("github", "Personal access token", send)
            Field("GitHub OAuth client ID", client) { client = it }
            OutlinedButton({ send(Action.Authorize(client.trim())) }, enabled = client.isNotBlank()) { Text("Sign in with device code") }
            if (s.deviceCode.isNotBlank()) {
                Code(s.deviceCode)
                TextButton({ runCatching { uriHandler.openUri(s.deviceUrl) }.onFailure { error = "Open github.com/login/device in your browser." } },
                    enabled = s.deviceUrl == "https://github.com/login/device") { Text("Open GitHub in browser") }
            }
            Button({ nav(Pane.TOOLS) }) { Text("Open GitHub & tools") }
        }
        HorizontalDivider()
        Heading("Web search")
        Field("Search endpoint (GET, q parameter)", search) { search = it }
        OutlinedButton({ configure { p.copy(searchUrl = search.trim()) } }) { Text(if (search.isBlank()) "Disable search" else "Save endpoint") }
        if (p.searchUrl.isNotEmpty()) Credential("search", "Bearer token for " + p.searchUrl, send)
        HorizontalDivider()
        Heading("MCP servers")
        Label("Streamable HTTP · Only explicitly enabled tools are shared with the model.")
        if (error.isNotBlank()) Text(error, color = palette.error)
        p.servers.forEach { server ->
            key(server.id, server.url) {
                Turn(server.id, server.enabled) { enabled -> configure { p.copy(servers = p.servers.map { if (it.id == server.id) it.copy(enabled = enabled) else it }) } }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Choice(server.transportType.name, McpTransport.entries.map { it.name }) { value ->
                        configure { p.copy(servers = p.servers.map { if (it.id == server.id) it.copy(transportType = McpTransport.valueOf(value)) else it }) }
                    }
                    Label(if (server.transportType == McpTransport.STDIO) "Bundled process" else server.url)
                }
                if (server.transportType != McpTransport.STDIO) {
                    Credential("headers:" + server.id, "Custom headers JSON (optional)", send, secret = false, lines = 4)
                }
                Credential("mcp:" + server.id, "Bearer token (optional)", send)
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
        Field("Server URL", url) { url = it }
        OutlinedButton({ configure { p.install(McpServer(serverId.trim(), url.trim())) } }, enabled = serverId.isNotBlank() && url.isNotBlank()) { Text("Install MCP server") }
        HorizontalDivider()
        Label("Configuration excludes credentials.")
        Row {
            TextButton({ send(Action.ImportPlugins) }) { Text("Import JSON") }
            TextButton({ send(Action.ExportPlugins) }) { Text("Export JSON") }
        }
    }
}

@Composable private fun Credential(id: String, hint: String, send: Dispatch, secret: Boolean = true, lines: Int = 1) {
    var token by remember(id, hint) { mutableStateOf("") }
    var clear by remember { mutableStateOf(false) }
    Field(hint, token, secret = secret, lines = lines) { token = it }
    Row {
        TextButton({ send(Action.Secret(id, token.trim())); token = "" }, enabled = token.isNotBlank()) { Text("Save token") }
        TextButton({ clear = true }) { Text("Clear") }
    }
    if (clear) Verify("Remove stored token?", hint, "Remove", { clear = false }) { clear = false; send(Action.Secret(id, "")) }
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
        if (current != null) key(current.name) { ToolForm(current, send) }
        if (s.toolResult.isNotEmpty()) { Heading("Result"); Code(s.toolResult) }
    }
}

@Composable private fun ToolForm(spec: ToolSpec, send: Dispatch) {
    val props = spec.schema["properties"]?.jsonObject.orEmpty()
    val required = spec.schema["required"]?.jsonArray.orEmpty().map { it.jsonPrimitive.content }
    val input = remember { mutableStateMapOf<String, String>() }
    val actions = when (spec.name) {
        "github_read" -> listOf("repos", "branches", "files", "issues", "issue", "pulls", "diff", "runs", "jobs", "artifacts")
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
