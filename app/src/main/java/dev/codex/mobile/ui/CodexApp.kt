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
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.unit.sp
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
    val navigate: (Pane) -> Unit = { target -> pane = target; if (drawer.isOpen) scope.launch { drawer.close() } }

    LaunchedEffect(state.notice) {
        if (state.notice.isNotBlank()) {
            snackbar.showSnackbar(state.notice, withDismissAction = true)
            dispatch(Action.Dismiss)
        }
    }
    Surface(Modifier.fillMaxSize(), color = palette.background) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
            val wide = maxWidth >= 680.dp
            val sidebarWidth = (maxWidth * .23f).coerceIn(240.dp, 304.dp)
            val split = maxWidth >= 800.dp && pane != Pane.CHAT
            val desktop = maxWidth >= 1080.dp
            val showSidebar = wide && sidebarExpanded && (!split || desktop)
            BackHandler(drawer.isOpen) { scope.launch { drawer.close() } }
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
                    AnimatedVisibility(
                        visible = showSidebar,
                        enter = expandHorizontally(),
                        exit = shrinkHorizontally()
                    ) {
                        Sidebar(state, dispatch, navigate, Modifier.width(sidebarWidth).fillMaxHeight())
                    }
                    if (showSidebar) VerticalDivider(color = palette.outlineVariant)
                    MainPane(state, dispatch, pane, navigate, split) {
                        if (wide && (!split || desktop)) sidebarExpanded = !sidebarExpanded else scope.launch { drawer.open() }
                    }
                }
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.TopCenter).padding(bottom = 12.dp))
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
    toggleSidebar: () -> Unit
) {
    val holder = rememberSaveableStateHolder()
    Row(Modifier.fillMaxSize()) {
        if (split || pane == Pane.CHAT) {
            Column(Modifier.weight(1f).fillMaxHeight()) {
                TopBar(state, Pane.CHAT, toggleSidebar, navigate, dispatch)
                holder.SaveableStateProvider("chat") { Conversation(state, dispatch, navigate) }
            }
        }
        if (split) VerticalDivider(color = palette.outlineVariant)
        if (pane != Pane.CHAT) {
            Column(Modifier.weight(if (split) 1.12f else 1f).fillMaxHeight()) {
                if (!split) TopBar(state, pane, toggleSidebar, navigate, dispatch)
                if (split) {
                    Row(Modifier.fillMaxWidth().height(46.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Choice(pane.title, Pane.entries.drop(1).map { it.title }, onPick = { name -> navigate(Pane.entries.first { it.title == name }) })
                        Spacer(Modifier.weight(1f))
                        if (pane == Pane.FILES || pane == Pane.REVIEW) Glyph(Icons.Outlined.Refresh, "Refresh") { dispatch(Action.Refresh) }
                        Glyph(Icons.Outlined.Close, "Close panel") { navigate(Pane.CHAT) }
                    }
                    HorizontalDivider(color = palette.outlineVariant)
                }
                holder.SaveableStateProvider(pane.name) { PaneBody(state, dispatch, pane, navigate) }
            }
        }
    }
}

@Composable private fun PaneBody(state: UiState, dispatch: Dispatch, pane: Pane, navigate: (Pane) -> Unit) {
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

@Composable private fun TopBar(state: UiState, pane: Pane, toggleSidebar: () -> Unit, navigate: (Pane) -> Unit, dispatch: Dispatch) {
    Row(
        Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Glyph(Icons.Outlined.Menu, "Toggle sidebar", onClick = toggleSidebar)
        val title = if (pane == Pane.CHAT) state.threads.find { it.id == state.threadId }?.title ?: "New thread" else pane.title
        Text(title, Modifier.weight(1f).padding(horizontal = 4.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleMedium)
        if (pane == Pane.CHAT) {
            state.git?.let { Label("${it.changed.size} files", Modifier.padding(horizontal = 6.dp)) }
            Glyph(Pane.FILES.icon, "Files", onClick = { navigate(Pane.FILES) })
            Glyph(Pane.REVIEW.icon, "Review", onClick = { navigate(Pane.REVIEW) })
            Glyph(Pane.TERMINAL.icon, "Terminal", onClick = { navigate(Pane.TERMINAL) })
        } else {
            if (pane == Pane.FILES || pane == Pane.REVIEW) Glyph(Icons.Outlined.Refresh, "Refresh") { dispatch(Action.Refresh) }
            Glyph(Icons.Outlined.Close, "Back to chat", onClick = { navigate(Pane.CHAT) })
        }
    }
}

@Composable private fun Sidebar(state: UiState, dispatch: Dispatch, navigate: (Pane) -> Unit, modifier: Modifier) {
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var creating by remember { mutableStateOf(false) }
    val filtered = remember(query, state.threads) {
        state.threads.filter { it.title.contains(query, true) || it.project.contains(query, true) }.sortedByDescending { it.updated }
    }
    val pinned = filtered.filter { it.pinned }
    val recents = filtered.filterNot { it.pinned }
    Column(modifier.background(palette.surfaceVariant).padding(horizontal = 10.dp, vertical = 8.dp)) {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 10.dp)) {
            item {
                Option("New thread", icon = Icons.Outlined.EditNote) { dispatch(Action.Thread("")); navigate(Pane.CHAT) }
                Option("Search", searching, Icons.Outlined.Search) { searching = !searching; query = "" }
                if (searching) Field("Search threads and projects", query, Modifier.padding(4.dp)) { query = it }
                Option("Plugins", icon = Pane.PLUGINS.icon) { navigate(Pane.PLUGINS) }
                Option("GitHub & tools", icon = Pane.TOOLS.icon) { navigate(Pane.TOOLS) }
                Option("Tasks", icon = Pane.TASKS.icon, detail = if (state.busy) "Running" else "") { navigate(Pane.TASKS) }
            }
            if (pinned.isNotEmpty()) {
                item { SidebarSection("Pinned") }
                items(pinned, key = { "pin-" + it.id }) { ThreadRow(it, state.threadId, dispatch, navigate) }
            }
            item {
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    SidebarSection("Projects", Modifier.weight(1f))
                    Glyph(Icons.Outlined.CreateNewFolder, "Create project") { creating = true }
                }
                if (state.projects.isEmpty()) Option("Import folder", icon = Icons.Outlined.FolderOpen) { dispatch(Action.ImportFolder) }
            }
            items(state.projects.filter { it.contains(query, true) }, key = { "project-" + it }) { project ->
                Option(project, state.project == project, Icons.Outlined.Folder) { dispatch(Action.Project(project)); navigate(Pane.CHAT) }
            }
            item { SidebarSection("Recents") }
            if (recents.isEmpty()) item { Label(if (query.isBlank()) "No recent threads" else "No matches", Modifier.padding(10.dp)) }
            items(recents, key = { "recent-" + it.id }) { ThreadRow(it, state.threadId, dispatch, navigate) }
        }
        Option("Settings", icon = Pane.SETTINGS.icon) { navigate(Pane.SETTINGS) }
    }
    if (creating) Prompt("New project", "Project name", cancel = { creating = false }) {
        creating = false
        dispatch(Action.Project(it))
        navigate(Pane.FILES)
    }
}

@Composable private fun ThreadRow(item: ThreadItem, current: String, dispatch: Dispatch, navigate: (Pane) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            Option(item.title, item.id == current, detail = relativeAge(item.updated)) {
                dispatch(Action.Thread(item.id))
                navigate(Pane.CHAT)
            }
        }
        Glyph(Icons.Outlined.PushPin, (if (item.pinned) "Unpin " else "Pin ") + item.title, item.pinned) {
            dispatch(Action.Pin(item.id))
        }
    }
}

@Composable private fun SidebarSection(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.padding(horizontal = 9.dp, vertical = 8.dp), color = palette.secondary, fontSize = 13.sp)
}

private fun relativeAge(updated: Long): String {
    val minutes = ((System.currentTimeMillis() - updated) / 60000).coerceAtLeast(0)
    return when { minutes < 1 -> "now"; minutes < 60 -> minutes.toString() + "m"; minutes < 1440 -> (minutes / 60).toString() + "h"; else -> (minutes / 1440).toString() + "d" }
}
