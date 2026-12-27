package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.LibraryAutoSortPlanner
import com.offerpk.musicdownloader.data.RestoreUndoJournalCodec
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.download.PrivateHostGuard
import com.offerpk.musicdownloader.download.YoutubeClients
import com.offerpk.musicdownloader.download.YtdlpUpdatePolicy
import com.offerpk.musicdownloader.playback.RadioBrowser
import com.offerpk.musicdownloader.podcast.PodcastUrduPolicy
import com.offerpk.musicdownloader.search.SearchResultsPolicy
import com.offerpk.musicdownloader.ui.parseMmSs
import com.offerpk.musicdownloader.ui.skipTimeInvalid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AsalGapsV404Test {
    private fun song(
        id: Long,
        title: String,
        category: String = "SONGS",
        album: String? = null,
        genre: String? = null,
    ) = Song(
        id = id,
        videoId = "video$id",
        title = title,
        uploader = "Uploader",
        durationSec = 180,
        filePath = "/music/$id.mp3",
        thumbnailPath = null,
        category = category,
        album = album,
        genre = genre,
        dateAdded = id,
    )

    @Test fun cookiesNeverRideNoCheckCertificates() {
        val last = YoutubeClients.DOWNLOAD_ORDERED.lastIndex
        // v4.07: never relaxed, cookies or not.
        assertFalse(
            YoutubeClients.attemptOptions(
                last, "SSL: CERTIFICATE_VERIFY_FAILED",
                hasCookies = false,
            ).noCheckCertificates,
        )
        assertFalse(
            YoutubeClients.attemptOptions(
                last, "SSL: CERTIFICATE_VERIFY_FAILED",
                hasCookies = true,
            ).noCheckCertificates,
        )
        assertFalse(YoutubeClients.isCertificateError("ssl song tls mix"))
    }

    @Test fun ytdlpAutoUpdateObeysWifiOnly() {
        assertFalse(
            YtdlpUpdatePolicy.autoUpdateDue(
                nowMs = 10_000L, lastSuccessMs = 0L,
                lastFailureMs = 0L, failureCount = 0,
                wifiOnlyEnabled = true, metered = true,
            ),
        )
        assertTrue(
            YtdlpUpdatePolicy.autoUpdateDue(
                nowMs = 10_000L, lastSuccessMs = 0L,
                lastFailureMs = 0L, failureCount = 0,
                wifiOnlyEnabled = true, metered = false,
            ),
        )
    }

    @Test fun privateIpv6AllSpellings() {
        listOf(
            "0:0:0:0:0:0:0:1", "::127.0.0.1", "::7f00:1",
            "64:ff9b::a9fe:a9fe", "64:ff9b::169.254.169.254",
            "fe80::1", "fd00::1", "::ffff:192.168.1.1",
        ).forEach {
            assertTrue(it, PrivateHostGuard.isPrivateOrLocalHost(it))
        }
        assertFalse(
            PrivateHostGuard.isPrivateOrLocalHost("2606:4700::1"),
        )
    }

    @Test fun radioPrivateStreamAndFaviconRejected() {
        val stations = RadioBrowser.parse(
            """
            [
              {"stationuuid":"1","name":"LAN",
               "url":"https://192.168.1.5/live"},
              {"stationuuid":"2","name":"Public",
               "url":"https://example.com/live",
               "favicon":"https://127.0.0.1/icon.png"}
            ]
            """.trimIndent(),
        )
        assertEquals(listOf("Public"), stations.map { it.name })
        assertNull(stations.single().favicon)
    }

    @Test fun autoSortUnknownAndCorruptSkip() {
        val preview = LibraryAutoSortPlanner.preview(
            listOf(
                song(1, "Tum Hi Ho", "NAAT"),
                song(2, "Bollywood Song", "NAAT"),
                song(3, "Naat Sharif", "PODCAST"),
                song(4, "Naat Sharif", ""),
            ),
        )
        assertEquals(1, preview.moveCount)
        assertEquals(2L, preview.moves.single().song.id)
        assertEquals(
            ContentCategory.SONGS, preview.moves.single().to,
        )
    }

    @Test fun podcastAlreadyUrduVerdictRatio() {
        assertFalse(
            PodcastUrduPolicy.urduTranslationUsable(
                listOf("This is English", "More English here"),
            ),
        )
        assertFalse(
            PodcastUrduPolicy.urduTranslationUsable(
                listOf("یہ this is a long English sentence"),
            ),
        )
        assertTrue(
            PodcastUrduPolicy.urduTranslationUsable(
                listOf("یہ اردو پوڈکاسٹ ہے", "ہم بات کریں گے"),
            ),
        )
    }

    @Test fun journalCorruptCategorySkipsNotSongs() {
        val raw = """
            {"v":1,"restoredAt":1,
             "songs":[{"before":{"songId":7,"category":"PODCAST"},
                       "after":{"songId":7,"category":"NAAT"}}],
             "bookmarks":[{"id":3,"songId":7,"positionMs":1000,
                           "category":"PODCAST"}],
             "libraries":[{"id":9,"name":"Keep"}]}
        """.trimIndent()
        val decoded = RestoreUndoJournalCodec.decode(raw)!!
        assertTrue(decoded.songs.isEmpty())
        assertTrue(decoded.bookmarksAdded.isEmpty())
    }

    @Test fun skipTimeUrduDigitsAndInvalid() {
        assertEquals(90_000L, parseMmSs("۱:۳۰"))
        assertEquals(90_000L, parseMmSs("١:٣٠"))
        assertNull(parseMmSs("1:75"))
        assertTrue(skipTimeInvalid("abc"))
        assertFalse(skipTimeInvalid(""))
        assertFalse(skipTimeInvalid("1:30"))
    }

    @Test fun offlineSearchUrduAlbumGenre() {
        val songs = listOf(
            song(
                1, "محبت ۲۰۲۴", album = "خاص البم",
                genre = "غزل",
            ),
            song(2, "Other"),
        )
        assertEquals(
            listOf(1L),
            SearchResultsPolicy.offlineDownloadedMatches(
                songs, "محبت 2024",
            ).map { it.id },
        )
        assertEquals(
            listOf(1L),
            SearchResultsPolicy.offlineDownloadedMatches(
                songs, "خاص غزل",
            ).map { it.id },
        )
    }
}
