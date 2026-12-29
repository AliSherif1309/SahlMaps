package com.sahl.maps.ui.sheets

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.net.Uri
import android.text.InputType
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.gson.JsonObject
import com.sahl.maps.R
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.OpenStatus
import com.sahl.maps.data.OpeningHoursFormatter
import com.sahl.maps.data.ParkedCar
import com.sahl.maps.data.PlaceCategory
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.QatarInwaniClient
import com.sahl.maps.nav.GeoMath
import com.sahl.maps.ui.Formatters
import com.sahl.maps.ui.MainActivity
import com.sahl.maps.ui.MapRouteRenderer
import com.sahl.maps.ui.PlaceDetailsSheet
import com.sahl.maps.ui.SahlDesignComponents
import com.sahl.maps.ui.attachSahlPressSpring
import com.sahl.maps.ui.createSheetRoot
import com.sahl.maps.ui.dp
import com.sahl.maps.ui.openSearchOverlay
import com.sahl.maps.ui.placeCategoryIconRes
import com.sahl.maps.ui.placeCategoryLabelRes
import com.sahl.maps.ui.refreshOverlayRecents
import com.sahl.maps.ui.refreshRecents
import com.sahl.maps.ui.roundedDrawable
import com.sahl.maps.ui.sahlOutlinedButton
import kotlinx.coroutines.launch
import org.maplibre.geojson.Feature
import org.maplibre.geojson.Point
import java.util.Date
import java.util.Locale

internal data class TappedPoi(
    val name: String,
    val category: String?,
    val point: GeoPoint
)

internal object PoiFeatureFilter {
    private val NON_POI_PLACE_LABELS = setOf(
        "city", "town", "village", "suburb", "neighbourhood", "neighborhood",
        "hamlet", "country", "state", "region", "continent", "ocean", "sea"
    )

    internal fun isPlaceLabelOnly(rawCategory: String?): Boolean {
        if (rawCategory == null) return true
        return rawCategory.lowercase(Locale.ROOT) in NON_POI_PLACE_LABELS
    }

    internal fun prettifyCategory(rawCategory: String): String =
        rawCategory
            .replace('_', ' ')
            .replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString() }
}

internal fun MainActivity.extractTappedPoi(
    features: List<Feature>,
    fallbackPoint: GeoPoint,
    preferArabic: Boolean
): TappedPoi? {
    for (feature in features) {
        val geom = feature.geometry()
        // Ignore non-point background polygons/lines when detecting POI symbols
        if (geom != null && geom.type() != "Point" && geom.type() != "MultiPoint") continue

        val props = feature.properties() ?: continue
        // Skip Sahl's internal overlay features
        if (props.has("routeIndex") || props.has("cameraType")) continue

        val nameAr = readPropString(props, "name:ar")
        val nameEn = readPropString(props, "name:en")
        val nameRaw = readPropString(props, "name")
        val chosenName = if (preferArabic) {
            nameAr ?: nameRaw ?: nameEn
        } else {
            nameEn ?: nameRaw ?: nameAr
        } ?: continue

        val rawCategory = readPropString(props, "subclass")
            ?: readPropString(props, "category")
            ?: readPropString(props, "amenity")
            ?: readPropString(props, "shop")
            ?: readPropString(props, "tourism")
            ?: readPropString(props, "poi_class")
            ?: readPropString(props, "class")

        // Require at least a POI-like category tag so bare city/neighborhood labels aren't treated as POIs
        if (PoiFeatureFilter.isPlaceLabelOnly(rawCategory) || rawCategory == null) continue

        val pt = if (geom is Point) {
            GeoPoint(geom.latitude(), geom.longitude())
        } else {
            fallbackPoint
        }
        val prettyCategory = PoiFeatureFilter.prettifyCategory(rawCategory)

        return TappedPoi(name = chosenName, category = prettyCategory, point = pt)
    }
    return null
}

private fun readPropString(props: JsonObject, key: String): String? {
    if (!props.has(key)) return null
    val el = props.get(key)
    if (el == null || el.isJsonNull || !el.isJsonPrimitive) return null
    return el.asString.trim().takeIf { it.isNotEmpty() }
}

/**
 * Sleek Sahl Bottom Sheet to save or edit a Favorite place with custom nickname,
 * custom list/category picker (existing categories or inline new category input),
 * category icon chips, and optional note. Never uses AlertDialog.
 */
internal fun MainActivity.showSaveEditPlaceSheet(place: PlaceResult, onSaved: (() -> Unit)? = null) {
    val sheet = BottomSheetDialog(this)
    val pal = palette()
    val existing = app.savedPlaces.findFavorite(place)
    val initial = existing ?: place
    var pickedCategory = initial.savedCategory
    var pickedCustomCategory = initial.effectiveFavoriteCategory
    var creatingNewCategory = false

    val existingCustomCategories = linkedSetOf<String>().apply {
        addAll(app.savedPlaces.getCustomCategories())
        if (pickedCustomCategory.isNotEmpty() && none { it.equals(pickedCustomCategory, ignoreCase = true) }) {
            add(pickedCustomCategory)
        }
    }.toList()

    val nameInput = EditText(this).apply {
        setText(initial.customName ?: "")
        hint = getString(R.string.custom_name_hint)
        setTextColor(pal.textPrimary)
        setHintTextColor(pal.textSecondary)
        textSize = 14.5f
        maxLines = 1
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        background = roundedDrawable(pal.innerBg, 12f, this@showSaveEditPlaceSheet, pal.hairline, 1f)
        setPadding(dp(this@showSaveEditPlaceSheet, 12f), dp(this@showSaveEditPlaceSheet, 11f), dp(this@showSaveEditPlaceSheet, 12f), dp(this@showSaveEditPlaceSheet, 11f))
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
    }

    val newCategoryInput = EditText(this).apply {
        hint = getString(R.string.fav_category_new_hint)
        setTextColor(pal.textPrimary)
        setHintTextColor(pal.textSecondary)
        textSize = 14f
        maxLines = 1
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        background = roundedDrawable(pal.innerBg, 12f, this@showSaveEditPlaceSheet, pal.hairline, 1f)
        setPadding(dp(this@showSaveEditPlaceSheet, 12f), dp(this@showSaveEditPlaceSheet, 10f), dp(this@showSaveEditPlaceSheet, 12f), dp(this@showSaveEditPlaceSheet, 10f))
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        visibility = View.GONE
    }

    val noteInput = EditText(this).apply {
        setText(initial.note ?: "")
        hint = getString(R.string.note_hint)
        setTextColor(pal.textPrimary)
        setHintTextColor(pal.textSecondary)
        textSize = 14f
        maxLines = 2
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        background = roundedDrawable(pal.innerBg, 12f, this@showSaveEditPlaceSheet, pal.hairline, 1f)
        setPadding(dp(this@showSaveEditPlaceSheet, 12f), dp(this@showSaveEditPlaceSheet, 10f), dp(this@showSaveEditPlaceSheet, 12f), dp(this@showSaveEditPlaceSheet, 10f))
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
    }

    val customCategoryStrip = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(this@showSaveEditPlaceSheet, 4f), 0, dp(this@showSaveEditPlaceSheet, 6f))
    }

    fun renderCustomCategoryChips() {
        customCategoryStrip.removeAllViews()
        fun addCustomChip(label: String, selected: Boolean, onTap: () -> Unit) {
            val fg = when {
                selected && pal.isDark -> 0xFF091E18.toInt()
                selected -> 0xFFFFFFFF.toInt()
                else -> pal.textPrimary
            }
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = roundedDrawable(
                    fillColor = when {
                        selected && pal.isDark -> 0xFFE5BC54.toInt()
                        selected -> 0xFF0B5D4B.toInt()
                        pal.isDark -> 0xFF0E2A22.toInt()
                        else -> pal.innerBg
                    },
                    radiusDp = 16f,
                    context = this@showSaveEditPlaceSheet,
                    strokeColor = if (selected) 0x00000000 else pal.hairline,
                    strokeDp = 1f
                )
                setPadding(dp(this@showSaveEditPlaceSheet, 11f), dp(this@showSaveEditPlaceSheet, 7f), dp(this@showSaveEditPlaceSheet, 11f), dp(this@showSaveEditPlaceSheet, 7f))
                attachSahlPressSpring()
                addView(TextView(this@showSaveEditPlaceSheet).apply {
                    text = label
                    setTextColor(fg)
                    textSize = 12f
                    setTypeface(typeface, Typeface.BOLD)
                    maxLines = 1
                })
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    onTap()
                }
            }
            customCategoryStrip.addView(chip, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(this@showSaveEditPlaceSheet, 6f)
            })
        }

        addCustomChip(
            label = getString(R.string.fav_category_general),
            selected = !creatingNewCategory && pickedCustomCategory.isEmpty()
        ) {
            creatingNewCategory = false
            pickedCustomCategory = ""
            newCategoryInput.visibility = View.GONE
            renderCustomCategoryChips()
        }

        existingCustomCategories.forEach { catName ->
            addCustomChip(
                label = catName,
                selected = !creatingNewCategory && pickedCustomCategory.equals(catName, ignoreCase = true)
            ) {
                creatingNewCategory = false
                pickedCustomCategory = catName
                newCategoryInput.visibility = View.GONE
                renderCustomCategoryChips()
            }
        }

        addCustomChip(
            label = getString(R.string.fav_category_new),
            selected = creatingNewCategory
        ) {
            creatingNewCategory = true
            newCategoryInput.visibility = View.VISIBLE
            newCategoryInput.requestFocus()
            renderCustomCategoryChips()
        }
    }
    renderCustomCategoryChips()

    val categoryStrip = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(this@showSaveEditPlaceSheet, 4f), 0, dp(this@showSaveEditPlaceSheet, 6f))
    }

    fun renderCategoryChips() {
        categoryStrip.removeAllViews()
        PlaceCategory.entries.forEach { cat ->
            val selected = pickedCategory == cat
            val fg = when {
                selected && pal.isDark -> 0xFF091E18.toInt()
                selected -> 0xFFFFFFFF.toInt()
                else -> pal.textPrimary
            }
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = roundedDrawable(
                    fillColor = when {
                        selected && pal.isDark -> 0xFFE5BC54.toInt()
                        selected -> 0xFF0B5D4B.toInt()
                        pal.isDark -> 0xFF0E2A22.toInt()
                        else -> pal.innerBg
                    },
                    radiusDp = 16f,
                    context = this@showSaveEditPlaceSheet,
                    strokeColor = if (selected) 0x00000000 else pal.hairline,
                    strokeDp = 1f
                )
                setPadding(dp(this@showSaveEditPlaceSheet, 10f), dp(this@showSaveEditPlaceSheet, 8f), dp(this@showSaveEditPlaceSheet, 10f), dp(this@showSaveEditPlaceSheet, 8f))
                attachSahlPressSpring()
                addView(ImageView(this@showSaveEditPlaceSheet).apply {
                    setImageResource(placeCategoryIconRes(cat))
                    imageTintList = ColorStateList.valueOf(fg)
                    scaleType = ImageView.ScaleType.CENTER_INSIDE
                }, LinearLayout.LayoutParams(dp(this@showSaveEditPlaceSheet, 15f), dp(this@showSaveEditPlaceSheet, 15f)).apply {
                    marginEnd = dp(this@showSaveEditPlaceSheet, 5f)
                })
                addView(TextView(this@showSaveEditPlaceSheet).apply {
                    text = getString(placeCategoryLabelRes(cat))
                    setTextColor(fg)
                    textSize = 12f
                    setTypeface(typeface, Typeface.BOLD)
                    maxLines = 1
                })
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    pickedCategory = cat
                    renderCategoryChips()
                }
            }
            categoryStrip.addView(chip, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(this@showSaveEditPlaceSheet, 6f)
            })
        }
    }
    renderCategoryChips()

    val root = createSheetRoot(this, pal).apply {
        addView(TextView(this@showSaveEditPlaceSheet).apply {
            text = getString(if (existing != null) R.string.edit_place_title else R.string.save_place_title)
            setTextColor(if (pal.isDark) 0xFFE5BC54.toInt() else 0xFF0B5D4B.toInt())
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        })
    }
    val formContent = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(TextView(this@showSaveEditPlaceSheet).apply {
            text = place.name
            setTextColor(pal.textSecondary)
            textSize = 12.5f
            maxLines = 2
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            setPadding(0, dp(this@showSaveEditPlaceSheet, 2f), 0, dp(this@showSaveEditPlaceSheet, 12f))
        })
        addView(TextView(this@showSaveEditPlaceSheet).apply {
            text = getString(R.string.custom_name_label)
            setTextColor(pal.textPrimary)
            textSize = 12.5f
            setTypeface(typeface, Typeface.BOLD)
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            setPadding(0, 0, 0, dp(this@showSaveEditPlaceSheet, 4f))
        })
        addView(nameInput, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(this@showSaveEditPlaceSheet, 12f)
        })
        addView(TextView(this@showSaveEditPlaceSheet).apply {
            text = getString(R.string.car_lists_title)
            setTextColor(pal.textPrimary)
            textSize = 12.5f
            setTypeface(typeface, Typeface.BOLD)
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            setPadding(0, 0, 0, dp(this@showSaveEditPlaceSheet, 4f))
        })
        addView(android.widget.HorizontalScrollView(this@showSaveEditPlaceSheet).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(customCategoryStrip)
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(this@showSaveEditPlaceSheet, 8f)
        })
        addView(newCategoryInput, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(this@showSaveEditPlaceSheet, 12f)
        })
        addView(TextView(this@showSaveEditPlaceSheet).apply {
            text = getString(R.string.category_label)
            setTextColor(pal.textPrimary)
            textSize = 12.5f
            setTypeface(typeface, Typeface.BOLD)
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            setPadding(0, 0, 0, dp(this@showSaveEditPlaceSheet, 4f))
        })
        addView(android.widget.HorizontalScrollView(this@showSaveEditPlaceSheet).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(categoryStrip)
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(this@showSaveEditPlaceSheet, 12f)
        })
        addView(TextView(this@showSaveEditPlaceSheet).apply {
            text = getString(R.string.note_label)
            setTextColor(pal.textPrimary)
            textSize = 12.5f
            setTypeface(typeface, Typeface.BOLD)
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            setPadding(0, 0, 0, dp(this@showSaveEditPlaceSheet, 4f))
        })
        addView(noteInput, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(this@showSaveEditPlaceSheet, 16f)
        })
        addView(MaterialButton(this@showSaveEditPlaceSheet).apply {
            text = getString(R.string.action_save)
            setBackgroundColor(if (pal.isDark) 0xFFE5BC54.toInt() else 0xFF0B5D4B.toInt())
            setTextColor(if (pal.isDark) 0xFF091E18.toInt() else 0xFFFFFFFF.toInt())
            cornerRadius = dp(this@showSaveEditPlaceSheet, 14f)
            minHeight = dp(this@showSaveEditPlaceSheet, 48f)
            attachSahlPressSpring()
            setOnClickListener {
                val resolvedFavoriteCategory = if (creatingNewCategory) {
                    newCategoryInput.text?.toString()?.trim().orEmpty()
                } else {
                    pickedCustomCategory.trim()
                }
                app.savedPlaces.saveOrUpdateFavorite(
                    place = initial,
                    customName = nameInput.text?.toString(),
                    category = pickedCategory,
                    note = noteInput.text?.toString(),
                    favoriteCategory = resolvedFavoriteCategory
                )
                Toast.makeText(this@showSaveEditPlaceSheet, R.string.saved_to_favorites, Toast.LENGTH_SHORT).show()
                sheet.dismiss()
                onSaved?.invoke()
            }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        if (existing != null) {
            addView(MaterialButton(this@showSaveEditPlaceSheet).apply {
                text = getString(R.string.action_delete)
                setBackgroundColor(pal.innerBg)
                setTextColor(ContextCompat.getColor(this@showSaveEditPlaceSheet, R.color.sahl_traffic_red))
                strokeColor = ColorStateList.valueOf(pal.hairline)
                strokeWidth = dp(this@showSaveEditPlaceSheet, 1f)
                cornerRadius = dp(this@showSaveEditPlaceSheet, 14f)
                minHeight = dp(this@showSaveEditPlaceSheet, 44f)
                attachSahlPressSpring()
                setOnClickListener {
                    app.savedPlaces.removeFavorite(existing)
                    Toast.makeText(this@showSaveEditPlaceSheet, R.string.removed_from_favorites, Toast.LENGTH_SHORT).show()
                    sheet.dismiss()
                    onSaved?.invoke()
                }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(this@showSaveEditPlaceSheet, 8f)
            })
        }
    }
    val scrollWrapper = android.widget.ScrollView(this).apply {
        isVerticalScrollBarEnabled = false
        clipToPadding = false
        addView(formContent)
    }
    root.addView(scrollWrapper, LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ))
    sheet.setContentView(root)
    sheet.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    sheet.window?.let { com.aly.typography.ArabicFonts.watch(it) }
    sheet.show()
}

internal fun MainActivity.showTappedPoiDetailsSheet(poi: TappedPoi, preferArabic: Boolean) {
    val st = app.navEngine.state.value
    val distMeters = GeoMath.distanceMeters(st.displayLocation, poi.point).toInt()
    val initialPlace = PlaceResult(
        id = "poi:${String.format(Locale.US, "%.5f,%.5f", poi.point.lat, poi.point.lon)}",
        name = poi.name,
        address = String.format(Locale.US, "%.5f, %.5f", poi.point.lat, poi.point.lon),
        point = poi.point,
        category = poi.category
    )
    var fetchJob: kotlinx.coroutines.Job? = null
    lateinit var sheet: PlaceDetailsSheet
    sheet = PlaceDetailsSheet(
        context = this,
        initialName = poi.name,
        initialCategory = poi.category,
        initialDistanceMeters = distMeters,
        initialLat = poi.point.lat,
        initialLon = poi.point.lon,
        isSavedInitially = app.savedPlaces.isFavorite(initialPlace),
        onDirections = { place ->
            app.navEngine.previewRouteTo(place)
        },
        onSave = { place ->
            showSaveEditPlaceSheet(place) {
                sheet.setSavedState(app.savedPlaces.isFavorite(place))
                refreshRecents()
                if (searchOverlay.visibility == View.VISIBLE) refreshOverlayRecents()
            }
        },
        onDismissCallback = {
            fetchJob?.cancel()
            map?.getStyle { MapRouteRenderer.updateDroppedPin(it, null) }
        }
    )
    sheet.show()

    fetchJob = lifecycleScope.launch {
        val details = app.placeDetailsRepository.fetchDetails(
            poiName = poi.name,
            lat = poi.point.lat,
            lon = poi.point.lon,
            categoryHint = poi.category,
            languageCode = if (preferArabic) "ar" else "en",
            googleApiKey = app.prefs.googlePlacesApiKey,
            isSimulating = app.navEngine.state.value.isSimulating
        )
        if (sheet.isShowing()) {
            sheet.updateDetails(details)
            sheet.setSavedState(app.savedPlaces.isFavorite(details.toPlaceResult()))
        }
    }
}

/**
 * Sahl-styled BottomSheetDialog for dropped pins & long-pressed places:
 * 4 primary actions (Directions, Save/Unsave, Share Location, Park Here) + Save as Home/Work.
 */
internal fun MainActivity.showPlaceActionSheet(place: PlaceResult) {
    val sheet = BottomSheetDialog(this)
    val pal = palette()
    val textDark = ContextCompat.getColor(this, R.color.sahl_text_dark)
    val distMeters = if (place.needsCoordinatesLookup) {
        place.distanceMeters?.toInt()?.takeIf { it >= 0 }
    } else {
        place.distanceMeters?.toInt()?.takeIf { it >= 0 }
            ?: GeoMath.distanceMeters(app.navEngine.state.value.displayLocation, place.point).toInt()
    }
    val isFav = app.savedPlaces.isFavorite(place)

    var bluePlateBadgeRow: LinearLayout? = null
    var bluePlateBadgeText: TextView? = null

    val root = createSheetRoot(this, pal).apply {
        addView(
            SahlDesignComponents.createSheetHeader(
                context = this@showPlaceActionSheet,
                pal = pal,
                iconRes = R.drawable.ic_pin,
                title = place.displayTitle,
                subtitle = run {
                    val distStr = distMeters?.let { Formatters.formatDistance(this@showPlaceActionSheet, it) }.orEmpty()
                    val showAddr = place.address.isNotBlank() &&
                        !place.address.trim().equals(place.name.trim(), ignoreCase = true)
                    when {
                        distStr.isNotEmpty() && showAddr -> "$distStr · ${place.address}"
                        showAddr -> place.address
                        else -> distStr
                    }
                }.ifBlank { null }
            )
        )

        val openStatus = OpeningHoursFormatter.status(place.openingHours, System.currentTimeMillis())
        if (openStatus != OpenStatus.Unknown) {
            val timeFmt = android.text.format.DateFormat.getTimeFormat(this@showPlaceActionSheet)
            val (statusText, statusColor) = when (openStatus) {
                is OpenStatus.Open24H -> getString(R.string.place_open_24h) to
                    if (pal.isDark) ContextCompat.getColor(this@showPlaceActionSheet, R.color.sahl_traffic_green) else pal.emerald
                is OpenStatus.OpenClosesAt -> getString(
                    R.string.place_open_closes_fmt,
                    timeFmt.format(Date(openStatus.closesAtMillis))
                ) to if (pal.isDark) ContextCompat.getColor(this@showPlaceActionSheet, R.color.sahl_traffic_green) else pal.emerald
                is OpenStatus.ClosedOpensAt -> getString(
                    R.string.place_closed_opens_fmt,
                    timeFmt.format(Date(openStatus.opensAtMillis))
                ) to ContextCompat.getColor(this@showPlaceActionSheet, R.color.sahl_traffic_red)
                OpenStatus.Unknown -> "" to pal.textSecondary
            }
            addView(TextView(this@showPlaceActionSheet).apply {
                text = statusText
                setTextColor(statusColor)
                textSize = 12.5f
                setTypeface(typeface, Typeface.BOLD)
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                setPadding(0, 0, 0, dp(this@showPlaceActionSheet, 8f))
            })
        }

        val badgeText = TextView(this@showPlaceActionSheet).apply {
            setTextColor(textDark)
            textSize = 12.5f
            setTypeface(typeface, Typeface.BOLD)
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        }
        bluePlateBadgeText = badgeText
        val badgeRow = LinearLayout(this@showPlaceActionSheet).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            background = roundedDrawable(0xFF1D4ED8.toInt(), 12f, this@showPlaceActionSheet, 0xFF60A5FA.toInt(), 1f)
            setPadding(dp(this@showPlaceActionSheet, 10f), dp(this@showPlaceActionSheet, 6f), dp(this@showPlaceActionSheet, 12f), dp(this@showPlaceActionSheet, 6f))
            addView(ImageView(this@showPlaceActionSheet).apply {
                setImageResource(R.drawable.ic_blue_plate)
                imageTintList = ColorStateList.valueOf(textDark)
            }, LinearLayout.LayoutParams(dp(this@showPlaceActionSheet, 16f), dp(this@showPlaceActionSheet, 16f)).apply {
                marginEnd = dp(this@showPlaceActionSheet, 8f)
            })
            addView(badgeText)
        }
        bluePlateBadgeRow = badgeRow
        addView(badgeRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            bottomMargin = dp(this@showPlaceActionSheet, 12f)
        })

        addView(MaterialButton(this@showPlaceActionSheet).apply {
            text = getString(R.string.action_directions)
            setIconResource(R.drawable.ic_nav_arrow)
            iconTint = ColorStateList.valueOf(pal.gold)
            setBackgroundColor(pal.emerald)
            setTextColor(textDark)
            cornerRadius = dp(this@showPlaceActionSheet, 14f)
            minHeight = dp(this@showPlaceActionSheet, 48f)
            attachSahlPressSpring()
            setOnClickListener {
                sheet.dismiss()
                app.navEngine.previewRouteTo(place)
            }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val row = LinearLayout(this@showPlaceActionSheet).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(this@showPlaceActionSheet, 10f), 0, dp(this@showPlaceActionSheet, 6f))
        }
        row.addView(MaterialButton(this@showPlaceActionSheet).apply {
            text = getString(if (isFav) R.string.action_edit else R.string.action_save_favorite)
            setBackgroundColor(pal.innerBg)
            setTextColor(if (pal.isDark) pal.gold else pal.emerald)
            strokeColor = ColorStateList.valueOf(pal.hairline)
            strokeWidth = dp(this@showPlaceActionSheet, 1f)
            cornerRadius = dp(this@showPlaceActionSheet, 14f)
            attachSahlPressSpring()
            setOnClickListener {
                sheet.dismiss()
                showSaveEditPlaceSheet(place) {
                    refreshRecents()
                    if (searchOverlay.visibility == View.VISIBLE) refreshOverlayRecents()
                }
            }
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(this@showPlaceActionSheet, 6f) })

        row.addView(sahlOutlinedButton(getString(R.string.action_share), pal) {
            val coords = String.format(Locale.US, "%.6f,%.6f", place.point.lat, place.point.lon)
            val shareText = "${place.name}\ngeo:$coords\nhttps://maps.google.com/?q=$coords"
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, shareText)
            }, place.name))
            sheet.dismiss()
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(this@showPlaceActionSheet, 6f) })

        row.addView(sahlOutlinedButton(getString(R.string.action_park_here), pal) {
            app.savedPlaces.parkedCar = ParkedCar(
                point = place.point,
                savedAtMillis = System.currentTimeMillis(),
                address = place.address.ifBlank { place.name }
            )
            refreshParkingChip()
            Toast.makeText(this@showPlaceActionSheet, R.string.parking_saved_toast, Toast.LENGTH_SHORT).show()
            sheet.dismiss()
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        addView(row)

        val hwRow = LinearLayout(this@showPlaceActionSheet).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(this@showPlaceActionSheet, 2f), 0, 0)
        }
        hwRow.addView(sahlOutlinedButton(getString(R.string.chip_home), pal) {
            app.savedPlaces.home = place
            Toast.makeText(this@showPlaceActionSheet, R.string.saved_as_home, Toast.LENGTH_SHORT).show()
            sheet.dismiss()
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(this@showPlaceActionSheet, 8f) })

        hwRow.addView(sahlOutlinedButton(getString(R.string.chip_work), pal) {
            app.savedPlaces.work = place
            Toast.makeText(this@showPlaceActionSheet, R.string.saved_as_work, Toast.LENGTH_SHORT).show()
            sheet.dismiss()
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        addView(hwRow)

        val infoRow = LinearLayout(this@showPlaceActionSheet).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(this@showPlaceActionSheet, 6f), 0, 0)
        }
        val phone = place.phone?.takeIf { it.isNotBlank() }
        if (phone != null) {
            infoRow.addView(sahlOutlinedButton(getString(R.string.action_call), pal) {
                runCatching {
                    startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phone")))
                }
                sheet.dismiss()
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(this@showPlaceActionSheet, 6f)
            })
        }
        val website = place.website?.takeIf { it.isNotBlank() }
        if (website != null) {
            infoRow.addView(sahlOutlinedButton(getString(R.string.action_website), pal) {
                runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(website)))
                }
                sheet.dismiss()
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(this@showPlaceActionSheet, 6f)
            })
        }
        infoRow.addView(sahlOutlinedButton(getString(R.string.action_copy_coords), pal) {
            val coords = String.format(Locale.US, "%.6f, %.6f", place.point.lat, place.point.lon)
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText(place.name, coords))
            Toast.makeText(this@showPlaceActionSheet, R.string.coords_copied_toast, Toast.LENGTH_SHORT).show()
            sheet.dismiss()
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        addView(infoRow)
    }

    val reverseBluePlateJob = if (
        isNetworkOnline &&
        QatarInwaniClient.isInsideQatar(place.point.lat, place.point.lon) &&
        !QatarInwaniClient.isBluePlatePlace(place)
    ) {
        lifecycleScope.launch {
            val record = QatarInwaniClient.reverseLookup(place.point.lat, place.point.lon) ?: return@launch
            if (!sheet.isShowing) return@launch
            val isArabic = Formatters.isArabic(this@showPlaceActionSheet)
            bluePlateBadgeText?.text = QatarInwaniClient.formatCompactLabel(record, isArabic)
            bluePlateBadgeRow?.visibility = View.VISIBLE
        }
    } else {
        null
    }

    sheet.setOnDismissListener {
        reverseBluePlateJob?.cancel()
        map?.getStyle { MapRouteRenderer.updateDroppedPin(it, null) }
    }
    com.aly.typography.ArabicFonts.watchRoot(root)
    sheet.setContentView(root)
    sheet.show()
}

internal fun MainActivity.showEditSavedPlaceSheet(isHome: Boolean) {
    val sheet = BottomSheetDialog(this)
    val pal = palette()
    val textDark = ContextCompat.getColor(this, R.color.sahl_text_dark)
    val existing = if (isHome) app.savedPlaces.home else app.savedPlaces.work
    val titleRes = if (isHome) R.string.edit_home_title else R.string.edit_work_title

    val root = createSheetRoot(this, pal).apply {
        addView(TextView(this@showEditSavedPlaceSheet).apply {
            text = getString(titleRes)
            setTextColor(if (pal.isDark) pal.gold else pal.emerald)
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        })
        if (existing != null) {
            addView(TextView(this@showEditSavedPlaceSheet).apply {
                text = existing.address.ifBlank { existing.name }
                setTextColor(pal.textSecondary)
                textSize = 13f
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                setPadding(0, dp(this@showEditSavedPlaceSheet, 4f), 0, dp(this@showEditSavedPlaceSheet, 14f))
            })
        } else {
            addView(TextView(this@showEditSavedPlaceSheet).apply {
                text = getString(if (isHome) R.string.set_home_prompt else R.string.set_work_prompt)
                setTextColor(pal.textSecondary)
                textSize = 13f
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                setPadding(0, dp(this@showEditSavedPlaceSheet, 4f), 0, dp(this@showEditSavedPlaceSheet, 14f))
            })
        }

        addView(MaterialButton(this@showEditSavedPlaceSheet).apply {
            text = getString(R.string.saved_place_search_new)
            setIconResource(R.drawable.ic_search)
            iconTint = ColorStateList.valueOf(pal.gold)
            setBackgroundColor(pal.emerald)
            setTextColor(textDark)
            cornerRadius = dp(this@showEditSavedPlaceSheet, 14f)
            minHeight = dp(this@showEditSavedPlaceSheet, 48f)
            setOnClickListener {
                sheet.dismiss()
                openSearchOverlay(if (isHome) MainActivity.SearchOverlayMode.PICK_HOME else MainActivity.SearchOverlayMode.PICK_WORK)
            }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(this@showEditSavedPlaceSheet, 8f)
        })

        addView(sahlOutlinedButton(getString(R.string.saved_place_use_current), pal) {
            val pos = app.navEngine.state.value.displayLocation
            val place = PlaceResult(
                id = if (isHome) "home:${pos.lat},${pos.lon}" else "work:${pos.lat},${pos.lon}",
                name = getString(if (isHome) R.string.chip_home else R.string.chip_work),
                address = "${"%.5f".format(pos.lat)}, ${"%.5f".format(pos.lon)}",
                point = pos
            )
            if (isHome) app.savedPlaces.home = place else app.savedPlaces.work = place
            Toast.makeText(
                this@showEditSavedPlaceSheet,
                if (isHome) R.string.saved_as_home else R.string.saved_as_work,
                Toast.LENGTH_SHORT
            ).show()
            sheet.dismiss()
        }.apply {
            setTextColor(if (pal.isDark) pal.gold else pal.emerald)
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(this@showEditSavedPlaceSheet, 8f)
        })

        if (existing != null) {
            addView(sahlOutlinedButton(getString(R.string.clear_search), pal) {
                if (isHome) app.savedPlaces.home = null else app.savedPlaces.work = null
                Toast.makeText(this@showEditSavedPlaceSheet, R.string.saved_place_cleared, Toast.LENGTH_SHORT).show()
                sheet.dismiss()
            }.apply {
                setTextColor(ContextCompat.getColor(this@showEditSavedPlaceSheet, R.color.sahl_traffic_red))
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(this@showEditSavedPlaceSheet, 8f)
            })
        }
    }
    sheet.setContentView(root)
    sheet.show()
}
