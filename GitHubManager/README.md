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

## Version 2.4.0: Auto Update for add-ons, Lua, Python, Java and Kotlin
Repository > Build or release > "Publish Update Release". The project type is detected, you type the version and What's new (saved in update.json), and a workflow builds the release file and publishes a GitHub Release (asset + update.json + update.txt). The update checker is added to the build only:
- NVDA add-on (.nvda-addon): a separate global plugin checks at NVDA start, offers What's new, downloads and opens the NVDA installer. NVDA menu > Tools > "Check for updates" or an Input gesture checks by hand.
- Python: ghm_update.py + one line at the top of the main script; python ghm_update.py check|update.
- Lua (plain Lua, LuaJIT, LOVE): ghm_update.lua + one line at the top of main.lua; never blocks; lua ghm_update.lua check|update.
- Java / Kotlin (JVM, Maven or Gradle, src/main layout): ghm/GhmUpdate.java + one call at the start of main().
Android apps keep using Build Signed Release APK with Auto Update ON.

## Version 2.5.0
- NVDA add-ons: the update plugin installs the update itself (falls back to NVDA's own installer) and offers to restart NVDA so the new version runs. Manual check explains the result (installed vs newest, or "no release yet"). Works also when the repository holds only a built .nvda-addon file.
- Lua: even a single .lua file uploaded from the phone gets the update system. Updates arrive as one bundle that overwrites your Lua files (no unzip needed); M.restart() starts the program again.
- Versions: the app suggests the next higher version (looking at update.json, the last release and the add-on manifest) and warns when the version is not higher, because users only see an update for a higher version.
- After uploading Lua / NVDA / Python files from the phone the app offers to turn Auto Update on and publish the release.

## Version 2.6.0 (fixes from the error log)
- Downloads: HTTP/1.1 downloads (fixes "stream was reset: CANCEL" at 30-97%), automatic resume, a second download route (raw.githubusercontent.com / release download link) when the first keeps breaking, and the retry counter only counts tries without progress.
- Upload of many files: the new tree is created in parts (100 files each, halved automatically) so GitHub no longer answers "your request timed out, input too large" (HTTP 422).
- Builds and releases now run with the foreground notification too, so the phone does not cut the network (UnknownHostException) while the app is hidden.
- Error log: expected 404 probes (empty .github folder, missing APK folder) are no longer written as errors.

## Version 2.7.0
- Update dialogs everywhere (Android, NVDA, Java): only "Update now" and "Later". "Skip this version" is removed. What's new sits in its own scrollable area (read-only text box in NVDA, scroll view on Android, scroll pane in Java).
- Lua: updates come straight from the repository, no Actions needed. Publish Update Release adds an update block to the main Lua script (repository URL, version.txt URL, main script URL, files URL, version) and writes version.txt, whatsnew.txt and ghm_files.txt in one commit. Users' main script and all listed files are overwritten after they accept; the files are checked first and rolled back if replacing fails. Works for one single file or many files; if several .lua files exist the app asks which is the main script.
- New menu entry: build an NVDA add-on / Python / Java file only (no release) and download it to the phone.

## Version 3.4
- Android update dialog: "Update available", What's new (scrollable), buttons Later and Update (Update last). Update starts the download at once. At 100% a dialog says the update was downloaded successfully with Close and Install; Install opens the Android installer (and asks for "Allow from this source" first when missing, then continues by itself). A downloaded update is reused if you tap Update again. NVDA and Java dialogs also show Later and Update.
- Big uploads (about 60 MB and more): GitHub's API takes a file as base64 inside one request and refuses bodies of roughly 100 MB, which cuts the connection at 70-80% for 90-100 MB files. The app now offers: Release asset (raw upload, up to 2 GB), Git LFS (pointer committed, file in LFS storage), or normal upload anyway (not offered above 100 MB). Closing the list cancels.

## Version 3.5
Safety and quality
- .github/workflows/compile-check.yml compiles the app on every push (red cross + error text when new code does not compile).
- Updates carry a SHA-256: Android, NVDA, Python and Java updaters refuse a damaged download. (Lua updates come from the repository over HTTPS and every .lua file is syntax-checked before it replaces yours.)
- Uploads skip files that are already in the repository with the same content, and wait for the internet to come back (up to 30 minutes) instead of failing; the wait does not use up retries. Downloads wait the same way.
Updates
- GitHub Manager updates itself: Settings > Set update source (owner/name of the repository that builds this app) and Check for updates now. It also checks by itself every 6 hours.
- Beta channel: when publishing you choose Everyone (stable) or Beta testers only. Users switch beta on (Android: Check for updates screen; NVDA: Tools menu; Python: ghm_update.beta = True; Java: -Dghm.beta=true). The beta release always has the tag "beta".
- Android apps built with Auto Update check for updates in the background every 12 hours and show a notification (permission asked once after Later).
Releases and builds
- Releases screen: edit release notes, delete a single file, mark/unmark beta.
- Build Windows .exe from Python (GitHub Actions on Windows with PyInstaller), downloaded to the phone.
Keys and logs
- Signing key: back up key + alias + password as one file, restore it from that file.
- Error log: Share button; every entry says what the app was doing (Upload, Download, Build...).

## Version 3.6: phone storage picker (Attach > Internal storage / SD card)
- "Sort by" is the first item of the list: A to Z, Z to A, Newest first, Oldest first, Largest first, Smallest first. The choice is remembered. Folder sizes are counted in the background (shown next to the folder name).
- Long press a folder: Select / Unselect, Pin / Unpin, Open. Pinned folders are shown first in their own folder, and in a "Pinned folders" list at the top of Internal storage, so they are the first thing you reach next time.
- Back out of a folder: the focus stays on the folder you came out of (the list scrolls to it) instead of jumping to the top.

## Version 3.7
- Update dialog (Android, NVDA, Java, GitHub Manager itself): the version first, then What's new in a scrolling area, then Later and Update Now. There is no "Skip this version" anywhere.
- Zip files: attach a .zip to a repository and choose "Upload and extract it in the repository" (a GitHub Actions run unpacks it there, deletes the zip and commits the files), "Extract on the phone, then upload the files", or "Upload the zip only". A zip with one top folder asks if the files go directly here or inside that folder. Unsafe paths (../, absolute) and __MACOSX / .git entries are ignored.
- Files over 40 MB are no longer refused at the picker (that check blocked the big-file options); the limit is now 2 GB.
- Beta needs a code: when you publish a beta you type a beta code (only its hash goes to GitHub). Testers switch beta on in Check for updates (Android), the NVDA Tools menu, ghm_update.beta_code (Python) or -Dghm.betaCode (Java), and must type the same code; without it they only get stable updates. A new code makes testers enter it again. The beta file itself is a normal public release file: the code controls who is offered the update inside the app, it is not a lock on the download link.

## Version 3.8: network reliability
- DNS: if the phone cannot look up api.github.com ("UnknownHostException / Unable to resolve host"), the app tries the lookup twice, then asks a secure DNS-over-HTTPS service (Cloudflare, then Google, reached by IP so no DNS is needed), then uses the address that worked last time. Switch in Settings > Network (on by default).
- Reading from GitHub (repository list, folder contents, commits, releases, Actions) is retried automatically 3 times on connection failures and 502/503/504, with short pauses. Writes are not repeated blindly; they keep their own safe retry rules.
- Clear messages: DNS problem, timeout, secure-connection problem, cut connection, cannot connect, each with what to do. 
- When the connection returns after a failed load, the list screen (home, files, commits, releases, branches, collaborators, actions, file view) reloads by itself.
- Error log header now shows the connection type (Wi-Fi / mobile data), whether internet is verified, VPN, and the Private DNS setting. DNS fallbacks and retries are written to the log.

## Version 3.9: Auto Update must never break a build
Found in a real build log (repository LuaDecryptor): the step "Add Auto Update to this build" stopped with "no Android app module found" and the whole build failed.
- inject.py (kit 9) finds the app module in many more project shapes: the plugin written as a version-catalog alias (alias(libs.plugins.android.application)), applicationId only, old layout with AndroidManifest.xml in the module folder.
- If versionCode or versionName is not a plain number/text (version catalog, variables), they are set in a small block at the end of the module's build file, so every build still gets a higher versionCode.
- If the module is still not found, it only prints a warning (::warning::) and the APK is built normally without Auto Update; the release step is skipped. The kit refreshes itself in your repositories (kit version 9).
- If the project does not compile with the update checker added, the workflow restores the files and builds again without it.
- The app checks for AndroidManifest.xml before adding Auto Update, and after the build it says whether an update release was really published.

## Version 3.10: update notification, one Update button, Install fixed
- Install bug (found by reading the code): the Install button ran tryInstall() while the "Update downloaded" dialog was still on screen, and tryInstall() refuses to start while a dialog is showing, so the first tap did nothing; the installer only opened after leaving the app and coming back. Now the dialog is closed first, then the installer is opened.
- The update dialog (Android, NVDA, Java, GitHub Manager itself) has one button: Update (Later is gone). The Back key still closes the Android dialog; it comes back at the next start. Lua asks "Press Enter to update".
- Notifications: every app built with Auto Update checks every hour in the background, also after the phone restarts (RECEIVE_BOOT_COMPLETED), and shows a notification with the app name, version and What's new (once per version). The permission is asked once at the first start (Android 13+). Android may delay the check while the phone is idle (Doze). There is no push server: without one an exact instant push is not possible.
- Kit version 10: repositories configured with older GitHub Manager versions get the new kit files the next time you build them with Auto Update on, so the new rules apply to them too. Apps already in users' hands change when they take this update.

## Version 3.11: the update never goes away, Install works at the first tap
Install: version 3.10 closes the "Update downloaded" dialog before starting the installer (the old code refused to start while that dialog was on screen). This release also removes every other way the installer could be blocked: the check that stopped it is gone, only the "Allow from this source" window is tracked, and if the system has no handler for the normal install intent the older install action is tried.
Also found: Update could do nothing when it was tapped while a version check was still running (the check and the download shared one flag). They are separate now.
Update available, every time:
- Every time the app is opened (a fresh start, or coming back from the background) it checks for a new version at once, not only every 30 minutes, and shows the update that is already known without waiting for the network.
- The dialog cannot be closed with Back or by touching outside. It comes back whenever the screen changes, after the installer is closed, and at the next opening, until the new version is installed.
- The background check runs every 30 minutes (also after a restart of the phone). The notification shows the app name, version and What's new once per version; tapping it opens the app, where the update dialog waits.
Kit version 11: build your apps again with GitHub Manager 3.11 (Auto Update on) so the new updater is inside them. People who already have an older build of your app keep the old behaviour until they take that one update.

## Version 3.12: Open with and Share
- GitHub Manager now appears in "Open with" for .zip files, folders, signing key backups (.json) and keystores, and in the Share menu (one file or many).
- After you choose it: your repositories are listed (type part of a name to search), then the folder in the repository (root, or type a path), and from there it is exactly like Attach: for a zip "Upload and extract it in the repository / Extract on the phone and upload the files / Upload the zip only", big file choices, commit message, upload.
- Folders: sent by file managers that "open" a folder with an external-storage address (most of them). Android needs All files access for the folder contents; the app says so when it cannot read it. Android's Share menu itself cannot share a folder: share the files, or open the folder with "Open with".
- Signing key: a key backup file (made by "Back up key and password in one file") or a keystore (.jks, .keystore, .p12, .pfx) sent to the app asks "Restore it as your signing key?" and does it. The same restore is under Signing key > Restore key from a backup file; the code behind both is now one function.
- The app opens as a single window (launch mode singleTask), so a file shared while the app is already open arrives in it.

## Version 3.13: big files, steady speed
Downloads (big APKs, release files, repository files)
- Parallel download: a file of 8 MB or more is split into 3 parts (4 parts from 48 MB) that download at the same time into the same file. One connection often runs fast and then slow; several together are steadier and usually faster. Every part resumes by itself (pause, lost connection, app restart). If the server cannot send parts, the normal single download is used. A part that keeps failing gives up after 6 tries without new bytes; the other routes (second address) still apply.
- The speed shown is smoothed (it no longer jumps every quarter of a second) and the time left is shown next to it. Bigger read buffer.
- The updater inside your apps now also continues a dropped APK download (up to 8 tries) instead of starting again.
Big zip files
- A zip over 60 MB is uploaded as a Release file (raw bytes, up to 2 GB), then GitHub Actions downloads it there, unpacks it, commits the files and deletes the zip file again. Any number of files. Files inside the zip over 95 MB cannot be stored in git: they are skipped with a warning, everything else is extracted.
- Extracting on the phone shows file by file progress and runs with the foreground notification, so it is not stopped when the app is hidden.
Checked by script: every vm.*, prefs.*, api.*, Storage.* and Screen.* name used in the screens exists, no private member is used from another file, and the imports of the common classes are present.
