package dev.codex.mobile

import android.app.Application
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.codex.core.*
import dev.codex.mobile.ui.*
import dev.codex.providers.Auth
import dev.codex.providers.ProviderEngine
import dev.codex.providers.ProviderProfile
import dev.codex.workspace.Workspace
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

class MobileApplication : Application()

class MainActivity : ComponentActivity() {
    private val model: CodexViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val state = model.state.collectAsStateWithLifecycle()
            CodexApp(state.value, model::dispatch)
        }
    }
}

/** Owns a foreground operation and its approval dialog across configuration changes. */
class CodexViewModel(application: Application) : AndroidViewModel(application) {
    private val storage = AppStorage(application)
    private val mutable = MutableStateFlow(UiState(profiles = ProviderProfile.presets))
    val state = mutable.asStateFlow()
    private val current get() = state.value
    private val bridge = PluginBridge(storage, mutable, application.applicationInfo.nativeLibraryDir)
    private val ready = CompletableDeferred<Unit>()
    private val actions = Mutex()
    private var request: Job? = null
    private var discovery: Job? = null
    private var pending: CompletableDeferred<Boolean>? = null
    private var project: Workspace? = null
    private var attachment: String? = null
    private var hidden = emptyList<String>()
    private val sessions = mutableMapOf<String, StoredThread>()
    private val workspace get() = checkNotNull(project) { "Open a project first" }

    init {
        viewModelScope.launch {
            try {
                val snapshot = withContext(Dispatchers.IO) { storage.loadSnapshot() }
                profiles(snapshot)
                val active = snapshot.threads.find { it.id == snapshot.activeThreadId }
                sessions.putAll(snapshot.threads.associateBy { it.id })
                mutable.update { s -> s.copy(
                    theme = Theme.entries.find { it.name == snapshot.theme } ?: Theme.SYSTEM,
                    permission = Permission.entries.find { it.name == snapshot.permission } ?: Permission.CONFIRM,
                    projects = snapshot.projects, plugins = snapshot.plugins, planOnly = snapshot.planOnly,
                    workerModels = snapshot.workerModels,
                    threads = snapshot.threads.map { ThreadItem(it.id, it.project, it.title, it.updated, it.pinned) }
                ) }
                val name = active?.project?.takeIf { it.isNotBlank() } ?: snapshot.project.ifBlank { "Local" }
                switchProject(name, active?.id.orEmpty())
                current.profile?.let { fetchModels(it, automatic = true) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                notice("Could not reopen local settings or the project. Select a project to retry.")
            } finally { ready.complete(Unit) }
        }
    }

    fun dispatch(action: Action) {
        viewModelScope.launch {
            ready.await()
            when (action) {
                Action.Stop -> { request?.cancel(); discovery?.cancel() }
                is Action.Approve -> pending?.complete(action.allow)
                Action.Dismiss -> notice("")
                is Action.Notice -> notice(action.text)
                else -> actions.withLock {
                    try {
                        if (current.busy) notice("Stop the active task before changing the workspace or settings.")
                        else handle(action)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        notice(safeError(e))
                    }
                }
            }
        }
    }

    private suspend fun handle(action: Action) {
        when (action) {
            is Action.Appearance -> mutable.update { it.copy(theme = action.theme) }
            is Action.Access -> mutable.update { it.copy(permission = action.permission) }
            is Action.Plan -> mutable.update { it.copy(planOnly = action.enabled) }
            is Action.Workers -> mutable.update { it.copy(workerModels = action.models.filter(String::isNotBlank).distinct().take(3)) }
            is Action.Pin -> mutable.update { s -> s.copy(threads = s.threads.map {
                if (it.id == action.id) it.copy(pinned = !it.pinned) else it
            }) }
            is Action.Project -> switchProject(action.name, "")
            is Action.Imported -> switchProject(action.name, "", imported = true)
            is Action.Thread -> {
                val thread = current.threads.find { it.id == action.id }
                require(action.id.isBlank() || thread != null) { "Session is unavailable" }
                val name = thread?.project?.takeIf { it.isNotBlank() } ?: current.project
                if (current.project != name || project == null) switchProject(name, action.id)
                else openSession(action.id)
            }
            is Action.Send -> return submit(action.text)
            Action.Retry -> return submit("", retry = true)
            is Action.Attach -> {
                require(action.dataUrl.length <= 16 * 1024 * 1024) { "Image exceeds provider limit" }
                attachment = action.dataUrl
                mutable.update { it.copy(imageAttached = true) }
                return
            }
            Action.RemoveImage -> {
                attachment = null
                mutable.update { it.copy(imageAttached = false) }
                return
            }
            is Action.SaveProfile -> {
                action.profile.validate(requireModel = false)
                profiles(withContext(Dispatchers.IO) { storage.saveProfile(action.profile, action.key, action.headers) })
                notice("Saved provider. Credentials use Android Keystore.")
                fetchModels(action.profile, automatic = true)
            }
            is Action.Select -> {
                val profile = action.profile
                profile.validate(requireModel = false)
                val switched = !sameProvider(current.profile, profile)
                profiles(withContext(Dispatchers.IO) { storage.selectProfile(profile) })
                if (switched) fetchModels(profile, automatic = true)
            }
            is Action.DeleteProfile -> profiles(withContext(Dispatchers.IO) { storage.deleteProfile(action.name) })
            is Action.ClearProviderKey -> {
                discovery?.cancel()
                withContext(Dispatchers.IO) { storage.clearProviderKey(action.name) }
                notice("API key removed. Custom headers were kept.")
            }
            Action.LoadModels -> return fetchModels(checkNotNull(current.profile) { "Select a provider first" })
            Action.Refresh -> return refresh()
            is Action.Open -> return openFile(action.path)
            is Action.Edit -> {
                mutable.update { s -> s.copy(tabs = s.tabs.map {
                    if (it.path == action.path) it.copy(text = action.text, dirty = true) else it
                }) }
                return
            }
            is Action.Close -> {
                mutable.update { s ->
                    val tabs = s.tabs.filterNot { it.path == action.path }
                    s.copy(tabs = tabs, activePath = if (s.activePath == action.path) tabs.lastOrNull()?.path.orEmpty() else s.activePath)
                }
                return
            }
            is Action.Save -> {
                val tab = current.tabs.single { it.path == action.path }
                withContext(Dispatchers.IO) { workspace.write(tab.path, tab.text) }
                mutable.update { s -> s.copy(tabs = s.tabs.map { if (it == tab) it.copy(dirty = false) else it }) }
                refresh()
                return
            }
            is Action.Restore -> {
                ensureSaved()
                withContext(Dispatchers.IO) { workspace.restore(action.checkpoint) }
                refresh()
                return
            }
            Action.Checkpoint -> {
                ensureSaved()
                withContext(Dispatchers.IO) { workspace.checkpoint() }
                refresh()
                return
            }
            is Action.DeleteFile -> {
                ensureSaved()
                return operation("Delete file") {
                    val delete = workspace.tools().single { it.spec.name == "delete_file" }
                    invoke(delete, buildJsonObject { put("path", action.path) })
                }
            }
            is Action.Run -> {
                require(current.plugins.terminalEnabled) { "Enable the terminal in Plugins" }
                return operation("Running command") {
                    val (cwd, result) = workspace.command(action.command, current.cwd)
                    mutable.update { s -> s.copy(cwd = cwd, terminal = (s.terminal + ("$ " + action.command) + result).takeLast(100)) }
                }
            }
            is Action.Configure, is Action.Secret, is Action.Authorize, is Action.Discover -> {
                return operation("Updating plugins") {
                    withContext(Dispatchers.IO) { bridge.handle(action, workspace.root) }
                    persist()
                    withContext(Dispatchers.IO) { bridge.refresh(workspace.root) }
                }
            }
            is Action.Invoke -> {
                ensureSaved()
                return operation("Preparing " + action.name) {
                    val args = try { Json.parseToJsonElement(action.args.ifBlank { "{}" }).jsonObject }
                    catch (_: Exception) { error("Enter a JSON object for tool arguments") }
                    val available = withContext(Dispatchers.IO) { bridge.tools(workspace.root) }
                    val tool = available.singleOrNull { it.spec.name == action.name } ?: error("Tool unavailable")
                    invoke(tool, args)
                }
            }
            // Android document pickers and approval responses are handled by the host and dispatch().
            Action.ExportPlugins, Action.ImportPlugins, Action.ExportFile, Action.PickImage, Action.ImportFolder,
            is Action.Approve, Action.Dismiss, Action.Stop, is Action.Notice -> return
        }
        persist()
    }

    private fun operation(status: String, task: suspend () -> Unit) {
        check(request?.isActive != true) { "Wait for the current operation" }
        mutable.update { it.copy(busy = true, status = status, notice = "", toolResult = "") }
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                task()
            } catch (e: CancellationException) {
                notice("Cancelled. Completed edits remain in Changes.")
                throw e
            } catch (e: Exception) {
                notice(safeError(e))
            } finally {
                pending?.cancel()
                pending = null
                withContext(NonCancellable) {
                    try { refresh() } catch (_: Exception) {
                        if (current.notice.isBlank()) notice("Could not refresh the workspace. Try Refresh.")
                    }
                    mutable.update { it.copy(busy = false, stream = "", approval = null, status = "") }
                }
                request = null
            }
        }
        request = job
        job.start()
    }

    private suspend fun invoke(tool: Tool, args: JsonObject) {
        if (!authorize(tool.spec, args)) return notice("Action denied")
        currentCoroutineContext().ensureActive()
        val result = withContext(Dispatchers.IO) { tool.run(args) }
        mutable.update { it.copy(toolResult = result.take(128_000), notice = "Completed " + tool.spec.name) }
    }

    private suspend fun authorize(spec: ToolSpec, args: JsonObject): Boolean {
        if (spec.risk == Risk.READ) return true
        if (current.permission == Permission.READ_ONLY) return false
        if (current.permission == Permission.WORKSPACE && spec.risk == Risk.WRITE &&
            spec.name in setOf("write_file", "apply_patch", "apply_codex_patch")) return true
        val answer = CompletableDeferred<Boolean>()
        pending = answer
        mutable.update { it.copy(approval = Approval(spec.name, spec.risk, args.toString()), status = "Waiting for approval") }
        return try {
            withTimeoutOrNull(300_000) { answer.await() } == true
        } finally {
            pending = null
            mutable.update { it.copy(approval = null, status = "Resuming") }
        }
    }

    private fun sameProvider(a: ProviderProfile?, b: ProviderProfile?): Boolean =
        a?.name == b?.name && a?.baseUrl == b?.baseUrl && a?.protocol == b?.protocol

    private fun profiles(snapshot: StoredAppSnapshot) {
        hidden = snapshot.hiddenPresetNames
        val list = (ProviderProfile.presets + snapshot.profiles).filterNot { it.name in hidden }
            .associateBy { it.name }.values.toList()
        val profile = list.find { it.name == snapshot.activeProfileName }
        if (!sameProvider(current.profile, profile)) {
            discovery?.cancel()
            mutable.update { it.copy(models = emptyList(), catalog = emptyList(), workerModels = emptyList(), fetching = false) }
        }
        mutable.update { it.copy(profiles = list, profile = profile) }
    }

    private suspend fun credentials(profile: ProviderProfile): ProviderSecret? = withContext(Dispatchers.IO) {
        val secret = storage.credentials(profile.name, profile.baseUrl)
        check(profile.auth == Auth.NONE || !secret?.apiKey.isNullOrBlank() || !secret?.headers.isNullOrEmpty()) {
            "Enter the API key or headers in provider settings"
        }
        secret
    }

    private fun fetchModels(profile: ProviderProfile, automatic: Boolean = false) {
        if (automatic && profile.baseUrl.isBlank()) return
        discovery?.cancel()
        mutable.update { it.copy(fetching = true) }
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val secret = credentials(profile)
                val catalog = ProviderEngine(profile, secret?.apiKey.orEmpty(), secret?.headers.orEmpty()).catalog()
                ensureActive()
                mutable.update { s ->
                    val active = s.profile
                    if (active == null || !sameProvider(active, profile)) s else s.copy(
                        models = catalog.map { it.id }, catalog = catalog,
                        profile = active.selectModel(active.model, catalog),
                        notice = if (automatic) s.notice else "Loaded " + catalog.size + " model IDs"
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!automatic) notice(safeError(e))
            } finally {
                if (discovery === coroutineContext[Job]) mutable.update { it.copy(fetching = false) }
            }
        }
        discovery = job
        job.start()
    }

    private fun submit(text: String, retry: Boolean = false) {
        val state = current
        val profile = checkNotNull(state.profile) { "Choose a provider first" }
        profile.validate()
        if (profile.tools) ensureSaved()
        val history = state.messages
        val last = history.indexOfLast { it.role == "user" }
        if (retry) check(last >= 0) { "No request to retry" }
        val prompt = if (retry) history[last].text else text.trim()
        require(prompt.isNotEmpty()) { "Enter a prompt" }
        require(prompt.length <= 90_000) { "Prompt exceeds the session limit" }
        val image = if (retry) history[last].image else attachment
        require(image == null || profile.images) { "Enable image input for a compatible model" }
        val previous = compactHistory(if (retry) history.take(last) else history, 62).map { it.copy(image = null) }
        val id = state.threadId.ifEmpty { UUID.randomUUID().toString() }
        val existing = state.threads.firstOrNull { it.id == id }
        val item = ThreadItem(id, state.project, existing?.title?.takeUnless { it == "New thread" || it == "New chat" } ?: prompt.take(72), System.currentTimeMillis(), existing?.pinned ?: false)
        val messages = previous + Message("user", prompt, image = image)
        attachment = null
        mutable.update { s -> s.copy(
            threads = (listOf(item) + s.threads.filterNot { it.id == id }).take(64),
            messages = messages, threadId = id, stream = "", imageAttached = false,
            inputTokens = 0, tokens = 0, agents = emptyList(), plan = emptyList(), activity = emptyList()
        ) }
        operation("Contacting " + profile.name) {
            persist()
            val secret = credentials(profile)
            fun engine(p: ProviderProfile) = ProviderEngine(p, secret?.apiKey.orEmpty(), secret?.headers.orEmpty())
            val model = engine(profile)
            val plugins = state.plugins
            val local = workspace.tools().filter {
                when (it.spec.risk) {
                    Risk.EXECUTE -> plugins.terminalEnabled
                    Risk.READ -> plugins.filesystemEnabled
                    else -> plugins.editorEnabled && plugins.filesystemEnabled
                }
            }
            val available = mutableListOf<Tool>()
            if (profile.tools) {
                available += local
                available += planningTool { plan -> mutable.update { it.copy(plan = plan.lines()) } }
                if (!state.planOnly && state.permission != Permission.READ_ONLY) {
                    available += bridge.tools(workspace.root)
                    if (state.workerModels.isNotEmpty()) {
                        val workers = state.workerModels.associateWith { modelId -> engine(profile.selectModel(modelId, state.catalog)) }
                        val progress = linkedMapOf<String, String>()
                        available += delegateTool(workers, local) { worker ->
                            progress[worker.id] = worker.model + " · " + worker.status + " · " + worker.task.take(96)
                            mutable.update { it.copy(agents = progress.values.toList()) }
                        }
                    }
                }
            }
            val context = ((profile.context - profile.maxOutput).toLong() * 3).coerceIn(1L, 180_000L).toInt()
            val policy = AgentPolicy(maxContextChars = context, planOnly = state.planOnly,
                toolsEnabled = profile.tools, authorize = ::authorize)
            val result = AgentRuntime(model, available, policy, ::event).run(prompt, previous, image)
            mutable.update { s -> s.copy(messages = compactHistory(result.messages), stream = "",
                tokens = result.inputTokens + result.outputTokens, inputTokens = result.inputTokens) }
            persist()
        }
    }

    private suspend fun event(event: AgentEvent) {
        mutable.update { s -> when (event) {
            is AgentEvent.Text -> s.copy(stream = s.stream + event.delta, status = "Responding")
            is AgentEvent.ToolStarted -> s.copy(status = "Running " + event.name,
                activity = (s.activity + ("Running " + event.name)).takeLast(80))
            is AgentEvent.ToolFinished -> {
                val label = (if (event.executed) "Completed " else "Failed or denied · ") + event.name
                s.copy(status = label, activity = (s.activity + label).takeLast(80))
            }
            is AgentEvent.Completed -> s.copy(status = "Completed")
        } }
    }
    private suspend fun switchProject(name: String, threadId: String, imported: Boolean = false) {
        ensureSaved()
        val clean = name.trim().ifBlank { "Local" }
        require(clean.none { it == '/' || it == '\\' || it.isISOControl() }) { "Invalid project name" }
        val root = ProjectWorkspacePaths.root(getApplication<Application>().filesDir, clean)
        val next = withContext(Dispatchers.IO) { Workspace(root) }
        project = next
        mutable.update { it.copy(project = clean, projects = (it.projects + clean).distinct().takeLast(100), files = emptyList(), tabs = emptyList(), activePath = "", cwd = ".", diff = "", checkpoints = emptyList(), threadId = "", messages = emptyList()) }
        openSession(threadId)
        withContext(Dispatchers.IO) { bridge.refresh(root) }
        if (imported) {
            withContext(Dispatchers.IO) { next.checkpoint() }
            notice("Imported project into app-private storage")
        }
        refresh()
        persist()
    }

    private suspend fun openSession(id: String) {
        attachment = null
        if (id.isBlank()) {
            mutable.update { it.copy(threadId = "", messages = emptyList(), imageAttached = false, activity = emptyList(), agents = emptyList(), plan = emptyList(), inputTokens = 0, tokens = 0) }
            return
        }
        val key = id.ifBlank { UUID.randomUUID().toString() }
        val stored = sessions[key]
        val item = current.threads.firstOrNull { it.id == key } ?: ThreadItem(key, current.project, "New thread", System.currentTimeMillis(), false)
        if (stored == null) sessions[key] = StoredThread(key, current.project, item.title, item.updated, emptyList(), item.pinned)
        mutable.update { it.copy(threadId = key, messages = stored?.messages.orEmpty(), imageAttached = false, activity = emptyList(), agents = emptyList(), plan = emptyList(), inputTokens = stored?.inputTokens ?: 0, tokens = (stored?.inputTokens ?: 0) + (stored?.outputTokens ?: 0), threads = if (it.threads.any { t -> t.id == key }) it.threads else listOf(item) + it.threads) }
    }

    private suspend fun openFile(path: String) {
        val file = workspace.resolve(path)
        require(!file.isDirectory) { "Open a file" }
        val existing = current.tabs.firstOrNull { it.path == path }
        val text = existing?.text ?: if (file.exists()) withContext(Dispatchers.IO) { workspace.read(path) } else ""
        mutable.update { s -> s.copy(tabs = if (existing == null) s.tabs + EditorTab(path, text) else s.tabs, activePath = path) }
    }

    private suspend fun refresh() {
        val ws = project ?: return
        val files = withContext(Dispatchers.IO) { ws.files() }
        val changes = withContext(Dispatchers.IO) { ws.changes() }
        val snapshots = changes.map { path ->
            val before = withContext(Dispatchers.IO) { ws.original(path).orEmpty() }
            val after = withContext(Dispatchers.IO) { runCatching { ws.read(path) }.getOrDefault("") }
            Triple(path, before, after)
        }
        val diff = buildString {
            snapshots.forEach { (path, before, after) ->
                append("--- a/").append(path).append('\n')
                append("+++ b/").append(path).append('\n')
                append("@@").append('\n')
                before.lineSequence().forEach { append('-').appendLine(it) }
                after.lineSequence().forEach { append('+').appendLine(it) }
            }
        }.take(200_000)
        mutable.update { it.copy(files = files, diff = diff, checkpoints = changes) }
        withContext(Dispatchers.IO) { bridge.status(ws.root) }
    }

    private fun ensureSaved() {
        require(current.tabs.none { it.dirty }) { "Save or close edited files before running an agent" }
    }

    private suspend fun persist() {
        val s = current
        val item = s.threads.firstOrNull { it.id == s.threadId }
        val updated = item?.copy(title = item.title, project = s.project, updated = System.currentTimeMillis(), pinned = item.pinned)
        if (updated != null) {
            mutable.update { state -> state.copy(threads = state.threads.map { if (it.id == updated.id) updated else it }) }
            sessions[updated.id] = StoredThread(updated.id, updated.project, updated.title, updated.updated, compactHistory(s.messages), updated.pinned, s.inputTokens, s.tokens - s.inputTokens)
        }
        s.threads.forEach { thread -> sessions[thread.id]?.let { sessions[thread.id] = it.copy(pinned = thread.pinned) } }
        val snapshot = StoredAppSnapshot(
            theme = s.theme.name, permission = s.permission.name, projects = s.projects,
            project = s.project, threads = sessions.values.sortedByDescending { it.updated }.take(64),
            activeThreadId = s.threadId, profiles = s.profiles.filterNot { it.name in hidden },
            hiddenPresetNames = hidden, activeProfileName = s.profile?.name.orEmpty(), plugins = s.plugins,
            planOnly = s.planOnly, workerModels = s.workerModels
        )
        withContext(Dispatchers.IO) { storage.saveSnapshot(snapshot) }
    }

    private fun notice(message: String) { mutable.update { it.copy(notice = message) } }

    private fun safeError(error: Throwable): String = when (error) {
        is CancellationException -> "Cancelled"
        else -> (error.message?.takeIf { it.isNotBlank() } ?: "Operation failed").take(280)
    }

}
