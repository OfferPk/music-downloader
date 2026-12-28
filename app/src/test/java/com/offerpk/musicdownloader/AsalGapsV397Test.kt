package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiIndexPolicy
import com.offerpk.musicdownloader.ai.AiRecordEvent
import com.offerpk.musicdownloader.ai.AiRecordStore
import com.offerpk.musicdownloader.ai.AiSongsPolicy
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.RestoreUndoJournalCodec
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.diagnostics.SecretScrub
import com.offerpk.musicdownloader.download.BatchLinkIntake
import com.offerpk.musicdownloader.playback.AutoDjMode
import com.offerpk.musicdownloader.playback.AutoDjPolicy
import com.offerpk.musicdownloader.playback.AutoDjSource
import com.offerpk.musicdownloader.playback.AutoDjTrack
import com.offerpk.musicdownloader.playback.RadioBrowser
import com.offerpk.musicdownloader.playback.WakeModePolicy
import com.offerpk.musicdownloader.podcast.PodcastCaptions
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AsalGapsV397Test {

    @Test fun urduTitleWordsReachProfile() {
        val song = Song(
            id = 1, videoId = "v1",
            title = "محبت بھرا نغمہ دلنشین",
            uploader = "گلوکار", durationSec = 180,
            filePath = "/tmp/1.mp3", thumbnailPath = null,
            isFavourite = true,
            category = "SONGS",
        )
        val profile = AiSongsPolicy.profiles(
            listOf(song), emptyList(),
        ).first { it.category == ContentCategory.SONGS }
        assertTrue(
            profile.titleWords.any { it.first == "محبت" },
        )
    }

    @Test fun aiRecordDedupeFutureAndMerge() {
        val a = AiRecordEvent(
            videoId = "x", fullPlays = 2, skips = 1,
            updatedAtMs = 10L, category = ContentCategory.NAAT,
        )
        val b = a.copy(fullPlays = 3, kept = true, updatedAtMs = 20L)
        val other = a.copy(category = ContentCategory.SONGS)
        val deduped = AiRecordStore.dedupeEvents(listOf(a, b, other))
        assertEquals(2, deduped.size)
        val naat = deduped.first {
            it.category == ContentCategory.NAAT
        }
        assertEquals(5, naat.fullPlays)
        assertTrue(naat.kept)
        val future = AiRecordEvent.fromJson(
            JSONObject().put("videoId", "y")
                .put("updatedAtMs", Long.MAX_VALUE),
        )!!
        assertTrue(
            future.updatedAtMs <= System.currentTimeMillis(),
        )
    }

    @Test fun radioDecodeCaps() {
        val stations = (1..50).joinToString(",", "[", "]") {
            """{"name":"S$it","url":"https://x.example/$it"}"""
        }
        assertTrue(
            RadioBrowser.decodeStations(stations).size <= 50,
        )
        val cache = (1..30).joinToString(",", "[", "]") {
            """{"key":"k$it","savedAt":$it,"stations":""" +
                """[{"name":"S","url":"https://x.example/a"}]}"""
        }
        val entries = RadioBrowser.decodeCache(cache)
        assertEquals(
            RadioBrowser.MAX_CACHE_ENTRIES, entries.size,
        )
    }

    @Test fun captionCaps() {
        val cue = "00:00:01.000 --> 00:00:02.000\nhello world\n\n"
        val cues = PodcastCaptions.parseCues(cue.repeat(30_000))
        assertEquals(PodcastCaptions.MAX_CUES, cues.size)
    }

    @Test fun aiIndexDeletedKeyCaps() {
        val keys = (1..25_000).joinToString(",", "[", "]") {
            "\"key$it\""
        }
        val parsed = AiIndexPolicy.parseDeletedKeys(
            """{"keys":$keys}""",
        )
        // v4.24: cap 100,000, newest kept; 25,000 all stay.
        assertEquals(25_000, parsed.size)
        val long = AiIndexPolicy.parseDeletedKeys(
            """{"keys":["${"k".repeat(400)}"]}""",
        )
        assertEquals(400, long.single().length)
        // Over-long key drops whole, never truncates.
        val tooLong = AiIndexPolicy.parseDeletedKeys(
            """{"keys":["${"k".repeat(2_000)}"]}""",
        )
        assertEquals(0, tooLong.size)
    }

    @Test fun batchPasteTruncatedExactAndBounded() {
        val text = (1..250).joinToString("\n") {
            "https://youtu.be/video$it"
        }
        val result = BatchLinkIntake.parse(text)
        assertEquals(BatchLinkIntake.MAX_LINKS, result.items.size)
        assertEquals(50, result.truncatedCount)
    }

    @Test fun journalDecodeDedupes() {
        val songState = """{"songId":7}"""
        val raw = """{"v":1,"songs":[""" +
            """{"before":$songState,"after":$songState},""" +
            """{"before":$songState,"after":$songState}],""" +
            """"libraries":[{"id":3,"name":"${"n".repeat(200)}"},""" +
            """{"id":3,"name":"dup"}],""" +
            """"links":[{"libraryId":3,"songId":7},""" +
            """{"libraryId":3,"songId":7}]}"""
        val journal = RestoreUndoJournalCodec.decode(raw)!!
        assertEquals(1, journal.songs.size)
        assertEquals(1, journal.librariesCreated.size)
        assertEquals(120, journal.librariesCreated[0].second.length)
        assertEquals(1, journal.linksAdded.size)
    }

    @Test fun secretScrubBareShapes() {
        val cases = listOf(
            "token=abc123secretvalue",
            "auth: abc123secretvalue",
            "https://x.example/a?sig=abc123secretvalue&v=1",
            "--api-key abc123secretvalue",
            "--token=abc123secretvalue",
            "key=abc123secretvalue",
        )
        cases.forEach { raw ->
            assertFalse(raw, SecretScrub.scrub(raw)
                .contains("abc123secretvalue"))
        }
    }

    @Test fun autoDjSeedCategoryWinsOverDominant() {
        val pool = listOf(
            AutoDjTrack(1, ContentCategory.SONGS),
            AutoDjTrack(2, ContentCategory.SONGS),
            AutoDjTrack(3, ContentCategory.NAAT),
        )
        val plan = AutoDjPolicy.plan(
            pool, AutoDjSource.FAVOURITES,
            AutoDjMode.MATCH_CURRENT, seedId = 3L,
        )
        assertEquals(ContentCategory.NAAT, plan.category)
        assertTrue(
            plan.tracks.all {
                it.category == ContentCategory.NAAT
            },
        )
    }

    @Test fun wakeModeNetworkOnlyForStreams() {
        assertTrue(
            WakeModePolicy.isNetworkStream("https://x.example/a"),
        )
        assertTrue(
            WakeModePolicy.isNetworkStream("HTTP://x.example/a"),
        )
        assertFalse(
            WakeModePolicy.isNetworkStream("file:///tmp/a.mp3"),
        )
        assertFalse(WakeModePolicy.isNetworkStream(null))
        assertFalse(WakeModePolicy.isNetworkStream(""))
    }
}
