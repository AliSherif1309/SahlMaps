package com.sahl.maps.ui.sheets

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.sahl.maps.R
import com.sahl.maps.data.MosqueNote
import com.sahl.maps.data.MosqueNotesStore
import com.sahl.maps.data.NavMode
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.PrayerStateSnapshot
import com.sahl.maps.data.SahlPrayerStateClient
import com.sahl.maps.nav.GeoMath
import com.sahl.maps.nav.JamaahCatchEvaluator
import com.sahl.maps.nav.MosqueOnRoutePolicy
import com.sahl.maps.ui.Formatters
import com.sahl.maps.ui.MainActivity
import com.sahl.maps.ui.SahlDesignComponents
import com.sahl.maps.ui.SahlUiPalette
import com.sahl.maps.ui.attachSahlPressSpring
import com.sahl.maps.ui.buildHairlineDivider
import com.sahl.maps.ui.buildSearchContext
import com.sahl.maps.ui.createSheetRoot
import com.sahl.maps.ui.currentSearchBiasPoint
import com.sahl.maps.ui.dp
import com.sahl.maps.ui.roundedDrawable
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Feature #20: "Mosques Now — Will I catch Jama'ah?" bottom sheet.
 * Displays live prayer state from SahlAdhan (with graceful fallback), favorite mosques
 * with practical notes, and nearby / on-route mosques sorted by ETA/distance.
 */
internal fun MainActivity.showMosqueFinderSheet(onRouteMode: Boolean = false) {
    val sheet = BottomSheetDialog(this)
    val pal = palette()
    val isArabic = Formatters.isArabic(this)
    val activeRoute = app.navEngine.state.value.route
    val isNavigating = onRouteMode || (app.navEngine.state.value.mode == NavMode.NAVIGATING && activeRoute != null)

    val root = createSheetRoot(this, pal)
    val baseL = root.paddingLeft
    val baseT = root.paddingTop
    val baseR = root.paddingRight
    val baseB = root.paddingBottom
    ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
        val bars = insets.getInsets(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
        )
        v.setPadding(baseL + bars.left, baseT, baseR + bars.right, baseB + bars.bottom)
        insets
    }

    root.addView(
        SahlDesignComponents.createSheetHeader(
            context = this,
            pal = pal,
            iconRes = R.drawable.ic_mosque,
            title = getString(R.string.mosques_now_title),
            subtitle = getString(R.string.mosques_now_subtitle)
        )
    )

    val bannerContainer = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
    }
    root.addView(
        bannerContainer,
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(this@showMosqueFinderSheet, 12f) }
    )

    val statusText = TextView(this).apply {
        setTextColor(pal.textSecondary)
        textSize = 13f
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        setPadding(0, 0, 0, dp(this@showMosqueFinderSheet, 6f))
    }
    root.addView(statusText)

    val listContainer = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
    }
    val maxListHeight = minOf(dp(this, 420f), (resources.displayMetrics.heightPixels * 0.56f).toInt())
    root.addView(
        ScrollView(this).apply {
            clipToPadding = false
            addView(listContainer)
        },
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, maxListHeight)
    )

    var prayerState: PrayerStateSnapshot? = null
    var discoveredMosques: List<PlaceResult> = emptyList()

    fun renderBanner(snapshot: PrayerStateSnapshot?) {
        bannerContainer.removeAllViews()
        val nowMs = System.currentTimeMillis()
        if (snapshot != null) {
            val deltaMin = ((snapshot.nextPrayerEpochMs - nowMs) / 60_000.0).roundToInt()
            val titleText = if (snapshot.inPrayerWindow && deltaMin <= 0) {
                getString(R.string.mosques_prayer_active_fmt, snapshot.nextPrayerName, abs(deltaMin))
            } else {
                getString(R.string.mosques_prayer_next_fmt, snapshot.nextPrayerName, deltaMin.coerceAtLeast(0))
            }
            val banner = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = roundedDrawable(
                    fillColor = if (pal.isDark) 0xFF133A2E.toInt() else 0x160B5D4B,
                    radiusDp = 16f,
                    context = this@showMosqueFinderSheet,
                    strokeColor = if (pal.isDark) 0x66E2C25B else 0x440B5D4B,
                    strokeDp = 1f
                )
                setPadding(
                    dp(this@showMosqueFinderSheet, 14f),
                    dp(this@showMosqueFinderSheet, 11f),
                    dp(this@showMosqueFinderSheet, 14f),
                    dp(this@showMosqueFinderSheet, 11f)
                )
                addView(
                    View(this@showMosqueFinderSheet).apply {
                        background = roundedDrawable(
                            fillColor = if (pal.isDark) 0xFF34D399.toInt() else 0xFF059669.toInt(),
                            radiusDp = 999f,
                            context = this@showMosqueFinderSheet
                        )
                    },
                    LinearLayout.LayoutParams(dp(this@showMosqueFinderSheet, 9f), dp(this@showMosqueFinderSheet, 9f)).apply {
                        marginEnd = dp(this@showMosqueFinderSheet, 10f)
                    }
                )
                addView(
                    TextView(this@showMosqueFinderSheet).apply {
                        text = titleText
                        setTextColor(pal.textPrimary)
                        textSize = 13.5f
                        setTypeface(typeface, Typeface.BOLD)
                        fontFeatureSettings = "tnum"
                        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                    },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                )
                if (snapshot.isFriday) {
                    addView(
                        SahlDesignComponents.createStatusPill(
                            context = this@showMosqueFinderSheet,
                            label = getString(R.string.mosques_prayer_friday_badge),
                            fgColor = if (pal.isDark) pal.gold else pal.emerald,
                            bgColor = if (pal.isDark) 0x26E2C25B else 0x1A0B5D4B,
                            strokeColor = if (pal.isDark) 0x55E2C25B else 0x400B5D4B
                        ),
                        LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { marginStart = dp(this@showMosqueFinderSheet, 8f) }
                    )
                }
            }
            bannerContainer.addView(banner)
        } else {
            val hintCard = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = roundedDrawable(
                    fillColor = pal.innerBg,
                    radiusDp = 16f,
                    context = this@showMosqueFinderSheet,
                    strokeColor = pal.hairline,
                    strokeDp = 1f
                )
                setPadding(
                    dp(this@showMosqueFinderSheet, 12f),
                    dp(this@showMosqueFinderSheet, 10f),
                    dp(this@showMosqueFinderSheet, 12f),
                    dp(this@showMosqueFinderSheet, 10f)
                )
                addView(
                    LinearLayout(this@showMosqueFinderSheet).apply {
                        orientation = LinearLayout.VERTICAL
                        addView(TextView(this@showMosqueFinderSheet).apply {
                            text = getString(R.string.mosques_prayer_unavailable_title)
                            setTextColor(pal.textPrimary)
                            textSize = 13f
                            setTypeface(typeface, Typeface.BOLD)
                            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                        })
                        addView(TextView(this@showMosqueFinderSheet).apply {
                            text = getString(R.string.mosques_prayer_unavailable_sub)
                            setTextColor(pal.textSecondary)
                            textSize = 11.5f
                            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                            setPadding(0, dp(this@showMosqueFinderSheet, 2f), 0, 0)
                        })
                    },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = dp(this@showMosqueFinderSheet, 8f)
                    }
                )
                addView(MaterialButton(this@showMosqueFinderSheet).apply {
                    text = getString(R.string.mosques_open_sahl_adhan)
                    textSize = 11.5f
                    isAllCaps = false
                    setTextColor(if (pal.isDark) pal.gold else pal.emerald)
                    setBackgroundColor(if (pal.isDark) 0x22E2C25B else 0x160B5D4B)
                    strokeColor = ColorStateList.valueOf(if (pal.isDark) 0x55E2C25B else 0x3A0B5D4B)
                    strokeWidth = dp(this@showMosqueFinderSheet, 1f)
                    cornerRadius = dp(this@showMosqueFinderSheet, 12f)
                    insetTop = 0
                    insetBottom = 0
                    minimumHeight = dp(this@showMosqueFinderSheet, 34f)
                    attachSahlPressSpring()
                    setOnClickListener {
                        val intent = SahlPrayerStateClient.launchIntent(this@showMosqueFinderSheet)
                        if (intent != null) {
                            startActivity(intent)
                        } else {
                            Toast.makeText(
                                this@showMosqueFinderSheet,
                                R.string.mosques_sahl_adhan_missing,
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                })
            }
            bannerContainer.addView(hintCard)
        }
    }

    fun estimateDistanceMeters(place: PlaceResult): Int {
        val origin = currentSearchBiasPoint()
        val straight = GeoMath.distanceMeters(origin, place.point)
        val raw = place.distanceMeters ?: straight
        return if (raw.isFinite() && raw >= 0.0) raw.roundToInt() else 0
    }

    fun estimateEtaMinutes(place: PlaceResult, distanceMeters: Int): Int {
        val detourSec = place.detourSeconds
        if (isNavigating && detourSec != null && detourSec > 0) {
            return (detourSec / 60.0).roundToInt().coerceAtLeast(1)
        }
        // Conservative city average (~40 km/h ≈ 667 m/min)
        return (distanceMeters / 667.0).roundToInt().coerceAtLeast(1)
    }

    fun jamaahBadgeColors(status: JamaahCatchEvaluator.JamaahStatus, pal: SahlUiPalette): Triple<Int, Int, Int> {
        return when (status) {
            JamaahCatchEvaluator.JamaahStatus.CATCH_COMFORTABLY ->
                if (pal.isDark) Triple(0xFF6EE7B7.toInt(), 0x3310B981, 0x8034D399.toInt())
                else Triple(0xFF065F46.toInt(), 0x20059669, 0x55059669)
            JamaahCatchEvaluator.JamaahStatus.CATCH_TIGHT ->
                if (pal.isDark) Triple(0xFFFCD34D.toInt(), 0x33F59E0B, 0x80FBBF24.toInt())
                else Triple(0xFF92400E.toInt(), 0x22D97706, 0x55B45309)
            JamaahCatchEvaluator.JamaahStatus.MAY_MISS_JAMAAH ->
                if (pal.isDark) Triple(0xFFFCA5A5.toInt(), 0x38EF4444, 0x80F87171.toInt())
                else Triple(0xFF991B1B.toInt(), 0x22DC2626, 0x55DC2626)
            JamaahCatchEvaluator.JamaahStatus.NEXT_PRAYER_LATER ->
                if (pal.isDark) Triple(0xFF93C5FD.toInt(), 0x2E3B82F6, 0x7060A5FA.toInt())
                else Triple(0xFF1D4ED8.toInt(), 0x1A2563EB, 0x552563EB)
            JamaahCatchEvaluator.JamaahStatus.UNKNOWN ->
                Triple(pal.textSecondary, pal.innerBg, pal.hairline)
        }
    }

    lateinit var refreshListFn: () -> Unit

    fun buildMosqueCard(place: PlaceResult, note: MosqueNote?): View {
        val distMeters = estimateDistanceMeters(place)
        val etaMin = estimateEtaMinutes(place, distMeters)
        val effectivePrayerName = prayerState?.nextPrayerName
        val effectiveOffset = note?.iqamahOffsetMin ?: JamaahCatchEvaluator.defaultIqamahOffsetFor(effectivePrayerName)
        val eval = JamaahCatchEvaluator.evaluate(
            nowMs = System.currentTimeMillis(),
            nextPrayerEpochMs = prayerState?.nextPrayerEpochMs,
            inPrayerWindow = prayerState?.inPrayerWindow ?: false,
            etaMinutes = etaMin,
            prayerName = effectivePrayerName,
            iqamahOffsetMin = note?.iqamahOffsetMin
        )
        val (badgeFg, badgeBg, badgeStroke) = jamaahBadgeColors(eval.status, pal)

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedDrawable(
                fillColor = pal.innerBg,
                radiusDp = 16f,
                context = this@showMosqueFinderSheet,
                strokeColor = if (note?.isFavorite == true) {
                    if (pal.isDark) 0x66E2C25B else 0x55D4AF37
                } else pal.hairline,
                strokeDp = 1f
            )
            setPadding(
                dp(this@showMosqueFinderSheet, 12f),
                dp(this@showMosqueFinderSheet, 11f),
                dp(this@showMosqueFinderSheet, 12f),
                dp(this@showMosqueFinderSheet, 11f)
            )

            // Header row: icon + name + ETA/distance + star
            addView(LinearLayout(this@showMosqueFinderSheet).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(
                    SahlDesignComponents.createIconBadge(
                        context = this@showMosqueFinderSheet,
                        pal = pal,
                        iconRes = R.drawable.ic_mosque,
                        sizeDp = 34f,
                        iconPadDp = 7.5f,
                        tintOverride = if (note?.isFavorite == true) pal.gold else null
                    ),
                    LinearLayout.LayoutParams(
                        dp(this@showMosqueFinderSheet, 34f),
                        dp(this@showMosqueFinderSheet, 34f)
                    ).apply { marginEnd = dp(this@showMosqueFinderSheet, 10f) }
                )
                addView(
                    LinearLayout(this@showMosqueFinderSheet).apply {
                        orientation = LinearLayout.VERTICAL
                        addView(TextView(this@showMosqueFinderSheet).apply {
                            text = place.displayTitle
                            setTextColor(pal.textPrimary)
                            textSize = 14.5f
                            setTypeface(typeface, Typeface.BOLD)
                            maxLines = 2
                            ellipsize = TextUtils.TruncateAt.END
                            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                        })
                        addView(TextView(this@showMosqueFinderSheet).apply {
                            text = getString(
                                R.string.mosques_eta_dist_fmt,
                                Formatters.formatDistance(this@showMosqueFinderSheet, distMeters),
                                etaMin
                            )
                            setTextColor(pal.textSecondary)
                            textSize = 12f
                            fontFeatureSettings = "tnum"
                            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                        })
                    },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                )
                addView(
                    ImageView(this@showMosqueFinderSheet).apply {
                        setImageResource(R.drawable.ic_star)
                        imageTintList = ColorStateList.valueOf(
                            if (note?.isFavorite == true) pal.gold else pal.textSecondary
                        )
                        alpha = if (note?.isFavorite == true) 1f else 0.55f
                        val p = dp(this@showMosqueFinderSheet, 6f)
                        setPadding(p, p, p, p)
                        attachSahlPressSpring()
                        setOnClickListener {
                            app.mosqueNotes.toggleFavorite(place.displayTitle, place.point.lat, place.point.lon)
                            refreshListFn()
                        }
                    },
                    LinearLayout.LayoutParams(dp(this@showMosqueFinderSheet, 32f), dp(this@showMosqueFinderSheet, 32f))
                )
            })

            // Jama'ah catch badge row
            addView(
                SahlDesignComponents.createStatusPill(
                    context = this@showMosqueFinderSheet,
                    label = eval.formatSummary(isArabic),
                    fgColor = badgeFg,
                    bgColor = badgeBg,
                    strokeColor = badgeStroke
                ),
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(this@showMosqueFinderSheet, 8f) }
            )

            // Practical note chips
            val chips = buildList {
                if (note?.hasWomenSection == true) add(getString(R.string.mosques_badge_women))
                if (note?.hasParking == true) add(getString(R.string.mosques_badge_parking))
                if (note?.hasWudu == true) add(getString(R.string.mosques_badge_wudu))
                add(getString(R.string.mosques_badge_iqamah_fmt, effectiveOffset))
            }
            addView(
                android.widget.HorizontalScrollView(this@showMosqueFinderSheet).apply {
                    isHorizontalScrollBarEnabled = false
                    val row = LinearLayout(this@showMosqueFinderSheet).apply { orientation = LinearLayout.HORIZONTAL }
                    chips.forEach { chipLabel ->
                        row.addView(
                            TextView(this@showMosqueFinderSheet).apply {
                                text = chipLabel
                                setTextColor(pal.textSecondary)
                                textSize = 11f
                                setTypeface(typeface, Typeface.BOLD)
                                background = roundedDrawable(
                                    fillColor = pal.cardSurface,
                                    radiusDp = 999f,
                                    context = this@showMosqueFinderSheet,
                                    strokeColor = pal.hairline,
                                    strokeDp = 0.8f
                                )
                                setPadding(
                                    dp(this@showMosqueFinderSheet, 8f),
                                    dp(this@showMosqueFinderSheet, 3.5f),
                                    dp(this@showMosqueFinderSheet, 8f),
                                    dp(this@showMosqueFinderSheet, 3.5f)
                                )
                            },
                            LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.WRAP_CONTENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT
                            ).apply { marginEnd = dp(this@showMosqueFinderSheet, 6f) }
                        )
                    }
                    addView(row)
                },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(this@showMosqueFinderSheet, 7f) }
            )

            // Free-text practical note
            val customNote = note?.customNote.orEmpty()
            if (customNote.isNotBlank()) {
                addView(TextView(this@showMosqueFinderSheet).apply {
                    text = customNote
                    setTextColor(pal.textSecondary)
                    textSize = 12f
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                    setPadding(0, dp(this@showMosqueFinderSheet, 6f), 0, 0)
                })
            }

            // Actions row: Navigate / Add Stop + Edit Notes
            addView(LinearLayout(this@showMosqueFinderSheet).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(this@showMosqueFinderSheet, 8f), 0, 0)

                val actionText = if (isNavigating) {
                    getString(R.string.mosques_action_add_stop)
                } else {
                    getString(R.string.mosques_action_navigate)
                }
                addView(
                    MaterialButton(this@showMosqueFinderSheet).apply {
                        text = actionText
                        textSize = 12.5f
                        isAllCaps = false
                        setTextColor(Color.WHITE)
                        setBackgroundColor(pal.emerald)
                        cornerRadius = dp(this@showMosqueFinderSheet, 12f)
                        insetTop = 0
                        insetBottom = 0
                        minimumHeight = dp(this@showMosqueFinderSheet, 36f)
                        attachSahlPressSpring()
                        setOnClickListener {
                            sheet.dismiss()
                            if (isNavigating && app.navEngine.state.value.route != null) {
                                app.navEngine.addWaypointStop(place)
                                Toast.makeText(
                                    this@showMosqueFinderSheet,
                                    getString(R.string.stop_added_fmt, place.displayTitle),
                                    Toast.LENGTH_SHORT
                                ).show()
                            } else {
                                app.navEngine.previewRouteTo(place, autoStart = false)
                            }
                        }
                    },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = dp(this@showMosqueFinderSheet, 8f)
                    }
                )
                addView(
                    MaterialButton(this@showMosqueFinderSheet).apply {
                        text = getString(R.string.mosques_action_edit_note)
                        textSize = 12f
                        isAllCaps = false
                        setTextColor(pal.textPrimary)
                        setBackgroundColor(pal.cardSurface)
                        strokeColor = ColorStateList.valueOf(pal.hairline)
                        strokeWidth = dp(this@showMosqueFinderSheet, 1f)
                        cornerRadius = dp(this@showMosqueFinderSheet, 12f)
                        insetTop = 0
                        insetBottom = 0
                        minimumHeight = dp(this@showMosqueFinderSheet, 36f)
                        attachSahlPressSpring()
                        setOnClickListener {
                            showEditMosqueNoteSheet(place, note) {
                                refreshListFn()
                            }
                        }
                    },
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                )
            })
        }
    }

    fun addSectionTitle(title: String) {
        listContainer.addView(TextView(this).apply {
            text = title
            setTextColor(if (pal.isDark) pal.gold else pal.emerald)
            textSize = 12.5f
            setTypeface(typeface, Typeface.BOLD)
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            setPadding(0, dp(this@showMosqueFinderSheet, 6f), 0, dp(this@showMosqueFinderSheet, 6f))
        })
    }

    refreshListFn = {
        listContainer.removeAllViews()
        val favNotes = app.mosqueNotes.getFavorites()
        val favKeys = favNotes.map { it.key }.toSet()

        if (favNotes.isNotEmpty()) {
            addSectionTitle(getString(R.string.mosques_section_favorites))
            val sortedFavs = favNotes.sortedBy {
                val p = it.toPlaceResult()
                estimateEtaMinutes(p, estimateDistanceMeters(p))
            }
            sortedFavs.forEachIndexed { idx, note ->
                listContainer.addView(
                    buildMosqueCard(note.toPlaceResult(), note),
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        if (idx < sortedFavs.lastIndex) bottomMargin = dp(this@showMosqueFinderSheet, 8f)
                    }
                )
            }
        }

        val nearbyFiltered = discoveredMosques
            .filterNot { MosqueNotesStore.keyFor(it.point.lat, it.point.lon) in favKeys }
            .sortedBy { estimateDistanceMeters(it) }

        if (nearbyFiltered.isNotEmpty()) {
            val sectionRes = if (isNavigating) R.string.mosques_section_on_route else R.string.mosques_section_nearby
            if (favNotes.isNotEmpty()) {
                listContainer.addView(
                    buildHairlineDivider(this, pal),
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        dp(this, 1f)
                    ).apply { topMargin = dp(this@showMosqueFinderSheet, 10f) }
                )
            }
            addSectionTitle(getString(sectionRes))
            nearbyFiltered.forEachIndexed { idx, place ->
                val note = app.mosqueNotes.getByLocation(place.point.lat, place.point.lon)
                listContainer.addView(
                    buildMosqueCard(place, note),
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        if (idx < nearbyFiltered.lastIndex) bottomMargin = dp(this@showMosqueFinderSheet, 8f)
                    }
                )
            }
        }
    }

    renderBanner(null)
    refreshListFn()

    com.aly.typography.ArabicFonts.watchRoot(root)
    sheet.setContentView(root)
    sheet.show()

    // Query SahlAdhan live prayer state asynchronously
    lifecycleScope.launch {
        prayerState = SahlPrayerStateClient.query(this@showMosqueFinderSheet)
        renderBanner(prayerState)
        refreshListFn()
    }

    // Load nearby / on-route mosques asynchronously
    if (!isNetworkOnline) {
        statusText.text = getString(R.string.mosques_offline_hint)
        return
    }
    statusText.text = getString(R.string.mosques_searching)
    lifecycleScope.launch {
        val loaded: List<PlaceResult> = if (isNavigating && activeRoute != null) {
            val onRouteRes = app.navEngine.searchStopsAlongRoute("mosque")
            val stops = onRouteRes.getOrDefault(emptyList())
            if (stops.isNotEmpty()) {
                val routePts = activeRoute.points
                stops.sortedBy {
                    MosqueOnRoutePolicy.scoreMosque(it, routePts)?.score ?: Double.MAX_VALUE
                }.take(10)
            } else {
                emptyList()
            }
        } else {
            val update = federatedSearch.search(
                rawQuery = "mosque",
                context = buildSearchContext(isTypeahead = false)
            )
            update.results.take(10)
        }
        discoveredMosques = loaded
        statusText.text = if (loaded.isEmpty() && app.mosqueNotes.getFavorites().isEmpty()) {
            getString(R.string.mosques_empty_nearby)
        } else {
            ""
        }
        refreshListFn()
    }
}

private fun MainActivity.showEditMosqueNoteSheet(
    place: PlaceResult,
    existing: MosqueNote?,
    onSaved: () -> Unit
) {
    val sheet = BottomSheetDialog(this)
    val pal = palette()
    val root = createSheetRoot(this, pal)
    val key = existing?.key ?: MosqueNotesStore.keyFor(place.point.lat, place.point.lon)

    var isFav = existing?.isFavorite ?: false
    var hasWomen = existing?.hasWomenSection ?: false
    var hasParking = existing?.hasParking ?: false
    var hasWudu = existing?.hasWudu ?: false
    var iqamahOffset = JamaahCatchEvaluator.clampIqamahOffset(
        existing?.iqamahOffsetMin ?: JamaahCatchEvaluator.DEFAULT_IQAMAH_OFFSET_MIN
    )

    root.addView(
        SahlDesignComponents.createSheetHeader(
            context = this,
            pal = pal,
            iconRes = R.drawable.ic_sahl_edit,
            title = getString(R.string.mosque_note_sheet_title),
            subtitle = place.displayTitle
        )
    )

    root.addView(
        SahlDesignComponents.createToggleRow(
            context = this,
            pal = pal,
            iconRes = R.drawable.ic_star,
            label = getString(R.string.mosque_note_favorite),
            subtitle = null,
            checked = isFav
        ) { isFav = it }
    )
    root.addView(buildHairlineDivider(this, pal, startMarginDp = 46f))
    root.addView(
        SahlDesignComponents.createToggleRow(
            context = this,
            pal = pal,
            iconRes = R.drawable.ic_mosque,
            label = getString(R.string.mosque_note_women),
            subtitle = null,
            checked = hasWomen
        ) { hasWomen = it }
    )
    root.addView(buildHairlineDivider(this, pal, startMarginDp = 46f))
    root.addView(
        SahlDesignComponents.createToggleRow(
            context = this,
            pal = pal,
            iconRes = R.drawable.ic_parking,
            label = getString(R.string.mosque_note_parking),
            subtitle = null,
            checked = hasParking
        ) { hasParking = it }
    )
    root.addView(buildHairlineDivider(this, pal, startMarginDp = 46f))
    root.addView(
        SahlDesignComponents.createToggleRow(
            context = this,
            pal = pal,
            iconRes = R.drawable.ic_pin,
            label = getString(R.string.mosque_note_wudu),
            subtitle = null,
            checked = hasWudu
        ) { hasWudu = it }
    )
    root.addView(buildHairlineDivider(this, pal, startMarginDp = 46f))

    // Iqamah offset stepper (5..45 min)
    val valueText = TextView(this).apply {
        text = getString(R.string.mosque_note_iqamah_value_fmt, iqamahOffset)
        setTextColor(if (pal.isDark) pal.gold else pal.emerald)
        textSize = 14f
        setTypeface(typeface, Typeface.BOLD)
        fontFeatureSettings = "tnum"
        gravity = Gravity.CENTER
        minWidth = dp(this@showEditMosqueNoteSheet, 56f)
    }

    fun makeStepperBtn(symbol: String, onClick: () -> Unit): MaterialButton =
        MaterialButton(this).apply {
            text = symbol
            textSize = 16f
            setTextColor(pal.textPrimary)
            setBackgroundColor(pal.innerBg)
            strokeColor = ColorStateList.valueOf(pal.hairline)
            strokeWidth = dp(this@showEditMosqueNoteSheet, 1f)
            cornerRadius = dp(this@showEditMosqueNoteSheet, 10f)
            insetTop = 0
            insetBottom = 0
            minimumWidth = dp(this@showEditMosqueNoteSheet, 38f)
            minimumHeight = dp(this@showEditMosqueNoteSheet, 34f)
            attachSahlPressSpring()
            setOnClickListener { onClick() }
        }

    root.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(this@showEditMosqueNoteSheet, 10f), 0, dp(this@showEditMosqueNoteSheet, 10f))
        addView(
            TextView(this@showEditMosqueNoteSheet).apply {
                text = getString(R.string.mosque_note_iqamah_label)
                setTextColor(pal.textPrimary)
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        addView(
            makeStepperBtn("−") {
                iqamahOffset = JamaahCatchEvaluator.clampIqamahOffset(iqamahOffset - 1)
                valueText.text = getString(R.string.mosque_note_iqamah_value_fmt, iqamahOffset)
            },
            LinearLayout.LayoutParams(dp(this@showEditMosqueNoteSheet, 38f), dp(this@showEditMosqueNoteSheet, 34f))
        )
        addView(valueText)
        addView(
            makeStepperBtn("+") {
                iqamahOffset = JamaahCatchEvaluator.clampIqamahOffset(iqamahOffset + 1)
                valueText.text = getString(R.string.mosque_note_iqamah_value_fmt, iqamahOffset)
            },
            LinearLayout.LayoutParams(dp(this@showEditMosqueNoteSheet, 38f), dp(this@showEditMosqueNoteSheet, 34f))
        )
    })

    val noteInput = EditText(this).apply {
        hint = getString(R.string.mosque_note_custom_hint)
        setText(existing?.customNote.orEmpty())
        setTextColor(pal.textPrimary)
        setHintTextColor(pal.textSecondary)
        textSize = 13.5f
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        minLines = 2
        maxLines = 4
        gravity = Gravity.TOP or Gravity.START
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        textDirection = View.TEXT_DIRECTION_FIRST_STRONG
        background = roundedDrawable(pal.innerBg, 14f, this@showEditMosqueNoteSheet, pal.hairline, 1f)
        setPadding(
            dp(this@showEditMosqueNoteSheet, 12f),
            dp(this@showEditMosqueNoteSheet, 10f),
            dp(this@showEditMosqueNoteSheet, 12f),
            dp(this@showEditMosqueNoteSheet, 10f)
        )
    }
    root.addView(
        noteInput,
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(this@showEditMosqueNoteSheet, 14f) }
    )

    root.addView(
        MaterialButton(this).apply {
            text = getString(R.string.mosque_note_save)
            setTextColor(Color.WHITE)
            setBackgroundColor(pal.emerald)
            cornerRadius = dp(this@showEditMosqueNoteSheet, 14f)
            attachSahlPressSpring()
            setOnClickListener {
                app.mosqueNotes.upsert(
                    MosqueNote(
                        key = key,
                        mosqueName = place.displayTitle,
                        lat = place.point.lat,
                        lon = place.point.lon,
                        isFavorite = isFav,
                        hasWomenSection = hasWomen,
                        hasParking = hasParking,
                        hasWudu = hasWudu,
                        iqamahOffsetMin = iqamahOffset,
                        customNote = noteInput.text.toString().trim()
                    )
                )
                Toast.makeText(this@showEditMosqueNoteSheet, R.string.mosque_note_saved_toast, Toast.LENGTH_SHORT).show()
                sheet.dismiss()
                onSaved()
            }
        },
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
    )

    com.aly.typography.ArabicFonts.watchRoot(root)
    sheet.setContentView(root)
    sheet.show()
}
