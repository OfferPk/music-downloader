package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.GeminiKeyShape
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.download.extractYouTubePlaylistId
import com.offerpk.musicdownloader.download.extractYouTubeUrl
import com.offerpk.musicdownloader.download.hostMatches
import com.offerpk.musicdownloader.playback.RadioBrowser
import com.offerpk.musicdownloader.playback.buildLazyQueue
import com.offerpk.musicdownloader.playback.defaultQueueCategory
import com.offerpk.musicdownloader.playback.sectionSongs
import com.offerpk.musicdownloader.podcast.CaptionAttempt
import com.offerpk.musicdownloader.podcast.PodcastUrduPolicy
import com.offerpk.musicdownloader.ui.LibrarySearchText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AsalGapsV398Test {

    private fun song(id: Long, category: String) = Song(
        id = id, videoId = "v$id", title = "T$id",
        uploader = "A", durationSec = 180,
        filePath = "/tmp/$id.mp3", thumbnailPath = null,
        category = category,
    )

    @Test fun lookalikeHostsNeverCountAsYouTube() {
        assertNull(
            extractYouTubeUrl(
                "https://notyoutube.com/watch?v=abcdefghijk",
            ),
        )
        assertNull(
            extractYouTubeUrl(
                "https://evil.com/youtube.com/watch?v=abcdefghijk",
            ),
        )
        assertEquals(
            "https://www.youtube.com/watch?v=abcdefghijk",
            extractYouTubeUrl(
                "https://music.youtube.com/watch?v=abcdefghijk",
            ),
        )
        assertTrue(hostMatches("youtu.be/abc", "youtu.be"))
        assertFalse(hostMatches("notyoutu.be/abc", "youtu.be"))
        assertNull(
            extractYouTubePlaylistId(
                "https://notyoutube.com/playlist?list=PL123",
            ),
        )
    }

    @Test fun corruptCategoryNeverFormsSectionQueue() {
        val songs = listOf(
            song(1, "PODCAST"), song(2, ""), song(3, "SONGS"),
            song(4, "NAAT"),
        )
        assertTrue(sectionSongs(songs, "PODCAST").isEmpty())
        assertEquals(
            listOf(3L),
            sectionSongs(songs, "SONGS").map { it.id },
        )
        // Corrupt preferred falls back to Songs, never PODCAST.
        assertEquals("SONGS", defaultQueueCategory(songs, 1L))
        val queue = buildLazyQueue(songs, startSong = songs[0])
        assertEquals(listOf(3L), queue.map { it.id })
    }

    @Test fun keyShapeRejectsHugeAndSpacedPaste() {
        assertTrue(GeminiKeyShape.isPlausible("AIzaSyExampleKey123"))
        assertFalse(GeminiKeyShape.isPlausible("x".repeat(7000)))
        assertFalse(GeminiKeyShape.isPlausible("key with spaces"))
        assertFalse(GeminiKeyShape.isPlausible("  "))
    }

    @Test fun captionFileChoiceFollowsAttemptLanguage() {
        val urdu = CaptionAttempt("ur,ur-PK", true, true)
        val names = listOf(
            "captions.en.vtt", "captions.ur-PK.vtt",
            "captions.ur.vtt",
        )
        assertEquals(
            "captions.ur.vtt",
            PodcastUrduPolicy.chooseCaptionFileName(names, urdu),
        )
        assertNull(
            PodcastUrduPolicy.chooseCaptionFileName(
                listOf("captions.fr.vtt"), urdu,
            ),
        )
    }

    @Test fun radioParseCapsFieldsAndIdentityStable() {
        val long = "x".repeat(5000)
        val json = """[{"stationuuid":"$long","name":"$long",
            "country":"$long","tags":"$long","language":"$long",
            "url_resolved":"https://example.com/s.mp3",
            "bitrate":99999,"codec":"$long","votes":99999999}]"""
        val parsed = RadioBrowser.tryParse(json)!!.stations
        assertEquals(1, parsed.size)
        val st = parsed[0]
        assertTrue(st.uuid.length <= 64)
        assertTrue(st.name.length <= 120)
        assertTrue(st.tags.length <= 200)
        assertEquals(1000, st.bitrate)
        assertEquals(10_000_000, st.votes)
        val roundTrip = RadioBrowser.decodeStations(
            RadioBrowser.encodeStations(parsed),
        )
        assertEquals(st.uuid, roundTrip[0].uuid)
        assertEquals(st.name, roundTrip[0].name)
    }

    @Test fun urduDigitsParseAsNumbers() {
        assertEquals(7, LibrarySearchText.parseLocalizedInt("۷"))
        assertEquals(23, LibrarySearchText.parseLocalizedInt("۲۳"))
        assertEquals(30, LibrarySearchText.parseLocalizedInt("٣٠"))
        assertNull(LibrarySearchText.parseLocalizedInt("abc"))
    }
}
