package com.sahl.maps.ui.sheets

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.aly.typography.ArabicDialogBuilder
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.sahl.maps.R
import com.sahl.maps.data.NavMode
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.QatarBluePlateQuery
import com.sahl.maps.data.QatarInwaniClient
import com.sahl.maps.data.SearchCoordinateHelper
import com.sahl.maps.nav.GeoMath
import com.sahl.maps.ui.Formatters
import com.sahl.maps.ui.MainActivity
import com.sahl.maps.ui.MapRouteRenderer
import com.sahl.maps.ui.NavAvatarPickerUi
import com.sahl.maps.ui.SahlDesignComponents
import com.sahl.maps.ui.attachSahlPressSpring
import com.sahl.maps.ui.buildHairlineDivider
import com.sahl.maps.ui.buildPlaceRow
import com.sahl.maps.ui.closeSearchOverlay
import com.sahl.maps.ui.createSheetRoot
import com.sahl.maps.ui.dp
import com.sahl.maps.ui.handleOverlayPlaceSelectedWithMode
import com.sahl.maps.ui.roundedDrawable
import com.sahl.maps.ui.runOverlaySearch
import kotlinx.coroutines.launch

internal fun MainActivity.showBluePlateDialog() {
    val pal = palette()
    fun makeField(hintRes: Int, maxLen: Int, imeAction: Int): EditText = EditText(this).apply {
        hint = getString(hintRes)
        inputType = InputType.TYPE_CLASS_NUMBER
        imeOptions = imeAction
        filters = arrayOf(InputFilter.LengthFilter(maxLen))
        setSingleLine()
        gravity = Gravity.CENTER
        textSize = 16f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(pal.textPrimary)
        setHintTextColor(pal.textSecondary)
        background = roundedDrawable(pal.innerBg, 12f, this@showBluePlateDialog, pal.stroke, 1f)
        setPadding(dp(this@showBluePlateDialog, 8f), dp(this@showBluePlateDialog, 12f), dp(this@showBluePlateDialog, 8f), dp(this@showBluePlateDialog, 12f))
    }

    val zoneInput = makeField(R.string.blue_plate_zone, 2, EditorInfo.IME_ACTION_NEXT)
    val streetInput = makeField(R.string.blue_plate_street, 3, EditorInfo.IME_ACTION_NEXT)
    val buildingInput = makeField(R.string.blue_plate_building_opt, 3, EditorInfo.IME_ACTION_SEARCH)

    fun labeledColumn(labelRes: Int, input: EditText): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(TextView(this@showBluePlateDialog).apply {
            text = getString(labelRes)
            setTextColor(pal.textSecondary)
            textSize = 11.5f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(this@showBluePlateDialog, 4f))
        })
        addView(input, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))
    }

    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(dp(this@showBluePlateDialog, 18f), dp(this@showBluePlateDialog, 12f), dp(this@showBluePlateDialog, 18f), dp(this@showBluePlateDialog, 6f))
        addView(labeledColumn(R.string.blue_plate_zone, zoneInput), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(this@showBluePlateDialog, 8f)
        })
        addView(labeledColumn(R.string.blue_plate_street, streetInput), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(this@showBluePlateDialog, 8f)
        })
        addView(labeledColumn(R.string.blue_plate_building_opt, buildingInput), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.15f))
    }

    val dialog = ArabicDialogBuilder(this)
        .setTitle(R.string.blue_plate_dialog_title)
        .setView(row)
        .setPositiveButton(R.string.blue_plate_search_action, null)
        .setNegativeButton(R.string.cancel, null)
        .create()

    fun submitBluePlate() {
        val z = SearchCoordinateHelper.normalizeDigitsAndSeparators(zoneInput.text.toString()).trim().toIntOrNull()
        val s = SearchCoordinateHelper.normalizeDigitsAndSeparators(streetInput.text.toString()).trim().toIntOrNull()
        val bRaw = SearchCoordinateHelper.normalizeDigitsAndSeparators(buildingInput.text.toString()).trim()
        val b = if (bRaw.isEmpty()) null else bRaw.toIntOrNull()
        if (z == null || z !in 1..99 || s == null || s !in 1..999 || (bRaw.isNotEmpty() && (b == null || b !in 1..999))) {
            Toast.makeText(this, R.string.blue_plate_invalid_input, Toast.LENGTH_SHORT).show()
            return
        }
        dialog.dismiss()
        hideKeyboard()
        val query = QatarBluePlateQuery(zone = z, street = s, building = b)
        val isArabic = Formatters.isArabic(this)
        searchOverlayProgress.visibility = View.VISIBLE
        lifecycleScope.launch {
            val record = QatarInwaniClient.lookup(query)
            searchOverlayProgress.visibility = View.GONE
            if (record != null) {
                val formattedPlace = QatarInwaniClient.formatBluePlatePlace(record, isArabic)
                val capturedMode = searchOverlayMode
                closeSearchOverlay()
                handleOverlayPlaceSelectedWithMode(formattedPlace, capturedMode)
            } else {
                val fallback = query.toFallbackSearchQuery()
                searchOverlayInput.setText(fallback)
                searchOverlayInput.setSelection(fallback.length)
                runOverlaySearch(fallback, showErrorToast = true)
            }
        }
    }

    buildingInput.setOnEditorActionListener { _, actionId, event ->
        val isSubmit = actionId == EditorInfo.IME_ACTION_SEARCH ||
            actionId == EditorInfo.IME_ACTION_DONE ||
            (actionId == EditorInfo.IME_NULL && event?.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_ENTER)
        if (isSubmit) {
            submitBluePlate()
            true
        } else {
            false
        }
    }

    dialog.setOnShowListener {
        dialog.window?.setBackgroundDrawable(roundedDrawable(pal.cardSurface, 20f, this, pal.stroke, 1f))
        val accent = if (pal.isDark) pal.gold else pal.emerald
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)?.apply {
            setTextColor(accent)
            setOnClickListener { submitBluePlate() }
        }
        dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE)?.setTextColor(pal.textSecondary)
        dialog.findViewById<TextView>(android.R.id.title)?.setTextColor(accent)
        zoneInput.requestFocus()
        val imm = getSystemService(InputMethodManager::class.java)
        zoneInput.postDelayed({ imm?.showSoftInput(zoneInput, InputMethodManager.SHOW_IMPLICIT) }, 80L)
    }
    dialog.show()
}

internal fun MainActivity.showNavAvatarPickerSheet() {
    val sheet = BottomSheetDialog(this)
    val pal = palette()
    val root = createSheetRoot(this, pal)
    root.addView(TextView(this).apply {
        text = getString(R.string.settings_nav_avatar_title)
        setTextColor(if (pal.isDark) pal.gold else pal.emerald)
        textSize = 18f
        setTypeface(typeface, Typeface.BOLD)
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        setPadding(0, 0, 0, dp(this@showNavAvatarPickerSheet, 12f))
    })
    root.addView(
        NavAvatarPickerUi.buildVehiclePuckPickerContent(
            context = this,
            pal = pal,
            initialPuckStyle = app.prefs.vehiclePuckStyle,
            initialSizeScale = app.prefs.puckSizeScale,
            onSizeScaleChanged = { scale ->
                app.prefs.puckSizeScale = scale
                map?.getStyle { style ->
                    MapRouteRenderer.updateVehiclePuck(
                        style = style,
                        puckStyle = app.prefs.vehiclePuckStyle,
                        isCarSurface = false,
                        isNavigating = app.navEngine.state.value.mode == NavMode.NAVIGATING,
                        sizeScale = scale
                    )
                }
            }
        ) { puckStyle ->
            app.prefs.vehiclePuckStyle = puckStyle
            val avStyle = puckStyle.toNavAvatarStyle()
            val avColor = puckStyle.toNavAvatarColor()
            app.prefs.navAvatarStyle = avStyle
            app.prefs.navAvatarColor = avColor
            lastAppliedAvatarStyle = avStyle
            lastAppliedAvatarColor = avColor
            map?.getStyle { style ->
                MapRouteRenderer.updateVehiclePuck(
                    style = style,
                    puckStyle = puckStyle,
                    isCarSurface = false,
                    isNavigating = app.navEngine.state.value.mode == NavMode.NAVIGATING,
                    sizeScale = app.prefs.puckSizeScale
                )
            }
        }
    )
    sheet.setContentView(root)
    sheet.show()
}

/**
 * Tappable turn-list BottomSheetDialog showing all upcoming maneuvers with vector icons.
 * Works in both PREVIEW and NAVIGATING modes; tapping a row animates the map to that step.
 */
internal fun MainActivity.showTurnListSheet() {
    val st = app.navEngine.state.value
    val route = st.route ?: return
    val startIdx = if (st.mode == NavMode.NAVIGATING) st.currentStepIndex.coerceAtLeast(0) else 0
    val upcoming = route.steps.drop(startIdx)
    if (upcoming.isEmpty()) return

    val sheet = BottomSheetDialog(this)
    val pal = palette()
    val root = createSheetRoot(this, pal)
    val basePadLeft = root.paddingLeft
    val basePadTop = root.paddingTop
    val basePadRight = root.paddingRight
    val basePadBottom = root.paddingBottom
    ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
        val bars = insets.getInsets(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
        )
        v.setPadding(basePadLeft + bars.left, basePadTop, basePadRight + bars.right, basePadBottom + bars.bottom)
        insets
    }
    root.addView(
        SahlDesignComponents.createSheetHeader(
            context = this,
            pal = pal,
            iconRes = R.drawable.ic_lists,
            title = getString(R.string.turn_list_title)
        )
    )

    val listCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    upcoming.forEachIndexed { idx, step ->
        val isNext = idx == 0
        val nextStep = upcoming.getOrNull(idx + 1)
        val stepDistMeters = when {
            nextStep != null && step.routeOffsetMeters >= 0 && nextStep.routeOffsetMeters > step.routeOffsetMeters ->
                nextStep.routeOffsetMeters - step.routeOffsetMeters
            nextStep != null ->
                GeoMath.distanceMeters(step.point, nextStep.point).toInt()
            else -> 0
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            attachSahlPressSpring()
            setPadding(dp(this@showTurnListSheet, 8f), dp(this@showTurnListSheet, 10f), dp(this@showTurnListSheet, 8f), dp(this@showTurnListSheet, 10f))
            if (isNext) {
                background = roundedDrawable(
                    fillColor = if (pal.isDark) 0x330E4D3B else 0x180E4D3B,
                    radiusDp = 14f,
                    context = this@showTurnListSheet,
                    strokeColor = pal.gold,
                    strokeDp = 1f
                )
            }
            setOnClickListener {
                sheet.dismiss()
                if (st.mode == NavMode.NAVIGATING) {
                    followUser = false
                    updateRecenterPillVisibility()
                }
                centerOn(step.point, zoom = 17.0, bearing = st.bearingDegrees, tiltOverride = 35.0)
                Toast.makeText(this@showTurnListSheet, R.string.turn_list_step_preview_toast, Toast.LENGTH_SHORT).show()
            }
            addView(ImageView(this@showTurnListSheet).apply {
                setImageResource(Formatters.maneuverIconRes(step.maneuver))
                imageTintList = ColorStateList.valueOf(if (isNext) pal.gold else pal.textPrimary)
                background = roundedDrawable(
                    fillColor = if (isNext) pal.emerald else pal.innerBg,
                    radiusDp = 10f,
                    context = this@showTurnListSheet
                )
                val p = dp(this@showTurnListSheet, 7f)
                setPadding(p, p, p, p)
                layoutParams = LinearLayout.LayoutParams(dp(this@showTurnListSheet, 36f), dp(this@showTurnListSheet, 36f)).apply {
                    marginEnd = dp(this@showTurnListSheet, 12f)
                }
            })
            addView(LinearLayout(this@showTurnListSheet).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(this@showTurnListSheet).apply {
                    text = Formatters.formatStepInstruction(this@showTurnListSheet, step)
                    setTextColor(pal.textPrimary)
                    textSize = 14f
                    setTypeface(typeface, if (isNext) Typeface.BOLD else Typeface.NORMAL)
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                })
                val subParts = buildList {
                    if (step.street.isNotBlank()) add(step.street)
                    if (stepDistMeters > 0) add(Formatters.formatDistance(this@showTurnListSheet, stepDistMeters))
                }
                if (subParts.isNotEmpty()) {
                    addView(TextView(this@showTurnListSheet).apply {
                        text = subParts.joinToString(" · ")
                        setTextColor(pal.textSecondary)
                        textSize = 12f
                        fontFeatureSettings = "tnum"
                        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                    })
                }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        listCol.addView(row)
        if (idx < upcoming.lastIndex && !isNext) {
            listCol.addView(buildHairlineDivider(this, pal, startMarginDp = 56f))
        }
    }
    val maxTurnListH = minOf(dp(this, 360f), (resources.displayMetrics.heightPixels * 0.55f).toInt())
    root.addView(ScrollView(this).apply {
        clipToPadding = false
        addView(listCol)
    }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, maxTurnListH))
    com.aly.typography.ArabicFonts.watchRoot(root)
    sheet.setContentView(root)
    sheet.show()
}

internal fun MainActivity.showAddStopSheet(initialCategory: String?, directDestination: Boolean = false) {
    val sheet = BottomSheetDialog(this)
    val pal = palette()
    val textDark = ContextCompat.getColor(this, R.color.sahl_text_dark)

    val resultsBox = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, dp(this@showAddStopSheet, 10f), 0, 0)
    }
    val statusText = TextView(this).apply {
        setTextColor(pal.textSecondary)
        textSize = 13f
        setPadding(0, dp(this@showAddStopSheet, 8f), 0, dp(this@showAddStopSheet, 4f))
    }

    fun formatStopSubtitle(stop: PlaceResult): String {
        val aheadMeters: Int? = stop.alongRouteMeters ?: stop.distanceMeters?.toInt()
        val aheadStr = if (aheadMeters != null && aheadMeters > 0) {
            Formatters.formatDistance(this@showAddStopSheet, aheadMeters)
        } else null
        val detourMin = stop.detourSeconds?.let { (it / 60).coerceAtLeast(0) }
        return when {
            detourMin != null && detourMin > 0 && aheadStr != null ->
                getString(R.string.stop_detour_fmt, detourMin, aheadStr)
            aheadStr != null ->
                getString(R.string.stop_on_route_fmt, aheadStr)
            else -> stop.address
        }
    }

    fun loadCategory(query: String) {
        if (!isNetworkOnline) {
            statusText.text = getString(R.string.offline_requires_internet)
            resultsBox.removeAllViews()
            return
        }
        val clean = query.trim()
        if (clean.isEmpty()) return
        statusText.text = getString(R.string.searching_stops)
        resultsBox.removeAllViews()
        lifecycleScope.launch {
            val res = app.navEngine.searchStopsAlongRoute(clean)
            res.onSuccess { stops ->
                resultsBox.removeAllViews()
                if (stops.isEmpty()) {
                    statusText.text = getString(R.string.no_results)
                    return@onSuccess
                }
                statusText.text = ""
                val shown = stops.take(8)
                shown.forEachIndexed { idx, stop ->
                    val displayStop = stop.copy(
                        address = formatStopSubtitle(stop).ifBlank { stop.address }
                    )
                    val row = buildPlaceRow(displayStop, isFav = false)
                    row.setOnClickListener {
                        if (directDestination) {
                            app.navEngine.previewRouteTo(stop, autoStart = true)
                        } else {
                            app.navEngine.addWaypointStop(stop)
                            Toast.makeText(
                                this@showAddStopSheet,
                                getString(R.string.stop_added_fmt, stop.name),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        sheet.dismiss()
                    }
                    resultsBox.addView(row)
                    if (idx < shown.lastIndex) {
                        resultsBox.addView(buildHairlineDivider(this@showAddStopSheet, pal, startMarginDp = 60f))
                    }
                }
            }.onFailure {
                statusText.text = getString(R.string.search_error)
            }
        }
    }

    val root = createSheetRoot(this, pal)
    val basePadLeft = root.paddingLeft
    val basePadTop = root.paddingTop
    val basePadRight = root.paddingRight
    val basePadBottom = root.paddingBottom
    ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
        val bars = insets.getInsets(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
        )
        val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
        v.setPadding(
            basePadLeft + bars.left,
            basePadTop,
            basePadRight + bars.right,
            basePadBottom + maxOf(bars.bottom, ime.bottom)
        )
        insets
    }

    root.apply {
        addView(
            SahlDesignComponents.createSheetHeader(
                context = this@showAddStopSheet,
                pal = pal,
                iconRes = if (directDestination) R.drawable.ic_parking else R.drawable.ic_add_stop,
                title = if (directDestination) getString(R.string.find_parking) else getString(R.string.add_stop_title)
            )
        )

        val searchBox = EditText(this@showAddStopSheet).apply {
            hint = getString(R.string.stop_search_custom_hint)
            setTextColor(pal.textPrimary)
            setHintTextColor(pal.textSecondary)
            textSize = 14f
            setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            inputType = InputType.TYPE_CLASS_TEXT
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG
            background = roundedDrawable(pal.innerBg, 14f, this@showAddStopSheet, pal.hairline, 1f)
            setPadding(
                dp(this@showAddStopSheet, 14f),
                dp(this@showAddStopSheet, 10f),
                dp(this@showAddStopSheet, 14f),
                dp(this@showAddStopSheet, 10f)
            )
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                    loadCategory(text.toString())
                    true
                } else false
            }
        }
        addView(searchBox, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(this@showAddStopSheet, 10f) })

        val categories = listOf(
            getString(R.string.chip_mosque) to "mosque",
            getString(R.string.chip_fuel) to "petrol station",
            getString(R.string.stop_coffee) to "coffee",
            getString(R.string.stop_pharmacy) to "pharmacy",
            getString(R.string.stop_parking) to "parking",
            getString(R.string.stop_ev_charging) to "ev charging",
            getString(R.string.stop_grocery) to "supermarket",
            getString(R.string.stop_restaurant) to "restaurant"
        )
        val chipRow = LinearLayout(this@showAddStopSheet).apply { orientation = LinearLayout.HORIZONTAL }
        val chipViews = mutableListOf<Pair<String, Chip>>()
        var activeQuery = initialCategory ?: "mosque"
        fun syncStopChips(selectedQuery: String) {
            activeQuery = selectedQuery
            chipViews.forEach { (q, c) ->
                val isSelected = q.equals(selectedQuery, ignoreCase = true)
                c.chipBackgroundColor = ColorStateList.valueOf(
                    if (isSelected) (if (pal.isDark) 0xFF14523E.toInt() else pal.emerald) else pal.innerBg
                )
                c.chipStrokeColor = ColorStateList.valueOf(
                    if (isSelected) (if (pal.isDark) pal.gold else pal.emerald) else pal.hairline
                )
                c.setTextColor(if (isSelected) textDark else pal.textPrimary)
            }
        }
        categories.forEach { (label, query) ->
            val chip = Chip(this@showAddStopSheet).apply {
                text = label
                chipStrokeWidth = dp(this@showAddStopSheet, 1f).toFloat()
                attachSahlPressSpring()
                setOnClickListener {
                    searchBox.setText("")
                    syncStopChips(query)
                    loadCategory(query)
                }
            }
            chipViews.add(query to chip)
            chipRow.addView(chip, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(this@showAddStopSheet, 8f) })
        }
        syncStopChips(activeQuery)
        addView(android.widget.HorizontalScrollView(this@showAddStopSheet).apply {
            isHorizontalScrollBarEnabled = false
            addView(chipRow)
        })
        addView(statusText)
        addView(ScrollView(this@showAddStopSheet).apply { addView(resultsBox) })
    }

    com.aly.typography.ArabicFonts.watchRoot(root)
    sheet.setContentView(root)
    sheet.show()
    loadCategory(initialCategory ?: "mosque")
}
