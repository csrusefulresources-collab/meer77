# GitHub Manager (Kotlin + Jetpack Compose)

AndroLua پروجیکٹ کا مکمل Kotlin / Jetpack Compose ورژن۔ تمام فیچرز وہی ہیں، UI مکمل Compose میں ہے۔

## GitHub سے APK بنانے کا طریقہ
1. اس فولڈر کی تمام فائلیں (چھپی ہوئی `.github` سمیت) اپنی ریپوزٹری میں اپلوڈ کریں۔
2. GitHub پر Actions کھولیں اور **Build APK** چلائیں (یا پرانی GitHub Manager ایپ سے Build APK دبائیں)۔
3. بلڈ ختم ہونے پر APK ریپوزٹری کے `APK` فولڈر میں آ جاتی ہے۔

Gradle wrapper شامل نہیں؛ workflow خود Gradle 8.9 انسٹال کرتی ہے۔

## اہم بہتریاں
- ڈاؤن لوڈ کے دوران فیصد، سائز، رفتار اور نوٹیفکیشن پروگریس؛ Pause / Cancel۔
- ڈاؤن لوڈ ادھورا ختم ہو تو قبول نہیں ہوتا؛ خودکار Range-resume (.part فائل)، ایپ بند ہونے کے بعد بھی جاری۔
- مکمل ہونے پر سائز اور SHA چیک (git SHA-1 / SHA-256)۔
- سائننگ کی معلومات اب انکرپٹڈ GitHub Secrets میں جاتی ہیں (پہلے عام ویری ایبلز میں سادہ متن تھیں)۔ پبلک ریپو کے لیے WebView ہیک ختم۔
- فولڈر ڈیلیٹ ایک ہی کمٹ میں (پہلے 50 فائلوں کی حد تھی)؛ اپلوڈ پروگریس بار؛ سسٹم فائل پکر کا آپشن۔
- مینی فیسٹ میں تمام پرمیشنز: INTERNET، ACCESS_NETWORK_STATE، READ/WRITE/MANAGE_EXTERNAL_STORAGE،
  REQUEST_INSTALL_PACKAGES، POST_NOTIFICATIONS، FOREGROUND_SERVICE(+DATA_SYNC)، WAKE_LOCK۔

## Version 2.1.0
- Uploads now run in a foreground service (progress notification, WakeLock, Wi-Fi lock): Home / hide / minimise no longer drops the connection.
- Long timeouts + automatic retry with exponential backoff (network errors, 5xx, rate limits, SHA mismatch) for blobs and the final commit; uploaded blobs are never sent twice.
- Deleting a folder deletes everything inside it (any depth) in one atomic commit, directly from the parent folder.
- Settings > Error Log: enable logging, live log, Copy, Clear, device info header.
- My APKs > Rename APK: renames the file on GitHub (repository file or release asset) and on the phone.

## Version 2.3.0: Auto Update, enhanced
1. Repository > Create APK > "Auto Update for this repo" > Turn ON. GitHub Manager creates update.json (version and What's new) in the repository root and a kit folder .github/ghm-autoupdate.
2. Build Signed Release APK: you are asked for the version and What's new (pre-filled from update.json, which is saved back). The build adds the updater, sets versionName, raises the build number and publishes a GitHub Release (APK + update.json).
3. Users: Update available dialog with What's new at app start; retries after network errors and when the network returns; a found update is remembered offline.
4. Every app gets a "Check for updates" screen: Android App info > App settings, long-press on the app icon, or GhmProvider.openUpdateScreen(context).
Rules: Android Gradle apps, public repository, Signed Release builds only.
