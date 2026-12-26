package com.sahl.maps.data

import android.content.Context
import android.os.Build
import com.sahl.maps.BuildConfig
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.IdentityHashMap
import java.util.Locale
import java.util.TimeZone

/**
 * Lightweight zero-dependency crash reporter storing the most recent uncaught exception
 * in app-private internal storage (`filesDir/last_crash.txt`) for in-app diagnosis.
 */
object CrashLogStore {

    const val CRASH_FILE_NAME = "last_crash.txt"
    private const val PENDING_FILE_NAME = "last_crash.pending"
    private const val MAX_REPORT_CHARS = 128 * 1024
    private const val MAX_CAUSE_DEPTH = 16
    private val lock = Any()

    fun crashFile(context: Context): File = File(context.filesDir, CRASH_FILE_NAME)

    private fun pendingFile(context: Context): File = File(context.filesDir, PENDING_FILE_NAME)

    fun install(context: Context) {
        val appContext = context.applicationContext ?: context
        synchronized(lock) {
            val prev = Thread.getDefaultUncaughtExceptionHandler()
            if (prev is ChainingHandler) return
            Thread.setDefaultUncaughtExceptionHandler(ChainingHandler(appContext, prev))
        }
    }

    fun recordCrash(
        context: Context,
        thread: Thread,
        throwable: Throwable,
        nowMs: Long = System.currentTimeMillis()
    ): String {
        val report = formatReport(
            threadName = thread.name,
            throwable = throwable,
            nowMs = nowMs
        )
        synchronized(lock) {
            val target = crashFile(context)
            target.parentFile?.mkdirs()
            writeSynchronously(target, report.toByteArray(Charsets.UTF_8))
            val pending = pendingFile(context)
            pending.parentFile?.mkdirs()
            writeSynchronously(pending, "1".toByteArray(Charsets.UTF_8))
        }
        return report
    }

    fun formatReport(
        threadName: String,
        throwable: Throwable,
        versionName: String = BuildConfig.VERSION_NAME,
        versionCode: Int = BuildConfig.VERSION_CODE,
        sdkInt: Int = Build.VERSION.SDK_INT,
        androidRelease: String = Build.VERSION.RELEASE ?: "unknown",
        manufacturer: String = Build.MANUFACTURER ?: "unknown",
        model: String = Build.MODEL ?: "unknown",
        nowMs: Long = System.currentTimeMillis()
    ): String {
        val utc = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date(nowMs))

        val sb = StringBuilder(2048)
        sb.append("Sahl Maps Crash Report\n")
        sb.append("Timestamp (UTC): ").append(utc).append('\n')
        sb.append("App Version: ").append(versionName).append(" (versionCode=").append(versionCode).append(")\n")
        sb.append("Android API: ").append(sdkInt).append(" (Android ").append(androidRelease).append(")\n")
        sb.append("Device: ").append(manufacturer).append(' ').append(model).append('\n')
        sb.append("Thread: ").append(threadName).append("\n\n")
        sb.append(formatThrowableChain(throwable))

        val raw = sb.toString()
        val full = scrubSecretsAndPii(raw)
        if (full.length <= MAX_REPORT_CHARS) return full
        val suffix = "\n... [truncated]"
        val keep = (MAX_REPORT_CHARS - suffix.length).coerceAtLeast(0)
        return full.substring(0, keep) + suffix
    }

    private val KEY_PARAM_REGEX = Regex("""([?&](?:key|api[_-]?key|token|access_token)=)[^&\s"'<>]+""", RegexOption.IGNORE_CASE)
    private val GOOGLE_KEY_REGEX = Regex("""AIza[0-9A-Za-z_\-]{20,}""")
    private val BEARER_REGEX = Regex("""(Bearer\s+)[A-Za-z0-9._\-]+""", RegexOption.IGNORE_CASE)
    private val EMAIL_REGEX = Regex("""[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}""")
    private val COORD_REGEX = Regex("""(?<![\d.])([+-]?\d{1,2}\.\d{4,})\s*,\s*([+-]?\d{1,3}\.\d{4,})(?![\d.])""")

    internal fun scrubSecretsAndPii(input: String): String {
        var out = KEY_PARAM_REGEX.replace(input, "$1<REDACTED>")
        out = GOOGLE_KEY_REGEX.replace(out, "AIza<REDACTED>")
        out = BEARER_REGEX.replace(out, "$1<REDACTED>")
        out = EMAIL_REGEX.replace(out, "<EMAIL>")
        out = COORD_REGEX.replace(out, "<LAT>,<LON>")
        return out
    }

    private fun formatThrowableChain(root: Throwable): String {
        val sb = StringBuilder(1024)
        val visited = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
        var cur: Throwable? = root
        var depth = 0
        while (cur != null && depth < MAX_CAUSE_DEPTH) {
            val current = cur
            if (!visited.add(current)) {
                sb.append("\t[CIRCULAR REFERENCE: ").append(current.javaClass.name).append("]\n")
                break
            }
            if (depth > 0) {
                sb.append("Caused by: ")
            }
            sb.append(current.javaClass.name)
            val msg = current.message
            if (!msg.isNullOrBlank()) {
                sb.append(": ").append(msg)
            }
            sb.append('\n')

            val trace = runCatching { current.stackTrace }.getOrNull().orEmpty()
            for (frame in trace) {
                sb.append("\tat ").append(frame).append('\n')
            }

            val suppressed = runCatching { current.suppressed }.getOrNull().orEmpty()
            for (sup in suppressed) {
                if (visited.add(sup)) {
                    sb.append("\tSuppressed: ").append(sup.javaClass.name)
                    val supMsg = sup.message
                    if (!supMsg.isNullOrBlank()) {
                        sb.append(": ").append(supMsg)
                    }
                    sb.append('\n')
                    val supTrace = runCatching { sup.stackTrace }.getOrNull().orEmpty()
                    for (frame in supTrace) {
                        sb.append("\t\tat ").append(frame).append('\n')
                    }
                }
            }

            cur = runCatching { current.cause }.getOrNull()
            depth++
        }
        if (cur != null && depth >= MAX_CAUSE_DEPTH) {
            sb.append("... [cause chain truncated at depth ").append(MAX_CAUSE_DEPTH).append("]\n")
        }
        return sb.toString().trimEnd()
    }

    private fun writeSynchronously(target: File, bytes: ByteArray) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        val tmpWritten = runCatching {
            FileOutputStream(tmp, false).use { out ->
                out.write(bytes)
                out.flush()
                runCatching { out.fd.sync() }
            }
            tmp.renameTo(target)
        }.getOrDefault(false)
        if (!tmpWritten) {
            runCatching { tmp.delete() }
            FileOutputStream(target, false).use { out ->
                out.write(bytes)
                out.flush()
                runCatching { out.fd.sync() }
            }
        }
    }

    fun hasPendingCrash(context: Context): Boolean = synchronized(lock) {
        runCatching {
            pendingFile(context).isFile && crashFile(context).isFile && crashFile(context).length() > 0L
        }.getOrDefault(false)
    }

    fun readLastCrash(context: Context): String? = synchronized(lock) {
        runCatching {
            crashFile(context)
                .takeIf { it.isFile }
                ?.readText(Charsets.UTF_8)
                ?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    fun readPendingCrash(context: Context): String? = synchronized(lock) {
        if (hasPendingCrash(context)) readLastCrash(context) else null
    }

    fun markSeen(context: Context) {
        synchronized(lock) {
            runCatching { pendingFile(context).delete() }
        }
    }

    fun clear(context: Context) {
        synchronized(lock) {
            runCatching { pendingFile(context).delete() }
            runCatching { crashFile(context).delete() }
        }
    }

    private class ChainingHandler(
        private val appContext: Context,
        private val previous: Thread.UncaughtExceptionHandler?
    ) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(thread: Thread, throwable: Throwable) {
            try {
                recordCrash(appContext, thread, throwable)
            } catch (_: Throwable) {
                // Never mask original exception if disk write fails
            } finally {
                previous?.uncaughtException(thread, throwable)
            }
        }
    }
}
