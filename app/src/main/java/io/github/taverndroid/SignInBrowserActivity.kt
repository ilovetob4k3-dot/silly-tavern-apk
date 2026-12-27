package io.github.taverndroid

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding

/**
 * A visible window on one site's own pages ([SignInSites]), sharing cookies and storage with the
 * hidden views Character Library uses. For signing in by hand, or getting past a Cloudflare check,
 * where CL can't sign in itself. Afterwards cl-helper reads what the site kept: JanitorAI's session
 * (CL's "Log in" picks it up), CharacterTavern's session cookie, Chub's token.
 *
 * Opened by App settings (JanitorAI) or by the page through openSiteBrowser; closing it returns
 * [EXTRA_SITE] so the page can be told which window closed.
 */
class SignInBrowserActivity : ComponentActivity() {
    private lateinit var web: WebView
    private lateinit var title: TextView

    private lateinit var site: SignInSites.Site

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        site = SignInSites.forIntent(intent.getStringExtra(EXTRA_SITE))
        // Done, back and a crashed page all end here; the opener learns which window it was
        setResult(RESULT_OK, Intent().putExtra(EXTRA_SITE, site.key))
        val density = resources.displayMetrics.density
        val pad = (8 * density).toInt()

        title = TextView(this).apply {
            setTextColor(Color.WHITE)
            text = "${site.title} (for Character Library)"
            maxLines = 1
        }
        val done = Button(this).apply {
            text = "Done"
            setOnClickListener { finish() }
        }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.rgb(0x1b, 0x1f, 0x2a))
            setPadding(pad * 2, pad, pad, pad)
            addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(done)
        }
        web = WebView(this)
        HiddenBrowsers.configureBrowser(this, web)
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val scheme = request.url.scheme
                return scheme != "http" && scheme != "https" && scheme != "about" && scheme != "blob" && scheme != "data"
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                finish()
                return true
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onReceivedTitle(view: WebView, t: String?) {
                if (!t.isNullOrBlank()) title.text = t
            }
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(0x1b, 0x1f, 0x2a))
            addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        ViewCompat.setOnApplyWindowInsetsListener(layout) { v, insets ->
            val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.updatePadding(top = sys.top, bottom = sys.bottom, left = sys.left, right = sys.right)
            insets
        }
        setContentView(layout)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (web.canGoBack()) web.goBack() else finish()
            }
        })
        if (savedInstanceState == null) web.loadUrl(site.url) else web.restoreState(savedInstanceState)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    override fun onPause() {
        CookieManager.getInstance().flush()
        super.onPause()
    }

    override fun onDestroy() {
        (web.parent as? ViewGroup)?.removeView(web)
        web.destroy()
        super.onDestroy()
    }

    companion object {
        /** Which site ([SignInSites] key), in the opening intent and in the result. */
        const val EXTRA_SITE = "io.github.taverndroid.SIGN_IN_SITE"
    }
}
