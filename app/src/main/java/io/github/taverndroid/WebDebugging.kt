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
 * cl-helper's use of the DevTools bridge: from any bridge request for [leaseMs], and for as long as
 * any hidden view exists. Main thread only; times are SystemClock.uptimeMillis().
 */
class DevToolsLease(private val leaseMs: Long = LEASE_MS) {
    private var until = Long.MIN_VALUE

    fun touch(now: Long) {
        until = maxOf(until, now + leaseMs)
    }

    fun inUse(now: Long, views: Int): Boolean = views > 0 || now < until

    /** How long until [inUse] may turn false by itself, or null if the lease already ran out. */
    fun recheckIn(now: Long): Long? = if (now < until) until - now else null

    companion object {
        /** cl-helper asks DevTools right after /ping or /reset, then makes a view within seconds. */
        const val LEASE_MS = 30_000L
    }
}
