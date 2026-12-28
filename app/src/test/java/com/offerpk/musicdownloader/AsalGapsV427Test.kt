package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiAggregatePolicy
import com.offerpk.musicdownloader.ai.AiCategoryProfile
import com.offerpk.musicdownloader.ai.AiGeminiIdeasPolicy
import com.offerpk.musicdownloader.ai.AiIndexEntry
import com.offerpk.musicdownloader.ai.AiIndexPolicy
import com.offerpk.musicdownloader.ai.AiRecordEvent
import com.offerpk.musicdownloader.ai.AiSongEntry
import com.offerpk.musicdownloader.ai.AiSongStatus
import com.offerpk.musicdownloader.ai.AiSongsPolicy
import com.offerpk.musicdownloader.ai.AiSongsStore
import com.offerpk.musicdownloader.ai.PodcastAiPolicy
import com.offerpk.musicdownloader.ai.PodcastProfile
import com.offerpk.musicdownloader.data.BackupPodcastSubscription
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.data.podcastSubscriptionsOverflow
import com.offerpk.musicdownloader.data.podcastSubscriptionsToAdd
import com.offerpk.musicdownloader.download.DownloadQueue
import com.offerpk.musicdownloader.playback.RadioBrowser
import com.offerpk.musicdownloader.playback.RadioCategory
import com.offerpk.musicdownloader.playback.RadioStation
import com.offerpk.musicdownloader.ui.aiReasonRes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** v4.27 asal gaps: Core 10 + 5 enhancements. */
class AsalGapsV427Test {

    private fun entry(
        id: String,
        category: ContentCategory = ContentCategory.SONGS,
        status: AiSongStatus = AiSongStatus.DOWNLOADED,
        attempts: Int = 0,
    ) = AiSongEntry(
        videoId = id, title = "Title $id", artist = "Artist",
        category = category, day = "2026-12-28",
        status = status, attempts = attempts,
        addedAtMs = 1L, durationSec = 240L,
    )

    @Test fun batchMergeRemoveMoveManualReset() {
        val base = AiSongsStore.State(
            entries = listOf(entry("a"), entry("b")),
            learningGeneration = 7L,
        )
        // User removed a and moved b to Naat during batch;
        // batch advanced both and added c.
        val current = base.copy(
            entries = listOf(
                entry("a", status = AiSongStatus.REMOVED),
                entry("b", ContentCategory.NAAT),
                entry("manual"),
            ),
        )
        val batch = base.copy(
            entries = listOf(
                entry("a", attempts = 2),
                entry("b", attempts = 2),
                entry("c", status = AiSongStatus.QUEUED),
            ),
            lastStatus = "added_1_SONGS",
        )
        val merged = AiSongsPolicy.mergeBatchState(
            base, current, batch,
        )
        val byKey = merged.entries.associateBy {
            it.videoId to it.category
        }
        assertEquals(
            AiSongStatus.REMOVED,
            byKey["a" to ContentCategory.SONGS]?.status,
        )
        assertFalse(
            byKey.containsKey("b" to ContentCategory.SONGS),
        )
        assertTrue(
            byKey.containsKey("b" to ContentCategory.NAAT),
        )
        assertTrue(
            byKey.containsKey("manual" to ContentCategory.SONGS),
        )
        assertTrue(
            byKey.containsKey("c" to ContentCategory.SONGS),
        )
        // Reset generation wins: old batch never resurrects.
        val reset = AiSongsStore.State(learningGeneration = 99L)
        val afterReset = AiSongsPolicy.mergeBatchState(
            base, reset, batch,
        )
        assertTrue(afterReset.entries.isEmpty())
        assertEquals(99L, afterReset.learningGeneration)
    }

    @Test fun symbolTombstoneAndIndexSharedGuard() {
        val stone = AiGeminiIdeasPolicy.tombstoneFor(
            "🎵🎵", "Artist", 240L, ContentCategory.SONGS,
        )
        assertEquals("__symbol__", stone.titleKey)
        assertTrue(
            AiGeminiIdeasPolicy.isTombstoned(
                "✨✨", "Artist", 242L,
                listOf(stone), ContentCategory.SONGS,
            ),
        )
        assertFalse(
            AiGeminiIdeasPolicy.isTombstoned(
                "✨✨", "Artist", 242L,
                listOf(stone), ContentCategory.NAAT,
            ),
        )
        val indexEntry = AiIndexEntry(
            name = "Dil Mohabbat Song", artist = "Atif",
            source = "index", category = ContentCategory.SONGS,
            score = 10, date = "2026-12-28",
        )
        val aiStone = AiGeminiIdeasPolicy.tombstoneFor(
            "Dil Mohabbat Song", "Atif", 0L,
            ContentCategory.SONGS,
        )
        assertTrue(
            AiIndexPolicy.visible(
                listOf(indexEntry), ContentCategory.SONGS,
                emptySet(), listOf(aiStone),
            ).isEmpty(),
        )
        assertEquals(
            1,
            AiIndexPolicy.visible(
                listOf(indexEntry), ContentCategory.SONGS,
                emptySet(),
            ).size,
        )
    }

    private fun song(
        id: Long,
        category: String,
        playCount: Int = 0,
        favourite: Boolean = false,
    ) = Song(
        id = id, videoId = "v$id", title = "Song $id",
        uploader = "Artist", durationSec = 240L,
        filePath = "/tmp/$id.mp3", thumbnailPath = null,
        isFavourite = favourite, category = category,
        playCount = playCount,
    )

    @Test fun allocationPositiveEvidenceOnly() {
        val songs = listOf(
            // Unplayed AI bulk in Naat: no positive evidence.
            song(1, "NAAT"), song(2, "NAAT"), song(3, "NAAT"),
            // One played Songs track.
            song(4, "SONGS", playCount = 5),
            // Explicitly un-kept Qawwali favourite: zero.
            song(5, "QAWWALI", favourite = true),
        )
        val profiles = AiSongsPolicy.profiles(
            songs,
            listOf(
                entry("v1", ContentCategory.NAAT),
                entry("v2", ContentCategory.NAAT),
                entry("v3", ContentCategory.NAAT),
            ),
            records = listOf(
                AiRecordEvent(
                    videoId = "v5", keptChoice = false,
                    category = ContentCategory.QAWWALI,
                ),
            ),
        )
        fun weight(cat: ContentCategory) = profiles.first {
            it.category == cat
        }.weight
        assertEquals(0.0, weight(ContentCategory.NAAT), 0.001)
        assertEquals(
            0.0, weight(ContentCategory.QAWWALI), 0.001,
        )
        assertTrue(weight(ContentCategory.SONGS) > 0.0)
        val allocation = AiSongsPolicy.allocation(profiles, 5, 0)
        assertEquals(
            mapOf(ContentCategory.SONGS to 5), allocation,
        )
    }

    @Test fun urduMoodGenreAndEnsureQuery() {
        assertTrue("party" in AiSongsPolicy.moodsIn("شادی مہندی"))
        assertTrue("chill" in AiSongsPolicy.moodsIn("سکون آرام"))
        assertTrue("classic" in AiSongsPolicy.moodsIn("پرانے گانے"))
        assertTrue("drive" in AiSongsPolicy.moodsIn("سفر راستہ"))
        assertTrue("workout" in AiSongsPolicy.moodsIn("ورزش جم"))
        assertEquals(
            listOf("punjabi", "sufi", "qawwali"),
            AiAggregatePolicy.cleanGenres(
                listOf("پنجابی صوفی قوالی", "کسی کا نام"),
                limit = 10,
            ),
        )
        val profile = AiCategoryProfile(
            ContentCategory.SONGS, 10.0, emptyList(),
            emptyList(), moods = listOf("sad" to 5.0),
        )
        // Substring is not mood evidence.
        val fixed = AiSongsPolicy.ensureMoodQuery(
            "saddle song music", profile,
        )
        assertFalse(fixed == "saddle song music")
        // دل carries romantic like dil.
        val romantic = profile.copy(
            moods = listOf("romantic" to 5.0),
        )
        assertEquals(
            "دل song music",
            AiSongsPolicy.ensureMoodQuery(
                "دل song music", romantic,
            ),
        )
    }

    @Test fun podcastVariantsAndUrduReason() {
        val profile = PodcastProfile(
            topics = listOf("history" to 5.0),
            channels = listOf("Channel" to 3.0),
            preferredMinutes = 45, listenedCount = 4,
            completedCount = 2, skippedCount = 1,
        )
        val variants = PodcastAiPolicy.variantQueries(
            "history podcast Channel", profile,
        )
        assertTrue(variants.size in 2..3)
        assertEquals(
            variants.size,
            variants.map { it.lowercase() }.distinct().size,
        )
        assertTrue(
            variants.all { "podcast" in it.lowercase() },
        )
        val urdu = PodcastAiPolicy.localReason(profile, urdu = true)
        assertTrue(urdu.any { it.code in 0x0600..0x06FF })
        assertTrue("آپ" in urdu)
        assertFalse("Because" in urdu)
    }

    private fun station(tags: String, language: String = "") =
        RadioStation(
            uuid = "u", name = "FM", country = "",
            tags = tags, language = language,
            streamUrl = "https://x", favicon = null,
            bitrate = 64, codec = "MP3", votes = 0,
        )

    @Test fun radioSharedVocabulary() {
        for (word in listOf(
            "islam", "muslim", "sufi", "darood", "durood",
            "seerat", "درود", "سیرت", "صوفی",
        )) {
            assertTrue(
                word,
                RadioBrowser.matchesCategory(
                    station(word), RadioCategory.ISLAMIC,
                ),
            )
            assertTrue(
                word,
                RadioBrowser.categoryFilters(
                    RadioCategory.ISLAMIC,
                ).any { it.second == word },
            )
        }
        assertTrue(
            RadioBrowser.matchesCategory(
                station("akhbar"), RadioCategory.NEWS,
            ),
        )
        assertTrue(
            RadioBrowser.matchesCategory(
                station("اخبار"), RadioCategory.NEWS,
            ),
        )
        assertTrue(
            RadioBrowser.matchesCategory(
                station("football"), RadioCategory.SPORTS,
            ),
        )
        assertTrue(
            RadioBrowser.matchesCategory(
                station("فٹبال"), RadioCategory.SPORTS,
            ),
        )
        // Directory words and local words cannot drift:
        // every filter word matches locally in its field.
        for (category in RadioCategory.entries) {
            for ((field, word) in RadioBrowser
                .categoryFilters(category)) {
                val st = if (field == "language") {
                    station("", language = word)
                } else {
                    station(word)
                }
                assertTrue(
                    "$category $field $word",
                    RadioBrowser.matchesCategory(st, category),
                )
            }
        }
    }

    @Test fun backupPodcastOverflowCounted() {
        val backup = (1..505).map {
            BackupPodcastSubscription(
                url = "https://www.youtube.com/@Show$it",
            )
        }
        assertEquals(
            500,
            podcastSubscriptionsToAdd(emptySet(), backup).size,
        )
        assertEquals(
            5,
            podcastSubscriptionsOverflow(emptySet(), backup),
        )
        // v4.28: cap is total — existing 1 + 504 new
        // is 5 over the 500 total.
        val existing = setOf(
            "https://www.youtube.com/@show1/videos",
        )
        assertEquals(
            5,
            podcastSubscriptionsOverflow(existing, backup),
        )
    }

    @Test fun autoRetryToggleRechecked() {
        assertTrue(DownloadQueue.retryMayRequeue(true, false))
        assertFalse(DownloadQueue.retryMayRequeue(false, false))
        assertFalse(DownloadQueue.retryMayRequeue(true, true))
        assertFalse(DownloadQueue.retryMayRequeue(false, true))
    }

    @Test fun saveFailedReasonAndStrictCategory() {
        assertEquals(
            R.string.ai_reason_save_failed,
            aiReasonRes("save_failed"),
        )
        assertEquals(
            null, ContentCategory.parseStrict("PODCAST"),
        )
        assertEquals(
            null, ContentCategory.parseStrict(""),
        )
        assertEquals(
            ContentCategory.SONGS,
            ContentCategory.parseStrict("SONGS"),
        )
    }

    @Test fun sourceGuardsV427() {
        fun src(path: String): String {
            val roots = listOf(
                File("app/src/main/java/com/offerpk/musicdownloader"),
                File("src/main/java/com/offerpk/musicdownloader"),
            )
            return roots.map { File(it, path) }
                .first { it.isFile }.readText()
        }
        val aiSongs = src("ai/AiSongs.kt")
        assertFalse(".take(50)" in aiSongs)
        assertTrue("allocation.keys" in aiSongs)
        assertTrue("saveBatch(baseline, state)" in aiSongs)
        val libraryVm = src("ui/LibraryViewModel.kt")
        assertTrue(
            libraryVm.indexOf("aiTombstoneOnDelete(song)") <
                libraryVm.indexOf("repository.trashSong"),
        )
        val search = src("ui/SearchScreen.kt")
        assertTrue("filterCategoryName =\n                                recentCategory.name" in search)
        assertTrue("widthIn(max = 280.dp)" in search)
        val components = src("ui/Components.kt")
        assertTrue("fun CategoryPill" in components)
        assertTrue("parseStrict(categoryName)" in components)
        assertTrue("fun SwitchRow" in components)
        assertTrue("CategoryPill(song.category)" in components)
        val nowPlaying = src("ui/NowPlayingScreen.kt")
        assertTrue("CategoryPill(" in nowPlaying)
        val library = src("ui/LibraryScreen.kt")
        assertTrue(
            library.split("library_play_all_scoped").size >= 4,
        )
        val queue = src("download/DownloadQueue.kt")
        assertTrue(
            "retryMayRequeue(autoRetry, cancelled)" in queue,
        )
    }
}
