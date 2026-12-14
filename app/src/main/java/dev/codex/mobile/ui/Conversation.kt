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

internal val efforts = listOf("Default", "Minimal", "Low", "Medium", "High", "XHigh")
internal val permissions = listOf("Read only", "Ask first", "Workspace")

@Composable internal fun Conversation(s: UiState, send: Dispatch, nav: (Pane) -> Unit) {
    var draft by rememberSaveable(s.threadId) { mutableStateOf("") }
    val active = s.profile
    var add by remember { mutableStateOf(false) }
    var manual by remember { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val tiny = maxHeight < 300.dp
        val empty = !s.busy && s.messages.isEmpty() && s.stream.isEmpty()
        Column(Modifier.widthIn(max = 780.dp).fillMaxSize().padding(horizontal = 14.dp)) {
            if (empty && !tiny) {
                Spacer(Modifier.weight(.9f))
                Text("What should we work on?", Modifier.align(Alignment.CenterHorizontally), fontSize = 24.sp, fontWeight = FontWeight.Medium)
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
                        if (s.busy) Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                            TextButton({ nav(Pane.TASKS) }) { Text(s.status.ifBlank { "Working" }, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        } else if (count > 0) Glyph(Icons.Outlined.Refresh, "Retry") { send(Action.Retry) }
                    }
                }
            }
            Surface(shape = RoundedCornerShape(22.dp), color = palette.surface, shadowElevation = 2.dp, border = BorderStroke(1.dp, palette.outlineVariant)) {
                Column(Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
                    if (s.imageAttached) Option("Attached image", icon = Icons.Outlined.Close) { send(Action.RemoveImage) }
                    BasicTextField(draft, { draft = it }, Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                        maxLines = if (tiny) 1 else 6, textStyle = MaterialTheme.typography.bodyLarge.copy(color = palette.primary), cursorBrush = SolidColor(palette.primary),
                        decorationBox = { field -> Box {
                            if (draft.isEmpty()) Text(if (empty) "Ask Codex to do anything" else "Ask for follow-up changes", color = palette.secondary, maxLines = 1)
                            field()
                        } })
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box {
                            Glyph(Icons.Outlined.Add, "Add") { add = true }
                            DropdownMenu(add, { add = false }) {
                                fun closeAnd(action: () -> Unit) { add = false; action() }
                                DropdownMenuItem({ Text("Image") }, { closeAnd { send(Action.PickImage) } }, enabled = active?.images == true)
                                DropdownMenuItem({ Text("Import folder") }, { closeAnd { send(Action.ImportFolder) } })
                                listOf(Pane.TASKS, Pane.TOOLS, Pane.PLUGINS, Pane.SETTINGS).forEach { target ->
                                    DropdownMenuItem({ Text(target.title) }, { closeAnd { nav(target) } })
                                }
                            }
                        }
                        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                            if (active != null) {
                                val options = (listOf(active.model) + s.models.take(100)).distinct() + "Enter model ID…"
                                Choice(active.model, options) { if (it == options.last()) manual = true else send(Action.Select(active.copy(model = it))) }
                                Choice(active.effort.ifBlank { "Default" }, efforts) { send(Action.Select(active.copy(effort = if (it == "Default") "" else it.lowercase()))) }
                            } else TextButton({ nav(Pane.SETTINGS) }) { Text("Set up provider") }
                        }
                        if (s.busy) Glyph(Icons.Outlined.StopCircle, "Stop agent") { send(Action.Stop) }
                        FilledIconButton({
                            if (active == null) nav(Pane.SETTINGS) else { send(Action.Send(draft.trim())); draft = "" }
                        }, enabled = draft.isNotBlank(), modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Outlined.ArrowUpward, if (s.busy) "Queue" else "Send", Modifier.size(20.dp))
                        }
                    }
                }
            }
            if (!tiny) Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.FolderOpen, null, Modifier.size(16.dp), tint = palette.secondary)
                Choice(s.project.ifBlank { "Project" }, s.projects) { send(Action.Project(it)) }
                Choice(permissions[s.permission.ordinal], permissions) { send(Action.Access(Permission.entries[permissions.indexOf(it)])) }
                if (s.tokens > 0) Label(s.tokens.toString() + " tokens")
                if (s.queued > 0) Label(" · " + s.queued + " queued")
            }
            if (empty && !tiny) {
                Label("Codex Mobile · Independent client", Modifier.align(Alignment.CenterHorizontally).padding(10.dp))
                Spacer(Modifier.weight(1.2f))
            }
        }
    }
    if (manual && active != null) Prompt("Choose a model", "Model ID", active.model, cancel = { manual = false }) {
        manual = false; send(Action.Select(active.copy(model = it)))
    }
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
        item { Heading("Tool activity") }
        items(s.messages.filter { it.calls.isNotEmpty() || it.role == "tool" }) { ChatMessage(it) }
    }
}
