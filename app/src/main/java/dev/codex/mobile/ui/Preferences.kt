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

import dev.codex.providers.Auth
import dev.codex.providers.Protocol
import dev.codex.providers.ProviderProfile

@Composable internal fun Preferences(s: UiState, send: Dispatch) {
    var removing by remember { mutableStateOf(false) }
    var preset by remember(s.profile) { mutableStateOf(s.profile ?: ProviderProfile.presets.first()) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Heading("Codex Mobile")
        Label("Independent Android client. Unaffiliated with OpenAI.")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Appearance", Modifier.weight(1f))
            Choice(s.theme.name, Theme.entries.map { it.name }) { send(Action.Appearance(Theme.valueOf(it))) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Agent permissions", Modifier.weight(1f))
            Choice(permissions[s.permission.ordinal], permissions) { send(Action.Access(Permission.entries[permissions.indexOf(it)])) }
        }
        Label("Workspace mode lets the agent create files without a prompt. Review changes before sharing them.")
        HorizontalDivider()
        Heading("Providers")
        s.profiles.forEach { p ->
            Option(p.name + " · " + p.model, p.name == s.profile?.name, Icons.Outlined.Cloud) { preset = p; send(Action.Select(p)) }
        }
        if (s.profile != null) {
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                OutlinedButton({ send(Action.LoadModels) }) { Text("Test & fetch models") }
                TextButton({ removing = true }) { Text("Delete active") }
            }
            if (removing) Verify("Delete provider?", s.profile.name, "Delete", { removing = false }) {
                removing = false; send(Action.DeleteProfile(s.profile.name))
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Label("Start from a preset", Modifier.weight(1f))
            Choice(preset.name, ProviderProfile.presets.map { it.name }) { name -> preset = ProviderProfile.presets.first { it.name == name } }
        }
        key(preset) { ProfileForm(preset, s, send) }
    }
}

@Composable private fun ProfileForm(preset: ProviderProfile, s: UiState, send: Dispatch) {
    var p by remember { mutableStateOf(preset) }
    var key by remember { mutableStateOf("") }
    var headers by remember { mutableStateOf("") }
    var context by remember { mutableStateOf(p.context.toString()) }
    var output by remember { mutableStateOf(p.maxOutput.toString()) }
    var temperature by remember { mutableStateOf(p.temperature?.toString().orEmpty()) }
    var seconds by remember { mutableStateOf(p.timeout.toString()) }
    var error by remember { mutableStateOf("") }
    val saved = s.profiles.find { it.name == p.name }
    fun pickModel(id: String) {
        val next = p.selectModel(id, s.catalog)
        if (p.context != next.context) context = next.context.toString()
        if (p.maxOutput != next.maxOutput) output = next.maxOutput.toString()
        p = next.copy(model = id)
    }
    Field("Provider name", p.name) { p = p.copy(name = it) }
    Field("Base URL", p.baseUrl) { p = p.copy(baseUrl = it, speed = "default", discovered = null) }
    Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
        Column { Label("Protocol"); Choice(p.protocol.name, Protocol.entries.map { it.name }) { p = p.copy(protocol = Protocol.valueOf(it), speed = "default", effort = "", discovered = null) } }
        Spacer(Modifier.width(12.dp))
        Column { Label("Authentication"); Choice(p.auth.name, Auth.entries.map { it.name }) { p = p.copy(auth = Auth.valueOf(it)) } }
    }
    if (p.auth == Auth.CUSTOM_HEADER) {
        Field("API key header name", p.authHeaderName) { p = p.copy(authHeaderName = it) }
        Field("Prefix before API key (optional)", p.authPrefix) { p = p.copy(authPrefix = it) }
        Label("Include any trailing space in the prefix. Keep secrets in the encrypted API key field.")
    }
    if (saved != null && saved.baseUrl == p.baseUrl) Label("Leave credentials blank to keep stored values. Enter {} to clear custom headers.")
    else Label("Enter credentials only for a URL you trust. Use HTTPS or device loopback.")
    Field("API key", key, secret = true) { key = it }
    if (saved != null) {
        TextButton({ send(Action.ClearProviderKey(p.name)); key = "" }) { Text("Clear saved API key") }
    }
    Field("Custom headers (JSON object)", headers, secret = true) { headers = it }
    Field("Model ID", p.model) { pickModel(it) }
    if (s.models.isNotEmpty() && p.baseUrl == s.profile?.baseUrl) {
        Choice("Choose a model", s.models.filter { it.contains(p.model, true) || p.model == preset.model }.take(100)) { pickModel(it) }
        Label("Type part of a model ID to filter the first 100 matches.")
    }
    Field("Fallback model ID", p.fallback) { p = p.copy(fallback = it) }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Field("Context tokens", context, Modifier.weight(1f)) { context = it }
        Field("Output tokens", output, Modifier.weight(1f)) { output = it }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Field("Temperature", temperature, Modifier.weight(1f)) { temperature = it }
        Field("Timeout (s)", seconds, Modifier.weight(1f)) { seconds = it }
    }
    if (p.efforts.isNotEmpty()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Label("Reasoning effort", Modifier.weight(1f))
            Choice(p.effort.ifBlank { "Default" }, listOf("Default") + p.efforts) { p = p.copy(effort = if (it == "Default") "" else it) }
        }
    } else Field("Reasoning effort (optional)", p.effort) { p = p.copy(effort = it) }
    Turn("Streaming", p.streaming) { p = p.copy(streaming = it) }
    Turn("Tool calling", p.tools) { p = p.copy(tools = it) }
    Turn("Image input", p.images) { p = p.copy(images = it) }
    Turn("Structured responses", p.structured) { p = p.copy(structured = it) }
    if (error.isNotEmpty()) Text(error, color = palette.error)
    Button({
        try {
            val ready = p.copy(name = p.name.trim(), baseUrl = p.baseUrl.trim(), model = p.model.trim(), fallback = p.fallback.trim(),
                context = context.toInt(), maxOutput = output.toInt(), temperature = temperature.takeIf { it.isNotBlank() }?.toDouble(), timeout = seconds.toInt())
            require(ready.authPrefix.length <= 128 && ready.authPrefix.all { it.code in 32..126 }) { "Invalid authentication prefix" }
            ready.validate()
            send(Action.SaveProfile(ready, key.trim(), headers.trim()))
            key = ""; headers = ""; error = ""
        } catch (e: NumberFormatException) { error = "Check context, token limit, temperature and timeout." }
        catch (e: IllegalArgumentException) { error = e.message ?: "Invalid provider settings" }
    }) { Text(if (saved == null) "Save & use provider" else "Update & use provider") }
}
