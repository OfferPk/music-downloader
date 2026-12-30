package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.ListeningDailyRecord
import com.offerpk.musicdownloader.data.ListeningLedgerPolicy
import com.offerpk.musicdownloader.ui.ListeningHistoryReportPolicy
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.55 slice C: listening history UI. Pure report
 * aggregation (top songs, category isolation, split
 * shares), the shared ledger window the card uses,
 * and source guards for placement + EN/UR parity.
 * The ledger types come from slice A; this slice
 * adds no version bump and touches no download,
 * updater, signing or library code.
 */
class ListeningHistoryV455SliceCTest {

    private fun record(
        epochDay: Long = 20_000L,
        songId: Long = 1L,
        category: ContentCategory = ContentCategory.SONGS,
        plays: Int = 1,
        listenedMs: Long = 60_000L,
        appMs: Long = 60_000L,
        carMs: Long = 0L,
        unknownMs: Long = 0L,
    ) = ListeningDailyRecord(
        epochDay = epochDay,
        songId = songId,
        videoId = "video$songId",
        category = category,
        plays = plays,
        listenedMs = listenedMs,
        appMs = appMs,
        carMs = carMs,
        unknownMs = unknownMs,
    )

    // ---- Top songs + category isolation ----

    @Test
    fun `top songs sum per song and rank by time`() {
        val records = listOf(
            record(songId = 1, plays = 2, listenedMs = 100_000),
            record(
                epochDay = 20_001, songId = 1,
                plays = 1, listenedMs = 50_000,
            ),
            record(songId = 2, plays = 9, listenedMs = 120_000),
            record(songId = 3, plays = 1, listenedMs = 120_000),
        )
        val top = ListeningHistoryReportPolicy.topSongs(
            records, ContentCategory.SONGS,
        )
        // Time first; the 120s tie breaks by plays.
        assertEquals(listOf(1L, 2L, 3L), top.map { it.songId })
        assertEquals(3L, top[0].plays)
        assertEquals(150_000L, top[0].listenedMs)
    }

    @Test
    fun `top songs never mix sections`() {
        val records = listOf(
            record(
                songId = 1, category = ContentCategory.SONGS,
                listenedMs = 10_000,
            ),
            record(
                songId = 2, category = ContentCategory.NAAT,
                listenedMs = 999_000,
            ),
            record(
                songId = 3,
                category = ContentCategory.QAWWALI,
                listenedMs = 888_000,
            ),
            // Same songId filed under another section
            // must not inflate this section's sum.
            record(
                songId = 1, category = ContentCategory.NAAT,
                plays = 50, listenedMs = 777_000,
            ),
        )
        val songs = ListeningHistoryReportPolicy.topSongs(
            records, ContentCategory.SONGS,
        )
        assertEquals(listOf(1L), songs.map { it.songId })
        assertEquals(1L, songs.single().plays)
        assertEquals(10_000L, songs.single().listenedMs)
        val naat = ListeningHistoryReportPolicy.bySong(
            records, ContentCategory.NAAT,
        )
        assertEquals(setOf(1L, 2L), naat.keys)
    }

    @Test
    fun `top limit and empty rows`() {
        val records = (1L..8L).map { id ->
            record(songId = id, listenedMs = id * 1_000)
        } + listOf(
            record(songId = 99, plays = 0, listenedMs = 0),
            record(songId = 98, plays = -3, listenedMs = -5),
        )
        val top = ListeningHistoryReportPolicy.topSongs(
            records, ContentCategory.SONGS,
        )
        assertEquals(5, top.size)
        assertEquals(
            listOf(8L, 7L, 6L, 5L, 4L), top.map { it.songId },
        )
        assertTrue(
            ListeningHistoryReportPolicy.topSongs(
                emptyList(), ContentCategory.SONGS,
            ).isEmpty(),
        )
        assertEquals(
            listOf(30, 60, 180),
            ListeningHistoryReportPolicy.PERIOD_DAYS,
        )
    }

    @Test
    fun `for song keeps own section only`() {
        val records = listOf(
            record(songId = 1, category = ContentCategory.SONGS),
            record(songId = 1, category = ContentCategory.NAAT),
            record(songId = 2, category = ContentCategory.SONGS),
        )
        assertEquals(
            1,
            ListeningHistoryReportPolicy.forSong(
                records, 1L, ContentCategory.SONGS,
            ).size,
        )
        // Unknown section: the song's own rows only,
        // never another song's.
        val unknown = ListeningHistoryReportPolicy.forSong(
            records, 1L, null,
        )
        assertEquals(2, unknown.size)
        assertTrue(unknown.all { it.songId == 1L })
    }

    // ---- Split shares ----

    @Test
    fun `split fractions and percents stay honest`() {
        assertEquals(
            listOf(0f, 0f, 0f),
            ListeningHistoryReportPolicy
                .splitFractions(0, 0, 0),
        )
        assertEquals(
            listOf(0, 0, 0),
            ListeningHistoryReportPolicy
                .splitPercents(0, 0, 0),
        )
        val fractions = ListeningHistoryReportPolicy
            .splitFractions(75_000, 25_000, 0)
        assertEquals(0.75f, fractions[0], 0.001f)
        assertEquals(0.25f, fractions[1], 0.001f)
        assertEquals(0f, fractions[2], 0.001f)
        // Largest remainder: thirds add to exactly 100.
        val thirds = ListeningHistoryReportPolicy
            .splitPercents(1_000, 1_000, 1_000)
        assertEquals(100, thirds.sum())
        assertTrue(thirds.all { it in 33..34 })
        // Negatives clamp, never a negative share.
        assertEquals(
            listOf(100, 0, 0),
            ListeningHistoryReportPolicy
                .splitPercents(10_000, -5_000, 0),
        )
    }

    // ---- Shared ledger window (slice A policy) ----

    @Test
    fun `window keeps last days of one section`() {
        val today = 20_000L
        val records = listOf(
            record(epochDay = today, songId = 1),
            record(epochDay = today - 29, songId = 2),
            record(epochDay = today - 30, songId = 3),
            record(epochDay = today - 179, songId = 4),
            record(
                epochDay = today, songId = 5,
                category = ContentCategory.NAAT,
            ),
        )
        val month = ListeningLedgerPolicy.window(
            records, today, 30, ContentCategory.SONGS,
        )
        assertEquals(
            setOf(1L, 2L), month.map { it.songId }.toSet(),
        )
        val sixMonths = ListeningLedgerPolicy.window(
            records, today, 180, ContentCategory.SONGS,
        )
        assertEquals(
            setOf(1L, 2L, 3L, 4L),
            sixMonths.map { it.songId }.toSet(),
        )
        // Totals over the window: plays and active
        // days come from the same selected rows.
        val totals = ListeningLedgerPolicy.totals(month)
        assertEquals(2L, totals.plays.toLong())
        assertEquals(2L, totals.activeDays.toLong())
        assertEquals(120_000L, totals.listenedMs)
    }

    // ---- Source guards ----

    private fun sourceFile(relative: String): File {
        var dir: File? = File(".").absoluteFile
        repeat(10) {
            val base = dir ?: return@repeat
            for (candidate in listOf(
                File(base, relative),
                File(base, "app/$relative"),
            )) {
                if (candidate.isFile) return candidate
            }
            dir = base.parentFile
        }
        error("source not found: $relative")
    }

    private fun mainSource(name: String): String =
        sourceFile(
            "src/main/java/com/offerpk/musicdownloader/ui/$name",
        ).readText()

    @Test
    fun `report sits between stats and goals`() {
        val library = mainSource("LibraryScreen.kt")
        val stats = library.indexOf("\"smart-stats\"")
        val history = library.indexOf("\"listening-history\"")
        val goals = library.indexOf("\"listening-goals\"")
        assertTrue(stats in 0 until history)
        assertTrue(history in 0 until goals)
        // Row meta only on Most / Recently.
        assertTrue(library.contains("listeningMeta = if ("))
        assertTrue(library.contains("MOST_PLAYED"))
        assertTrue(library.contains("RECENTLY_PLAYED"))
    }

    @Test
    fun `no new now playing or car report surface`() {
        // Slice C adds nothing to Now Playing or the
        // car screen: no history card, no new button.
        for (name in listOf(
            "NowPlayingScreen.kt", "CarModeScreen.kt",
        )) {
            val text = mainSource(name)
            assertTrue(
                name,
                !text.contains("ListeningHistoryCard") &&
                    !text.contains(".history_title"),
            )
        }
        // Song Info rows hide at zero (null value).
        val components = mainSource("Components.kt")
        assertTrue(
            components.contains(
                "song_info_field_listened_total",
            ),
        )
        assertTrue(components.contains("getDateTimeInstance"))
    }

    @Test
    fun `new strings exist in english and urdu`() {
        val keys = listOf(
            "history_title", "history_period_1m",
            "history_period_2m", "history_period_6m",
            "history_loading", "history_empty",
            "history_total", "history_plays_days",
            "history_top_title", "history_top_meta",
            "history_split_title", "history_app",
            "history_car", "history_unknown",
            "history_honest_note",
            "song_info_field_listened_total",
            "song_info_field_listened_app",
            "song_info_field_listened_car",
            "song_info_field_listened_unknown",
        )
        val en = sourceFile(
            "src/main/res/values/strings.xml",
        ).readText()
        val ur = sourceFile(
            "src/main/res/values-ur/strings.xml",
        ).readText()
        for (key in keys) {
            assertTrue("en $key", en.contains("name=\"$key\""))
            assertTrue("ur $key", ur.contains("name=\"$key\""))
        }
        // Urdu values carry Urdu script, Latin digits.
        val urduLine = ur.lines().first {
            it.contains("name=\"history_period_1m\"")
        }
        assertTrue(urduLine.contains("1 مہینہ"))
    }
}
