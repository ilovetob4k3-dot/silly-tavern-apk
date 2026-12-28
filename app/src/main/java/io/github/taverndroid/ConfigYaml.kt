package io.github.taverndroid

/**
 * Reads and changes single options in SillyTavern's config.yaml and leaves everything else in it alone:
 * comments, order, quoting. It knows what SillyTavern writes there (nested keys, one-line values, `- item`
 * lists). Asked to change something written another way, it throws [IllegalStateException] and the file
 * stays as it was; the config.yaml editor is there for those.
 */
class ConfigYaml(text: String) {
    private val windows = text.contains("\r\n")
    private val lines = text.replace("\r\n", "\n").split("\n").toMutableList()

    /** `key: value  # comment`, split up. [value] is as written (quotes and all), [tail] is what follows it. */
    private class Entry(val line: Int, val indent: Int, val path: List<String>, val head: String, val value: String, val tail: String)

    override fun toString() = lines.joinToString(if (windows) "\r\n" else "\n")

    /** The one-line value of [path] (`backups.chat.enabled`) without quotes; null when it isn't there. */
    fun get(path: String): String? = find(path)?.value?.takeIf { it.isNotEmpty() }?.let(::unquote)

    fun getBoolean(path: String, default: Boolean) = get(path)?.toBooleanStrictOrNull() ?: default

    fun getInt(path: String, default: Int) = get(path)?.toIntOrNull() ?: default

    fun getList(path: String): List<String> {
        val entry = find(path) ?: return emptyList()
        if (entry.value.startsWith("[")) {
            return entry.value.removeSurrounding("[", "]").split(",").map { unquote(it.trim()) }.filter { it.isNotEmpty() }
        }
        return itemLines(entry).map { unquote(valueAndTail(lines[it].trimStart().removePrefix("-").trimStart()).first) }
    }

    fun set(path: String, value: Boolean) = write(path, value.toString())

    fun set(path: String, value: Int) = write(path, value.toString())

    fun set(path: String, value: String) = write(path, quote(value))

    fun setList(path: String, items: List<String>) {
        val entry = find(path) ?: insert(path, "")
        check(entry.value.isEmpty() || (entry.value.startsWith("[") && entry.value.endsWith("]"))) { "$path is not a list" }
        val old = itemLines(entry)
        check(old.isNotEmpty() || entry.value.isNotEmpty() || !hasChildren(entry)) { "$path is not a list" }
        val indent = old.firstOrNull()?.let { indentOf(lines[it]) } ?: (entry.indent + 2)
        for (line in old.asReversed()) lines.removeAt(line)
        lines[entry.line] = entry.head + (if (items.isEmpty()) " []" else "") + entry.tail
        lines.addAll(entry.line + 1, items.map { " ".repeat(indent) + "- " + quote(it) })
        check(getList(path) == items) { "Could not change $path" }
    }

    private fun write(path: String, value: String) {
        val entry = find(path)
        if (entry == null) {
            insert(path, " $value")
        } else {
            check(entry.value.firstOrNull() !in OTHER_KINDS) { "$path is written in a way this screen can't change" }
            check(entry.value.isNotEmpty() || !hasChildren(entry)) { "$path holds other options" }
            lines[entry.line] = "${entry.head} $value${entry.tail}"
        }
        check(get(path) == unquote(value)) { "Could not change $path" }
    }

    /** Adds [path], with the levels above it that are missing. */
    private fun insert(path: String, value: String): Entry {
        val keys = path.split(".")
        val parent = (keys.size - 1 downTo 1).firstNotNullOfOrNull { find(keys.take(it).joinToString(".")) }
        check(parent == null || (parent.value.isEmpty() && itemLines(parent).isEmpty())) { "$path can't be added" }
        val known = parent?.path?.size ?: 0
        val base = parent?.let { p -> entries().firstOrNull { it.path.size == p.path.size + 1 && it.path.take(p.path.size) == p.path }?.indent ?: (p.indent + 2) } ?: 0
        val added = keys.drop(known).mapIndexed { level, key ->
            " ".repeat(base + level * 2) + key + ":" + if (level == keys.size - known - 1) value else ""
        }
        if (parent != null) {
            lines.addAll(parent.line + 1, added)
        } else {
            while (lines.isNotEmpty() && lines.last().isBlank()) lines.removeAt(lines.lastIndex)
            lines.addAll(added)
            lines.add("")
        }
        return checkNotNull(find(path)) { "Could not add $path" }
    }

    private fun find(path: String): Entry? {
        val keys = path.split(".")
        return entries().firstOrNull { it.path == keys }
    }

    private fun entries(): List<Entry> {
        val found = mutableListOf<Entry>()
        val above = ArrayDeque<Entry>()
        var skipDeeperThan = -1 // inside a `|` text or a list item: deeper lines are not options
        for ((number, line) in lines.withIndex()) {
            val content = line.trimStart(' ')
            if (content.isBlank() || content.startsWith("#")) continue
            val indent = line.length - content.length
            if (skipDeeperThan >= 0) {
                if (indent > skipDeeperThan) continue
                skipDeeperThan = -1
            }
            if (content == "-" || content.startsWith("- ")) {
                skipDeeperThan = indent
                continue
            }
            val match = KEY.matchEntire(line) ?: continue
            val (head, key, rest) = match.destructured
            while (above.isNotEmpty() && above.last().indent >= indent) above.removeLast()
            val (value, tail) = valueAndTail(rest)
            val entry = Entry(number, indent, (above.lastOrNull()?.path ?: emptyList()) + unquote(key), head, value, tail)
            found += entry
            above.addLast(entry)
            if (value.startsWith("|") || value.startsWith(">")) skipDeeperThan = indent
        }
        return found
    }

    /** The `- item` lines that belong to [entry]. */
    private fun itemLines(entry: Entry): List<Int> {
        val items = mutableListOf<Int>()
        for (number in entry.line + 1 until lines.size) {
            val content = lines[number].trimStart(' ')
            if (content.isBlank() || content.startsWith("#")) continue
            if (indentOf(lines[number]) < entry.indent || !(content == "-" || content.startsWith("- "))) break
            items += number
        }
        return items
    }

    private fun hasChildren(entry: Entry): Boolean {
        val next = (entry.line + 1 until lines.size).firstOrNull { lines[it].isNotBlank() && !lines[it].trimStart().startsWith("#") }
        return next != null && indentOf(lines[next]) > entry.indent
    }

    private fun indentOf(line: String) = line.length - line.trimStart(' ').length

    private fun valueAndTail(rest: String): Pair<String, String> {
        val text = rest.trimStart()
        if (text.startsWith("#")) return "" to " $text"
        val end = when (text.firstOrNull()) {
            '"' -> DOUBLE_QUOTED.find(text)?.range?.last?.plus(1)
            '\'' -> SINGLE_QUOTED.find(text)?.range?.last?.plus(1)
            else -> null
        } ?: Regex("\\s+#").find(text)?.range?.first ?: text.trimEnd().length
        return text.substring(0, end) to text.substring(end).trimEnd()
    }

    private fun unquote(text: String): String = when {
        text.length >= 2 && text.startsWith('"') && text.endsWith('"') -> text.substring(1, text.length - 1).replace(Regex("\\\\(.)"), "$1")
        text.length >= 2 && text.startsWith('\'') && text.endsWith('\'') -> text.substring(1, text.length - 1).replace("''", "'")
        else -> text
    }

    private fun quote(text: String): String {
        require(text.none { it.isISOControl() }) { "One line only" }
        return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    }

    private companion object {
        val KEY = Regex("""( *("(?:[^"\\]|\\.)*"|'(?:[^']|'')*'|[A-Za-z0-9_$./-]+) *:)(?=\s|$)(.*)""")
        val DOUBLE_QUOTED = Regex("""^"(?:[^"\\]|\\.)*"""")
        val SINGLE_QUOTED = Regex("""^'(?:[^']|'')*'""")
        val OTHER_KINDS = setOf('[', '{', '|', '>', '&', '*', '!')
    }
}
