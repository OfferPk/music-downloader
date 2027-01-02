package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiReviewItem
import com.offerpk.musicdownloader.ai.aiReviewSorted
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.MoveJournalBatch
import com.offerpk.musicdownloader.data.MoveJournalEntry
import com.offerpk.musicdownloader.data.MoveJournalPolicy
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.download.MediaStorePublisher
import com.offerpk.musicdownloader.download.PodcastDownloadStatus
import com.offerpk.musicdownloader.download.PodcastEpisode
import com.offerpk.musicdownloader.download.PodcastEpisodeStoreCodec
import com.offerpk.musicdownloader.download.PodcastSubscriptionPlanner
import com.offerpk.musicdownloader.ui.DownloadAnchor
import com.offerpk.musicdownloader.ui.DownloadAnchors
import com.offerpk.musicdownloader.ui.ToolsCatalog
import com.offerpk.musicdownloader.ui.ToolsDestination
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JournalAnchorsV384Test {

    private fun entry(
        id: Long = 1L,
        from: ContentCategory = ContentCategory.SONGS,
        to: ContentCategory = ContentCategory.NAAT,
    ) = MoveJournalEntry(
        songId = id,
        videoId = "vid$id",
        fromCategory = from,
        toCategory = to,
        fromPath = "/music/Songs/vid$id.mp3",
        toPath = "/music/Naat/vid$id.mp3",
    )

    private fun song(
        id: Long = 1L,
        category: String = "NAAT",
        path: String = "/music/Naat/vid1.mp3",
    ) = Song(
        id = id,
        videoId = "vid$id",
        title = "T",
        uploader = "U",
        durationSec = 60,
        filePath = path,
        thumbnailPath = null,
        category = category,
    )

    @Test fun journalCodecRoundTrip() {
        val batches = listOf(
            MoveJournalBatch(7L, 100L, listOf(entry(), entry(2L))),
        )
        assertEquals(
            batches,
            MoveJournalPolicy.decode(
                MoveJournalPolicy.encode(batches),
            ),
        )
    }

    @Test fun journalCodecCorruptIsEmpty() {
        assertTrue(MoveJournalPolicy.decode(null).isEmpty())
        assertTrue(MoveJournalPolicy.decode("not json").isEmpty())
        assertTrue(
            MoveJournalPolicy.decode("""{"v":99}""").isEmpty(),
        )
    }

    @Test fun journalPruneAgeAndCap() {
        val now = 100L * 24 * 60 * 60 * 1000
        val old = MoveJournalBatch(
            1L, now - MoveJournalPolicy.PRUNE_AGE_MS - 1,
            listOf(entry()),
        )
        val fresh = MoveJournalBatch(2L, now, listOf(entry()))
        val future = MoveJournalBatch(
            3L, now + 1000, listOf(entry()),
        )
        assertEquals(
            listOf(fresh, future),
            MoveJournalPolicy.prune(
                listOf(old, fresh, future), now,
            ),
        )
        val many = (1..30).map {
            MoveJournalBatch(it.toLong(), now, listOf(entry()))
        }
        assertEquals(
            MoveJournalPolicy.MAX_BATCHES,
            MoveJournalPolicy.prune(many, now).size,
        )
    }

    @Test fun undoableOnlyAfterState() {
        val batch = MoveJournalBatch(
            1L, 0L, listOf(entry(), entry(2L)),
        )
        // Song 1 still in Naat at journal path: undoable.
        // Song 2 was moved again by hand: left alone.
        val current = listOf(
            song(1L),
            song(2L, "QAWWALI", "/music/Qawwali/vid2.mp3"),
        )
        assertEquals(
            listOf(entry()),
            MoveJournalPolicy.undoable(batch, current),
        )
    }

    @Test fun undoableMissingRowSkipped() {
        val batch = MoveJournalBatch(1L, 0L, listOf(entry()))
        assertTrue(
            MoveJournalPolicy.undoable(batch, emptyList())
                .isEmpty(),
        )
    }

    @Test fun publicCopySameFileGuard() {
        assertTrue(
            MediaStorePublisher.isAlreadyPublic(
                "/storage/emulated/0/Music/MusicDownloader/" +
                    "Naat/a.mp3",
                ContentCategory.NAAT,
            ),
        )
        assertFalse(
            MediaStorePublisher.isAlreadyPublic(
                "/storage/emulated/0/Music/MusicDownloader/" +
                    "Naat/a.mp3",
                ContentCategory.SONGS,
            ),
        )
        assertFalse(
            MediaStorePublisher.isAlreadyPublic(
                "/data/app/files/Music/Naat/a.mp3",
                ContentCategory.NAAT,
            ),
        )
    }

    @Test fun publicCopyVideoDetection() {
        assertTrue(MediaStorePublisher.isVideoFile("a.MP4"))
        assertFalse(MediaStorePublisher.isVideoFile("a.mp3"))
        assertTrue(
            MediaStorePublisher.isAlreadyPublic(
                "/storage/Movies/MusicDownloader/Songs/a.mp4",
                ContentCategory.SONGS,
                isVideo = true,
            ),
        )
    }

    private fun episode(
        id: String,
        capHeld: Boolean = true,
        addedAt: Long = 0L,
        status: PodcastDownloadStatus =
            PodcastDownloadStatus.NOT_DOWNLOADED,
        source: String = "https://youtube.com/@show",
        autoQueued: Boolean = false,
    ) = PodcastEpisode(
        id = id,
        url = "https://youtube.com/watch?v=$id",
        title = id,
        status = status,
        addedAtMs = addedAt,
        sourceSubscriptionUrl = source,
        autoQueued = autoQueued,
        capHeld = capHeld,
    )

    @Test fun capHeldPromotionNewestWithinRoom() {
        val episodes = listOf(
            episode("a", addedAt = 1),
            episode("b", addedAt = 3),
            episode("c", addedAt = 2),
            episode("d", addedAt = 4),
        )
        // 8 active -> room 2, newest first.
        assertEquals(
            listOf("d", "b"),
            PodcastSubscriptionPlanner.capHeldPromotionIds(
                episodes, existingAutoActive = 8,
            ),
        )
        // Full cap -> nothing promotes.
        assertTrue(
            PodcastSubscriptionPlanner.capHeldPromotionIds(
                episodes, existingAutoActive = 10,
            ).isEmpty(),
        )
    }

    @Test fun capHeldPromotionNeverManualOrDownloaded() {
        val episodes = listOf(
            episode("manual", capHeld = false, addedAt = 9),
            episode(
                "done", addedAt = 8,
                status = PodcastDownloadStatus.DOWNLOADED,
            ),
            episode("nosource", addedAt = 7, source = ""),
            episode("held", addedAt = 1),
        )
        assertEquals(
            listOf("held"),
            PodcastSubscriptionPlanner.capHeldPromotionIds(
                episodes, existingAutoActive = 0,
            ),
        )
    }

    @Test fun capHeldCodecRoundTripAndLegacy() {
        val episodes = listOf(episode("x", addedAt = 5))
        val decoded = PodcastEpisodeStoreCodec.decode(
            PodcastEpisodeStoreCodec.encode(episodes),
        )
        assertEquals(1, decoded.size)
        assertTrue(decoded[0].capHeld)
        // Legacy line without fields 16-22 (capHeld,
        // v4.45 forcedWifiOnly, v4.46 category/source,
        // v4.50 userDeleted, v4.58 charging, v4.61
        // description) still decodes.
        val legacy = PodcastEpisodeStoreCodec.encode(episodes)
            .substringBeforeLast("\t")
            .substringBeforeLast("\t")
            .substringBeforeLast("\t")
            .substringBeforeLast("\t")
            .substringBeforeLast("\t")
            .substringBeforeLast("\t")
            .substringBeforeLast("\t")
            .substringBeforeLast("\t")
            .substringBeforeLast("\t")
        val legacyDecoded = PodcastEpisodeStoreCodec.decode(legacy)
        assertEquals(1, legacyDecoded.size)
        assertFalse(legacyDecoded[0].capHeld)
    }

    @Test fun autoActiveCountOnlyAutoActive() {
        val episodes = listOf(
            episode(
                "a", capHeld = false, autoQueued = true,
                status = PodcastDownloadStatus.QUEUED,
            ),
            episode(
                "b", capHeld = false, autoQueued = false,
                status = PodcastDownloadStatus.QUEUED,
            ),
            episode(
                "c", capHeld = false, autoQueued = true,
                status = PodcastDownloadStatus.DOWNLOADED,
            ),
        )
        assertEquals(
            1,
            PodcastSubscriptionPlanner.autoActiveCount(episodes),
        )
    }

    @Test fun everyDownloadTabEntryHasAnchorExactly16() {
        // v4.37: + auto-start-share anchor. v4.39: + settings-reset anchor.
        val downloadEntries = ToolsCatalog.entries.filter {
            it.destination == ToolsDestination.DOWNLOAD_TAB
        }
        assertEquals(16, downloadEntries.size)
        val anchors = downloadEntries.map {
            DownloadAnchors.forEntry(it)
        }
        assertTrue(anchors.none { it == null })
        assertEquals(
            DownloadAnchor.entries.toSet(),
            anchors.filterNotNull().toSet(),
        )
        // Non-download entries never get an anchor.
        assertTrue(
            ToolsCatalog.entries
                .filter {
                    it.destination !=
                        ToolsDestination.DOWNLOAD_TAB
                }
                .all { DownloadAnchors.forEntry(it) == null },
        )
    }

    @Test fun toolsPrefixSearchFindsEntries() {
        assertTrue(
            ToolsCatalog.search("mehf").any { it.id == "backup" },
        )
        assertTrue(
            ToolsCatalog.search("bach").any {
                it.id == "data_saver"
            },
        )
        assertTrue(
            ToolsCatalog.search("taz").any { it.id == "update" },
        )
    }

    @Test fun reviewDeferredSortsLastAndJsonRoundTrip() {
        fun item(id: String, at: Long, deferred: Long = 0L) =
            AiReviewItem(
                videoId = id,
                title = id,
                artist = "A",
                wantedCategory = ContentCategory.SONGS,
                detectedCategory = ContentCategory.NAAT,
                atMs = at,
                deferredAtMs = deferred,
            )
        val sorted = aiReviewSorted(
            listOf(
                item("old-deferred", 100, deferred = 50),
                item("fresh", 10),
                item("newer", 20),
            ),
        )
        assertEquals(
            listOf("newer", "fresh", "old-deferred"),
            sorted.map { it.videoId },
        )
        val roundTrip = AiReviewItem.fromJson(
            item("x", 1, deferred = 99).toJson(),
        )
        assertEquals(99L, roundTrip?.deferredAtMs)
    }

    @Test fun radioFavouriteLabelGuard() {
        // Source guard (v3.84): both favourite buttons keep
        // the station-named label; glyph text stays gone.
        val source = File(
            "src/main/java/com/offerpk/musicdownloader/ui/" +
                "ToolsStudioNewScreens.kt",
        ).readText()
        assertTrue(
            source.split("radio_favourite_add").size >= 3,
        )
        assertTrue(
            source.split("radio_favourite_remove").size >= 3,
        )
        assertFalse(source.contains("\"♥\""))
        assertFalse(source.contains("\"♡\""))
    }
}
