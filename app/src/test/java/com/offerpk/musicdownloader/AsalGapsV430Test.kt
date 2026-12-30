package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.GeminiGenerateOutcome
import com.offerpk.musicdownloader.ai.GeminiGeneratePolicy
import com.offerpk.musicdownloader.data.AutoBackupNotifyPolicy
import com.offerpk.musicdownloader.data.AutoBackupStatus
import com.offerpk.musicdownloader.data.LyricsAlternateLanguage
import com.offerpk.musicdownloader.download.DownloadDataSaver
import com.offerpk.musicdownloader.download.HttpsRedirectPolicy
import com.offerpk.musicdownloader.download.PodcastStallPolicy
import com.offerpk.musicdownloader.playback.RadioBrowser
import com.offerpk.musicdownloader.playback.RadioStation
import com.offerpk.musicdownloader.search.SearchResultsPolicy
import com.offerpk.musicdownloader.update.UpdateChecker
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v4.30 asal gaps: Core 10 + 5 enhancements. */
class AsalGapsV430Test {

    private fun source(path: String): String {
        val candidates = listOf(
            File(path),
            File("app/$path"),
            File("../app/$path"),
        )
        return candidates.firstOrNull { it.exists() }?.readText()
            ?: error("missing source $path")
    }

    @Test
    fun `podcast stall watchdog fails hung episode`() {
        assertFalse(
            PodcastStallPolicy.isStalled(1_000L, 1_000L),
        )
        assertFalse(
            PodcastStallPolicy.isStalled(
                1_000L,
                1_000L + PodcastStallPolicy.STALL_TIMEOUT_MS - 1,
            ),
        )
        assertTrue(
            PodcastStallPolicy.isStalled(
                1_000L,
                1_000L + PodcastStallPolicy.STALL_TIMEOUT_MS,
            ),
        )
        assertFalse(PodcastStallPolicy.isStalled(0L, Long.MAX_VALUE))
        val manager = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "download/PodcastDownloadManager.kt",
        )
        assertTrue(manager.contains("startStallWatchdog"))
        assertTrue(manager.contains("pc_episode_stalled"))
        assertTrue(manager.contains("markFailed"))
    }

    @Test
    fun `cookie import reads outside lock and runs on IO`() {
        val store = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "download/CookieStore.kt",
        )
        assertTrue(store.contains("importGeneration"))
        assertTrue(
            store.indexOf("openInputStream") <
                store.indexOf("return synchronized(lock)"),
        )
        val engine = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "download/DownloadEngine.kt",
        )
        assertTrue(engine.contains("importCookiesAsync"))
        assertTrue(engine.contains("clearCookiesAsync"))
        assertTrue(engine.contains("refreshCookieSummaryAsync"))
        val screen = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "ui/DownloadScreen.kt",
        )
        assertTrue(screen.contains("importCookiesAsync"))
        assertFalse(screen.contains("viewModel.importCookies("))
        assertFalse(screen.contains("viewModel.clearCookies()"))
    }

    @Test
    fun `updater check has overall deadline and cancel`() {
        assertEquals(
            5_000L, UpdateChecker.remainingMs(10_000L, 5_000L),
        )
        assertTrue(UpdateChecker.deadlineExceeded(10_000L, 10_000L))
        assertFalse(UpdateChecker.deadlineExceeded(10_000L, 9_999L))
        assertTrue(UpdateChecker.CHECK_DEADLINE_MS in 10_000L..60_000L)
        val checker = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "update/UpdateChecker.kt",
        )
        assertTrue(checker.contains("deadlineExceeded("))
        val vm = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "update/UpdateViewModel.kt",
        )
        assertTrue(vm.contains("checkJob?.cancel()"))
    }

    @Test
    fun `gemini generate status and backoff`() {
        assertEquals(
            GeminiGenerateOutcome.RATE_LIMITED,
            GeminiGeneratePolicy.outcomeForHttpCode(429),
        )
        // v4.50 Enh 3: a bare 401 with no
        // API_KEY_INVALID reason is not an invalid
        // key any more.
        assertEquals(
            GeminiGenerateOutcome.REQUEST_REFUSED,
            GeminiGeneratePolicy.outcomeForHttpCode(401),
        )
        assertEquals(
            GeminiGenerateOutcome.MODEL_NOT_FOUND,
            GeminiGeneratePolicy.outcomeForHttpCode(404),
        )
        assertEquals(
            GeminiGeneratePolicy.DEFAULT_BACKOFF_MS,
            GeminiGeneratePolicy.backoffMs(null),
        )
        assertEquals(
            GeminiGeneratePolicy.DEFAULT_BACKOFF_MS,
            GeminiGeneratePolicy.backoffMs("junk"),
        )
        assertEquals(
            120_000L, GeminiGeneratePolicy.backoffMs("120"),
        )
        assertEquals(
            GeminiGeneratePolicy.MAX_BACKOFF_MS,
            GeminiGeneratePolicy.backoffMs("99999999"),
        )
        assertTrue(GeminiGeneratePolicy.inBackoff(2_000L, 1_000L))
        assertFalse(GeminiGeneratePolicy.inBackoff(1_000L, 1_000L))
        val client = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "ai/PodcastAi.kt",
        )
        assertTrue(client.contains("lastGenerateOutcome"))
        assertTrue(client.contains("Retry-After"))
        assertTrue(client.contains("DEADLINE_MS"))
    }

    @Test
    fun `redirect policy only safe https hops`() {
        assertTrue(HttpsRedirectPolicy.isRedirect(302))
        assertFalse(HttpsRedirectPolicy.isRedirect(200))
        assertEquals(
            "https://example.com/b",
            HttpsRedirectPolicy.nextUrl(
                "https://example.com/a", "/b",
            ),
        )
        assertNull(
            HttpsRedirectPolicy.nextUrl(
                "https://example.com/a",
                "http://example.com/b",
            ),
        )
        assertNull(
            HttpsRedirectPolicy.nextUrl(
                "https://example.com/a",
                "https://127.0.0.1/b",
            ),
        )
        assertNull(
            HttpsRedirectPolicy.nextUrl(
                "https://example.com/a",
                "https://user@example.com/b",
            ),
        )
        assertNull(
            HttpsRedirectPolicy.nextUrl(
                "https://example.com/a", null,
            ),
        )
        val index = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "ai/AiIndex.kt",
        )
        assertTrue(index.contains("instanceFollowRedirects = false"))
        val radio = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "playback/RadioBrowser.kt",
        )
        assertTrue(radio.contains("instanceFollowRedirects = false"))
    }

    @Test
    fun `lyrics bookmarks eq widget urdu is script`() {
        val ur = source("src/main/res/values-ur/strings.xml")
        val en = source("src/main/res/values/strings.xml")
        fun names(text: String): List<String> =
            Regex("""<string name="([^"]+)">""")
                .findAll(text).map { it.groupValues[1] }.toList()
        assertEquals(names(en).sorted(), names(ur).sorted())
        val arabic = Regex("[\\u0600-\\u06FF]")
        val entries = Regex(
            """<string name="([^"]+)">(.*?)</string>""",
            RegexOption.DOT_MATCHES_ALL,
        ).findAll(ur)
        val romanOnly = entries.filter { match ->
            val name = match.groupValues[1]
            (name.startsWith("lyrics_") ||
                name.startsWith("bookmarks_") ||
                name.startsWith("eq_") ||
                name.startsWith("widget_")) &&
                !arabic.containsMatchIn(match.groupValues[2])
        }.map { it.groupValues[1] }.toList()
        assertEquals(emptyList<String>(), romanOnly)
        // Category-wrong wording is gone from these groups.
        assertFalse(ur.contains("Is gaane ke lyrics"))
        assertFalse(ur.contains("Sab gaano"))
    }

    @Test
    fun `bookmark delete asks first and draft survives`() {
        val panel = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "ui/BookmarksPanel.kt",
        )
        assertTrue(panel.contains("bookmarks_delete_title"))
        assertTrue(panel.contains("deleteTargetId = bookmark.id"))
        assertFalse(
            panel.contains("onClick = { onDeleteBookmark(bookmark) }"),
        )
        assertTrue(panel.contains("var adding by rememberSaveable"))
        assertTrue(panel.contains("var editingId by rememberSaveable"))
        assertTrue(panel.contains("hasDraft"))
    }

    @Test
    fun `search stale results are labelled`() {
        assertTrue(
            SearchResultsPolicy.isStaleResults("dil", "dil se"),
        )
        assertFalse(
            SearchResultsPolicy.isStaleResults("Dil", " dil "),
        )
        assertFalse(
            SearchResultsPolicy.isStaleResults("", "dil"),
        )
        val screen = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "ui/SearchScreen.kt",
        )
        assertTrue(screen.contains("search_stale_results"))
        assertTrue(screen.contains("isStaleResults"))
    }

    @Test
    fun `lyrics alternate urdu script option`() {
        assertEquals(
            LyricsAlternateLanguage.URDU_SCRIPT,
            LyricsAlternateLanguage.fromTag("ur-Arab"),
        )
        assertEquals(
            LyricsAlternateLanguage.URDU_SCRIPT,
            LyricsAlternateLanguage.fromTag("ur"),
        )
        assertEquals(
            LyricsAlternateLanguage.ROMAN_URDU,
            LyricsAlternateLanguage.fromTag("ur-Latn"),
        )
        assertEquals(
            LyricsAlternateLanguage.ENGLISH,
            LyricsAlternateLanguage.fromTag("nonsense"),
        )
        assertEquals(
            LyricsAlternateLanguage.URDU_SCRIPT,
            LyricsAlternateLanguage
                .defaultForUiLanguage("ur-Arab-PK"),
        )
        assertEquals(
            LyricsAlternateLanguage.ROMAN_URDU,
            LyricsAlternateLanguage.defaultForUiLanguage("ur"),
        )
        val sheet = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "ui/LyricsSheet.kt",
        )
        assertTrue(
            sheet.contains(
                "lyrics_alternate_language_urdu_script",
            ),
        )
    }

    @Test
    fun `lyrics font size persisted`() {
        val settings = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "data/SettingsStore.kt",
        )
        assertTrue(settings.contains("lyricsFontSizeSp"))
        val sheet = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "ui/LyricsSheet.kt",
        )
        assertTrue(sheet.contains("settings.lyricsFontSizeSp = size"))
        assertTrue(
            sheet.contains("mutableStateOf(settings.lyricsFontSizeSp)"),
        )
    }

    @Test
    fun `auto backup notify only final failures`() {
        val now = 100L * AutoBackupNotifyPolicy.DEDUPE_MS
        assertTrue(
            AutoBackupNotifyPolicy.shouldNotify(
                AutoBackupStatus.PERMISSION_LOST, 0, 3, "", 0L, now,
            ),
        )
        assertFalse(
            AutoBackupNotifyPolicy.shouldNotify(
                AutoBackupStatus.FAILED, 1, 3, "", 0L, now,
            ),
        )
        assertTrue(
            AutoBackupNotifyPolicy.shouldNotify(
                AutoBackupStatus.FAILED, 3, 3, "", 0L, now,
            ),
        )
        assertFalse(
            AutoBackupNotifyPolicy.shouldNotify(
                AutoBackupStatus.SUCCESS, 3, 3, "", 0L, now,
            ),
        )
        assertFalse(
            AutoBackupNotifyPolicy.shouldNotify(
                AutoBackupStatus.PERMISSION_LOST, 0, 3,
                "PERMISSION_LOST", now - 1_000L, now,
            ),
        )
        assertTrue(
            AutoBackupNotifyPolicy.shouldNotify(
                AutoBackupStatus.PERMISSION_LOST, 0, 3,
                "PERMISSION_LOST",
                now - AutoBackupNotifyPolicy.DEDUPE_MS, now,
            ),
        )
        val worker = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "data/AutoBackupWorker.kt",
        )
        assertTrue(worker.contains("notifyFailureIfDue"))
    }

    @Test
    fun `data saver final flush counts tail only`() {
        assertEquals(
            300L, DownloadDataSaver.finalFlushDelta(700L, 1_000L),
        )
        assertEquals(
            0L, DownloadDataSaver.finalFlushDelta(1_000L, 700L),
        )
        assertEquals(
            0L, DownloadDataSaver.finalFlushDelta(null, 1_000L),
        )
        val engine = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "download/DownloadEngine.kt",
        )
        assertTrue(engine.contains("fun flushUsage"))
        assertTrue(engine.contains("flushUsage(OWNER, audioFile.length())"))
        assertTrue(
            engine.contains("flushUsage(PODCAST_OWNER, audioFile.length())"),
        )
    }

    @Test
    fun `radio favourite heal once per dead url`() {
        val station = RadioStation(
            uuid = "abc-123",
            name = "Station",
            country = "PK",
            tags = "",
            language = "urdu",
            streamUrl = "https://example.com/dead",
            favicon = null,
            bitrate = 64,
            codec = "MP3",
            votes = 1,
        )
        assertTrue(
            RadioBrowser.shouldHealFavourite(
                station, isFavourite = true, emptySet(),
            ),
        )
        assertFalse(
            RadioBrowser.shouldHealFavourite(
                station, isFavourite = false, emptySet(),
            ),
        )
        val key = RadioBrowser.healAttemptKey(station)!!
        assertFalse(
            RadioBrowser.shouldHealFavourite(
                station, isFavourite = true, setOf(key),
            ),
        )
        assertNull(
            RadioBrowser.healAttemptKey(station.copy(uuid = "")),
        )
        val healed = RadioBrowser.fetchByUuid("abc-123") { url ->
            assertTrue(url.contains("/byuuid/abc-123"))
            """[{"stationuuid":"abc-123","name":"Station",""" +
                """"url_resolved":"https://example.com/live"}]"""
        }
        assertEquals("https://example.com/live", healed?.streamUrl)
        assertNull(RadioBrowser.fetchByUuid("../evil") { "[]" })
        // v4.38: the heal moved from the radio screen
        // into PlaybackService so a background favourite
        // heals too; the screen must not race it.
        val screen = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "ui/ToolsStudioNewScreens.kt",
        )
        assertFalse(screen.contains("shouldHealFavourite"))
        assertFalse(screen.contains("fetchByUuid"))
        val service = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "playback/PlaybackService.kt",
        )
        assertTrue(service.contains("shouldHealStation"))
        assertTrue(service.contains("fetchByUuid"))
    }
}
