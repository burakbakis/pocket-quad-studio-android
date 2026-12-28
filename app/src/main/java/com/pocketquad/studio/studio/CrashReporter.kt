package com.pocketquad.studio.studio

import android.app.ActivityManager
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Environment
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Captures uncaught JVM exceptions + Galaxy Tab A RAM/heap state + last user UI breadcrumbs
 * to internal storage so crashes can be inspected directly on the tablet without ADB/PC.
 */
object CrashReporter {
    private const val HISTORY_FILE = "crash_history.log"
    private const val UNSEEN_FILE = "last_unseen_crash.txt"
    private const val CRUMB_FILE = "live_breadcrumbs.log"
    private const val PREV_CRUMB_FILE = "prev_breadcrumbs.log"
    private const val SESSION_FLAG = "active_session.flag"
    private val breadcrumbs = ArrayDeque<String>()
    private val ioExec = Executors.newSingleThreadExecutor()
    private var appContext: Context? = null
    private var installed = false
    private var prevHandler: Thread.UncaughtExceptionHandler? = null
    private var lastDiskFlushMs = 0L

    private val ourHandler = Thread.UncaughtExceptionHandler { thread, throwable ->
        try {
            appContext?.let { writeCrash(it, thread, throwable) }
        } catch (_: Throwable) {
        }
        prevHandler?.uncaughtException(thread, throwable)
    }

    @Synchronized
    fun install(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        if (!installed) {
            installed = true
            val cur = Thread.getDefaultUncaughtExceptionHandler()
            if (cur !== ourHandler) prevHandler = cur
            Thread.setDefaultUncaughtExceptionHandler(ourHandler)
        } else {
            ensureHandlerTop(ctx)
        }
    }

    @Synchronized
    fun ensureHandlerTop(context: Context) {
        appContext = context.applicationContext
        val cur = Thread.getDefaultUncaughtExceptionHandler()
        if (cur !== ourHandler) {
            prevHandler = cur
            Thread.setDefaultUncaughtExceptionHandler(ourHandler)
        }
    }

    @Synchronized
    fun markSessionStart(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        try {
            val curCrumb = File(ctx.filesDir, CRUMB_FILE)
            if (curCrumb.exists() && curCrumb.length() > 0L) {
                File(ctx.filesDir, PREV_CRUMB_FILE).writeText(curCrumb.readText().takeLast(24000))
            }
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
            File(ctx.filesDir, SESSION_FLAG).writeText("started=$stamp | API=${Build.VERSION.SDK_INT}")
            breadcrumbs.clear()
            curCrumb.writeText("")
        } catch (_: Throwable) {
        }
    }

    @Synchronized
    fun markCleanExit(context: Context) {
        try {
            File(context.applicationContext.filesDir, SESSION_FLAG).delete()
        } catch (_: Throwable) {
        }
    }

    @Synchronized
    fun crumb(action: String) {
        val ts = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
        if (breadcrumbs.size >= 260) breadcrumbs.removeFirst()
        breadcrumbs.addLast("$ts  $action")
        val ctx = appContext ?: return
        val now = System.currentTimeMillis()
        val highPriority = action.contains("BLE") || action.contains("RTMP") || action.contains("MediaCodec") ||
            action.contains("WebView") || action.contains("HTTP") || action.contains("JS:") ||
            action.contains("ERR") || action.contains("probe") || action.contains("UDP")
        if (now - lastDiskFlushMs >= 120L || highPriority) {
            lastDiskFlushMs = now
            val snapshot = breadcrumbs.joinToString("\n")
            try {
                ioExec.execute {
                    try { File(ctx.filesDir, CRUMB_FILE).writeText(snapshot) } catch (_: Throwable) {}
                }
            } catch (_: Throwable) {
                try { File(ctx.filesDir, CRUMB_FILE).writeText(snapshot) } catch (_: Throwable) {}
            }
        }
    }

    fun memorySummary(context: Context): String {
        return try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val mi = ActivityManager.MemoryInfo()
            am?.getMemoryInfo(mi)
            val availMb = mi.availMem / (1024 * 1024)
            val totalMb = mi.totalMem / (1024 * 1024)
            val rt = Runtime.getRuntime()
            val usedHeapMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)
            val maxHeapMb = rt.maxMemory() / (1024 * 1024)
            "RAM: ${availMb}/${totalMb} MB bos (low=${mi.lowMemory}) | Java Heap: ${usedHeapMb}/${maxHeapMb} MB"
        } catch (_: Throwable) {
            "RAM bilgisi alinamadi"
        }
    }

    @Synchronized
    private fun writeCrash(context: Context, thread: Thread, throwable: Throwable) {
        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val report = buildString {
            appendLine("=== COKME RAPORU ($stamp) ===")
            appendLine("Cihaz: ${Build.MANUFACTURER} ${Build.MODEL} • Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("Thread: ${thread.name}")
            appendLine(memorySummary(context))
            appendLine("--- Son Islemler ---")
            if (breadcrumbs.isEmpty()) {
                appendLine("(kayit yok)")
            } else {
                breadcrumbs.forEach { appendLine(it) }
            }
            appendLine("--- Hata Izi (Stack Trace) ---")
            appendLine(sw.toString())
        }

        File(context.filesDir, UNSEEN_FILE).writeText(report)
        try { File(context.filesDir, SESSION_FLAG).delete() } catch (_: Throwable) {}
        val histFile = File(context.filesDir, HISTORY_FILE)
        val prev = if (histFile.exists()) histFile.readText() else ""
        val combined = (report + "\n" + prev).take(24000)
        histFile.writeText(combined)
    }

    fun consumeUnseenCrash(context: Context): String? {
        val ctx = context.applicationContext
        val f = File(ctx.filesDir, UNSEEN_FILE)
        if (f.exists()) {
            val txt = try { f.readText() } catch (_: Throwable) { null }
            try { f.delete() } catch (_: Throwable) {}
            try { File(ctx.filesDir, SESSION_FLAG).delete() } catch (_: Throwable) {}
            if (!txt.isNullOrBlank()) return txt
        }
        val flag = File(ctx.filesDir, SESSION_FLAG)
        if (flag.exists()) {
            val flagMeta = try { flag.readText() } catch (_: Throwable) { "" }
            val crumbs = try { File(ctx.filesDir, CRUMB_FILE).readText() } catch (_: Throwable) { "" }
            try { flag.delete() } catch (_: Throwable) {}
            val report = buildString {
                appendLine("=== ANORMAL KAPANMA (NATIVE / OS / RENDERER) ===")
                appendLine("Cihaz: ${Build.MANUFACTURER} ${Build.MODEL} • Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                appendLine("Onceki Oturum: $flagMeta")
                appendLine(memorySummary(ctx))
                appendLine("--- Kapanmadan Hemen Onceki Son Islemler ---")
                appendLine(crumbs.ifBlank { "(iz kaydi yok)" })
            }
            try {
                val histFile = File(ctx.filesDir, HISTORY_FILE)
                val prev = if (histFile.exists()) histFile.readText() else ""
                histFile.writeText((report + "\n" + prev).take(24000))
            } catch (_: Throwable) {}
            return report
        }
        return null
    }

    fun hasHistory(context: Context): Boolean {
        val f = File(context.applicationContext.filesDir, HISTORY_FILE)
        return f.exists() && f.length() > 10L
    }

    fun readHistory(context: Context): String {
        val ctx = context.applicationContext
        val f = File(ctx.filesDir, HISTORY_FILE)
        val mem = memorySummary(ctx)
        val live = synchronized(this) { breadcrumbs.joinToString("\n") }
            .ifBlank { try { File(ctx.filesDir, CRUMB_FILE).readText() } catch (_: Throwable) { "" } }
        val prevLive = try { File(ctx.filesDir, PREV_CRUMB_FILE).readText() } catch (_: Throwable) { "" }
        val crashes = if (f.exists()) f.readText().ifBlank { "(Henuz cokme kaydi yok)" } else "(Henuz cokme kaydi yok)"
        return buildString {
            appendLine("Cihaz: ${Build.MANUFACTURER} ${Build.MODEL} • Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("Anlik Durum -> $mem")
            appendLine()
            appendLine("=== CANLI ISLEM LOGU (BU OTURUM) ===")
            appendLine(live.ifBlank { "(henuz islem yok)" })
            if (prevLive.isNotBlank()) {
                appendLine()
                appendLine("=== ONCEKI OTURUM SON LOGLARI ===")
                appendLine(prevLive.takeLast(6000))
            }
            appendLine()
            appendLine("=== COKME / ANORMAL KAPANMA GECMISI ===")
            appendLine(crashes)
        }
    }

    fun exportLogFile(context: Context, extraDir: File? = null): String? {
        val body = readHistory(context)
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val dirs = listOfNotNull(
            extraDir,
            try { File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "PocketQuadStudio") } catch (_: Throwable) { null },
            File(context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: context.filesDir, "logs")
        )
        for (d in dirs) {
            try {
                d.mkdirs()
                val out = File(d, "pocket_quad_log_$stamp.txt")
                out.writeText(body)
                return out.absolutePath
            } catch (_: Throwable) {
            }
        }
        return null
    }

    fun showDialog(context: Context, title: String = "Canli Log & Tani Raporu", bodyOverride: String? = null) {
        val body = bodyOverride ?: readHistory(context)
        val tv = TextView(context).apply {
            text = body
            textSize = 10.5f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#E2E8F0"))
            setBackgroundColor(Color.parseColor("#0B111C"))
            val p = (12 * context.resources.displayMetrics.density).toInt()
            setPadding(p, p, p, p)
            setTextIsSelectable(true)
        }
        val scroll = ScrollView(context).apply {
            addView(tv)
            post { fullScroll(ScrollView.FOCUS_DOWN) }
        }
        AlertDialog.Builder(context)
            .setTitle(title)
            .setView(scroll)
            .setPositiveButton("Panoya Kopyala") { _, _ ->
                try {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("PocketQuadStudioLog", body))
                    val savedPath = exportLogFile(context)
                    val msg = if (savedPath != null) "Log kopyalandi ve kaydedildi: $savedPath" else "Tum log panoya kopyalandi"
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                } catch (_: Throwable) {
                }
            }
            .setNeutralButton("Temizle") { _, _ ->
                try { File(context.filesDir, HISTORY_FILE).delete() } catch (_: Throwable) {}
                try { File(context.filesDir, PREV_CRUMB_FILE).delete() } catch (_: Throwable) {}
                synchronized(this) { breadcrumbs.clear() }
                try { File(context.filesDir, CRUMB_FILE).writeText("") } catch (_: Throwable) {}
            }
            .setNegativeButton("Kapat", null)
            .show()
    }
}
