package com.maglev.engine

import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Bounded, redacted crash records in app-private storage; nothing is uploaded. */
object CrashStore {
    const val DIR = "crashes"
    const val CRASH_PREFIX = "crash-"
    const val EXITS_PREFIX = "exits-"
    private const val MAX_RECORDS = 10
    private const val MAX_CHARS = 16 * 1024
    private const val PREFS = "maglev_crash"
    private const val SEEN_FILES = "seen_files"
    private val privatePath = Regex("""/(?:storage|sdcard|data/(?:user|data)|mnt/(?:sdcard|media_rw))\b[^\s)'\",;]*""")

    fun dir(c: Context) = File(c.filesDir, DIR)

    private fun scrub(text: String): String = privatePath.replace(DebugLogRedactor.redact(text), "<path>")

    fun write(c: Context, prefix: String, timeMs: Long, body: String) {
        try {
            val folder = dir(c)
            if (!folder.isDirectory && !folder.mkdirs()) return
            File(folder, "%s%013d-%d.txt".format(Locale.US, prefix, timeMs, Thread.currentThread().id))
                .writeText(scrub(body).take(MAX_CHARS), Charsets.UTF_8)
            folder.listFiles()?.filter { it.isFile && it.name.startsWith(prefix) }
                ?.sortedBy { it.name }?.let { files -> files.take((files.size - MAX_RECORDS).coerceAtLeast(0)).forEach { it.delete() } }
        } catch (_: Throwable) {
            // Diagnostics must never interfere with the original failure.
        }
    }

    /** Returns new records once for the startup report. Files remain available to the debug-log export. */
    fun takeUnseen(c: Context): String {
        return try {
            val prefs = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val seen = prefs.getStringSet(SEEN_FILES, emptySet())?.toSet() ?: emptySet()
            val files = dir(c).listFiles()?.filter {
                it.isFile && (it.name.startsWith(CRASH_PREFIX) || it.name.startsWith(EXITS_PREFIX)) &&
                    it.name !in seen
            }?.sortedByDescending { it.name } ?: emptyList()
            if (files.isEmpty()) return ""
            val out = files.joinToString("\n\n") { it.readText(Charsets.UTF_8) }.take(48 * 1024)
            val boundedSeen = (seen + files.map { it.name }).sorted().takeLast(50).toSet()
            prefs.edit().putStringSet(SEEN_FILES, boundedSeen).apply()
            out
        } catch (_: Throwable) {
            ""
        }
    }

    fun reportSection(c: Context): String = try {
        val files = dir(c).listFiles()?.filter {
            it.isFile && (it.name.startsWith(CRASH_PREFIX) || it.name.startsWith(EXITS_PREFIX))
        }?.sortedByDescending { it.name } ?: emptyList()
        if (files.isEmpty()) "(none recorded)" else files.joinToString("\n\n") { it.readText(Charsets.UTF_8) }.take(48 * 1024)
    } catch (_: Throwable) { "(records unavailable)" }

    fun time(ms: Long): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(ms))
}

/** Installs before app code runs and harvests Android's retained process-exit history. */
class CrashInitProvider : android.content.ContentProvider() {
    override fun onCreate(): Boolean {
        val app = context?.applicationContext ?: return false
        try {
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, error ->
                try {
                    val info = app.packageManager.getPackageInfo(app.packageName, 0)
                    @Suppress("DEPRECATION")
                    val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
                    val now = System.currentTimeMillis()
                    val text = buildString {
                        append("Maglev uncaught exception\nTime: ").append(CrashStore.time(now))
                        append("\nThread: ").append(thread.name)
                        append("\nApp: ").append(info.versionName).append(" (").append(code).append(')')
                        append("\nAndroid: ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
                        append(android.util.Log.getStackTraceString(error))
                    }
                    CrashStore.write(app, CrashStore.CRASH_PREFIX, now, text)
                } catch (_: Throwable) {
                    // Preserve the platform's normal crash handling even if recording fails.
                }
                previous?.uncaughtException(thread, error)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) collectExitReasons(app)
        } catch (_: Throwable) {
            // A diagnostics failure must not prevent app startup.
        }
        return true
    }

    private fun collectExitReasons(app: Context) {
        try {
            val prefs = app.getSharedPreferences("maglev_crash", Context.MODE_PRIVATE)
            val last = prefs.getLong("exit_seen_at", 0L)
            val manager = app.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            val fresh = manager.getHistoricalProcessExitReasons(app.packageName, 0, 12)
                .filter { it.timestamp > last }.sortedBy { it.timestamp }
            if (fresh.isEmpty()) return
            val reportable = fresh.filter { it.reason in setOf(
                android.app.ApplicationExitInfo.REASON_ANR, android.app.ApplicationExitInfo.REASON_CRASH,
                android.app.ApplicationExitInfo.REASON_CRASH_NATIVE, android.app.ApplicationExitInfo.REASON_LOW_MEMORY,
                android.app.ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE, android.app.ApplicationExitInfo.REASON_INITIALIZATION_FAILURE,
            ) }
            val text = buildString {
                append("Maglev previous process exits\n")
                for (exit in reportable) {
                    append(CrashStore.time(exit.timestamp)).append(" reason=")
                    append(reason(exit.reason)).append(" status=").append(exit.status)
                    append(" importance=").append(exit.importance)
                    append(" pss=").append(exit.pss).append("KB rss=").append(exit.rss).append("KB")
                    append(" process=").append(exit.processName)
                    exit.description?.takeIf { it.isNotBlank() }?.let { append(" description=").append(it) }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                        (exit.reason == android.app.ApplicationExitInfo.REASON_ANR ||
                            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && exit.reason == android.app.ApplicationExitInfo.REASON_CRASH_NATIVE))) {
                        val trace = readTrace(exit)
                        if (trace.isNotBlank()) append("\ntrace (capped at 64 KB):\n").append(trace)
                    }
                    append('\n')
                }
            }
            if (reportable.isNotEmpty()) CrashStore.write(app, CrashStore.EXITS_PREFIX, System.currentTimeMillis(), text)
            prefs.edit().putLong("exit_seen_at", fresh.last().timestamp).apply()
        } catch (_: Throwable) {
            // Historical exit data can be unavailable or removed by Android; continue startup quietly.
        }
    }

    private fun reason(value: Int): String = when (value) {
        android.app.ApplicationExitInfo.REASON_ANR -> "ANR"
        android.app.ApplicationExitInfo.REASON_CRASH -> "CRASH"
        android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        android.app.ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
        android.app.ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
        android.app.ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
        android.app.ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        android.app.ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
        android.app.ApplicationExitInfo.REASON_OTHER -> "OTHER"
        else -> "UNKNOWN($value)"
    }

    private fun readTrace(exit: android.app.ApplicationExitInfo): String {
        return try {
            val stream = exit.traceInputStream ?: return ""
            stream.use { input ->
                val buffer = ByteArray(4096)
                val out = java.io.ByteArrayOutputStream()
                while (out.size() < 64 * 1024) {
                    val count = input.read(buffer, 0, minOf(buffer.size, 64 * 1024 - out.size()))
                    if (count < 0) break
                    out.write(buffer, 0, count)
                }
                String(out.toByteArray(), Charsets.UTF_8)
            }
        } catch (_: Throwable) {
            ""
        }
    }

    override fun query(uri: android.net.Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): android.database.Cursor? = null
    override fun getType(uri: android.net.Uri): String? = null
    override fun insert(uri: android.net.Uri, values: android.content.ContentValues?): android.net.Uri? = null
    override fun delete(uri: android.net.Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: android.net.Uri, values: android.content.ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
