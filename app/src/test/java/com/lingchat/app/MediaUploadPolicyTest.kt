package com.lingchat.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaUploadProxyEndpointTest {
    @Test
    fun everyClientUploadTargetsTheAuthenticatedAppApi() {
        assertEquals(
            "https://xiaxiaoji-api-difc.onrender.com/v1/media/upload",
            MediaUploadPolicy.serverUploadUrl("https://xiaxiaoji-api-difc.onrender.com/")
        )
        assertEquals(
            "https://example.test/v1/media/upload",
            MediaUploadPolicy.serverUploadUrl("https://example.test")
        )
        assertEquals("application/octet-stream", MediaUploadPolicy.STREAM_CONTENT_TYPE)
    }

    @Test
    fun transientServerAndStorageFailuresRemainRetryable() {
        listOf(403, 408, 425, 429, 500, 502, 503, 504).forEach {
            assertTrue("expected retry for HTTP " + it, MediaUploadPolicy.shouldRetryHttpStatus(it))
        }
        assertFalse(MediaUploadPolicy.shouldRetryHttpStatus(400))
        assertFalse(MediaUploadPolicy.shouldRetryHttpStatus(401))
    }
}
