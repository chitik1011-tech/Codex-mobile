package dev.codex.mobile

import android.app.Application
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.codex.core.AgentEvent
import dev.codex.core.AgentPolicy
import dev.codex.core.AgentRuntime
import dev.codex.core.Message
import dev.codex.core.Risk
import dev.codex.mobile.ui.Action
import dev.codex.mobile.ui.CodexApp
import dev.codex.mobile.ui.Permission
import dev.codex.mobile.ui.Theme
import dev.codex.mobile.ui.ThreadItem
import dev.codex.mobile.ui.UiState
import dev.codex.providers.Auth
import dev.codex.providers.ProviderEngine
import dev.codex.providers.ProviderProfile
import dev.codex.workspace.Workspace
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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

/**
 * Runs plain-text model requests and stores session metadata locally. Tool execution, project
 * folder access, and multi-step agent orchestration remain separate unconnected capabilities.
 */
class CodexViewModel(application: Application) : AndroidViewModel(application) {
    private val storage = AppStorage(application)
    private val mutableState = MutableStateFlow(
        UiState(
            profiles = ProviderProfile.presets,
            notice = "Independent client. Projects use app-private storage. SAF folder import, GitHub, and MCP are not connected."
        )
    )
    val state = mutableState.asStateFlow()

    private val ready = CompletableDeferred<Unit>()
    private val actionMutex = Mutex()
    private var threadMessages: MutableMap<String, List<Message>> = mutableMapOf()
    private var hiddenPresetNames: List<String> = emptyList()
    private var requestJob: Job? = null
    private var activeWorkspace: Workspace? = null
    private var pendingApproval: CompletableDeferred<Boolean>? = null

    init {
        viewModelScope.launch {
            try {
                val snapshot = storage.loadSnapshot()
                applySnapshot(snapshot)
                snapshot.project.takeIf { it.isNotBlank() }?.let { projectName ->
                    try {
                        val workspace = Workspace(ProjectWorkspacePaths.root(getApplication<Application>().filesDir, projectName))
                        activeWorkspace = workspace
                        mutableState.update { it.copy(files = workspace.files(), cwd = ".") }
                    } catch (_: Exception) {
                        mutableState.update { it.copy(notice = "Saved project could not be reopened. Select the project again to retry.") }
                    }
                }
            } catch (_: Exception) {
                mutableState.update { it.copy(notice = "Could not load saved settings. Existing data was left untouched.") }
            } finally {
                ready.complete(Unit)
            }
        }
    }

    fun dispatch(action: Action) {
        viewModelScope.launch {
            ready.await()
            actionMutex.withLock { handle(action) }
        }
    }

    private suspend fun handle(action: Action) {
        when (action) {
            is Action.Appearance -> { mutableState.update { it.copy(theme = action.theme) }; persist() }
            is Action.Access -> { mutableState.update { it.copy(permission = action.permission) }; persist() }
            is Action.Project -> selectProject(action.name)
            is Action.Thread -> selectThread(action.id)
            is Action.Send -> sendMessage(action.text)
            Action.Stop -> {
                requestJob?.cancel()
                mutableState.update { it.copy(busy = false, status = "Cancelled", notice = "The provider request was cancelled.") }
            }
            Action.Retry -> retryLast()
            is Action.Approve -> { pendingApproval?.takeIf { !it.isCompleted }?.complete(action.allow); pendingApproval = null; mutableState.update { it.copy(approval = null, notice = if (action.allow) "Approved once." else "Denied.") } }
            Action.PickImage -> unavailable("Image input is not connected.")
            Action.RemoveImage -> mutableState.update { it.copy(imageAttached = false) }
            is Action.SaveProfile -> saveProfile(action.profile, action.key, action.headers)
            is Action.ClearProviderKey -> clearProviderKey(action.name)
            is Action.Select -> selectProfile(action.profile)
            is Action.DeleteProfile -> deleteProfile(action.name)
            Action.LoadModels -> fetchModels()
            Action.ImportFolder -> unavailable("Folder access through Android's Storage Access Framework is not connected.")
            Action.ExportFile -> unavailable("File export is not connected; no file was written.")
            Action.Refresh -> refreshWorkspace()
            is Action.Open -> openFile(action.path)
            is Action.Edit -> editFile(action.path, action.text)
            is Action.Save -> saveFile(action.path)
            is Action.Close -> mutableState.update { current ->
                current.copy(
                    tabs = current.tabs.filterNot { it.path == action.path },
                    activePath = if (current.activePath == action.path) "" else current.activePath
                )
            }
            is Action.Restore -> unavailable("Checkpoint storage is not connected.")
            is Action.Run -> runCommand(action.command)
            is Action.Configure -> {
                mutableState.update { it.copy(plugins = action.config, notice = "Plugin settings apply to this device; plugin execution is not connected.") }
                persist()
            }
            is Action.Secret -> unavailable("This plugin credential is not connected to an encrypted plugin store; the submitted value was discarded.")
            is Action.Authorize -> unavailable("GitHub device authorization is not connected.")
            is Action.Discover -> unavailable("MCP discovery is not connected.")
            is Action.Invoke -> unavailable("Tool invocation is not connected; no tool ran.")
            Action.ImportPlugins -> unavailable("Plugin configuration import is not connected.")
            Action.ExportPlugins -> unavailable("Plugin configuration export is not connected.")
            Action.Dismiss -> mutableState.update { it.copy(notice = "") }
        }
    }

    private suspend fun saveProfile(profile: ProviderProfile, key: String, headers: String) {
        try {
            profile.validate()
            applySnapshot(storage.saveProfile(profile, key, headers))
            mutableState.update { it.copy(notice = "Provider profile saved. Credentials are encrypted with Android Keystore.") }
        } catch (e: Exception) {
            mutableState.update { it.copy(notice = safeMessage(e, "Could not save this provider profile.")) }
        }
    }

    private suspend fun clearProviderKey(profileName: String) {
        try {
            storage.clearProviderKey(profileName)
            mutableState.update { it.copy(notice = "Removed the saved API key for '" + profileName + "'. Custom headers were kept.") }
        } catch (e: Exception) {
            mutableState.update { it.copy(notice = safeMessage(e, "Could not remove the saved API key.")) }
        }
    }

    private suspend fun selectProfile(profile: ProviderProfile) {
        try {
            applySnapshot(storage.selectProfile(profile))
            mutableState.update { it.copy(notice = "Selected provider '" + profile.name + "'.") }
        } catch (e: Exception) {
            mutableState.update { it.copy(notice = safeMessage(e, "Could not select this provider.")) }
        }
    }

    private suspend fun deleteProfile(name: String) {
        try {
            applySnapshot(storage.deleteProfile(name))
            mutableState.update { it.copy(notice = "Deleted provider profile and its encrypted credentials.") }
        } catch (e: Exception) {
            mutableState.update { it.copy(notice = safeMessage(e, "Could not delete this provider.")) }
        }
    }

    private suspend fun fetchModels() {
        val profile = mutableState.value.profile
        if (profile == null) { unavailable("Select a provider first."); return }
        try {
            val secret = credentialsFor(profile)
            val models = ProviderEngine(profile, secret?.apiKey.orEmpty(), secret?.headers.orEmpty()).models()
            mutableState.update { it.copy(models = models, notice = "Loaded " + models.size + " model IDs from " + profile.name + ".") }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            mutableState.update { it.copy(notice = safeMessage(e, "Could not fetch models. Check the URL, credentials, and network.")) }
        }
    }

    private suspend fun sendMessage(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val current = mutableState.value
        if (current.busy) { unavailable("A provider request is already running. Wait for it to finish or cancel it."); return }
        val profile = current.profile
        if (profile == null) { unavailable("Choose and save a provider before sending a request."); return }
        if (profile.model.isBlank()) { unavailable("Enter a model ID in provider settings before sending."); return }

        val threadId = current.threadId.ifBlank { java.util.UUID.randomUUID().toString() }
        val messages = (threadMessages[threadId] ?: current.messages).takeLast(31) + Message("user", clean)
        threadMessages[threadId] = messages
        val now = System.currentTimeMillis()
        val oldTitle = current.threads.firstOrNull { it.id == threadId }?.title ?: "New chat"
        val title = if (oldTitle == "New chat") clean.take(72) else oldTitle
        val thread = ThreadItem(threadId, current.project, title, now)
        mutableState.update { state ->
            state.copy(
                threadId = threadId,
                threads = (listOf(thread) + state.threads.filterNot { it.id == threadId }).take(20),
                messages = messages,
                stream = "",
                busy = true,
                status = "Connecting to " + profile.name,
                notice = ""
            )
        }
        persist()
        requestJob = viewModelScope.launch { performRequest(threadId, profile, messages) }
    }

    private suspend fun retryLast() {
        val current = mutableState.value
        if (current.busy) { unavailable("A provider request is already running."); return }
        val profile = current.profile
        if (profile == null) { unavailable("Choose a provider before retrying."); return }
        val messages = threadMessages[current.threadId] ?: current.messages
        val lastUserIndex = messages.indexOfLast { it.role == "user" }
        if (lastUserIndex < 0) { unavailable("This thread has no user message to retry."); return }
        val retryHistory = messages.take(lastUserIndex + 1)
        threadMessages[current.threadId] = retryHistory
        mutableState.update { it.copy(messages = retryHistory, stream = "", busy = true, status = "Retrying", notice = "") }
        persist()
        requestJob = viewModelScope.launch { performRequest(current.threadId, profile, retryHistory) }
    }

    private suspend fun performRequest(threadId: String, profile: ProviderProfile, messages: List<Message>) {
        try {
            val workspace = activeWorkspace ?: error("Select a project before using the coding agent.")
            val secret = credentialsFor(profile)
            val model = ProviderEngine(profile, secret?.apiKey.orEmpty(), secret?.headers.orEmpty())
            val history = messages.dropLast(1)
            val prompt = messages.lastOrNull()?.takeIf { it.role == "user" }?.text ?: error("Missing user prompt.")
            val result = AgentRuntime(
                model = model,
                tools = workspace.tools(),
                policy = AgentPolicy(authorize = { spec, args -> authorizeTool(threadId, spec, args.toString()) }),
                onEvent = { event ->
                    when (event) {
                        is AgentEvent.Text -> mutableState.update { s -> if (s.threadId == threadId) s.copy(stream = s.stream + event.delta, status = "Receiving response") else s }
                        is AgentEvent.ToolStarted -> mutableState.update { s -> if (s.threadId == threadId) s.copy(status = "Running " + event.name) else s }
                        is AgentEvent.ToolFinished -> mutableState.update { s -> if (s.threadId == threadId) s.copy(status = "Finished " + event.name) else s }
                        is AgentEvent.Completed -> mutableState.update { s -> if (s.threadId == threadId) s.copy(status = "Completed") else s }
                    }
                }
            ).run(prompt, history)
            val updatedMessages = result.messages.takeLast(64)
            threadMessages[threadId] = updatedMessages
            updateThreadMessages(threadId, updatedMessages, 0)
            mutableState.update { s -> if (s.threadId == threadId) s.copy(files = workspace.files()) else s }
            persist()
        } catch (e: CancellationException) {
            pendingApproval?.cancel()
            pendingApproval = null
            mutableState.update { s -> if (s.threadId == threadId) s.copy(approval = null, status = "Cancelled", notice = "Agent task cancelled.") else s }
            throw e
        } catch (e: Exception) {
            mutableState.update { s -> if (s.threadId == threadId) s.copy(approval = null, notice = safeMessage(e, "Agent task failed.")) else s }
        } finally {
            pendingApproval = null
            mutableState.update { s -> if (s.threadId == threadId) s.copy(busy = false, approval = null, stream = "", status = if (s.status == "Cancelled") "Cancelled" else "") else s.copy(busy = false) }
            requestJob = null
        }
    }

    private suspend fun authorizeTool(threadId: String, spec: dev.codex.core.ToolSpec, arguments: String): Boolean {
        if (spec.risk == Risk.READ) return true
        if (mutableState.value.permission == Permission.READ_ONLY) return false
        val answer = CompletableDeferred<Boolean>()
        pendingApproval = answer
        mutableState.update { s ->
            if (s.threadId == threadId) s.copy(
                approval = dev.codex.mobile.ui.Approval(spec.name, spec.risk, arguments),
                status = "Waiting for approval"
            ) else s
        }
        return try {
            withTimeout(5 * 60 * 1000L) { answer.await() }
        } finally {
            if (pendingApproval === answer) pendingApproval = null
            mutableState.update { s -> if (s.threadId == threadId) s.copy(approval = null) else s }
        }
    }

    private suspend fun credentialsFor(profile: ProviderProfile): ProviderSecret? {
        val secret = storage.credentials(profile.name, profile.baseUrl)
        if (profile.auth != Auth.NONE && secret?.apiKey.isNullOrBlank() && secret?.headers.isNullOrEmpty()) {
            throw IllegalStateException("No credentials are saved for '" + profile.name + "'. Enter an API key or custom header.")
        }
        return secret
    }

    private suspend fun updateThreadMessages(threadId: String, messages: List<Message>, tokens: Int) {
        mutableState.update { current ->
            if (current.threadId == threadId) current.copy(messages = messages, tokens = tokens)
            else current.copy(tokens = tokens)
        }
    }

    private suspend fun selectProject(name: String) {
        val projectName = name.trim()
        if (projectName.isEmpty()) { unavailable("Choose a project name."); return }
        try {
            val root = ProjectWorkspacePaths.root(getApplication<Application>().filesDir, projectName)
            val workspace = Workspace(root)
            activeWorkspace = workspace
            mutableState.update { current ->
                current.copy(
                    project = projectName,
                    projects = (current.projects + projectName).distinct(),
                    files = workspace.files(),
                    tabs = emptyList(),
                    activePath = "",
                    cwd = ".",
                    notice = "Opened app-private project storage. SAF folder import, GitHub, and MCP are not connected."
                )
            }
            persist()
        } catch (e: Exception) { unavailable(safeMessage(e, "Could not open project workspace.")) }
    }

    private suspend fun refreshWorkspace() {
        val workspace = activeWorkspace ?: run { unavailable("Select a project first."); return }
        try {
            val files = workspace.files()
            mutableState.update { it.copy(files = files, notice = "Refreshed " + files.size + " local project files. SAF import is not connected.") }
        } catch (e: Exception) { unavailable(safeMessage(e, "Could not refresh project files.")) }
    }

    private suspend fun openFile(path: String) {
        val workspace = activeWorkspace ?: run { unavailable("Select a project before opening files."); return }
        try {
            val file = workspace.resolve(path)
            require(!file.isDirectory) { "Choose a file, not a directory." }
            val existing = mutableState.value.tabs.firstOrNull { it.path == path }
            val text = existing?.text ?: if (file.exists()) workspace.read(path) else ""
            mutableState.update { s ->
                val tabs = if (existing != null) s.tabs else s.tabs + dev.codex.mobile.ui.EditorTab(path, text)
                s.copy(tabs = tabs, activePath = path, notice = if (file.exists()) "" else "New file buffer. Save writes inside this app-private workspace.")
            }
        } catch (e: Exception) { unavailable(safeMessage(e, "Could not open project file.")) }
    }

    private fun editFile(path: String, text: String) {
        if (activeWorkspace == null) { unavailable("Select a project before editing."); return }
        mutableState.update { s -> s.copy(tabs = s.tabs.map { if (it.path == path) it.copy(text = text, dirty = true) else it }) }
    }

    private suspend fun saveFile(path: String) {
        val workspace = activeWorkspace ?: run { unavailable("Select a project before saving."); return }
        val tab = mutableState.value.tabs.firstOrNull { it.path == path } ?: run { unavailable("Open the file before saving."); return }
        try {
            workspace.write(path, tab.text)
            val files = workspace.files()
            mutableState.update { s -> s.copy(tabs = s.tabs.map { if (it.path == path) it.copy(dirty = false) else it }, files = files, notice = "Saved in app-private project storage.") }
        } catch (e: Exception) { unavailable(safeMessage(e, "Could not save project file.")) }
    }

    private suspend fun runCommand(command: String) {
        val workspace = activeWorkspace ?: run { unavailable("Select a project first."); return }
        try {
            val (cwd, output) = workspace.command(command, mutableState.value.cwd)
            mutableState.update { s -> s.copy(cwd = cwd, terminal = (s.terminal + ("$ " + command) + output).takeLast(100), notice = "Restricted system-command allowlist only; arbitrary shell, scripts, and Git are unavailable.") }
        } catch (e: Exception) { unavailable(safeMessage(e, "Command was not run.")) }
    }

    private suspend fun selectThread(id: String) {
        val current = mutableState.value
        val threadId = id.ifBlank { java.util.UUID.randomUUID().toString() }
        val existing = current.threads.firstOrNull { it.id == threadId }
        val thread = existing ?: ThreadItem(threadId, current.project, "New chat", System.currentTimeMillis())
        val messages = threadMessages[threadId].orEmpty()
        mutableState.update {
            it.copy(threadId = threadId,
                threads = if (existing == null) (listOf(thread) + it.threads).take(20) else it.threads,
                messages = messages, stream = "", tokens = 0, notice = "")
        }
        persist()
    }

    private suspend fun persist() {
        val current = mutableState.value
        val snapshot = StoredAppSnapshot(
            theme = current.theme.name,
            permission = current.permission.name,
            projects = current.projects,
            project = current.project,
            threads = current.threads.map { thread ->
                StoredThread(thread.id, thread.project, thread.title, thread.updated, threadMessages[thread.id].orEmpty())
            },
            activeThreadId = current.threadId,
            profiles = current.profiles,
            hiddenPresetNames = hiddenPresetNames,
            activeProfileName = current.profile?.name.orEmpty(),
            plugins = current.plugins
        )
        try {
            storage.saveSnapshot(snapshot)
        } catch (_: Exception) {
            mutableState.update { it.copy(notice = "Could not save local session metadata.") }
        }
    }

    private fun applySnapshot(snapshot: StoredAppSnapshot) {
        threadMessages = snapshot.threads.associate { it.id to it.messages }.toMutableMap()
        hiddenPresetNames = snapshot.hiddenPresetNames
        val profiles = (ProviderProfile.presets.filterNot { it.name in hiddenPresetNames } + snapshot.profiles.filterNot { it.name in hiddenPresetNames })
            .associateBy { it.name }.values.toList()
        val activeProfile = profiles.firstOrNull { it.name == snapshot.activeProfileName }
        val threads = snapshot.threads.map { ThreadItem(it.id, it.project, it.title, it.updated) }
        val activeThread = threads.firstOrNull { it.id == snapshot.activeThreadId }
        mutableState.update { current ->
            current.copy(
                theme = enumOrDefault(snapshot.theme, Theme.SYSTEM),
                permission = enumOrDefault(snapshot.permission, Permission.CONFIRM),
                projects = snapshot.projects,
                project = snapshot.project,
                threads = threads,
                threadId = activeThread?.id.orEmpty(),
                messages = activeThread?.let { threadMessages[it.id].orEmpty() }.orEmpty(),
                profiles = profiles,
                profile = activeProfile,
                plugins = snapshot.plugins,
                notice = if (activeProfile == null) "Saved sessions loaded. Select a provider to send a request." else "Saved sessions and provider profiles loaded."
            )
        }
    }

    private inline fun <reified T : Enum<T>> enumOrDefault(value: String, fallback: T): T =
        try { enumValueOf<T>(value) } catch (_: IllegalArgumentException) { fallback }

    private fun unavailable(message: String) {
        mutableState.update { it.copy(notice = message) }
    }

    private fun safeMessage(error: Throwable, fallback: String): String =
        (error.message?.takeIf { it.isNotBlank() } ?: fallback).take(240)
}
