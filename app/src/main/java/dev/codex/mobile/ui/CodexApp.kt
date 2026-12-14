package dev.codex.mobile.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
    var sidebarExpanded by rememberSaveable { mutableStateOf(true) }
    val snackbar = remember { SnackbarHostState() }
    val holder = rememberSaveableStateHolder()
    val navigate: (Pane) -> Unit = { target -> pane = target; if (drawer.isOpen) scope.launch { drawer.close() } }

    LaunchedEffect(state.notice) {
        if (state.notice.isNotBlank()) {
            snackbar.showSnackbar(state.notice, withDismissAction = true)
            dispatch(Action.Dismiss)
        }
    }
    Surface(Modifier.fillMaxSize(), color = palette.background) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
            val wide = maxWidth >= 600.dp
            val split = maxWidth >= 800.dp && pane != Pane.CHAT
            val desktop = maxWidth >= 1080.dp
            val showSidebar = wide && sidebarExpanded && (!split || desktop)
            BackHandler(!drawer.isOpen && pane != Pane.CHAT) { navigate(Pane.CHAT) }
            ModalNavigationDrawer(
                drawerState = drawer,
                gesturesEnabled = !showSidebar,
                drawerContent = {
                    ModalDrawerSheet(
                        modifier = Modifier.width(304.dp),
                        drawerContainerColor = palette.surfaceVariant,
                        drawerShape = RoundedCornerShape(topEnd = 18.dp, bottomEnd = 18.dp)
                    ) { Sidebar(state, dispatch, navigate, Modifier.fillMaxSize()) }
                }
            ) {
                Row(Modifier.fillMaxSize()) {
                    if (wide) Rail(pane, navigate)
                    AnimatedVisibility(
                        visible = showSidebar,
                        enter = expandHorizontally(),
                        exit = shrinkHorizontally()
                    ) {
                        Sidebar(state, dispatch, navigate, Modifier.width(292.dp).fillMaxHeight())
                    }
                    if (showSidebar || wide) VerticalDivider(color = palette.outlineVariant)
                    MainPane(state, dispatch, pane, navigate, split, desktop, sidebarExpanded) {
                        if (wide && (!split || desktop)) sidebarExpanded = !sidebarExpanded else scope.launch { drawer.open() }
                    }
                }
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp))
        }
    }
    state.approval?.let { request ->
        Verify(
            "Allow " + request.name + "?",
            request.risk.name + "\n\n" + request.args,
            "Allow once",
            { dispatch(Action.Approve(false)) },
            { dispatch(Action.Approve(true)) }
        )
    }
}

@Composable private fun MainPane(
    state: UiState,
    dispatch: Dispatch,
    pane: Pane,
    navigate: (Pane) -> Unit,
    split: Boolean,
    desktop: Boolean,
    sidebarExpanded: Boolean,
    toggleSidebar: () -> Unit
) {
    Row(Modifier.fillMaxSize()) {
        if (split || pane == Pane.CHAT) {
            Column(Modifier.weight(1f).fillMaxHeight()) {
                TopBar(state, pane, toggleSidebar, navigate, Modifier.fillMaxWidth())
                holderContent(state, dispatch, pane, navigate)
            }
        }
        if (split) VerticalDivider(color = palette.outlineVariant)
        if (pane != Pane.CHAT) {
            Column(Modifier.weight(if (split) 1.12f else 1f).fillMaxHeight()) {
                if (!split) TopBar(state, pane, toggleSidebar, navigate, Modifier.fillMaxWidth())
                if (split) {
                    Row(Modifier.fillMaxWidth().height(46.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Choice(pane.title, Pane.entries.drop(1).map { it.title }, onPick = { name -> navigate(Pane.entries.first { it.title == name }) })
                        Spacer(Modifier.weight(1f))
                        if (pane == Pane.FILES || pane == Pane.REVIEW) Glyph(Icons.Outlined.Refresh, "Refresh") { dispatch(Action.Refresh) }
                    }
                    HorizontalDivider(color = palette.outlineVariant)
                }
                holderContent(state, dispatch, pane, navigate)
            }
        }
    }
}

@Composable private fun holderContent(state: UiState, dispatch: Dispatch, pane: Pane, navigate: (Pane) -> Unit) {
    when (pane) {
        Pane.CHAT -> Conversation(state, dispatch, navigate)
        Pane.TASKS -> Tasks(state)
        Pane.FILES -> Workspace(state, dispatch)
        Pane.REVIEW -> Review(state, dispatch)
        Pane.TERMINAL -> Terminal(state, dispatch)
        Pane.SETTINGS -> Preferences(state, dispatch)
        Pane.PLUGINS -> Plugins(state, dispatch, navigate)
        Pane.TOOLS -> Tools(state, dispatch, navigate)
    }
}

@Composable private fun TopBar(state: UiState, pane: Pane, toggleSidebar: () -> Unit, navigate: (Pane) -> Unit, modifier: Modifier) {
    Row(
        modifier.height(52.dp).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Glyph(Icons.Outlined.Menu, "Toggle sidebar", onClick = toggleSidebar)
        val title = if (pane == Pane.CHAT) state.threads.find { it.id == state.threadId }?.title ?: "New thread" else pane.title
        Text(title, Modifier.weight(1f).padding(horizontal = 4.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleMedium)
        if (pane == Pane.CHAT) {
            if (state.git != null) {
                Label("+" + state.git.changed.values.count { it == "?" || it == "M" } + "  -" + state.git.changed.values.count { it == "D" }, Modifier.padding(horizontal = 6.dp))
            }
            Glyph(Pane.REVIEW.icon, "Review", onClick = { navigate(Pane.REVIEW) })
            Glyph(Pane.TERMINAL.icon, "Terminal", onClick = { navigate(Pane.TERMINAL) })
        } else {
            Glyph(Icons.Outlined.Close, "Back to chat", onClick = { navigate(Pane.CHAT) })
        }
    }
}

@Composable private fun Rail(current: Pane, navigate: (Pane) -> Unit) {
    Column(
        Modifier.width(56.dp).fillMaxHeight().background(palette.surfaceContainer).padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Glyph(Icons.Outlined.Code, "Codex", selected = current == Pane.CHAT) { navigate(Pane.CHAT) }
        Spacer(Modifier.height(10.dp))
        Pane.entries.drop(1).forEach { item ->
            if (item == Pane.SETTINGS) Spacer(Modifier.height(10.dp))
            Glyph(item.icon, item.title, current == item) { navigate(item) }
        }
    }
}

@Composable private fun Sidebar(state: UiState, dispatch: Dispatch, navigate: (Pane) -> Unit, modifier: Modifier) {
    var searchVisible by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var creating by remember { mutableStateOf(false) }
    Column(modifier.background(palette.surfaceVariant).padding(horizontal = 10.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Codex", Modifier.weight(1f).padding(horizontal = 8.dp), style = MaterialTheme.typography.titleLarge)
            Glyph(Icons.Outlined.Search, "Search", searchVisible) { searchVisible = !searchVisible; query = "" }
            Glyph(Icons.Outlined.EditNote, "New thread") { dispatch(Action.Thread("")); navigate(Pane.CHAT) }
        }
        if (searchVisible) Field("Search threads", query, Modifier.padding(top = 6.dp)) { query = it }
        Spacer(Modifier.height(10.dp))
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp), contentPadding = PaddingValues(bottom = 10.dp)) {
            item { SidebarSection("Workspace") }
            item { Option("New thread", state.messages.isEmpty() && state.threadId.isBlank(), Icons.Outlined.AddCircleOutline) { dispatch(Action.Thread("")); navigate(Pane.CHAT) } }
            item { Option("Tasks", false, Icons.Outlined.Checklist) { navigate(Pane.TASKS) } }
            item { SidebarSection("Projects") }
            if (state.projects.isEmpty()) item { Label("No projects yet", Modifier.padding(horizontal = 12.dp, vertical = 7.dp)) }
            items(state.projects, key = { it }) { project ->
                Option(project, state.project == project, Icons.Outlined.Folder) { dispatch(Action.Project(project)); navigate(Pane.CHAT) }
            }
            item { Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                SidebarSection("Recent threads", Modifier.weight(1f))
                Glyph(Icons.Outlined.CreateNewFolder, "Create project") { creating = true }
            } }
            val threads = state.threads.filter { query.isBlank() || it.title.contains(query, true) }
            if (threads.isEmpty()) item { Label("No recent threads", Modifier.padding(horizontal = 12.dp, vertical = 7.dp)) }
            items(threads, key = { it.id }) { thread ->
                val age = relativeAge(thread.updated)
                Option(thread.title, thread.id == state.threadId, detail = age, icon = if (thread.pinned) Icons.Outlined.PushPin else Icons.Outlined.ChatBubbleOutline) {
                    dispatch(Action.Thread(thread.id)); navigate(Pane.CHAT)
                }
            }
        }
        HorizontalDivider(color = palette.outlineVariant)
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Independent client", Modifier.weight(1f).padding(horizontal = 8.dp), style = MaterialTheme.typography.labelSmall, color = palette.secondary)
            Glyph(Icons.Outlined.Settings, "Settings") { navigate(Pane.SETTINGS) }
        }
    }
    if (creating) Prompt("New project", "Project name", cancel = { creating = false }) {
        creating = false
        dispatch(Action.Project(it))
        navigate(Pane.FILES)
    }
}

@Composable private fun SidebarSection(text: String, modifier: Modifier = Modifier) {
    Text(text.uppercase(), modifier.padding(horizontal = 10.dp, vertical = 8.dp), color = palette.secondary, style = MaterialTheme.typography.labelSmall)
}

private fun relativeAge(updated: Long): String {
    val minutes = ((System.currentTimeMillis() - updated) / 60000).coerceAtLeast(0)
    return when { minutes < 1 -> "now"; minutes < 60 -> minutes.toString() + "m"; minutes < 1440 -> (minutes / 60).toString() + "h"; else -> (minutes / 1440).toString() + "d" }
}

@Composable internal fun Tasks(s: UiState) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Heading(if (s.busy) "Working" else "Activity"); Label(s.status.ifBlank { "Ready" }) }
                if (s.tokens > 0) Label(s.tokens.toString() + " tokens")
            }
        }
        item { Heading("Plan") }
        if (s.plan.isEmpty()) item { Label("No plan steps yet") } else items(s.plan) { step -> Option(step, icon = Icons.Outlined.CheckCircleOutline) {} }
        item { Heading("Subagents") }
        if (s.agents.isEmpty()) item { Label("No subagents running") } else items(s.agents) { agent -> Code(agent) }
        item { Heading("Tool activity") }
        val toolMessages = s.messages.filter { it.calls.isNotEmpty() || it.role == "tool" }
        if (toolMessages.isEmpty()) item { Label("No tool calls yet") } else items(toolMessages) { message -> ChatMessage(message) }
    }
}
