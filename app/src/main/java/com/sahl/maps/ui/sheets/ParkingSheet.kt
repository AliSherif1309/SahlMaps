package com.sahl.maps.ui.sheets

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.sahl.maps.R
import com.sahl.maps.data.ParkedCar
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.nav.GeoMath
import com.sahl.maps.ui.Formatters
import com.sahl.maps.ui.MainActivity
import com.sahl.maps.ui.createSheetRoot
import com.sahl.maps.ui.dp

internal fun MainActivity.showParkingSheet(parked: ParkedCar) {
    val sheet = BottomSheetDialog(this)
    val pal = palette()
    val textDark = ContextCompat.getColor(this, R.color.sahl_text_dark)
    val dist = GeoMath.distanceMeters(app.navEngine.state.value.displayLocation, parked.point).toInt()
    val timeStr = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT)
        .format(java.util.Date(parked.savedAtMillis))

    val root = createSheetRoot(this, pal).apply {
        addView(TextView(this@showParkingSheet).apply {
            text = getString(R.string.chip_parking)
            setTextColor(if (pal.isDark) pal.gold else pal.emerald)
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        })
        addView(TextView(this@showParkingSheet).apply {
            val distStr = Formatters.formatDistance(this@showParkingSheet, dist)
            val savedStr = getString(R.string.parking_saved_at_fmt, timeStr)
            text = if (parked.address.isNotBlank()) "$distStr · $savedStr · ${parked.address}"
            else "$distStr · $savedStr"
            setTextColor(pal.textSecondary)
            textSize = 13f
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            setPadding(0, dp(this@showParkingSheet, 4f), 0, dp(this@showParkingSheet, 16f))
        })
        addView(MaterialButton(this@showParkingSheet).apply {
            text = getString(R.string.parking_route_back)
            setIconResource(R.drawable.ic_nav_arrow)
            iconTint = ColorStateList.valueOf(pal.gold)
            setBackgroundColor(pal.emerald)
            setTextColor(textDark)
            cornerRadius = dp(this@showParkingSheet, 14f)
            minHeight = dp(this@showParkingSheet, 48f)
            setOnClickListener {
                sheet.dismiss()
                app.navEngine.previewRouteTo(
                    PlaceResult(
                        id = "parked_car",
                        name = getString(R.string.chip_parking),
                        address = parked.address,
                        point = parked.point
                    )
                )
            }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val row = LinearLayout(this@showParkingSheet).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(this@showParkingSheet, 10f), 0, 0)
        }
        row.addView(MaterialButton(this@showParkingSheet).apply {
            text = getString(R.string.parking_update_here)
            setBackgroundColor(pal.innerBg)
            setTextColor(if (pal.isDark) pal.gold else pal.emerald)
            strokeColor = ColorStateList.valueOf(pal.stroke)
            strokeWidth = dp(this@showParkingSheet, 1f)
            cornerRadius = dp(this@showParkingSheet, 14f)
            setOnClickListener {
                app.navEngine.saveParkedCarHere()
                refreshParkingChip()
                Toast.makeText(this@showParkingSheet, R.string.parking_saved_toast, Toast.LENGTH_SHORT).show()
                sheet.dismiss()
            }
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(this@showParkingSheet, 8f) })

        row.addView(MaterialButton(this@showParkingSheet).apply {
            text = getString(R.string.clear_search)
            setBackgroundColor(pal.innerBg)
            setTextColor(ContextCompat.getColor(this@showParkingSheet, R.color.sahl_traffic_red))
            strokeColor = ColorStateList.valueOf(pal.stroke)
            strokeWidth = dp(this@showParkingSheet, 1f)
            cornerRadius = dp(this@showParkingSheet, 14f)
            setOnClickListener {
                app.savedPlaces.parkedCar = null
                refreshParkingChip()
                Toast.makeText(this@showParkingSheet, R.string.parking_cleared_toast, Toast.LENGTH_SHORT).show()
                sheet.dismiss()
            }
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        addView(row)
    }
    sheet.setContentView(root)
    sheet.show()
}
