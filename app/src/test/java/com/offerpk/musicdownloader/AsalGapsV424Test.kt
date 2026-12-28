package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiGeminiIdeasPolicy
import com.offerpk.musicdownloader.ai.AiIndexEntry
import com.offerpk.musicdownloader.ai.AiIndexPolicy
import com.offerpk.musicdownloader.ai.AiMutedSource
import com.offerpk.musicdownloader.ai.AiTombstone
import com.offerpk.musicdownloader.data.BackupData
import com.offerpk.musicdownloader.data.BackupExportSnapshot
import com.offerpk.musicdownloader.data.BackupLibrary
import com.offerpk.musicdownloader.data.BackupLyrics
import com.offerpk.musicdownloader.data.BackupSong
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.SmartPlaylist
import com.offerpk.musicdownloader.data.SmartPlaylistRuleSet
import com.offerpk.musicdownloader.data.SmartPlaylistRules
import com.offerpk.musicdownloader.data.backupLibraryMemberKeys
import com.offerpk.musicdownloader.data.smartPlaylistsOverflow
import com.offerpk.musicdownloader.download.CookiePlatform
import com.offerpk.musicdownloader.download.CookieStore
import com.offerpk.musicdownloader.download.DownloadQueue
import com.offerpk.musicdownloader.download.DownloadQueueGuard
import com.offerpk.musicdownloader.download.DownloadQueueUx
import com.offerpk.musicdownloader.download.DownloadScheduler
import com.offerpk.musicdownloader.download.DownloadState
import com.offerpk.musicdownloader.download.ExtractorUsers
import com.offerpk.musicdownloader.download.ScheduleConfig
import com.offerpk.musicdownloader.download.ScheduleDecision
import com.offerpk.musicdownloader.download.ScheduleKind
import com.offerpk.musicdownloader.download.ScheduleWaitReason
import com.offerpk.musicdownloader.ui.LibrarySearchText
import com.offerpk.musicdownloader.ui.naturalSortKey
import com.offerpk.musicdownloader.update.UpdateDownloadPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v4.24 asal gaps: Core 10 + 5 enhancements. */
class AsalGapsV424Test {

    @Test fun stallWatcherRearmsAndHeldNeverStalls() {
        val w = DownloadQueueGuard.StallWatcher(1_000L)
        val a = DownloadState.Downloading("Dil", 10f, 100L, "", "v1")
        assertFalse(w.observe(a, 0L))
        assertFalse(w.observe(a, 999L))
        assertTrue(w.observe(a, 1_000L))
        val moved = a.copy(percent = 11f, downloadedBytes = 110L)
        assertFalse(w.observe(moved, 1_500L))
        assertFalse(w.observe(moved, 2_499L))
        assertTrue(w.observe(moved, 2_500L))
        assertFalse(w.observe(DownloadState.Idle, 99_000L))
    }

    @Test fun extractorActiveAndOrphanReleaseOnce() {
        val before = ExtractorUsers.activeCount()
        val h = ExtractorUsers.beginProcess()
        assertEquals(before + 1, ExtractorUsers.activeCount())
        h.abandon(); h.abandon()
        assertEquals(before + 1, ExtractorUsers.activeCount())
        h.finish(); h.finish()
        assertEquals(before, ExtractorUsers.activeCount())
    }

    @Test fun cookieShapeTruthDropsOnlyBadLine() {
        val good = listOf("SID", "HSID", "SSID", "APISID")
            .joinToString("\n") { name ->
                ".youtube.com\tTRUE\t/\tTRUE\t" +
                    "4102444800\t$name\tvalue=with=equals"
            }
        val empty = ".youtube.com\tTRUE\t/\tTRUE\t4102444800\tEMPTY\t"
        val badName = ".youtube.com\tTRUE\t/\tTRUE\t4102444800\tBAD NAME\tvalue"
        val control = ".youtube.com\tTRUE\t/\tTRUE\t4102444800\tCTRL\tval\u0001ue"
        val summary = CookieStore.parse(
            listOf(good, empty, badName, control).joinToString("\n"),
            nowSec = 1_700_000_000L,
        )
        assertNotNull(summary)
        assertEquals(4, summary!!.total)
        assertTrue(summary.covers(CookiePlatform.YOUTUBE))
    }

    @Test fun schedulerQuietEqualAndNeverAllowed() {
        val quietEqual = ScheduleConfig(
            enabled = true, windowStartMinute = 0,
            windowEndMinute = 0, quietEnabled = true,
            quietStartMinute = 600, quietEndMinute = 600,
        )
        assertTrue(DownloadScheduler.timeAllowed(quietEqual, 600))
        val never = ScheduleConfig(
            enabled = true, windowStartMinute = 600,
            windowEndMinute = 660, quietEnabled = true,
            quietStartMinute = 540, quietEndMinute = 720,
            requireWifi = true,
        )
        val status = DownloadScheduler.evaluate(
            never, ScheduleKind.SONG, 630,
            unmeteredInternet = false, charging = false,
            manualOverride = false,
        )
        assertEquals(ScheduleDecision.WAIT, status.decision)
        assertEquals(ScheduleWaitReason.NEVER_ALLOWED, status.reason)
        val manual = DownloadScheduler.evaluate(
            never, ScheduleKind.SONG, 630,
            unmeteredInternet = false, charging = false,
            manualOverride = true,
        )
        assertEquals(ScheduleDecision.ALLOW, manual.decision)
    }

    @Test fun failedHistoryTrimAndEncodeReport() {
        val statuses = listOf(
            DownloadQueue.JobStatus.FAILED,
            DownloadQueue.JobStatus.DONE,
            DownloadQueue.JobStatus.FAILED,
            DownloadQueue.JobStatus.CANCELLED,
        )
        assertEquals(
            listOf(0, 2),
            DownloadQueueUx.trimHistoryIndexes(statuses, 2),
        )
        assertEquals(
            listOf(0),
            DownloadQueueUx.trimHistoryIndexes(
                listOf(
                    DownloadQueue.JobStatus.FAILED,
                    DownloadQueue.JobStatus.FAILED,
                ), 1,
            ),
        )
        val jobs = (1..501).map {
            DownloadQueueUx.FailedJob(
                owner = "songs", url = "https://example.com/$it",
                category = ContentCategory.SONGS,
                message = "failed", options = null, label = "Song $it",
            )
        }
        val report = DownloadQueueUx.encodeFailedWithReport(jobs)
        assertEquals(500, report.kept)
        assertEquals(1, report.dropped)
    }

    @Test fun noiseOnlyTombstonePersistsAndBlocksVariant() {
        val stone = AiGeminiIdeasPolicy.tombstoneFor(
            "Live", "Singer - Topic", 240L, ContentCategory.SONGS,
        )
        assertEquals("__noise__", stone.titleKey)
        assertNotNull(AiTombstone.fromJson(stone.toJson()))
        assertTrue(
            AiGeminiIdeasPolicy.tombstoneMatches(
                stone, "Cover", "Singer", 240L,
                ContentCategory.SONGS,
            ),
        )
        assertFalse(
            AiGeminiIdeasPolicy.tombstoneMatches(
                stone, "Cover", "Other", 240L,
                ContentCategory.SONGS,
            ),
        )
        val deleted = AiIndexEntry(
            "Live", "Singer", "Live Singer",
            ContentCategory.SONGS, 90, "2026-01-01",
        )
        val variant = deleted.copy(
            name = "Music", artist = "Singer VEVO",
        )
        assertTrue(
            AiIndexPolicy.isDeleted(variant, setOf(deleted.key)),
        )
    }

    @Test fun deletedKeysRetentionNewestAndBalanced() {
        val keys = listOf(
            "SONGS|old|singer", "NAAT|old|qari",
            "SONGS|new|singer", "SONGS|old|singer",
        )
        val kept = AiIndexPolicy.retainDeletedKeys(keys, max = 2)
        assertEquals(2, kept.size)
        assertTrue("SONGS|old|singer" in kept)
        assertTrue("NAAT|old|qari" in kept)
    }

    @Test fun mutedCanonicalMergeLatestVerdictWins() {
        val merged = AiGeminiIdeasPolicy.retainMuted(
            listOf(
                AiMutedSource(
                    "singer topic", deletes = 5, atMs = 100L,
                    category = ContentCategory.SONGS,
                    baselineDeletes = 0, active = true,
                ),
                AiMutedSource(
                    "singer", deletes = 3, atMs = 200L,
                    category = ContentCategory.SONGS,
                    baselineDeletes = 3, active = false,
                ),
            ),
        )
        assertEquals(1, merged.size)
        assertFalse(merged.single().active)
        assertEquals(5, merged.single().deletes)
        assertEquals(3, merged.single().baselineDeletes)
    }

    @Test fun ownedVariantDuplicateRules() {
        assertTrue(
            AiGeminiIdeasPolicy.sameOwnedVariant(
                "Dil", "Singer", 240L,
                "Dil (Slowed)", "Singer - Topic", 300L,
            ),
        )
        assertFalse(
            AiGeminiIdeasPolicy.sameOwnedVariant(
                "Dil", "Singer", 240L,
                "Dil", "Singer", 400L,
            ),
        )
        assertFalse(
            AiGeminiIdeasPolicy.sameOwnedVariant(
                "Dil", "Singer", 240L,
                "Dil Live", "Singer", 900L,
            ),
        )
    }

    @Test fun backupDuplicateMergeCountsAndMembers() {
        val rich = BackupSong(
            videoId = "v1", title = "", uploader = "",
            isFavourite = true, category = "SONGS",
            lyrics = BackupLyrics(null, "words"),
        )
        val plain = BackupSong(
            videoId = "v1", title = "Dil", uploader = "Singer",
            isFavourite = false, category = "SONGS",
        )
        val naat = plain.copy(category = "NAAT")
        val libA = BackupLibrary(
            name = "Mix", songVideoIds = listOf("v1", "v2"),
            songKeys = listOf("SONGS:v1"),
        )
        val libB = BackupLibrary(
            name = "mix", songVideoIds = listOf("v3"),
            songKeys = listOf("NAAT:v3"),
        )
        val out = BackupExportSnapshot.sanitize(
            BackupData(
                version = 2, exportedAt = 1L,
                songs = listOf(rich, plain, naat),
                libraries = listOf(libA, libB),
            ),
        )
        assertEquals(2, out.songs.size)
        assertEquals(1, out.duplicateSongRowsMerged)
        assertEquals(1, out.libraries.size)
        assertEquals(1, out.duplicateLibraryRowsMerged)
        val songsCopy = out.songs.first { it.category == "SONGS" }
        assertEquals("Dil", songsCopy.title)
        assertEquals("Singer", songsCopy.uploader)
        assertTrue(songsCopy.isFavourite)
        assertEquals("words", songsCopy.lyrics?.plainLyrics)
        val members = backupLibraryMemberKeys(out.libraries.single())
        assertTrue("SONGS:v1" in members)
        assertTrue(":v2" in members)
        assertTrue("NAAT:v3" in members)
    }

    @Test fun urduNaturalSortAndSearchAliases() {
        val titles = listOf("Track 10", "Track 2", "اں", "ان")
        val sorted = titles.sortedBy { naturalSortKey(it) }
        assertTrue(
            sorted.indexOf("Track 2") <
                sorted.indexOf("Track 10"),
        )
        assertTrue(
            sorted.indexOf("ان") < sorted.indexOf("اں"),
        )
        assertTrue(
            LibrarySearchText.matchesText("Mohabbat", "muhabbat"),
        )
        assertTrue(
            LibrarySearchText.matchesText("قوالی محفل", "qawali"),
        )
        assertTrue(LibrarySearchText.matchesText("Dilbar", "dil"))
        assertFalse(LibrarySearchText.matchesText("Adil", "dil"))
        assertTrue(LibrarySearchText.matchesText("Aslam", "slam"))
        assertFalse(LibrarySearchText.matchesText("Asad", "sad"))
    }

    @Test fun smartPlaylistCapRefusesNewKeepsEdit() {
        fun playlist(id: String) = SmartPlaylist(
            id = id, name = "List $id",
            rules = SmartPlaylistRuleSet(
                artistContains = "Singer",
            ),
            createdAtMs = 1L, updatedAtMs = 1L,
        )
        val full = (1..50).map { playlist("$it") }
        val refused = SmartPlaylistRules.saveResult(
            full, playlist("51"),
        )
        assertTrue(refused.limitReached)
        assertEquals(50, refused.playlists.size)
        val edited = SmartPlaylistRules.saveResult(
            full, playlist("1").copy(name = "Edited"),
        )
        assertFalse(edited.limitReached)
        assertEquals(50, edited.playlists.size)
        assertEquals(
            1,
            smartPlaylistsOverflow(
                SmartPlaylistRules.encode(full),
                SmartPlaylistRules.encode(
                    listOf(playlist("51")),
                ),
            ),
        )
    }

    @Test fun updaterThroughputGraceSteadyAndDrip() {
        val steady = UpdateDownloadPolicy.ThroughputWindow(0L, 0L)
        assertFalse(steady.shouldAbort(59_000L, 0L))
        assertFalse(steady.shouldAbort(60_000L, 0L))
        assertFalse(
            steady.shouldAbort(
                120_000L, 128L * 1024L,
            ),
        )
        assertFalse(
            steady.shouldAbort(
                180_000L, 256L * 1024L,
            ),
        )
        val drip = UpdateDownloadPolicy.ThroughputWindow(0L, 0L)
        assertFalse(drip.shouldAbort(60_000L, 0L))
        assertTrue(drip.shouldAbort(120_000L, 1_024L))
        val backwards =
            UpdateDownloadPolicy.ThroughputWindow(100_000L, 0L)
        assertFalse(backwards.shouldAbort(50_000L, 0L))
    }

    @Test fun sourceGuardsMediaDirectionAndOrphanPaths() {
        fun source(path: String): String {
            var dir: java.io.File? =
                java.io.File(".").absoluteFile
            while (dir != null) {
                val direct = java.io.File(dir, path)
                if (direct.isFile) return direct.readText()
                val nested = java.io.File(
                    dir, "app/" + path,
                )
                if (nested.isFile) return nested.readText()
                dir = dir.parentFile
            }
            error("missing source " + path)
        }
        val root = "src/main/java/com/offerpk/" +
            "musicdownloader/"
        listOf(
            "ui/Components.kt", "ui/PreviewScreen.kt",
            "ui/CarModeScreen.kt", "ui/PodcastScreen.kt",
            "ui/EqualizerScreen.kt",
        ).forEach { rel ->
            assertTrue(rel, "MediaLtr" in source(root + rel))
        }
        listOf(
            "download/FacebookVideoEngine.kt",
            "download/TikTokAudioEngine.kt",
            "podcast/PodcastCaptionFetcher.kt",
            "search/SearchEngine.kt",
        ).forEach { rel ->
            val text = source(root + rel)
            assertTrue(rel, "ExtractorUsers" in text)
            assertTrue(rel, "abandon()" in text)
            assertTrue(rel, "finish()" in text)
        }
        val updater = source(root + "update/UpdateViewModel.kt")
        assertTrue("fd.sync()" in updater)
        assertTrue("SLOW_DRIP_MARKER" in updater)
    }
}
