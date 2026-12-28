package com.pocketquad.studio.studio

import android.app.ActivityManager
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Captures uncaught JVM exceptions + Galaxy Tab A RAM/heap state + last user UI breadcrumbs
 * to internal storage so crashes can be inspected directly on the tablet without ADB/PC.
 */
object CrashReporter {
    private const val HISTORY_FILE = "crash_history.log"
    private const val UNSEEN_FILE = "last_unseen_crash.txt"
    private const val CRUMB_FILE = "live_breadcrumbs.log"
    private const val SESSION_FLAG = "active_session.flag"
    private val breadcrumbs = ArrayDeque<String>()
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
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
            File(ctx.filesDir, SESSION_FLAG).writeText("started=$stamp | API=${Build.VERSION.SDK_INT}")
            breadcrumbs.clear()
            File(ctx.filesDir, CRUMB_FILE).writeText("")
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
        if (breadcrumbs.size >= 40) breadcrumbs.removeFirst()
        breadcrumbs.addLast("$ts  $action")
        val ctx = appContext ?: return
        val now = System.currentTimeMillis()
        if (now - lastDiskFlushMs >= 80L || action.contains("BLE") || action.contains("RTMP") || action.contains("MediaCodec") || action.contains("WebView")) {
            lastDiskFlushMs = now
            try {
                File(ctx.filesDir, CRUMB_FILE).writeText(breadcrumbs.joinToString("\n"))
            } catch (_: Throwable) {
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
        val f = File(context.filesDir, HISTORY_FILE)
        val mem = memorySummary(context)
        val logs = if (f.exists()) f.readText().ifBlank { "Henuz cokme kaydi yok." } else "Henuz cokme kaydi yok."
        return "Anlik Durum -> $mem\n\n$logs"
    }

    fun showDialog(context: Context, title: String = "Tani & Cokme Raporu", bodyOverride: String? = null) {
        val body = bodyOverride ?: readHistory(context)
        val tv = TextView(context).apply {
            text = body
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#E2E8F0"))
            setBackgroundColor(Color.parseColor("#0B111C"))
            val p = (12 * context.resources.displayMetrics.density).toInt()
            setPadding(p, p, p, p)
            setTextIsSelectable(true)
        }
        val scroll = ScrollView(context).apply { addView(tv) }
        AlertDialog.Builder(context)
            .setTitle(title)
            .setView(scroll)
            .setNeutralButton("Gecmisi Temizle") { _, _ ->
                try { File(context.filesDir, HISTORY_FILE).delete() } catch (_: Throwable) {}
            }
            .setPositiveButton("Kapat", null)
            .show()
    }
}
