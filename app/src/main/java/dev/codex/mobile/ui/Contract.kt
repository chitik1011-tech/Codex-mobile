package dev.codex.mobile.ui

import dev.codex.core.Message
import dev.codex.core.Risk
import dev.codex.core.ToolSpec
import dev.codex.integrations.PluginConfig
import dev.codex.providers.ProviderProfile

enum class Theme { SYSTEM, LIGHT, DARK }
enum class Permission { READ_ONLY, CONFIRM, WORKSPACE }
data class ThreadItem(val id: String, val project: String, val title: String, val updated: Long)
data class Approval(val name: String, val risk: Risk, val args: String)
data class EditorTab(val path: String, val text: String, val dirty: Boolean = false)
data class UiState(
    val theme: Theme = Theme.SYSTEM,
    val permission: Permission = Permission.CONFIRM,
    val projects: List<String> = emptyList(), val project: String = "",
    val threads: List<ThreadItem> = emptyList(), val threadId: String = "",
    val messages: List<Message> = emptyList(), val stream: String = "",
    val busy: Boolean = false, val status: String = "", val queued: Int = 0,
    val tokens: Int = 0, val agents: List<String> = emptyList(), val plan: List<String> = emptyList(),
    val approval: Approval? = null, val imageAttached: Boolean = false,
    val profiles: List<ProviderProfile> = emptyList(), val profile: ProviderProfile? = null,
    val models: List<String> = emptyList(),
    val files: List<String> = emptyList(), val tabs: List<EditorTab> = emptyList(),
    val activePath: String = "", val diff: String = "", val checkpoints: List<String> = emptyList(),
    val cwd: String = ".", val terminal: List<String> = emptyList(),
    val plugins: PluginConfig = PluginConfig(), val tools: List<ToolSpec> = emptyList(),
    val toolResult: String = "", val discovered: Map<String,List<String>> = emptyMap(),
    val githubConnected: Boolean = false, val deviceCode: String = "", val deviceUrl: String = "",
    val notice: String = ""
)

typealias Dispatch = (Action) -> Unit
sealed interface Action {
    data class Appearance(val theme: Theme) : Action
    data class Access(val permission: Permission) : Action
    data class Project(val name: String) : Action // Open or create.
    data class Thread(val id: String) : Action // Empty ID starts a thread.
    data class Send(val text: String) : Action
    data object Stop : Action
    data object Retry : Action
    data class Approve(val allow: Boolean) : Action
    data object PickImage : Action
    data object RemoveImage : Action
    data class SaveProfile(val profile: ProviderProfile, val key: String, val headers: String) : Action // JSON. Blank retains existing secrets only at unchanged URL.
    data class Select(val profile: ProviderProfile) : Action // Includes model/effort changes.
    data class DeleteProfile(val name: String) : Action
    data class ClearProviderKey(val name: String) : Action
    data object LoadModels : Action // Test active connection.
    data object ImportFolder : Action
    data object ExportFile : Action // Active tab.
    data object Refresh : Action // Workspace and changes.
    data class Open(val path: String) : Action // Includes creating a new buffer.
    data class Edit(val path: String, val text: String) : Action
    data class Save(val path: String) : Action
    data class Close(val path: String) : Action
    data class Restore(val checkpoint: String) : Action
    data class Run(val command: String) : Action
    data class Configure(val config: PluginConfig) : Action
    data class Secret(val id: String, val token: String) : Action // github, search, mcp:<id>. Blank removes.
    data class Authorize(val clientId: String) : Action
    data class Discover(val id: String) : Action
    data class Invoke(val name: String, val args: String) : Action // JSON.
    data object ImportPlugins : Action
    data object ExportPlugins : Action
    data object Dismiss : Action
}
