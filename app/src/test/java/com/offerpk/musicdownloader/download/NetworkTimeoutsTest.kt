package com.offerpk.musicdownloader.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkTimeoutsTest {

    @Test
    fun metadataOptionsAreBoundedAndExact() {
        assertEquals(
            listOf(
                "--socket-timeout" to "20",
                "--extractor-retries" to "1",
                "--retry-sleep" to "extractor:exp=1:10",
                "--retry-sleep" to "http:exp=1:10",
            ),
            NetworkTimeouts.options(NetworkTimeouts.Kind.METADATA),
        )
    }

    @Test
    fun downloadOptionsBoundStallAndRetries() {
        assertEquals(
            listOf(
                "--socket-timeout" to "30",
                "--extractor-retries" to "2",
                "--retries" to "3",
                "--fragment-retries" to "5",
                "--retry-sleep" to "extractor:exp=1:10",
                "--retry-sleep" to "http:exp=1:20",
                "--retry-sleep" to "fragment:exp=1:20",
            ),
            NetworkTimeouts.options(NetworkTimeouts.Kind.DOWNLOAD),
        )
    }

    @Test
    fun everyKindHasASocketTimeout() {
        // The v3.07 bug was no socket timeout anywhere: a
        // stalled connection hung search/download/podcast.
        for (kind in NetworkTimeouts.Kind.entries) {
            val options = NetworkTimeouts.options(kind)
            val socket = options.firstOrNull {
                it.first == "--socket-timeout"
            }
            assertTrue(socket != null)
            assertTrue(socket!!.second.toInt() in 5..60)
        }
    }

    @Test
    fun hardCapsSitAboveSocketBudgetButStayFinite() {
        val metadataWorstMs =
            NetworkTimeouts.socketTimeoutSec(
                NetworkTimeouts.Kind.METADATA,
            ) * 1000L * (1 + NetworkTimeouts.extractorRetries(
                NetworkTimeouts.Kind.METADATA,
            ))
        for (cap in listOf(
            NetworkTimeouts.SEARCH_ATTEMPT_CAP_MS,
            NetworkTimeouts.STATS_BATCH_CAP_MS,
            NetworkTimeouts.RESOLVE_CAP_MS,
            NetworkTimeouts.INFO_CAP_MS,
            NetworkTimeouts.PLAYLIST_CAP_MS,
        )) {
            assertTrue(cap > metadataWorstMs)
            assertTrue(cap <= 180_000L)
        }
    }

    @Test
    fun timeoutMarkerMapsToFriendlyWording() {
        // Preview/podcast/search friendly errors key on the
        // word "timeout" in the raw message.
        assertTrue("timeout" in NetworkTimeouts.TIMEOUT_MARKER)
    }

    @Test
    fun retriesNeverUnbounded() {
        for (kind in NetworkTimeouts.Kind.entries) {
            assertTrue(NetworkTimeouts.extractorRetries(kind) in 0..3)
            assertTrue(NetworkTimeouts.downloadRetries(kind) in 0..5)
            assertTrue(NetworkTimeouts.fragmentRetries(kind) in 0..10)
        }
    }
}
