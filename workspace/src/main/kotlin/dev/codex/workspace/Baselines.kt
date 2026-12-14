package dev.codex.workspace

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.MessageDigest

private fun digest(text: String): String = MessageDigest.getInstance("SHA-256")
    .digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

/** A single local undo baseline per file. Never stored inside a project checkout. */
internal class Baselines(base: File) {
    private val directory = File(checkNotNull(base.parentFile), ".codex-history-" + digest(base.path))
    private val recordName = Regex("[a-f0-9]{64}")

    private fun ensurePrivate() {
        check(!Files.isSymbolicLink(directory.toPath()) && directory.canonicalFile == directory) {
            "Invalid checkpoint directory"
        }
    }

    private fun record(path: String): File {
        ensurePrivate()
        val file = File(directory, digest(path))
        check(!Files.isSymbolicLink(file.toPath())) { "Invalid checkpoint" }
        return file
    }

    fun remember(path: String, read: () -> String?) {
        val file = record(path)
        if (file.exists()) {
            check(Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS))
            return
        }
        val text = read()
        check(directory.isDirectory || directory.mkdir()) { "Cannot prepare checkpoint" }
        val temp = File.createTempFile("pending-", null, directory)
        try {
            temp.outputStream().use { stream ->
                val output = DataOutputStream(stream)
                output.writeUTF(path)
                output.writeBoolean(text != null)
                if (text != null) output.write(text.toByteArray())
                output.flush()
                stream.fd.sync()
            }
            Files.move(temp.toPath(), file.toPath(), ATOMIC_MOVE)
        } finally {
            temp.delete()
        }
    }

    fun read(path: String, fallback: () -> String?): String? {
        val file = record(path)
        if (!file.exists()) return fallback()
        check(Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) && file.length() <= 2_004_096)
        return DataInputStream(file.inputStream()).use { stream ->
            check(stream.readUTF() == path) { "Corrupt checkpoint" }
            if (stream.readBoolean()) stream.readBytes().decodeToString(throwOnInvalidSequence = true) else null
        }
    }

    private fun records(): List<File> {
        ensurePrivate()
        if (!directory.exists()) return emptyList()
        return checkNotNull(directory.listFiles()) { "Cannot read local checkpoints" }.filter { file ->
            recordName.matches(file.name) && Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS)
        }
    }

    fun paths(): List<String> = records().map { file ->
        val path = DataInputStream(file.inputStream()).use { it.readUTF() }
        check(path.length in 1..1024 && digest(path) == file.name) { "Corrupt checkpoint" }
        path
    }.sorted()

    fun forget(path: String) { Files.deleteIfExists(record(path).toPath()) }
    fun clear() { records().forEach { Files.delete(it.toPath()) } }
}
