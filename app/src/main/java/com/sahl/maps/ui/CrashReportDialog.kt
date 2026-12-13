package com.sahl.maps.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Typeface
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.aly.typography.ArabicDialogBuilder
import com.sahl.maps.R
import com.sahl.maps.data.CrashLogStore

/**
 * Clean Sahl-styled dialog showing the most recent local crash log with monospace
 * scrollable stack trace, one-tap Clipboard copy, and Dismiss action.
 */
object CrashReportDialog {

    fun show(
        activity: Activity,
        palette: SahlUiPalette,
        crashText: String,
        markSeenOnDismiss: Boolean
    ) {
        if (activity.isFinishing || activity.isDestroyed) return

        val accent = if (palette.isDark) palette.gold else palette.emerald

        val titleView = TextView(activity).apply {
            text = activity.getString(R.string.crash_report_title)
            setTextColor(accent)
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            setPadding(
                dp(activity, 20f),
                dp(activity, 18f),
                dp(activity, 20f),
                dp(activity, 6f)
            )
        }

        val traceView = TextView(activity).apply {
            text = crashText
            typeface = Typeface.MONOSPACE
            tag = "preserve-document-font"
            textSize = 11.5f
            setTextColor(palette.textPrimary)
            setTextIsSelectable(true)
            textDirection = View.TEXT_DIRECTION_LTR
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            setPadding(
                dp(activity, 12f),
                dp(activity, 10f),
                dp(activity, 12f),
                dp(activity, 10f)
            )
        }

        val scrollView = ScrollView(activity).apply {
            isVerticalScrollBarEnabled = true
            background = roundedDrawable(palette.innerBg, 12f, activity, palette.hairline, 1f)
            addView(
                traceView,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }

        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                dp(activity, 20f),
                dp(activity, 8f),
                dp(activity, 20f),
                dp(activity, 8f)
            )
            addView(
                scrollView,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(activity, 300f)
                )
            )
        }

        val dialog = ArabicDialogBuilder(activity)
            .setCustomTitle(titleView)
            .setView(container)
            .setPositiveButton(R.string.crash_report_copy, null)
            .setNegativeButton(R.string.crash_report_dismiss) { _, _ ->
                if (markSeenOnDismiss) {
                    CrashLogStore.markSeen(activity)
                }
            }
            .create()

        dialog.setOnCancelListener {
            if (markSeenOnDismiss) {
                CrashLogStore.markSeen(activity)
            }
        }

        dialog.setOnShowListener {
            dialog.window?.setBackgroundDrawable(
                roundedDrawable(palette.cardSurface, 20f, activity, palette.stroke, 1f)
            )
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.apply {
                setTextColor(accent)
                setOnClickListener {
                    val copied = runCatching {
                        val cm = activity.getSystemService(ClipboardManager::class.java)
                        cm?.setPrimaryClip(
                            ClipData.newPlainText(
                                activity.getString(R.string.crash_report_title),
                                crashText
                            )
                        )
                        cm != null
                    }.getOrDefault(false)
                    if (copied) {
                        Toast.makeText(activity, R.string.crash_report_copied, Toast.LENGTH_SHORT).show()
                    }
                }
            }
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(palette.textSecondary)
        }

        runCatching { dialog.show() }
    }
}
