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
import java.net.URL

/**
 * Sahl Maps in-app auto-updater checking GitHub Releases (AliSherif1309/SahlMaps).
 */
object Updater {
    private const val REPO = "AliSherif1309/SahlMaps"

    data class Release(val code: Int, val name: String, val apkUrl: String, val notes: String)

    fun fetchNewer(): Release? = try {
        val con = (URL("https://api.github.com/repos/$REPO/releases/latest").openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 8000
            setRequestProperty("Accept", "application/vnd.github+json")
        }
        val j = JSONObject(con.inputStream.bufferedReader().readText())
        val tag = j.getString("tag_name")
        val code = tag.substringAfterLast('.').toIntOrNull() ?: 0
        val assets = j.getJSONArray("assets")
        var url = ""
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            val name = a.getString("name")
            if (name.endsWith(".apk")) {
                url = a.getString("browser_download_url")
                if (!name.contains("debug", ignoreCase = true)) break
            }
        }
        if (code > BuildConfig.VERSION_CODE && url.isNotEmpty()) {
            val firstLine = j.optString("body").lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
            Release(code, tag, url, firstLine)
        } else null
    } catch (_: Exception) {
        null
    }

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
