package com.lingchat.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import okhttp3.Protocol

class AppUpdatePolicyTest {
    @Test
    fun updaterPinsHttp1ForCrossNetworkCompatibility() {
        assertEquals(listOf(Protocol.HTTP_1_1), AppUpdatePolicy.updaterHttpProtocols())
    }

    @Test
    fun onlyHigherVersionCodesAreUpdates() {
        assertTrue(AppUpdatePolicy.isNewer(21L, 22L))
        assertFalse(AppUpdatePolicy.isNewer(22L, 22L))
        assertFalse(AppUpdatePolicy.isNewer(23L, 22L))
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
