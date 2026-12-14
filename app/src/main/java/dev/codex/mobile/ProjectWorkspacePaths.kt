package dev.codex.mobile

import java.io.File
import java.security.MessageDigest

/** Stable, traversal-safe directory mapping for app-private project workspaces. */
internal object ProjectWorkspacePaths {
    fun root(filesDir: File, projectName: String): File {
        require(projectName.isNotBlank()) { "Project name must not be blank" }
        val canonicalBase = File(filesDir, "projects").canonicalFile
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(projectName.trim().toByteArray(Charsets.UTF_8))
            .take(12)
            .joinToString("") { "%02x".format(it) }
        val readable = projectName.trim().lowercase()
            .replace(Regex("[^a-z0-9]+"), "-").trim('-').take(32).ifBlank { "project" }
        val root = File(canonicalBase, "$readable-$digest").canonicalFile
        require(root.parentFile == canonicalBase) { "Invalid project workspace path" }
        return root
    }
}
