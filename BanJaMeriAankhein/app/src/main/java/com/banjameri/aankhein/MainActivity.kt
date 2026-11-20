package com.banjameri.aankhein

import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings as AndroidSettings
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID

class MainVM(private val app: Application) : AndroidViewModel(app) {
    val settings = Settings(app)
    val cfg: StateFlow<Map<String, String>> =
        settings.all().catch { emit(emptyMap()) }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())
    fun cv(k: String, def: String): String = cfg.value[k] ?: def

    // navigation
    val stack = mutableStateListOf("home")
    val route: String get() = stack.last()
    fun go(r: String) { if (stack.last() != r) stack.add(r) }
    fun back() { if (stack.size > 1) stack.removeAt(stack.lastIndex) }
    fun home() { stack.clear(); stack.add("home") }

    // general state
    val providers = MutableStateFlow<List<Provider>>(emptyList())
    val activeId = MutableStateFlow("")
    val chat = mutableStateListOf<Msg>()
    var busy by mutableStateOf(false)
    var serviceOn by mutableStateOf(false)
    var crashPending by mutableStateOf(false)
    val keyLog = mutableStateListOf<String>()
    private var job: Job? = null

    private val eh = CoroutineExceptionHandler { _, t ->
        CrashLog.save(app, t)
        crashPending = true
        busy = false
        AppState.status.value = "Something went wrong: ${t.message ?: t.javaClass.simpleName}"
    }

    // provider draft (edit screen) and model picker state
    var dId by mutableStateOf(""); var dName by mutableStateOf(""); var dUrl by mutableStateOf("")
    var dKey by mutableStateOf(""); var dChat by mutableStateOf(""); var dVision by mutableStateOf("")
    val models = mutableStateListOf<String>()
    var modelsLoading by mutableStateOf(false)
    var modelFilter by mutableStateOf("")
    var modelTarget by mutableStateOf("chat")
    var visionOnly by mutableStateOf(false)
    val presets = listOf(
        Triple("OpenRouter", "https://openrouter.ai/api/v1", "Get a key at openrouter.ai/keys"),
        Triple("Groq", "https://api.groq.com/openai/v1", "Get a key at console.groq.com/keys"),
        Triple("Google Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", "Get a key at aistudio.google.com/apikey"),
        Triple("OpenAI", "https://api.openai.com/v1", "Get a key at platform.openai.com/api-keys")
    )

    init {
        crashPending = CrashLog.read(app) != null
        refreshService()
        viewModelScope.launch(eh) { reload() }
    }

    suspend fun reload() {
        providers.value = ProviderRepo.load(settings)
        activeId.value = settings.get("active", "")
    }
    fun refreshService() { serviceOn = BJAccessibilityService.instance != null || isServiceEnabled(app) }
    fun status(t: String) { AppState.status.value = t }
    fun put(k: String, v: String) { viewModelScope.launch(eh) { settings.put(k, v) } }

    fun step(key: String, def: Float, delta: Float, min: Float, max: Float) {
        val cur = cv(key, def.toString()).toFloatOrNull() ?: def
        val n = (cur + delta).coerceIn(min, max)
        put(key, String.format(Locale.US, "%.1f", n))
    }
    fun stepInt(key: String, def: Int, delta: Int, min: Int, max: Int) {
        val cur = cv(key, def.toString()).toIntOrNull() ?: def
        put(key, (cur + delta).coerceIn(min, max).toString())
    }

    val gestureKeys = listOf("up_long", "up_double", "down_long", "down_double")
    fun setGesture(k: String, a: GestureAction) {
        val clash = a != GestureAction.NONE && gestureKeys.any { it != k && GestureAction.from(cfg.value[it]) == a }
        if (clash) status("${a.label} is already used by another gesture. Choose a different action.")
        else { put(k, a.name); status("Saved: ${a.label}.") }
    }

    // ---- providers ----
    fun startNew(name: String, url: String) {
        dId = UUID.randomUUID().toString(); dName = name; dUrl = url; dKey = ""; dChat = ""; dVision = ""
        models.clear(); modelFilter = ""; go("prov_edit")
    }
    fun startEdit(p: Provider) {
        dId = p.id; dName = p.name; dUrl = p.baseUrl; dKey = p.apiKey; dChat = p.chatModel; dVision = p.visionModel
        models.clear(); modelFilter = ""; go("prov_edit")
    }
    private fun draft(): Provider {
        if (dId.isBlank()) dId = UUID.randomUUID().toString()
        return Provider(dId, dName.trim().ifBlank { "Provider" }, AiClient.normalizeUrl(dUrl), dKey.trim(), dChat, dVision)
    }
    private suspend fun persist(p: Provider) {
        ProviderRepo.save(settings, providers.value.filter { it.id != p.id } + p)
        if (activeId.value.isBlank() || providers.value.isEmpty()) settings.put("active", p.id)
        reload()
    }
    fun saveDraft(next: String? = null) {
        val p = draft()
        if (p.baseUrl.isBlank()) { status("Enter the Base URL first."); return }
        if (p.apiKey.isBlank()) { status("Enter the API key first."); return }
        viewModelScope.launch(eh) {
            try {
                persist(p); status("Saved ${p.name}.")
                if (next != null) go(next)
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) {
                CrashLog.save(app, e); crashPending = true
                status("Could not save securely: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }
    fun deleteProvider(id: String) = viewModelScope.launch(eh) {
        ProviderRepo.save(settings, providers.value.filter { it.id != id })
        if (activeId.value == id) settings.put("active", "")
        reload(); status("Provider deleted.")
    }
    fun setActive(id: String) = viewModelScope.launch(eh) { settings.put("active", id); reload(); status("Active provider changed.") }

    fun testConnection() {
        val p = draft()
        viewModelScope.launch(eh) { status("Testing connection..."); status(AiClient.test(p)) }
    }
    fun testChatModel() {
        val p = draft()
        if (p.chatModel.isBlank()) { status("Choose a chat model first."); return }
        viewModelScope.launch(eh) {
            status("Testing the chat model...")
            try {
                val r = AiClient.chat(p, p.chatModel, listOf(Msg("user", "Reply with the single word OK.")))
                status("Chat model works. It replied: ${r.take(60)}")
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { status("Chat model test failed: ${e.message}") }
        }
    }
    fun loadModels() {
        val p = draft()
        if (p.baseUrl.isBlank() || p.apiKey.isBlank()) { status("Enter the Base URL and API key first."); return }
        modelsLoading = true; status("Loading models...")
        viewModelScope.launch(eh) {
            try {
                val m = AiClient.listModels(p)
                models.clear(); models.addAll(m)
                status("${m.size} models loaded. Tap a model to select it.")
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { status("Could not load models: ${e.message}")
            } finally { modelsLoading = false }
        }
    }
    fun pickModel(m: String) {
        if (modelTarget == "chat") dChat = m else dVision = m
        val p = draft()
        viewModelScope.launch(eh) {
            try { persist(p); status(if (modelTarget == "chat") "Chat model set to $m." else "Vision model set to $m.") }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { status("Could not save: ${e.message}") }
        }
    }

    // ---- chat ----
    private suspend fun sys(): Msg {
        val lang = settings.get("ai_lang", "English")
        val custom = settings.get("system_prompt", DEFAULT_PROMPT)
        return Msg("system", "$custom ${Langs.instruction(lang)}")
    }
    fun send(text: String) {
        if (text.isBlank() || busy) return
        chat.add(Msg("user", text)); generate()
    }
    fun regenerate() {
        if (busy) return
        val l = chat.lastOrNull()?.role
        if (l == "assistant" || l == "error") chat.removeAt(chat.lastIndex)
        if (chat.lastOrNull()?.role == "user") generate()
    }
    private fun generate() {
        busy = true
        status("Waiting for the AI...")
        job = viewModelScope.launch(eh) {
            try {
                val p = ProviderRepo.active(settings) ?: throw IllegalStateException("No AI provider is set up. Open Settings, AI providers.")
                if (p.chatModel.isBlank()) throw IllegalStateException("No chat model selected. Open Settings, AI providers, Choose models.")
                val history = chat.filter { it.role == "user" || it.role == "assistant" }
                val reply = AiClient.chat(p, p.chatModel, listOf(sys()) + history)
                chat.add(Msg("assistant", reply)); AppState.last.value = reply
                status("New reply received.")
                if (cv("auto_speak", "false") == "true") speakWithSettings(app, reply)
            } catch (e: CancellationException) {
                chat.add(Msg("error", "Stopped.")); status("Stopped.")
            } catch (e: Exception) {
                val m = e.message ?: "Request failed"
                chat.add(Msg("error", m)); status("Error: $m")
            } finally { busy = false }
        }
    }
    fun stop() { job?.cancel() }
    fun newChat() { job?.cancel(); chat.clear(); status("Started a new conversation.") }

    // ---- images ----
    fun ocrAi(b64: String, prompt: String, done: (String) -> Unit) {
        if (prompt.isBlank()) { status("Write a prompt first."); return }
        status("Analyzing the image...")
        viewModelScope.launch(eh) {
            try {
                val p = ProviderRepo.active(settings) ?: throw IllegalStateException("No AI provider is set up.")
                val lang = settings.get("ai_lang", "English")
                val r = AiClient.chat(p, p.visionModel.ifBlank { p.chatModel },
                    listOf(Msg("system", "You assist blind users. ${Langs.instruction(lang)}"), Msg("user", prompt, b64)))
                AppState.last.value = r; done(r); status("Image analysis finished.")
                if (cv("auto_speak", "false") == "true") speakWithSettings(app, r)
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { status("Image analysis failed: ${e.message}") }
        }
    }

    // ---- screen actions ----
    fun runScreenAction(a: GestureAction) {
        val svc = BJAccessibilityService.instance
        if (svc == null) { status("The accessibility service is off. Open Settings, Accessibility service to turn it on."); return }
        val sec = (cv("delay_s", "5").toIntOrNull() ?: 5).coerceIn(1, 20)
        status("Switch to the screen you want described. The analysis starts in $sec seconds.")
        svc.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
        viewModelScope.launch(eh) { delay(sec * 1000L); ActionRunner.run(app, a) }
    }

    fun deleteAllData() = viewModelScope.launch(eh) {
        chat.clear(); settings.clearAll(); CrashLog.clear(app); crashPending = false
        reload(); status("All settings, API keys and history were deleted.")
    }
}

const val DEFAULT_PROMPT = "You are a helpful assistant for blind and visually impaired users. Be clear and concise."

class MainActivity : ComponentActivity() {
    private val vm: MainVM by viewModels()
    private var downAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Speaker.init(this)
        if (savedInstanceState == null) routeFrom(intent)
        setContent { App(vm) }
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); routeFrom(intent) }
    override fun onResume() { super.onResume(); vm.refreshService() }

    private fun routeFrom(i: Intent?) {
        val r = i?.getStringExtra("route") ?: return
        vm.home(); vm.go(r)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (vm.route == "test" && (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            if (event?.repeatCount == 0) downAt = SystemClock.uptimeMillis()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }
    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (vm.route == "test" && (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            val name = if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) "Volume up" else "Volume down"
            val line = "$name released after ${SystemClock.uptimeMillis() - downAt} milliseconds"
            vm.keyLog.add(0, line); AppState.status.value = line
            haptic(this)
            return true
        }
        return super.onKeyUp(keyCode, event)
    }
}

fun isServiceEnabled(ctx: android.content.Context): Boolean {
    val v = AndroidSettings.Secure.getString(ctx.contentResolver, AndroidSettings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
    return v.contains(ctx.packageName + "/")
}
