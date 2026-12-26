package com.meernasir.githubmanager.net

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * App-wide error log. When enabled (Settings > Error Log) every GitHub API error, network error and
 * upload failure is appended with a timestamp, HTTP status code and the exact response / exception text.
 * The log is kept in a private file so it survives app restarts, and [tick] changes on every write so the
 * Error Log screen shows new lines live.
 */
object ErrorLog {
    private const val MAX_BYTES = 400_000L
    private const val KEEP_BYTES = 250_000

    @Volatile var enabled: Boolean = false

    /** What the app was doing (Upload, Download, Build...); written into every entry. */
    @Volatile var feature: String = ""
    var tick by mutableIntStateOf(0)
        private set

    private var file: File? = null
    private var appCtx: Context? = null
    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()

    fun init(ctx: Context, on: Boolean) {
        appCtx = ctx.applicationContext
        file = File(ctx.applicationContext.filesDir, "error_log.txt")
        enabled = on
    }

    private fun now(): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US).format(Date())

    /** One entry. [code] 0 means no HTTP response (network failure / exception). */
    fun log(kind: String, where: String, code: Int?, message: String) {
        if (!enabled) return
        val f = file ?: return
        val sb = StringBuilder()
        sb.append('[').append(now()).append("] ").append(kind)
        if (code != null) sb.append("  HTTP ").append(if (code == 0) "none" else code.toString())
        sb.append('\n')
        if (feature.isNotEmpty()) sb.append("  while: ").append(feature).append('\n')
        if (where.isNotEmpty()) sb.append("  at: ").append(where).append('\n')
        val m = message.trim().take(4000)
        if (m.isNotEmpty()) sb.append("  ").append(m.replace("\n", "\n  ")).append('\n')
        sb.append('\n')
        synchronized(lock) {
            try {
                if (f.exists() && f.length() > MAX_BYTES) {
                    val all = f.readText()
                    val cut = all.takeLast(KEEP_BYTES)
                    val nl = cut.indexOf("\n[")
                    f.writeText(if (nl >= 0) cut.substring(nl + 1) else cut)
                }
                f.appendText(sb.toString())
            } catch (_: Exception) {
            }
        }
        main.post { tick++ }
    }

    fun logException(kind: String, where: String, e: Throwable) {
        log(kind, where, 0, e.javaClass.name + ": " + (e.message ?: "no message"))
    }

    /** Recorded entries only (no header). */
    fun entries(): String = synchronized(lock) {
        try { file?.takeIf { it.exists() }?.readText() ?: "" } catch (_: Exception) { "" }
    }

    fun clear() {
        synchronized(lock) { try { file?.delete() } catch (_: Exception) { } }
        main.post { tick++ }
    }

    /** Full text: device info header first, then every recorded entry. */
    fun fullText(): String {
        val e = entries()
        return deviceHeader() + "\n" + (if (e.isBlank()) "No errors recorded yet.\n" else e)
    }

    @Suppress("DEPRECATION")
    fun deviceHeader(): String {
        val ctx = appCtx
        val sb = StringBuilder()
        sb.append("===== GitHub Manager Error Log =====\n")
        sb.append("Generated: ").append(now()).append('\n')
        sb.append("Phone: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
            .append(" (device ").append(Build.DEVICE).append(", brand ").append(Build.BRAND).append(")\n")
        sb.append("Android: ").append(Build.VERSION.RELEASE).append(" (SDK ").append(Build.VERSION.SDK_INT).append(")")
        try { sb.append(", security patch ").append(Build.VERSION.SECURITY_PATCH) } catch (_: Throwable) { }
        sb.append('\n')
        sb.append("Build: ").append(Build.DISPLAY).append('\n')
        sb.append("CPU ABI: ").append(try { Build.SUPPORTED_ABIS.joinToString(", ") } catch (_: Throwable) { Build.CPU_ABI }).append('\n')
        sb.append("Hardware: ").append(Build.HARDWARE).append(", board ").append(Build.BOARD).append('\n')
        if (Build.VERSION.SDK_INT >= 31) {
            try { sb.append("SoC: ").append(Build.SOC_MANUFACTURER).append(' ').append(Build.SOC_MODEL).append('\n') } catch (_: Throwable) { }
        }
        sb.append("CPU cores: ").append(Runtime.getRuntime().availableProcessors()).append('\n')
        cpuInfoLines().forEach { sb.append("CPU info: ").append(it).append('\n') }
        if (ctx != null) {
            try {
                val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                val mi = ActivityManager.MemoryInfo()
                am.getMemoryInfo(mi)
                sb.append("RAM: ").append(fmtSize(mi.totalMem)).append(" total, ").append(fmtSize(mi.availMem)).append(" free\n")
            } catch (_: Throwable) { }
            try {
                val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
                val code = if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong()
                sb.append("App: GitHub Manager ").append(pi.versionName).append(" (code ").append(code).append(")\n")
            } catch (_: Throwable) { }
        }
        if (ctx != null) sb.append(networkFacts(ctx))
        sb.append("====================================\n")
        return sb.toString()
    }

    /** What kind of connection the phone has and its Private DNS setting: the first things to know for "Unable to resolve host". */
    private fun networkFacts(ctx: Context): String {
        val sb = StringBuilder()
        try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
            val n = cm.activeNetwork
            val c = if (n == null) null else cm.getNetworkCapabilities(n)
            if (c == null) {
                sb.append("Network: none active\n")
            } else {
                val kind = when {
                    c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                    c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile data"
                    c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
                    else -> "other"
                }
                sb.append("Network: ").append(kind)
                sb.append(if (c.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)) ", internet verified" else ", internet NOT verified")
                sb.append(if (c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) ", VPN on" else ", no VPN")
                sb.append('\n')
            }
        } catch (_: Throwable) {
        }
        try {
            val mode = android.provider.Settings.Global.getString(ctx.contentResolver, "private_dns_mode")
            if (mode != null) sb.append("Private DNS: ").append(mode).append('\n')
        } catch (_: Throwable) {
        }
        return sb.toString()
    }

    private fun cpuInfoLines(): List<String> {
        val out = LinkedHashSet<String>()
        try {
            File("/proc/cpuinfo").useLines { lines ->
                for (l in lines) {
                    val k = l.substringBefore(':').trim().lowercase()
                    if (k == "hardware" || k == "model name") {
                        out.add(l.substringAfter(':').trim())
                    }
                }
            }
        } catch (_: Throwable) {
        }
        return out.filter { it.isNotEmpty() }.take(3)
    }
}
