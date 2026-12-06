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
