package io.github.taverndroid

/**
 * When the hidden JanitorAI views must go, and when they may be drawn. Kept free of Android views
 * so it can be unit-tested; [HiddenBrowsers] applies it.
 *
 *  - The views belong to the cl-helper of one server run. Once the server leaves Running (or a new
 *    run shows up, when the state flow skipped the states in between), that cl-helper is gone and
 *    nothing would ever close its views, so they are all closed.
 *  - They are drawn only behind the SillyTavern page while it is on screen. When it is not (splash,
 *    error, "processing data"), nothing else covers them, so they would show through and take taps.
 */
class HiddenViewPolicy {
    private var run: Int? = null

    /** Called with every server state; true means close every hidden view now. */
    fun closeViewsFor(state: ServerController.State): Boolean = when (state) {
        is ServerController.State.Running -> {
            val changed = run != null && run != state.run
            run = state.run
            changed
        }
        else -> {
            run = null
            true
        }
    }

    companion object {
        fun layerVisible(pageOnScreen: Boolean, views: Int): Boolean = pageOnScreen && views > 0

        /** A Cloudflare check the person must finish is put on screen only over the SillyTavern page. */
        fun mayShowCheck(pageOnScreen: Boolean, checkShown: Boolean): Boolean = pageOnScreen && !checkShown
    }
}
