package com.example.fatwasearch

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

private const val MAX_SECONDS = 60
private const val QUIET_SECONDS = 8

class MainActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private val results = LinkedHashMap<String, JSONObject>()

    /** Peeche chhupa hua browser jo website ka asal AI Search chalata hai. */
    private lateinit var engine: WebView
    private lateinit var screen: LinearLayout
    private lateinit var resultList: LinearLayout
    private lateinit var siteBar: LinearLayout
    private lateinit var input: EditText
    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private lateinit var moreButton: Button
    private lateinit var shareAllButton: Button
    private lateinit var siteButton: Button

    private var pendingQuery: String? = null
    private var pageStarted = false
    private var pageReady = false
    private var pageFailed = false
    private var generation = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = FrameLayout(this)
        root.setFitsSystemWindows(true)

        engine = WebView(this)
        Site.setup(engine)
        engine.setWebViewClient(EngineClient())

        val web = column()
        siteBar = LinearLayout(this)
        siteBar.addView(
            Site.button(this, "← نتائج والی سکرین") { showSite(false) },
            LinearLayout.LayoutParams(-1, -2)
        )
        siteBar.setVisibility(View.GONE)
        web.addView(siteBar)
        web.addView(engine, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(web, FrameLayout.LayoutParams(-1, -1))

        root.addView(buildScreen(), FrameLayout.LayoutParams(-1, -1))
        setContentView(root)

        if (savedInstanceState != null) {
            input.setText(savedInstanceState.getString("query", ""))
            if (merge(savedInstanceState.getString("results", "[]"))) {
                status.setText("کل نتائج: ${results.size}")
                siteButton.setVisibility(View.VISIBLE)
            }
        }
    }

    private fun buildScreen(): View {
        val pad = Site.dp(this, 12)
        screen = column()
        screen.setBackgroundColor(0xFFF3F6F7.toInt())
        screen.setClickable(true)
        screen.setLayoutDirection(View.LAYOUT_DIRECTION_RTL)

        val heading = TextView(this)
        heading.setText("فتویٰ سرچ\nماخذ: fatwaqa.com")
        heading.setTextColor(Site.WHITE)
        heading.setBackgroundColor(Site.COLOR)
        heading.setTextSize(20f)
        heading.setGravity(Gravity.CENTER)
        heading.setPadding(pad, pad, pad, pad)
        screen.addView(heading)

        input = EditText(this)
        input.setHint("اپنا سوال یہاں لکھیں…")
        input.setTextSize(18f)
        input.setInputType(InputType.TYPE_CLASS_TEXT)
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH)
        input.setBackground(Site.box(this, Site.WHITE, Site.COLOR))
        input.setPadding(pad, pad, pad, pad)
        input.setOnEditorActionListener { _, _, _ ->
            search()
            true
        }
        screen.addView(input, margins(pad))

        screen.addView(Site.button(this, "بھیجیں / تلاش کریں") { search() }, margins(pad))

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        progress.setIndeterminate(true)
        progress.setVisibility(View.GONE)
        screen.addView(progress, margins(pad))

        status = TextView(this)
        status.setTextSize(15f)
        status.setGravity(Gravity.CENTER)
        status.setTextColor(0xFF333333.toInt())
        screen.addView(status, margins(pad))

        val scroll = ScrollView(this)
        val content = column()
        resultList = column()
        content.addView(resultList)
        moreButton = Site.button(this, "مزید نتائج لائیں") { loadMore() }
        moreButton.setVisibility(View.GONE)
        content.addView(moreButton, margins(pad))
        shareAllButton = Site.button(this, "تمام نتائج کی فہرست شیئر کریں") { shareAll() }
        shareAllButton.setVisibility(View.GONE)
        content.addView(shareAllButton, margins(pad))
        scroll.addView(content)
        screen.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        siteButton = Site.button(this, "ویب سائٹ کا اصل جواب دیکھیں") { showSite(true) }
        siteButton.setVisibility(View.GONE)
        screen.addView(siteButton, margins(pad))
        return screen
    }

    private fun column(): LinearLayout {
        val layout = LinearLayout(this)
        layout.setOrientation(LinearLayout.VERTICAL)
        return layout
    }

    private fun margins(side: Int): LinearLayout.LayoutParams {
        val params = LinearLayout.LayoutParams(-1, -2)
        params.setMargins(side, side / 2, side, 0)
        return params
    }

    private fun search() {
        val query = input.getText().toString().trim()
        if (query.isEmpty()) {
            status.setText("پہلے سوال لکھیں۔")
            return
        }
        val keyboard = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        keyboard.hideSoftInputFromWindow(input.getWindowToken(), 0)

        generation++
        handler.removeCallbacksAndMessages(null)
        results.clear()
        resultList.removeAllViews()
        moreButton.setVisibility(View.GONE)
        shareAllButton.setVisibility(View.GONE)
        siteButton.setVisibility(View.VISIBLE)
        progress.setVisibility(View.VISIBLE)
        status.setText("ویب سائٹ پر تلاش ہو رہی ہے…")

        pendingQuery = query
        pageStarted = false
        pageReady = false
        pageFailed = false
        // Har sawal ke liye page naye sire se, taake purane nataij shamil na hon.
        engine.stopLoading()
        engine.loadUrl(Site.SEARCH_URL)

        val runId = generation
        handler.postDelayed({
            if (runId == generation && pendingQuery != null && !pageReady) {
                fail("ویب سائٹ لوڈ نہیں ہوئی۔ انٹرنیٹ چیک کر کے دوبارہ کوشش کریں۔")
            }
        }, MAX_SECONDS * 1000L)
    }

    private inner class EngineClient : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val url = request.getUrl().toString()
            if (!Site.isAllowed(url)) return request.isForMainFrame() // doosri websites band
            if (request.isForMainFrame() && Site.isFatwa(url)) {
                openFatwa(url, "")
                return true
            }
            return false
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            if (url != "about:blank" && !Site.isAllowed(url)) {
                view.stopLoading()
                fail("دوسری ویب سائٹ کا لنک روک دیا گیا۔")
            } else if (Site.isAllowed(url)) {
                pageStarted = true
            }
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (pendingQuery == null || !pageStarted || pageReady || pageFailed || !Site.isAllowed(url)) return
            pageReady = true
            val runId = generation
            // Page ke apne scripts ko tayyar hone ka waqt dein.
            handler.postDelayed({ submit(runId, 0) }, 1500L)
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame() && pendingQuery != null) {
                pageFailed = true
                fail("رابطہ نہیں ہو سکا۔ انٹرنیٹ چیک کر کے دوبارہ کوشش کریں۔")
            }
        }
    }

    private fun submit(runId: Int, attempt: Int) {
        val query = pendingQuery
        if (runId != generation || query == null) return
        val script = Site.asset(this, "search.js").replace("__QUERY__", JSONObject.quote(query))
        engine.evaluateJavascript(script) { value ->
            if (runId == generation) {
                val how = Site.decode(value)
                if (how.isEmpty() || how == "no-input") {
                    if (attempt < 5) {
                        handler.postDelayed({ submit(runId, attempt + 1) }, 1500L)
                    } else {
                        fail("سرچ باکس خودکار طور پر نہیں ملا۔ نیچے والے بٹن سے ویب سائٹ کھول کر تلاش کریں۔")
                    }
                } else {
                    handler.postDelayed({ poll(runId, 0, 0) }, 1000L)
                }
            }
        }
    }

    /** Har second dekhta hai ke naye nataij aaye ya nahi. */
    private fun poll(runId: Int, seconds: Int, quiet: Int) {
        if (runId != generation) return
        engine.evaluateJavascript(Site.asset(this, "collect.js")) { value ->
            if (runId == generation) {
                val changed = merge(Site.decode(value))
                val nowQuiet = if (changed) 0 else quiet + 1
                if (results.isNotEmpty() && nowQuiet >= QUIET_SECONDS) {
                    finishSearch()
                } else if (seconds >= MAX_SECONDS) {
                    if (results.isEmpty()) {
                        fail("کوئی نتیجہ نہیں ملا۔ نیچے والے بٹن سے ویب سائٹ کا جواب دیکھیں۔")
                    } else {
                        finishSearch()
                    }
                } else {
                    handler.postDelayed({ poll(runId, seconds + 1, nowQuiet) }, 1000L)
                }
            }
        }
    }

    /** Naye nataij fehrist mein shamil karta hai; kuch naya aaya to true. */
    private fun merge(json: String?): Boolean {
        if (json.isNullOrEmpty()) return false
        var changed = false
        try {
            val array = JSONArray(json)
            for (i in 0 until array.length()) {
                val item = array.getJSONObject(i)
                val url = item.getString("url")
                if (!Site.isFatwa(url) || results.containsKey(url)) continue
                results[url] = item
                addCard(results.size, item)
                changed = true
            }
        } catch (e: JSONException) {
            return changed
        }
        if (changed) {
            status.setText("نتائج: ${results.size}")
            shareAllButton.setVisibility(View.VISIBLE)
        }
        return changed
    }

    private fun finishSearch() {
        pendingQuery = null
        progress.setVisibility(View.GONE)
        status.setText("کل نتائج: ${results.size}")
        moreButton.setVisibility(View.VISIBLE)
        shareAllButton.setVisibility(View.VISIBLE)
    }

    private fun fail(message: String) {
        generation++
        handler.removeCallbacksAndMessages(null)
        pendingQuery = null
        progress.setVisibility(View.GONE)
        status.setText(message)
        siteButton.setVisibility(View.VISIBLE)
    }

    private fun loadMore() {
        moreButton.setVisibility(View.GONE)
        progress.setVisibility(View.VISIBLE)
        status.setText("مزید نتائج دیکھے جا رہے ہیں…")
        val runId = ++generation
        engine.evaluateJavascript(Site.asset(this, "more.js")) {
            handler.postDelayed({ poll(runId, MAX_SECONDS - 12, 0) }, 1000L)
        }
    }

    private fun addCard(number: Int, item: JSONObject) {
        val url = item.optString("url")
        val heading = item.optString("title")
        val snippet = item.optString("snippet")
        val pad = Site.dp(this, 12)

        val card = column()
        card.setBackground(Site.box(this, Site.WHITE, 0xFFD5E0E3.toInt()))
        card.setPadding(pad, pad, pad, pad)

        val titleView = TextView(this)
        titleView.setText("$number. $heading")
        titleView.setTextSize(18f)
        titleView.setTextColor(Site.COLOR)
        titleView.setOnClickListener { openFatwa(url, heading) }
        card.addView(titleView)

        if (snippet.isNotEmpty()) {
            val snippetView = TextView(this)
            snippetView.setText(snippet)
            snippetView.setTextSize(14f)
            snippetView.setTextColor(0xFF444444.toInt())
            snippetView.setTextIsSelectable(true)
            card.addView(snippetView)
        }

        val shared = "$heading\n$url"
        val row = LinearLayout(this)
        addToRow(row, Site.button(this, "پورا پڑھیں") { openFatwa(url, heading) })
        addToRow(row, Site.button(this, "لنک کاپی") { Site.copy(this, shared) })
        addToRow(row, Site.button(this, "شیئر") { Site.share(this, shared) })
        card.addView(row)

        resultList.addView(card, margins(pad))
    }

    private fun addToRow(row: LinearLayout, view: View) {
        val params = LinearLayout.LayoutParams(0, -2, 1f)
        val margin = Site.dp(this, 3)
        params.setMargins(margin, margin * 2, margin, 0)
        row.addView(view, params)
    }

    private fun shareAll() {
        val text = results.values.withIndex().joinToString("\n\n") { (index, item) ->
            "${index + 1}. ${item.optString("title")}\n${item.optString("url")}"
        }
        Site.share(this, text)
    }

    private fun openFatwa(url: String, heading: String) {
        if (!Site.isFatwa(url)) return
        val next = Intent(this, ReaderActivity::class.java)
        next.putExtra("url", url)
        next.putExtra("title", heading)
        startActivity(next)
    }

    private fun showSite(show: Boolean) {
        screen.setVisibility(if (show) View.GONE else View.VISIBLE)
        siteBar.setVisibility(if (show) View.VISIBLE else View.GONE)
        if (!show && engine.getUrl() != null && pendingQuery == null) {
            // Website par haath se ki gayi search ke nataij bhi list mein le aao.
            engine.evaluateJavascript(Site.asset(this, "collect.js")) { value ->
                if (merge(Site.decode(value))) moreButton.setVisibility(View.VISIBLE)
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("query", input.getText().toString())
        val saved = JSONArray()
        for (item in results.values) saved.put(item)
        outState.putString("results", saved.toString())
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (screen.getVisibility() != View.VISIBLE) {
            showSite(false)
        } else {
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        generation++
        handler.removeCallbacksAndMessages(null)
        engine.destroy()
        super.onDestroy()
    }
}
