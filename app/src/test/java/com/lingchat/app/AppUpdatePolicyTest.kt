package com.lingchat.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import okhttp3.Protocol

class AppUpdatePolicyTest {
    @Test
    fun installConfirmationDelegatesBackgroundLaunchPermissionOnAndroid15AndNewer() {
        assertFalse(AppUpdatePolicy.shouldDelegateInstallConfirmationBackgroundStart(34))
        assertTrue(AppUpdatePolicy.shouldDelegateInstallConfirmationBackgroundStart(35))
        assertTrue(AppUpdatePolicy.shouldDelegateInstallConfirmationBackgroundStart(36))
        assertTrue(AppUpdatePolicy.shouldDelegateInstallConfirmationBackgroundStart(37))
    }

    @Test
    fun updaterPinsHttp1ForCrossNetworkCompatibility() {
        assertEquals(listOf(Protocol.HTTP_1_1), AppUpdatePolicy.updaterHttpProtocols())
    }

    @Test
    fun updateManifestUsesIndependentCdnAndGithubRoutes() {
        val urls = AppUpdatePolicy.manifestSourceUrls(12345L)
        assertEquals(5, urls.size)
        assertTrue(urls[0].startsWith("https://xiaxiaoji-api-difc.onrender.com/v1/app/update-manifest"))
        assertTrue(urls[1].startsWith("https://cdn.jsdelivr.net/"))
        assertTrue(urls[2].startsWith("https://fastly.jsdelivr.net/"))
        assertTrue(urls[3].startsWith("https://raw.githubusercontent.com/"))
        assertTrue(urls[4].startsWith("https://github.com/"))
        assertTrue(urls.all { it.endsWith("cacheBust=12345") })
    }

    @Test
    fun resolveDeclaredTotalUsesManifestSizeWhenLengthHeaderIsMissing() {
        assertEquals(171L, AppUpdatePolicy.resolveDeclaredTotal(0L, -1L, null, 171L))
        assertEquals(171L, AppUpdatePolicy.resolveDeclaredTotal(100L, -1L, null, 171L))
        assertEquals(171L, AppUpdatePolicy.resolveDeclaredTotal(100L, 71L, null, 999L))
        assertEquals(171L, AppUpdatePolicy.resolveDeclaredTotal(100L, -1L, 171L, 999L))
    }

    @Test
    fun progressLabelShowsReceivedBytesEvenWhenTotalIsUnknown() {
        assertEquals(
            "已接收 1.0 MB（文件总大小未知）",
            AppUpdatePolicy.downloadProgressLabel(1048576L, 0L)
        )
        assertEquals(
            "下载中：50%（1.0 / 2.0 MB）",
            AppUpdatePolicy.downloadProgressLabel(1048576L, 2097152L)
        )
    }

    @Test
    fun onlyHigherVersionCodesAreUpdates() {
        assertTrue(AppUpdatePolicy.isNewer(21L, 22L))
        assertFalse(AppUpdatePolicy.isNewer(22L, 22L))
        assertFalse(AppUpdatePolicy.isNewer(23L, 22L))
    }

    @Test
    fun nextReleaseIsComparedAgainstTheNewlyInstalledVersion() {
        val previousInstall = InstalledAppVersion("0.9.42", 61L)
        val refreshedInstall = InstalledAppVersion("0.9.43", 62L)

        assertTrue(AppUpdatePolicy.isNewer(previousInstall.versionCode, 62L))
        assertFalse(AppUpdatePolicy.isNewer(refreshedInstall.versionCode, 62L))
        assertTrue(AppUpdatePolicy.isNewer(refreshedInstall.versionCode, 63L))
    }

    @Test
    fun minimumSupportedVersionControlsMandatoryUpdate() {
        assertTrue(AppUpdatePolicy.requiresMandatoryUpdate(20L, 21L))
        assertFalse(AppUpdatePolicy.requiresMandatoryUpdate(21L, 21L))
        assertFalse(AppUpdatePolicy.requiresMandatoryUpdate(22L, 21L))
        assertFalse(AppUpdatePolicy.requiresMandatoryUpdate(20L, 0L))
    }

    @Test
    fun sha256FingerprintNormalizationIsStable() {
        val compact = "a".repeat(64)
        val colonSeparated = compact.chunked(2).joinToString(":")
        assertEquals(compact, AppUpdatePolicy.normalizeSha256(colonSeparated))
        assertTrue(AppUpdatePolicy.isValidSha256(compact))
        assertFalse(AppUpdatePolicy.isValidSha256("not-a-fingerprint"))
    }
    @Test
    fun partialDownloadIsAppendedOnlyWhenServerHonorsRangeRequest() {
        assertTrue(AppUpdatePolicy.shouldAppendPartial(1024L, 206))
        assertFalse(AppUpdatePolicy.shouldAppendPartial(0L, 206))
        assertFalse(AppUpdatePolicy.shouldAppendPartial(1024L, 200))
    }

    @Test
    fun invalidContentRangeNeverAppendsToExistingPartialFile() {
        assertTrue(AppUpdatePolicy.isValidRangeStart(200, 1024L, null))
        assertTrue(AppUpdatePolicy.isValidRangeStart(206, 1024L, 1024L))
        assertFalse(AppUpdatePolicy.isValidRangeStart(206, 1024L, 0L))
        assertFalse(AppUpdatePolicy.isValidRangeStart(206, 1024L, null))
    }

}


class MediaUploadPolicyTest {
    @Test
    fun retriesTransientStorageFailuresWithFreshUrls() {
        listOf(403, 408, 425, 429, 500, 502, 503, 504).forEach { status ->
            assertTrue("HTTP $status should retry", MediaUploadPolicy.shouldRetryHttpStatus(status))
        }
    }

    @Test
    fun doesNotRetryPermanentClientErrors() {
        listOf(400, 401, 404, 413, 415).forEach { status ->
            assertFalse("HTTP $status should not retry", MediaUploadPolicy.shouldRetryHttpStatus(status))
        }
    }
}
