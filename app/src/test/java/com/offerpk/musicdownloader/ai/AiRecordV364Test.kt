package com.offerpk.musicdownloader.ai

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiRecordV364Test {

    private fun entry(
        id: String,
        status: AiSongStatus = AiSongStatus.DOWNLOADED,
    ) = AiSongEntry(
        videoId = id,
        title = "Title $id",
        artist = "Artist A",
        category = ContentCategory.SONGS,
        day = "2026-12-26",
        status = status,
        sourceQuery = "punjabi song latest",
    )

    private fun song(
        id: String,
        plays: Int = 0,
        favourite: Boolean = false,
        trashed: Boolean = false,
    ) = Song(
        id = id.hashCode().toLong(),
        videoId = id,
        title = "Title $id",
        uploader = "Artist A",
        durationSec = 240,
        filePath = "/tmp/$id.mp3",
        thumbnailPath = null,
        isFavourite = favourite,
        category = "SONGS",
        playCount = plays,
        trashedAt = if (trashed) 1L else null,
    )

    @Test
    fun `record totals count liked kept plays removed deleted`() {
        val rows = AiRecordPolicy.rows(
            entries = listOf(
                entry("liked1"),
                entry("removed1", AiSongStatus.REMOVED),
                entry("deleted1"),
                entry("gone1"),
            ),
            songs = listOf(
                song("liked1", plays = 7, favourite = true),
                song("removed1", plays = 1),
                song("deleted1", trashed = true),
            ),
            events = listOf(
                AiRecordEvent("liked1", fullPlays = 5, skips = 1, kept = true),
                AiRecordEvent("removed1", skips = 3),
            ),
        )
        val totals = AiRecordPolicy.totals(rows)
        assertEquals(4, totals.total)
        assertEquals(1, totals.liked)
        assertEquals(1, totals.kept)
        assertEquals(8, totals.plays)
        assertEquals(5, totals.fullPlays)
        assertEquals(4, totals.skips)
        assertEquals(1, totals.removed)
        assertEquals(2, totals.deleted)
    }

    @Test
    fun `source query survives json round trip`() {
        val restored = AiSongEntry.fromJson(entry("abc").toJson())
        assertEquals("punjabi song latest", restored?.sourceQuery)
        assertEquals("Artist A", restored?.artist)
    }

    @Test
    fun `full and kept raise style skips lower it`() {
        val loved = AiRecordPolicy.signalWeight(
            AiRecordEvent("a", fullPlays = 4, kept = true),
        )
        val skipped = AiRecordPolicy.signalWeight(
            AiRecordEvent("b", skips = 4),
        )
        assertTrue(loved > 0)
        assertTrue(skipped < 0)
        assertEquals(0.0, AiRecordPolicy.signalWeight(null), 0.0)
    }

    @Test
    fun `record signals change artist profile weight`() {
        val songs = listOf(song("s1", plays = 1))
        val plain = AiSongsPolicy.profiles(songs, emptyList())
            .first { it.category == ContentCategory.SONGS }
        val loved = AiSongsPolicy.profiles(
            songs,
            emptyList(),
            listOf(AiRecordEvent("s1", fullPlays = 5, kept = true)),
        ).first { it.category == ContentCategory.SONGS }
        val skipped = AiSongsPolicy.profiles(
            songs,
            emptyList(),
            listOf(AiRecordEvent("s1", skips = 5)),
        ).first { it.category == ContentCategory.SONGS }
        assertTrue(
            loved.artists.first().second > plain.artists.first().second,
        )
        assertTrue(
            skipped.artists.isEmpty() ||
                skipped.artists.first().second <
                plain.artists.first().second,
        )
    }

    @Test
    fun `gemini summary is counts only no titles or ids`() {
        val summary = AiRecordPolicy.summaryForGemini(
            AiRecordTotals(total = 10, liked = 4, deleted = 2),
        )
        assertTrue(summary.contains("liked 4"))
        assertTrue(summary.contains("deleted 2"))
        assertFalse(summary.contains("Title"))
        assertFalse(summary.contains("http"))
    }

    @Test
    fun `github index parses metadata only and stays in category`() {
        val entries = AiIndexPolicy.parse(
            """{"entries":[
              {"name":"295","artist":"Sidhu Moose Wala",
               "source":"295 song","category":"SONGS",
               "score":95,"date":"2026-12-26"},
              {"name":"Allah Hoo","artist":"Nusrat",
               "source":"Allah Hoo qawwali","category":"QAWWALI",
               "score":92,"date":"2026-12-26"}
            ]}""",
        )
        assertEquals(2, entries.size)
        val songs = AiIndexPolicy.visible(
            entries, ContentCategory.SONGS, emptySet(),
        )
        assertEquals(listOf("295"), songs.map { it.name })
        assertEquals(95, songs.first().score)
    }

    @Test
    fun `deleted index entry never returns`() {
        val entries = AiIndexPolicy.parse(
            """{"entries":[{"name":"295","artist":"Sidhu",
              "source":"295 song","category":"SONGS",
              "score":95,"date":"2026-12-26"}]}""",
        )
        val visible = AiIndexPolicy.visible(
            entries,
            ContentCategory.SONGS,
            setOf(entries.first().key),
        )
        assertTrue(visible.isEmpty())
    }
}
