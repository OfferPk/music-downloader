package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.GeminiGeneratePolicy
import com.offerpk.musicdownloader.ai.GeminiPodcastClient
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.download.PodcastStallPolicy
import com.offerpk.musicdownloader.download.WifiOnlyGate
import com.offerpk.musicdownloader.playback.RadioBrowser
import com.offerpk.musicdownloader.playback.RadioBrowseQuery
import com.offerpk.musicdownloader.playback.RadioStation
import com.offerpk.musicdownloader.search.SavedSearchPlanner
import com.offerpk.musicdownloader.ui.ResponsiveLayout
import com.offerpk.musicdownloader.update.UpdateDownloadPolicy
import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** v4.31 asal gaps: Core 10 + 5 enhancements. */
class AsalGapsV431Test {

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

    @Test
    fun sharedRetryRoutesToSharedPath() {
        assertTrue(
            WifiOnlyGate.isSharedAudioUrl(
                "https://www.instagram.com/reel/abc/",
            ),
        )
        assertFalse(
            WifiOnlyGate.isSharedAudioUrl(
                "https://www.youtube.com/watch?v=abc123456",
            ),
        )
        val main = mainSource("MainActivity.kt")
        assertTrue(main.contains("downloadSharedAudio("))
        assertTrue(main.contains("isSharedAudioUrl(job.url)"))
    }

    @Test
    fun playlistGateRecheckAndHeldRemaining() {
        val engine = mainSource("download/DownloadEngine.kt")
        assertTrue(engine.contains("playlistGateBlock()"))
        assertTrue(engine.contains("explicitGateOverride"))
        assertTrue(engine.contains("gateHeldFrom"))
        assertTrue(engine.contains("saveHeldLink("))
    }

    @Test
    fun podcastStallBytesMovement() {
        // Percent fixed, bytes rising: not stalled.
        assertTrue(
            PodcastStallPolicy.moved(40, 1_000L, 40, 2_000L),
        )
        // Both fixed: no movement.
        assertFalse(
            PodcastStallPolicy.moved(40, 1_000L, 40, 1_000L),
        )
        assertTrue(
            PodcastStallPolicy.moved(40, 1_000L, 41, 1_000L),
        )
        val manager = mainSource(
            "download/PodcastDownloadManager.kt",
        )
        assertTrue(manager.contains("PodcastStallPolicy.moved("))
        assertTrue(manager.contains("episodesLock"))
        assertTrue(manager.contains("updateEpisodes"))
    }

    @Test
    fun updaterAutoResumeBudgetGate() {
        assertEquals(
            UpdateDownloadPolicy.LaunchResumeGate.WAIT_WIFI,
            UpdateDownloadPolicy.launchResumeGate(
                installing = false,
                wifiOnlyDownloads = false,
                metered = true,
                budgetPaused = true,
            ),
        )
        assertEquals(
            UpdateDownloadPolicy.LaunchResumeGate.RESUME,
            UpdateDownloadPolicy.launchResumeGate(
                installing = false,
                wifiOnlyDownloads = false,
                metered = true,
                budgetPaused = false,
            ),
        )
        val vm = mainSource("update/UpdateViewModel.kt")
        assertTrue(vm.contains("recordUpdateUsage("))
        assertTrue(vm.contains("budgetPaused = budgetPaused()"))
    }

    @Test
    fun usageResetAtStartNotSubmit() {
        val engine = mainSource("download/DownloadEngine.kt")
        // beginDownload + shared begin + playlist entry.
        assertTrue(
            engine.split("resetUsageTracker(OWNER)").size >= 4,
        )
        val fb = mainSource("download/FacebookVideoEngine.kt")
        val tt = mainSource("download/TikTokAudioEngine.kt")
        assertTrue(fb.contains("if (attempt == 0)"))
        assertTrue(tt.contains("resetUsageTracker(OWNER)"))
    }

    @Test
    fun geminiBackoffLifecycle() {
        assertEquals(
            0L,
            GeminiGeneratePolicy.backoffMinutesLeft(1_000L, 2_000L),
        )
        assertEquals(
            1L,
            GeminiGeneratePolicy.backoffMinutesLeft(61_000L, 1_000L),
        )
        assertEquals(
            15L,
            GeminiGeneratePolicy.backoffMinutesLeft(
                1_000L + 15 * 60_000L, 1_000L,
            ),
        )
        GeminiPodcastClient.restoreRateLimit(
            System.currentTimeMillis() + 60_000L,
        )
        assertTrue(GeminiPodcastClient.rateLimitedUntilMs() > 0L)
        GeminiPodcastClient.clearRateLimit()
        assertEquals(0L, GeminiPodcastClient.rateLimitedUntilMs())
        val ai = mainSource("ai/PodcastAi.kt")
        assertTrue(ai.contains("noteRateLimited("))
        val app = mainSource("MusicApp.kt")
        assertTrue(app.contains("restoreRateLimit("))
        assertTrue(app.contains("geminiRateLimitedUntilMs"))
    }

    @Test
    fun radioHealOnlyDeadStreamErrors() {
        val station = RadioStation(
            uuid = "u1", name = "FM", country = "Pakistan",
            tags = "", language = "urdu",
            streamUrl = "https://example.com/stream",
            favicon = null, bitrate = 128, codec = "MP3",
            votes = 1,
        )
        // Network loss must not burn the heal.
        assertFalse(
            RadioBrowser.shouldHealFavourite(
                station, true, emptySet(), errorCode = 2001,
            ),
        )
        assertFalse(
            RadioBrowser.shouldHealFavourite(
                station, true, emptySet(), errorCode = 2002,
            ),
        )
        // Bad HTTP status heals.
        assertTrue(
            RadioBrowser.shouldHealFavourite(
                station, true, emptySet(), errorCode = 2004,
            ),
        )
        assertFalse(
            RadioBrowser.shouldHealFavourite(
                station, false, emptySet(), errorCode = 2004,
            ),
        )
    }

    @Test
    fun radioBrowseOverallDeadline() {
        var now = 0L
        var calls = 0
        try {
            RadioBrowser.fetchPage(
                RadioBrowseQuery(
                    countryCode = "PK", search = "fm",
                ),
                transport = {
                    calls++
                    now += 20_000L
                    throw IOException("slow mirror")
                },
                deadlineMs = 25_000L,
                nowMs = { now },
            )
            fail("expected IOException")
        } catch (expected: IOException) {
            // Bounded: deadline stops plan/mirror churn.
        }
        assertTrue(calls in 1..3)
    }

    @Test
    fun bookmarkDraftKeyedToTrack() {
        val panel = mainSource("ui/BookmarksPanel.kt")
        assertTrue(panel.contains("trackId: Long"))
        assertTrue(panel.contains("rememberSaveable(trackId)"))
        assertTrue(panel.contains("editorDirty()"))
        assertTrue(panel.contains("bookmarks_discard_title"))
        val nowPlaying = mainSource("ui/NowPlayingScreen.kt")
        assertTrue(nowPlaying.contains("trackId = song.id"))
    }

    @Test
    fun romanUrduClustersNowUrduScript() {
        val ur = source("src/main/res/values-ur/strings.xml")
        // err_/downloads_ clusters converted (v4.31).
        assertFalse(ur.contains("Downloader abhi start"))
        assertFalse(ur.contains("Dobara try karein"))
        assertTrue(ur.contains("ڈاؤن لوڈر ابھی شروع"))
        assertTrue(ur.contains("دوبارہ کوشش کریں"))
        assertTrue(ur.contains("ai_rate_paused"))
        assertTrue(ur.contains("lyrics_size_xlarge"))
    }

    @Test
    fun selectedNavLabelReadable() {
        val selected = ResponsiveLayout.selectedNavLabelSp(
            360, 1.0f,
        )
        val all = ResponsiveLayout.navLabelSp(360, 1.0f)
        assertTrue(selected > all)
        assertTrue(selected >= 9.5f)
        assertTrue(selected <= 11f)
    }

    @Test
    fun savedSearchUrduFoldIdentity() {
        val first = SavedSearchPlanner.save(
            emptyList(), "دل", ContentCategory.SONGS,
            nowMs = 1_000L,
        )
        // Arabic ي variant of the same words: one entry.
        val second = SavedSearchPlanner.save(
            first, "دل", ContentCategory.SONGS,
            nowMs = 2_000L,
        )
        assertEquals(1, second.size)
        val variant = SavedSearchPlanner.save(
            emptyList(), "نعت شريف", ContentCategory.NAAT,
            nowMs = 1_000L,
        )
        val same = SavedSearchPlanner.save(
            variant, "نعت شریف", ContentCategory.NAAT,
            nowMs = 2_000L,
        )
        assertEquals(1, same.size)
        // Different category stays separate (no mixing).
        val other = SavedSearchPlanner.save(
            same, "نعت شریف", ContentCategory.SONGS,
            nowMs = 3_000L,
        )
        assertEquals(2, other.size)
    }

    @Test
    fun autoBackupCancellationAndDedupeOrder() {
        val worker = mainSource("data/AutoBackupWorker.kt")
        assertTrue(worker.contains("CancellationException"))
        val permissionAt = worker.indexOf(
            "POST_NOTIFICATIONS",
        )
        val dedupeAt = worker.indexOf(
            "autoBackupLastNotifiedStatus = status.name",
        )
        assertTrue(permissionAt in 0 until dedupeAt)
    }

    @Test
    fun lyricsExtraLargeSize() {
        val sheet = mainSource("ui/LyricsSheet.kt")
        assertTrue(sheet.contains("lyrics_size_xlarge"))
        assertTrue(sheet.contains("to 24"))
        val settings = mainSource("data/SettingsStore.kt")
        assertTrue(settings.contains("14, 16, 20, 24"))
    }
}
