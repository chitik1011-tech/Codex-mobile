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

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import kotlinx.coroutines.launch

internal enum class Pane(val title: String, val icon: ImageVector) {
    CHAT("Home", Icons.Outlined.Home), TASKS("Tasks", Icons.Outlined.Checklist),
    FILES("Files", Icons.Outlined.FolderOpen), REVIEW("Review", Icons.Outlined.Difference),
    TERMINAL("Terminal", Icons.Outlined.Terminal), TOOLS("GitHub & tools", Icons.Outlined.Build),
    PLUGINS("Plugins", Icons.Outlined.Extension), SETTINGS("Settings", Icons.Outlined.Settings)
}

@Composable fun CodexApp(state: UiState, dispatch: Dispatch) = ClientTheme(state.theme) {
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var pane by rememberSaveable { mutableStateOf(Pane.CHAT) }
    var expanded by rememberSaveable { mutableStateOf(true) }
    val snack = remember { SnackbarHostState() }
    val holder = rememberSaveableStateHolder()
    val navigate: (Pane) -> Unit = {
        pane = it
        if (drawer.isOpen) scope.launch { drawer.close() }
    }
    LaunchedEffect(state.notice) {
        if (state.notice.isNotBlank()) {
            snack.showSnackbar(state.notice, withDismissAction = true)
            dispatch(Action.Dismiss)
        }
    }
    Surface(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.safeDrawingPadding().imePadding()) {
            val wide = maxWidth >= 640.dp
            val split = maxWidth >= 760.dp && pane != Pane.CHAT
            val desktopWidth = maxWidth >= 1120.dp
            val showNav = wide && expanded && (!split || desktopWidth)
            BackHandler(!drawer.isOpen && pane != Pane.CHAT) { navigate(Pane.CHAT) }
            ModalNavigationDrawer(drawerContent = {
                ModalDrawerSheet(Modifier.width(320.dp), drawerContainerColor = palette.surfaceVariant) {
                    Row { Rail(pane, navigate); Navigation(state, dispatch, navigate) }
                }
            }, drawerState = drawer, gesturesEnabled = !showNav && (!wide || drawer.isOpen)) {
                Row(Modifier.fillMaxSize()) {
                    if (wide) Rail(pane, navigate)
                    AnimatedVisibility(showNav, enter = expandHorizontally(), exit = shrinkHorizontally()) {
                        Row { Navigation(state, dispatch, navigate); VerticalDivider() }
                    }
                    if (split || pane == Pane.CHAT) {
                        Column(Modifier.weight(1f)) {
                            Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Glyph(Icons.Outlined.Menu, "Chats") {
                                    if (wide && (!split || desktopWidth)) expanded = !expanded else scope.launch { drawer.open() }
                                }
                                Heading(state.threads.find { it.id == state.threadId }?.title ?: "New chat", Modifier.weight(1f))
                                Glyph(Pane.FILES.icon, "Files", pane == Pane.FILES) { navigate(Pane.FILES) }
                                Glyph(Pane.REVIEW.icon, "Review", pane == Pane.REVIEW) { navigate(Pane.REVIEW) }
                                Glyph(Pane.TERMINAL.icon, "Terminal", pane == Pane.TERMINAL) { navigate(Pane.TERMINAL) }
                            }
                            holder.SaveableStateProvider("chat") { Conversation(state, dispatch, navigate) }
                        }
                    }
                    if (split) VerticalDivider()
                    if (pane != Pane.CHAT) {
                        Column(Modifier.weight(if (split) 1.12f else 1f)) {
                            Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (!split) Glyph(Icons.Outlined.Menu, "Chats") {
                                    if (wide) expanded = !expanded else scope.launch { drawer.open() }
                                }
                                Choice(pane.title, Pane.entries.drop(1).map { it.title }) { name -> navigate(Pane.entries.first { it.title == name }) }
                                Spacer(Modifier.weight(1f))
                                if (pane == Pane.FILES || pane == Pane.REVIEW) Glyph(Icons.Outlined.Refresh, "Refresh") { dispatch(Action.Refresh) }
                                Glyph(Icons.Outlined.Close, "Back to chat") { navigate(Pane.CHAT) }
                            }
                            HorizontalDivider()
                            holder.SaveableStateProvider(pane.name) {
                                when (pane) {
                                    Pane.CHAT -> Unit
                                    Pane.TASKS -> Tasks(state)
                                    Pane.FILES -> Workspace(state, dispatch)
                                    Pane.REVIEW -> Review(state, dispatch)
                                    Pane.TERMINAL -> Terminal(state, dispatch)
                                    Pane.SETTINGS -> Preferences(state, dispatch)
                                    Pane.PLUGINS -> Plugins(state, dispatch, navigate)
                                    Pane.TOOLS -> Tools(state, dispatch, navigate)
                                }
                            }
                        }
                    }
                }
            }
            SnackbarHost(snack, Modifier.align(Alignment.BottomCenter))
        }
    }
    state.approval?.let { request ->
        Verify("Allow " + request.name + "?", request.risk.name + "\n\n" + request.args, "Allow once",
            { dispatch(Action.Approve(false)) }, { dispatch(Action.Approve(true)) })
    }
}

@Composable private fun Rail(current: Pane, navigate: (Pane) -> Unit) {
    Column(Modifier.width(52.dp).fillMaxHeight().background(palette.surfaceContainer).padding(vertical = 6.dp).verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Pane.entries.forEach { pane ->
            if (pane == Pane.SETTINGS) HorizontalDivider(Modifier.width(24.dp))
            Glyph(pane.icon, pane.title, current == pane) { navigate(pane) }
        }
    }
}

@Composable private fun Navigation(state: UiState, dispatch: Dispatch, navigate: (Pane) -> Unit) {
    var creating by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    Column(Modifier.width(268.dp).fillMaxHeight().background(palette.surfaceVariant).padding(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Heading("Codex Mobile", Modifier.weight(1f).padding(start = 8.dp))
            Glyph(Icons.Outlined.Search, "Search chats", search) { search = !search; query = "" }
        }
        if (search) Field("Search chats", query) { query = it }
        LazyColumn(Modifier.weight(1f)) {
            item {
                Option("New chat", state.messages.isEmpty(), Icons.Outlined.EditNote) { dispatch(Action.Thread("")); navigate(Pane.CHAT) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Label("Projects", Modifier.weight(1f).padding(start = 8.dp))
                    Glyph(Icons.Outlined.CreateNewFolder, "Create project") { creating = true }
                }
            }
            items(state.projects) { project ->
                Option(project, state.project == project, Icons.Outlined.Folder) { dispatch(Action.Project(project)); navigate(Pane.CHAT) }
            }
            item { Label("Recents", Modifier.padding(8.dp)) }
            items(state.threads.filter { it.title.contains(query, true) }, key = { it.id }) { thread ->
                val minutes = (System.currentTimeMillis() - thread.updated) / 60000
                val age = when {
                    minutes < 1 -> "now"
                    minutes < 60 -> minutes.toString() + "m"
                    minutes < 1440 -> (minutes / 60).toString() + "h"
                    else -> (minutes / 1440).toString() + "d"
                }
                Option(thread.title, thread.id == state.threadId, detail = age) { dispatch(Action.Thread(thread.id)); navigate(Pane.CHAT) }
            }
        }
        Label("Independent client · Unaffiliated with OpenAI", Modifier.padding(8.dp))
    }
    if (creating) Prompt("New project", "Project name", cancel = { creating = false }) {
        creating = false; dispatch(Action.Project(it)); navigate(Pane.FILES)
    }
}
