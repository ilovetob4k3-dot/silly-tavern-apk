package io.github.taverndroid

/** The files of the extra screens (assets/ui), which SillyTavern's page loads from its own address at /jiuguan-ui/. */
object ScreenFiles {
    private const val PREFIX = "/jiuguan-ui/"
    private val TYPES = mapOf("js" to "text/javascript", "css" to "text/css")

    /** Asset path and MIME type for a requested [path]; null when it isn't one of these files. */
    fun find(path: String?): Pair<String, String>? {
        if (path == null || !path.startsWith(PREFIX)) return null
        val name = path.removePrefix(PREFIX)
        if (!Regex("[a-z]+(\\.[a-z]+)+").matches(name)) return null // a plain file name: no folders, no ".."
        val type = TYPES[name.substringAfterLast('.')] ?: return null
        return "ui/$name" to type
    }
}
