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

import androidx.compose.animation.AnimatedVisibility
import dev.codex.core.Message
import dev.codex.providers.ProviderProfile
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.shape.CircleShape

internal val permissions = listOf("Read only", "Ask first", "Workspace")

@Composable internal fun Conversation(s: UiState, send: Dispatch, nav: (Pane) -> Unit) {
    var draft by rememberSaveable(s.project, s.threadId) { mutableStateOf("") }
    var submitted by remember(s.project, s.threadId) { mutableStateOf<String?>(null) }
    // A rejected action (for example an unsaved editor tab) must leave the draft intact.
    LaunchedEffect(s.messages) {
        val prompt = submitted ?: return@LaunchedEffect
        if (s.messages.lastOrNull { it.role == "user" }?.text == prompt && draft.trim() == prompt) {
            draft = ""
            submitted = null
        }
    }
    val active = s.profile
    var add by remember { mutableStateOf(false) }
    var workers by remember { mutableStateOf(false) }
    var access by remember { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val tiny = maxHeight < 300.dp
        val empty = !s.busy && s.messages.isEmpty() && s.stream.isEmpty()
        Column(Modifier.widthIn(max = 780.dp).fillMaxSize().padding(horizontal = 14.dp)) {
            if (empty && !tiny) {
                Spacer(Modifier.weight(.9f))
                Text("What should we work on?", Modifier.align(Alignment.CenterHorizontally), fontSize = 28.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(18.dp))
            } else {
                val scroll = rememberLazyListState()
                val count = s.messages.size
                LaunchedEffect(s.threadId, count, s.stream.length) {
                    if (scroll.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= count - 1 } != false || !scroll.canScrollBackward) {
                        scroll.scrollToItem(count, Int.MAX_VALUE / 8)
                    }
                }
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = scroll, verticalArrangement = Arrangement.spacedBy(16.dp), contentPadding = PaddingValues(vertical = 12.dp)) {
                    items(s.messages) { ChatMessage(it) }
                    item {
                        if (s.stream.isNotEmpty()) SelectionContainer { Text(s.stream) }
                        if (s.busy) s.activity.takeLast(2).forEach { Label(it, Modifier.padding(vertical = 2.dp)) }
                        if (s.busy) Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                            TextButton({ nav(Pane.TASKS) }) { Text(s.status.ifBlank { "Working" }, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        } else if (count > 0) Glyph(Icons.Outlined.Refresh, "Retry") { send(Action.Retry) }
                    }
                }
            }
            Surface(shape = RoundedCornerShape(22.dp), color = if (palette.surface.red < .5f) Color(0xff262626) else palette.surface, shadowElevation = 2.dp, border = BorderStroke(1.dp, palette.outlineVariant)) {
                Column(Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
                    if (s.planOnly) Option("Plan mode", icon = Icons.Outlined.Close) { send(Action.Plan(false)) }
                    if (s.imageAttached) Option("Attached image", icon = Icons.Outlined.Close) { send(Action.RemoveImage) }
                    BasicTextField(draft, { draft = it; submitted = null }, Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                        maxLines = if (tiny) 1 else 5, textStyle = MaterialTheme.typography.bodyLarge.copy(color = palette.primary), cursorBrush = SolidColor(palette.primary),
                        decorationBox = { field -> Box {
                            if (draft.isEmpty()) Text(if (empty) "Ask Codex to do anything" else "Ask for follow-up changes", color = palette.secondary, maxLines = 1)
                            field()
                        } })
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box {
                            Glyph(Icons.Outlined.Add, "Add") { add = true }
                            PickerMenu(add, { add = false }) {
                                fun finish(action: () -> Unit) { add = false; action() }
                                PickRow("Attach image", icon = Icons.Outlined.Image, detail = if (active?.images == true) "" else "Enable images") {
                                    finish { if (active?.images == true) send(Action.PickImage) else nav(Pane.SETTINGS) }
                                }
                                PickRow("Import folder", icon = Icons.Outlined.FolderOpen) { finish { send(Action.ImportFolder) } }
                                PickRow("Plan mode", checked = s.planOnly, icon = Icons.Outlined.Checklist) { finish { send(Action.Plan(!s.planOnly)) } }
                                HorizontalDivider(color = palette.outlineVariant)
                                PickRow("Subagents", detail = s.workerModels.size.toString(), icon = Icons.Outlined.Groups) { finish { workers = true } }
                                PickRow("Plugins", icon = Icons.Outlined.Extension) { finish { nav(Pane.PLUGINS) } }
                                PickRow("GitHub & tools", icon = Icons.Outlined.Build) { finish { nav(Pane.TOOLS) } }
                                PickRow("Settings", icon = Icons.Outlined.Settings) { finish { nav(Pane.SETTINGS) } }
                            }
                        }
                        Box {
                            Glyph(Icons.Outlined.Shield, "Permissions") { access = true }
                            PickerMenu(access, { access = false }) {
                                Permission.entries.forEach { mode ->
                                    PickRow(permissions[mode.ordinal], checked = s.permission == mode) {
                                        access = false
                                        send(Action.Access(mode))
                                    }
                                }
                            }
                        }
                        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                            if (active == null) TextButton({ nav(Pane.SETTINGS) }) { Text("Set up provider") }
                            else ModelControl(active, s, send, nav)
                        }
                        if (s.busy) Glyph(Icons.Outlined.StopCircle, "Stop agent") { send(Action.Stop) }
                        FilledIconButton({
                            if (active == null || active.model.isBlank()) nav(Pane.SETTINGS) else {
                                val prompt = draft.trim()
                                submitted = prompt
                                send(Action.Send(prompt))
                            }
                        }, enabled = !s.busy && draft.isNotBlank(), modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Outlined.ArrowUpward, "Send", Modifier.size(20.dp))
                        }
                    }
                }
            }
            if (!tiny) Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.FolderOpen, null, Modifier.size(16.dp), tint = palette.secondary)
                Choice(s.project.ifBlank { "Project" }, s.projects) { send(Action.Project(it)) }
                Label(permissions[s.permission.ordinal], Modifier.padding(horizontal = 6.dp))
                if (s.plugins.gitEnabled && s.plugins.githubEnabled) {
                    Row(Modifier.clip(compact).clickable { nav(Pane.TOOLS) }.padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.AccountTree, null, Modifier.size(15.dp), tint = palette.secondary)
                        Label(s.branch.ifBlank { "Local" }, Modifier.padding(start = 4.dp))
                    }
                }
                if (s.tokens > 0) Label(s.tokens.toString() + " tokens · " + s.inputTokens + " input")
            }
            if (empty && !tiny) {
                Label("Codex Mobile · Independent client", Modifier.align(Alignment.CenterHorizontally).padding(10.dp))
                Spacer(Modifier.weight(1.2f))
            }
        }
    }
    if (workers) WorkerPicker(s, { workers = false; send(Action.Workers(it)) }, { workers = false })
}

private fun String.choiceLabel() = when (this) {
    "" -> "Auto"
    "default" -> "Standard"
    "priority" -> "Fast"
    "ultrafast" -> "Ultrafast"
    "xhigh" -> "Extra high"
    else -> replaceFirstChar { it.uppercase() }
}

@Composable private fun PickerMenu(open: Boolean, close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    DropdownMenu(expanded = open, onDismissRequest = close, modifier = Modifier.width(286.dp).heightIn(max = 420.dp),
        shape = RoundedCornerShape(15.dp), containerColor = if (palette.surface.red < .5f) Color(0xff2a2a2a) else Color.White,
        border = BorderStroke(1.dp, palette.outlineVariant), shadowElevation = 8.dp) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp), content = content)
    }
}

@Composable private fun PickRow(label: String, detail: String = "", checked: Boolean = false, icon: ImageVector? = null,
    next: Boolean = false, click: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(compact).clickable(onClick = click).heightIn(min = 42.dp).padding(horizontal = 9.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        icon?.let { Icon(it, null, Modifier.size(17.dp), tint = palette.secondary) }
        Text(label, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
        if (detail.isNotBlank()) Text(detail, Modifier.widthIn(max = 108.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = palette.secondary, fontSize = 13.sp)
        if (checked) Icon(Icons.Outlined.Check, "Selected", Modifier.size(17.dp))
        if (next) Icon(Icons.Outlined.KeyboardArrowRight, null, Modifier.size(17.dp), tint = palette.secondary)
    }
}

@Composable private fun ModelControl(active: ProviderProfile, s: UiState, send: Dispatch, nav: (Pane) -> Unit) {
    var menu by remember(active.name, active.baseUrl) { mutableStateOf("") }
    var filter by remember(s.profile?.name) { mutableStateOf("") }
    var manual by remember { mutableStateOf(false) }
    var advanced by remember { mutableStateOf(false) }
    fun select(profile: ProviderProfile) {
        menu = ""
        send(Action.Select(profile))
    }
    Box {
        Row(Modifier.clip(compact).clickable { menu = "Options" }.semantics { contentDescription = "Model picker" }
            .heightIn(min = 40.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            if (active.speed != "default") Icon(Icons.Outlined.Bolt, active.speed.choiceLabel(), Modifier.size(16.dp))
            Text(active.model.removePrefix("models/").substringAfterLast('/').ifBlank { "Choose model" },
                Modifier.weight(1f, fill = false), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (active.efforts.isNotEmpty()) Text(active.effort.choiceLabel(), color = palette.secondary, fontSize = 13.sp)
            Icon(Icons.Outlined.KeyboardArrowDown, null, Modifier.size(17.dp), tint = palette.secondary)
        }
        PickerMenu(menu.isNotEmpty(), { menu = "" }) {
            if (menu != "Options") {
                PickRow(menu, icon = Icons.Outlined.KeyboardArrowLeft) { menu = "Options" }
                HorizontalDivider(color = palette.outlineVariant)
            }
            when (menu) {
                "Options" -> {
                    PickRow("Model", active.model.ifBlank { "Choose" }, next = true) { menu = "Model"; filter = "" }
                    if (active.efforts.isNotEmpty()) PickRow("Reasoning effort", active.effort.choiceLabel(), next = true) { menu = "Reasoning effort" }
                    if (active.speeds.size > 1) PickRow("Speed", active.speed.choiceLabel(), next = true) { menu = "Speed" }
                    HorizontalDivider(color = palette.outlineVariant)
                    PickRow("Advanced", icon = Icons.Outlined.Tune, next = true) { menu = ""; advanced = true }
                }
                "Model" -> {
                    Label(active.name + if (s.fetching) " · Loading…" else " · " + s.models.size + " available", Modifier.padding(9.dp))
                    Field("Search models", filter) { filter = it }
                    PickRow("Enter model ID…", icon = Icons.Outlined.Add) { menu = ""; manual = true }
                    PickRow("Refresh models", icon = Icons.Outlined.Refresh) { if (!s.fetching) send(Action.LoadModels) }
                    PickRow("Change provider", icon = Icons.Outlined.Settings) { menu = ""; nav(Pane.SETTINGS) }
                    val models = (listOf(active.model) + s.models).distinct().filter { it.isNotBlank() && it.contains(filter, true) }
                    models.take(100).forEach { id -> PickRow(id, checked = id == active.model) { select(active.selectModel(id, s.catalog)) } }
                    if (models.size > 100) Label("Filter to narrow the first 100 matches", Modifier.padding(8.dp))
                }
                "Reasoning effort" -> (listOf("") + active.efforts).forEach { level ->
                    PickRow(level.choiceLabel(), checked = level == active.effort) { select(active.copy(effort = level)) }
                }
                "Speed" -> {
                    Label("Faster processing can cost more. Availability depends on your account.", Modifier.padding(9.dp))
                    active.speeds.forEach { speed ->
                        PickRow(speed.choiceLabel(), checked = speed == active.speed) { select(active.copy(speed = speed)) }
                    }
                }
            }
        }
    }
    if (manual) Prompt("Choose a model", "Model ID", active.model, cancel = { manual = false }) {
        manual = false
        if (it.isNotBlank()) select(active.selectModel(it, s.catalog))
    }
    if (advanced) AdvancedPicker(active, { advanced = false; select(it) }, { advanced = false })
}

@Composable private fun WorkerPicker(s: UiState, pick: (List<String>) -> Unit, close: () -> Unit) {
    var selected by remember(s.workerModels) { mutableStateOf(s.workerModels.toSet()) }
    val options = (s.workerModels + listOfNotNull(s.profile?.model) + s.models).distinct().filter { it.isNotBlank() }.take(100)
    AlertDialog(onDismissRequest = close, title = { Text("Subagents") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Choose up to three workers for separate reviews. Their requests can incur additional charges.", color = palette.secondary, style = MaterialTheme.typography.bodySmall)
            if (options.isEmpty()) Label("Load models in Settings to choose workers")
            options.forEach { id -> Row(Modifier.fillMaxWidth().clickable(enabled = id in selected || selected.size < 3) { selected = if (id in selected) selected - id else selected + id }, verticalAlignment = Alignment.CenterVertically) {
                Checkbox(id in selected, { selected = if (it) selected + id else selected - id }, enabled = id in selected || selected.size < 3)
                Text(id, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            } }
        }
    }, dismissButton = { TextButton(close) { Text("Cancel") } }, confirmButton = { Button({ pick(selected.toList()) }) { Text("Apply") } })
}

@Composable private fun AdvancedPicker(active: ProviderProfile, pick: (ProviderProfile) -> Unit, close: () -> Unit) {
    var temperature by remember(active) { mutableStateOf(active.temperature?.toString().orEmpty()) }
    var maxOutput by remember(active) { mutableStateOf(active.maxOutput.toString()) }
    var streaming by remember(active) { mutableStateOf(active.streaming) }
    var tools by remember(active) { mutableStateOf(active.tools) }
    var structured by remember(active) { mutableStateOf(active.structured) }
    var error by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = close, title = { Text("Advanced settings") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(temperature, { temperature = it }, Modifier.fillMaxWidth(), label = { Text("Temperature · blank for default") }, singleLine = true, shape = compact)
            OutlinedTextField(maxOutput, { maxOutput = it.filter(Char::isDigit).take(6) }, Modifier.fillMaxWidth(), label = { Text("Max output tokens") }, singleLine = true, shape = compact)
            Turn("Streaming", streaming) { streaming = it }
            if (active.discovered?.tools != false) Turn("Tool calling", tools) { tools = it }
            if (active.discovered?.structured != false) Turn("Structured JSON", structured) { structured = it }
            if (error.isNotBlank()) Text(error, color = palette.error, style = MaterialTheme.typography.bodySmall)
        }
    }, dismissButton = { TextButton(close) { Text("Cancel") } }, confirmButton = { Button({
        val parsedTemperature = temperature.trim().takeIf(String::isNotEmpty)?.toDoubleOrNull()
        val parsedOutput = maxOutput.toIntOrNull()
        if ((temperature.isNotBlank() && parsedTemperature == null) || parsedTemperature != null && parsedTemperature !in 0.0..2.0 || parsedOutput == null || parsedOutput <= 0) error = "Enter a temperature from 0 to 2 and a positive output limit"
        else try {
            val next = active.copy(temperature = parsedTemperature, maxOutput = parsedOutput, streaming = streaming, tools = tools, structured = structured)
            next.validate()
            pick(next)
        } catch (e: IllegalArgumentException) { error = e.message.orEmpty() }
    }) { Text("Apply") } })
}

@Composable private fun ChatMessage(message: Message) {
    Column(Modifier.fillMaxWidth()) {
        when (message.role) {
            "user" -> SelectionContainer(Modifier.align(Alignment.End).padding(start = 18.dp).background(palette.primaryContainer, RoundedCornerShape(18.dp)).padding(14.dp, 10.dp)) {
                Text((if (message.image != null) "[Image] " else "") + message.text)
            }
            "tool" -> Disclosure(message.name ?: "Tool result", message.text)
            else -> if (message.text.isNotBlank()) Markdown(message.text)
        }
        message.calls.forEach { Disclosure(it.name, it.args.toString()) }
    }
}

@Composable internal fun Disclosure(title: String, content: String) {
    var open by remember(content) { mutableStateOf(false) }
    Option(title, icon = if (open) Icons.Outlined.KeyboardArrowDown else Icons.Outlined.KeyboardArrowRight) { open = !open }
    AnimatedVisibility(open) { Code(content) }
}

@Composable internal fun Tasks(s: UiState) {
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Heading(s.status.ifBlank { if (s.busy) "Working" else "Idle" }); Label(s.queued.toString() + " queued · " + s.tokens + " tokens") }
        item { Heading("Plan"); if (s.plan.isEmpty()) Label("No steps yet") }
        items(s.plan) { Text(it) }
        item { Heading("Subagents"); if (s.agents.isEmpty()) Label("No subagents") }
        items(s.agents) { Code(it) }
        items(s.activity) { Label(it) }
        item { Heading("Tool activity") }
        items(s.messages.filter { it.calls.isNotEmpty() || it.role == "tool" }) { ChatMessage(it) }
    }
}
