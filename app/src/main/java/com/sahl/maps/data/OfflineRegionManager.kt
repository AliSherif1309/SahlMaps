package com.sahl.maps.data

import android.content.Context
import org.json.JSONObject
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.offline.OfflineRegion
import org.maplibre.android.offline.OfflineRegionError
import org.maplibre.android.offline.OfflineRegionStatus
import org.maplibre.android.offline.OfflineTilePyramidRegionDefinition

/**
 * Manages offline vector map region caching via MapLibre Native's OfflineManager
 * so Sahl Maps continues rendering streets & landmarks cleanly in weak-signal areas.
 */
object OfflineRegionManager {

    data class RegionInfo(
        val id: Long,
        val name: String,
        val region: OfflineRegion
    )

    fun listRegions(context: Context, onResult: (List<RegionInfo>) -> Unit) {
        OfflineManager.getInstance(context).listOfflineRegions(object : OfflineManager.ListOfflineRegionsCallback {
            override fun onList(offlineRegions: Array<OfflineRegion>?) {
                val list = offlineRegions?.map { reg ->
                    val name = runCatching {
                        JSONObject(String(reg.metadata, Charsets.UTF_8)).optString("name", "Region #${reg.id}")
                    }.getOrDefault("Region #${reg.id}")
                    RegionInfo(reg.id, name, reg)
                }.orEmpty()
                onResult(list)
            }

            override fun onError(error: String) {
                onResult(emptyList())
            }
        })
    }

    /**
     * Downloads a ~22 km x 22 km offline vector tile box centered on [center] (zoom 9..14).
     */
    fun downloadAround(
        context: Context,
        name: String,
        center: GeoPoint,
        styleUrlOrJson: String,
        onProgress: (percent: Int) -> Unit,
        onComplete: (Boolean, String) -> Unit
    ) {
        val delta = 0.12 // ~13 km each direction (~26 km box)
        val bounds = LatLngBounds.Builder()
            .include(LatLng(center.lat + delta, center.lon + delta))
            .include(LatLng(center.lat - delta, center.lon - delta))
            .build()

        val density = context.resources.displayMetrics.density
        val definition = OfflineTilePyramidRegionDefinition(
            styleUrlOrJson,
            bounds,
            9.0,
            14.0,
            density
        )
        val metadata = JSONObject().put("name", name).toString().toByteArray(Charsets.UTF_8)

        OfflineManager.getInstance(context).createOfflineRegion(
            definition,
            metadata,
            object : OfflineManager.CreateOfflineRegionCallback {
                override fun onCreate(offlineRegion: OfflineRegion) {
                    offlineRegion.setDownloadState(OfflineRegion.STATE_ACTIVE)
                    offlineRegion.setObserver(object : OfflineRegion.OfflineRegionObserver {
                        override fun onStatusChanged(status: OfflineRegionStatus) {
                            val pct = if (status.requiredResourceCount > 0) {
                                ((100.0 * status.completedResourceCount) / status.requiredResourceCount)
                                    .toInt().coerceIn(0, 100)
                            } else 0
                            onProgress(pct)
                            if (status.isComplete) {
                                offlineRegion.setDownloadState(OfflineRegion.STATE_INACTIVE)
                                onComplete(true, name)
                            }
                        }

                        override fun onError(error: OfflineRegionError) {
                            offlineRegion.setDownloadState(OfflineRegion.STATE_INACTIVE)
                            onComplete(false, error.message)
                        }

                        override fun mapboxTileCountLimitExceeded(limit: Long) {
                            offlineRegion.setDownloadState(OfflineRegion.STATE_INACTIVE)
                            onComplete(false, "Tile limit exceeded ($limit)")
                        }
                    })
                }

                override fun onError(error: String) {
                    onComplete(false, error)
                }
            }
        )
    }

    fun deleteRegion(region: OfflineRegion, onDone: () -> Unit) {
        region.delete(object : OfflineRegion.OfflineRegionDeleteCallback {
            override fun onDelete() = onDone()
            override fun onError(error: String) = onDone()
        })
    }
}
