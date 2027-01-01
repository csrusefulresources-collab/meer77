package com.meernasir.githubmanager.build


const val WF = "build-apk.yml"
const val WF_RELEASE = "ghm-release.yml"
const val WF_UNZIP = "ghm-unzip.yml"
val SIGN_SECRETS = listOf("KEYSTORE_BASE64", "KEYSTORE_PASSWORD", "KEY_ALIAS", "KEY_PASSWORD")

class ProjectInfo(val kind: String, val dir: String, val hasWrapper: Boolean)

class YamlOpts(
    val kind: String,
    val dir: String,
    val branch: String,
    val mode: String, // debug | release | signed_release
    val hasWrapper: Boolean,
    /** Add the in-app updater at build time and publish a GitHub Release (gradle + signed_release only). */
    val autoUpdate: Boolean = false
)

/** Finds the Android Gradle / Flutter / Kivy project inside a repository tree (list of blob paths). */
fun detectProject(paths: List<String>): ProjectInfo? {
    class Best(val dir: String, val depth: Int)

    val best = HashMap<String, Best>()
    val wrapperDirs = HashSet<String>()
    val gradlewDirs = HashSet<String>()

    fun consider(kind: String, dir: String) {
        val depth = dir.count { it == '/' } + (if (dir.isEmpty()) 0 else 1)
        val cur = best[kind]
        if (cur == null || depth < cur.depth) best[kind] = Best(dir, depth)
    }

    for (p in paths) {
        if (p.startsWith("APK/")) continue
        val dir = if (p.contains("/")) p.substringBeforeLast("/") else ""
        val name = p.substringAfterLast("/")
        when (name) {
            "pubspec.yaml" -> consider("flutter", dir)
            "buildozer.spec" -> consider("buildozer", dir)
            "settings.gradle", "settings.gradle.kts" -> consider("gradle", dir)
            "build.gradle", "build.gradle.kts" -> consider("gradle_weak", dir)
            "gradlew" -> {
                consider("gradle_weak", dir)
                gradlewDirs.add(dir)
            }
            "gradle-wrapper.jar" -> if (dir.endsWith("gradle/wrapper")) {
                wrapperDirs.add(dir.removeSuffix("gradle/wrapper").removeSuffix("/"))
            }
        }
    }

    fun wrapper(dir: String) = gradlewDirs.contains(dir) && wrapperDirs.contains(dir)

    best["flutter"]?.let { return ProjectInfo("flutter", it.dir, false) }
    best["buildozer"]?.let { return ProjectInfo("buildozer", it.dir, false) }
    best["gradle"]?.let { return ProjectInfo("gradle", it.dir, wrapper(it.dir)) }
    best["gradle_weak"]?.let { return ProjectInfo("gradle", it.dir, wrapper(it.dir)) }
    return null
}

/** Builds the GitHub Actions workflow file. '§' is used in place of '$' to keep Kotlin strings simple. */
fun buildYaml(o: YamlOpts): String {
    val dir = if (o.dir.isNotEmpty()) o.dir else "."
    val isSigned = o.mode == "signed_release"
    val isRel = o.mode == "release" || isSigned
    val l = ArrayList<String>()
    fun add(s: String) { l.add(s) }

    add("name: Build APK")
    add("on:")
    add("  workflow_dispatch:")
    if (o.autoUpdate) {
        add("    inputs:")
        add("      version:")
        add("        description: Version name")
        add("        required: false")
        add("        default: ''")
        add("      notes:")
        add("        description: What is new in this update")
        add("        required: false")
        add("        default: ''")
        add("      channel:")
        add("        description: stable or beta")
        add("        required: false")
        add("        default: 'stable'")
        add("      beta_hash:")
        add("        description: Hash of the beta code (beta only)")
        add("        required: false")
        add("        default: ''")
    }
    add("jobs:")
    add("  build:")
    add("    runs-on: ubuntu-latest")
    add("    permissions:")
    add("      contents: write")
    add("    steps:")
    add("      - uses: actions/checkout@v4")

    fun java() {
        add("      - uses: actions/setup-java@v4")
        add("        with:")
        add("          distribution: temurin")
        add("          java-version: '17'")
    }

    when (o.kind) {
        "gradle" -> {
            java()
            add("      - uses: gradle/actions/setup-gradle@v4")
            if (!o.hasWrapper) {
                // No gradle-wrapper.jar in the repository: install a known Gradle version.
                add("        with:")
                add("          gradle-version: '8.9'")
            }
            if (o.autoUpdate) {
                add("      - name: Add Auto Update to this build")
                add("        env:")
                add("          GHM_VERSION: §{{ github.event.inputs.version }}")
                add("        run: python3 $KIT_DIR/inject.py")
            }
            add("      - name: Build APK")
            add("        working-directory: \"$dir\"")
            add("        run: |")
            val task = if (isRel) "assembleRelease" else "assembleDebug"
            if (o.autoUpdate) {
                // the APK must be built even when the update checker does not fit this project: build again without it
                add("          build() { if [ -f gradlew ] && [ -f gradle/wrapper/gradle-wrapper.jar ]; then chmod +x gradlew; ./gradlew $task --no-daemon; else gradle $task --no-daemon; fi; }")
                add("          if ! build; then")
                add("            if [ \"§GHM_INJECT\" = \"failed\" ]; then exit 1; fi")
                add("            echo \"::warning::The build failed with Auto Update added. Building again without Auto Update.\"")
                add("            git -C \"§GITHUB_WORKSPACE\" checkout -- .")
                add("            git -C \"§GITHUB_WORKSPACE\" clean -fdq -e APK")
                add("            echo \"GHM_INJECT=failed\" >> \"§GITHUB_ENV\"")
                add("            build")
                add("          fi")
            } else {
                add("          if [ -f gradlew ] && [ -f gradle/wrapper/gradle-wrapper.jar ]; then chmod +x gradlew; ./gradlew $task --no-daemon; else gradle $task --no-daemon; fi")
            }
        }
        "flutter" -> {
            java()
            add("      - uses: subosito/flutter-action@v2")
            add("        with:")
            add("          channel: stable")
            add("      - name: Build APK")
            add("        working-directory: \"$dir\"")
            add("        run: |")
            add("          flutter pub get")
            add(if (isRel) "          flutter build apk --release" else "          flutter build apk --debug")
        }
        else -> {
            add("      - name: Build with Buildozer")
            add("        uses: ArtemSBulgakov/buildozer-action@v1")
            add("        with:")
            add(if (isRel) "          command: buildozer android release" else "          command: buildozer android debug")
            add("          buildozer_version: stable")
            add("          workdir: \"$dir\"")
        }
    }

    fun collect() {
        add("          find . -type f -name '*.apk' \\( -path '*/outputs/*' -o -path '*/bin/*' \\) -not -path './APK/*' -not -path './.git/*' -print0 > /tmp/apk_list")
        add("          if [ ! -s /tmp/apk_list ]; then find . -type f -name '*.apk' -not -path './APK/*' -not -path './.git/*' -print0 > /tmp/apk_list; fi")
        add("          if [ ! -s /tmp/apk_list ]; then echo 'No APK file was produced by the build'; exit 1; fi")
    }

    if (isSigned) {
        add("      - name: Sign Release APK")
        add("        env:")
        add("          KEYSTORE_BASE64: §{{ secrets.KEYSTORE_BASE64 }}")
        add("          KEYSTORE_PASSWORD: §{{ secrets.KEYSTORE_PASSWORD }}")
        add("          KEY_ALIAS: §{{ secrets.KEY_ALIAS }}")
        add("          KEY_PASSWORD: §{{ secrets.KEY_PASSWORD }}")
        add("        run: |")
        add("          if [ -z \"§KEYSTORE_BASE64\" ] || [ -z \"§KEYSTORE_PASSWORD\" ] || [ -z \"§KEY_ALIAS\" ] || [ -z \"§KEY_PASSWORD\" ]; then")
        add("            echo \"Signing setup is missing. Open Signing Key Setup in GitHub Manager and tap Auto Setup.\"")
        add("            exit 1")
        add("          fi")
        add("          echo \"§KEYSTORE_BASE64\" | tr -d \"[:space:]\" | base64 -d > /tmp/release.keystore")
        add("          KS_TYPE=\"JKS\"")
        add("          if [ \"§(od -An -tx1 -N1 /tmp/release.keystore | tr -d \"[:space:]\")\" = \"30\" ]; then KS_TYPE=\"PKCS12\"; fi")
        add("          if ! keytool -list -keystore /tmp/release.keystore -storetype \"§KS_TYPE\" -storepass \"§KEYSTORE_PASSWORD\" -alias \"§KEY_ALIAS\" > /dev/null 2>&1; then")
        add("            echo \"The saved keystore password or alias does not match the keystore file. Open My Signing Key in GitHub Manager, create a new key, then run Auto Setup again.\"")
        add("            exit 1")
        add("          fi")
        add("          BT_DIR=§(ls -d \"§{ANDROID_HOME:-§ANDROID_SDK_ROOT}\"/build-tools/* 2>/dev/null | sort -V | tail -n 1)")
        add("          if [ -z \"§BT_DIR\" ]; then echo \"Android build-tools not found\"; exit 1; fi")
        add("          rm -rf /tmp/signed_apks && mkdir -p /tmp/signed_apks")
        collect()
        add("          while IFS= read -r -d \"\" apk; do")
        add("            BASE=§(basename \"§apk\" .apk)")
        add("            BASE=\"§{BASE%-unsigned}\"")
        add("            \"§BT_DIR/zipalign\" -f -p 4 \"§apk\" \"/tmp/§{BASE}-aligned.apk\"")
        add("            \"§BT_DIR/apksigner\" sign --ks /tmp/release.keystore --ks-type \"§KS_TYPE\" --ks-pass env:KEYSTORE_PASSWORD --ks-key-alias \"§KEY_ALIAS\" --key-pass env:KEY_PASSWORD --out \"/tmp/signed_apks/§{BASE}-signed.apk\" \"/tmp/§{BASE}-aligned.apk\"")
        add("            \"§BT_DIR/apksigner\" verify \"/tmp/signed_apks/§{BASE}-signed.apk\"")
        add("          done < /tmp/apk_list")
        add("          rm -f /tmp/release.keystore")
        add("          ls /tmp/signed_apks/*.apk")
    }

    add("      - name: Save APK in the APK folder")
    add("        run: |")
    add("          git config --global --add safe.directory \"§GITHUB_WORKSPACE\"")
    if (isSigned) {
        add("          git checkout -- . || true")
        add("          rm -rf APK && mkdir -p APK")
        add("          cp /tmp/signed_apks/*.apk APK/")
    } else {
        add("          rm -rf /tmp/apks && mkdir -p /tmp/apks")
        collect()
        add("          while IFS= read -r -d \"\" apk; do cp \"§apk\" /tmp/apks/; done < /tmp/apk_list")
        add("          git checkout -- . || true")
        add("          rm -rf APK && mkdir -p APK")
        add("          cp /tmp/apks/*.apk APK/")
    }
    add("          git config user.name \"github-actions[bot]\"")
    add("          git config user.email \"github-actions[bot]@users.noreply.github.com\"")
    add("          git add -A -f APK")
    add("          git commit -m \"Add built APK [skip ci]\" || echo \"Nothing new to commit\"")
    add("          git pull --rebase --autostash origin \"${o.branch}\" || true")
    add("          git push origin \"HEAD:refs/heads/${o.branch}\"")
    if (o.autoUpdate) {
        add("      - name: Publish release for Auto Update")
        add("        if: env.GHM_INJECT != 'failed'")
        add("        env:")
        add("          GH_TOKEN: §{{ github.token }}")
        add("          GH_REPO: §{{ github.repository }}")
        add("          NOTES: §{{ github.event.inputs.notes }}")
        add("          CHANNEL: §{{ github.event.inputs.channel }}")
        add("          BETA_HASH: §{{ github.event.inputs.beta_hash }}")
        add("        run: |")
        add("          APK=§(ls APK/*.apk | head -n 1)")
        add("          BT_DIR=§(ls -d \"§{ANDROID_HOME:-§ANDROID_SDK_ROOT}\"/build-tools/* 2>/dev/null | sort -V | tail -n 1)")
        add("          INFO=§(\"§BT_DIR/aapt2\" dump badging \"§APK\" | head -n 1)")
        add("          VCODE=§(echo \"§INFO\" | sed -n \"s/.*versionCode='\\([0-9]*\\)'.*/\\1/p\")")
        add("          VNAME=§(echo \"§INFO\" | sed -n \"s/.*versionName='\\([^']*\\)'.*/\\1/p\")")
        add("          if [ -z \"§VCODE\" ]; then echo \"Could not read versionCode from the APK\"; exit 1; fi")
        add("          TAG=\"v§{VNAME:-0}-§VCODE\"")
        add("          { if [ -n \"§NOTES\" ]; then echo \"§NOTES\"; else echo \"Update §VNAME\"; fi; echo; echo \"---\"; echo \"versionCode: §VCODE\"; } > /tmp/notes.txt")
        add("          SHA=§(sha256sum \"§APK\" | cut -d' ' -f1)")
        add("          export VCODE VNAME APK SHA")
        add("          python3 -c \"import json,os; print(json.dumps({'versionCode':int(os.environ['VCODE']),'versionName':os.environ['VNAME'],'whatsNew':os.environ.get('NOTES',''),'apk':os.path.basename(os.environ['APK']),'size':os.path.getsize(os.environ['APK']),'sha256':os.environ['SHA'],'channel':os.environ.get('CHANNEL') or 'stable','betaCodeHash':os.environ.get('BETA_HASH') or ''}))\" > /tmp/update.json")
        add("          if [ \"§CHANNEL\" = \"beta\" ]; then")
        add("            gh release delete beta --yes --cleanup-tag || true")
        add("            gh release create beta \"§APK\" /tmp/update.json --prerelease --title \"§{VNAME:-Update} (§VCODE) beta\" --notes-file /tmp/notes.txt --target \"${o.branch}\"")
        add("          else")
        add("            gh release create \"§TAG\" \"§APK\" /tmp/update.json --title \"§{VNAME:-Update} (§VCODE)\" --notes-file /tmp/notes.txt --target \"${o.branch}\" || { gh release upload \"§TAG\" \"§APK\" /tmp/update.json --clobber && gh release edit \"§TAG\" --notes-file /tmp/notes.txt; }")
        add("          fi")
    }
    add("      - uses: actions/upload-artifact@v4")
    add("        with:")
    val artName = if (isSigned) "app-release-signed" else if (isRel) "app-release" else "app-debug"
    add("          name: \"$artName\"")
    add("          path: \"APK/*.apk\"")
    add("          if-no-files-found: warn")
    return l.joinToString("\n").replace('§', '$') + "\n"
}


/**
 * Workflow that builds and publishes an update release for NVDA add-ons, Python, Lua and Java/Kotlin (JVM)
 * projects. All the work is done by .github/ghm-autoupdate/release.py (part of the Auto Update kit).
 */
fun buildReleaseYaml(kind: String, branch: String): String {
    val sb = StringBuilder()
    fun add(t: String) { sb.append(t).append('\n') }
    add("name: GHM Release")
    add("on:")
    add("  workflow_dispatch:")
    add("    inputs:")
    add("      version:")
    add("        description: Version name")
    add("        required: false")
    add("        default: ''")
    add("      notes:")
    add("        description: What is new in this update")
    add("        required: false")
    add("        default: ''")
    add("      publish:")
    add("        description: Publish a GitHub Release (false = only build the file)")
    add("        required: false")
    add("        default: 'true'")
    add("      channel:")
    add("        description: stable or beta")
    add("        required: false")
    add("        default: 'stable'")
    add("      beta_hash:")
    add("        description: Hash of the beta code (beta only)")
    add("        required: false")
    add("        default: ''")
    add("permissions:")
    add("  contents: write")
    add("jobs:")
    add("  release:")
    add("    runs-on: " + (if (kind == "pyexe") "windows-latest" else "ubuntu-latest"))
    add("    steps:")
    add("      - uses: actions/checkout@v4")
    add("      - uses: actions/setup-python@v5")
    add("        with:")
    add("          python-version: '3.11'")
    if (kind == "jvm") {
        add("      - uses: actions/setup-java@v4")
        add("        with:")
        add("          distribution: temurin")
        add("          java-version: '17'")
    }
    add("      - name: Build and publish update release")
    add("        env:")
    add("          GH_TOKEN: §{{ github.token }}")
    add("          GH_REPO: §{{ github.repository }}")
    add("          GHM_KIND: $kind")
    add("          GHM_BRANCH: '$branch'")
    add("          GHM_VERSION: §{{ github.event.inputs.version }}")
    add("          GHM_NOTES: §{{ github.event.inputs.notes }}")
    add("          GHM_PUBLISH: §{{ github.event.inputs.publish }}")
    add("          GHM_CHANNEL: §{{ github.event.inputs.channel }}")
    add("          GHM_BETA_HASH: §{{ github.event.inputs.beta_hash }}")
    add("        run: " + (if (kind == "pyexe") "python " else "python3 ") + "$KIT_DIR/release.py")
    return sb.toString().replace('§', '$')
}


/** Workflow that extracts uploaded zip files inside the repository (the work is done by unzip.py of the kit). */
fun buildUnzipYaml(): String {
    val sb = StringBuilder()
    fun add(t: String) { sb.append(t).append('\n') }
    add("name: GHM Unzip")
    add("on:")
    add("  workflow_dispatch:")
    add("    inputs:")
    add("      zips:")
    add("        description: Zip files in the repository or release assets (release:TAG:NAME), separated by |")
    add("        required: true")
    add("      dest:")
    add("        description: Folder to extract into (empty = repository root)")
    add("        required: false")
    add("        default: ''")
    add("      flatten:")
    add("        description: Skip the single top folder of a zip")
    add("        required: false")
    add("        default: 'true'")
    add("permissions:")
    add("  contents: write")
    add("jobs:")
    add("  unzip:")
    add("    runs-on: ubuntu-latest")
    add("    steps:")
    add("      - uses: actions/checkout@v4")
    add("      - uses: actions/setup-python@v5")
    add("        with:")
    add("          python-version: '3.11'")
    add("      - name: Extract the zip files")
    add("        env:")
    add("          GH_TOKEN: §{{ github.token }}")
    add("          GH_REPO: §{{ github.repository }}")
    add("          GHM_ZIPS: §{{ github.event.inputs.zips }}")
    add("          GHM_DEST: §{{ github.event.inputs.dest }}")
    add("          GHM_FLATTEN: §{{ github.event.inputs.flatten }}")
    add("        run: python3 $KIT_DIR/unzip.py")
    return sb.toString().replace('§', '$')
}
