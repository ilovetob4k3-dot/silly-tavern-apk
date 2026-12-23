package io.github.taverndroid

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.security.SecureRandom
import kotlin.concurrent.thread

/**
 * Hidden WebViews that Character Library's cl-helper drives, so JanitorAI works on the phone the
 * way Glaze does it: requests run inside a real browser page, which is what Cloudflare accepts.
 *
 * How the two halves meet:
 *  - This class answers a tiny HTTP control server on 127.0.0.1 (random port, random token) with
 *    /create, /close, /reset and /ping, and writes port, token and our pid to [StPaths.browserBridge].
 *    The server process gets that file's path as JIUGUAN_WEBVIEW_CONTROL.
 *  - While cl-helper uses the bridge (from any request, for [DevToolsLease.LEASE_MS], and while any
 *    hidden view exists) the app's WebViews are debuggable ([WebDebugging]); otherwise not. Android
 *    serves the DevTools protocol for them on the abstract socket webview_devtools_remote_<pid>, and
 *    accepts only this app's own processes (and adb). cl-helper's jiuguan-webview.js talks to the
 *    views there; a new view is found by the marker in its about:blank#jiuguan-<id>-<nonce> address.
 *
 * The views sit in their own layer behind the SillyTavern page, so they render like a foreground
 * tab. The layer is hidden whenever that page is not on screen (splash, error, "processing data"),
 * so the views never show through or take taps, and it is kept out of the accessibility tree. When
 * the server leaves Running, the cl-helper that owned the views is gone, so they are all closed
 * ([HiddenViewPolicy]). When Cloudflare stops at an interactive check that does not clear by
 * itself, the view is shown over the SillyTavern page with a bar on top so the person can finish
 * it, and it hides itself again once the page moves on.
 */
class HiddenBrowsers(
    private val activity: Activity,
    private val root: FrameLayout,
    private val paths: StPaths,
    /** Main thread: [devToolsInUse] may have changed; the activity re-applies WebView debugging. */
    private val onDevToolsChanged: () -> Unit = {},
) {
    private val main = Handler(Looper.getMainLooper())
    private val token = ByteArray(24).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    @Volatile private var server: ServerSocket? = null

    // Main thread only.
    private val views = LinkedHashMap<String, WebView>()
    private val titles = HashMap<String, String>()
    private var nextId = 0
    private var shownId: String? = null
    private var panel: LinearLayout? = null
    private var pageOnScreen = false
    private val lease = DevToolsLease()
    private val recheck = Runnable { devToolsChanged() }
    /** A check that needed the person while the page was away; put on screen when it is back. */
    private var deferredCheck: String? = null
    private val policy = HiddenViewPolicy()

    /** The hidden views' own layer, under the SillyTavern page. Never for the person to see or reach. */
    private val layer = FrameLayout(activity).apply {
        visibility = View.INVISIBLE
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }.also {
        root.addView(it, 0, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    @Volatile private var stopped = false

    fun start() {
        // Sockets and files stay off the main thread.
        thread(name = "cl-browser-bridge", isDaemon = true) {
            try {
                val s = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
                synchronized(this) {
                    if (stopped) { s.close(); return@thread }
                    server = s
                    writeBridgeFile(s.localPort)
                }
                Log.i(TAG, "CL browser bridge on 127.0.0.1:${s.localPort}")
                BridgeServer(token, ::route, { message, error -> Log.w(TAG, message, error) }).serve(s)
            } catch (t: Throwable) {
                Log.w(TAG, "CL browser bridge failed to start", t)
            }
        }
    }

    /** Main thread. Stops the bridge and closes every view; this object is not used again. */
    fun stop() {
        synchronized(this) { stopped = true }
        runCatching { server?.close() }
        server = null
        paths.browserBridge.delete()
        closeAll()
        // Debugging goes off now, also when no view existed (closeView never told the activity).
        lease.end()
        devToolsChanged()
        main.removeCallbacks(recheck)
        root.removeView(layer)
    }

    /** Main thread. Whether cl-helper is using the DevTools bridge right now. */
    val devToolsInUse: Boolean
        get() = !stopped && lease.inUse(SystemClock.uptimeMillis(), views.size)

    private fun devToolsChanged() {
        onDevToolsChanged()
        main.removeCallbacks(recheck)
        lease.recheckIn(SystemClock.uptimeMillis(), views.size)?.let { main.postDelayed(recheck, it + 50) }
    }

    /** Main thread. cl-helper sent a request: it is about to use DevTools. */
    private fun bridgeUsed() {
        lease.touch(SystemClock.uptimeMillis())
        devToolsChanged()
    }

    /**
     * Bridge thread. cl-helper asks DevTools right after /ping or /reset (without retrying), so
     * answer only once the debugging socket takes connections. Same-app connections are allowed.
     */
    private fun waitForDevTools() {
        val address = LocalSocketAddress("webview_devtools_remote_${Process.myPid()}", LocalSocketAddress.Namespace.ABSTRACT)
        val deadline = SystemClock.uptimeMillis() + DEVTOOLS_WAIT_MS
        while (true) {
            try {
                LocalSocket().use { it.connect(address) }
                return
            } catch (_: IOException) {
                if (SystemClock.uptimeMillis() >= deadline) {
                    Log.w(TAG, "WebView debugging socket did not come up")
                    return
                }
                Thread.sleep(50)
            }
        }
    }

    /** Main thread. Every server state; when the server leaves Running, its cl-helper's views go. */
    fun onServerState(state: ServerController.State) {
        if (policy.closeViewsFor(state) && views.isNotEmpty()) {
            Log.i(TAG, "Server left run; closing ${views.size} CL browser view(s)")
            closeAll()
        }
    }

    /** Main thread. Whether the SillyTavern page is on screen (false while the splash or a status screen shows). */
    fun setPageOnScreen(onScreen: Boolean) {
        if (pageOnScreen == onScreen) return
        pageOnScreen = onScreen
        if (!onScreen) shownId?.let { id ->
            hide(id)
            deferredCheck = id
        }
        updateLayer()
        if (onScreen) deferredCheck?.let { id ->
            deferredCheck = null
            if (stillAChallenge(id) && HiddenViewPolicy.mayShowCheck(pageOnScreen, shownId != null)) show(id)
        }
    }

    /** Back while a check is on screen hides it; returns whether it did. */
    fun onBack(): Boolean {
        val id = shownId ?: return false
        hide(id)
        return true
    }

    // ------------------------------------------------------------------ bridge file

    private fun writeBridgeFile(port: Int) {
        val json = JSONObject().put("port", port).put("token", token).put("pid", Process.myPid()).toString()
        val tmp = File(paths.browserBridge.parentFile, paths.browserBridge.name + ".tmp")
        paths.browserBridge.parentFile?.mkdirs()
        tmp.writeText(json)
        tmp.setReadable(false, false)
        tmp.setReadable(true, true)
        if (!tmp.renameTo(paths.browserBridge)) {
            paths.browserBridge.delete()
            tmp.renameTo(paths.browserBridge)
        }
    }

    // ------------------------------------------------------------------ control server

    private fun route(path: String, body: String): BridgeServer.Reply {
        val json = runCatching { JSONObject(body.ifBlank { "{}" }) }.getOrElse { JSONObject() }
        // Every request (the token was checked) means cl-helper is at work: debugging on for a while.
        onMain { bridgeUsed() }
        return when (path) {
            "/ping" -> {
                waitForDevTools()
                reply(200, ok())
            }
            "/create" -> {
                val created = onMain { createView() }
                if (created == null) return reply(503, err("could not create a browser view"))
                waitForDevTools()
                reply(200, ok().put("id", created.first).put("marker", created.second))
            }
            "/close" -> {
                val id = json.optString("id")
                onMain { closeView(id) }
                reply(200, ok())
            }
            "/reset" -> {
                onMain { closeAll() }
                waitForDevTools()
                reply(200, ok())
            }
            else -> reply(404, err("no such route"))
        }
    }

    private fun reply(code: Int, json: JSONObject) = BridgeServer.Reply(code, json.toString())

    private fun ok() = JSONObject().put("ok", true)
    private fun err(message: String) = JSONObject().put("ok", false).put("error", message)

    /** Runs [block] on the main thread; if the main thread is too busy, it is called off (no orphan view). */
    private fun <T> onMain(block: () -> T): T? {
        if (Looper.myLooper() == Looper.getMainLooper()) return runCatching(block).getOrNull()
        return MainCall.run({ main.post(it) }, MAIN_TIMEOUT_MS, { Log.w(TAG, "CL browser bridge action failed", it) }) {
            if (activity.isDestroyed || stopped) null else block()
        }
    }

    // ------------------------------------------------------------------ views

    private fun updateLayer() {
        layer.visibility = if (HiddenViewPolicy.layerVisible(pageOnScreen, layer.childCount)) View.VISIBLE else View.INVISIBLE
    }

    private fun addToLayer(view: WebView) {
        layer.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        updateLayer()
    }

    /** Makes a view; returns its id and the marker cl-helper finds it by. */
    @SuppressLint("SetJavaScriptEnabled")
    private fun createView(): Pair<String, String> {
        // cl-helper keeps at most a warm page and one working page; anything past that leaked.
        while (views.size >= MAX_VIEWS) closeView(views.keys.first())
        val id = (++nextId).toString()
        val view = WebView(activity)
        configureBrowser(activity, view)
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(v: WebView, request: WebResourceRequest): Boolean {
                val scheme = request.url.scheme
                // Stay inside the view for web pages; never hand an intent:// or app link to the system.
                return scheme != "http" && scheme != "https" && scheme != "about" && scheme != "blob" && scheme != "data"
            }

            override fun onRenderProcessGone(v: WebView, detail: RenderProcessGoneDetail): Boolean {
                // The renderer is shared with the SillyTavern page, whose own handler rebuilds the screen.
                main.post { closeView(id) }
                return true
            }
        }
        view.webChromeClient = object : WebChromeClient() {
            override fun onReceivedTitle(v: WebView, title: String?) {
                watchTitle(id, title.orEmpty())
            }
        }
        views[id] = view
        addToLayer(view)
        // cl-helper finds the new view in the DevTools list by this marker, in its address and its title.
        val m = BrowserMarker.of(id)
        view.loadDataWithBaseURL("about:blank#$m", "<!doctype html><title>$m</title>", "text/html", "utf-8", "about:blank#$m")
        return id to m
    }

    private fun closeView(id: String) {
        if (shownId == id) hide(id)
        val view = views.remove(id) ?: return
        titles.remove(id)
        if (deferredCheck == id) deferredCheck = null
        (view.parent as? ViewGroup)?.removeView(view)
        updateLayer()
        view.stopLoading()
        view.destroy()
        if (views.isEmpty()) devToolsChanged()
    }

    /** Closes every hidden view (and a check on screen). Safe from any thread. */
    fun closeAll() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { closeAll() }
            return
        }
        for (id in views.keys.toList()) closeView(id)
        CookieManager.getInstance().flush()
    }

    // ------------------------------------------------------------------ Cloudflare checks

    private fun watchTitle(id: String, title: String) {
        titles[id] = title
        if (CHALLENGE.containsMatchIn(title)) {
            // The usual check clears by itself in a few seconds; only ask for help if it does not.
            main.postDelayed({
                if (!stillAChallenge(id)) return@postDelayed
                if (HiddenViewPolicy.mayShowCheck(pageOnScreen, shownId != null)) show(id)
                else if (!pageOnScreen) deferredCheck = id
            }, CHALLENGE_GRACE_MS)
        } else if (shownId == id) {
            hide(id)
        }
    }

    private fun stillAChallenge(id: String) = views.containsKey(id) && CHALLENGE.containsMatchIn(titles[id].orEmpty())

    private fun show(id: String) {
        val view = views[id] ?: return
        layer.removeView(view)
        updateLayer()
        val bar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.rgb(0x1b, 0x1f, 0x2a))
            val pad = (8 * activity.resources.displayMetrics.density).toInt()
            setPadding(pad * 2, pad, pad, pad)
            addView(TextView(activity).apply {
                text = "JanitorAI wants a quick check for Character Library. Finish it below; this closes by itself."
                setTextColor(Color.WHITE)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(Button(activity).apply {
                text = "Hide"
                setOnClickListener { hide(id) }
            })
        }
        val p = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        root.addView(p, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        panel = p
        shownId = id
    }

    private fun hide(id: String) {
        if (shownId != id) return
        val p = panel
        val view = views[id]
        if (p != null) {
            if (view != null) p.removeView(view)
            root.removeView(p)
        }
        panel = null
        shownId = null
        if (view != null) addToLayer(view)
    }

    companion object {
        private const val TAG = "HiddenBrowsers"
        private const val MAX_VIEWS = 4
        private const val MAIN_TIMEOUT_MS = 10_000L
        private const val DEVTOOLS_WAIT_MS = 3_000L
        private const val CHALLENGE_GRACE_MS = 8_000L
        private val CHALLENGE = Regex("just a moment|checking your browser|attention required|verifying you are human|请稍候", RegexOption.IGNORE_CASE)

        /**
         * Settings shared by the hidden views and the visible JanitorAI window, so a Cloudflare
         * clearance earned in one is honoured in the other (it is tied to the user agent).
         */
        @SuppressLint("SetJavaScriptEnabled")
        fun configureBrowser(activity: Activity, view: WebView) {
            with(view.settings) {
                javaScriptEnabled = true
                domStorageEnabled = true
                @Suppress("DEPRECATION")
                databaseEnabled = true
                mediaPlaybackRequiresUserGesture = true
                setSupportMultipleWindows(false)
                javaScriptCanOpenWindowsAutomatically = false
                allowFileAccess = false
                allowContentAccess = false
                cacheMode = WebSettings.LOAD_DEFAULT
                userAgentString = WebSettings.getDefaultUserAgent(activity)
            }
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
            if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
                // Don't announce the app's package name to janitorai.com on every request.
                WebSettingsCompat.setRequestedWithHeaderOriginAllowList(view.settings, emptySet())
            }
        }
    }
}
