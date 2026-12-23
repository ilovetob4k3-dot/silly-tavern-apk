package io.github.taverndroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WebView debugging lets any computer the person ever authorised for adb read every page in the app
 * (the SillyTavern page, JanitorAI's session). It is on only while cl-helper needs the DevTools
 * bridge, or when the person turns 网页调试 on themselves.
 */
class WebDebuggingTest {
    @Test
    fun theClBrowserSwitchAloneDoesNotTurnDebuggingOn() {
        assertFalse(WebDebugging.enabled(userSwitch = false, debugBuild = false, clBrowser = true, bridgeInUse = false))
    }

    @Test
    fun debuggingIsOnWhileClHelperUsesTheBridge() {
        assertTrue(WebDebugging.enabled(userSwitch = false, debugBuild = false, clBrowser = true, bridgeInUse = true))
        // With the CL browser switched off there is no bridge to use.
        assertFalse(WebDebugging.enabled(userSwitch = false, debugBuild = false, clBrowser = false, bridgeInUse = true))
    }

    @Test
    fun thePersonsOwnSwitchAndDebugBuildsStillTurnItOn() {
        assertTrue(WebDebugging.enabled(userSwitch = true, debugBuild = false, clBrowser = false, bridgeInUse = false))
        assertTrue(WebDebugging.enabled(userSwitch = false, debugBuild = true, clBrowser = false, bridgeInUse = false))
    }

    @Test
    fun aBridgeRequestOpensAShortLeaseThatViewsExtend() {
        val lease = DevToolsLease(leaseMs = 30_000, viewIdleMs = 600_000)
        assertFalse("nothing asked yet", lease.inUse(now = 1_000, views = 0))
        lease.touch(now = 1_000) // cl-helper's /ping or /reset, then DevTools /json/version
        assertTrue(lease.inUse(now = 20_000, views = 0))
        assertEquals(11_000L, lease.recheckIn(now = 20_000, views = 0))
        // A warm page kept for minutes keeps it on until it is closed.
        assertTrue(lease.inUse(now = 300_000, views = 1))
        assertFalse("off once the last view is closed and the lease ran out", lease.inUse(now = 300_000, views = 0))
        assertNull(lease.recheckIn(now = 300_000, views = 0))
    }

    @Test
    fun viewsIdleForMoreThanTenMinutesNoLongerKeepItOn() {
        // A view cl-helper leaked (or forgot) must not keep debugging on for the rest of the run.
        val lease = DevToolsLease(leaseMs = 30_000, viewIdleMs = 600_000)
        lease.touch(now = 1_000)
        assertTrue(lease.inUse(now = 600_000, views = 1))
        assertFalse(lease.inUse(now = 601_001, views = 1))
        // The activity is told when that happens.
        assertEquals(581_000L, lease.recheckIn(now = 20_000, views = 1))
        assertNull(lease.recheckIn(now = 601_001, views = 1))
        // Any bridge request counts as use again.
        lease.touch(now = 700_000)
        assertTrue(lease.inUse(now = 1_200_000, views = 1))
    }

    @Test
    fun aViewStaysOnForTheLongestCaptureClAllows() {
        // A closed-lore capture drives its view over DevTools with no bridge request for its whole run,
        // and CL gives it up to 45 minutes: debugging must not switch off under it.
        val lease = DevToolsLease()
        lease.touch(0)
        assertTrue(lease.inUse(45 * 60_000L, views = 1))
        assertFalse(lease.inUse(45 * 60_000L, views = 0))
    }

    @Test
    fun afterStopNothingKeepsItOn() {
        // stop() with no views (the activity going away within 30 s of a request) must still end it.
        val lease = DevToolsLease(leaseMs = 30_000, viewIdleMs = 600_000)
        lease.touch(now = 1_000)
        lease.end()
        assertFalse(lease.inUse(now = 2_000, views = 0))
        assertFalse(lease.inUse(now = 2_000, views = 3))
        assertNull(lease.recheckIn(now = 2_000, views = 3))
    }
}
