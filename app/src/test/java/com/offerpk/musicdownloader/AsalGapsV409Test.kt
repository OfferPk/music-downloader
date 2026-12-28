package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiGeminiIdeasPolicy
import com.offerpk.musicdownloader.ai.AiSongsPolicy
import com.offerpk.musicdownloader.ai.AiTombstone
import com.offerpk.musicdownloader.data.AutoBackupPlan
import com.offerpk.musicdownloader.data.BackupData
import com.offerpk.musicdownloader.data.BackupExportReadBackPolicy
import com.offerpk.musicdownloader.data.BackupExportVerifier
import com.offerpk.musicdownloader.data.BackupFormat
import com.offerpk.musicdownloader.data.BackupLyrics
import com.offerpk.musicdownloader.data.BackupSong
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.diagnostics.SecretScrub
import com.offerpk.musicdownloader.download.CookiePlatform
import com.offerpk.musicdownloader.download.CookieStore
import com.offerpk.musicdownloader.download.DownloadIntegrity
import com.offerpk.musicdownloader.podcast.CaptionCue
import com.offerpk.musicdownloader.podcast.PodcastCaptions
import com.offerpk.musicdownloader.podcast.PodcastUrduPolicy
import com.offerpk.musicdownloader.search.SearchResult
import com.offerpk.musicdownloader.search.SearchResultsPolicy
import com.offerpk.musicdownloader.ui.AddSongsPickerLogic
import com.offerpk.musicdownloader.ui.LibraryBackAction
import com.offerpk.musicdownloader.ui.LibraryBackPolicy
import com.offerpk.musicdownloader.ui.LibraryListLogic
import com.offerpk.musicdownloader.ui.ResponsiveLayout
import com.offerpk.musicdownloader.ui.SleepTimerPolicy
import com.offerpk.musicdownloader.update.UpdateDownloadPolicy
import com.offerpk.musicdownloader.update.UpdateLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AsalGapsV409Test {
    private fun song(id: Long, category: String, title: String = "Dil Song") =
        Song(
            id = id, videoId = "vid$id", title = title,
            uploader = "Artist", durationSec = 200,
            filePath = "/tmp/$id.mp3", thumbnailPath = null,
            category = category, dateAdded = id,
        )

    @Test fun otherCategoryCopyIsNotExact() {
        val result = SearchResult("v1", "Dil Naat", "Artist", 200, null)
        val owned = mapOf("v1" to setOf(ContentCategory.SONGS))
        val state = SearchResultsPolicy.downloadedCopyState(
            result, owned, ContentCategory.NAAT,
        )
        assertEquals(
            SearchResultsPolicy.DownloadedCopyKind.OTHER_CATEGORY,
            state.kind,
        )
        assertEquals(ContentCategory.NAAT, state.actionCategory)
        assertFalse(state.isExactDownloaded)
        val exact = SearchResultsPolicy.downloadedCopyState(
            result, owned, ContentCategory.SONGS,
        )
        assertTrue(exact.isExactDownloaded)
    }

    @Test fun offlineMatchesPageReportsTotal() {
        val songs = (1L..25L).map { song(it, "SONGS") }
        val (page, total) =
            SearchResultsPolicy.offlineDownloadedMatchesPage(
                songs, "dil", 20,
            )
        assertEquals(20, page.size)
        assertEquals(25, total)
    }

    @Test fun tombstoneDurationsBothBlockAndRetain() {
        val a = AiGeminiIdeasPolicy.tombstoneFor(
            "Dil Song", "Atif Aslam", 240, ContentCategory.SONGS,
        )
        val b = AiGeminiIdeasPolicy.tombstoneFor(
            "Dil Song", "Atif Aslam", 300, ContentCategory.SONGS,
        )
        val kept = AiGeminiIdeasPolicy.retainTombstones(
            listOf(a, b, a),
        )
        assertEquals(2, kept.size)
        assertTrue(
            AiGeminiIdeasPolicy.isTombstoned(
                "Dil Song", "Atif Aslam - Topic", 241, kept,
                ContentCategory.SONGS,
            ),
        )
        assertTrue(
            AiGeminiIdeasPolicy.isTombstoned(
                "Dil Song", "Atif Aslam Official", 299, kept,
                ContentCategory.SONGS,
            ),
        )
        assertFalse(
            AiGeminiIdeasPolicy.isTombstoned(
                "Dil Song", "Atif Aslamuddin", 240, kept,
                ContentCategory.SONGS,
            ),
        )
        assertFalse(
            AiGeminiIdeasPolicy.isTombstoned(
                "Dil Song", "Atif Aslam", 270, kept,
                ContentCategory.SONGS,
            ),
        )
    }

    @Test fun tombstoneRetentionPastOldCap() {
        val stones = (1..5_100).map {
            AiTombstone("title $it", "artist", 200)
        }
        val kept = AiGeminiIdeasPolicy.retainTombstones(stones)
        assertEquals(5_100, kept.size)
        assertEquals("title 1", kept.first().titleKey)
    }

    @Test fun artistTokenBoundaryBothWays() {
        assertFalse(
            AiGeminiIdeasPolicy.artistKeysMatch("ali", "alina"),
        )
        assertTrue(
            AiGeminiIdeasPolicy.artistKeysMatch(
                "atif aslam topic", "atif aslam",
            ),
        )
        assertFalse(
            AiGeminiIdeasPolicy.tokenBoundaryContains(
                "alina", "ali",
            ),
        )
    }

    @Test fun aiSaveFailureNeverQueuesOrMarksClock() {
        assertFalse(AiSongsPolicy.canQueueAfterEntrySave(false))
        assertTrue(AiSongsPolicy.canQueueAfterEntrySave(true))
        assertFalse(AiSongsPolicy.batchClockMayMark(false, true))
        assertTrue(AiSongsPolicy.batchClockMayMark(true, true))
    }

    @Test fun cookieLeaseUniqueAndImportMinimized() {
        assertNotEquals(
            CookieStore.leaseFileName(CookiePlatform.YOUTUBE, "a-1"),
            CookieStore.leaseFileName(CookiePlatform.YOUTUBE, "b-2"),
        )
        val now = 2_000_000_000L
        val text = listOf(
            "# Netscape HTTP Cookie File",
            ".youtube.com\tTRUE\t/\tTRUE\t${now + 1000}\tSID\tsecret1",
            ".bank.example\tTRUE\t/\tTRUE\t${now + 1000}\tSID\tsecret2",
            ".youtube.com\tTRUE\t/\tTRUE\t${now - 1000}\tOLD\tsecret3",
            ".tiktok.com\tTRUE\t/\tTRUE\t0\tSID\tsecret4",
        ).joinToString("\n")
        val stored = CookieStore.storedImportText(text, now)!!
        assertTrue(stored.contains("secret1"))
        assertTrue(stored.contains("secret4"))
        assertFalse(stored.contains("secret2"))
        assertFalse(stored.contains("secret3"))
        assertNull(
            CookieStore.storedImportText(
                ".bank.example\tTRUE\t/\tTRUE\t${now + 9}\tA\tB",
                now,
            ),
        )
    }

    @Test fun updaterExactVersionAndRange() {
        val verdict = UpdateLogic.apkVerdict(
            archivePackage = "com.offerpk.musicdownloader",
            archiveVersionCode = 213,
            expectedPackage = "com.offerpk.musicdownloader",
            installedVersionCode = 211,
            signerMatches = true,
            expectedVersionCode = 212,
        )
        assertTrue(verdict is UpdateLogic.ApkVerdict.Bad)
        // v4.25: unknown-total range is lawful HTTP;
        // start/end/length + SHA-256 still guard.
        assertTrue(
            UpdateDownloadPolicy.bodyMatchesAsset(
                206, 50, 50, 100, "bytes 50-99/*",
            ),
        )
        // v4.16: partial 206 chunk of same asset is lawful.
        assertTrue(
            UpdateDownloadPolicy.bodyMatchesAsset(
                206, 49, 50, 100, "bytes 50-98/100",
            ),
        )
        assertTrue(
            UpdateDownloadPolicy.bodyMatchesAsset(
                206, 50, 50, 100, "bytes 50-99/100",
            ),
        )
        assertFalse(
            UpdateDownloadPolicy.bodyMatchesAsset(
                200, -1, 50, 100, null,
            ),
        )
        assertTrue(
            UpdateDownloadPolicy.bodyMatchesAsset(
                200, -1, 0, 100, null,
            ),
        )
    }

    @Test fun downloadIntegrityImplausibleAndOverlong() {
        fun probe(durationMs: Long) = DownloadIntegrity.Probe(
            readable = true, durationMs = durationMs,
            hasAudio = true, hasVideo = false,
            title = null, artist = null, bitrateBps = null,
        )
        val tiny = DownloadIntegrity.evaluate(
            true, true, 20_000, "mp3", probe(180_000), 180, false,
        )
        assertFalse(tiny.ok)
        val overlong = DownloadIntegrity.evaluate(
            true, true, 20_000_000, "mp3", probe(600_000), 180, false,
        )
        assertEquals(
            DownloadIntegrity.Reason.WRONG_DURATION, overlong.reason,
        )
    }

    @Test fun podcastErrorScrub() {
        val scrubbed = SecretScrub.scrub(
            "failed --cookies /data/cookies-youtube-x.lease " +
                "https://example.com/a?token=abc123&x=1",
        )
        assertFalse(scrubbed.contains("cookies-youtube-x"))
        assertFalse(scrubbed.contains("abc123"))
    }

    @Test fun backupVerifierAndReadBack() {
        val expectedSong = BackupSong(
            videoId = "v1", title = "Dil", uploader = "Artist",
            isFavourite = false, category = "SONGS",
            lyrics = BackupLyrics(
                syncedLrc = "[00:01] Dil", plainLyrics = "Dil",
            ),
        )
        val expected = BackupData(
            2, 1L, listOf(expectedSong), emptyList(),
        )
        val truncated = expected.copy(
            songs = listOf(
                expectedSong.copy(title = "Di", lyrics = null),
            ),
        )
        assertEquals(
            "songs.fields",
            BackupExportVerifier.mismatchSection(expected, truncated),
        )
        assertNull(
            BackupExportVerifier.mismatchSection(expected, expected),
        )
        assertFalse(
            BackupExportReadBackPolicy.verify("abc", "ab", true),
        )
        assertFalse(
            BackupExportReadBackPolicy.verify("abc", "abc", false),
        )
        assertTrue(
            BackupExportReadBackPolicy.verify("abc", "abc", true),
        )
    }

    @Test fun backupUnknownCategoryDroppedAbsentKept() {
        val json = """
            {"version":2,"exportedAt":1,"songs":[
            {"videoId":"a","title":"A","uploader":"X","favourite":false,"category":"WEIRD"},
            {"videoId":"b","title":"B","uploader":"X","favourite":false},
            {"videoId":"c","title":"C","uploader":"X","favourite":false,"category":"NAAT"}
            ],"libraries":[]}
        """.trimIndent()
        val parsed = BackupFormat.parse(json)
        assertEquals(1, parsed.droppedUnknownCategorySongs)
        assertEquals(listOf("b", "c"), parsed.songs.map { it.videoId })
        assertNull(parsed.songs[0].category)
    }

    @Test fun autoBackupRetentionNameDateAndJustWritten() {
        fun file(name: String, mtime: Long, uri: String) =
            AutoBackupPlan.FolderFile(name, mtime, uri)
        val files = listOf(
            file(
                "music-downloader-auto-backup-20261220-100000-000.json",
                9_999_999_999L, "old-future-mtime",
            ),
            file(
                "music-downloader-auto-backup-20261221-100000-000.json",
                1L, "newer-name",
            ),
            file(
                "music-downloader-auto-backup-20261221-100000-000 (2).json",
                2L, "just-written",
            ),
        )
        val deletions = AutoBackupPlan.retentionDeletions(
            files, keep = 1, justWrittenUri = "just-written",
        )
        assertTrue(deletions.none { it.uri == "just-written" })
        assertTrue(deletions.any { it.uri == "old-future-mtime" })
        assertTrue(
            AutoBackupPlan.isOwnBackupFile(
                AutoBackupPlan.fileName(1_700_000_000_123L),
            ),
        )
        assertNotEquals(
            AutoBackupPlan.fileName(1_700_000_000_123L),
            AutoBackupPlan.fileName(1_700_000_000_124L),
        )
    }

    @Test fun manualUrduAcceptedTranslatedGuardKept() {
        val manual = listOf("سلام علیکم، خوش آمدید")
        assertTrue(
            PodcastUrduPolicy.captionUsableForAttempt(
                alreadyUrdu = true, texts = manual, manual = true,
            ),
        )
        assertFalse(
            PodcastUrduPolicy.captionUsableForAttempt(
                alreadyUrdu = true, texts = manual, manual = false,
            ),
        )
        val now = 10_000_000_000L
        assertTrue(
            PodcastUrduPolicy.captionCacheFresh(now - 1000, now),
        )
        assertFalse(
            PodcastUrduPolicy.captionCacheFresh(
                now - PodcastUrduPolicy.CAPTION_CACHE_TTL_MS - 1,
                now,
            ),
        )
        assertFalse(PodcastUrduPolicy.voiceMissingAfterErrors(2))
        assertTrue(PodcastUrduPolicy.voiceMissingAfterErrors(3))
    }

    @Test fun captionCleanAndRepeatedAfterGap() {
        assertEquals(
            "السلام علیکم",
            PodcastCaptions.cleanText(
                "[Music] &#x627;لسلام علیکم [Applause]",
            ),
        )
        val sentences = PodcastCaptions.toSentences(
            listOf(
                CaptionCue(0, 2_000, "hello world"),
                CaptionCue(20_000, 22_000, "hello world again"),
            ),
        )
        val joined = sentences.joinToString(" ") { it.text }
        assertEquals(2, Regex("hello").findAll(joined).count())
    }

    @Test fun libraryPagingBackPickerSleepNav() {
        assertTrue(
            LibraryListLogic.shouldLoadMore(25, 30, 60, 200),
        )
        assertFalse(
            LibraryListLogic.shouldLoadMore(10, 30, 60, 200),
        )
        assertEquals(
            LibraryBackAction.NONE,
            LibraryBackPolicy.resolve(
                selectionMode = true, selectionVisible = false,
                browseGroupOpen = true, browseVisible = false,
            ),
        )
        assertEquals(
            LibraryBackAction.CLEAR_SELECTION,
            LibraryBackPolicy.resolve(true, true, true, true),
        )
        val songs = listOf(
            song(1, "SONGS"), song(2, "NAAT"),
        )
        assertEquals(
            listOf(2L),
            AddSongsPickerLogic.filter(songs, "dil", "NAAT")
                .map { it.id },
        )
        assertEquals(30, SleepTimerPolicy.validCustomMinutes("30"))
        assertNull(SleepTimerPolicy.validCustomMinutes("0"))
        assertNull(SleepTimerPolicy.validCustomMinutes("1441"))
        assertTrue(
            ResponsiveLayout.navLabelSp(360, 1.3f) * 1.3f <= 8.6f,
        )
    }
}
