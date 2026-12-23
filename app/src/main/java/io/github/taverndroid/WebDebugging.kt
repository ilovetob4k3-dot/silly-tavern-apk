package io.github.taverndroid

/**
 * Whether the app's WebViews are debuggable over DevTools. That is process-wide: every page in the
 * app (the SillyTavern page, JanitorAI's) can then be read by any computer authorised for adb. So
 * it is on when the person turns 网页调试 on, in debug builds, and otherwise only while cl-helper is
 * using the CL browser bridge ([DevToolsLease]).
 */
object WebDebugging {
    fun enabled(userSwitch: Boolean, debugBuild: Boolean, clBrowser: Boolean, bridgeInUse: Boolean): Boolean =
        userSwitch || debugBuild || (clBrowser && bridgeInUse)
}

/**
 * cl-helper's use of the DevTools bridge: for [leaseMs] after any bridge request, and while a hidden
 * view exists, as long as some bridge request came in the last [viewIdleMs] (a view cl-helper leaked
 * must not keep debugging on for the whole server run). Ends for good with [end] (bridge stopped).
 * Main thread only; times are SystemClock.uptimeMillis().
 */
class DevToolsLease(private val leaseMs: Long = LEASE_MS, private val viewIdleMs: Long = VIEW_IDLE_MS) {
    private var lastTouch: Long? = null
    private var ended = false

    fun touch(now: Long) {
        if (!ended) lastTouch = now
    }

    fun end() {
        ended = true
    }

    fun inUse(now: Long, views: Int): Boolean = until(views)?.let { now < it } ?: false

    /** How long until [inUse] turns false by itself, or null if it already is. */
    fun recheckIn(now: Long, views: Int): Long? = until(views)?.takeIf { now < it }?.let { it - now }

    private fun until(views: Int): Long? {
        val touched = lastTouch ?: return null
        if (ended) return null
        return touched + if (views > 0) maxOf(leaseMs, viewIdleMs) else leaseMs
    }

    companion object {
        /** cl-helper asks DevTools right after /ping or /reset, then makes a view within seconds. */
        const val LEASE_MS = 30_000L
        /** cl-helper's warm page waits 5 minutes for reuse; a view idle for longer than this does not count. */
        const val VIEW_IDLE_MS = 600_000L
    }
}
