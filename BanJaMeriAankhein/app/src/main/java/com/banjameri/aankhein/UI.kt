package com.banjameri.aankhein

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.provider.Settings as AndroidSettings
import android.util.Base64
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.File

private val uiScope = MainScope()
fun speakAsync(ctx: Context, t: String) { uiScope.launch { speakWithSettings(ctx, t) } }

private fun copy(ctx: Context, t: String) {
    (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("text", t))
    AppState.status.value = "Copied to the clipboard."
}
private fun safeStart(ctx: Context, i: Intent) {
    try { ctx.startActivity(i) } catch (e: Exception) { AppState.status.value = "Could not open that screen: ${e.message}" }
}

// ---------- building blocks ----------

@Composable
fun Btn(text: String, enabled: Boolean = true, onClick: () -> Unit) =
    Button(onClick, Modifier.fillMaxWidth().heightIn(min = 56.dp), enabled = enabled) { Text(text) }

@Composable
fun OBtn(text: String, enabled: Boolean = true, onClick: () -> Unit) =
    OutlinedButton(onClick, Modifier.fillMaxWidth().heightIn(min = 56.dp), enabled = enabled) { Text(text) }

@Composable
fun Heading(t: String) =
    Text(t, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 12.dp).semantics { heading() })

@Composable
fun Screen(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
        content()
    }
}

@Composable
fun StatusLine() {
    val s by AppState.status.collectAsState()
    if (s.isNotBlank()) Text(s, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
        .semantics { liveRegion = LiveRegionMode.Polite })
}

@Composable
fun Dropdown(label: String, options: List<String>, selected: String, onSelect: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton({ open = true }, Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text("$label: $selected") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { o -> DropdownMenuItem(text = { Text(o) }, onClick = { onSelect(o); open = false }) }
        }
    }
}

@Composable
fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(value = checked, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, Modifier.weight(1f)); Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
fun Stepper(label: String, value: String, onMinus: () -> Unit, onPlus: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("$label: $value")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onMinus, Modifier.weight(1f).heightIn(min = 56.dp).semantics { contentDescription = "Decrease $label" }) { Text("Less") }
            OutlinedButton(onPlus, Modifier.weight(1f).heightIn(min = 56.dp).semantics { contentDescription = "Increase $label" }) { Text("More") }
        }
    }
}

// ---------- app shell ----------

@Composable
fun App(vm: MainVM) {
    val cfg by vm.cfg.collectAsState()
    val theme = cfg["theme"] ?: "System"
    val scale = (cfg["font_scale"] ?: "1.0").toFloatOrNull() ?: 1f
    val dark = isSystemInDarkTheme()
    val colors = when (theme) {
        "High contrast" -> darkColorScheme(
            background = Color.Black, surface = Color.Black, onBackground = Color.Yellow, onSurface = Color.Yellow,
            primary = Color.Yellow, onPrimary = Color.Black, surfaceVariant = Color(0xFF222222),
            onSurfaceVariant = Color.White, outline = Color.Yellow)
        "Dark" -> darkColorScheme()
        "Light" -> lightColorScheme()
        else -> if (dark) darkColorScheme() else lightColorScheme()
    }
    val d = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(d.density, d.fontScale * scale)) {
        MaterialTheme(colorScheme = colors) {
            Surface(Modifier.fillMaxSize()) {
                BackHandler(vm.stack.size > 1) { vm.back() }
                Column(Modifier.fillMaxSize().systemBarsPadding()) {
                    if (vm.route != "home") TextButton({ vm.back() }, Modifier.heightIn(min = 48.dp)) { Text("Back") }
                    StatusLine()
                    Box(Modifier.weight(1f)) {
                        when (vm.route) {
                            "chat" -> ChatScreen(vm)
                            "ocr" -> OcrScreen(vm)
                            "settings" -> SettingsMenu(vm)
                            "prov_list" -> ProvList(vm)
                            "prov_edit" -> ProvEdit(vm)
                            "models" -> ModelsScreen(vm)
                            "a11y" -> A11yScreen(vm)
                            "gestures" -> GestureScreen(vm)
                            "test" -> TestScreen(vm)
                            "lang" -> LangScreen(vm)
                            "speech" -> SpeechScreen(vm)
                            "chatset" -> ChatSettings(vm)
                            "look" -> AppearanceScreen(vm)
                            "privacy" -> PrivacyScreen(vm)
                            "about" -> AboutScreen()
                            "crash" -> CrashScreen(vm)
                            else -> Home(vm)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun Home(vm: MainVM) {
    val ctx = LocalContext.current
    val providers by vm.providers.collectAsState()
    val aid by vm.activeId.collectAsState()
    val p = providers.firstOrNull { it.id == aid } ?: providers.firstOrNull()
    Screen("BanJaMeriAankhein") {
        if (vm.crashPending) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("An error was recorded last time. You can view and share the report.")
                    OBtn("View error report") { vm.go("crash") }
                }
            }
        }
        Text(if (p == null) "AI provider: not set up." else "AI provider: ${p.name}. Chat model: ${p.chatModel.ifBlank { "not selected" }}.")
        Text(if (vm.serviceOn) "Accessibility service: on." else "Accessibility service: off.")
        if (p == null || p.chatModel.isBlank()) Btn("Step 1: Set up AI provider and model") { vm.go("prov_list") }
        if (!vm.serviceOn) Btn("Step 2: Turn on accessibility service") { vm.go("a11y") }

        Btn("AI chat") { vm.go("chat") }
        Heading("Describe the screen")
        Text("Each button goes to the Home screen, then waits a few seconds so you can open the screen you want described.")
        Btn("Complete screen description") { vm.runScreenAction(GestureAction.DESCRIBE_SCREEN) }
        Btn("Focused item description") { vm.runScreenAction(GestureAction.FOCUSED) }
        Btn("Find unlabeled buttons") { vm.runScreenAction(GestureAction.UNLABELED) }
        Btn("Detailed screen analysis") { vm.runScreenAction(GestureAction.ANALYZE) }
        Btn("Read screen text") { vm.runScreenAction(GestureAction.READ) }
        Btn("Navigation help") { vm.runScreenAction(GestureAction.NAVIGATION) }
        Heading("Images and text")
        Btn("Read text or describe an image") { vm.go("ocr") }
        Heading("Speech")
        OBtn("Read clipboard text") {
            val t = (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip?.getItemAt(0)?.text?.toString()
            speakAsync(ctx, if (t.isNullOrBlank()) "The clipboard is empty." else t)
        }
        OBtn("Repeat last AI answer") { speakAsync(ctx, AppState.last.value.ifBlank { "There is nothing to repeat yet." }) }
        OBtn("Stop speaking") { Speaker.stop() }
        Heading("More")
        Btn("Settings") { vm.go("settings") }
    }
}

// ---------- chat ----------

@Composable
fun ChatScreen(vm: MainVM) {
    val ctx = LocalContext.current
    var input by remember { mutableStateOf("") }
    val ls = rememberLazyListState()
    val providers by vm.providers.collectAsState()
    val aid by vm.activeId.collectAsState()
    val p = providers.firstOrNull { it.id == aid } ?: providers.firstOrNull()
    LaunchedEffect(vm.chat.size) { if (vm.chat.isNotEmpty()) ls.animateScrollToItem(vm.chat.size - 1) }
    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("AI chat", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
        Text(if (p == null) "No provider set up. Open Settings, AI providers." else "Provider ${p.name}, model ${p.chatModel.ifBlank { "not selected" }}")
        LazyColumn(Modifier.weight(1f), state = ls) {
            items(vm.chat.size) { i ->
                val m = vm.chat[i]
                val who = when (m.role) { "user" -> "You"; "assistant" -> "AI"; else -> "Notice" }
                Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) { Text("$who: ${m.text}", Modifier.padding(10.dp)) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton({ vm.newChat() }, Modifier.weight(1f).heightIn(min = 48.dp)) { Text("New chat") }
            OutlinedButton({ vm.regenerate() }, Modifier.weight(1f).heightIn(min = 48.dp), enabled = !vm.busy) { Text("Regenerate") }
            OutlinedButton({ vm.stop() }, Modifier.weight(1f).heightIn(min = 48.dp), enabled = vm.busy) { Text("Stop") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton({ vm.chat.lastOrNull { it.role == "assistant" }?.let { copy(ctx, it.text) } }, Modifier.weight(1f).heightIn(min = 48.dp)) { Text("Copy") }
            OutlinedButton({
                vm.chat.lastOrNull { it.role == "assistant" }?.let {
                    safeStart(ctx, Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, it.text), "Share"))
                }
            }, Modifier.weight(1f).heightIn(min = 48.dp)) { Text("Share") }
            OutlinedButton({ vm.chat.lastOrNull { it.role == "assistant" }?.let { speakAsync(ctx, it.text) } }, Modifier.weight(1f).heightIn(min = 48.dp)) { Text("Speak") }
        }
        OutlinedTextField(value = input, onValueChange = { input = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Type your message") })
        Btn(if (vm.busy) "Waiting for reply" else "Send", enabled = !vm.busy) { vm.send(input); input = "" }
    }
}

// ---------- OCR and image description ----------

fun loadBitmap(ctx: Context, uri: Uri): Bitmap? = try {
    val cr = ctx.contentResolver
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
    var sample = 1
    while (maxOf(o.outWidth, o.outHeight) / sample > 2200) sample *= 2
    val o2 = BitmapFactory.Options().apply { inSampleSize = sample }
    val raw = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o2) }
    val rot = cr.openInputStream(uri)?.use { s ->
        when (android.media.ExifInterface(s).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)) {
            6 -> 90; 3 -> 180; 8 -> 270; else -> 0
        }
    } ?: 0
    if (raw != null && rot != 0) {
        val m = Matrix().apply { postRotate(rot.toFloat()) }
        Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true)
    } else raw
} catch (e: Throwable) { null }

private fun toB64(b: Bitmap): String {
    val scale = 1280f / maxOf(b.width, b.height, 1)
    val s = if (scale < 1f) Bitmap.createScaledBitmap(b, (b.width * scale).toInt(), (b.height * scale).toInt(), true) else b
    val o = ByteArrayOutputStream(); s.compress(Bitmap.CompressFormat.JPEG, 85, o)
    return Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP)
}

@Composable
fun OcrScreen(vm: MainVM) {
    val ctx = LocalContext.current
    var bmp by remember { mutableStateOf<Bitmap?>(null) }
    var text by remember { mutableStateOf("") }
    var prompt by remember { mutableStateOf("Describe this image in detail, including objects, scene, people, signs and any text.") }
    var follow by remember { mutableStateOf("") }
    var camUri by remember { mutableStateOf<Uri?>(null) }

    fun process(b: Bitmap?) {
        if (b == null) { vm.status("Could not open that image."); return }
        bmp = b; text = ""; vm.status("Reading text on the device...")
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).process(InputImage.fromBitmap(b, 0))
            .addOnSuccessListener { r ->
                text = r.text; AppState.last.value = r.text
                vm.status(if (r.text.isBlank()) "No text found. Try Extract text with AI." else "Text found.")
            }
            .addOnFailureListener { e -> vm.status("On-device text recognition failed: ${e.message}") }
    }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { u -> if (u != null) process(loadBitmap(ctx, u)) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val u = camUri
        if (ok && u != null) process(loadBitmap(ctx, u)) else vm.status("No photo was taken.")
    }
    fun needImage(): Bitmap? { val b = bmp; if (b == null) vm.status("Choose or take an image first."); return b }

    Screen("Read text or describe an image") {
        Btn("Take a photo") {
            try {
                val dir = File(ctx.cacheDir, "images"); dir.mkdirs()
                val f = File(dir, "photo_" + System.currentTimeMillis() + ".jpg")
                val u = FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", f)
                camUri = u; camera.launch(u)
            } catch (e: Exception) { vm.status("The camera is not available: ${e.message}") }
        }
        Btn("Choose an image from the gallery") {
            try { gallery.launch("image/*") } catch (e: Exception) { vm.status("Could not open the gallery: ${e.message}") }
        }
        Text("On-device reading supports Latin text such as English and Roman Urdu. For Urdu, Hindi or Arabic script use the AI buttons below.")
        OutlinedTextField(value = text, onValueChange = { text = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Result text") })
        OBtn("Copy result") { copy(ctx, text) }
        OBtn("Speak result") { speakAsync(ctx, text.ifBlank { "There is no text yet." }) }
        Heading("With AI vision")
        OBtn("Extract text with AI (any language)") {
            needImage()?.let { vm.ocrAi(toB64(it), "Extract all text in this image exactly as written, in its original language and script. Keep the reading order.") { r -> text = r } }
        }
        OutlinedTextField(value = prompt, onValueChange = { prompt = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Prompt for the AI") })
        Btn("Describe or analyze with AI") { needImage()?.let { vm.ocrAi(toB64(it), prompt) { r -> text = r } } }
        OutlinedTextField(value = follow, onValueChange = { follow = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Follow-up question about the image") })
        OBtn("Ask follow-up question") { needImage()?.let { vm.ocrAi(toB64(it), follow) { r -> text = r } } }
    }
}

// ---------- settings ----------

@Composable
fun SettingsMenu(vm: MainVM) {
    val cfg by vm.cfg.collectAsState()
    val providers by vm.providers.collectAsState()
    Screen("Settings") {
        Btn("AI providers and models (${providers.size} saved)") { vm.go("prov_list") }
        Btn("Accessibility service (${if (vm.serviceOn) "on" else "off"})") { vm.go("a11y") }
        Btn("Volume button gestures (${if (cfg["gestures_on"] == "true") "on" else "off"})") { vm.go("gestures") }
        Btn("Chat settings") { vm.go("chatset") }
        Btn("Language") { vm.go("lang") }
        Btn("Voice and speech") { vm.go("speech") }
        Btn("Appearance") { vm.go("look") }
        Btn("Privacy and data") { vm.go("privacy") }
        if (vm.crashPending) Btn("Error report") { vm.go("crash") }
        Btn("About") { vm.go("about") }
    }
}

@Composable
fun ProvList(vm: MainVM) {
    val providers by vm.providers.collectAsState()
    val aid by vm.activeId.collectAsState()
    var toDelete by remember { mutableStateOf<Provider?>(null) }
    Screen("AI providers") {
        if (providers.isEmpty()) Text("No provider yet. Add one below. You need an API key from the provider's website.")
        providers.forEach { p ->
            val active = p.id == aid || (aid.isBlank() && p == providers.first())
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(p.name + if (active) ", active" else "")
                    Text("Chat model: ${p.chatModel.ifBlank { "none" }}. Vision model: ${p.visionModel.ifBlank { "none" }}.")
                    if (!active) OBtn("Use ${p.name}") { vm.setActive(p.id) }
                    OBtn("Edit ${p.name} and choose models") { vm.startEdit(p) }
                    OBtn("Delete ${p.name}") { toDelete = p }
                }
            }
        }
        Heading("Add a provider")
        vm.presets.forEach { pr -> Btn("Add ${pr.first}") { vm.startNew(pr.first, pr.second) } }
        OBtn("Add a custom OpenAI-compatible provider") { vm.startNew("Custom", "https://") }
    }
    val d = toDelete
    if (d != null) {
        AlertDialog(
            onDismissRequest = { toDelete = null },
            title = { Text("Delete ${d.name}?") },
            text = { Text("The saved API key will be removed from this phone.") },
            confirmButton = { TextButton({ vm.deleteProvider(d.id); toDelete = null }) { Text("Delete") } },
            dismissButton = { TextButton({ toDelete = null }) { Text("Cancel") } }
        )
    }
}

@Composable
fun ProvEdit(vm: MainVM) {
    var show by remember { mutableStateOf(false) }
    val hint = vm.presets.firstOrNull { it.first == vm.dName }?.third ?: "Enter the endpoint address and key from your provider."
    Screen("Provider settings") {
        Text(hint)
        OutlinedTextField(value = vm.dName, onValueChange = { vm.dName = it }, modifier = Modifier.fillMaxWidth(),
            label = { Text("Provider name") }, singleLine = true)
        OutlinedTextField(value = vm.dUrl, onValueChange = { vm.dUrl = it }, modifier = Modifier.fillMaxWidth(),
            label = { Text("Base URL") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
        OutlinedTextField(value = vm.dKey, onValueChange = { vm.dKey = it }, modifier = Modifier.fillMaxWidth(),
            label = { Text("API key") }, singleLine = true,
            visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        SwitchRow("Show API key", show) { show = it }
        Text("Chat model: ${vm.dChat.ifBlank { "none" }}. Vision model: ${vm.dVision.ifBlank { "none" }}.")
        Btn("Save") { vm.saveDraft() }
        OBtn("Test connection") { vm.testConnection() }
        Btn("Save and choose models") { vm.saveDraft("models") }
    }
}

private fun looksVision(m: String): Boolean {
    val n = m.lowercase()
    return listOf("vision", "-vl", "vl-", "gpt-4o", "gpt-4.1", "gpt-5", "gemini", "claude", "llava", "pixtral", "llama-4", "omni", "gemma-3", "qwen2.5-vl", "internvl")
        .any { n.contains(it) }
}

@Composable
fun ModelsScreen(vm: MainVM) {
    LaunchedEffect(Unit) { if (vm.models.isEmpty()) vm.loadModels() }
    val list = vm.models.filter { m -> m.contains(vm.modelFilter, ignoreCase = true) && (!vm.visionOnly || looksVision(m)) }
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Choose models", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
        Text("Chat model: ${vm.dChat.ifBlank { "none" }}. Vision model: ${vm.dVision.ifBlank { "none" }}.")
        Text("Tap the button for what you are choosing, then tap a model. It is saved immediately.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (vm.modelTarget == "chat") Button({ vm.modelTarget = "chat" }, Modifier.weight(1f).heightIn(min = 56.dp)) { Text("Choosing chat model") }
            else OutlinedButton({ vm.modelTarget = "chat" }, Modifier.weight(1f).heightIn(min = 56.dp)) { Text("Choose chat model") }
            if (vm.modelTarget == "vision") Button({ vm.modelTarget = "vision" }, Modifier.weight(1f).heightIn(min = 56.dp)) { Text("Choosing vision model") }
            else OutlinedButton({ vm.modelTarget = "vision" }, Modifier.weight(1f).heightIn(min = 56.dp)) { Text("Choose vision model") }
        }
        OutlinedTextField(value = vm.modelFilter, onValueChange = { vm.modelFilter = it }, modifier = Modifier.fillMaxWidth(),
            label = { Text("Search models") }, singleLine = true)
        SwitchRow("Only models that probably support images", vm.visionOnly) { vm.visionOnly = it }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ vm.loadModels() }, Modifier.weight(1f).heightIn(min = 48.dp)) { Text("Reload list") }
            OutlinedButton({ vm.testChatModel() }, Modifier.weight(1f).heightIn(min = 48.dp)) { Text("Test chat model") }
        }
        Text(if (vm.modelsLoading) "Loading models..." else "${list.size} models shown")
        LazyColumn(Modifier.weight(1f)) {
            items(list.size) { i ->
                val m = list[i]
                TextButton({ vm.pickModel(m) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(m, Modifier.fillMaxWidth()) }
            }
        }
    }
}

@Composable
fun A11yScreen(vm: MainVM) {
    val ctx = LocalContext.current
    Screen("Accessibility service") {
        Text(if (vm.serviceOn) "Status: on. The app can read the screen when you ask." else "Status: off.")
        Text("Android requires you to turn this on yourself. The app cannot do it for you.")
        Text("Steps: 1. Open Accessibility settings below. 2. Choose Installed apps or Downloaded apps. 3. Select BanJaMeriAankhein. 4. Turn it on and confirm.")
        Text("If the switch is greyed out on Android 13 or newer: open App info below, tap the three dots at the top right, choose Allow restricted settings, then try again.")
        Btn("Open Android Accessibility settings") { safeStart(ctx, Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        OBtn("Open App info") {
            safeStart(ctx, Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + ctx.packageName)))
        }
        OBtn("Refresh status") { vm.refreshService(); vm.status(if (vm.serviceOn) "The service is on." else "The service is off.") }
        Text("Screen content is only sent to your AI provider when you start an action. Some apps, such as banking apps, block accessibility access and cannot be described.")
        Text("A Quick Settings tile named Describe screen is also available. Edit your Quick Settings panel to add it.")
        Text("The delay before analysis, used by the buttons on the home screen:")
        val cfg by vm.cfg.collectAsState()
        Stepper("analysis delay in seconds", cfg["delay_s"] ?: "5", { vm.stepInt("delay_s", 5, -1, 1, 20) }, { vm.stepInt("delay_s", 5, 1, 1, 20) })
    }
}

@Composable
fun GestureScreen(vm: MainVM) {
    val cfg by vm.cfg.collectAsState()
    val names = GestureAction.values().map { it.label }
    Screen("Volume button gestures") {
        Text("Works only while the accessibility service is on. Android lets accessibility services see the volume keys, but some phones, the lock screen or calls can bypass this. A single press still changes the volume. While a long press is configured, holding the key will not repeat the volume change.")
        SwitchRow("Enable volume gestures", cfg["gestures_on"] == "true") { vm.put("gestures_on", it.toString()) }
        SwitchRow("Vibrate when a gesture is recognized", cfg["haptic"] != "false") { vm.put("haptic", it.toString()) }
        Stepper("long press time in milliseconds", cfg["long_ms"] ?: "700", { vm.stepInt("long_ms", 700, -100, 400, 1500) }, { vm.stepInt("long_ms", 700, 100, 400, 1500) })
        listOf("up_long" to "Volume up, long press", "up_double" to "Volume up, double press",
            "down_long" to "Volume down, long press", "down_double" to "Volume down, double press").forEach { pair ->
            Dropdown(pair.second, names, GestureAction.from(cfg[pair.first]).label) { sel ->
                vm.setGesture(pair.first, GestureAction.values().first { it.label == sel })
            }
        }
        OBtn("Open gesture test screen") { vm.go("test") }
    }
}

@Composable
fun TestScreen(vm: MainVM) {
    Screen("Gesture test") {
        Text("Press and hold, or double-press, a volume key. The duration of each press is shown below and announced.")
        OBtn("Clear log") { vm.keyLog.clear() }
        if (vm.keyLog.isEmpty()) Text("No presses yet.")
        vm.keyLog.forEach { Text(it) }
    }
}

@Composable
fun ChatSettings(vm: MainVM) {
    val cfg by vm.cfg.collectAsState()
    var sp by remember { mutableStateOf(cfg["system_prompt"] ?: DEFAULT_PROMPT) }
    Screen("Chat settings") {
        OutlinedTextField(value = sp, onValueChange = { sp = it }, modifier = Modifier.fillMaxWidth(), label = { Text("System prompt") })
        Btn("Save system prompt") { vm.put("system_prompt", sp); vm.status("System prompt saved.") }
        OBtn("Restore default prompt") { sp = DEFAULT_PROMPT; vm.put("system_prompt", DEFAULT_PROMPT); vm.status("Default prompt restored.") }
        SwitchRow("Speak AI replies automatically", cfg["auto_speak"] == "true") { vm.put("auto_speak", it.toString()) }
    }
}

@Composable
fun LangScreen(vm: MainVM) {
    val cfg by vm.cfg.collectAsState()
    Screen("Language") {
        Text("The app screens are English only for now. The AI response language and the speech language can be set separately. Speech needs the matching voice installed in your phone's text to speech settings.")
        Dropdown("AI response language", Langs.names, cfg["ai_lang"] ?: "English") { vm.put("ai_lang", it); vm.status("AI response language: $it") }
        Dropdown("Speech language", Langs.names, cfg["tts_lang"] ?: "English") { vm.put("tts_lang", it); vm.status("Speech language: $it") }
    }
}

@Composable
fun SpeechScreen(vm: MainVM) {
    val ctx = LocalContext.current
    val cfg by vm.cfg.collectAsState()
    Screen("Voice and speech") {
        Stepper("speech speed", cfg["tts_rate"] ?: "1.0", { vm.step("tts_rate", 1f, -0.1f, 0.5f, 2.5f) }, { vm.step("tts_rate", 1f, 0.1f, 0.5f, 2.5f) })
        Stepper("speech pitch", cfg["tts_pitch"] ?: "1.0", { vm.step("tts_pitch", 1f, -0.1f, 0.5f, 2f) }, { vm.step("tts_pitch", 1f, 0.1f, 0.5f, 2f) })
        Btn("Test speech") { speakAsync(ctx, "This is a test of the speech settings.") }
    }
}

@Composable
fun AppearanceScreen(vm: MainVM) {
    val cfg by vm.cfg.collectAsState()
    Screen("Appearance") {
        Dropdown("Theme", listOf("System", "Light", "Dark", "High contrast"), cfg["theme"] ?: "System") { vm.put("theme", it) }
        Stepper("font size", cfg["font_scale"] ?: "1.0", { vm.step("font_scale", 1f, -0.1f, 0.8f, 2f) }, { vm.step("font_scale", 1f, 0.1f, 0.8f, 2f) })
    }
}

@Composable
fun PrivacyScreen(vm: MainVM) {
    var confirm by remember { mutableStateOf(false) }
    Screen("Privacy and data") {
        Text("API keys are encrypted with a key kept in the Android Keystore. Nothing is sent anywhere except to the AI provider you set up, and only when you start an action. The app has no analytics. Chat history is kept in memory only and disappears when the app closes.")
        OBtn("Delete chat history") { vm.newChat() }
        Btn("Delete all settings and API keys") { confirm = true }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Delete everything?") },
            text = { Text("This removes all saved providers, API keys, settings and the chat history.") },
            confirmButton = { TextButton({ vm.deleteAllData(); confirm = false }) { Text("Delete everything") } },
            dismissButton = { TextButton({ confirm = false }) { Text("Cancel") } }
        )
    }
}

@Composable
fun AboutScreen() {
    Screen("About") {
        Text("BanJaMeriAankhein version 0.2.0. It describes screens and images aloud for blind and low-vision users, using AI models you configure.")
    }
}

@Composable
fun CrashScreen(vm: MainVM) {
    val ctx = LocalContext.current
    val report = remember { CrashLog.read(ctx) ?: "No report saved." }
    Screen("Error report") {
        Text("This report has no API keys. Share it so the problem can be fixed.")
        Btn("Copy report") { copy(ctx, report) }
        OBtn("Share report") {
            safeStart(ctx, Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report), "Share"))
        }
        OBtn("Delete report") { CrashLog.clear(ctx); vm.crashPending = false; vm.back() }
        Text(report)
    }
}
