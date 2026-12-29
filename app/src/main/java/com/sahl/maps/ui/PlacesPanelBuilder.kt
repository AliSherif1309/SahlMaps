package com.sahl.maps.ui

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.aly.typography.ArabicDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.sahl.maps.R
import com.sahl.maps.data.PlaceCategory
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.SavedPlacesStore
import com.sahl.maps.nav.GeoMath
import com.sahl.maps.ui.sheets.showPlaceActionSheet
import com.sahl.maps.ui.sheets.showSaveEditPlaceSheet
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

internal enum class RelativeTimeKind {
    NONE,
    TODAY,
    YESTERDAY,
    DATE
}

internal object RelativeTimeLabel {
    fun resolve(millis: Long, nowCalendar: Calendar = Calendar.getInstance()): RelativeTimeKind {
        if (millis <= 0L) return RelativeTimeKind.NONE
        val then = Calendar.getInstance(nowCalendar.timeZone).apply { timeInMillis = millis }
        val sameYear = nowCalendar.get(Calendar.YEAR) == then.get(Calendar.YEAR)
        val dayDiff = nowCalendar.get(Calendar.DAY_OF_YEAR) - then.get(Calendar.DAY_OF_YEAR)
        return when {
            sameYear && dayDiff == 0 -> RelativeTimeKind.TODAY
            sameYear && dayDiff == 1 -> RelativeTimeKind.YESTERDAY
            else -> RelativeTimeKind.DATE
        }
    }
}

internal fun MainActivity.populatePlacesPanel(
    container: LinearLayout,
    inOverlay: Boolean,
    onSelectPlace: (PlaceResult) -> Unit,
    onQuickRoute: (PlaceResult) -> Unit
) {
    val pal = palette()
    fun syncCollapsedVisibility() {
        if (!inOverlay) {
            val isCollapsed = exploreSheetBehavior?.state == com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_COLLAPSED
            NavHudTransitionHelper.setExploreSheetListVisible(container, !isCollapsed)
        }
    }
    container.addView(buildSegmentedTabBar(pal, inOverlay))

    when (activePlacesTab) {
        MainActivity.PlacesTab.RECENT -> {
            val rawRecents = app.savedPlaces.getRecents()
            val recents = if (inOverlay) {
                SavedPlacesStore.filterExcludingHomeAndWork(
                    rawRecents,
                    app.savedPlaces.home,
                    app.savedPlaces.work
                )
            } else {
                rawRecents
            }
            if (recents.isEmpty()) {
                container.addView(buildPlacesEmptyCard(pal, R.drawable.ic_pin, R.string.no_recent_places))
                syncCollapsedVisibility()
                return
            }
            if (!inOverlay) {
                val clearRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.END or Gravity.CENTER_VERTICAL
                    setPadding(dp(this@populatePlacesPanel, 6f), dp(this@populatePlacesPanel, 2f), dp(this@populatePlacesPanel, 4f), dp(this@populatePlacesPanel, 2f))
                    addView(TextView(this@populatePlacesPanel).apply {
                        text = getString(R.string.clear_history_short)
                        setTextColor(pal.textSecondary)
                        textSize = 12f
                        setTypeface(typeface, Typeface.BOLD)
                        setPadding(dp(this@populatePlacesPanel, 8f), dp(this@populatePlacesPanel, 4f), dp(this@populatePlacesPanel, 8f), dp(this@populatePlacesPanel, 4f))
                        attachSahlPressSpring()
                        setOnClickListener {
                            it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                            confirmAndClearHistory()
                        }
                    })
                }
                container.addView(clearRow)
            }
            recents.forEachIndexed { idx, place ->
                val saved = app.savedPlaces.findFavorite(place)
                val displayPlace = saved ?: place
                val row = buildPlaceRow(
                    place = displayPlace,
                    isFav = saved != null,
                    onQuickRoute = { onQuickRoute(displayPlace) },
                    onRemove = {
                        app.savedPlaces.removeRecent(place)
                        refreshRecents()
                        if (searchOverlay.visibility == View.VISIBLE) refreshOverlayRecents()
                        Snackbar.make(rootContainer, R.string.qol_recent_removed, Snackbar.LENGTH_LONG)
                            .setAction(R.string.qol_undo) {
                                app.savedPlaces.addRecent(place)
                                refreshRecents()
                                if (searchOverlay.visibility == View.VISIBLE) refreshOverlayRecents()
                            }
                            .apply { if (!inOverlay) snackbarAnchor()?.let { anchor -> setAnchorView(anchor) } }
                            .show()
                    },
                    timestampLabel = formatRelativeTimestamp(place.lastVisitedAt),
                    onSaveToggle = {
                        showSaveEditPlaceSheet(displayPlace) {
                            refreshRecents()
                            if (searchOverlay.visibility == View.VISIBLE) refreshOverlayRecents()
                        }
                    }
                )
                row.setOnClickListener { onSelectPlace(displayPlace) }
                row.setOnLongClickListener { showPlaceActionSheet(displayPlace); true }
                container.addView(row)
                if (idx < recents.lastIndex) {
                    container.addView(buildHairlineDivider(this, pal, startMarginDp = 60f))
                }
            }
        }

        MainActivity.PlacesTab.FAVORITES -> {
            if (!inOverlay) {
                container.addView(buildHomeWorkPinnedRow(pal, onSelectPlace))
            }
            val rawFavorites = app.savedPlaces.getFavorites()
            val baseFavorites = if (inOverlay) {
                SavedPlacesStore.filterExcludingHomeAndWork(
                    rawFavorites,
                    app.savedPlaces.home,
                    app.savedPlaces.work
                )
            } else {
                rawFavorites
            }
            val customCategoryCounts = linkedMapOf<String, Int>().apply {
                val canonical = linkedMapOf<String, String>()
                val byLower = linkedMapOf<String, Int>()
                baseFavorites.forEach { fav ->
                    val cat = fav.effectiveFavoriteCategory
                    if (cat.isNotEmpty()) {
                        val key = cat.lowercase(Locale.ROOT)
                        canonical.putIfAbsent(key, cat)
                        byLower[key] = (byLower[key] ?: 0) + 1
                    }
                }
                canonical.entries
                    .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.value })
                    .forEach { (k, label) -> put(label, byLower[k] ?: 0) }
            }
            val activeCustomFilter = selectedFavoriteCategoryFilter
            if (activeCustomFilter != null &&
                customCategoryCounts.keys.none { it.equals(activeCustomFilter, ignoreCase = true) }
            ) {
                selectedFavoriteCategoryFilter = null
            }
            if (customCategoryCounts.isNotEmpty()) {
                container.addView(
                    buildCustomFavoriteCategoryStrip(
                        pal = pal,
                        inOverlay = inOverlay,
                        categoryCounts = customCategoryCounts,
                        totalCount = baseFavorites.size
                    )
                )
            }
            val favorites = selectedFavoriteCategoryFilter?.let { filter ->
                baseFavorites.filter { it.effectiveFavoriteCategory.equals(filter, ignoreCase = true) }
            } ?: baseFavorites
            if (favorites.isEmpty()) {
                val emptyMsg = if (selectedFavoriteCategoryFilter != null) {
                    R.string.fav_category_empty_filter
                } else {
                    R.string.no_favorites_yet
                }
                container.addView(buildPlacesEmptyCard(pal, R.drawable.ic_star, emptyMsg))
                syncCollapsedVisibility()
                return
            }
            favorites.forEachIndexed { idx, place ->
                val displayCategory = place.effectiveFavoriteCategory.ifBlank {
                    getString(placeCategoryLabelRes(place.savedCategory))
                }
                val row = buildPlaceRow(
                    place = place,
                    isFav = true,
                    onQuickRoute = { onQuickRoute(place) },
                    categoryIconRes = placeCategoryIconRes(place.savedCategory),
                    categoryLabel = displayCategory,
                    onEdit = {
                        showSaveEditPlaceSheet(place) {
                            refreshRecents()
                            if (searchOverlay.visibility == View.VISIBLE) refreshOverlayRecents()
                        }
                    }
                )
                row.setOnClickListener { onSelectPlace(place) }
                row.setOnLongClickListener { showPlaceActionSheet(place); true }
                container.addView(row)
                if (idx < favorites.lastIndex) {
                    container.addView(buildHairlineDivider(this, pal, startMarginDp = 60f))
                }
            }
        }

        MainActivity.PlacesTab.CATEGORIES -> {
            container.addView(buildCategoryFilterStrip(pal, inOverlay))
            val rawFiltered = app.savedPlaces.getFavoritesByCategory(selectedCategoryFilter)
            val filtered = if (inOverlay) {
                SavedPlacesStore.filterExcludingHomeAndWork(
                    rawFiltered,
                    app.savedPlaces.home,
                    app.savedPlaces.work
                )
            } else {
                rawFiltered
            }
            if (filtered.isEmpty()) {
                container.addView(buildPlacesEmptyCard(pal, R.drawable.ic_pin, R.string.no_category_places))
                syncCollapsedVisibility()
                return
            }
            filtered.forEachIndexed { idx, place ->
                val displayCategory = place.effectiveFavoriteCategory.ifBlank {
                    getString(placeCategoryLabelRes(place.savedCategory))
                }
                val row = buildPlaceRow(
                    place = place,
                    isFav = true,
                    onQuickRoute = { onQuickRoute(place) },
                    categoryIconRes = placeCategoryIconRes(place.savedCategory),
                    categoryLabel = displayCategory,
                    onEdit = {
                        showSaveEditPlaceSheet(place) {
                            refreshRecents()
                            if (searchOverlay.visibility == View.VISIBLE) refreshOverlayRecents()
                        }
                    }
                )
                row.setOnClickListener { onSelectPlace(place) }
                row.setOnLongClickListener { showPlaceActionSheet(place); true }
                container.addView(row)
                if (idx < filtered.lastIndex) {
                    container.addView(buildHairlineDivider(this, pal, startMarginDp = 60f))
                }
            }
        }
    }
    syncCollapsedVisibility()
}

internal fun MainActivity.buildSegmentedTabBar(pal: SahlUiPalette, inOverlay: Boolean): View {
    val bar = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = roundedDrawable(
            fillColor = if (pal.isDark) 0xFF1E2925.toInt() else 0xFFF9F7F2.toInt(),
            radiusDp = 16f,
            context = this@buildSegmentedTabBar,
            strokeColor = pal.hairline,
            strokeDp = 1f
        )
        val pad = dp(this@buildSegmentedTabBar, 4f)
        setPadding(pad, pad, pad, pad)
    }
    val tabs = listOf(
        MainActivity.PlacesTab.RECENT to R.string.tab_recent,
        MainActivity.PlacesTab.FAVORITES to R.string.tab_favorites,
        MainActivity.PlacesTab.CATEGORIES to R.string.tab_categories
    )
    tabs.forEach { (tab, labelRes) ->
        val selected = activePlacesTab == tab
        val tabView = TextView(this).apply {
            text = getString(labelRes)
            gravity = Gravity.CENTER
            textSize = 12.5f
            maxLines = 1
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(
                if (selected) 0xFFFFFFFF.toInt() else pal.textSecondary
            )
            background = if (selected) {
                roundedDrawable(
                    fillColor = if (pal.isDark) 0xFF1E8A70.toInt() else 0xFF0B5D4B.toInt(),
                    radiusDp = 12f,
                    context = this@buildSegmentedTabBar
                )
            } else {
                null
            }
            setPadding(dp(this@buildSegmentedTabBar, 8f), dp(this@buildSegmentedTabBar, 8f), dp(this@buildSegmentedTabBar, 8f), dp(this@buildSegmentedTabBar, 8f))
            attachSahlPressSpring()
            setOnClickListener {
                if (activePlacesTab != tab) {
                    it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    activePlacesTab = tab
                    TransitionManager.beginDelayedTransition(
                        recentsContainer,
                        AutoTransition().apply { duration = 180L }
                    )
                    refreshRecents()
                    if (inOverlay || searchOverlay.visibility == View.VISIBLE) {
                        TransitionManager.beginDelayedTransition(
                            searchOverlayRecentsList,
                            AutoTransition().apply { duration = 180L }
                        )
                        refreshOverlayRecents()
                    }
                }
            }
        }
        bar.addView(tabView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    }
    return LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(bar, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = dp(this@buildSegmentedTabBar, 4f)
            bottomMargin = dp(this@buildSegmentedTabBar, 8f)
        })
    }
}

internal fun MainActivity.buildHomeWorkPinnedRow(
    pal: SahlUiPalette,
    onSelectPlace: (PlaceResult) -> Unit
): View {
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    fun pinnedCard(isHome: Boolean, place: PlaceResult?): View {
        val label = getString(if (isHome) R.string.chip_home else R.string.chip_work)
        val subtitle = place?.displayTitle ?: getString(if (isHome) R.string.set_home_prompt else R.string.set_work_prompt)
        val iconRes = if (isHome) R.drawable.ic_home else R.drawable.ic_work
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedDrawable(
                fillColor = if (pal.isDark) 0xFF1E2925.toInt() else pal.innerBg,
                radiusDp = 14f,
                context = this@buildHomeWorkPinnedRow,
                strokeColor = if (place != null) 0x33E2C25B else pal.hairline,
                strokeDp = 1f
            )
            setPadding(dp(this@buildHomeWorkPinnedRow, 10f), dp(this@buildHomeWorkPinnedRow, 10f), dp(this@buildHomeWorkPinnedRow, 10f), dp(this@buildHomeWorkPinnedRow, 10f))
            attachSahlPressSpring()
            addView(
                SahlDesignComponents.createIconBadge(
                    context = this@buildHomeWorkPinnedRow,
                    pal = pal,
                    iconRes = iconRes,
                    sizeDp = 34f,
                    iconPadDp = 7.5f
                ),
                LinearLayout.LayoutParams(dp(this@buildHomeWorkPinnedRow, 34f), dp(this@buildHomeWorkPinnedRow, 34f)).apply {
                    marginEnd = dp(this@buildHomeWorkPinnedRow, 10f)
                }
            )
            addView(LinearLayout(this@buildHomeWorkPinnedRow).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(this@buildHomeWorkPinnedRow).apply {
                    text = label
                    setTextColor(pal.textPrimary)
                    textSize = 13f
                    setTypeface(typeface, Typeface.BOLD)
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                })
                addView(TextView(this@buildHomeWorkPinnedRow).apply {
                    text = subtitle
                    setTextColor(pal.textSecondary)
                    textSize = 11.5f
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                })
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            setOnClickListener {
                if (place != null) onSelectPlace(place)
                else openSearchOverlay(if (isHome) MainActivity.SearchOverlayMode.PICK_HOME else MainActivity.SearchOverlayMode.PICK_WORK)
            }
            setOnLongClickListener {
                openSearchOverlay(if (isHome) MainActivity.SearchOverlayMode.PICK_HOME else MainActivity.SearchOverlayMode.PICK_WORK)
                true
            }
        }
    }
    row.addView(pinnedCard(true, app.savedPlaces.home), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
        marginEnd = dp(this@buildHomeWorkPinnedRow, 6f)
    })
    row.addView(pinnedCard(false, app.savedPlaces.work), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
        marginStart = dp(this@buildHomeWorkPinnedRow, 6f)
    })
    return LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(row, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            bottomMargin = dp(this@buildHomeWorkPinnedRow, 8f)
        })
    }
}

internal fun MainActivity.buildCustomFavoriteCategoryStrip(
    pal: SahlUiPalette,
    inOverlay: Boolean,
    categoryCounts: Map<String, Int>,
    totalCount: Int
): View {
    val scroll = android.widget.HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
    }
    val strip = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(this@buildCustomFavoriteCategoryStrip, 2f), 0, dp(this@buildCustomFavoriteCategoryStrip, 8f))
    }
    fun addFilterChip(categoryValue: String?, label: String, count: Int) {
        val selected = if (categoryValue == null) {
            selectedFavoriteCategoryFilter == null
        } else {
            selectedFavoriteCategoryFilter?.equals(categoryValue, ignoreCase = true) == true
        }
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
                context = this@buildCustomFavoriteCategoryStrip,
                strokeColor = if (selected) 0x00000000 else pal.hairline,
                strokeDp = 1f
            )
            setPadding(
                dp(this@buildCustomFavoriteCategoryStrip, 11f),
                dp(this@buildCustomFavoriteCategoryStrip, 6f),
                dp(this@buildCustomFavoriteCategoryStrip, 11f),
                dp(this@buildCustomFavoriteCategoryStrip, 6f)
            )
            attachSahlPressSpring()
            addView(TextView(this@buildCustomFavoriteCategoryStrip).apply {
                text = getString(R.string.label_count_fmt, label, count)
                setTextColor(fg)
                textSize = 12f
                setTypeface(typeface, Typeface.BOLD)
                maxLines = 1
            })
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                selectedFavoriteCategoryFilter = categoryValue
                refreshRecents()
                if (inOverlay || searchOverlay.visibility == View.VISIBLE) {
                    refreshOverlayRecents()
                }
            }
            if (categoryValue != null) {
                setOnLongClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    val options = arrayOf(
                        getString(R.string.saved_list_rename),
                        getString(R.string.saved_list_delete)
                    )
                    ArabicDialogBuilder(this@buildCustomFavoriteCategoryStrip)
                        .setTitle(categoryValue)
                        .setItems(options) { _, which ->
                            if (which == 0) {
                                val input = EditText(this@buildCustomFavoriteCategoryStrip).apply {
                                    setText(categoryValue)
                                    setSelection(categoryValue.length)
                                    setTextColor(pal.textPrimary)
                                    setSingleLine()
                                }
                                ArabicDialogBuilder(this@buildCustomFavoriteCategoryStrip)
                                    .setTitle(R.string.saved_list_rename)
                                    .setView(input)
                                    .setPositiveButton(android.R.string.ok) { _, _ ->
                                        val newName = input.text.toString().trim()
                                        if (newName.isNotBlank() && !newName.equals(categoryValue, ignoreCase = true)) {
                                            app.savedPlaces.renameFavoriteCategory(categoryValue, newName)
                                            if (selectedFavoriteCategoryFilter?.equals(categoryValue, ignoreCase = true) == true) {
                                                selectedFavoriteCategoryFilter = newName
                                            }
                                            refreshRecents()
                                            if (inOverlay || searchOverlay.visibility == View.VISIBLE) refreshOverlayRecents()
                                        }
                                    }
                                    .setNegativeButton(R.string.cancel, null)
                                    .show()
                            } else {
                                ArabicDialogBuilder(this@buildCustomFavoriteCategoryStrip)
                                    .setTitle(R.string.saved_list_delete)
                                    .setMessage(getString(R.string.saved_list_delete_confirm, categoryValue))
                                    .setPositiveButton(R.string.offline_delete) { _, _ ->
                                        app.savedPlaces.deleteFavoriteCategory(categoryValue, deletePlaces = false)
                                        if (selectedFavoriteCategoryFilter?.equals(categoryValue, ignoreCase = true) == true) {
                                            selectedFavoriteCategoryFilter = null
                                        }
                                        refreshRecents()
                                        if (inOverlay || searchOverlay.visibility == View.VISIBLE) refreshOverlayRecents()
                                    }
                                    .setNegativeButton(R.string.cancel, null)
                                    .show()
                            }
                        }
                        .show()
                    true
                }
            }
        }
        strip.addView(chip, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            marginEnd = dp(this@buildCustomFavoriteCategoryStrip, 6f)
        })
    }

    addFilterChip(null, getString(R.string.cat_all), totalCount)
    categoryCounts.forEach { (catName, count) ->
        addFilterChip(catName, catName, count)
    }
    scroll.addView(strip)
    return scroll
}

internal fun MainActivity.buildCategoryFilterStrip(pal: SahlUiPalette, inOverlay: Boolean): View {
    val counts = app.savedPlaces.countByCategory()
    val total = counts.values.sum()
    val scroll = android.widget.HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
    }
    val strip = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(this@buildCategoryFilterStrip, 2f), 0, dp(this@buildCategoryFilterStrip, 8f))
    }
    fun addChip(category: PlaceCategory?, label: String, count: Int, iconRes: Int?) {
        val selected = selectedCategoryFilter == category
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
                radiusDp = 18f,
                context = this@buildCategoryFilterStrip,
                strokeColor = if (selected) 0x00000000 else pal.hairline,
                strokeDp = 1f
            )
            setPadding(dp(this@buildCategoryFilterStrip, 10f), dp(this@buildCategoryFilterStrip, 7f), dp(this@buildCategoryFilterStrip, 10f), dp(this@buildCategoryFilterStrip, 7f))
            attachSahlPressSpring()
            val fg = when {
                selected && pal.isDark -> 0xFF091E18.toInt()
                selected -> 0xFFFFFFFF.toInt()
                else -> pal.textPrimary
            }
            if (iconRes != null) {
                addView(ImageView(this@buildCategoryFilterStrip).apply {
                    setImageResource(iconRes)
                    imageTintList = ColorStateList.valueOf(fg)
                    scaleType = ImageView.ScaleType.CENTER_INSIDE
                }, LinearLayout.LayoutParams(dp(this@buildCategoryFilterStrip, 14f), dp(this@buildCategoryFilterStrip, 14f)).apply {
                    marginEnd = dp(this@buildCategoryFilterStrip, 5f)
                })
            }
            addView(TextView(this@buildCategoryFilterStrip).apply {
                text = getString(R.string.label_count_fmt, label, count)
                setTextColor(fg)
                textSize = 12f
                setTypeface(typeface, Typeface.BOLD)
                maxLines = 1
            })
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                selectedCategoryFilter = category
                refreshRecents()
                if (inOverlay || searchOverlay.visibility == View.VISIBLE) {
                    refreshOverlayRecents()
                }
            }
        }
        strip.addView(chip, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            marginEnd = dp(this@buildCategoryFilterStrip, 6f)
        })
    }
    addChip(null, getString(R.string.cat_all), total, null)
    PlaceCategory.entries.forEach { cat ->
        addChip(cat, getString(placeCategoryLabelRes(cat)), counts[cat] ?: 0, placeCategoryIconRes(cat))
    }
    scroll.addView(strip)
    return scroll
}

internal fun MainActivity.buildPlacesEmptyCard(pal: SahlUiPalette, iconRes: Int, messageRes: Int): View {
    val ctx = this
    return LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = roundedDrawable(pal.innerBg, 18f, ctx, pal.hairline, 1f)
        setPadding(dp(ctx, 14f), dp(ctx, 14f), dp(ctx, 14f), dp(ctx, 14f))
        addView(ImageView(ctx).apply {
            setImageResource(iconRes)
            imageTintList = ColorStateList.valueOf(if (pal.isDark) pal.gold else pal.emerald)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            background = roundedDrawable(
                if (pal.isDark) 0x26D4A359 else 0x140E4D3B, 22f, ctx, pal.hairline, 1f
            )
            val p = dp(ctx, 11f)
            setPadding(p, p, p, p)
        }, LinearLayout.LayoutParams(dp(ctx, 44f), dp(ctx, 44f)).apply { marginEnd = dp(ctx, 14f) })
        addView(TextView(ctx).apply {
            text = getString(messageRes)
            setTextColor(pal.textSecondary)
            textSize = 13.5f
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    }
}

internal fun MainActivity.formatRelativeTimestamp(millis: Long): String? =
    when (RelativeTimeLabel.resolve(millis)) {
        RelativeTimeKind.NONE -> null
        RelativeTimeKind.TODAY -> getString(R.string.time_today)
        RelativeTimeKind.YESTERDAY -> getString(R.string.time_yesterday)
        RelativeTimeKind.DATE -> SimpleDateFormat("MMM d", Formatters.appLocale(this)).format(Date(millis))
    }

internal fun MainActivity.buildPlaceRow(
    place: PlaceResult,
    isFav: Boolean,
    onQuickRoute: (() -> Unit)? = null,
    onRemove: (() -> Unit)? = null,
    timestampLabel: String? = null,
    categoryIconRes: Int? = null,
    categoryLabel: String? = null,
    onSaveToggle: (() -> Unit)? = null,
    onEdit: (() -> Unit)? = null
): View {
    val distMeters = if (place.needsCoordinatesLookup) {
        place.distanceMeters?.toInt()?.takeIf { it >= 0 }
    } else {
        place.distanceMeters?.toInt()?.takeIf { it >= 0 }
            ?: GeoMath.distanceMeters(app.navEngine.state.value.displayLocation, place.point).toInt()
    }
    return buildPlaceRow(
        context = this,
        palette = palette(),
        place = place,
        distanceMeters = distMeters,
        isFav = isFav,
        onQuickRoute = onQuickRoute,
        onRemove = onRemove,
        timestampLabel = timestampLabel,
        categoryIconRes = categoryIconRes,
        categoryLabel = categoryLabel,
        onSaveToggle = onSaveToggle,
        onEdit = onEdit
    )
}
