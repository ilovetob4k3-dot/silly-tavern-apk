package io.github.taverndroid

/** Back-button arithmetic over the WebView's history, kept free of Android types so it can be unit tested. */
object BackHistory {
    /**
     * How far to go back (a negative number for WebView.goBackOrForward) to reach the nearest earlier
     * entry that is a different page from the current one. Entries that differ only in the #fragment
     * count as the same page: Character Library adds one per layer it opens. Null when there is none.
     */
    fun stepsToLeavePage(urls: List<String>, current: Int): Int? {
        if (current !in urls.indices) return null
        val page = urls[current].substringBefore('#')
        for (i in current - 1 downTo 0) {
            if (urls[i].substringBefore('#') != page) return i - current
        }
        return null
    }
}
