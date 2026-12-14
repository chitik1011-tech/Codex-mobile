package dev.codex.workspace

import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

/** Only device executables with fixed argument grammars are run. No shell or project binaries. */
internal class Terminal(private val workspace: Workspace) {
    private val root = workspace.root.canonicalFile
    private val commands = listOf("help", "cd", "pwd", "echo", "ls", "cat", "wc", "head", "tail", "grep", "diff", "sha256sum")

    private fun words(command: String): List<String> {
        require(command.length in 1..4096 && command.none { it.isISOControl() || it in "|;&<>" || it.code == 96 }) {
            "Use one command without shell operators"
        }
        val out = mutableListOf<String>()
        var quote: Char? = null
        val token = StringBuilder()
        fun flush() { if (token.isNotEmpty()) { out.add(token.toString()); token.clear() } }
        for (ch in command) {
            when {
                ch == quote -> quote = null
                quote != null -> token.append(ch)
                ch.code == 34 || ch.code == 39 -> quote = ch
                ch.isWhitespace() -> flush()
                else -> token.append(ch)
            }
        }
        flush()
        require(quote == null && out.size in 1..34) { "Unclosed quotes or invalid command" }
        return out
    }

    suspend fun execute(command: String, cwd: String): Pair<String, String> {
        val dir = workspace.resolve(cwd)
        require(dir.isDirectory) { "Missing working directory" }
        // Report the directory actually used after confinement and normalization.
        val actualCwd = dir.relativeTo(root).path.ifEmpty { "." }
        val parts = words(command)
        val name = parts.first()
        val args = parts.drop(1)
        require(name in commands) { "Command unavailable in this terminal. Run help for supported commands." }
        fun target(path: String): File {
            require(!path.startsWith('/') && !path.startsWith('-')) { "Use a relative path without flags" }
            val target = dir.toPath().resolve(path).normalize()
            require(target.startsWith(root.toPath())) { "Path outside project" }
            return workspace.resolve(target.toFile().relativeTo(root).path.ifEmpty { "." })
        }
        fun file(path: String): String {
            val f = target(path)
            require(f.isFile && f.length() <= 2_000_000) { "Expected a project file of at most 2 MB" }
            return f.path
        }
        val actual = when (name) {
            "help" -> return actualCwd to (commands.joinToString("  ") + "\nwc [-l|-c|-w] file\nhead|tail [-n number] file\ngrep literal file\ndiff file file\nls [directory]")
            "cd" -> {
                require(args.size <= 1)
                val next = args.firstOrNull()?.let(::target) ?: root
                require(next.isDirectory) { "Directory unavailable" }
                val relative = next.relativeTo(root).path.ifEmpty { "." }
                return relative to relative
            }
            "pwd" -> { require(args.isEmpty()); emptyList() }
            "echo" -> args
            "ls" -> {
                require(args.size <= 1)
                val folder = args.firstOrNull()?.let(::target) ?: dir
                require(folder.isDirectory)
                val names = workspace.children(folder).joinToString("\n")
                require(names.toByteArray().size <= 131072) { "Directory listing exceeds 128 KiB" }
                return actualCwd to names
            }
            "grep" -> {
                require(args.size == 2) { "grep literal file" }
                listOf("-n", "-F", "-e", args.first(), file(args.last()))
            }
            "diff" -> { require(args.size == 2); listOf("-u") + args.map(::file) }
            "head", "tail" -> {
                require(args.size == 1 || (args.size == 3 && args[0] == "-n" && args[1].toInt() in 1..2000))
                args.dropLast(1) + file(args.last())
            }
            "wc" -> {
                require(args.size == 1 || (args.size == 2 && args[0] in setOf("-l", "-c", "-w")))
                args.dropLast(1) + file(args.last())
            }
            else -> { require(args.isNotEmpty()); args.map(::file) }
        }
        val binary = listOf("/system/bin", "/usr/bin", "/bin").map { File(it, name) }
            .firstOrNull { it.isFile && it.canExecute() } ?: error("$name is unavailable on this device")
        val builder = ProcessBuilder(listOf(binary.path) + actual).directory(dir).redirectErrorStream(true)
        builder.environment().apply { clear(); put("LANG", "C"); put("PATH", binary.parent.orEmpty()) }
        val process = try { builder.start() } catch (_: IOException) { error("Android could not launch $name") }
        try {
            process.outputStream.close()
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            val started = System.nanoTime()
            process.inputStream.use { input ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    check(System.nanoTime() - started < 15_000_000_000L) { "Command timed out after 15 seconds" }
                    if (input.available() == 0 && process.isAlive) {
                        delay(20)
                        continue
                    }
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(output.size() + count <= 131072) { "Command output exceeded 128 KiB" }
                    output.write(buffer, 0, count)
                }
            }
            while (process.isAlive) {
                check(System.nanoTime() - started < 15_000_000_000L) { "Command timed out after 15 seconds" }
                delay(10)
            }
            val result = output.toString("UTF-8").replace(root.path, ".").trimEnd()
            return actualCwd to "$result\n[exit ${process.exitValue()}]"
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }
}
