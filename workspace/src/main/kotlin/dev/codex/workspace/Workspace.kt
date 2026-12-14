package dev.codex.workspace

import dev.codex.core.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

private const val TEXT_LIMIT = 2_000_000
private const val PAGE = 24000
private val blocked = setOf(".git", ".ssh", ".gnupg", ".aws", ".npmrc", ".netrc", ".git-credentials", "local.properties",
    "signing.properties", "credentials.json", "secrets.json", "id_rsa", "id_dsa", "id_ed25519", "id_ecdsa", "key.properties")

private fun visible(name: String): Boolean {
    val key = name.lowercase()
    return key !in blocked && !key.startsWith(".env") && !key.startsWith(".codex-write-") && !key.startsWith(".codex-history-") &&
        key.substringAfterLast('.') !in setOf("key", "pem", "jks", "keystore", "p12", "pfx") &&
        name.isNotBlank() && name.none { it.isISOControl() || it.code == 92 }
}

class Workspace(val root: File) {
    init {
        require(!Files.isSymbolicLink(root.toPath()) && (root.isDirectory || root.mkdirs())) { "Invalid project folder" }
    }
    private val base = root.canonicalFile
    private val writeLock = locks[(base.path.hashCode() and Int.MAX_VALUE) % locks.size]
    private val baselines = Baselines(base)
    private companion object { val locks = Array(32) { Any() } }

    private fun normalized(path: String): String {
        val file = resolve(path)
        require(file != base && !file.isDirectory) { "Expected a file path" }
        return file.relativeTo(base).invariantSeparatorsPath
    }

    private fun readOrNull(path: String) = if (resolve(path).exists()) read(path) else null

    /** The original text, or null for a newly created or absent file. */
    fun original(path: String): String? = synchronized(writeLock) {
        val key = normalized(path)
        baselines.read(key) { readOrNull(key) }
    }

    fun changes(): List<String> = synchronized(writeLock) {
        baselines.paths().filter { key -> original(key) != readOrNull(key) }
    }

    /** Accept the current workspace and discard its previous undo baseline. */
    fun checkpoint() = synchronized(writeLock) { baselines.clear() }

    fun restore(path: String) = synchronized(writeLock) {
        val key = normalized(path)
        val before = baselines.read(key) { error("No local change for this file") }
        if (before == null) {
            if (resolve(key).exists()) delete(key)
        } else write(key, before)
        baselines.forget(key)
    }

    fun delete(path: String) = synchronized(writeLock) {
        val key = normalized(path)
        val file = resolve(key)
        require(Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS)) { "Expected a regular file" }
        val originalText = read(key)
        baselines.remember(key) { originalText }
        Files.delete(resolve(key).toPath())
    }

    internal fun children(dir: File): List<String> = checkNotNull(dir.listFiles()) { "Cannot list directory" }
        .filter { visible(it.name) && !Files.isSymbolicLink(it.toPath()) }
        .map { it.name + if (it.isDirectory) "/" else "" }.sorted()

    fun resolve(path: String): File {
        require(path.length in 1..1024 && !path.startsWith('/')) { "Expected a relative project path" }
        var file = base
        for (segment in path.split('/')) {
            if (segment == ".") continue
            require(segment != ".." && visible(segment)) { "Restricted project path" }
            file = File(file, segment)
            require(!Files.isSymbolicLink(file.toPath())) { "Symbolic links are disabled" }
        }
        require(file.canonicalFile == file && file.toPath().startsWith(base.toPath())) { "Path outside project" }
        return file
    }

    fun files(): List<String> {
        val paths = mutableListOf<String>()
        var nodes = 0
        fun walk(dir: File, prefix: String, depth: Int) {
            check(depth <= 80) { "Project exceeds 80 directory levels" }
            for (file in checkNotNull(dir.listFiles()) { "Cannot list files" }) {
                check(++nodes <= 50000) { "More than 50,000 project entries" }
                if (!visible(file.name) || Files.isSymbolicLink(file.toPath())) continue
                val path = prefix + file.name
                if (file.isDirectory) walk(file, "$path/", depth + 1)
                else if (file.isFile && path.length <= 1024) paths.add(path)
            }
        }
        walk(base, "", 0)
        return paths.sorted()
    }

    fun read(path: String): String {
        val file = resolve(path)
        require(Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) && file.length() <= TEXT_LIMIT) { "Expected a file of at most 2 MB" }
        val text = file.readBytes().decodeToString(throwOnInvalidSequence = true)
        require(0.toChar() !in text) { "Binary files cannot be edited" }
        return text
    }

    fun write(path: String, text: String) {
        val data = text.toByteArray()
        require(data.size <= TEXT_LIMIT && 0.toChar() !in text) { "Expected UTF-8 text of at most 2 MB" }
        synchronized(writeLock) {
            val key = normalized(path)
            val file = resolve(key)
            baselines.remember(key) { readOrNull(key) }
            val parent = checkNotNull(file.parentFile)
            var ancestor = parent
            while (ancestor != base && !ancestor.exists()) {
                val ancestorPath = ancestor.relativeTo(base).invariantSeparatorsPath
                require(baselines.read(ancestorPath) { null } == null) {
                    "Accept or restore the deleted parent file first"
                }
                ancestor = checkNotNull(ancestor.parentFile)
            }
            check(parent.isDirectory || parent.mkdirs()) { "Cannot create parent folders" }
            val temp = File.createTempFile(".codex-write-", null, parent)
            try {
                temp.outputStream().use { stream -> stream.write(data); stream.fd.sync() }
                Files.move(temp.toPath(), resolve(path).toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            } finally { temp.delete() }
        }
    }

    private fun patch(path: String, before: String, after: String) = synchronized(writeLock) {
        val current = read(path)
        val position = current.indexOf(before)
        require(before.isNotEmpty() && position >= 0 && current.indexOf(before, position + 1) < 0) {
            "oldText must match exactly once. Read the file again and provide more context."
        }
        write(path, current.replaceRange(position, position + before.length, after))
    }

    private suspend fun search(query: String): String {
        require(query.isNotBlank() && query.length <= 1024)
        val matches = StringBuilder()
        var scanned = 0L
        for (path in files()) {
            currentCoroutineContext().ensureActive()
            val length = resolve(path).length()
            if (length > TEXT_LIMIT) continue
            scanned += length
            if (scanned > 64_000_000) return "$matches\n[search stopped at 64 MB]"
            val text = try { read(path) } catch (_: IllegalArgumentException) { continue } catch (_: IOException) { continue }
            for ((line, value) in text.lineSequence().withIndex()) {
                val pos = value.indexOf(query, ignoreCase = true)
                if (pos >= 0) {
                    matches.appendLine("$path:${line + 1}: ${value.drop((pos - 80).coerceAtLeast(0)).take(320)}")
                    if (matches.length >= PAGE) return "$matches\n[results truncated]"
                }
            }
        }
        return matches.toString().ifBlank { "No matches" }
    }

    suspend fun command(command: String, cwd: String): Pair<String, String> =
        withContext(Dispatchers.IO) { Terminal(this@Workspace).execute(command, cwd) }

    fun tools(): List<Tool> = listOf(
        local("list_files", Risk.READ, "List project files, optionally starting at zero-based offset.", "offset?") { args ->
            val paths = files()
            val offset = args.offset()
            val page = paths.drop(offset).take(300)
            page.joinToString("\n") + if (offset + page.size < paths.size) "\n[next offset ${offset + page.size}]" else ""
        },
        local("read_file", Risk.READ, "Read project text from optional zero-based character offset.", "path", "offset?") { args ->
            val text = read(args.value("path"))
            val offset = args.offset().coerceAtMost(text.length)
            val end = minOf(text.length, offset + PAGE)
            text.substring(offset, end) + if (end < text.length) "\n[next offset $end]" else ""
        },
        local("search_files", Risk.READ, "Find literal text ignoring case in project files.", "query") { search(it.value("query")) },
        local("write_file", Risk.WRITE, "Create or entirely replace a UTF-8 project file.", "path", "content") { args ->
            write(args.value("path"), args.value("content")); "Saved ${args.value("path")}"
        },
        local("apply_patch", Risk.WRITE, "Replace exactly one occurrence of oldText with newText.", "path", "oldText", "newText") { args ->
            patch(args.value("path"), args.value("oldText"), args.value("newText")); "Patched ${args.value("path")}"
        },
        local("apply_codex_patch", Risk.WRITE, "Apply one *** Update File patch with exact unique context. Begin and end with *** Begin Patch and *** End Patch, use @@ on its own line before each hunk. Prefix unchanged lines with a space, removed lines with -, added lines with +.", "patch") { args ->
            val patch = parseUpdate(args.value("patch"))
            synchronized(writeLock) { write(patch.path, patch.applyTo(read(patch.path))) }
            "Patched " + patch.path
        },
        local("delete_file", Risk.DESTRUCTIVE, "Delete a single project text file. Directories are forbidden.", "path") { args ->
            delete(args.value("path"))
            "Deleted " + args.value("path")
        },
        local("run_command", Risk.EXECUTE, "Run a supported device command. Use help to list commands. No shell expansion.", "command", "cwd?") { args ->
            val (cwd, result) = command(args.value("command"), args["cwd"]?.jsonPrimitive?.content ?: ".")
            "cwd=$cwd\n$result"
        }
    )
}

private fun JsonObject.value(key: String): String = getValue(key).jsonPrimitive.also { require(it.isString) }.content
private fun JsonObject.offset(): Int = (this["offset"]?.jsonPrimitive?.int ?: 0).also { require(it in 0..TEXT_LIMIT) }

private fun local(
    name: String, risk: Risk, description: String, vararg fields: String, action: suspend (JsonObject) -> String
): Tool = object : Tool {
    override val spec = ToolSpec(name, description, buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            for (field in fields) {
                val key = field.removeSuffix("?")
                putJsonObject(key) { put("type", if (key == "offset") "integer" else "string") }
            }
        }
        putJsonArray("required") { fields.filterNot { it.endsWith('?') }.forEach { add(it) } }
        put("additionalProperties", false)
    }, risk)
    override suspend fun run(args: JsonObject): String = withContext(Dispatchers.IO) {
        require(args.keys.all { key -> fields.any { it.removeSuffix("?") == key } })
        currentCoroutineContext().ensureActive()
        action(args)
    }
}
