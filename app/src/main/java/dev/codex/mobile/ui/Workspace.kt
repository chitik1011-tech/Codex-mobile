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

import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import kotlinx.coroutines.launch

@Composable internal fun Workspace(s: UiState, send: Dispatch) {
    val tab = s.tabs.find { it.path == s.activePath }
    var browse by rememberSaveable(s.project) { mutableStateOf(tab == null) }
    var creating by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var collapsed by remember(s.project) { mutableStateOf(emptySet<String>()) }
    var preview by rememberSaveable { mutableStateOf(false) }
    var find by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Glyph(Icons.Outlined.FolderOpen, "Project tree", browse) { browse = !browse }
            Glyph(Icons.Outlined.NoteAdd, "New file") { creating = true }
            Glyph(Icons.Outlined.DriveFolderUpload, "Import folder") { send(Action.ImportFolder) }
            if (tab != null && !browse) {
                Glyph(Icons.Outlined.Save, "Save") { send(Action.Save(tab.path)) }
                Glyph(Icons.Outlined.FileDownload, "Export file") { send(Action.ExportFile) }
                Glyph(Icons.Outlined.FindReplace, "Find and replace", find) { find = !find; preview = false }
                Glyph(Icons.Outlined.Visibility, "Preview Markdown", preview) { preview = !preview; find = false }
                Glyph(Icons.Outlined.Refresh, "Refresh workspace") { send(Action.Refresh) }
            }
        }
        if (s.tabs.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState())) {
            s.tabs.forEach { item ->
                Row(Modifier.background(if (tab == item && !browse) palette.primaryContainer else Color.Transparent, compact),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text((if (item.dirty) "• " else "") + item.path.substringAfterLast('/'),
                        Modifier.clickable { browse = false; send(Action.Open(item.path)) }.padding(10.dp), style = MaterialTheme.typography.bodyMedium)
                    Glyph(Icons.Outlined.Close, "Close " + item.path) { if (item.dirty) closing = item.path else send(Action.Close(item.path)) }
                }
            }
        }
        HorizontalDivider()
        if (browse || tab == null) {
            Field("Filter files in " + s.project, query, Modifier.padding(8.dp)) { query = it }
            val files = remember(s.files, query, collapsed) { tree(s.files.filter { it.contains(query, true) }, collapsed) }
            LazyColumn(Modifier.fillMaxSize().padding(horizontal = 8.dp)) {
                if (files.isEmpty()) item { Label("No files. Create a file or import a folder.", Modifier.padding(8.dp)) }
                items(files, key = { it.path }) { file ->
                    Row(Modifier.fillMaxWidth().padding(start = (file.depth.coerceAtMost(10) * 12).dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) {
                            Option(file.path.substringAfterLast('/'), file.path == tab?.path,
                                if (!file.directory) Icons.Outlined.Description else if (file.path in collapsed) Icons.Outlined.Folder else Icons.Outlined.FolderOpen) {
                                if (file.directory) collapsed = if (file.path in collapsed) collapsed - file.path else collapsed + file.path
                                else { browse = false; preview = false; send(Action.Open(file.path)) }
                            }
                        }
                        if (!file.directory) {
                            IconButton(onClick = { deleting = file.path }, modifier = Modifier.size(36.dp)) {
                                Icon(Icons.Outlined.DeleteOutline, "Delete " + file.path, tint = palette.secondary)
                            }
                        }
                    }
                }
            }
        } else {
            Label(tab.path, Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
            if (preview) Box(Modifier.verticalScroll(rememberScrollState()).padding(14.dp)) { Markdown(tab.text) }
            else key(tab.path) { Editor(tab, find, send) }
        }
    }
    if (creating) Prompt("New file", "Relative path", cancel = { creating = false }) {
        creating = false; browse = false; preview = false; send(Action.Open(it))
    }
    closing?.let { path -> Verify("Discard unsaved edits?", path, "Discard", { closing = null }) {
        closing = null; send(Action.Close(path))
    } }
    deleting?.let { path -> Verify("Delete file?", "This removes the file from the project and can be restored from Changes.\n" + path, "Delete", { deleting = null }) {
        deleting = null; send(Action.DeleteFile(path))
    } }
}

private val syntax = Regex("//[^\\n]*|#[^\\n]*|\"(?:[^\"\\\\]|\\\\.)*\"|\\b(?:fun|class|if|else|return|package|import|val|var|private|public|object|true|false|def|let|const|function|export|from|async|await|while|for|in|interface|enum|null|int|void|String|when|override|suspend)\\b")
private class Highlight(val dark: Boolean) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        if (text.length > 100_000) return TransformedText(text, OffsetMapping.Identity)
        val result = buildAnnotatedString {
            append(text)
            for (match in syntax.findAll(text)) {
                val color = when (match.value.first()) {
                    '/', '#' -> if (dark) Color(0xff97a0ab) else Color(0xff5e6874)
                    '"' -> if (dark) Color(0xff82d4a9) else Color(0xff176339)
                    else -> if (dark) Color(0xffc4a7ff) else Color(0xff7040b4)
                }
                addStyle(SpanStyle(color), match.range.first, match.range.last + 1)
            }
        }
        return TransformedText(result, OffsetMapping.Identity)
    }
}

@Composable private fun Editor(tab: EditorTab, find: Boolean, send: Dispatch) {
    var value by remember { mutableStateOf(TextFieldValue(tab.text)) }
    var target by remember { mutableStateOf("") }
    var replace by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    val y = rememberScrollState()
    val scope = rememberCoroutineScope()
    val height = with(LocalDensity.current) { 20.sp.roundToPx() }
    val dark = palette.surface.red < .5f
    val highlight = remember(dark) { Highlight(dark) }
    LaunchedEffect(tab.text) { if (tab.text != value.text) value = TextFieldValue(tab.text) }
    fun edit(next: TextFieldValue) {
        if (value.text != next.text) send(Action.Edit(tab.path, next.text))
        value = next
    }
    Column(Modifier.fillMaxSize()) {
        if (find) {
            Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Field("Find", target, Modifier.weight(1f)) { target = it }
                Glyph(Icons.Outlined.Search, "Find next") {
                    val start = nextMatch(value.text, target, value.selection.end)
                    if (start == null) error = "No matches" else {
                        error = ""; value = value.copy(selection = TextRange(start, start + target.length))
                        scope.launch { y.scrollTo(height * value.text.take(start).count { it == '\n' }) }
                    }
                }
                Field("Replace", replace, Modifier.weight(1f)) { replace = it }
                TextButton({
                    val result = replaceAllBounded(value.text, target, replace)
                    if (result != null) { edit(TextFieldValue(result)); error = "" } else error = "Empty query or replacement exceeds editor limit"
                }) { Text("All") }
            }
            if (error.isNotBlank()) Label(error)
        }
        Row(Modifier.fillMaxSize().verticalScroll(y).padding(top = 8.dp)) {
            val numbers = remember(value.text) { (1..(value.text.count { it == '\n' } + 1)).joinToString("\n") }
            Text(numbers, Modifier.padding(horizontal = 10.dp), style = mono, textAlign = TextAlign.End, color = palette.secondary)
            BoxWithConstraints(Modifier.weight(1f)) {
                val width = maxWidth
                Box(Modifier.horizontalScroll(rememberScrollState())) {
                    BasicTextField(value, ::edit, Modifier.widthIn(min = width).padding(end = 16.dp),
                        textStyle = mono.copy(color = palette.primary), cursorBrush = SolidColor(palette.primary), visualTransformation = highlight,
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false))
                }
            }
        }
    }
}

@Composable internal fun Markdown(text: String) {
    SelectionContainer {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            remember(text) { markdownSections(text) }.forEach { line ->
                when {
                    line.code -> Code(line.text)
                    line.heading > 0 -> Text(line.text, fontWeight = FontWeight.SemiBold, fontSize = (23 - line.heading).sp)
                    else -> Text(line.text)
                }
            }
        }
    }
}
