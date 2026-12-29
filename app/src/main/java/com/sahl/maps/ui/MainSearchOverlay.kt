package com.sahl.maps.ui

import android.content.ClipboardManager
import android.text.Editable
import android.text.TextWatcher
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.aly.typography.ArabicDialogBuilder
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.sahl.maps.R
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.GooglePlacesDiagnosticStatus
import com.sahl.maps.data.GooglePlacesError
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.QatarAddressParser
import com.sahl.maps.data.QatarInwaniClient
import com.sahl.maps.data.SavedPlacesStore
import com.sahl.maps.data.SearchContext
import com.sahl.maps.data.SearchCoordinateHelper
import com.sahl.maps.data.SearchLinkResolver
import com.sahl.maps.ui.sheets.showBluePlateDialog
import com.sahl.maps.ui.sheets.showPlaceActionSheet
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal fun MainActivity.setupSearchOverlay() {
    btnSearchOverlayBack.setOnClickListener { closeSearchOverlay() }
    btnSearchOverlayVoice.setOnClickListener { launchVoiceSearch() }
    btnSearchBluePlate.attachSahlPressSpring()
    btnSearchBluePlate.setOnClickListener { showBluePlateDialog() }
    btnSearchPasteLocation.attachSahlPressSpring()
    btnSearchOverlayClear.setOnClickListener {
        searchJob?.cancel()
        resolvePlaceJob?.cancel()
        federatedSearch.clearSessionToken()
        searchRequestSeq++
        currentExactCoordPlace = null
        searchOverlayInput.text.clear()
        searchOverlayProgress.visibility = View.GONE
        hideOverlayLoadingSkeleton()
        refreshOverlayRecents()
    }
    btnClearAllRecents.setOnClickListener {
        it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        confirmAndClearHistory()
    }
    searchOverlayInput.addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(s: Editable?) {
            val q = s?.toString().orEmpty()
            btnSearchOverlayClear.visibility = if (q.isNotEmpty()) View.VISIBLE else View.GONE
            searchOverlayQuickChipsRow.visibility = if (q.isBlank()) View.VISIBLE else View.GONE
            if (suppressNextSearchTextChange) {
                suppressNextSearchTextChange = false
                return
            }
            searchJob?.cancel()
            val bias = currentSearchBiasPoint()
            val exactPoint = SearchCoordinateHelper.parseCoordinates(q, bias)
            if (exactPoint != null) {
                val exactPlace = SearchCoordinateHelper.buildExactCoordPlace(
                    exactPoint,
                    getString(R.string.exact_coords_title)
                )
                currentExactCoordPlace = exactPlace
                showOverlayResults(listOf(exactPlace), showEmptyToast = false)
                searchJob = lifecycleScope.launch {
                    delay(280L)
                    runOverlaySearch(q, showErrorToast = false)
                }
                return
            }
            currentExactCoordPlace = null
            val isLink = SearchLinkResolver.looksLikeMapLink(q)
            val isBluePlate = QatarAddressParser.parse(q) != null
            if (!isLink && !isBluePlate && q.trim().length < 2) {
                searchRequestSeq++
                searchOverlayProgress.visibility = View.GONE
                hideOverlayLoadingSkeleton()
                searchOverlayResultsList.visibility = View.GONE
                searchOverlayRecentsHeader.visibility = View.VISIBLE
                searchOverlayRecentsList.visibility = View.VISIBLE
                return
            }
            searchJob = lifecycleScope.launch {
                delay(if (isLink) 120L else 280L)
                runOverlaySearch(q, showErrorToast = false)
            }
        }
    })
    searchOverlayInput.setOnEditorActionListener { _, actionId, event ->
        val isSubmitAction = actionId == EditorInfo.IME_ACTION_SEARCH ||
            actionId == EditorInfo.IME_ACTION_DONE ||
            (actionId == EditorInfo.IME_NULL &&
                event?.action == KeyEvent.ACTION_DOWN &&
                event.keyCode == KeyEvent.KEYCODE_ENTER)
        if (!isSubmitAction) return@setOnEditorActionListener false

        searchJob?.cancel()
        val query = searchOverlayInput.text.toString()
        val exactPoint = SearchCoordinateHelper.parseCoordinates(query, currentSearchBiasPoint())
        if (exactPoint != null) {
            val existing = currentExactCoordPlace
            val chosen = if (existing != null && existing.point == exactPoint) {
                existing
            } else {
                SearchCoordinateHelper.buildExactCoordPlace(
                    exactPoint,
                    getString(R.string.exact_coords_title)
                )
            }
            closeSearchOverlay()
            handleOverlayPlaceSelected(chosen)
            return@setOnEditorActionListener true
        }
        if (SearchLinkResolver.looksLikeMapLink(query)) {
            closeSearchOverlay()
            resolveAndOpenSharedLocation(query)
            return@setOnEditorActionListener true
        }
        runOverlaySearch(query, showErrorToast = true)
        true
    }
}

internal fun MainActivity.confirmAndClearHistory() {
    ArabicDialogBuilder(this)
        .setTitle(R.string.clear_history_confirm_title)
        .setMessage(R.string.clear_history_confirm_msg)
        .setPositiveButton(R.string.clear_history_short) { _, _ ->
            app.savedPlaces.clearHistory()
            Toast.makeText(this, R.string.history_cleared, Toast.LENGTH_SHORT).show()
            refreshRecents()
            if (searchOverlay.visibility == View.VISIBLE) refreshOverlayRecents()
        }
        .setNegativeButton(R.string.cancel, null)
        .show()
}

internal fun MainActivity.refreshClipboardPastePill() {
    val clipText = runCatching {
        val cm = getSystemService(ClipboardManager::class.java)
        if (cm?.hasPrimaryClip() == true) {
            cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
        } else {
            null
        }
    }.getOrNull()
    val detected = ClipboardLocationDetector.detect(clipText, currentSearchBiasPoint())
    if (detected == null) {
        btnSearchPasteLocation.visibility = View.GONE
        btnSearchPasteLocation.setOnClickListener(null)
        return
    }
    val labelRes = when (detected.kind) {
        ClipboardLocationDetector.Kind.MAP_LINK -> R.string.search_paste_link
        ClipboardLocationDetector.Kind.COORDINATES -> R.string.search_paste_coords
        ClipboardLocationDetector.Kind.BLUE_PLATE -> R.string.search_paste_blue_plate
    }
    tvSearchPasteLocationLabel.setText(labelRes)
    ivSearchPasteLocationIcon.contentDescription = getString(labelRes)
    btnSearchPasteLocation.visibility = View.VISIBLE
    btnSearchPasteLocation.setOnClickListener {
        it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        btnSearchPasteLocation.visibility = View.GONE
        if (detected.kind == ClipboardLocationDetector.Kind.MAP_LINK && searchOverlayMode == MainActivity.SearchOverlayMode.NAVIGATE) {
            closeSearchOverlay()
            resolveAndOpenSharedLocation(detected.text)
            return@setOnClickListener
        }
        searchJob?.cancel()
        suppressNextSearchTextChange = true
        searchOverlayInput.setText(detected.text)
        searchOverlayInput.setSelection(detected.text.length)
        runOverlaySearch(detected.text, showErrorToast = true)
    }
}

internal fun MainActivity.openSearchOverlay(mode: MainActivity.SearchOverlayMode) {
    searchJob?.cancel()
    resolvePlaceJob?.cancel()
    federatedSearch.rotateSessionToken()
    searchRequestSeq++
    currentExactCoordPlace = null
    searchOverlayMode = mode
    tvSearchOverlayHint.visibility = when (mode) {
        MainActivity.SearchOverlayMode.PICK_HOME -> {
            tvSearchOverlayHint.text = getString(R.string.pick_home_hint)
            View.VISIBLE
        }
        MainActivity.SearchOverlayMode.PICK_WORK -> {
            tvSearchOverlayHint.text = getString(R.string.pick_work_hint)
            View.VISIBLE
        }
        MainActivity.SearchOverlayMode.NAVIGATE -> View.GONE
    }
    searchOverlayInput.setText("")
    searchOverlayResultsList.removeAllViews()
    searchOverlayResultsList.visibility = View.GONE
    refreshClipboardPastePill()
    refreshOverlayRecents()

    searchOverlay.alpha = 0f
    searchOverlay.translationY = dp(this, 18f).toFloat()
    searchOverlay.visibility = View.VISIBLE
    searchOverlay.animate()
        .alpha(1f)
        .translationY(0f)
        .setDuration(210L)
        .setInterpolator(android.view.animation.DecelerateInterpolator(1.8f))
        .withLayer()
        .start()

    searchOverlayInput.requestFocus()
    val imm = getSystemService(InputMethodManager::class.java)
    searchOverlayInput.postDelayed({
        imm?.showSoftInput(searchOverlayInput, InputMethodManager.SHOW_IMPLICIT)
    }, 60L)
}

internal fun MainActivity.closeSearchOverlay() {
    searchOverlayProgress.visibility = View.GONE
    hideOverlayLoadingSkeleton()
    searchJob?.cancel()
    resolvePlaceJob?.cancel()
    federatedSearch.clearSessionToken()
    searchRequestSeq++
    currentExactCoordPlace = null
    hideKeyboard()
    searchOverlay.animate()
        .alpha(0f)
        .translationY(dp(this, 16f).toFloat())
        .setDuration(150L)
        .setInterpolator(android.view.animation.DecelerateInterpolator(1.4f))
        .withLayer()
        .withEndAction {
            searchOverlay.visibility = View.GONE
            searchOverlay.translationY = 0f
            searchOverlayMode = MainActivity.SearchOverlayMode.NAVIGATE
        }
        .start()
}

internal fun MainActivity.refreshOverlayRecents() {
    searchOverlayRecentsList.removeAllViews()
    val overlayRecents = SavedPlacesStore.filterExcludingHomeAndWork(
        app.savedPlaces.getRecents(),
        app.savedPlaces.home,
        app.savedPlaces.work
    )
    val hasRecents = overlayRecents.isNotEmpty()
    searchOverlayRecentsHeader.visibility =
        if (activePlacesTab == MainActivity.PlacesTab.RECENT && hasRecents) View.VISIBLE else View.GONE
    searchOverlayQuickChipsRow.visibility =
        if (searchOverlayInput.text?.toString().isNullOrBlank()) View.VISIBLE else View.GONE
    btnClearAllRecents.text = getString(R.string.clear_history_short)
    searchOverlayRecentsList.visibility = View.VISIBLE
    populatePlacesPanel(
        container = searchOverlayRecentsList,
        inOverlay = true,
        onSelectPlace = { place ->
            closeSearchOverlay()
            handleOverlayPlaceSelected(place)
        },
        onQuickRoute = { place ->
            closeSearchOverlay()
            handleOverlayPlaceSelected(place)
        }
    )
}

internal fun MainActivity.currentSearchBiasPoint(): GeoPoint {
    val cam = map?.cameraPosition?.target
    return if (cam != null) GeoPoint(cam.latitude, cam.longitude)
    else app.navEngine.state.value.displayLocation
}

internal fun MainActivity.buildSearchContext(isTypeahead: Boolean = false): SearchContext {
    val cam = map?.cameraPosition?.target?.let { GeoPoint(it.latitude, it.longitude) }
    return SearchContext(
        userLocation = app.navEngine.state.value.displayLocation,
        mapCenter = cam,
        tomtomApiKey = app.prefs.tomtomApiKey,
        googlePlacesApiKey = app.prefs.googlePlacesApiKey,
        exactCoordTitle = getString(R.string.exact_coords_title),
        isOnline = isNetworkOnline,
        isArabicUi = Formatters.isArabic(this),
        countryCode = app.navEngine.currentCountryCode,
        isTypeahead = isTypeahead,
        searchProvider = app.prefs.searchProvider
    )
}

internal fun MainActivity.runOverlaySearch(query: String, showErrorToast: Boolean) {
    if (query.isBlank()) return
    val reqSeq = ++searchRequestSeq
    val ctx = buildSearchContext(isTypeahead = !showErrorToast)
    val exactPoint = SearchCoordinateHelper.parseCoordinates(query, ctx.biasPoint)
    if (exactPoint != null) {
        val exactPlace = SearchCoordinateHelper.buildExactCoordPlace(exactPoint, ctx.exactCoordTitle)
        currentExactCoordPlace = exactPlace
    } else {
        currentExactCoordPlace = null
    }

    searchOverlayProgress.visibility = if (ctx.isOnline) View.VISIBLE else View.GONE
    // Keep an already-rendered exact coordinate card visible while area reverse-geocoding runs
    // instead of wiping it with a loading skeleton.
    if (ctx.isOnline && exactPoint == null) showOverlayLoadingSkeleton()
    if (exactPoint != null && currentExactCoordPlace != null) {
        showOverlayResults(listOf(currentExactCoordPlace!!), showEmptyToast = false)
    }
    lifecycleScope.launch {
        val finalUpdate = federatedSearch.search(query, ctx) { partial ->
            if (reqSeq != searchRequestSeq) return@search
            if (partial.exactPlace != null) currentExactCoordPlace = partial.exactPlace
            if (partial.results.isNotEmpty()) {
                showOverlayResults(partial.results, showEmptyToast = false)
            }
        }
        if (reqSeq != searchRequestSeq) return@launch
        searchOverlayProgress.visibility = View.GONE
        hideOverlayLoadingSkeleton()
        if (finalUpdate.exactPlace != null) {
            currentExactCoordPlace = finalUpdate.exactPlace
        }
        maybeNotifyGooglePlacesError(ctx.googlePlacesApiKey, finalUpdate.googleError)
        if (!ctx.isOnline && finalUpdate.results.isEmpty() && showErrorToast) {
            Toast.makeText(this@runOverlaySearch, R.string.offline_requires_internet, Toast.LENGTH_LONG).show()
            return@launch
        }
        showOverlayResults(finalUpdate.results, showEmptyToast = showErrorToast)
    }
}

internal fun MainActivity.maybeNotifyGooglePlacesError(apiKey: String, error: GooglePlacesError?) {
    if (error == null) return
    val noticeKey = "${apiKey.hashCode()}:${error.status.name}"
    if (lastNotifiedGoogleErrorKey == noticeKey) return
    val msgRes = when (error.status) {
        GooglePlacesDiagnosticStatus.INVALID_KEY -> R.string.google_places_notice_401
        GooglePlacesDiagnosticStatus.FORBIDDEN_OR_DISABLED -> R.string.google_places_notice_403
        GooglePlacesDiagnosticStatus.QUOTA_EXCEEDED -> R.string.google_places_notice_429
        else -> return
    }
    lastNotifiedGoogleErrorKey = noticeKey
    Toast.makeText(this, msgRes, Toast.LENGTH_LONG).show()
}

internal fun MainActivity.resolveAndSelectOverlayPlace(place: PlaceResult, mode: MainActivity.SearchOverlayMode) {
    if (!place.needsCoordinatesLookup) {
        closeSearchOverlay()
        handleOverlayPlaceSelectedWithMode(place, mode)
        return
    }
    resolvePlaceJob?.cancel()
    searchOverlayProgress.visibility = View.VISIBLE
    val ctx = buildSearchContext(isTypeahead = false)
    resolvePlaceJob = lifecycleScope.launch {
        val resolved = federatedSearch.resolvePlaceDetails(place, ctx)
        searchOverlayProgress.visibility = View.GONE
        if (resolved != null) {
            closeSearchOverlay()
            handleOverlayPlaceSelectedWithMode(resolved, mode)
        } else {
            Toast.makeText(this@resolveAndSelectOverlayPlace, R.string.google_place_resolve_failed, Toast.LENGTH_SHORT).show()
        }
    }
}

internal fun MainActivity.showOverlayLoadingSkeleton() {
    hideOverlayLoadingSkeleton()
    val (skeleton, animator) = buildSearchSkeletonView(this, palette())
    searchSkeletonAnimator = animator
    searchOverlayRecentsHeader.visibility = View.GONE
    searchOverlayRecentsList.visibility = View.GONE
    searchOverlayResultsList.removeAllViews()
    searchOverlayResultsList.addView(skeleton)
    searchOverlayResultsList.visibility = View.VISIBLE
}

internal fun MainActivity.hideOverlayLoadingSkeleton() {
    searchSkeletonAnimator?.cancel()
    searchSkeletonAnimator = null
}

internal fun MainActivity.showOverlayResults(results: List<PlaceResult>, showEmptyToast: Boolean) {
    hideOverlayLoadingSkeleton()
    searchOverlayResultsList.removeAllViews()
    searchOverlayRecentsHeader.visibility = View.GONE
    searchOverlayRecentsList.visibility = View.GONE
    searchOverlayResultsList.visibility = View.VISIBLE

    val pal = palette()
    val deduped = SearchCoordinateHelper.deduplicatePlaces(results)
    if (deduped.isEmpty()) {
        searchOverlayResultsList.addView(
            buildSearchEmptyStateView(this, pal, getString(R.string.no_results))
        )
        return
    }
    val shown = deduped.take(8)
    shown.forEachIndexed { idx, place ->
        val rowCategory = place.category?.takeIf { cat ->
            cat.isNotBlank() &&
                !place.address.contains(cat, ignoreCase = true) &&
                !place.name.equals(cat, ignoreCase = true)
        }
        val selectedMode = searchOverlayMode
        val row = buildPlaceRow(
            place = place,
            isFav = app.savedPlaces.isFavorite(place),
            categoryLabel = rowCategory,
            onQuickRoute = {
                resolveAndSelectOverlayPlace(place, selectedMode)
            }
        )
        row.setOnClickListener {
            resolveAndSelectOverlayPlace(place, selectedMode)
        }
        row.setOnLongClickListener {
            if (place.needsCoordinatesLookup) {
                resolveAndSelectOverlayPlace(place, selectedMode)
            } else {
                closeSearchOverlay()
                showPlaceActionSheet(place)
            }
            true
        }
        searchOverlayResultsList.addView(row)
        if (idx < shown.lastIndex) {
            searchOverlayResultsList.addView(buildHairlineDivider(this, pal, startMarginDp = 60f))
        }
    }
}

internal fun MainActivity.handleOverlayPlaceSelected(place: PlaceResult) =
    handleOverlayPlaceSelectedWithMode(place, searchOverlayMode)

internal fun MainActivity.handleOverlayPlaceSelectedWithMode(place: PlaceResult, mode: MainActivity.SearchOverlayMode) {
    when (mode) {
        MainActivity.SearchOverlayMode.PICK_HOME -> {
            app.savedPlaces.home = place
            Toast.makeText(this, R.string.saved_as_home, Toast.LENGTH_SHORT).show()
        }
        MainActivity.SearchOverlayMode.PICK_WORK -> {
            app.savedPlaces.work = place
            Toast.makeText(this, R.string.saved_as_work, Toast.LENGTH_SHORT).show()
        }
        MainActivity.SearchOverlayMode.NAVIGATE -> {
            recentsDirty = true
            val isPinnedHit = SearchCoordinateHelper.isExactCoordPlace(place) ||
                QatarInwaniClient.isBluePlatePlace(place)
            if (isPinnedHit) {
                followUser = false
                updateRecenterPillVisibility()
                map?.getStyle { style -> MapRouteRenderer.animateDroppedPin(style, place.point) }
                centerOn(place.point, zoom = if (QatarInwaniClient.isBluePlatePlace(place)) 16.5 else 16.0)
            }
            app.navEngine.previewRouteTo(place)
        }
    }
}

internal fun MainActivity.runSearch(query: String, showErrorToast: Boolean) {
    if (query.isBlank()) return
    val reqSeq = ++searchRequestSeq
    val ctx = buildSearchContext()
    searchProgress.visibility = if (ctx.isOnline) View.VISIBLE else View.GONE
    lifecycleScope.launch {
        val finalUpdate = federatedSearch.search(query, ctx) { partial ->
            if (reqSeq != searchRequestSeq) return@search
            if (partial.results.isNotEmpty()) {
                showSearchResults(partial.results, showEmptyToast = false)
            }
        }
        if (reqSeq != searchRequestSeq) return@launch
        searchProgress.visibility = View.GONE
        maybeNotifyGooglePlacesError(ctx.googlePlacesApiKey, finalUpdate.googleError)
        if (!ctx.isOnline && finalUpdate.results.isEmpty() && showErrorToast) {
            Toast.makeText(this@runSearch, R.string.offline_requires_internet, Toast.LENGTH_LONG).show()
            return@launch
        }
        showSearchResults(finalUpdate.results, showEmptyToast = showErrorToast)
    }
}

internal fun MainActivity.runCategorySearch(category: String) {
    if (!isNetworkOnline) {
        Toast.makeText(this, R.string.offline_requires_internet, Toast.LENGTH_LONG).show()
        return
    }
    if (app.prefs.tomtomApiKey.isBlank()) {
        Toast.makeText(this, R.string.missing_api_key, Toast.LENGTH_LONG).show()
        return
    }
    searchProgress.visibility = View.VISIBLE
    lifecycleScope.launch {
        val res = app.navEngine.searchCategory(category)
        searchProgress.visibility = View.GONE
        res.onSuccess { results ->
            showSearchResults(results, showEmptyToast = true)
        }.onFailure {
            Toast.makeText(this@runCategorySearch, R.string.search_error, Toast.LENGTH_SHORT).show()
        }
    }
}

internal fun MainActivity.showSearchResults(results: List<PlaceResult>, showEmptyToast: Boolean) {
    searchResultsList.removeAllViews()
    val deduped = SearchCoordinateHelper.deduplicatePlaces(results)
    if (deduped.isEmpty()) {
        searchResultsCard.visibility = View.GONE
        if (showEmptyToast) Toast.makeText(this, R.string.no_results, Toast.LENGTH_SHORT).show()
        return
    }
    val pal = palette()
    searchResultsCard.visibility = View.VISIBLE
    val shown = deduped.take(6)
    shown.forEachIndexed { idx, place ->
        val rowCategory = place.category?.takeIf { cat ->
            cat.isNotBlank() &&
                !place.address.contains(cat, ignoreCase = true) &&
                !place.name.equals(cat, ignoreCase = true)
        }
        val row = buildPlaceRow(
            place = place,
            isFav = app.savedPlaces.isFavorite(place),
            categoryLabel = rowCategory
        )
        row.setOnClickListener {
            hideKeyboard()
            if (place.needsCoordinatesLookup) {
                resolvePlaceJob?.cancel()
                searchProgress.visibility = View.VISIBLE
                val ctx = buildSearchContext(isTypeahead = false)
                resolvePlaceJob = lifecycleScope.launch {
                    val resolved = federatedSearch.resolvePlaceDetails(place, ctx)
                    searchProgress.visibility = View.GONE
                    if (resolved != null) {
                        searchResultsCard.visibility = View.GONE
                        recentsDirty = true
                        app.navEngine.previewRouteTo(resolved)
                    } else {
                        Toast.makeText(this@showSearchResults, R.string.google_place_resolve_failed, Toast.LENGTH_SHORT).show()
                    }
                }
                return@setOnClickListener
            }
            searchResultsCard.visibility = View.GONE
            recentsDirty = true
            val isPinnedHit = SearchCoordinateHelper.isExactCoordPlace(place) ||
                QatarInwaniClient.isBluePlatePlace(place)
            if (isPinnedHit) {
                followUser = false
                updateRecenterPillVisibility()
                map?.getStyle { style -> MapRouteRenderer.animateDroppedPin(style, place.point) }
                centerOn(place.point, zoom = if (QatarInwaniClient.isBluePlatePlace(place)) 16.5 else 16.0)
            }
            app.navEngine.previewRouteTo(place)
        }
        row.setOnLongClickListener {
            hideKeyboard()
            showPlaceActionSheet(place)
            true
        }
        searchResultsList.addView(row)
        if (idx < shown.lastIndex) {
            searchResultsList.addView(buildHairlineDivider(this, pal, startMarginDp = 60f))
        }
    }
}

internal fun MainActivity.refreshRecents() {
    recentsContainer.removeAllViews()
    populatePlacesPanel(
        container = recentsContainer,
        inOverlay = false,
        onSelectPlace = { place ->
            exploreSheetBehavior?.state = BottomSheetBehavior.STATE_COLLAPSED
            followUser = false
            updateRecenterPillVisibility()
            centerOn(place.point, zoom = 15.5)
            map?.getStyle { style -> MapRouteRenderer.animateDroppedPin(style, place.point) }
            showPlaceActionSheet(place)
        },
        onQuickRoute = { place ->
            app.navEngine.previewRouteTo(place)
        }
    )
}
