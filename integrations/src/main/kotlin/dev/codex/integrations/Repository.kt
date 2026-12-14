package dev.codex.integrations

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.*
import java.security.MessageDigest
import java.util.Base64

data class GitStatus(val repo: String, val branch: String, val head: String, val pending: Boolean, val changed: Map<String, String>)

@Serializable
internal data class Revision(
    val repo: String,
    val branch: String,
    val head: String,
    val tree: String,
    val paths: Map<String, String>,
    val executable: Set<String> = emptySet(),
    val pushed: String = head
)

internal fun blobHash(bytes: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-1") // Git object ID, not credential hashing
    digest.update("blob ${bytes.size}\u0000".toByteArray())
    return digest.digest(bytes).joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
}

internal fun ensurePublishable(path: String) {
    val name = validPath(path).substringAfterLast('/').lowercase()
    require(!name.startsWith(".env") && name !in setOf("local.properties", "signing.properties", "id_rsa", "id_ed25519", ".npmrc", ".netrc", ".git-credentials") &&
        name.substringAfterLast('.') !in setOf("jks", "keystore", "key", "pem", "p12", "pfx")) { "Refusing to upload credential file" }
}

/** A single-branch GitHub Git Data checkout with a separate private index per project. */
internal class Repository(private val root: File, private val github: GitHub) {
    private companion object { val mutation = Mutex() }
    private val metadata get() = File(root.canonicalFile.parentFile, ".${root.name}.codex-git")
    private val index get() = fileIn(metadata, "index.json")
    private val fetched get() = fileIn(metadata, "fetch.json")

    private fun save(file: File, state: Revision) {
        val temporary = File.createTempFile("rev", null, metadata)
        try {
            temporary.writeText(Json.encodeToString(state))
            Files.move(temporary.toPath(), file.toPath(), REPLACE_EXISTING, ATOMIC_MOVE)
        } finally { temporary.delete() }
    }

    suspend fun status(): GitStatus? = withContext(Dispatchers.IO) {
        mutation.withLock {
            if (!index.isFile || Files.isSymbolicLink(metadata.toPath())) return@withLock null
            val old = Json.decodeFromString<Revision>(index.readText())
            val changes = linkedMapOf<String, String>()
            for ((path, sha) in old.paths) {
                ensureActive()
                val actual = local(path)
                if (actual != sha) changes[path] = if (actual == null) "D" else "M"
            }
            for (file in root.walkTopDown().onEnter { it.name != ".git" && !Files.isSymbolicLink(it.toPath()) }.take(10000)) {
                if (file.isFile && !Files.isSymbolicLink(file.toPath())) {
                    val path = file.relativeTo(root).invariantSeparatorsPath
                    if (path !in old.paths) changes[path] = "?"
                }
            }
            GitStatus(old.repo, old.branch, old.head, old.head != old.pushed, changes)
        }
    }

    private suspend fun remote(repo: String, branch: String): Revision {
        val api = "repos/$repo/git"
        val head = github.api("$api/ref/heads/$branch").jsonObject.getValue("object").jsonObject.need("sha")
        val tree = github.api("$api/commits/$head").jsonObject.getValue("tree").jsonObject.need("sha")
        val data = github.api("$api/trees/$tree", query = mapOf("recursive" to "1")).jsonObject
        check(data.need("truncated") == "false") { "Repository tree truncated by GitHub" }
        val paths = linkedMapOf<String, String>()
        val executable = mutableSetOf<String>()
        var total = 0L
        for (entry in data.getValue("tree").jsonArray) {
            val obj = entry.jsonObject
            if (obj.need("type") == "tree") continue
            val path = validPath(obj.need("path"))
            val mode = obj.need("mode")
            require(mode in listOf("100644", "100755")) { "Submodules and symbolic links unsupported" }
            val size = obj.need("size").toLong()
            total += size
            require(size in 0..4_000_000L && total <= 64_000_000 && paths.size < 2000) { "Checkout too large" }
            paths[path] = obj.need("sha")
            if (mode == "100755") executable.add(path)
        }
        return Revision(repo, branch, head, tree, paths, executable)
    }

    private fun local(path: String): String? {
        val file = fileIn(root, path)
        require(!Files.isSymbolicLink(file.toPath()))
        if (!file.exists()) return null
        require(file.isFile && file.length() <= 4_000_000) { "Cannot read $path as regular file" }
        return blobHash(file.readBytes())
    }

    private suspend fun checkout(old: Revision?, new: Revision, resolutions: JsonObject) {
        check(old == null || old.head == old.pushed) { "Push pending commit first" }
        val previous = old?.paths.orEmpty()
        val updates = mutableMapOf<String, String?>()
        val conflicts = mutableListOf<String>()
        for (path in previous.keys + new.paths.keys) {
            val before = previous[path]
            val after = new.paths[path]
            if (before == after) continue
            val current = local(path)
            if (current == after) continue
            if (current != before) when (resolutions.str(path)) {
                "ours" -> continue
                "theirs" -> Unit
                else -> { conflicts.add(path); continue }
            }
            updates[path] = current
        }
        check(conflicts.isEmpty()) { "Conflicts in ${conflicts.take(20)}. Retry git_pull with resolutions mapping paths to ours or theirs." }
        val temp = Files.createTempDirectory(metadata.toPath(), "checkout").toFile()
        try {
            for (path in updates.keys) {
                val sha = new.paths[path] ?: continue
                val blob = github.api("repos/${new.repo}/git/blobs/$sha").jsonObject
                val bytes = Base64.getMimeDecoder().decode(blob.str("content").orEmpty())
                check(blobHash(bytes) == sha) { "Incomplete blob" }
                val stage = fileIn(temp, path)
                stage.parentFile!!.mkdirs()
                stage.writeBytes(bytes)
            }
            currentCoroutineContext().ensureActive()
            for ((path, sha) in updates) check(local(path) == sha) { "Workspace changed while downloading $path" }
            for (path in updates.keys) {
                val file = fileIn(root, path)
                if (new.paths.containsKey(path)) {
                    file.parentFile!!.mkdirs()
                    Files.move(fileIn(temp, path).toPath(), file.toPath(), REPLACE_EXISTING, ATOMIC_MOVE)
                } else check(file.delete()) { "Could not remove $path" }
            }
            save(index, new)
        } finally { temp.deleteRecursively() }
    }

    private suspend fun commit(old: Revision, a: JsonObject): String {
        val paths = a.getValue("paths").jsonArray.map { validPath(it.jsonPrimitive.content) }.distinct()
        require(paths.size in 1..50) { "Choose 1–50 explicit paths" }
        paths.forEach(::ensurePublishable)
        val message = a.need("message")
        val api = "repos/${old.repo}/git"
        val changed = old.paths.toMutableMap()
        val entries = mutableListOf<JsonObject>()
        for (path in paths) {
            val file = fileIn(root, path)
            val sha = local(path)
            if (sha == old.paths[path]) continue
            if (sha != null) {
                val bytes = file.readBytes()
                check(blobHash(bytes) == sha)
                val blob = github.api("$api/blobs", buildJsonObject {
                    put("content", Base64.getEncoder().encodeToString(bytes)); put("encoding", "base64")
                })
                check(blob.jsonObject.need("sha") == sha) { "Blob ID mismatch" }
                changed[path] = sha
            } else changed.remove(path)
            entries += buildJsonObject {
                put("type", "blob"); put("path", path)
                put("mode", if (path in old.executable) "100755" else "100644")
                put("sha", sha?.let(::JsonPrimitive) ?: JsonNull)
            }
        }
        check(entries.isNotEmpty()) { "No changes to commit" }
        val tree = github.api("$api/trees", buildJsonObject {
            put("tree", JsonArray(entries)); put("base_tree", old.tree)
        }).jsonObject.need("sha")
        val head = github.api("$api/commits", buildJsonObject {
            put("tree", tree); put("message", message); putJsonArray("parents") { add(old.head) }
        }).jsonObject.need("sha")
        save(index, old.copy(head = head, tree = tree, paths = changed))
        return "Created GitHub Git commit $head. Run git_push to advance the branch."
    }

    suspend fun run(tool: String, a: JsonObject): String = withContext(Dispatchers.IO) {
        mutation.withLock {
            val repo = a.repo()
            val branch = a.branch()
            check(root.isDirectory && !Files.isSymbolicLink(root.toPath()))
            check(!Files.isSymbolicLink(metadata.toPath()) && (metadata.isDirectory || metadata.mkdir()))
            if (tool == "git_clone") {
                check(!index.exists() && root.list()?.isEmpty() == true) { "Clone requires a new empty workspace" }
                val next = remote(repo, branch)
                checkout(null, next, buildJsonObject {})
                return@withLock "Cloned $repo at ${next.head}"
            }
            check(index.isFile) { "Use git_clone in an empty project first" }
            val old = Json.decodeFromString<Revision>(index.readText())
            if (tool == "git_switch") {
                require(old.repo == repo && old.head == old.pushed) { "Push pending commits before switching branches" }
                require(old.paths.all { (path, sha) -> local(path) == sha }) { "Commit local changes before switching branches" }
                val next = remote(repo, branch)
                checkout(old, next, buildJsonObject {})
                return@withLock "Switched to $branch at "+next.head
            }
            require(old.repo == repo && old.branch == branch) { "Wrong repository or branch for this project" }
            when (tool) {
                "git_fetch", "git_pull" -> {
                    val next = remote(repo, branch)
                    save(fetched, next)
                    if (tool == "git_pull") checkout(old, next, a["resolutions"]?.jsonObject ?: buildJsonObject {})
                    val changes = (old.paths.keys + next.paths.keys).filter { old.paths[it] != next.paths[it] }
                    "${next.head} changed paths ${changes.take(100)}"
                }
                "git_commit" -> commit(old, a)
                "git_push" -> {
                    check(old.head != old.pushed) { "No pending commits" }
                    github.api("repos/$repo/git/refs/heads/$branch", buildJsonObject {
                        put("sha", old.head); put("force", false)
                    }, "PATCH")
                    save(index, old.copy(pushed = old.head))
                    "Pushed ${old.head}"
                }
                else -> error("Unknown checkout operation")
            }
        }
    }
}
