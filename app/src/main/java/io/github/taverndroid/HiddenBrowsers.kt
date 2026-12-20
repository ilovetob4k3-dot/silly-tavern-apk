package io.github.taverndroid

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import android.view.Gravity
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
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Hidden WebViews that Character Library's cl-helper drives, so JanitorAI works on the phone the
 * way Glaze does it: requests run inside a real browser page, which is what Cloudflare accepts.
 *
 * How the two halves meet:
 *  - This class answers a tiny HTTP control server on 127.0.0.1 (random port, random token) with
 *    /create, /close, /reset and /ping, and writes port, token and our pid to [StPaths.browserBridge].
 *    The server process gets that file's path as JIUGUAN_WEBVIEW_CONTROL.
 *  - Every WebView in the app is debuggable while the CL browser switch is on. Android serves the
 *    DevTools protocol for them on the abstract socket webview_devtools_remote_<pid>, and accepts
 *    only this app's own processes (and adb). cl-helper's jiuguan-webview.js talks to the views
 *    there; a new view is found by the marker in its about:blank#jiuguan-<id> address.
 *
 * The views sit behind the SillyTavern page, so they render like a foreground tab. When Cloudflare
 * stops at an interactive check that does not clear by itself, the view is shown with a bar on top
 * so the person can finish it, and it hides itself again once the page moves on.
 */
class HiddenBrowsers(
    private val activity: Activity,
    private val root: FrameLayout,
    private val paths: StPaths,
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
                acceptLoop(s)
            } catch (e: Exception) {
                Log.w(TAG, "CL browser bridge failed to start", e)
            }
        }
    }

    fun stop() {
        synchronized(this) { stopped = true }
        runCatching { server?.close() }
        server = null
        paths.browserBridge.delete()
        closeAll()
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

    private fun acceptLoop(s: ServerSocket) {
        while (!s.isClosed) {
            val client = try { s.accept() } catch (_: Exception) { break }
            thread(name = "cl-browser-req", isDaemon = true) { client.use { handle(it) } }
        }
    }

    private fun handle(sock: Socket) {
        sock.soTimeout = 20_000
        val input = BufferedInputStream(sock.getInputStream())
        val head = readHead(input) ?: return respond(sock, 400, err("bad request"))
        val lines = head.split("\r\n")
        val parts = lines.first().split(" ")
        if (parts.size < 2) return respond(sock, 400, err("bad request"))
        val method = parts[0]
        val path = parts[1].substringBefore('?')
        val headers = lines.drop(1).mapNotNull { line ->
            val i = line.indexOf(':')
            if (i <= 0) null else line.substring(0, i).trim().lowercase() to line.substring(i + 1).trim()
        }.toMap()

        val auth = headers["authorization"].orEmpty()
        val expected = "Bearer $token"
        if (!MessageDigest.isEqual(auth.toByteArray(), expected.toByteArray())) {
            return respond(sock, 401, err("bad token"))
        }
        if (method != "POST") return respond(sock, 405, err("POST only"))

        val length = headers["content-length"]?.toIntOrNull() ?: 0
        if (length !in 0..MAX_BODY) return respond(sock, 413, err("body too large"))
        val body = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(body, read, length - read)
            if (n < 0) break
            read += n
        }
        val json = runCatching { JSONObject(String(body, 0, read, Charsets.UTF_8).ifBlank { "{}" }) }.getOrElse { JSONObject() }

        when (path) {
            "/ping" -> respond(sock, 200, ok())
            "/create" -> {
                val created = onMain { createView() }
                if (created == null) respond(sock, 503, err("could not create a browser view"))
                else respond(sock, 200, ok().put("id", created).put("marker", marker(created)))
            }
            "/close" -> {
                val id = json.optString("id")
                onMain { closeView(id) }
                respond(sock, 200, ok())
            }
            "/reset" -> {
                onMain { closeAll() }
                respond(sock, 200, ok())
            }
            else -> respond(sock, 404, err("no such route"))
        }
    }

    private fun readHead(input: BufferedInputStream): String? {
        val out = ByteArrayOutputStream()
        var matched = 0
        val end = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte())
        while (out.size() < MAX_HEAD) {
            val b = input.read()
            if (b < 0) return null
            out.write(b)
            matched = if (b.toByte() == end[matched]) matched + 1 else if (b.toByte() == end[0]) 1 else 0
            if (matched == 4) return out.toString(Charsets.ISO_8859_1.name()).dropLast(4)
        }
        return null
    }

    private fun respond(sock: Socket, code: Int, json: JSONObject) {
        val bytes = json.toString().toByteArray(Charsets.UTF_8)
        val status = when (code) { 200 -> "OK"; 401 -> "Unauthorized"; 404 -> "Not Found"; else -> "Error" }
        val out = sock.getOutputStream()
        out.write(("HTTP/1.1 $code $status\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\n" +
            "Connection: close\r\n\r\n").toByteArray(Charsets.ISO_8859_1))
        out.write(bytes)
        out.flush()
    }

    private fun ok() = JSONObject().put("ok", true)
    private fun err(message: String) = JSONObject().put("ok", false).put("error", message)

    private fun <T> onMain(block: () -> T): T? {
        if (Looper.myLooper() == Looper.getMainLooper()) return runCatching(block).getOrNull()
        var result: T? = null
        val latch = CountDownLatch(1)
        main.post {
            try {
                if (!activity.isDestroyed) result = block()
            } catch (e: Exception) {
                Log.w(TAG, "CL browser bridge action failed", e)
            } finally {
                latch.countDown()
            }
        }
        latch.await(10, TimeUnit.SECONDS)
        return result
    }

    // ------------------------------------------------------------------ views

    private fun marker(id: String) = "jiuguan-$id"

    @SuppressLint("SetJavaScriptEnabled")
    private fun createView(): String {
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
        root.addView(view, 0, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        views[id] = view
        // cl-helper finds the new view in the DevTools list by this marker, in its address and its title.
        val m = marker(id)
        view.loadDataWithBaseURL("about:blank#$m", "<!doctype html><title>$m</title>", "text/html", "utf-8", "about:blank#$m")
        return id
    }

    private fun closeView(id: String) {
        if (shownId == id) hide(id)
        val view = views.remove(id) ?: return
        titles.remove(id)
        (view.parent as? ViewGroup)?.removeView(view)
        view.stopLoading()
        view.destroy()
    }

    private fun closeAll() {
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
                if (views.containsKey(id) && CHALLENGE.containsMatchIn(titles[id].orEmpty()) && shownId == null) show(id)
            }, CHALLENGE_GRACE_MS)
        } else if (shownId == id) {
            hide(id)
        }
    }

    private fun show(id: String) {
        val view = views[id] ?: return
        root.removeView(view)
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
        if (view != null) {
            root.addView(view, 0, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        panel = null
        shownId = null
    }

    companion object {
        private const val TAG = "HiddenBrowsers"
        private const val MAX_VIEWS = 4
        private const val MAX_HEAD = 8 * 1024
        private const val MAX_BODY = 4 * 1024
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
