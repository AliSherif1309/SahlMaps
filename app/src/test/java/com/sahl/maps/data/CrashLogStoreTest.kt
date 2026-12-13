package com.sahl.maps.data

import android.app.Application
import android.os.Build
import com.sahl.maps.BuildConfig
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class CrashLogStoreTest {

    private val ctx get() = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        CrashLogStore.clear(ctx)
    }

    @After
    fun tearDown() {
        CrashLogStore.clear(ctx)
    }

    @Test
    fun recordCrash_writesFileWithMetadataAndFullCauseChain() {
        val root = IllegalArgumentException("bad route coordinate")
        val mid = IllegalStateException("route overlay init failed", root)
        val top = RuntimeException("start nav crashed", mid)

        val written = CrashLogStore.recordCrash(ctx, Thread.currentThread(), top, nowMs = 1_700_000_000_000L)
        val file = CrashLogStore.crashFile(ctx)

        assertTrue(file.isFile)
        assertEquals(CrashLogStore.CRASH_FILE_NAME, file.name)
        assertEquals(written, file.readText(Charsets.UTF_8))

        assertTrue(written.contains("2023-11-14T22:13:20Z"))
        assertTrue(written.contains(BuildConfig.VERSION_NAME))
        assertTrue(written.contains("versionCode=${BuildConfig.VERSION_CODE}"))
        assertTrue(written.contains("Android API: ${Build.VERSION.SDK_INT}"))
        assertTrue(written.contains(Thread.currentThread().name))
        assertTrue(written.contains("java.lang.RuntimeException: start nav crashed"))
        assertTrue(written.contains("Caused by: java.lang.IllegalStateException: route overlay init failed"))
        assertTrue(written.contains("Caused by: java.lang.IllegalArgumentException: bad route coordinate"))

        assertTrue(CrashLogStore.hasPendingCrash(ctx))
        assertEquals(written, CrashLogStore.readPendingCrash(ctx))
        assertEquals(written, CrashLogStore.readLastCrash(ctx))
    }

    @Test
    fun markSeen_clearsPendingFlagWhileKeepingReportReadable() {
        CrashLogStore.recordCrash(ctx, Thread.currentThread(), RuntimeException("boom"))
        assertTrue(CrashLogStore.hasPendingCrash(ctx))

        CrashLogStore.markSeen(ctx)

        assertFalse(CrashLogStore.hasPendingCrash(ctx))
        assertNull(CrashLogStore.readPendingCrash(ctx))
        val persisted = CrashLogStore.readLastCrash(ctx)
        assertNotNull(persisted)
        assertTrue(persisted!!.contains("java.lang.RuntimeException: boom"))
        assertTrue(CrashLogStore.crashFile(ctx).isFile)
    }

    @Test
    fun clear_removesBothPendingFlagAndCrashFile() {
        CrashLogStore.recordCrash(ctx, Thread.currentThread(), RuntimeException("boom"))
        assertTrue(CrashLogStore.hasPendingCrash(ctx))
        assertTrue(CrashLogStore.crashFile(ctx).exists())

        CrashLogStore.clear(ctx)

        assertFalse(CrashLogStore.hasPendingCrash(ctx))
        assertNull(CrashLogStore.readPendingCrash(ctx))
        assertNull(CrashLogStore.readLastCrash(ctx))
        assertFalse(CrashLogStore.crashFile(ctx).exists())
    }

    @Test
    fun install_writesSynchronouslyBeforeChainingToPreviousHandler() {
        val original = Thread.getDefaultUncaughtExceptionHandler()
        var chainedThread: Thread? = null
        var chainedError: Throwable? = null
        var persistedBeforeDelegate = false
        var delegateCalls = 0

        val mockPrevious = Thread.UncaughtExceptionHandler { t, e ->
            delegateCalls++
            chainedThread = t
            chainedError = e
            persistedBeforeDelegate = CrashLogStore.crashFile(ctx).isFile &&
                CrashLogStore.hasPendingCrash(ctx) &&
                (CrashLogStore.readLastCrash(ctx)?.contains("chained failure") == true)
        }

        try {
            Thread.setDefaultUncaughtExceptionHandler(mockPrevious)
            CrashLogStore.install(ctx)
            val installed = Thread.getDefaultUncaughtExceptionHandler()
            // Calling install a second time must be idempotent
            CrashLogStore.install(ctx)
            assertSame(installed, Thread.getDefaultUncaughtExceptionHandler())

            val err = IllegalStateException("chained failure")
            installed!!.uncaughtException(Thread.currentThread(), err)

            assertEquals(1, delegateCalls)
            assertTrue(persistedBeforeDelegate)
            assertSame(Thread.currentThread(), chainedThread)
            assertSame(err, chainedError)
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(original)
        }
    }

    @Test
    fun formatReport_handlesCyclicCausesSafely() {
        val a = RuntimeException("cycle-a")
        val b = IllegalStateException("cycle-b", a)
        a.initCause(b)

        val report = CrashLogStore.formatReport(
            threadName = "main",
            throwable = a,
            versionName = "1.99",
            versionCode = 99,
            sdkInt = 35,
            androidRelease = "15",
            manufacturer = "HONOR",
            model = "Magic7",
            nowMs = 1_700_000_000_000L
        )

        assertTrue(report.contains("1.99 (versionCode=99)"))
        assertTrue(report.contains("Android API: 35 (Android 15)"))
        assertTrue(report.contains("HONOR Magic7"))
        assertTrue(report.contains("cycle-a"))
        assertTrue(report.contains("cycle-b"))
        assertTrue(report.contains("CIRCULAR REFERENCE"))
    }
}
