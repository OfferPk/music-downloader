package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiGeminiIdeasPolicy
import com.offerpk.musicdownloader.ai.AiIndexEntry
import com.offerpk.musicdownloader.ai.AiIndexPolicy
import com.offerpk.musicdownloader.ai.AiRecordEvent
import com.offerpk.musicdownloader.ai.AiRecordRow
import com.offerpk.musicdownloader.ai.AiSongEntry
import com.offerpk.musicdownloader.ai.AiSongsPolicy
import com.offerpk.musicdownloader.ai.PodcastAiPolicy
import com.offerpk.musicdownloader.ai.PodcastHistoryItem
import com.offerpk.musicdownloader.ai.PodcastProfile
import com.offerpk.musicdownloader.data.BackupBookmark
import com.offerpk.musicdownloader.data.BackupData
import com.offerpk.musicdownloader.data.BackupExportSnapshot
import com.offerpk.musicdownloader.data.BackupLyrics
import com.offerpk.musicdownloader.data.BackupSong
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.ContentCategoryClassifier
import com.offerpk.musicdownloader.data.Default100Policy
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.download.CookieStore
import com.offerpk.musicdownloader.playback.RadioBrowser
import com.offerpk.musicdownloader.playback.RadioStation
import com.offerpk.musicdownloader.podcast.PodcastCaptions
import com.offerpk.musicdownloader.ui.LibrarySearchText
import com.offerpk.musicdownloader.ui.ResponsiveLayout
import com.offerpk.musicdownloader.ui.naturalSortKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v4.23 asal gaps. */
class AsalGapsV423Test {

    @Test fun mutedSourceCanonicalSpellings() {
        assertEquals(
            AiGeminiIdeasPolicy.sourceKey("Atif Aslam"),
            AiGeminiIdeasPolicy.sourceKey("Atif Aslam - Topic"),
        )
        assertEquals(
            AiGeminiIdeasPolicy.sourceKey("Atif Aslam"),
            AiGeminiIdeasPolicy.sourceKey("Atif Aslam VEVO"),
        )
        val muted = setOf("SONGS|atif aslam topic")
        assertTrue(
            AiGeminiIdeasPolicy.isMutedSource(
                "Atif Aslam feat. X", ContentCategory.SONGS, muted,
            ),
        )
        assertFalse(
            AiGeminiIdeasPolicy.isMutedSource(
                "Khalid", ContentCategory.SONGS,
                setOf("SONGS|ali"),
            ),
        )
    }

    @Test fun mutedDeletesAcrossSpellingsTrigger() {
        fun row(id: String, artist: String) = AiRecordRow(
            entry = AiSongEntry(
                id, "T$id", artist, ContentCategory.SONGS, "d",
            ),
            song = null, plays = 0, fullPlays = 0, skips = 0,
            liked = false, kept = false, removed = false,
            deleted = true,
        )
        val newly = AiGeminiIdeasPolicy.newlyMuted(
            listOf(
                row("1", "Singer"), row("2", "Singer - Topic"),
                row("3", "Singer VEVO"),
            ),
            emptyList(),
        )
        assertEquals(1, newly.size)
        assertEquals("singer", newly.single().sourceKey)
    }

    @Test fun aiIndexVariantNeverReturns() {
        val deleted = AiIndexEntry(
            "Dil", "Singer", "Dil Singer",
            ContentCategory.SONGS, 90, "2026-01-01",
        )
        val keys = setOf(deleted.key)
        listOf(
            "Dil (Slowed Reverb)", "Dil Piano Version",
            "Dil Live",
        ).forEach { name ->
            val variant = deleted.copy(
                name = name, artist = "Singer - Topic",
            )
            assertTrue(
                name, AiIndexPolicy.isDeleted(variant, keys),
            )
        }
        val otherCategory = deleted.copy(
            category = ContentCategory.NAAT,
        )
        assertFalse(AiIndexPolicy.isDeleted(otherCategory, keys))
    }

    @Test fun classifierArabicSpellingFolds() {
        assertEquals(
            ContentCategory.QAWWALI,
            ContentCategoryClassifier.classifyForAi("قوالي محفل"),
        )
        assertEquals(
            ContentCategory.SONGS,
            ContentCategoryClassifier.classifyForAi("موسيقي"),
        )
        assertEquals(
            ContentCategory.NAAT,
            ContentCategoryClassifier.classifyForAi("نعت شريف"),
        )
    }

    @Test fun geminiPodcastUrduGate() {
        assertNull(
            PodcastAiPolicy.parseGeminiPlan(
                """{"query":"قوالی podcast","reason":"x"}""",
            ),
        )
        assertTrue(
            PodcastAiPolicy.parseGeminiPlan(
                """{"query":"business podcast urdu","reason":"x"}""",
            ) != null,
        )
    }

    @Test fun skippedPodcastVariantAndEpisodeNumber() {
        val skipped = listOf("Business Talk" to "Chan")
        assertTrue(
            PodcastAiPolicy.isSkippedEpisode(
                "Business Talk Podcast", "Chan Podcast", skipped,
            ),
        )
        assertFalse(
            PodcastAiPolicy.isSkippedEpisode(
                "Business Talk Episode 6", "Chan",
                listOf("Business Talk Episode 5" to "Chan"),
            ),
        )
    }

    @Test fun offlineFallbackRejectsLiveAndLong() {
        val profile = PodcastProfile(
            emptyList(), emptyList(), 60, 0, 0, 0,
        )
        fun item(id: String, title: String, ms: Long) =
            PodcastHistoryItem(id, title, "Chan", ms, 0L, false)
        val pick = PodcastAiPolicy.offlineFallback(
            listOf(
                item("live", "24/7 Live Stream Podcast", 3_600_000L),
                item("long", "Business Podcast", 7L * 3_600_000L),
                item("ok", "Business Podcast Episode", 3_600_000L),
            ),
            profile, emptySet(),
        )
        assertEquals("ok", pick?.id)
    }

    @Test fun backupDuplicateMergeFieldTruth() {
        val winner = BackupSong(
            videoId = "v1", title = "Dil", uploader = "S",
            isFavourite = false, category = "SONGS",
            album = "A", genre = "G", playCount = 2,
            lyrics = BackupLyrics(null, "plain words"),
            djBpm = 90f, djAnalyzedAt = 9000L,
            skipStartMs = 1000L, skipUpdatedAt = 9000L,
            bookmarks = (1..150).map {
                BackupBookmark(positionMs = it * 1000L, title = "W$it")
            },
        )
        val loser = BackupSong(
            videoId = "v1", title = "Dil", uploader = "S",
            isFavourite = true, category = "SONGS",
            customArtworkFileName = "song-1-2-a.jpg",
            lyrics = BackupLyrics("[00:01]synced", null),
            djEnergy = 0.5f, djConfidence = 0.9f,
            djAnalyzedAt = 4000L,
            skipEndMs = 5000L, skipUpdatedAt = 4000L,
            bookmarks = (1..150).map {
                BackupBookmark(
                    positionMs = 200_000L + it * 1000L,
                    title = "L$it",
                )
            },
        )
        val out = BackupExportSnapshot.sanitize(
            BackupData(1, 1L, listOf(winner, loser), emptyList()),
        ).songs.single()
        assertEquals("song-1-2-a.jpg", out.customArtworkFileName)
        assertEquals("[00:01]synced", out.lyrics?.syncedLrc)
        assertEquals("plain words", out.lyrics?.plainLyrics)
        assertEquals(0.5f, out.djEnergy)
        assertEquals(0.9f, out.djConfidence)
        // Skip pair from winner only, never Franken-joined.
        assertEquals(1000L, out.skipStartMs)
        assertNull(out.skipEndMs)
        assertEquals(200, out.bookmarks.size)
    }

    @Test fun unKeptSongTeachesNoPositiveTaste() {
        val now = 1_800_000_000_000L
        val song = Song(
            id = 1L, videoId = "v1", title = "Sad Dil Mohabbat",
            uploader = "Singer", durationSec = 240L,
            filePath = "/x", thumbnailPath = null,
            isFavourite = true, playCount = 10,
            lastPlayedAt = now, genre = "Sad",
            category = "SONGS",
        )
        val profile = AiSongsPolicy.profiles(
            songs = listOf(song), entries = emptyList(),
            records = listOf(
                AiRecordEvent(
                    videoId = "v1", kept = true,
                    keptChoice = false,
                    category = ContentCategory.SONGS,
                ),
            ),
            nowMs = now,
        ).first { it.category == ContentCategory.SONGS }
        assertTrue(profile.artists.none { it.second > 0.0 })
        assertTrue(profile.moods.none { it.second > 0.0 })
        assertTrue(profile.titleWords.none { it.second > 0.0 })
    }

    @Test fun captionsSpeakerAbbreviationEntities() {
        assertEquals(
            "Dr. Ahmed said 'hello.'",
            PodcastCaptions.cleanText(
                ">> JOHN: Dr. Ahmed said &apos;hello.&apos;",
            ),
        )
        assertEquals(
            "Note: ye hai",
            PodcastCaptions.cleanText("Note: ye hai"),
        )
        val sentences = PodcastCaptions.toSentences(
            listOf(
                com.offerpk.musicdownloader.podcast.CaptionCue(
                    0L, 4000L, "Mr. Khan gaya. Phir wapas aaya.",
                ),
            ),
        )
        assertEquals(2, sentences.size)
        assertTrue(sentences[0].text.startsWith("Mr. Khan"))
    }

    @Test fun urduSortAlphabetOrder() {
        val titles = listOf(
            "ی", "گیت", "کلام", "ڑ", "ر", "ڈ", "د",
            "چ", "ج", "ٹ", "ت", "پ", "ب", "ا",
        )
        val sorted = titles.sortedBy { naturalSortKey(it) }
        assertEquals(
            listOf(
                "ا", "ب", "پ", "ت", "ٹ", "ج", "چ", "د",
                "ڈ", "ر", "ڑ", "کلام", "گیت", "ی",
            ),
            sorted,
        )
        assertTrue(
            naturalSortKey("Track 2") < naturalSortKey("Track 10"),
        )
    }

    @Test fun searchAliasVariantsAndSurfaces() {
        assertTrue("gaana" in LibrarySearchText.expandToken("گانا"))
        assertTrue("gana" in LibrarySearchText.expandToken("گانا"))
        assertTrue("sad" in LibrarySearchText.expandToken("اداس"))
        assertTrue(
            LibrarySearchText.matchesText("Gaana Dil", "گانا"),
        )
        assertTrue(
            LibrarySearchText.matchesText("Sad Song", "اداس"),
        )
        assertTrue(
            Default100Policy.visible(emptySet(), null, "دل")
                .isNotEmpty() ||
                Default100Policy.visible(emptySet(), null, "dil")
                    .isNotEmpty(),
        )
        val station = RadioStation(
            uuid = "u", name = "Dil FM", country = "",
            tags = "", language = "", streamUrl = "https://x",
            favicon = null, bitrate = 64, codec = "MP3",
            votes = 0,
        )
        assertTrue(RadioBrowser.matchesSearch(station, "دل"))
        assertEquals(
            "⁦Dil (Official) 2024!⁩",
            LibrarySearchText.bidiIsolate("Dil (Official) 2024!"),
        )
    }

    @Test fun cookieExactShapeAndDedupe() {
        val now = 1_800_000_000L
        val good = ".youtube.com\tTRUE\t/\tTRUE\t" +
            "${now + 100000}\tSID\tvalue-one"
        val dup = ".youtube.com\tTRUE\t/\tTRUE\t" +
            "${now + 200000}\tSID\tvalue-two"
        val extra = "$good\textra"
        val stored = CookieStore.storedImportText(
            "$good\n$dup\n$extra\n", now,
        )!!
        assertEquals(1, stored.lines().count {
            it.contains("\tSID\t")
        })
        assertTrue(stored.contains("value-two"))
        assertFalse(
            CookieStore.lineShapeAllowed(
                listOf(
                    "youtube.com", "TRUE", "/", "TRUE",
                    "${now + 1000}", "SID", "v",
                ),
            ),
        )
        assertFalse(
            CookieStore.lineShapeAllowed(
                listOf(
                    ".youtube.com", "TRUE", "relative", "TRUE",
                    "${now + 1000}", "SID", "v",
                ),
            ),
        )
    }

    @Test fun compactNavSelectedLabelOnly() {
        assertFalse(ResponsiveLayout.showAllNavLabels(360, 1.0f))
        assertTrue(ResponsiveLayout.showAllNavLabels(800, 1.0f))
    }
}
