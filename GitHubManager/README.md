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

## Version 2.2.0: Auto Update for your own apps
1. Repository > Create APK > "Auto Update for this repo" > Turn ON (one time).
2. Build Signed Release APK (optionally type "What is new"). The build adds the updater to the APK, raises the version code by itself and publishes a GitHub Release.
3. Give that first APK to your users (manual install). From then on, every new Signed Release build shows "Update available" inside their app; one tap downloads and installs it.
Rules: Android Gradle apps, public repository, Signed Release builds only (same signing key keeps updates installable).
