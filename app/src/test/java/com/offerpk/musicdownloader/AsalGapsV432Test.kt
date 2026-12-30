package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiIndexPolicy
import com.offerpk.musicdownloader.ai.AiTagPolicy
import com.offerpk.musicdownloader.data.AppLanguage
import com.offerpk.musicdownloader.data.BackupData
import com.offerpk.musicdownloader.data.BackupFormat
import com.offerpk.musicdownloader.data.BackupSong
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.SmartPlaylist
import com.offerpk.musicdownloader.data.SmartPlaylistRuleSet
import com.offerpk.musicdownloader.data.SmartPlaylistRules
import com.offerpk.musicdownloader.data.SmartRuleMatch
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.diagnostics.DiagnosticsReport
import com.offerpk.musicdownloader.download.DownloadQueueUx
import com.offerpk.musicdownloader.playback.AudioFxPolicy
import com.offerpk.musicdownloader.playback.StreamConnectivityHoldTracker
import com.offerpk.musicdownloader.playback.StreamRecoveryPolicy
import com.offerpk.musicdownloader.podcast.PodcastUrduPolicy
import com.offerpk.musicdownloader.search.SavedSearch
import com.offerpk.musicdownloader.search.SavedSearchKind
import com.offerpk.musicdownloader.search.SavedSearchPlanner
import com.offerpk.musicdownloader.search.SearchResult
import com.offerpk.musicdownloader.search.SearchResultStats
import com.offerpk.musicdownloader.ui.LibraryBrowseDimension
import com.offerpk.musicdownloader.ui.LibraryBrowseLogic
import com.offerpk.musicdownloader.ui.LibraryListLogic
import com.offerpk.musicdownloader.ui.LibrarySort
import com.offerpk.musicdownloader.ui.formatViews
import com.offerpk.musicdownloader.update.UpdateDownloadPolicy
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v4.32 asal gaps: Core 10 + 5 enhancements. */
class AsalGapsV432Test {

    private fun source(path: String): String {
        val candidates = listOf(
            File(path),
            File("app/$path"),
            File("../app/$path"),
        )
        return candidates.firstOrNull { it.exists() }?.readText()
            ?: error("missing source $path")
    }

    private fun mainSource(rel: String): String = source(
        "src/main/java/com/offerpk/musicdownloader/$rel",
    )

    private fun song(
        id: Long,
        category: String = "SONGS",
        playCount: Int = 0,
        lastPlayedAt: Long? = null,
        durationSec: Long = 180,
        dateAdded: Long = id,
        releaseYear: Int? = null,
        isAiDownload: Boolean = false,
    ) = Song(
        id = id,
        videoId = "video$id",
        title = "Song $id",
        uploader = "Artist",
        durationSec = durationSec,
        filePath = "/tmp/$id.mp3",
        thumbnailPath = null,
        dateAdded = dateAdded,
        category = category,
        playCount = playCount,
        lastPlayedAt = lastPlayedAt,
        releaseYear = releaseYear,
        isAiDownload = isAiDownload,
    )

    // Core 1: queued override persistence.
    @Test
    fun pendingV3OverrideRoundTripAndLegacyFalse() {
        val now = 1_700_000_000_000L
        val job = DownloadQueueUx.PendingJob(
            owner = "youtube",
            url = "https://www.youtube.com/watch?v=abc|def",
            category = ContentCategory.NAAT,
            options = "opts",
            gateOverride = true,
            gateOverrideAtMs = now,
        )
        val encoded = DownloadQueueUx.encodePending(listOf(job))
        assertTrue(encoded.startsWith("v3|"))
        assertEquals(
            listOf(job),
            DownloadQueueUx.decodePending(encoded),
        )
        // Legacy plain + v2 decode grant=false.
        val legacy = DownloadQueueUx.decodePending(
            "youtube|SONGS|https://example.com/a\n" +
                "v2|tiktok|QAWWALI|opts|https://example.com/b",
        )
        assertEquals(2, legacy.size)
        assertTrue(legacy.none { it.gateOverride })
        // Gated job keeps the old byte-identical format.
        val gated = DownloadQueueUx.encodePending(
            listOf(job.copy(gateOverride = false,
                gateOverrideAtMs = 0L)),
        )
        assertTrue(gated.startsWith("v2|"))
    }

    @Test
    fun overrideExpiryGatedJobKeptAndMergeWins() {
        val now = 1_700_000_000_000L
        val job = DownloadQueueUx.PendingJob(
            "youtube", "https://example.com/a",
            ContentCategory.SONGS, null,
            gateOverride = true,
            gateOverrideAtMs = now,
        )
        assertTrue(
            DownloadQueueUx.effectiveGateOverride(job, now),
        )
        val expiredAt = now +
            DownloadQueueUx.GATE_OVERRIDE_TTL_MS + 1L
        assertFalse(
            DownloadQueueUx.effectiveGateOverride(
                job, expiredAt,
            ),
        )
        val cleared = DownloadQueueUx
            .withExpiredOverrideCleared(job, expiredAt)
        assertEquals(job.url, cleared.url)
        assertFalse(cleared.gateOverride)
        // Merge: gated copy never erases the grant.
        val merged = DownloadQueueUx.mergePendingCopies(
            job.copy(gateOverride = false,
                gateOverrideAtMs = 0L),
            job,
        )
        assertTrue(merged.gateOverride)
        assertEquals(now, merged.gateOverrideAtMs)
        // Failed v4 round-trip + legacy v3 false.
        val failed = DownloadQueueUx.FailedJob(
            owner = "facebook",
            url = "https://example.com/f",
            category = ContentCategory.SONGS,
            message = "err",
            options = "opts",
            label = "Label",
            gateOverride = true,
            gateOverrideAtMs = now,
        )
        assertEquals(
            listOf(failed),
            DownloadQueueUx.decodeFailed(
                DownloadQueueUx.encodeFailed(listOf(failed)),
            ),
        )
        val legacyFailed = DownloadQueueUx.decodeFailed(
            "v3|facebook|SONGS|opts|err|Label|" +
                "https://example.com/f",
        )
        assertFalse(legacyFailed.single().gateOverride)
        // Drain/Wi-Fi release never grants: carry only.
        val engine = mainSource("download/DownloadEngine.kt")
        assertTrue(engine.contains("carryGrant"))
        assertTrue(engine.contains("explicitGateOverride = true"))
        val app = mainSource("MusicApp.kt")
        assertTrue(app.contains("effectiveGateOverride"))
    }

    // Core 2: stream connectivity hold.
    @Test
    fun streamHoldNetworkCodesOnlySingleAttempt() {
        for (id in listOf("preview:x", "podcast:x", "radio:x")) {
            assertTrue(
                StreamRecoveryPolicy.shouldHoldForConnectivity(
                    2001, id, playWhenReady = true,
                    attemptIndex = 0,
                ),
            )
            assertTrue(
                StreamRecoveryPolicy.shouldHoldForConnectivity(
                    2002, id, playWhenReady = true,
                    attemptIndex = 0,
                ),
            )
        }
        // Dead-stream codes never hold.
        assertFalse(
            StreamRecoveryPolicy.shouldHoldForConnectivity(
                2003, "radio:x", true, 0,
            ),
        )
        assertFalse(
            StreamRecoveryPolicy.shouldHoldForConnectivity(
                2004, "radio:x", true, 0,
            ),
        )
        // Library song and paused stream never hold.
        assertFalse(
            StreamRecoveryPolicy.shouldHoldForConnectivity(
                2001, "123", true, 0,
            ),
        )
        assertFalse(
            StreamRecoveryPolicy.shouldHoldForConnectivity(
                2001, "podcast:x", false, 0,
            ),
        )
        // v4.33: bounded backoff ticks replace the
        // single 15s hold (2s/4s/8s/16s, cap 30s).
        assertEquals(
            listOf(2_000L, 4_000L, 8_000L, 16_000L),
            StreamRecoveryPolicy.CONNECTIVITY_HOLD_TICKS_MS,
        )
        val tracker = StreamConnectivityHoldTracker()
        tracker.markAttempted("podcast:x")
        assertTrue(tracker.alreadyAttempted("podcast:x"))
        assertFalse(
            StreamRecoveryPolicy.shouldHoldForConnectivity(
                2001, "podcast:x", true,
                // v4.33: 4 ticks spent = budget exhausted.
                4,
            ),
        )
        tracker.reset()
        assertFalse(tracker.alreadyAttempted("podcast:x"))
        val service = mainSource("playback/PlaybackService.kt")
        assertTrue(service.contains("cancelConnectivityHold()"))
        assertTrue(service.contains("shouldHoldForConnectivity"))
    }

    // Core 3: updater gate lifecycle.
    @Test
    fun updaterAutoGateManualOverrideKept() {
        assertEquals(
            UpdateDownloadPolicy.AutoTransferGate.CONTINUE,
            UpdateDownloadPolicy.autoTransferGate(
                manualOverride = true,
                wifiOnlyDownloads = true,
                metered = true,
                budgetPaused = true,
            ),
        )
        assertEquals(
            UpdateDownloadPolicy.AutoTransferGate.PAUSE_WAIT,
            UpdateDownloadPolicy.autoTransferGate(
                manualOverride = false,
                wifiOnlyDownloads = true,
                metered = true,
                budgetPaused = false,
            ),
        )
        assertEquals(
            UpdateDownloadPolicy.AutoTransferGate.PAUSE_WAIT,
            UpdateDownloadPolicy.autoTransferGate(
                manualOverride = false,
                wifiOnlyDownloads = false,
                metered = false,
                budgetPaused = true,
            ),
        )
        assertEquals(
            UpdateDownloadPolicy.AutoTransferGate.CONTINUE,
            UpdateDownloadPolicy.autoTransferGate(
                manualOverride = false,
                wifiOnlyDownloads = true,
                metered = false,
                budgetPaused = false,
            ),
        )
        val vm = mainSource("update/UpdateViewModel.kt")
        assertTrue(vm.contains("registerGateWake(release)"))
        assertTrue(vm.contains("pauseForGate(release, generation)"))
        assertTrue(vm.contains("manualOverrideEarned(")) // v4.40: earned, not blanket
        assertTrue(vm.contains("manualOverride = false"))
    }

    // Core 4: AI tag durability.
    @Test
    fun aiTagColumnSurvivesEntryEviction() {
        val aiSong = song(1, isAiDownload = true)
        assertTrue(
            AiTagPolicy.isAiDownload(aiSong, emptySet()),
        )
        // Category isolation: other section not tagged.
        val naatCopy = song(2, category = "NAAT")
            .copy(videoId = aiSong.videoId)
        assertFalse(
            AiTagPolicy.isAiDownload(
                naatCopy,
                setOf(aiSong.videoId to "SONGS"),
            ),
        )
        val db = mainSource("data/MusicDatabase.kt")
        assertTrue(db.contains("MIGRATION_19_20"))
        assertTrue(db.contains("version = 20"))
        val vm = mainSource("ui/LibraryViewModel.kt")
        assertTrue(vm.contains("song.isAiDownload"))
    }

    @Test
    fun backupAiFlagRoundTripsNoTombstone() {
        val data = BackupData(
            version = 1,
            exportedAt = 1L,
            songs = listOf(
                BackupSong(
                    videoId = "abc12345678",
                    title = "T",
                    uploader = "U",
                    isFavourite = false,
                    category = "SONGS",
                    isAiDownload = true,
                ),
            ),
            libraries = emptyList(),
        )
        val json = BackupFormat.toJson(data)
        assertTrue(json.contains("isAiDownload"))
        assertFalse(json.contains("tombstone"))
        val parsed = BackupFormat.parse(json)
        assertTrue(parsed.songs.single().isAiDownload)
    }

    // Core 5: language switcher.
    @Test
    fun appLanguageParseDefaultPhone() {
        assertEquals(AppLanguage.PHONE, AppLanguage.parse(null))
        assertEquals(AppLanguage.PHONE, AppLanguage.parse("xx"))
        assertEquals(AppLanguage.URDU, AppLanguage.parse("urdu"))
        assertEquals(
            AppLanguage.ENGLISH,
            AppLanguage.parse("english"),
        )
        assertEquals("ur", AppLanguage.URDU.localeTag)
        assertEquals(null, AppLanguage.PHONE.localeTag)
        assertTrue(
            mainSource("MainActivity.kt")
                .contains("AppLanguageContext.wrap"),
        )
        assertTrue(
            mainSource("ShareActivity.kt")
                .contains("AppLanguageContext.wrap"),
        )
    }

    // Core 6: library sorts.
    @Test
    fun libraryListeningSortsUnknownLast() {
        val songs = listOf(
            song(1, playCount = 5, lastPlayedAt = 100,
                durationSec = 300),
            song(2, playCount = 9, lastPlayedAt = null,
                durationSec = 0),
            song(3, playCount = 5, lastPlayedAt = 200,
                durationSec = 120),
        )
        assertEquals(
            listOf(2L, 3L, 1L),
            LibraryListLogic.searchAndSort(
                songs, "", LibrarySort.MOST_PLAYED,
            ).map { it.id },
        )
        assertEquals(
            listOf(3L, 1L, 2L),
            LibraryListLogic.searchAndSort(
                songs, "", LibrarySort.RECENTLY_PLAYED,
            ).map { it.id },
        )
        assertEquals(
            listOf(3L, 1L, 2L),
            LibraryListLogic.searchAndSort(
                songs, "", LibrarySort.DURATION,
            ).map { it.id },
        )
        assertEquals(
            LibrarySort.NEWEST,
            LibrarySort.parse("bogus"),
        )
        assertEquals(
            LibrarySort.MOST_PLAYED,
            LibrarySort.parse("MOST_PLAYED"),
        )
    }

    // Core 7: search sort chips.
    @Test
    fun searchSortsUnknownLast() {
        fun result(
            id: String,
            index: Int,
            views: Long?,
            upload: Long?,
            duration: Long,
        ) = SearchResult(
            videoId = id,
            title = id,
            artist = "A",
            durationSec = duration,
            thumbnailUrl = null,
            viewCount = views,
            uploadDateMs = upload,
            originalIndex = index,
        )
        val results = listOf(
            result("b", 1, 100, 200, 300),
            result("a", 0, null, null, 0),
            result("c", 2, 500, 100, 120),
        )
        val sort = SearchResultStats.SearchSort::class
        assertEquals(
            listOf("a", "b", "c"),
            SearchResultStats.sorted(
                results,
                SearchResultStats.SearchSort.ORIGINAL,
            ).map { it.videoId },
        )
        assertEquals(
            listOf("c", "b", "a"),
            SearchResultStats.sorted(
                results,
                SearchResultStats.SearchSort.VIEWS,
            ).map { it.videoId },
        )
        assertEquals(
            listOf("b", "c", "a"),
            SearchResultStats.sorted(
                results,
                SearchResultStats.SearchSort.NEWEST,
            ).map { it.videoId },
        )
        assertEquals(
            listOf("c", "b", "a"),
            SearchResultStats.sorted(
                results,
                SearchResultStats.SearchSort.SHORTEST,
            ).map { it.videoId },
        )
        assertTrue(sort.java.isEnum)
        // Saved search keeps original order.
        val saved = SavedSearch(
            id = "s1",
            name = "q",
            query = "q",
            category = null,
            kind = SavedSearchKind.SEARCH,
            createdAtMs = 1L,
            cachedAtMs = 2L,
            cachedResults = results,
        )
        val decoded = SavedSearchPlanner.decode(
            SavedSearchPlanner.encode(listOf(saved)),
        )
        assertEquals(
            listOf(1, 0, 2),
            decoded.single().cachedResults
                .map { it.originalIndex },
        )
    }

    // Core 8: smart playlist rules.
    @Test
    fun smartRulesTimeAndDuration() {
        val now = 1_700_000_000_000L
        val day = 86_400_000L
        val fresh = song(
            1, durationSec = 200, dateAdded = now - day,
            lastPlayedAt = null,
        )
        val old = song(
            2, durationSec = 900, dateAdded = now - 90 * day,
            lastPlayedAt = now - day,
        )
        val unknownDur = song(
            3, durationSec = 0, dateAdded = now,
        )
        val rules = SmartPlaylistRuleSet(
            maxDurationSec = 300,
            addedWithinDays = 7,
            notPlayedWithinDays = 30,
        )
        assertTrue(
            SmartPlaylistRules.matches(fresh, rules, now),
        )
        assertFalse(
            SmartPlaylistRules.matches(old, rules, now),
        )
        assertFalse(
            SmartPlaylistRules.matches(
                unknownDur,
                SmartPlaylistRuleSet(maxDurationSec = 300),
                now,
            ),
        )
        // Category isolation even under ANY.
        val naat = fresh.copy(category = "NAAT")
        assertFalse(
            SmartPlaylistRules.matches(
                naat,
                rules.copy(match = SmartRuleMatch.ANY),
                now,
            ),
        )
        // 17-field round-trip; legacy 14-field nulls.
        val playlist = SmartPlaylist(
            id = "smart-1",
            name = "Fresh",
            rules = rules,
            createdAtMs = now,
            updatedAtMs = now,
        )
        val decoded = SmartPlaylistRules.decode(
            SmartPlaylistRules.encode(listOf(playlist)),
        ).single()
        assertEquals(300, decoded.rules.maxDurationSec)
        assertEquals(7, decoded.rules.addedWithinDays)
        assertEquals(30, decoded.rules.notPlayedWithinDays)
        val legacy = listOf(
            "smart-2", "Old", "SONGS", "ALL", "Artist",
            "", "", "", "", "ANY", "", "", "1", "2",
        ).joinToString("\t")
        val legacyDecoded = SmartPlaylistRules
            .decode(legacy).single()
        assertEquals(null, legacyDecoded.rules.maxDurationSec)
        assertEquals(null, legacyDecoded.rules.addedWithinDays)
        assertEquals(
            null,
            legacyDecoded.rules.notPlayedWithinDays,
        )
    }

    // Core 9: mini Previous + speed chip.
    @Test
    fun miniPreviousAndSpeedCycle() {
        assertEquals(1.25f, AudioFxPolicy.nextMusicSpeed(1f))
        // v4.54 hotfix: chip wraps 2x -> 1x, never slow.
        assertEquals(1f, AudioFxPolicy.nextMusicSpeed(2f))
        assertEquals(1.25f, AudioFxPolicy.nextMusicSpeed(
            Float.NaN,
        ))
        val components = mainSource("ui/Components.kt")
        assertTrue(components.contains("SkipPrevious"))
        assertTrue(components.contains("onPrevious"))
        val main = mainSource("MainActivity.kt")
        assertTrue(main.contains("setSpeedForCategory("))
        assertTrue(main.contains("nextMusicSpeed("))
    }

    // Core 10: Roman-Urdu batch A converted.
    @Test
    fun batchAStringsUrduScript() {
        val ur = source(
            "src/main/res/values-ur/strings.xml",
        )
        val prefixes = listOf(
            "radio_", "pc_", "batch_", "playlist_",
            "queued_", "share_", "notif_", "download_",
            "downloads_",
        )
        val entries = Regex(
            "<string name=\"([^\"]+)\">(.*?)</string>",
            RegexOption.DOT_MATCHES_ALL,
        ).findAll(ur).associate {
            it.groupValues[1] to it.groupValues[2]
        }
        val properNouns = setOf(
            "downloads_owner_youtube",
            "downloads_owner_facebook",
            "downloads_owner_tiktok",
            "batch_preview_counts",
            // Format-only, no words to translate.
            "pc_storage_show",
        )
        val romanOnly = entries.filter { (key, value) ->
            prefixes.any { key.startsWith(it) } &&
                key !in properNouns &&
                value.any { it in 'A'..'Z' || it in 'a'..'z' } &&
                value.none { it.code in 0x0600..0x06FF }
        }
        assertTrue(
            "roman-only left: ${romanOnly.keys}",
            romanOnly.isEmpty(),
        )
    }

    // Enhancement 1: Browse YEAR.
    @Test
    fun browseYearNewestFirstUnknownLast() {
        val songs = listOf(
            song(1, releaseYear = 2020),
            song(2, releaseYear = null),
            song(3, releaseYear = 2024),
            song(4, releaseYear = 2024),
        )
        val groups = LibraryBrowseLogic.groups(
            songs, LibraryBrowseDimension.YEAR,
        )
        assertEquals(
            listOf("2024", "2020", ""),
            groups.map { it.key },
        )
        assertEquals(2, groups.first().songCount)
    }

    // Enhancement 2: formatViews Urdu.
    @Test
    fun formatViewsUrduUnits() {
        assertEquals("999", formatViews(999, urdu = true))
        assertEquals(
            "50 ہزار",
            formatViews(50_000, urdu = true),
        )
        assertEquals(
            "8.5 لاکھ",
            formatViews(850_000, urdu = true),
        )
        assertEquals(
            "14 لاکھ",
            formatViews(1_400_000, urdu = true),
        )
        assertEquals(
            "35 کروڑ",
            formatViews(350_000_000, urdu = true),
        )
        assertEquals("850K", formatViews(850_000, urdu = false))
    }

    // Enhancement 3: diagnostics keyState.
    @Test
    fun diagnosticsKeyStateTruth() {
        assertEquals(
            DiagnosticsReport.AiKeyState.MISSING,
            DiagnosticsReport.AiCounts().keyState,
        )
        val report = mainSource(
            "diagnostics/DiagnosticsReport.kt",
        )
        assertTrue(report.contains("AiKeyState.UNREADABLE"))
        assertTrue(report.contains("key state: "))
        val screen = mainSource("ui/DiagnosticsScreen.kt")
        assertTrue(screen.contains(".keyState()"))
        assertFalse(screen.contains("hasKey()"))
    }

    // Enhancement 4: AiIndex deadline.
    @Test
    fun aiIndexDeadlineMath() {
        assertEquals(20_000L, AiIndexPolicy.FETCH_DEADLINE_MS)
        assertEquals(
            5_000L,
            AiIndexPolicy.remainingMs(10_000L, 5_000L),
        )
        assertEquals(
            0L,
            AiIndexPolicy.remainingMs(10_000L, 12_000L),
        )
        assertEquals(
            3_000,
            AiIndexPolicy.cappedTimeoutMs(
                10_000, 8_000L, 5_000L,
            ),
        )
        val index = mainSource("ai/AiIndex.kt")
        assertTrue(index.contains("deadlineMs"))
        assertTrue(index.contains("return@withContext cached()"))
    }

    // Enhancement 5: caption deadline.
    @Test
    fun captionDeadlineMathAndWiring() {
        assertEquals(
            180_000L,
            PodcastUrduPolicy.CAPTION_DEADLINE_MS,
        )
        assertEquals(
            30_000L,
            PodcastUrduPolicy.captionClientTimeoutMs(
                90_000L, 100_000L, 70_000L,
            ),
        )
        assertEquals(
            0L,
            PodcastUrduPolicy.captionRemainingMs(
                100_000L, 120_000L,
            ),
        )
        val fetcher = mainSource(
            "podcast/PodcastCaptionFetcher.kt",
        )
        assertTrue(
            fetcher.contains(
                "return CaptionFetchResult.Failed(\"timeout\")",
            ),
        )
        assertTrue(fetcher.contains("staleCache"))
    }
}
