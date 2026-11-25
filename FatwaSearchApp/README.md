# فتویٰ سرچ (Fatwa Search) Android App

App mein sawal likhein, "بھیجیں" dabayein. App peeche https://www.fatwaqa.com/ur/ai-search
kholti hai, sawal wahan bhejti hai aur milne wale fatawa apni screen par dikhati hai.

## APK banane ka tareeqa (GitHub Actions)

GitHub sirf repository ke **root** mein `.github/workflows/` wali file chalata hai.
Is liye folder upload karne ke baad yeh ek file banana lazmi hai.

1. github.com par nayi repository banayein.
2. Zip extract karein. **Add file → Upload files** mein poora `FatwaSearchApp` folder
   drag karke **Commit** karein.
3. **Add file → Create new file** dabayein. File ka naam bilkul yeh likhein:
   `.github/workflows/build.yml`
4. `BUILD_APK_workflow_copy.txt` ka poora matn us mein paste karke **Commit** karein.
5. **Actions** tab mein **Build APK** chalega (na chale to **Run workflow**).
6. Hara nishan aane par run kholein, **Artifacts** se `FatwaSearch-APK` download karein.
7. Us zip ke andar `app-debug.apk` hai. Install karein ("Unknown apps" ki ijazat dein).

Folder upload na ho sake (mobile browser) to step 2 mein sirf zip file upload karein,
workflow usay khud khol lega.

Nayi build install karne se pehle purani app uninstall karein.

## App ke features
- Sawal likh kar search, nataij ki fehrist
- Har fatwa app ke andar poora parhna, text select karna, font bara/chhota
- Poora fatwa copy aur share (aakhir mein asal link ke saath)
- Link copy, link share, tamam nataij ki fehrist share
- "مزید نتائج لائیں" aur "ویب سائٹ کا اصل جواب دیکھیں"

## Zaroori baatein
- Internet lazmi hai. Fatawa phone mein save nahi hote.
- App sirf fatwaqa.com ke pages kholti hai aur nataij sirf wahin ke fatwa links se leti hai.
  Website ka page apne chalne ke liye jo scripts/images bahar se mangwata hai, woh load hoti hain.
- Video clips (jo doosri website par hain) shamil nahi.
- Yeh website ki koi official API nahi, app page ko parhti hai. Website ka design badla to
  `app/src/main/assets/` ki `search.js`, `collect.js`, `read.js` ko update karna par sakta hai.
- Fatawa ka matn website ke malikan ka hai. App aam logon mein baantne se pehle un se ijazat lein.

## Masla ho to
- **Build fail:** Actions mein laal step kholein aur error copy karke bhej dein.
- **Nataij na aayein:** "ویب سائٹ کا اصل جواب دیکھیں" dabayein aur us screen ka screenshot bhej dein.
