package dev.codex.workspace

/** Strict mobile subset of Codex's public patch format. The whole update validates before writing. */
internal data class FileUpdate(val path: String, val hunks: List<Pair<String, String>>) {
    fun applyTo(text: String): String {
        val crlf = "\r\n" in text
        val source = text.replace("\r\n", "\n")
        require('\r' !in source && (!crlf || "\n" !in text.replace("\r\n", ""))) {
            "Mixed line endings. Use an exact text replacement instead."
        }
        val terminated = source.endsWith('\n')
        val padded = "\n" + source + if (terminated) "" else "\n"
        var cursor = 1
        val changed = buildString {
            for ((before, after) in hunks) {
                val match = "\n" + before
                val at = padded.indexOf(match, cursor - 1)
                require(at >= 0 && padded.indexOf(match, at + 1) < 0) {
                    "Patch context must match once in order"
                }
                append(padded, cursor, at + 1)
                append(after)
                cursor = at + 1 + before.length
            }
            append(padded, cursor, padded.length)
        }.let { if (terminated) it else it.removeSuffix("\n") }
        return if (crlf) changed.replace("\n", "\r\n") else changed
    }
}

internal fun parseUpdate(patch: String): FileUpdate {
    require(patch.length in 1..100_000)
    val lines = patch.replace("\r\n", "\n").removeSuffix("\n").split('\n')
    val prefix = "*** Update File: "
    require(lines.size >= 5 && lines.first() == "*** Begin Patch" && lines.last() == "*** End Patch")
    require(lines[1].startsWith(prefix))
    val path = lines[1].removePrefix(prefix)
    val hunks = mutableListOf<Pair<String, String>>()
    var index = 2
    while (index < lines.lastIndex) {
        require(lines[index++] == "@@" && hunks.size < 32)
        val old = StringBuilder()
        val new = StringBuilder()
        while (index < lines.lastIndex && lines[index] != "@@") {
            val line = lines[index++]
            require(line.isNotEmpty() && line.first() in " +-")
            if (line.first() != '+') old.appendLine(line.drop(1))
            if (line.first() != '-') new.appendLine(line.drop(1))
        }
        require(old.isNotEmpty() && old.toString() != new.toString())
        hunks += old.toString() to new.toString()
    }
    return FileUpdate(path, hunks)
}
