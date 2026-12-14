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

@Composable internal fun Review(s: UiState, send: Dispatch) {
    val lines = remember(s.diff) { s.diff.lines() }
    val dark = palette.surface.red < .5f
    var restore by remember { mutableStateOf<String?>(null) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 12.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Heading("Changes", Modifier.weight(1f))
                Glyph(Icons.Outlined.Refresh, "Refresh changes") { send(Action.Refresh) }
                Glyph(Icons.Outlined.CheckCircleOutline, "Accept current changes") { send(Action.Checkpoint) }
            }
        }
        if (s.diff.isBlank()) item { Label("No changes to show", Modifier.padding(12.dp)) }
        else items(lines) { line ->
            val tone = when {
                line.startsWith("+++") || line.startsWith("---") || line.startsWith("@@") -> palette.secondary
                line.startsWith('+') -> if (dark) Color(0xff94e1b5) else Color(0xff155e36)
                line.startsWith('-') -> if (dark) Color(0xffffb4ac) else Color(0xffa02322)
                else -> palette.primary
            }
            SelectionContainer {
                Text(line, Modifier.fillMaxWidth().background(if (tone == palette.primary) Color.Transparent else tone.copy(alpha = .10f))
                    .padding(horizontal = 12.dp), style = mono, color = tone)
            }
        }
        item { Heading("Checkpoints", Modifier.padding(12.dp)) }
        if (s.checkpoints.isEmpty()) item { Label("No checkpoints yet", Modifier.padding(horizontal = 12.dp)) }
        items(s.checkpoints) { checkpoint -> Option(checkpoint, icon = Icons.Outlined.Restore) { restore = checkpoint } }
    }
    restore?.let { id -> Verify("Restore checkpoint?", "This may overwrite local changes.\n" + id, "Restore", { restore = null }) {
        restore = null; send(Action.Restore(id))
    } }
}

@Composable internal fun Terminal(s: UiState, send: Dispatch) {
    var command by remember { mutableStateOf("") }
    val list = rememberLazyListState()
    LaunchedEffect(s.terminal.size) { if (s.terminal.isNotEmpty()) list.scrollToItem(s.terminal.lastIndex) }
    fun run() { if (command.isNotBlank()) { send(Action.Run(command)); command = "" } }
    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Label(s.project + " / " + s.cwd, Modifier.weight(1f))
            Glyph(Icons.Outlined.Refresh, "Refresh terminal") { send(Action.Refresh) }
        }
        Label("Restricted commands only. Run help for the allowlist.")
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(s.terminal) { output -> SelectionContainer { Text(output, style = mono) } }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(command, { command = it }, Modifier.weight(1f), textStyle = mono, label = { Text("Command") }, shape = compact,
                singleLine = true, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Go),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onGo = { run() }))
            Glyph(Icons.Outlined.PlayArrow, "Run") { run() }
        }
    }
}
