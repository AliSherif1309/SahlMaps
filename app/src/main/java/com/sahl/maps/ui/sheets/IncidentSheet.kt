package com.sahl.maps.ui.sheets

import android.graphics.Typeface
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.aly.typography.ArabicFonts
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.card.MaterialCardView
import com.sahl.maps.R
import com.sahl.maps.data.CameraType
import com.sahl.maps.data.HazardKind
import com.sahl.maps.data.TrafficIncident
import com.sahl.maps.ui.Formatters
import com.sahl.maps.ui.MainActivity
import com.sahl.maps.ui.SahlDesignComponents
import com.sahl.maps.ui.attachSahlPressSpring
import com.sahl.maps.ui.createSheetRoot
import com.sahl.maps.ui.dp
import com.sahl.maps.ui.roundedDrawable

internal fun MainActivity.showIncidentSheet(inc: TrafficIncident) {
    val sheet = BottomSheetDialog(this)
    val pal = palette()
    val amberCol = ContextCompat.getColor(this, R.color.sahl_traffic_amber)
    val kindLabel = when (inc.kind) {
        com.sahl.maps.data.IncidentKind.ACCIDENT -> getString(R.string.incident_kind_accident)
        com.sahl.maps.data.IncidentKind.ROADWORK -> getString(R.string.incident_kind_roadwork)
        com.sahl.maps.data.IncidentKind.CLOSURE -> getString(R.string.incident_kind_closure)
        com.sahl.maps.data.IncidentKind.JAM -> getString(R.string.incident_kind_jam)
        com.sahl.maps.data.IncidentKind.OTHER -> getString(R.string.incident_kind_other)
    }

    val root = createSheetRoot(this, pal).apply {
        addView(
            SahlDesignComponents.createSheetHeader(
                context = this@showIncidentSheet,
                pal = pal,
                iconRes = R.drawable.ic_warning,
                title = if (inc.roadName.isNotBlank()) "$kindLabel · ${inc.roadName}" else kindLabel,
                subtitle = if (inc.delaySeconds >= 60) getString(R.string.incident_delay_fmt, inc.delaySeconds / 60) else null,
                accentOverride = amberCol
            )
        )
        if (inc.description.isNotBlank()) {
            addView(TextView(this@showIncidentSheet).apply {
                text = inc.description
                setTextColor(pal.textPrimary)
                textSize = 14.5f
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                background = roundedDrawable(pal.innerBg, 14f, this@showIncidentSheet, pal.hairline, 1f)
                setPadding(dp(this@showIncidentSheet, 14f), dp(this@showIncidentSheet, 12f), dp(this@showIncidentSheet, 14f), dp(this@showIncidentSheet, 12f))
            })
        }
    }
    ArabicFonts.watchRoot(root)
    sheet.setContentView(root)
    sheet.show()
}

internal fun MainActivity.showCameraDetailSheet(cam: com.sahl.maps.data.CameraPin) {
    val sheet = BottomSheetDialog(this)
    val pal = palette()
    val typeLabel = app.navEngine.cameraTypeLabel(cam.type)
    val sourceLabel = when {
        cam.isCustom && cam.id.startsWith("cam_") -> getString(R.string.camera_source_custom)
        cam.isCustom || cam.id.startsWith("imp_", ignoreCase = true) ||
            cam.id.startsWith("csv", ignoreCase = true) ||
            cam.id.startsWith("geo", ignoreCase = true) -> getString(R.string.camera_source_imported)
        cam.id.startsWith("MCI-", ignoreCase = true) -> getString(R.string.camera_source_mapatlas)
        cam.id.startsWith("scw_", ignoreCase = true) -> getString(R.string.camera_source_speedcams)
        else -> getString(R.string.camera_source_osm)
    }
    val speedMatch = Regex("\\b(\\d{2,3})\\s*(?:km/h|kph)?\\b", RegexOption.IGNORE_CASE)
        .find(cam.label)?.groupValues?.getOrNull(1)

    val root = createSheetRoot(this, pal).apply {
        addView(
            SahlDesignComponents.createSheetHeader(
                context = this@showCameraDetailSheet,
                pal = pal,
                iconRes = R.drawable.ic_speed_camera,
                title = typeLabel,
                subtitle = getString(R.string.camera_source_fmt, sourceLabel)
            )
        )
        if (speedMatch != null) {
            addView(TextView(this@showCameraDetailSheet).apply {
                text = getString(R.string.camera_speed_limit_fmt, "$speedMatch ${getString(R.string.speed_unit)}")
                setTextColor(pal.textPrimary)
                textSize = 15f
                setTypeface(typeface, Typeface.BOLD)
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                background = roundedDrawable(pal.innerBg, 14f, this@showCameraDetailSheet, pal.hairline, 1f)
                setPadding(dp(this@showCameraDetailSheet, 14f), dp(this@showCameraDetailSheet, 10f), dp(this@showCameraDetailSheet, 14f), dp(this@showCameraDetailSheet, 10f))
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(this@showCameraDetailSheet, 12f)
            })
        } else if (cam.label.isNotBlank()) {
            addView(TextView(this@showCameraDetailSheet).apply {
                text = cam.label
                setTextColor(pal.textPrimary)
                textSize = 14f
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                background = roundedDrawable(pal.innerBg, 14f, this@showCameraDetailSheet, pal.hairline, 1f)
                setPadding(dp(this@showCameraDetailSheet, 14f), dp(this@showCameraDetailSheet, 10f), dp(this@showCameraDetailSheet, 14f), dp(this@showCameraDetailSheet, 10f))
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(this@showCameraDetailSheet, 12f)
            })
        }
        if (cam.isCustom) {
            addView(com.google.android.material.button.MaterialButton(this@showCameraDetailSheet).apply {
                text = getString(R.string.action_delete)
                setBackgroundColor(pal.innerBg)
                setTextColor(ContextCompat.getColor(this@showCameraDetailSheet, R.color.sahl_traffic_red))
                strokeColor = android.content.res.ColorStateList.valueOf(pal.hairline)
                strokeWidth = dp(this@showCameraDetailSheet, 1f)
                cornerRadius = dp(this@showCameraDetailSheet, 14f)
                minHeight = dp(this@showCameraDetailSheet, 46f)
                attachSahlPressSpring()
                setOnClickListener {
                    app.cameraStore.deleteCustomCamera(cam.id)
                    map?.getStyle { style ->
                        com.sahl.maps.ui.MapRouteRenderer.updateCameras(style, app.cameraStore.getAllCameras())
                    }
                    Toast.makeText(this@showCameraDetailSheet, R.string.camera_deleted_toast, Toast.LENGTH_SHORT).show()
                    sheet.dismiss()
                }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
    }
    ArabicFonts.watchRoot(root)
    sheet.setContentView(root)
    sheet.show()
}

internal fun MainActivity.showReportHazardSheet() {
    val sheet = BottomSheetDialog(this)
    val pal = palette()

    val root = createSheetRoot(this, pal).apply {
        addView(
            SahlDesignComponents.createSheetHeader(
                context = this@showReportHazardSheet,
                pal = pal,
                iconRes = R.drawable.ic_report,
                title = getString(R.string.report_hazard_title)
            )
        )
    }

    val grid = GridLayout(this).apply {
        columnCount = 2
        rowCount = 3
    }
    val items = listOf(
        Triple(HazardKind.ACCIDENT, R.string.hazard_accident, 0x30EF4444),
        Triple(HazardKind.TRAFFIC_JAM, R.string.hazard_jam, 0x30F59E0B),
        Triple(HazardKind.POLICE, R.string.hazard_police, 0x302563EB),
        Triple(HazardKind.SPEED_CAMERA, R.string.hazard_speed_camera, 0x30DB2777),
        Triple(HazardKind.HAZARD, R.string.hazard_road, 0x30EA580C),
        Triple(HazardKind.ROADWORK, R.string.hazard_roadwork, 0x30D97706)
    )

    items.forEach { (kind, labelRes, haloColor) ->
        val tileCard = MaterialCardView(this).apply {
            radius = dp(this@showReportHazardSheet, 16f).toFloat()
            setCardBackgroundColor(pal.innerBg)
            strokeColor = (haloColor and 0x00FFFFFF) or (if (pal.isDark) 0x55000000 else 0x44000000)
            strokeWidth = dp(this@showReportHazardSheet, 1f)
            cardElevation = 0f
            attachSahlPressSpring()
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                app.navEngine.reportHazard(kind)
                Toast.makeText(this@showReportHazardSheet, R.string.report_thanks, Toast.LENGTH_SHORT).show()
                sheet.dismiss()
            }
        }
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(this@showReportHazardSheet, 10f), dp(this@showReportHazardSheet, 14f), dp(this@showReportHazardSheet, 10f), dp(this@showReportHazardSheet, 14f))
            addView(ImageView(this@showReportHazardSheet).apply {
                setImageResource(Formatters.hazardIconRes(kind))
                background = roundedDrawable(haloColor, 22f, this@showReportHazardSheet)
                val p = dp(this@showReportHazardSheet, 10f)
                setPadding(p, p, p, p)
            }, LinearLayout.LayoutParams(dp(this@showReportHazardSheet, 44f), dp(this@showReportHazardSheet, 44f)))
            addView(TextView(this@showReportHazardSheet).apply {
                text = getString(labelRes)
                setTextColor(pal.textPrimary)
                textSize = 13f
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(0, dp(this@showReportHazardSheet, 8f), 0, 0)
            })
        }
        tileCard.addView(inner)
        val lp = GridLayout.LayoutParams().apply {
            width = 0
            height = GridLayout.LayoutParams.WRAP_CONTENT
            columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
            val m = dp(this@showReportHazardSheet, 5f)
            setMargins(m, m, m, m)
        }
        grid.addView(tileCard, lp)
    }
    root.addView(grid)

    root.addView(TextView(this@showReportHazardSheet).apply {
        text = getString(R.string.camera_save_section)
        setTextColor(if (pal.isDark) pal.gold else pal.emerald)
        textSize = 15f
        setTypeface(typeface, Typeface.BOLD)
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        setPadding(0, dp(this@showReportHazardSheet, 14f), 0, dp(this@showReportHazardSheet, 8f))
    })

    val camRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
    }
    val camTypes = listOf(
        CameraType.SPEED to R.string.camera_speed,
        CameraType.SEATBELT_PHONE to R.string.camera_seatbelt_phone,
        CameraType.RED_LIGHT to R.string.camera_red_light
    )
    camTypes.forEach { (type, labelRes) ->
        val camCard = MaterialCardView(this).apply {
            radius = dp(this@showReportHazardSheet, 14f).toFloat()
            setCardBackgroundColor(pal.innerBg)
            strokeColor = pal.hairline
            strokeWidth = dp(this@showReportHazardSheet, 1f)
            cardElevation = 0f
            attachSahlPressSpring()
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                app.navEngine.saveCustomCameraHere(type)
                val msg = getString(R.string.camera_saved_toast, getString(labelRes))
                Toast.makeText(this@showReportHazardSheet, msg, Toast.LENGTH_SHORT).show()
                sheet.dismiss()
            }
        }
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(this@showReportHazardSheet, 8f), dp(this@showReportHazardSheet, 10f), dp(this@showReportHazardSheet, 8f), dp(this@showReportHazardSheet, 10f))
            addView(ImageView(this@showReportHazardSheet).apply {
                setImageResource(R.drawable.ic_speed_camera)
                setColorFilter(pal.gold)
            }, LinearLayout.LayoutParams(dp(this@showReportHazardSheet, 22f), dp(this@showReportHazardSheet, 22f)))
            addView(TextView(this@showReportHazardSheet).apply {
                text = getString(labelRes)
                setTextColor(pal.textPrimary)
                textSize = 11f
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                maxLines = 2
                setPadding(0, dp(this@showReportHazardSheet, 6f), 0, 0)
            })
        }
        camCard.addView(inner)
        camRow.addView(camCard, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            val m = dp(this@showReportHazardSheet, 4f)
            setMargins(m, 0, m, 0)
        })
    }
    root.addView(camRow)

    ArabicFonts.watchRoot(root)
    sheet.setContentView(root)
    sheet.show()
}
