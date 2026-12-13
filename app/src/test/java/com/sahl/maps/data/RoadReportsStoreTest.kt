package com.sahl.maps.data

import android.app.Application
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class RoadReportsStoreTest {

    private lateinit var store: RoadReportsStore

    @Before
    fun setUp() {
        val ctx: Context = RuntimeEnvironment.getApplication()
        ctx.getSharedPreferences("sahl_maps_reports", Context.MODE_PRIVATE).edit().clear().apply()
        store = RoadReportsStore(ctx)
    }

    @Test
    fun addReport_deduplicatesNearbySameKindAndIncrementsConfirmations() {
        val now = 1_000_000L
        val first = store.addReport(HazardKind.POLICE, GeoPoint(25.2854, 51.5310), "Corniche", now)
        val second = store.addReport(HazardKind.POLICE, GeoPoint(25.2858, 51.5312), "Corniche", now + 10_000L)

        assertEquals(first.id, second.id)
        assertEquals(2, second.confirmations)
        assertEquals(1, store.getActiveReports(now + 20_000L).size)
    }

    @Test
    fun getActiveReports_prunesExpiredReports() {
        val now = 1_000_000L
        store.addReport(HazardKind.HAZARD, GeoPoint(25.2854, 51.5310), nowMs = now)
        val ttl = RoadReportsStore.defaultTtlMs(HazardKind.HAZARD)

        assertEquals(1, store.getActiveReports(now + ttl - 1_000L).size)
        assertTrue(store.getActiveReports(now + ttl + 1_000L).isEmpty())
    }

    @Test
    fun confirmAndDismissReport_updatesStoreCorrectly() {
        val now = 1_000_000L
        val rep = store.addReport(HazardKind.ACCIDENT, GeoPoint(25.2854, 51.5310), nowMs = now)
        val confirmed = store.confirmReport(rep.id, now + 5_000L)
        assertEquals(2, confirmed.first().confirmations)
        assertTrue(confirmed.first().expiresAtMillis > rep.expiresAtMillis)

        val remaining = store.dismissReport(rep.id)
        assertTrue(remaining.isEmpty())
    }
}
