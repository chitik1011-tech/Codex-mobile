package dev.codex.mobile

import android.app.Application
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.codex.core.Message
import dev.codex.mobile.ui.Action
import dev.codex.mobile.ui.CodexApp
import dev.codex.mobile.ui.EditorTab
import dev.codex.mobile.ui.Permission
import dev.codex.mobile.ui.Theme
import dev.codex.mobile.ui.ThreadItem
import dev.codex.mobile.ui.UiState
import dev.codex.providers.ProviderProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

/** Application entry point for the independent Android client. */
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
 * Owns screen state until the storage and execution services are wired.
 *
 * Unsupported operations report that no work was performed. In particular, provider
 * credentials are never retained in this in-memory state or sent over the network.
 */
class CodexViewModel : ViewModel() {
    private val mutableState = MutableStateFlow(
        UiState(
            profiles = ProviderProfile.presets,
            notice = "Independent client shell ready. Provider, project storage, and agent execution are not connected yet."
        )
    )
    val state = mutableState.asStateFlow()

    fun dispatch(action: Action) {
        when (action) {
            is Action.Appearance -> mutableState.update { it.copy(theme = action.theme) }
            is Action.Access -> mutableState.update { it.copy(permission = action.permission) }
            is Action.Project -> selectProject(action.name)
            is Action.Thread -> selectThread(action.id)
            is Action.Send -> unavailable("No provider request was sent. Secure credential storage and the agent runtime are not connected.")
            Action.Stop -> unavailable("No agent run is active.")
            Action.Retry -> unavailable("There is no saved provider request to retry.")
            is Action.Approve -> mutableState.update { it.copy(approval = null, notice = "No tool action was awaiting approval.") }
            Action.PickImage -> unavailable("Image attachment is not connected.")
            Action.RemoveImage -> mutableState.update { it.copy(imageAttached = false) }
            is Action.SaveProfile -> saveProfile(action.profile)
            is Action.Select -> mutableState.update { state ->
                state.copy(profile = action.profile, notice = "Provider selection is in memory only. Credentials are not stored and requests remain disabled.")
            }
            is Action.DeleteProfile -> mutableState.update { state ->
                val remaining = state.profiles.filterNot { it.name == action.name }
                state.copy(
                    profiles = remaining,
                    profile = state.profile?.takeUnless { it.name == action.name },
                    notice = "Removed this provider from the current session."
                )
            }
            Action.LoadModels -> unavailable("Model discovery is not connected; no network request was made.")
            Action.ImportFolder -> unavailable("Folder access through Android's Storage Access Framework is not connected.")
            Action.ExportFile -> unavailable("File export is not connected; no file was written.")
            Action.Refresh -> unavailable("Project files and diffs are not connected.")
            is Action.Open -> unavailable("Project file access is not connected.")
            is Action.Edit -> unavailable("No project file was edited.")
            is Action.Save -> unavailable("No project file was written.")
            is Action.Close -> mutableState.update { state ->
                state.copy(tabs = state.tabs.filterNot { it.path == action.path }, activePath = if (state.activePath == action.path) "" else state.activePath)
            }
            is Action.Restore -> unavailable("Checkpoint storage is not connected.")
            is Action.Run -> unavailable("No command was executed. The Android terminal integration is not connected.")
            is Action.Configure -> mutableState.update {
                it.copy(plugins = action.config, notice = "Plugin settings apply to this session only; plugin execution is not connected.")
            }
            is Action.Secret -> unavailable("Credential storage is not connected. The secret was discarded.")
            is Action.Authorize -> unavailable("GitHub device authorization is not connected.")
            is Action.Discover -> unavailable("MCP discovery is not connected.")
            is Action.Invoke -> unavailable("Tool invocation is not connected; no tool ran.")
            Action.ImportPlugins -> unavailable("Plugin configuration import is not connected.")
            Action.ExportPlugins -> unavailable("Plugin configuration export is not connected.")
            Action.Dismiss -> mutableState.update { it.copy(notice = "") }
        }
    }

    private fun selectProject(name: String) {
        val projectName = name.trim()
        if (projectName.isEmpty()) {
            unavailable("Choose a project name.")
            return
        }
        mutableState.update { state ->
            state.copy(
                project = projectName,
                projects = (state.projects + projectName).distinct(),
                notice = "Selected '$projectName' for this session. No device folder was opened or created."
            )
        }
    }

    private fun selectThread(id: String) {
        mutableState.update { state ->
            val threadId = id.ifBlank { UUID.randomUUID().toString() }
            val existing = state.threads.firstOrNull { it.id == threadId }
            val thread = existing ?: ThreadItem(threadId, state.project, "New chat", System.currentTimeMillis())
            state.copy(
                threadId = threadId,
                threads = if (existing == null) listOf(thread) + state.threads else state.threads,
                messages = emptyList(),
                stream = "",
                notice = "Threads are held in memory only and are not saved yet."
            )
        }
    }

    private fun saveProfile(profile: ProviderProfile) {
        mutableState.update { state ->
            val safeProfile = profile.copy(name = profile.name.trim())
            val updated = state.profiles.filterNot { it.name == safeProfile.name } + safeProfile
            state.copy(
                profiles = updated,
                profile = safeProfile,
                models = emptyList(),
                notice = "Provider profile kept for this session only. Credentials were discarded; requests remain disabled."
            )
        }
    }

    private fun unavailable(message: String) {
        mutableState.update { it.copy(notice = message) }
    }
}
