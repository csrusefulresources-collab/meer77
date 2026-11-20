package com.banjameri.aankhein

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.quicksettings.TileService
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.*
import java.io.IOException

class BJAccessibilityService : AccessibilityService() {
    companion object { @Volatile var instance: BJAccessibilityService? = null }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main + CoroutineExceptionHandler { _, t ->
        CrashLog.save(applicationContext, t)
    })
    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var cfg: Map<String, String> = emptyMap()
    private var longFired = false
    private var pending: Runnable? = null
    private val lastUp = HashMap<Int, Long>()

    override fun onServiceConnected() {
        instance = this
        scope.launch { Settings(this@BJAccessibilityService).all().collect { cfg = it } }
    }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() { Speaker.stop() }
    override fun onDestroy() { instance = null; scope.cancel(); super.onDestroy() }

    private fun act(name: String) = GestureAction.from(cfg[name])

    override fun onKeyEvent(e: KeyEvent): Boolean {
        val code = e.keyCode
        if (code != KeyEvent.KEYCODE_VOLUME_UP && code != KeyEvent.KEYCODE_VOLUME_DOWN) return false
        if (cfg["gestures_on"] != "true") return false
        val p = if (code == KeyEvent.KEYCODE_VOLUME_UP) "up" else "down"
        val longA = act("${p}_long"); val dblA = act("${p}_double")
        val longMs = (cfg["long_ms"]?.toLongOrNull() ?: 700L)
        when (e.action) {
            KeyEvent.ACTION_DOWN -> {
                if (e.repeatCount > 0) return longFired || longA != GestureAction.NONE
                longFired = false
                val now = SystemClock.uptimeMillis()
                if (dblA != GestureAction.NONE && now - (lastUp[code] ?: 0L) < 450L) {
                    lastUp[code] = 0L; longFired = true; fire(dblA); return true
                }
                if (longA != GestureAction.NONE) {
                    pending = Runnable { longFired = true; fire(longA) }.also { handler.postDelayed(it, longMs) }
                }
                return false
            }
            KeyEvent.ACTION_UP -> {
                pending?.let { handler.removeCallbacks(it) }; pending = null
                val consumed = longFired
                if (!consumed) lastUp[code] = SystemClock.uptimeMillis()
                longFired = false
                return consumed
            }
        }
        return false
    }

    private fun fire(a: GestureAction) {
        if (cfg["haptic"] != "false") haptic(this)
        ActionRunner.run(this, a)
    }
}

class DescribeTile : TileService() {
    override fun onClick() { ActionRunner.run(this, GestureAction.DESCRIBE_SCREEN) }
}

object ActionRunner {
    @Volatile private var appRef: android.content.Context? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main + CoroutineExceptionHandler { _, t ->
        appRef?.let { CrashLog.save(it, t) }
        AppState.status.value = "Error: ${t.message ?: t.javaClass.simpleName}"
    })

    fun run(ctx: android.content.Context, a: GestureAction) {
        val app = ctx.applicationContext
        appRef = app
        scope.launch {
            val s = Settings(app)
            when (a) {
                GestureAction.NONE -> {}
                GestureAction.OPEN_CHAT -> open(app, "chat")
                GestureAction.OCR -> open(app, "ocr")
                GestureAction.DESCRIBE_IMAGE -> open(app, "ocr")
                GestureAction.REPEAT_LAST -> speakWithSettings(app, AppState.last.value.ifBlank { "Nothing to repeat yet." })
                GestureAction.TTS_TOGGLE ->
                    if (Speaker.speaking) Speaker.stop()
                    else speakWithSettings(app, AppState.last.value.ifBlank { "Nothing to read yet." })
                else -> screenAction(app, s, a)
            }
        }
    }

    private fun open(app: android.content.Context, route: String) {
        try {
            app.startActivity(Intent(app, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP).putExtra("route", route))
        } catch (e: Exception) { AppState.status.value = "Could not open the app from here: ${e.message}" }
    }

    private suspend fun screenAction(app: android.content.Context, s: Settings, a: GestureAction) {
        val svc = BJAccessibilityService.instance
        if (svc == null) { speakWithSettings(app, "The accessibility service is not enabled. Enable it in Android Accessibility settings."); return }
        val root = svc.rootInActiveWindow ?: svc.windows.firstOrNull { it.isActive }?.root
        if (root == null) { speakWithSettings(app, "Screen content is not available. Some screens block accessibility access."); return }
        val lang = s.get("ai_lang", "English")
        val (data, task) = when (a) {
            GestureAction.READ -> { val t = ScreenReader.readableText(root); speakWithSettings(app, t.ifBlank { "No readable text found." }); AppState.last.value = t; return }
            GestureAction.FOCUSED -> {
                val f = ScreenReader.focused(root)
                if (f == null) { speakWithSettings(app, "No item is currently focused."); return }
                ScreenReader.describeNode(f) to "Describe this single focused item: its text, role, state, likely purpose and available actions."
            }
            GestureAction.UNLABELED -> {
                val u = ScreenReader.unlabeled(root)
                if (u.isBlank()) { speakWithSettings(app, "No unlabeled interactive elements found."); return }
                u to "These interactive elements have no accessibility label. For each, say its likely purpose using id, class, position and nearby text. Say clearly when you are guessing."
            }
            GestureAction.ANALYZE -> ScreenReader.tree(root) to "Analyze this screen in depth, organised into short sections: overview, main content, navigation, interactive controls, state and warnings."
            GestureAction.NAVIGATION -> ScreenReader.tree(root) to "Explain the navigation options and actions available on this screen and how a TalkBack user would reach them."
            else -> ScreenReader.tree(root) to "Describe this screen in detail: layout, visible text, headings, buttons, icons and controls."
        }
        val p = ProviderRepo.active(s)
        if (p == null) { speakWithSettings(app, "No AI provider is configured. Add one in Settings."); return }
        speakWithSettings(app, "Analyzing.")
        try {
            val sys = "You help blind users. You receive an Android accessibility tree, not a screenshot. " +
                "Only describe what the data supports; never claim to see content that is not in it. ${Langs.instruction(lang)}"
            val reply = AiClient.chat(p, p.chatModel, listOf(Msg("system", sys), Msg("user", "$task\n\n$data")))
            AppState.last.value = reply
            speakWithSettings(app, reply)
        } catch (e: CancellationException) { throw e
        } catch (e: Exception) { speakWithSettings(app, "AI request failed. ${e.message?.take(120) ?: ""}") }
    }
}
