package com.example.fatwasearch

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.webkit.WebView
import android.widget.Button
import android.widget.Toast
import org.json.JSONTokener

/** Website se mutaliq mushtarka cheezein. App sirf fatwaqa.com ke pages kholti hai. */
object Site {
    const val SEARCH_URL = "https://www.fatwaqa.com/ur/ai-search"
    val COLOR = 0xFF0B586C.toInt()
    val WHITE = 0xFFFFFFFF.toInt()

    fun isAllowed(url: String?): Boolean {
        if (url == null) return false
        val uri = Uri.parse(url)
        val host = uri.getHost() ?: return false
        return "https".equals(uri.getScheme(), ignoreCase = true) &&
            (host.equals("fatwaqa.com", ignoreCase = true) ||
                host.equals("www.fatwaqa.com", ignoreCase = true))
    }

    /** Sirf ek fatwe ka link: /ur/fatawa/category/naam */
    fun isFatwa(url: String?): Boolean {
        if (url == null || !isAllowed(url)) return false
        val parts = Uri.parse(url).getPathSegments()
        return parts.size >= 4 && parts[1] == "fatawa"
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun setup(web: WebView) {
        val settings = web.getSettings()
        settings.setJavaScriptEnabled(true)
        settings.setDomStorageEnabled(true)
        settings.setAllowFileAccess(false)
        settings.setAllowContentAccess(false)
    }

    fun asset(context: Context, name: String): String =
        context.getAssets().open(name).bufferedReader(Charsets.UTF_8).use { it.readText() }

    /** evaluateJavascript ka jawab JSON hota hai; is se asal string nikalti hai. */
    fun decode(value: String?): String {
        if (value == null) return ""
        return try {
            JSONTokener(value).nextValue() as? String ?: ""
        } catch (e: Exception) {
            ""
        }
    }

    fun copy(context: Context, text: String) {
        try {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("fatwa", text))
            Toast.makeText(context, "کاپی ہو گیا", Toast.LENGTH_SHORT).show()
        } catch (e: RuntimeException) {
            Toast.makeText(context, "کاپی نہیں ہو سکا", Toast.LENGTH_SHORT).show()
        }
    }

    fun share(context: Context, text: String) {
        // Bohat lamba matn Android share mein crash kar sakta hai.
        val safe = if (text.length > 100000) text.take(100000) + "…" else text
        val send = Intent(Intent.ACTION_SEND)
        send.setType("text/plain")
        send.putExtra(Intent.EXTRA_TEXT, safe)
        context.startActivity(Intent.createChooser(send, "شیئر کریں"))
    }

    fun dp(context: Context, value: Int): Int =
        Math.round(value * context.getResources().getDisplayMetrics().density)

    fun box(context: Context, fill: Int, stroke: Int): GradientDrawable {
        val shape = GradientDrawable()
        shape.setColor(fill)
        shape.setCornerRadius(dp(context, 10).toFloat())
        shape.setStroke(dp(context, 1), stroke)
        return shape
    }

    fun button(context: Context, label: String, action: () -> Unit): Button {
        val button = Button(context)
        button.setText(label)
        button.setAllCaps(false)
        button.setTextSize(14f)
        button.setTextColor(WHITE)
        button.setBackground(box(context, COLOR, COLOR))
        button.setMinWidth(0)
        button.setMinimumWidth(0)
        button.setPadding(dp(context, 6), 0, dp(context, 6), 0)
        button.setOnClickListener { action() }
        return button
    }
}
