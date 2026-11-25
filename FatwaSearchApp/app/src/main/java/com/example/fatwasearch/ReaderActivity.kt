package com.example.fatwasearch

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONException
import org.json.JSONObject

/** Ek poora fatwa parhne, copy aur share karne ki screen. */
class ReaderActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())

    private var web: WebView? = null
    private lateinit var screen: LinearLayout
    private lateinit var pageBar: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var bodyView: TextView
    private var url = ""
    private var heading = ""
    private var fullText: String? = null
    private var fontSize = 19f
    private var extracting = false

    /** Har nayi loading ka number, taake purane jawab nazar andaz hon. */
    private var generation = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val requested = getIntent().getStringExtra("url")
        if (requested == null || !Site.isFatwa(requested)) {
            finish()
            return
        }
        url = requested
        heading = getIntent().getStringExtra("title") ?: ""
        val pad = Site.dp(this, 10)

        val root = FrameLayout(this)
        root.setFitsSystemWindows(true)

        val browser = WebView(this)
        web = browser
        Site.setup(browser)
        browser.setWebViewClient(PageClient())
        val page = LinearLayout(this)
        page.setOrientation(LinearLayout.VERTICAL)
        pageBar = LinearLayout(this)
        pageBar.addView(
            Site.button(this, "← متن والی سکرین") { showPage(false) },
            LinearLayout.LayoutParams(-1, -2)
        )
        pageBar.setVisibility(View.GONE)
        page.addView(pageBar)
        page.addView(browser, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(page, FrameLayout.LayoutParams(-1, -1))

        screen = LinearLayout(this)
        screen.setOrientation(LinearLayout.VERTICAL)
        screen.setBackgroundColor(0xFFFFFDF7.toInt())
        screen.setClickable(true)
        screen.setLayoutDirection(View.LAYOUT_DIRECTION_RTL)

        val actions = LinearLayout(this)
        add(actions, "کاپی") { withText { Site.copy(this, it) } }
        add(actions, "شیئر") { withText { Site.share(this, it) } }
        add(actions, "لنک") { Site.share(this, url) }
        screen.addView(actions)
        val tools = LinearLayout(this)
        add(tools, "A+") { resize(2f) }
        add(tools, "A−") { resize(-2f) }
        add(tools, "اصل صفحہ") { showPage(true) }
        add(tools, "دوبارہ") { load() }
        screen.addView(tools)

        scroll = ScrollView(this)
        bodyView = TextView(this)
        bodyView.setTextSize(fontSize)
        bodyView.setTextColor(0xFF1A1A1A.toInt())
        bodyView.setTextIsSelectable(true)
        bodyView.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG)
        bodyView.setGravity(Gravity.START)
        bodyView.setLineSpacing(0f, 1.25f)
        bodyView.setPadding(pad * 2, pad, pad * 2, pad * 4)
        scroll.addView(bodyView)
        screen.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        root.addView(screen, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        load()
    }

    private fun add(row: LinearLayout, label: String, action: () -> Unit) {
        val params = LinearLayout.LayoutParams(0, -2, 1f)
        val margin = Site.dp(this, 3)
        params.setMargins(margin, margin, margin, margin)
        row.addView(Site.button(this, label, action), params)
    }

    private fun load() {
        generation++
        handler.removeCallbacksAndMessages(null)
        fullText = null
        extracting = false
        val prefix = if (heading.isEmpty()) "" else "$heading\n\n"
        bodyView.setText(prefix + "فتویٰ لوڈ ہو رہا ہے…")
        web?.loadUrl(url)
        // Page ke tamam ads/scripts ka intezar kiye baghair matn nikalna shuru karein.
        val runId = generation
        handler.postDelayed({ if (runId == generation) startExtracting() }, 2500L)
    }

    private fun startExtracting() {
        if (extracting || fullText != null) return
        extracting = true
        extract(generation, 0)
    }

    private fun extract(runId: Int, attempt: Int) {
        val browser = web ?: return
        if (runId != generation) return
        browser.evaluateJavascript(Site.asset(this, "read.js")) { value ->
            if (runId == generation) {
                val json = Site.decode(value)
                // Page mukammal hone tak (ya 8 second) intezar, taake adha matn na aaye.
                if (json.isNotEmpty() && (browser.getProgress() == 100 || attempt >= 8)) {
                    display(json)
                } else if (attempt < 40) {
                    handler.postDelayed({ extract(runId, attempt + 1) }, 1000L)
                } else {
                    bodyView.setText("متن نہیں نکل سکا۔ \"اصل صفحہ\" دبائیں یا \"دوبارہ\" کوشش کریں۔")
                }
            }
        }
    }

    private fun display(json: String) {
        try {
            val data = JSONObject(json)
            val text = data.getString("title") + "\n\n" + data.getString("body") + "\n\nماخذ: " + url
            fullText = text
            bodyView.setText(text)
            scroll.scrollTo(0, 0)
        } catch (e: JSONException) {
            bodyView.setText("متن نہیں نکل سکا۔ \"اصل صفحہ\" دبائیں۔")
        }
    }

    private fun withText(action: (String) -> Unit) {
        val text = fullText
        if (text == null) {
            Toast.makeText(this, "متن ابھی تیار نہیں", Toast.LENGTH_SHORT).show()
        } else {
            action(text)
        }
    }

    private fun resize(step: Float) {
        fontSize = (fontSize + step).coerceIn(14f, 36f)
        bodyView.setTextSize(fontSize)
    }

    private fun showPage(show: Boolean) {
        screen.setVisibility(if (show) View.GONE else View.VISIBLE)
        pageBar.setVisibility(if (show) View.VISIBLE else View.GONE)
    }

    private inner class PageClient : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val next = request.getUrl().toString()
            if (!Site.isAllowed(next)) return request.isForMainFrame() // doosri websites band
            if (request.isForMainFrame() && Site.isFatwa(next) && next != url &&
                pageBar.getVisibility() == View.VISIBLE
            ) {
                // "متعلقہ فتاویٰ" par click: wahi fatwa isi screen mein khulega.
                url = next
                heading = ""
                getIntent().putExtra("url", next)
                getIntent().removeExtra("title")
                showPage(false)
                load()
                return true
            }
            return false
        }

        override fun onPageFinished(view: WebView, url: String) {
            startExtracting()
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame()) {
                generation++
                handler.removeCallbacksAndMessages(null)
                extracting = true
                bodyView.setText("رابطہ نہیں ہو سکا۔ انٹرنیٹ چیک کر کے \"دوبارہ\" دبائیں۔")
            }
        }
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (web != null && screen.getVisibility() != View.VISIBLE) {
            showPage(false)
        } else {
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        generation++
        handler.removeCallbacksAndMessages(null)
        web?.destroy()
        web = null
        super.onDestroy()
    }
}
