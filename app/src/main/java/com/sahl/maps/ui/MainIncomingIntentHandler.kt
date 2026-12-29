package com.sahl.maps.ui

import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.sahl.maps.R
import com.sahl.maps.data.LinkResolution
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.SearchCoordinateHelper
import com.sahl.maps.data.SearchLinkResolver
import com.sahl.maps.nav.GeoMath
import com.sahl.maps.ui.sheets.showPlaceActionSheet
import kotlinx.coroutines.launch
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds

internal fun MainActivity.handleJumpIntent(intent: Intent?) {
    if (intent?.getBooleanExtra(MainActivity.EXTRA_TEST_CAMERA_VISIBILITY, false) == true) {
        intent.removeExtra(MainActivity.EXTRA_TEST_CAMERA_VISIBILITY)
        app.prefs.showSpeedCameras = true
        val allCams = app.cameraStore.getAllCameras()
        map?.getStyle { style ->
            MapRouteRenderer.updateCameras(style, allCams)
            MapRouteRenderer.setOverlayVisibility(
                style = style,
                showIncidents = app.prefs.showTrafficIncidents,
                showCameras = true
            )
            MapRouteRenderer.ensureCameraLayerOnTop(style)
        }
        val refPt = app.navEngine.state.value.displayLocation
        val nearest = allCams.minByOrNull { GeoMath.distanceMeters(refPt, it.point) }
        if (nearest != null) {
            val pos = CameraPosition.Builder()
                .target(LatLng(nearest.lat, nearest.lon))
                .zoom(15.2)
                .tilt(0.0)
                .bearing(0.0)
                .build()
            map?.easeCamera(CameraUpdateFactory.newCameraPosition(pos), 650)
        }
        return
    }
    val arr = intent?.getDoubleArrayExtra(MainActivity.EXTRA_JUMP_BOUNDS) ?: return
    if (arr.size != 4) return
    val bounds = runCatching {
        LatLngBounds.Builder()
            .include(LatLng(arr[0], arr[2]))
            .include(LatLng(arr[1], arr[3]))
            .build()
    }.getOrNull() ?: return
    intent.removeExtra(MainActivity.EXTRA_JUMP_BOUNDS)
    jumpToBounds(bounds)
}

internal fun MainActivity.handleIncomingIntent(intent: Intent?) {
    if (intent == null) return
    val action = intent.action
    val data: Uri? = intent.data
    if (action == Intent.ACTION_VIEW && data != null) {
        if (data.scheme.equals("geo", ignoreCase = true)) {
            closeSearchOverlayIfOpen()
            app.navEngine.navigateToGeoUri(data, autoStart = false)
            return
        }
        val urlText = data.toString()
        if (data.scheme.equals("waze", ignoreCase = true) || SearchLinkResolver.looksLikeMapLink(urlText)) {
            closeSearchOverlayIfOpen()
            resolveAndOpenSharedLocation(urlText)
            return
        }
    }
    if (action == Intent.ACTION_SEND && intent.type?.startsWith("text/") == true) {
        val extraText = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
        val extraSubject = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.trim().orEmpty()
        val sharedText = when {
            extraText.isNotEmpty() && extraSubject.isNotEmpty() && !extraText.contains(extraSubject, ignoreCase = true) ->
                "$extraSubject\n$extraText"
            extraText.isNotEmpty() -> extraText
            extraSubject.isNotEmpty() -> extraSubject
            else -> return
        }
        intent.removeExtra(Intent.EXTRA_TEXT)
        intent.removeExtra(Intent.EXTRA_SUBJECT)
        closeSearchOverlayIfOpen()
        resolveAndOpenSharedLocation(sharedText)
    }
}

private fun MainActivity.closeSearchOverlayIfOpen() {
    if (searchOverlay.visibility == View.VISIBLE) {
        closeSearchOverlay()
    }
}

internal fun MainActivity.openOrRouteSharedPlace(place: PlaceResult) {
    if (isNetworkOnline) {
        followUser = false
        updateRecenterPillVisibility()
        map?.getStyle { style -> MapRouteRenderer.animateDroppedPin(style, place.point) }
        app.navEngine.previewRouteTo(place, autoStart = false)
    } else {
        openResolvedPlaceCard(place)
    }
}

internal fun MainActivity.resolveAndOpenSharedLocation(rawText: String) {
    val ctx = buildSearchContext()
    val offlinePoint = SearchCoordinateHelper.parseCoordinates(rawText, ctx.biasPoint)
    if (offlinePoint != null) {
        val pinned = SearchCoordinateHelper.buildExactCoordPlace(offlinePoint, ctx.exactCoordTitle)
        openOrRouteSharedPlace(pinned)
        return
    }
    if (SearchLinkResolver.looksLikeMapLink(rawText) || rawText.trim().length >= 2) {
        Toast.makeText(this, R.string.shared_link_resolving, Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val resolved = SearchLinkResolver.resolve(rawText, ctx.biasPoint)
            when (resolved) {
                is LinkResolution.ExactCoordinate -> {
                    val exact = SearchCoordinateHelper.buildExactCoordPlace(
                        point = resolved.point,
                        title = resolved.label ?: ctx.exactCoordTitle
                    )
                    openOrRouteSharedPlace(exact)
                }
                is LinkResolution.FallbackQuery -> {
                    val update = federatedSearch.search(resolved.query, ctx)
                    val top = update.results.firstOrNull()
                    if (top != null && SearchLinkResolver.shouldAutoRouteFallback(resolved.query, top, ctx.biasPoint)) {
                        openOrRouteSharedPlace(top)
                    } else if (update.results.isNotEmpty() || resolved.query.isNotBlank()) {
                        openSearchOverlay(MainActivity.SearchOverlayMode.NAVIGATE)
                        searchOverlayInput.setText(resolved.query)
                        searchOverlayInput.setSelection(resolved.query.length)
                        runOverlaySearch(resolved.query, showErrorToast = false)
                    } else {
                        Toast.makeText(this@resolveAndOpenSharedLocation, R.string.shared_link_unresolved, Toast.LENGTH_SHORT).show()
                    }
                }
                null -> {
                    val q = rawText.trim()
                    val update = federatedSearch.search(q, ctx)
                    val top = update.results.firstOrNull()
                    if (top != null && SearchLinkResolver.shouldAutoRouteFallback(q, top, ctx.biasPoint)) {
                        openOrRouteSharedPlace(top)
                    } else if (q.isNotBlank()) {
                        openSearchOverlay(MainActivity.SearchOverlayMode.NAVIGATE)
                        searchOverlayInput.setText(q)
                        searchOverlayInput.setSelection(q.length)
                        runOverlaySearch(q, showErrorToast = false)
                    } else {
                        Toast.makeText(this@resolveAndOpenSharedLocation, R.string.shared_link_unresolved, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }
}

internal fun MainActivity.openResolvedPlaceCard(place: PlaceResult) {
    followUser = false
    updateRecenterPillVisibility()
    map?.getStyle { style -> MapRouteRenderer.animateDroppedPin(style, place.point) }
    centerOn(place.point, zoom = 16.0)
    showPlaceActionSheet(place)
}
