package io.github.taverndroid

import io.github.taverndroid.ServerController.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Hidden JanitorAI views belong to the cl-helper of one server run, and must never be seen or
 * tapped by the person: they are drawn only behind the SillyTavern page while it is on screen.
 */
class HiddenViewPolicyTest {
    @Test
    fun viewsCloseWhenTheServerLeavesRunning() {
        val policy = HiddenViewPolicy()
        assertFalse(policy.closeViewsFor(State.Running("http://127.0.0.1:8000/", 1)))
        // Settings restarts SillyTavern: its cl-helper (which owned the views) is gone.
        assertTrue(policy.closeViewsFor(State.Stopped))
        assertTrue(policy.closeViewsFor(State.Starting))
        assertFalse(policy.closeViewsFor(State.Running("http://127.0.0.1:8000/", 2)))
        assertTrue(policy.closeViewsFor(State.Failed("crashed")))
        assertTrue(policy.closeViewsFor(State.Preparing("unpacking", 0.5f)))
    }

    @Test
    fun aRestartSeenOnlyAsANewRunStillClosesTheViews() {
        // The state flow can skip the in-between states when the restart is quick.
        val policy = HiddenViewPolicy()
        assertFalse(policy.closeViewsFor(State.Running("http://127.0.0.1:8000/", 4)))
        assertFalse(policy.closeViewsFor(State.Running("http://127.0.0.1:8000/", 4)))
        assertTrue(policy.closeViewsFor(State.Running("http://127.0.0.1:8000/", 5)))
    }

    @Test
    fun theLayerShowsOnlyBehindTheSillyTavernPage() {
        // Splash, error, "processing data" screens: the ST page is hidden, so nothing may show through.
        assertEquals(false, HiddenViewPolicy.layerVisible(pageOnScreen = false, views = 2))
        assertEquals(false, HiddenViewPolicy.layerVisible(pageOnScreen = true, views = 0))
        assertEquals(true, HiddenViewPolicy.layerVisible(pageOnScreen = true, views = 1))
    }

    @Test
    fun aCloudflareCheckIsOnlyPutOnScreenOverTheSillyTavernPage() {
        assertFalse(HiddenViewPolicy.mayShowCheck(pageOnScreen = false, checkShown = false))
        assertFalse(HiddenViewPolicy.mayShowCheck(pageOnScreen = true, checkShown = true))
        assertTrue(HiddenViewPolicy.mayShowCheck(pageOnScreen = true, checkShown = false))
    }
}
