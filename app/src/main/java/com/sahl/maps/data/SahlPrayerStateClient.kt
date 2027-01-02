package com.sahl.maps.data

import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Snapshot of the live prayer state published by SahlAdhan via the Sahl Union provider.
 */
data class PrayerStateSnapshot(
    val nextPrayerName: String,
    val nextPrayerEpochMs: Long,
    val currentPrayerName: String?,
    val inPrayerWindow: Boolean,
    val isFriday: Boolean
)

/**
 * Reads live prayer state from `content://com.sahl.adhan.union/prayer_state` safely.
 * Returns `null` when SahlAdhan is not installed, permission is not granted, or the
 * provider is unavailable.
 */
object SahlPrayerStateClient {

    const val AUTHORITY = "com.sahl.adhan.union"
    const val CONTENT_URI_STRING = "content://com.sahl.adhan.union/prayer_state"
    const val SAHL_ADHAN_PACKAGE = "com.sahl.adhan"

    const val COL_NEXT_PRAYER_NAME = "next_prayer_name"
    const val COL_NEXT_PRAYER_EPOCH_MS = "next_prayer_epoch_ms"
    const val COL_CURRENT_PRAYER_NAME = "current_prayer_name"
    const val COL_IN_PRAYER_WINDOW = "in_prayer_window"
    const val COL_IS_FRIDAY = "is_friday"

    suspend fun query(context: Context): PrayerStateSnapshot? = withContext(Dispatchers.IO) {
        queryBlocking(context)
    }

    fun queryBlocking(context: Context): PrayerStateSnapshot? {
        val uri = Uri.parse(CONTENT_URI_STRING)
        return try {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return null
                parseCursor(cursor)
            }
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: Exception) {
            null
        }
    }

    fun isSahlAdhanInstalled(context: Context): Boolean {
        return try {
            context.packageManager.getLaunchIntentForPackage(SAHL_ADHAN_PACKAGE) != null
        } catch (_: Exception) {
            false
        }
    }

    fun launchIntent(context: Context): Intent? {
        return try {
            context.packageManager.getLaunchIntentForPackage(SAHL_ADHAN_PACKAGE)
                ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } catch (_: Exception) {
            null
        }
    }

    private fun parseCursor(cursor: Cursor): PrayerStateSnapshot? {
        val nextName = cursor.readStringOrNull(COL_NEXT_PRAYER_NAME)?.trim().orEmpty()
        val nextEpochMs = cursor.readLongOrDefault(COL_NEXT_PRAYER_EPOCH_MS, 0L)
        if (nextName.isEmpty() || nextEpochMs <= 0L) return null

        val currentName = cursor.readStringOrNull(COL_CURRENT_PRAYER_NAME)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        val inWindow = cursor.readBooleanOrDefault(COL_IN_PRAYER_WINDOW, false)
        val isFriday = cursor.readBooleanOrDefault(COL_IS_FRIDAY, false)

        return PrayerStateSnapshot(
            nextPrayerName = nextName,
            nextPrayerEpochMs = nextEpochMs,
            currentPrayerName = currentName,
            inPrayerWindow = inWindow,
            isFriday = isFriday
        )
    }

    private fun Cursor.readStringOrNull(column: String): String? {
        val idx = getColumnIndex(column)
        if (idx < 0 || isNull(idx)) return null
        return runCatching { getString(idx) }.getOrNull()
    }

    private fun Cursor.readLongOrDefault(column: String, defaultValue: Long): Long {
        val idx = getColumnIndex(column)
        if (idx < 0 || isNull(idx)) return defaultValue
        return runCatching { getLong(idx) }
            .getOrElse {
                runCatching { getString(idx)?.toLongOrNull() }.getOrNull() ?: defaultValue
            }
    }

    private fun Cursor.readBooleanOrDefault(column: String, defaultValue: Boolean): Boolean {
        val idx = getColumnIndex(column)
        if (idx < 0 || isNull(idx)) return defaultValue
        return when (getType(idx)) {
            Cursor.FIELD_TYPE_INTEGER -> getInt(idx) != 0
            Cursor.FIELD_TYPE_STRING -> {
                val raw = getString(idx)?.trim().orEmpty()
                raw.equals("true", ignoreCase = true) || raw == "1"
            }
            else -> defaultValue
        }
    }
}
