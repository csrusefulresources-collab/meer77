# BanJaMeriAankhein v0.2.0

AI screen and image assistant for blind and low-vision users. Kotlin, Jetpack Compose, Material 3, MVVM, Coroutines/StateFlow, DataStore, Android Keystore (AES-GCM) for API keys, ML Kit on-device OCR.

## What changed in 0.2.0
- Fixed: crash when opening AI provider setup, saving an API key or choosing models. Causes hardened: Keystore failures now show a message instead of crashing, invalid Base URL or API key characters are handled, unexpected server replies are handled, background coroutines can no longer kill the app, DataStore read errors are handled.
- New crash/error reporter: if anything still goes wrong, Settings > Error report shows the stack trace (no API keys) with Copy and Share.
- Simpler interface: Settings is now a menu of separate screens; provider setup is Add, Save, Choose models (tap a model, it saves). No more giant scrolling settings page.
- Screen-reader friendly: every screen has a heading, status changes are announced through a live region, sliders replaced by Less/More buttons, no tiny controls.
- Camera OCR now uses full-resolution photos (FileProvider) with correct rotation.
- Speech queued until the TTS engine is ready (gestures from a cold start now speak).
- Extras: auto-speak AI replies, Extract text with AI (Urdu/Hindi/Arabic script), configurable delay before screen analysis, vision-model filter, Test chat model button, App info shortcut for "Allow restricted settings".

## Build the APK
Push to GitHub. Actions > "Android CI" builds with Gradle 8.9, uploads `BanJaMeriAankhein-debug-apk`, then runs unit tests. It finds the project folder automatically.

## Signed release (optional)
Repository secrets: `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`; run "Signed release APK". Never commit keystores.

## Enable the accessibility service
Settings > Accessibility service in the app has the steps and shortcuts. On Android 13+ sideloaded apps may need App info > three dots > Allow restricted settings first.

## Not implemented yet
Room-saved chat history, streaming, chat image attachments, voice input, floating overlay button, MediaProjection screenshots, translated UI, offline Urdu/Hindi OCR, instrumented tests.

## Limitations
Volume gestures depend on Android's accessibility key filter and may be bypassed by some phones, the lock screen or calls. Apps that block accessibility content cannot be described.
