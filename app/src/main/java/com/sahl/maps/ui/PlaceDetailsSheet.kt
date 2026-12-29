package com.sahl.maps.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.aly.typography.ArabicFonts
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.data.PlaceDetails
import com.sahl.maps.data.PlaceDetailsSource
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.PlaceReview
import com.sahl.maps.data.SahlMapStyles
import java.text.NumberFormat
import java.util.Locale

/**
 * Adaptive luxury Android View bottom sheet styled with SahlMaps' Doha Dusk (dark emerald & gold)
 * and Daylight Cream (warm parchment & deep emerald) palettes and offline Thmanyah typography.
 *
 * Shows known POI metadata immediately and populates rich hours, rating, reviews, phone, website,
 * and address asynchronously via [updateDetails].
 */
class PlaceDetailsSheet(
    private val context: Context,
    private val initialName: String,
    private val initialCategory: String?,
    private val initialDistanceMeters: Int,
    private val initialLat: Double,
    private val initialLon: Double,
    private val isSavedInitially: Boolean,
    private val onDirections: (PlaceResult) -> Unit,
    private val onSave: (PlaceResult) -> Unit,
    private val onDismissCallback: () -> Unit
) {
    private val dialog = BottomSheetDialog(context)
    private val isDarkTheme: Boolean = run {
        val systemDark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val app = context.applicationContext as? SahlMapsApp
        if (app != null) SahlMapStyles.resolveIsDark(app.prefs.mapThemeMode, systemDark) else systemDark
    }
    private val pal = SahlUiPalette.of(context, isDarkTheme)
    private val bgDark = if (isDarkTheme) 0xFF091E18.toInt() else pal.cardSurface
    private val surfaceDark = if (isDarkTheme) 0xFF0E2A22.toInt() else pal.innerBg
    private val cardInner = if (isDarkTheme) 0xFF13362C.toInt() else 0xFFEDE8DC.toInt()
    private val gold = if (isDarkTheme) ContextCompat.getColor(context, R.color.sahl_warm_gold) else pal.emerald
    private val primaryBtnFg = if (isDarkTheme) 0xFF091E18.toInt() else 0xFFF7F5EE.toInt()
    private val green = ContextCompat.getColor(context, R.color.sahl_traffic_green)
    private val red = ContextCompat.getColor(context, R.color.sahl_traffic_red)
    private val textPrimary = pal.textPrimary
    private val textMuted = if (isDarkTheme) 0xFFB2C5BE.toInt() else pal.textSecondary
    private val hairline = if (isDarkTheme) 0x38E5BC54 else pal.hairline
    private val cardStroke = if (isDarkTheme) 0x22E5BC54 else pal.hairline
    private val dividerColor = pal.divider

    private var currentDetails = PlaceDetails(
        id = "poi:${String.format(Locale.US, "%.5f,%.5f", initialLat, initialLon)}",
        name = initialName,
        category = initialCategory,
        lat = initialLat,
        lon = initialLon,
        source = PlaceDetailsSource.LOCAL_POI
    )

    private lateinit var titleView: TextView
    private lateinit var categoryPill: TextView
    private lateinit var distanceView: TextView
    private lateinit var loadingRow: LinearLayout
    private lateinit var callAction: View
    private lateinit var websiteAction: View
    private lateinit var saveLabel: TextView
    private lateinit var saveIcon: ImageView
    private lateinit var hoursCard: LinearLayout
    private lateinit var statusPill: TextView
    private lateinit var todayHoursView: TextView
    private lateinit var toggleHoursBtn: TextView
    private lateinit var weeklyHoursContainer: LinearLayout
    private lateinit var ratingSection: LinearLayout
    private lateinit var ratingNumberView: TextView
    private lateinit var ratingCountView: TextView
    private lateinit var reviewsContainer: LinearLayout
    private lateinit var addressSection: LinearLayout
    private lateinit var addressTextView: TextView
    private lateinit var sourceBadge: TextView
    private var hoursExpanded = false

    fun isShowing(): Boolean = dialog.isShowing

    fun dismiss() {
        if (dialog.isShowing) dialog.dismiss()
    }

    fun show() {
        val sheetPal = pal.copy(
            cardSurface = bgDark,
            hairline = hairline
        )
        val sheetRoot = createSheetRoot(context, sheetPal, horizontalPaddingDp = 0)
        val contentBaseBottomPad = dp(context, 24f)

        val scrollView = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            clipToPadding = false
        }
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val hPad = dp(context, 18f)
            setPadding(hPad, 0, hPad, contentBaseBottomPad)
        }
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(scrollView) { _, insets ->
            val bars = insets.getInsets(
                androidx.core.view.WindowInsetsCompat.Type.navigationBars() or
                    androidx.core.view.WindowInsetsCompat.Type.displayCutout()
            )
            val hPad = dp(context, 18f)
            content.setPadding(hPad + bars.left, 0, hPad + bars.right, contentBaseBottomPad + bars.bottom)
            insets
        }

        // 1. Header: Name + Category Pill + Distance + Close Button
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
        }
        val headerTextCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        titleView = TextView(context).apply {
            text = initialName
            setTextColor(textPrimary)
            textSize = 20f
            typeface = ArabicFonts.boldTypeface() ?: Typeface.DEFAULT_BOLD
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        headerTextCol.addView(titleView)

        val metaRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(context, 6f), 0, 0)
        }
        categoryPill = TextView(context).apply {
            text = initialCategory.orEmpty()
            setTextColor(gold)
            textSize = 11.5f
            typeface = ArabicFonts.mediumTypeface() ?: Typeface.DEFAULT_BOLD
            background = roundedDrawable(surfaceDark, 10f, context, hairline, 1f)
            setPadding(dp(context, 10f), dp(context, 4f), dp(context, 10f), dp(context, 4f))
            visibility = if (!initialCategory.isNullOrBlank()) View.VISIBLE else View.GONE
        }
        metaRow.addView(categoryPill, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(context, 8f) })

        distanceView = TextView(context).apply {
            text = Formatters.formatDistance(context, initialDistanceMeters)
            setTextColor(textMuted)
            textSize = 12.5f
            fontFeatureSettings = "tnum"
            typeface = ArabicFonts.mediumTypeface() ?: Typeface.DEFAULT
        }
        metaRow.addView(distanceView)

        sourceBadge = TextView(context).apply {
            text = context.getString(R.string.place_details_source_osm)
            setTextColor(textMuted)
            textSize = 10.5f
            background = roundedDrawable(cardInner, 8f, context)
            setPadding(dp(context, 7f), dp(context, 2f), dp(context, 7f), dp(context, 2f))
            visibility = View.GONE
        }
        metaRow.addView(sourceBadge, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(context, 8f) })

        headerTextCol.addView(metaRow)
        headerRow.addView(headerTextCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(context, 10f)
        })

        val closeBtn = FrameLayout(context).apply {
            background = roundedDrawable(surfaceDark, 20f, context, hairline, 1f)
            contentDescription = context.getString(R.string.place_details_close)
            isClickable = true
            isFocusable = true
            attachSahlPressSpring()
            setOnClickListener { dismiss() }
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_close)
                imageTintList = ColorStateList.valueOf(textPrimary)
            }, FrameLayout.LayoutParams(dp(context, 18f), dp(context, 18f), Gravity.CENTER))
        }
        headerRow.addView(closeBtn, LinearLayout.LayoutParams(dp(context, 36f), dp(context, 36f)))
        content.addView(headerRow)

        // Subtle loading indicator while rich details fetch asynchronously
        loadingRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(context, 10f), 0, 0)
            addView(ProgressBar(context).apply {
                indeterminateTintList = ColorStateList.valueOf(gold)
            }, LinearLayout.LayoutParams(dp(context, 16f), dp(context, 16f)).apply {
                marginEnd = dp(context, 8f)
            })
            addView(TextView(context).apply {
                text = context.getString(R.string.place_details_loading)
                setTextColor(textMuted)
                textSize = 12f
                typeface = ArabicFonts.mediumTypeface() ?: Typeface.DEFAULT
            })
        }
        content.addView(loadingRow)

        // 2. Primary Actions Row (Directions in Sahl Gold, Call, Website, Save, Share)
        val actionsScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(0, dp(context, 14f), 0, dp(context, 4f))
        }
        val actionsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        actionsRow.addView(buildActionChip(
            label = context.getString(R.string.action_directions),
            iconRes = R.drawable.ic_nav_arrow,
            bgColor = gold,
            fgColor = primaryBtnFg,
            strokeColor = gold
        ) {
            val place = currentDetails.toPlaceResult()
            dismiss()
            onDirections(place)
        })

        callAction = buildActionChip(
            label = context.getString(R.string.action_call),
            iconRes = R.drawable.ic_phone,
            bgColor = surfaceDark,
            fgColor = textPrimary,
            strokeColor = hairline
        ) {
            val phone = currentDetails.phone?.takeIf { it.isNotBlank() } ?: return@buildActionChip
            runCatching {
                context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phone")))
            }
        }.apply { visibility = View.GONE }
        actionsRow.addView(callAction)

        websiteAction = buildActionChip(
            label = context.getString(R.string.action_website),
            iconRes = R.drawable.ic_globe,
            bgColor = surfaceDark,
            fgColor = textPrimary,
            strokeColor = hairline
        ) {
            val url = currentDetails.website?.takeIf { it.isNotBlank() } ?: return@buildActionChip
            val normalized = if (url.startsWith("http://") || url.startsWith("https://")) url else "https://$url"
            runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(normalized)))
            }
        }.apply { visibility = View.GONE }
        actionsRow.addView(websiteAction)

        val savePair = buildSaveActionChip(isSavedInitially) {
            val place = currentDetails.toPlaceResult()
            onSave(place)
        }
        saveIcon = savePair.second
        saveLabel = savePair.third
        actionsRow.addView(savePair.first)

        actionsRow.addView(buildActionChip(
            label = context.getString(R.string.action_share),
            iconRes = R.drawable.ic_share,
            bgColor = surfaceDark,
            fgColor = textPrimary,
            strokeColor = hairline
        ) {
            val coords = String.format(Locale.US, "%.6f,%.6f", currentDetails.lat, currentDetails.lon)
            val shareText = "${currentDetails.name}\ngeo:$coords\nhttps://maps.google.com/?q=$coords"
            runCatching {
                context.startActivity(
                    Intent.createChooser(
                        Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, shareText)
                        },
                        currentDetails.name
                    )
                )
            }
        })

        actionsScroll.addView(actionsRow)
        content.addView(actionsScroll)

        // 3. Hours & Status Card
        hoursCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedDrawable(surfaceDark, 16f, context, cardStroke, 1f)
            setPadding(dp(context, 14f), dp(context, 12f), dp(context, 14f), dp(context, 12f))
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            attachSahlPressSpring()
            setOnClickListener { toggleWeeklyHours() }
        }
        val hoursTopRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        hoursTopRow.addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_clock)
            imageTintList = ColorStateList.valueOf(gold)
        }, LinearLayout.LayoutParams(dp(context, 18f), dp(context, 18f)).apply {
            marginEnd = dp(context, 8f)
        })
        statusPill = TextView(context).apply {
            textSize = 11.5f
            typeface = ArabicFonts.boldTypeface() ?: Typeface.DEFAULT_BOLD
            setPadding(dp(context, 8f), dp(context, 3f), dp(context, 8f), dp(context, 3f))
            visibility = View.GONE
        }
        hoursTopRow.addView(statusPill, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(context, 8f) })

        todayHoursView = TextView(context).apply {
            setTextColor(textPrimary)
            textSize = 12.5f
            typeface = ArabicFonts.mediumTypeface() ?: Typeface.DEFAULT
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        hoursTopRow.addView(todayHoursView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        toggleHoursBtn = TextView(context).apply {
            text = context.getString(R.string.place_details_show_hours)
            setTextColor(gold)
            textSize = 11.5f
            typeface = ArabicFonts.mediumTypeface() ?: Typeface.DEFAULT_BOLD
            setPadding(dp(context, 8f), 0, 0, 0)
            visibility = View.GONE
        }
        hoursTopRow.addView(toggleHoursBtn)
        hoursCard.addView(hoursTopRow)

        weeklyHoursContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, dp(context, 10f), 0, 0)
        }
        hoursCard.addView(weeklyHoursContainer)

        content.addView(hoursCard, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(context, 12f) })

        // 4. Rating & Reviews Section (Google Places)
        ratingSection = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        val ratingSummaryCard = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedDrawable(surfaceDark, 16f, context, cardStroke, 1f)
            setPadding(dp(context, 14f), dp(context, 12f), dp(context, 14f), dp(context, 12f))
        }
        ratingSummaryCard.addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_star)
            imageTintList = ColorStateList.valueOf(gold)
        }, LinearLayout.LayoutParams(dp(context, 22f), dp(context, 22f)).apply {
            marginEnd = dp(context, 8f)
        })
        ratingNumberView = TextView(context).apply {
            setTextColor(textPrimary)
            textSize = 18f
            fontFeatureSettings = "tnum"
            typeface = ArabicFonts.boldTypeface() ?: Typeface.DEFAULT_BOLD
        }
        ratingSummaryCard.addView(ratingNumberView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(context, 8f) })
        ratingCountView = TextView(context).apply {
            setTextColor(textMuted)
            textSize = 12.5f
            fontFeatureSettings = "tnum"
            typeface = ArabicFonts.mediumTypeface() ?: Typeface.DEFAULT
        }
        ratingSummaryCard.addView(ratingCountView)
        ratingSection.addView(ratingSummaryCard)

        reviewsContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(context, 8f), 0, 0)
        }
        ratingSection.addView(reviewsContainer)

        content.addView(ratingSection, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(context, 12f) })

        // 5. Address with tap-to-copy
        addressSection = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedDrawable(surfaceDark, 16f, context, cardStroke, 1f)
            setPadding(dp(context, 14f), dp(context, 12f), dp(context, 14f), dp(context, 12f))
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            attachSahlPressSpring()
            setOnClickListener {
                val addr = currentDetails.formattedAddress?.takeIf { it.isNotBlank() } ?: return@setOnClickListener
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText(currentDetails.name, addr))
                Toast.makeText(context, R.string.place_details_address_copied, Toast.LENGTH_SHORT).show()
            }
        }
        addressSection.addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_pin)
            imageTintList = ColorStateList.valueOf(gold)
        }, LinearLayout.LayoutParams(dp(context, 18f), dp(context, 18f)).apply {
            marginEnd = dp(context, 10f)
        })
        addressTextView = TextView(context).apply {
            setTextColor(textPrimary)
            textSize = 13f
            typeface = ArabicFonts.mediumTypeface() ?: Typeface.DEFAULT
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        }
        addressSection.addView(addressTextView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(context, 10f)
        })
        addressSection.addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_copy)
            imageTintList = ColorStateList.valueOf(textMuted)
        }, LinearLayout.LayoutParams(dp(context, 18f), dp(context, 18f)))

        content.addView(addressSection, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(context, 12f) })

        scrollView.addView(content)
        sheetRoot.addView(scrollView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        ArabicFonts.watchRoot(sheetRoot)
        dialog.setContentView(sheetRoot)
        dialog.setOnShowListener {
            val bottomSheet = dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            if (bottomSheet != null) {
                bottomSheet.setBackgroundColor(Color.TRANSPARENT)
                BottomSheetBehavior.from(bottomSheet).apply {
                    state = BottomSheetBehavior.STATE_EXPANDED
                    skipCollapsed = true
                }
            }
        }
        dialog.setOnDismissListener { onDismissCallback() }
        dialog.show()
    }

    fun updateDetails(details: PlaceDetails) {
        if (!dialog.isShowing) return
        currentDetails = details
        loadingRow.visibility = View.GONE

        if (details.name.isNotBlank()) {
            titleView.text = details.name
        }
        if (!details.category.isNullOrBlank()) {
            categoryPill.text = details.category
            categoryPill.visibility = View.VISIBLE
        }
        sourceBadge.visibility = if (details.source == PlaceDetailsSource.OPENSTREETMAP) View.VISIBLE else View.GONE

        callAction.visibility = if (!details.phone.isNullOrBlank()) View.VISIBLE else View.GONE
        websiteAction.visibility = if (!details.website.isNullOrBlank()) View.VISIBLE else View.GONE

        // Hours & Status
        val hasHours = details.isOpenNow != null ||
            !details.todayHours.isNullOrBlank() ||
            details.weekdayDescriptions.isNotEmpty() ||
            !details.rawOpeningHours.isNullOrBlank()
        if (hasHours) {
            hoursCard.visibility = View.VISIBLE
            when (details.isOpenNow) {
                true -> {
                    statusPill.text = context.getString(R.string.place_details_open_now)
                    statusPill.setTextColor(0xFF062118.toInt())
                    statusPill.background = roundedDrawable(green, 8f, context)
                    statusPill.visibility = View.VISIBLE
                }
                false -> {
                    statusPill.text = context.getString(R.string.place_details_closed)
                    statusPill.setTextColor(0xFFFFFFFF.toInt())
                    statusPill.background = roundedDrawable(red, 8f, context)
                    statusPill.visibility = View.VISIBLE
                }
                null -> statusPill.visibility = View.GONE
            }
            val summary = details.todayHours ?: details.rawOpeningHours ?: ""
            todayHoursView.text = summary
            todayHoursView.visibility = if (summary.isNotBlank()) View.VISIBLE else View.GONE

            val schedule = if (details.weekdayDescriptions.isNotEmpty()) {
                details.weekdayDescriptions
            } else if (!details.rawOpeningHours.isNullOrBlank()) {
                listOf(details.rawOpeningHours)
            } else emptyList()

            weeklyHoursContainer.removeAllViews()
            if (schedule.isNotEmpty()) {
                toggleHoursBtn.visibility = View.VISIBLE
                for (line in schedule) {
                    weeklyHoursContainer.addView(TextView(context).apply {
                        text = line
                        setTextColor(textMuted)
                        textSize = 12f
                        typeface = ArabicFonts.mediumTypeface() ?: Typeface.DEFAULT
                        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                        setPadding(0, dp(context, 3f), 0, dp(context, 3f))
                    })
                }
            } else {
                toggleHoursBtn.visibility = View.GONE
            }
        } else {
            hoursCard.visibility = View.GONE
        }

        // Rating & Reviews (Google Places)
        val rating = details.rating
        if (rating != null && rating > 0.0) {
            ratingSection.visibility = View.VISIBLE
            ratingNumberView.text = String.format(Locale.US, "%.1f", rating)
            val count = details.userRatingCount
            if (count != null && count > 0) {
                val fmtCount = NumberFormat.getIntegerInstance(Locale.getDefault()).format(count)
                ratingCountView.text = context.resources
                    .getQuantityString(R.plurals.place_details_reviews_fmt, count, count)
                    .replace(count.toString(), fmtCount)
                ratingCountView.visibility = View.VISIBLE
            } else {
                ratingCountView.visibility = View.GONE
            }

            reviewsContainer.removeAllViews()
            val reviewsToShow = details.reviews.take(4)
            for (review in reviewsToShow) {
                reviewsContainer.addView(buildReviewCard(review), LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(context, 8f) })
            }
        } else {
            ratingSection.visibility = View.GONE
        }

        // Address
        val address = details.formattedAddress?.takeIf { it.isNotBlank() }
        if (address != null) {
            addressTextView.text = address
            addressSection.visibility = View.VISIBLE
        } else {
            addressSection.visibility = View.GONE
        }
    }

    fun setSavedState(saved: Boolean) {
        if (!::saveLabel.isInitialized) return
        saveLabel.text = context.getString(if (saved) R.string.place_details_saved else R.string.place_details_save)
        val tint = if (saved) gold else textPrimary
        saveIcon.imageTintList = ColorStateList.valueOf(tint)
        saveLabel.setTextColor(tint)
    }

    private fun toggleWeeklyHours() {
        if (weeklyHoursContainer.childCount == 0) return
        hoursExpanded = !hoursExpanded
        android.transition.TransitionManager.beginDelayedTransition(
            hoursCard,
            android.transition.AutoTransition().apply { duration = 180L }
        )
        weeklyHoursContainer.visibility = if (hoursExpanded) View.VISIBLE else View.GONE
        toggleHoursBtn.text = context.getString(
            if (hoursExpanded) R.string.place_details_hide_hours else R.string.place_details_show_hours
        )
    }

    private fun buildActionChip(
        label: String,
        iconRes: Int,
        bgColor: Int,
        fgColor: Int,
        strokeColor: Int,
        onClick: () -> Unit
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        background = roundedDrawable(bgColor, 14f, context, strokeColor, 1f)
        setPadding(dp(context, 14f), dp(context, 10f), dp(context, 14f), dp(context, 10f))
        isClickable = true
        isFocusable = true
        attachSahlPressSpring()
        setOnClickListener { onClick() }
        addView(ImageView(context).apply {
            setImageResource(iconRes)
            imageTintList = ColorStateList.valueOf(fgColor)
        }, LinearLayout.LayoutParams(dp(context, 16f), dp(context, 16f)).apply {
            marginEnd = dp(context, 6f)
        })
        addView(TextView(context).apply {
            text = label
            setTextColor(fgColor)
            textSize = 13f
            typeface = ArabicFonts.boldTypeface() ?: Typeface.DEFAULT_BOLD
            maxLines = 1
        })
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            dp(context, 42f)
        ).apply { marginEnd = dp(context, 8f) }
    }

    private fun buildSaveActionChip(
        saved: Boolean,
        onClick: () -> Unit
    ): Triple<LinearLayout, ImageView, TextView> {
        val fg = if (saved) gold else textPrimary
        val icon = ImageView(context).apply {
            setImageResource(R.drawable.ic_bookmark)
            imageTintList = ColorStateList.valueOf(fg)
        }
        val label = TextView(context).apply {
            text = context.getString(if (saved) R.string.place_details_saved else R.string.place_details_save)
            setTextColor(fg)
            textSize = 13f
            typeface = ArabicFonts.boldTypeface() ?: Typeface.DEFAULT_BOLD
            maxLines = 1
        }
        val chip = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = roundedDrawable(surfaceDark, 14f, context, hairline, 1f)
            setPadding(dp(context, 14f), dp(context, 10f), dp(context, 14f), dp(context, 10f))
            isClickable = true
            isFocusable = true
            attachSahlPressSpring()
            setOnClickListener { onClick() }
            addView(icon, LinearLayout.LayoutParams(dp(context, 16f), dp(context, 16f)).apply {
                marginEnd = dp(context, 6f)
            })
            addView(label)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(context, 42f)
            ).apply { marginEnd = dp(context, 8f) }
        }
        return Triple(chip, icon, label)
    }

    private fun buildReviewCard(review: PlaceReview): LinearLayout {
        var expanded = false
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedDrawable(cardInner, 14f, context, cardStroke, 1f)
            setPadding(dp(context, 12f), dp(context, 10f), dp(context, 12f), dp(context, 10f))
        }
        val top = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(TextView(context).apply {
            text = review.authorName
            setTextColor(textPrimary)
            textSize = 12.5f
            typeface = ArabicFonts.boldTypeface() ?: Typeface.DEFAULT_BOLD
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(context, 8f)
        })
        if (review.rating > 0.0) {
            top.addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_star)
                imageTintList = ColorStateList.valueOf(gold)
            }, LinearLayout.LayoutParams(dp(context, 13f), dp(context, 13f)).apply {
                marginEnd = dp(context, 3f)
            })
            top.addView(TextView(context).apply {
                text = String.format(Locale.US, "%.1f", review.rating)
                setTextColor(gold)
                textSize = 12f
                typeface = ArabicFonts.boldTypeface() ?: Typeface.DEFAULT_BOLD
            })
        }
        card.addView(top)

        if (review.relativeTime.isNotBlank()) {
            card.addView(TextView(context).apply {
                text = review.relativeTime
                setTextColor(textMuted)
                textSize = 11f
                typeface = ArabicFonts.mediumTypeface() ?: Typeface.DEFAULT
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                setPadding(0, dp(context, 2f), 0, dp(context, 4f))
            })
        }

        if (review.text.isNotBlank()) {
            val bodyView = TextView(context).apply {
                text = review.text
                setTextColor(textPrimary)
                textSize = 12.5f
                typeface = ArabicFonts.mediumTypeface() ?: Typeface.DEFAULT
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                maxLines = 3
                ellipsize = TextUtils.TruncateAt.END
            }
            val toggleView = TextView(context).apply {
                text = context.getString(R.string.place_details_read_more)
                setTextColor(gold)
                textSize = 11.5f
                typeface = ArabicFonts.mediumTypeface() ?: Typeface.DEFAULT_BOLD
                setPadding(0, dp(context, 4f), 0, 0)
                visibility = if (review.text.length > 130) View.VISIBLE else View.GONE
            }
            card.isClickable = true
            card.setOnClickListener {
                expanded = !expanded
                android.transition.TransitionManager.beginDelayedTransition(
                    card,
                    android.transition.AutoTransition().apply { duration = 160L }
                )
                bodyView.maxLines = if (expanded) Int.MAX_VALUE else 3
                bodyView.ellipsize = if (expanded) null else TextUtils.TruncateAt.END
                toggleView.text = context.getString(
                    if (expanded) R.string.place_details_read_less else R.string.place_details_read_more
                )
            }
            card.addView(bodyView)
            card.addView(toggleView)
        }
        return card
    }
}
