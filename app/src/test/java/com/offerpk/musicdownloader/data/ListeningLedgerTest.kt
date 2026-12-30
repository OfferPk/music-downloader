package com.offerpk.musicdownloader.data

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Listening ledger (v4.55 slice A): per-song, per-day,
 * per-section plays + listened ms split app/car/unknown.
 * Sections never merge, corrupt rows drop instead of
 * broadening, history prunes at the keep window, and the
 * store stays phone-only (noBackup, never in backup).
 */
class ListeningLedgerTest {

    private val today = 20_000L
    private val songs = ContentCategory.SONGS
    private val naat = ContentCategory.NAAT
    private val qawwali = ContentCategory.QAWWALI

    private fun row(
        day: Long = today,
        songId: Long = 7L,
        videoId: String = "vid7",
        category: ContentCategory = songs,
        plays: Int = 0,
        listenedMs: Long = 0L,
        appMs: Long = 0L,
        carMs: Long = 0L,
        unknownMs: Long = 0L,
    ) = ListeningDailyRecord(
        epochDay = day,
        songId = songId,
        videoId = videoId,
        category = category,
        plays = plays,
        listenedMs = listenedMs,
        appMs = appMs,
        carMs = carMs,
        unknownMs = unknownMs,
    )

    @Test fun sameDaySameSongMergesPlayAndListened() {
        var records = ListeningLedgerPolicy.addPlay(
            emptyList(), today, 7L, "vid7", songs,
        )
        records = ListeningLedgerPolicy.addPlay(
            records, today, 7L, "vid7", songs,
        )
        records = ListeningLedgerPolicy.addListened(
            records, today, 7L, "vid7", songs,
            90_500L, ListeningSource.APP,
        )
        assertEquals(1, records.size)
        val only = records.single()
        assertEquals(2, only.plays)
        assertEquals(90_500L, only.listenedMs)
        assertEquals(90_500L, only.appMs)
        assertEquals(0L, only.carMs)
        assertEquals(0L, only.unknownMs)
    }

    @Test fun categorySongVideoAndDayStaySeparateRows() {
        var records = emptyList<ListeningDailyRecord>()
        records = ListeningLedgerPolicy.addPlay(
            records, today, 7L, "vid7", songs,
        )
        // Same song, another section: never one blended row.
        records = ListeningLedgerPolicy.addPlay(
            records, today, 7L, "vid7", naat,
        )
        records = ListeningLedgerPolicy.addPlay(
            records, today, 7L, "vid7", qawwali,
        )
        // Same section, another song / another video / day.
        records = ListeningLedgerPolicy.addPlay(
            records, today, 8L, "vid8", songs,
        )
        records = ListeningLedgerPolicy.addPlay(
            records, today, 7L, "vid7b", songs,
        )
        records = ListeningLedgerPolicy.addPlay(
            records, today - 1, 7L, "vid7", songs,
        )
        assertEquals(6, records.size)
        assertTrue(records.all { it.plays == 1 })
        // Section windows count only their own section.
        assertEquals(
            1,
            ListeningLedgerPolicy
                .window(records, today, 30, naat).size,
        )
        assertEquals(
            4,
            ListeningLedgerPolicy
                .window(records, today, 30, songs).size,
        )
    }

    @Test fun sourceSplitAppCarUnknownAndInvariant() {
        var records = emptyList<ListeningDailyRecord>()
        records = ListeningLedgerPolicy.addListened(
            records, today, 7L, "vid7", songs,
            60_000L, ListeningSource.APP,
        )
        records = ListeningLedgerPolicy.addListened(
            records, today, 7L, "vid7", songs,
            30_000L, ListeningSource.CAR,
        )
        records = ListeningLedgerPolicy.addListened(
            records, today, 7L, "vid7", songs,
            5_000L, ListeningSource.UNKNOWN,
        )
        val only = records.single()
        assertEquals(95_000L, only.listenedMs)
        assertEquals(60_000L, only.appMs)
        assertEquals(30_000L, only.carMs)
        assertEquals(5_000L, only.unknownMs)
        assertEquals(
            only.listenedMs,
            only.appMs + only.carMs + only.unknownMs,
        )
    }

    @Test fun unattributedTimeReadsUnknownNeverAppOrCar() {
        // Legacy/corrupt split: total with no bucket.
        val decoded = ListeningLedgerPolicy.decode(
            "$today\t7\tvid7\tSONGS\t1\t10000\t3000\t0\t0",
            today,
        )
        val only = decoded.single()
        assertEquals(10_000L, only.listenedMs)
        assertEquals(3_000L, only.appMs)
        assertEquals(0L, only.carMs)
        assertEquals(7_000L, only.unknownMs)
        // Buckets above the stated total raise the total.
        val raised = ListeningLedgerPolicy.decode(
            "$today\t7\tvid7\tSONGS\t1\t1000\t3000\t0\t0",
            today,
        ).single()
        assertEquals(3_000L, raised.listenedMs)
        assertEquals(3_000L, raised.appMs)
    }

    @Test fun window30_60_180BoundariesAndFutureExcluded() {
        val offsets = listOf(
            0L, 29L, 30L, 59L, 60L, 179L, 180L,
        )
        val records = offsets.map { offset ->
            row(day = today - offset, plays = 1)
        } + row(day = today + 1, plays = 1)
        assertEquals(
            2,
            ListeningLedgerPolicy
                .window(records, today, 30).size,
        )
        assertEquals(
            4,
            ListeningLedgerPolicy
                .window(records, today, 60).size,
        )
        assertEquals(
            6,
            ListeningLedgerPolicy
                .window(records, today, 180).size,
        )
        assertTrue(
            ListeningLedgerPolicy
                .window(records, today, 0).isEmpty(),
        )
        assertTrue(
            ListeningLedgerPolicy
                .window(records, today, -5).isEmpty(),
        )
    }

    @Test fun pruneKeeps400DaysDropsOlder() {
        val records = listOf(
            row(day = today - ListeningLedgerPolicy.KEEP_DAYS),
            row(
                day = today -
                    ListeningLedgerPolicy.KEEP_DAYS - 1,
            ),
            row(day = today),
        )
        val encoded = ListeningLedgerPolicy.encode(
            records, today,
        )
        val decoded = ListeningLedgerPolicy.decode(
            encoded, today,
        )
        assertEquals(
            listOf(
                today - ListeningLedgerPolicy.KEEP_DAYS,
                today,
            ),
            decoded.map { it.epochDay },
        )
        // Adding a play today prunes the same way.
        val added = ListeningLedgerPolicy.addPlay(
            records, today, 9L, "vid9", songs,
        )
        assertTrue(
            added.none {
                it.epochDay <
                    today - ListeningLedgerPolicy.KEEP_DAYS
            },
        )
    }

    @Test fun encodeDecodeRoundTrip() {
        val records = listOf(
            row(
                plays = 3, listenedMs = 95_000L,
                appMs = 60_000L, carMs = 30_000L,
                unknownMs = 5_000L,
            ),
            row(
                day = today - 2, songId = 8L, videoId = "",
                category = naat, plays = 1,
            ),
        )
        val decoded = ListeningLedgerPolicy.decode(
            ListeningLedgerPolicy.encode(records, today),
            today,
        )
        assertEquals(
            records.sortedBy { it.epochDay }, decoded,
        )
    }

    @Test fun decodeSkipsCorruptLinesAndMergesDuplicates() {
        val text = listOf(
            "$today\t7\tvid7\tSONGS\t1\t60000\t60000\t0\t0",
            // Duplicate key: additive merge, not a second row.
            "$today\t7\tvid7\tSONGS\t2\t30000\t0\t30000\t0",
            // Unknown section drops, never reads as Songs.
            "$today\t7\tvid7\tPODCAST\t9\t9000\t9000\t0\t0",
            "$today\t7\tvid7\tUNKNOWN\t9\t9000\t9000\t0\t0",
            // Broken numbers / negatives / wrong shape drop.
            "$today\t7\tvid7\tSONGS\tx\t9000\t9000\t0\t0",
            "$today\t7\tvid7\tSONGS\t1\t-5\t0\t0\t0",
            "$today\t0\tvid7\tSONGS\t1\t9000\t9000\t0\t0",
            "0\t7\tvid7\tSONGS\t1\t9000\t9000\t0\t0",
            "$today\t7\tvid7\tSONGS\t1\t9000",
            "",
            "not a row at all",
        ).joinToString("\n")
        val decoded = ListeningLedgerPolicy.decode(text, today)
        assertEquals(1, decoded.size)
        val only = decoded.single()
        assertEquals(3, only.plays)
        assertEquals(90_000L, only.listenedMs)
        assertEquals(60_000L, only.appMs)
        assertEquals(30_000L, only.carMs)
        assertTrue(
            ListeningLedgerPolicy.decode(null, today).isEmpty(),
        )
        assertTrue(
            ListeningLedgerPolicy.decode("  ", today).isEmpty(),
        )
    }

    @Test fun videoIdTabsAndNewlinesSanitized() {
        val records = ListeningLedgerPolicy.addPlay(
            emptyList(), today, 7L, "vi\td7\nx\ry", songs,
        )
        assertEquals("vid7xy", records.single().videoId)
        val encoded = ListeningLedgerPolicy.encode(
            records, today,
        )
        assertEquals(1, encoded.split("\n").size)
        assertEquals(9, encoded.split("\t").size)
        assertEquals(
            "vid7xy",
            ListeningLedgerPolicy
                .decode(encoded, today).single().videoId,
        )
    }

    @Test fun invalidInputRecordsNothing() {
        val base = listOf(row(plays = 1))
        assertEquals(
            base,
            ListeningLedgerPolicy.addPlay(
                base, 0L, 7L, "vid7", songs,
            ),
        )
        assertEquals(
            base,
            ListeningLedgerPolicy.addPlay(
                base, today, 0L, "vid7", songs,
            ),
        )
        assertEquals(
            base,
            ListeningLedgerPolicy.addListened(
                base, today, 7L, "vid7", songs,
                0L, ListeningSource.APP,
            ),
        )
        assertEquals(
            base,
            ListeningLedgerPolicy.addListened(
                base, today, 7L, "vid7", songs,
                -1_000L, ListeningSource.CAR,
            ),
        )
    }

    @Test fun oneRowCappedAtOneDay() {
        val hour = 60L * 60L * 1000L
        var records = ListeningLedgerPolicy.addListened(
            emptyList(), today, 7L, "vid7", songs,
            ListeningLedgerPolicy.MAX_DAY_MS + 5_000L,
            ListeningSource.APP,
        )
        assertEquals(
            ListeningLedgerPolicy.MAX_DAY_MS,
            records.single().listenedMs,
        )
        records = ListeningLedgerPolicy.addListened(
            emptyList(), today, 7L, "vid7", songs,
            20 * hour, ListeningSource.APP,
        )
        records = ListeningLedgerPolicy.addListened(
            records, today, 7L, "vid7", songs,
            20 * hour, ListeningSource.CAR,
        )
        val only = records.single()
        assertEquals(
            ListeningLedgerPolicy.MAX_DAY_MS, only.listenedMs,
        )
        assertEquals(20 * hour, only.appMs)
        assertEquals(4 * hour, only.carMs)
    }

    @Test fun totalsSumAndActiveDays() {
        val records = listOf(
            row(
                plays = 2, listenedMs = 90_000L,
                appMs = 60_000L, carMs = 30_000L,
            ),
            row(
                day = today - 1, songId = 8L, videoId = "vid8",
                category = naat, plays = 1,
                listenedMs = 10_000L, unknownMs = 10_000L,
            ),
            // Same day as above, another song: one active day.
            row(
                day = today - 1, songId = 9L, videoId = "vid9",
                plays = 0, listenedMs = 5_000L,
                appMs = 5_000L,
            ),
            // A zero row is not an active day.
            row(day = today - 5, songId = 10L, videoId = "v10"),
        )
        val totals = ListeningLedgerPolicy.totals(records)
        assertEquals(3, totals.plays)
        assertEquals(105_000L, totals.listenedMs)
        assertEquals(65_000L, totals.appMs)
        assertEquals(30_000L, totals.carMs)
        assertEquals(10_000L, totals.unknownMs)
        assertEquals(2, totals.activeDays)
        assertEquals(
            ListeningTotals(0, 0L, 0L, 0L, 0L, 0),
            ListeningLedgerPolicy.totals(emptyList()),
        )
    }

    @Test fun storeRoundTripClearAndCorruptFile() {
        val dir = java.nio.file.Files.createTempDirectory("ledger-test").toFile()
        try {
            val file = File(dir, ListeningLedgerStore.FILE_NAME)
            val store = ListeningLedgerStore(file) { today }
            assertTrue(store.records().isEmpty())
            assertTrue(store.recordPlay(7L, "vid7", songs))
            assertTrue(
                store.addListened(
                    7L, "vid7", songs, 45_000L,
                    ListeningSource.CAR,
                ),
            )
            // Yesterday's chunk (midnight split) lands
            // on yesterday, not today.
            assertTrue(
                store.addListened(
                    7L, "vid7", songs, 15_000L,
                    ListeningSource.CAR, today - 1,
                ),
            )
            val records = store.records()
            assertEquals(2, records.size)
            assertEquals(1, records.last().plays)
            assertEquals(45_000L, records.last().carMs)
            assertEquals(15_000L, records.first().carMs)
            assertFalse(File(dir, file.name + ".tmp").exists())

            // Corrupt lines in the file are skipped on
            // read and gone after the next write.
            file.writeText(
                "garbage\n" +
                    "$today\t8\tvid8\tNAAT\t1\t1000\t1000\t0\t0\n",
            )
            assertEquals(1, store.records().size)
            assertTrue(store.recordPlay(8L, "vid8", naat))
            assertFalse(file.readText().contains("garbage"))
            assertEquals(2, store.records().single().plays)

            assertTrue(store.clear())
            assertFalse(file.exists())
            assertTrue(store.records().isEmpty())
            // Clearing an absent ledger still succeeds.
            assertTrue(store.clear())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun storePrunesOldRowsOnWrite() {
        val dir = java.nio.file.Files.createTempDirectory("ledger-test").toFile()
        try {
            val file = File(dir, ListeningLedgerStore.FILE_NAME)
            val oldDay =
                today - ListeningLedgerPolicy.KEEP_DAYS - 1
            file.writeText(
                "$oldDay\t7\tvid7\tSONGS\t5\t9000\t9000\t0\t0\n",
            )
            val store = ListeningLedgerStore(file) { today }
            assertTrue(store.records().isEmpty())
            assertTrue(store.recordPlay(7L, "vid7", songs))
            assertEquals(1, store.records().size)
            assertEquals(today, store.records().single().epochDay)
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---- Source guards: phone-only, never in backup ----

    private fun src(relative: String): String {
        var dir: File? = File(".").absoluteFile
        repeat(10) {
            val base = dir ?: return@repeat
            for (candidate in listOf(
                File(base, relative),
                File(base, "app/$relative"),
            )) {
                if (candidate.isFile) {
                    return candidate.readText()
                }
            }
            dir = base.parentFile
        }
        error("not found $relative")
    }

    private val base =
        "src/main/java/com/offerpk/musicdownloader/"

    @Test fun ledgerLivesInNoBackupAndNeverInBackupExport() {
        val ledger = src(base + "data/ListeningLedger.kt")
        assertTrue(ledger.contains("noBackupFilesDir"))
        assertTrue(ledger.contains("listening-ledger.tsv"))
        for (backupFile in listOf(
            "data/BackupExport.kt",
            "data/BackupRestore.kt",
            "data/EncryptedBackup.kt",
            "data/AutoBackup.kt",
        )) {
            val text = src(base + backupFile)
            assertFalse(
                "$backupFile must never carry the ledger",
                text.contains("ListeningLedger"),
            )
            assertFalse(
                "$backupFile must never carry the ledger",
                text.contains("listening-ledger"),
            )
        }
    }

    @Test fun playbackStampsSourceAndRouteFlush() {
        val service = src(base + "playback/PlaybackService.kt")
        // Car only via the recognised-car check (earbuds
        // are APP), route change flushes + restarts, and
        // plays land in the ledger from maybeRecordPlay.
        assertTrue(
            service.contains(
                "BluetoothReceiver.isCarAudioConnected",
            ),
        )
        assertTrue(
            service.contains("flushListeningOnRouteChange"),
        )
        assertTrue(service.contains("ListeningLedgerStore"))
        assertTrue(service.contains("splitSegmentByDay"))
    }

    @Test fun learningResetClearsLedgerSettingsResetDoesNot() {
        val aiUi = src(base + "ui/AiUi.kt")
        assertTrue(aiUi.contains("ListeningLedgerStore"))
        val settingsReset = src(base + "data/SettingsReset.kt")
        assertFalse(
            settingsReset.contains("ListeningLedgerStore("),
        )
    }
}
