package com.sahl.maps.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class UpdaterTest {

    @Test
    fun parseVersionSegmentsHandlesPrefixAndSuffix() {
        assertEquals(listOf(2, 3), Updater.parseVersionSegments("v2.03"))
        assertEquals(listOf(2, 3), Updater.parseVersionSegments("V2.03"))
        assertEquals(listOf(2, 1), Updater.parseVersionSegments(" 2.01 "))
        assertEquals(listOf(2, 3, 1), Updater.parseVersionSegments("v2.03.1-beta1"))
        assertEquals(listOf(10, 0), Updater.parseVersionSegments("v10.0+build42"))
        assertNull(Updater.parseVersionSegments("latest"))
        assertNull(Updater.parseVersionSegments("v2..03"))
        assertNull(Updater.parseVersionSegments(""))
    }

    @Test
    fun isNewerVersionComparesNumerically() {
        assertTrue(Updater.isNewerVersion("v2.03", "2.01"))
        assertTrue(Updater.isNewerVersion("2.03", "2.01"))
        assertTrue(Updater.isNewerVersion("v2.10", "2.03"))
        assertTrue(Updater.isNewerVersion("v2.03.1", "2.03"))
        assertTrue(Updater.isNewerVersion("v10.0", "2.99"))
        assertTrue(Updater.isNewerVersion("v3.0", "2.99"))
        assertTrue(Updater.isNewerVersion("v2.10", "2.9"))

        assertFalse(Updater.isNewerVersion("v2.03", "2.03"))
        assertFalse(Updater.isNewerVersion("v2.03", "2.3"))
        assertFalse(Updater.isNewerVersion("v2.01", "2.03"))
        assertFalse(Updater.isNewerVersion("v2.00", "2.01"))
        assertFalse(Updater.isNewerVersion("v2.03.0", "2.03"))
        assertFalse(Updater.isNewerVersion("not-a-version", "2.01"))
    }

    @Test
    fun parseTagFromReleaseUrlHandlesAbsoluteRelativeAndQuery() {
        assertEquals(
            "v2.03",
            Updater.parseTagFromReleaseUrl("https://github.com/AliSherif1309/SahlMaps/releases/tag/v2.03")
        )
        assertEquals(
            "v2.04",
            Updater.parseTagFromReleaseUrl("/AliSherif1309/SahlMaps/releases/tag/v2.04?utm=app#top")
        )
        assertEquals(
            "v2.05",
            Updater.parseTagFromReleaseUrl("https://github.com/AliSherif1309/SahlMaps/releases/tag/v2.05/")
        )
        assertNull(Updater.parseTagFromReleaseUrl("https://github.com/AliSherif1309/SahlMaps/releases"))
        assertNull(Updater.parseTagFromReleaseUrl("https://github.com/AliSherif1309/SahlMaps/releases/tag/"))
    }

    @Test
    fun buildDirectApkUrlMatchesReleaseConvention() {
        assertEquals(
            "https://github.com/AliSherif1309/SahlMaps/releases/download/v2.03/SahlMaps-v2.03.apk",
            Updater.buildDirectApkUrl("v2.03")
        )
    }

    @Test
    fun checkForUpdateParsesApiReleaseAndPrefersNonDebugApk() {
        val json = """
            {
              "tag_name": "v2.03",
              "body": "Fix navigation camera\nMore details",
              "assets": [
                {"name": "SahlMaps-v2.03-debug.apk", "browser_download_url": "https://example.com/debug.apk"},
                {"name": "SahlMaps-v2.03.apk", "browser_download_url": "https://example.com/SahlMaps-v2.03.apk"}
              ]
            }
        """.trimIndent()

        var webCalled = false
        val result = Updater.checkForUpdate(
            currentVersion = "2.01",
            apiRequest = { Updater.HttpResponse(code = 200, body = json) },
            webLatestRequest = {
                webCalled = true
                Updater.HttpResponse(code = 500)
            }
        )

        assertFalse(webCalled)
        assertTrue(result is Updater.CheckResult.UpdateAvailable)
        val release = (result as Updater.CheckResult.UpdateAvailable).release
        assertEquals("v2.03", release.name)
        assertEquals("https://github.com/AliSherif1309/SahlMaps/releases/download/v2.03/SahlMaps-v2.03.apk", release.apkUrl)
        assertEquals("Fix navigation camera", release.notes)
    }

    @Test
    fun checkForUpdateReturnsUpToDateWhenApiMatchesOrIsOlder() {
        val json = """{"tag_name": "v2.03", "assets": []}"""
        val result = Updater.checkForUpdate(
            currentVersion = "2.03",
            apiRequest = { Updater.HttpResponse(code = 200, body = json) },
            webLatestRequest = { Updater.HttpResponse(code = 500) }
        )
        assertEquals(Updater.CheckResult.UpToDate("2.03"), result)
    }

    @Test
    fun checkForUpdateFallsBackToRedirectOnHttp403() {
        val result = Updater.checkForUpdate(
            currentVersion = "2.01",
            apiRequest = { Updater.HttpResponse(code = 403, body = """{"message":"API rate limit exceeded"}""") },
            webLatestRequest = {
                Updater.HttpResponse(
                    code = 302,
                    location = "https://github.com/AliSherif1309/SahlMaps/releases/tag/v2.03"
                )
            }
        )

        assertTrue(result is Updater.CheckResult.UpdateAvailable)
        val release = (result as Updater.CheckResult.UpdateAvailable).release
        assertEquals("v2.03", release.name)
        assertEquals(
            "https://github.com/AliSherif1309/SahlMaps/releases/download/v2.03/SahlMaps-v2.03.apk",
            release.apkUrl
        )
        assertEquals(Updater.versionToCode("v2.03"), release.code)
    }

    @Test
    fun checkForUpdateFallsBackToRedirectOnHttp429AndReportsUpToDate() {
        val result = Updater.checkForUpdate(
            currentVersion = "2.03",
            apiRequest = { Updater.HttpResponse(code = 429) },
            webLatestRequest = {
                Updater.HttpResponse(
                    code = 302,
                    location = "https://github.com/AliSherif1309/SahlMaps/releases/tag/v2.03"
                )
            }
        )
        assertEquals(Updater.CheckResult.UpToDate("2.03"), result)
    }

    @Test
    fun checkForUpdateFallsBackToFinalUrlWhenRedirectsFollowed() {
        val result = Updater.checkForUpdate(
            currentVersion = "2.01",
            apiRequest = { throw SocketTimeoutException("Read timed out") },
            webLatestRequest = {
                Updater.HttpResponse(
                    code = 200,
                    finalUrl = "https://github.com/AliSherif1309/SahlMaps/releases/tag/v2.03"
                )
            }
        )
        assertTrue(result is Updater.CheckResult.UpdateAvailable)
        assertEquals("v2.03", (result as Updater.CheckResult.UpdateAvailable).release.name)
    }

    @Test
    fun checkForUpdateNeverReturnsUpToDateWhenBothApiAndFallbackFail() {
        val rateLimitFailure = Updater.checkForUpdate(
            currentVersion = "2.01",
            apiRequest = { Updater.HttpResponse(code = 403) },
            webLatestRequest = { Updater.HttpResponse(code = 503) }
        )
        assertTrue(rateLimitFailure is Updater.CheckResult.Failed)
        rateLimitFailure as Updater.CheckResult.Failed
        assertEquals("HTTP 403", rateLimitFailure.reason)
        assertEquals(403, rateLimitFailure.statusCode)

        val dnsFailure = Updater.checkForUpdate(
            currentVersion = "2.01",
            apiRequest = { throw UnknownHostException("api.github.com") },
            webLatestRequest = { throw UnknownHostException("github.com") }
        )
        assertTrue(dnsFailure is Updater.CheckResult.Failed)
        assertEquals("No connection", (dnsFailure as Updater.CheckResult.Failed).reason)

        val parseFailure = Updater.checkForUpdate(
            currentVersion = "2.01",
            apiRequest = { Updater.HttpResponse(code = 200, body = "{not-json") },
            webLatestRequest = { Updater.HttpResponse(code = 500) }
        )
        assertTrue(parseFailure is Updater.CheckResult.Failed)
    }
}
