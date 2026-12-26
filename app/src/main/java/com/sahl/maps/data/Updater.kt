package com.sahl.maps.data

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.content.ContextCompat
import com.sahl.maps.BuildConfig
import com.sahl.maps.R
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException

/**
 * Sahl Maps in-app auto-updater checking GitHub Releases (AliSherif1309/SahlMaps).
 */
object Updater {
    internal const val REPO = "AliSherif1309/SahlMaps"
    internal const val API_LATEST_URL = "https://api.github.com/repos/$REPO/releases/latest"
    internal const val WEB_LATEST_URL = "https://github.com/$REPO/releases/latest"

    data class Release(val code: Int, val name: String, val apkUrl: String, val notes: String)

    sealed class CheckResult {
        data class UpdateAvailable(val release: Release) : CheckResult()
        data class UpToDate(val currentVersion: String) : CheckResult()
        data class Failed(val reason: String, val statusCode: Int? = null) : CheckResult()
    }

    internal data class HttpResponse(
        val code: Int,
        val body: String = "",
        val location: String? = null,
        val finalUrl: String? = null
    )

    internal fun parseVersionSegments(raw: String): List<Int>? {
        val cleaned = raw.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore('-')
            .substringBefore('+')
            .trim()
        if (cleaned.isEmpty()) return null
        val parts = cleaned.split('.')
        val segments = ArrayList<Int>(parts.size)
        for (p in parts) {
            if (p.isEmpty() || !p.all { it in '0'..'9' }) return null
            segments.add(p.toIntOrNull() ?: return null)
        }
        return segments
    }

    internal fun compareVersionsOrNull(a: String, b: String): Int? {
        val segA = parseVersionSegments(a) ?: return null
        val segB = parseVersionSegments(b) ?: return null
        val maxLen = maxOf(segA.size, segB.size)
        for (i in 0 until maxLen) {
            val va = segA.getOrElse(i) { 0 }
            val vb = segB.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }

    internal fun isNewerVersion(remoteTag: String, currentVersion: String): Boolean {
        val cmp = compareVersionsOrNull(remoteTag, currentVersion) ?: return false
        return cmp > 0
    }

    internal fun versionToCode(tag: String): Int {
        val segs = parseVersionSegments(tag) ?: return 0
        return segs.fold(0) { acc, s -> acc * 1000 + s.coerceIn(0, 999) }
    }

    internal fun isTrustedApkUrl(url: String): Boolean =
        url.startsWith("https://github.com/$REPO/releases/download/", ignoreCase = true) &&
            url.endsWith(".apk", ignoreCase = true)

    internal fun parseTagFromReleaseUrl(url: String): String? {
        val marker = "/releases/tag/"
        val idx = url.indexOf(marker)
        if (idx < 0) return null
        val raw = url.substring(idx + marker.length)
            .substringBefore('?')
            .substringBefore('#')
            .substringBefore('/')
            .trim()
        return raw.ifEmpty { null }
    }

    internal fun buildDirectApkUrl(tag: String): String =
        "https://github.com/$REPO/releases/download/$tag/SahlMaps-$tag.apk"

    private fun describeException(e: Exception): String = when (e) {
        is SocketTimeoutException -> "Timeout"
        is UnknownHostException -> "No connection"
        else -> e.message?.takeIf { it.isNotBlank() }?.take(60) ?: e.javaClass.simpleName
    }

    private fun httpGet(url: String, accept: String?, followRedirects: Boolean, userAgent: String): HttpResponse {
        val con = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 8000
            instanceFollowRedirects = followRedirects
            setRequestProperty("User-Agent", userAgent)
            if (accept != null) setRequestProperty("Accept", accept)
        }
        return try {
            val code = con.responseCode
            val location = con.getHeaderField("Location")
            val body = if (code in 200..299 && accept != null) {
                con.inputStream?.bufferedReader()?.use { it.readText() }.orEmpty()
            } else {
                ""
            }
            HttpResponse(
                code = code,
                body = body,
                location = location,
                finalUrl = con.url?.toString()
            )
        } finally {
            con.disconnect()
        }
    }

    internal fun checkForUpdate(
        currentVersion: String = BuildConfig.VERSION_NAME,
        apiRequest: () -> HttpResponse = {
            httpGet(
                url = API_LATEST_URL,
                accept = "application/vnd.github+json",
                followRedirects = true,
                userAgent = "SahlMaps/$currentVersion"
            )
        },
        webLatestRequest: () -> HttpResponse = {
            httpGet(
                url = WEB_LATEST_URL,
                accept = null,
                followRedirects = false,
                userAgent = "SahlMaps/$currentVersion"
            )
        }
    ): CheckResult {
        var failureReason: String? = null
        var failureStatus: Int? = null

        try {
            val resp = apiRequest()
            if (resp.code == 200) {
                val j = JSONObject(resp.body)
                val tag = j.optString("tag_name").trim()
                if (tag.isNotEmpty() && parseVersionSegments(tag) != null) {
                    val assets = j.optJSONArray("assets")
                    var url = ""
                    if (assets != null) {
                        for (i in 0 until assets.length()) {
                            val a = assets.getJSONObject(i)
                            val name = a.optString("name")
                            if (name.endsWith(".apk")) {
                                url = a.optString("browser_download_url")
                                if (!name.contains("debug", ignoreCase = true)) break
                            }
                        }
                    }
                    if (url.isEmpty() || !isTrustedApkUrl(url)) url = buildDirectApkUrl(tag)
                    return if (isNewerVersion(tag, currentVersion)) {
                        val firstLine = j.optString("body").lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
                        CheckResult.UpdateAvailable(Release(versionToCode(tag), tag, url, firstLine))
                    } else {
                        CheckResult.UpToDate(currentVersion)
                    }
                } else {
                    failureReason = "Invalid response"
                    failureStatus = 200
                }
            } else {
                failureReason = "HTTP ${resp.code}"
                failureStatus = resp.code
            }
        } catch (e: Exception) {
            failureReason = describeException(e)
            failureStatus = null
        }

        // Zero-rate-limit fallback via github.com/<repo>/releases/latest redirect Location.
        return try {
            val webResp = webLatestRequest()
            val candidateUrl = when {
                webResp.code in 300..399 -> webResp.location
                webResp.code == 200 -> webResp.finalUrl
                else -> null
            }
            val tag = candidateUrl?.let(::parseTagFromReleaseUrl)
            if (tag != null && parseVersionSegments(tag) != null) {
                if (isNewerVersion(tag, currentVersion)) {
                    CheckResult.UpdateAvailable(
                        Release(
                            code = versionToCode(tag),
                            name = tag,
                            apkUrl = buildDirectApkUrl(tag),
                            notes = ""
                        )
                    )
                } else {
                    CheckResult.UpToDate(currentVersion)
                }
            } else {
                val reason = failureReason ?: "HTTP ${webResp.code}"
                val status = failureStatus ?: webResp.code
                CheckResult.Failed(reason, status)
            }
        } catch (e: Exception) {
            CheckResult.Failed(failureReason ?: describeException(e), failureStatus)
        }
    }

    fun fetchNewer(): Release? = (checkForUpdate() as? CheckResult.UpdateAvailable)?.release

    fun downloadAndInstall(ctx: Context, r: Release) {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(r.apkUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun scheduleDaily(c: Context) {
        runCatching {
            val i = Intent(c, UpdateCheckReceiver::class.java)
            if (PendingIntent.getBroadcast(c, 4555, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE) != null) return@runCatching
            val pi = PendingIntent.getBroadcast(c, 4555, i, PendingIntent.FLAG_IMMUTABLE)
            c.getSystemService(AlarmManager::class.java)?.setInexactRepeating(
                AlarmManager.RTC,
                System.currentTimeMillis() + AlarmManager.INTERVAL_HOUR * 3,
                AlarmManager.INTERVAL_DAY,
                pi
            )
        }
    }

    fun dailyCheck(ctx: Context) {
        val p = ctx.getSharedPreferences("sahl_updates", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - p.getLong("lastUpdateCheck", 0) < 20 * 3600_000L) return
        p.edit().putLong("lastUpdateCheck", now).apply()
        val r = fetchNewer() ?: return
        if (p.getInt("notifiedCode", 0) == r.code) return
        p.edit().putInt("notifiedCode", r.code).apply()

        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel("updates", ctx.getString(R.string.update_check_btn), NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
        val launch = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName) ?: return
        val open = PendingIntent.getActivity(ctx, 5, launch, PendingIntent.FLAG_IMMUTABLE)
        try {
            val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(ctx, "updates")
            } else {
                @Suppress("DEPRECATION") Notification.Builder(ctx)
            }
            nm.notify(
                555,
                builder
                    .setSmallIcon(R.drawable.ic_notification_small)
                    .setColor(0xFF0B5D4B.toInt())
                    .setContentTitle(ctx.getString(R.string.update_available_fmt, r.name))
                    .setContentText(r.notes.ifBlank { ctx.getString(R.string.update_now_btn) })
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .build()
            )
        } catch (_: SecurityException) {
        }
    }
}

class UpdateCheckReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val done = goAsync()
        Thread {
            try {
                Updater.dailyCheck(c.applicationContext)
            } finally {
                done.finish()
            }
        }.start()
    }
}
