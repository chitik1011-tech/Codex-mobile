package dev.codex.mobile

import dev.codex.core.Tool
import dev.codex.integrations.*
import dev.codex.mobile.ui.Action
import dev.codex.mobile.ui.UiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

internal class PluginBridge(
    private val storage: AppStorage,
    private val state: MutableStateFlow<UiState>,
    private val nativeDir: String = ""
) {
    private fun scope(config: PluginConfig, id: String): String {
        val endpoint = when (id) {
            "github" -> "https://api.github.com/"
            "search" -> config.searchUrl.also { require(it.isNotEmpty()) }
            else -> config.servers.single { "mcp:" + it.id == id || "headers:" + it.id == id }.url
        }
        val suffix = MessageDigest.getInstance("SHA-256").digest(endpoint.toByteArray())
            .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
        return id + ":" + suffix
    }

    private suspend fun manager(root: File, p: PluginConfig): PluginManager {
        val github = if (p.githubEnabled) storage.secret(scope(p, "github")) else ""
        val search = if (p.searchUrl.isBlank()) "" else storage.secret(scope(p, "search"))
        val tokens = p.servers.filter { it.enabled }.associate { it.id to storage.secret(scope(p, "mcp:" + it.id)) }
        val custom = p.servers.filter { it.enabled }.associate { it.id to storage.secret(scope(p, "headers:" + it.id)) }
        return PluginManager(root, p, github, tokens, search, custom, nativeDir)
    }

    suspend fun tools(root: File): List<Tool> = withContext(Dispatchers.IO) { manager(root, state.value.plugins).tools() }

    suspend fun status(root: File) {
        val old = state.value
        val git = PluginManager(root, old.plugins).status()
        state.update { if (it.project != old.project || it.plugins != old.plugins) it else
            it.copy(git = git, branch = git?.branch.orEmpty(), repo = git?.repo.orEmpty()) }
    }

    suspend fun refresh(root: File) = withContext(Dispatchers.IO) {
        val old = state.value
        val items = manager(root, old.plugins).tools().map { it.spec }
        val hasKey = old.plugins.githubEnabled && storage.secret(scope(old.plugins, "github")).isNotBlank()
        state.update { if (it.project != old.project || it.plugins != old.plugins) it else
            it.copy(tools = items, githubConnected = hasKey) }
        status(root)
    }

    suspend fun handle(action: Action, root: File) {
        val config = state.value.plugins
        when (action) {
            is Action.Configure -> {
                val next = action.config
                if (config.searchUrl.isNotEmpty() && next.searchUrl != config.searchUrl) storage.storeSecret(scope(config, "search"), "")
                config.servers.filter { old -> next.servers.none { it.id == old.id && it.url == old.url } }.forEach { old ->
                    storage.storeSecret(scope(config, "mcp:" + old.id), "")
                    storage.storeSecret(scope(config, "headers:" + old.id), "")
                }
                state.update { s -> s.copy(plugins = next, discovered = s.discovered.filterKeys { id ->
                    config.servers.singleOrNull { it.id == id }?.url == next.servers.singleOrNull { it.id == id }?.url
                }) }
            }
            is Action.Secret -> {
                if (action.id.startsWith("headers:")) parseMcpHeaders(action.token)
                else require(action.token.length <= 16384 && action.token.all { it.code in 33..126 }) { "Invalid token format" }
                storage.storeSecret(scope(config, action.id), action.token)
                state.update { it.copy(notice = if (action.token.isEmpty()) "Credential cleared" else "Credential encrypted with Android Keystore") }
            }
            is Action.Authorize -> {
                check(config.githubEnabled)
                try {
                    val token = GitHubDeviceFlow().authorize(action.clientId) { code, uri ->
                        state.update { it.copy(deviceCode = code, deviceUrl = uri) }
                    }
                    check(state.value.plugins.githubEnabled)
                    storage.storeSecret(scope(config, "github"), token)
                    state.update { it.copy(notice = "Signed in to GitHub") }
                } finally {
                    state.update { it.copy(deviceCode = "", deviceUrl = "") }
                }
            }
            is Action.Discover -> {
                val names = manager(root, config).discover(action.id)
                state.update { if (it.plugins != config) it else it.copy(discovered = it.discovered + (action.id to names),
                    notice = "Connected to " + action.id + " · " + names.size + " tools reported") }
            }
            else -> error("Unknown plugin operation")
        }
    }
}
