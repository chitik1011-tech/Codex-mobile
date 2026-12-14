package dev.codex.mobile.ui

internal data class Entry(val path: String, val directory: Boolean) {
    val depth = path.count { it == '/' }
}

internal fun tree(paths: List<String>, collapsed: Set<String>): List<Entry> {
    val visible = linkedSetOf<Entry>()
    for (path in paths.sorted()) {
        var parent = ""
        val parts = path.trimEnd('/').split('/')
        for ((index, name) in parts.withIndex()) {
            parent = if (parent.isEmpty()) name else "$parent/$name"
            visible.add(Entry(parent, index < parts.lastIndex || path.endsWith('/')))
            if (parent in collapsed) break
        }
    }
    return visible.toList()
}

internal data class Section(val text: String, val code: Boolean = false, val heading: Int = 0)

internal fun markdownSections(markdown: String): List<Section> {
    val sections = mutableListOf<Section>()
    val block = StringBuilder()
    var code = false
    fun flush() {
        if (block.isNotEmpty()) sections += Section(block.toString().removeSuffix("\n"), code)
        block.clear()
    }
    for (line in markdown.lineSequence()) {
        val depth = line.takeWhile { it == '#' }.length
        when {
            line.trimStart().startsWith("~~~") || line.trimStart().startsWith("\u0060\u0060\u0060") -> { flush(); code = !code }
            !code && depth in 1..6 && line.getOrNull(depth) == ' ' -> { flush(); sections += Section(line.drop(depth + 1), heading = depth) }
            !code && line.startsWith("- ") -> block.appendLine("• " + line.drop(2))
            else -> block.appendLine(line)
        }
    }
    flush()
    return sections
}

internal fun nextMatch(text: String, target: String, cursor: Int): Int? {
    if (target.isEmpty()) return null
    return text.indexOf(target, cursor.coerceIn(0, text.length)).takeIf { it >= 0 }
        ?: text.indexOf(target).takeIf { it >= 0 }
}

internal fun replaceAllBounded(text: String, target: String, replacement: String): String? {
    if (target.isEmpty()) return null
    var size = text.length.toLong()
    var offset = 0
    while (true) {
        val index = text.indexOf(target, offset)
        if (index < 0) break
        size += replacement.length - target.length
        if (size > 1_048_576) return null
        offset = index + target.length
    }
    return text.replace(target, replacement)
}
