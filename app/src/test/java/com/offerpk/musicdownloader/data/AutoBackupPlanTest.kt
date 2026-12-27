package com.offerpk.musicdownloader.data

import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoBackupPlanTest {
    private val day = AutoBackupPlan.DAY_MS
    private val now = 1_800_000_000_000L

    @Test fun offNeverDue() {
        assertFalse(AutoBackupPlan.isDue(AutoBackupFrequency.OFF, 0L, now))
        assertNull(AutoBackupPlan.nextDueAt(AutoBackupFrequency.OFF, 0L, now))
        assertEquals(0L, AutoBackupPlan.intervalMs(AutoBackupFrequency.OFF))
    }

    @Test fun neverBackedUpIsDueImmediately() {
        assertTrue(AutoBackupPlan.isDue(AutoBackupFrequency.DAILY, 0L, now))
        assertTrue(AutoBackupPlan.isDue(AutoBackupFrequency.WEEKLY, 0L, now))
        assertEquals(
            0L,
            AutoBackupPlan.initialDelayMs(AutoBackupFrequency.DAILY, 0L, now),
        )
    }

    @Test fun dailyBoundary() {
        val last = now - day
        assertFalse(AutoBackupPlan.isDue(AutoBackupFrequency.DAILY, last, now - 1))
        assertTrue(AutoBackupPlan.isDue(AutoBackupFrequency.DAILY, last, now))
        assertEquals(
            day,
            AutoBackupPlan.initialDelayMs(
                AutoBackupFrequency.DAILY, now, now,
            ),
        )
    }

    @Test fun weeklyBoundary() {
        val last = now - AutoBackupPlan.WEEK_MS
        assertFalse(
            AutoBackupPlan.isDue(AutoBackupFrequency.WEEKLY, last, now - 1),
        )
        assertTrue(AutoBackupPlan.isDue(AutoBackupFrequency.WEEKLY, last, now))
        // Six days after a weekly backup: not due; daily would be.
        assertFalse(
            AutoBackupPlan.isDue(
                AutoBackupFrequency.WEEKLY, now - 6 * day, now,
            ),
        )
        assertTrue(
            AutoBackupPlan.isDue(
                AutoBackupFrequency.DAILY, now - 6 * day, now,
            ),
        )
    }

    @Test fun futureLastSuccessCannotPostponeForever() {
        // Slightly ahead (clock nudged): still waits one interval.
        assertFalse(
            AutoBackupPlan.isDue(
                AutoBackupFrequency.DAILY, now + 60_000L, now,
            ),
        )
        // Implausibly far ahead: due now rather than months later.
        assertTrue(
            AutoBackupPlan.isDue(
                AutoBackupFrequency.DAILY, now + 90 * day, now,
            ),
        )
    }

    @Test fun parseDefaultsAreSafe() {
        assertEquals(
            AutoBackupFrequency.OFF, AutoBackupPlan.parseFrequency(null),
        )
        assertEquals(
            AutoBackupFrequency.OFF, AutoBackupPlan.parseFrequency("junk"),
        )
        assertEquals(
            AutoBackupFrequency.WEEKLY,
            AutoBackupPlan.parseFrequency("WEEKLY"),
        )
        assertEquals(
            AutoBackupStatus.NEVER, AutoBackupPlan.parseStatus(null),
        )
        assertEquals(
            AutoBackupStatus.PERMISSION_LOST,
            AutoBackupPlan.parseStatus("PERMISSION_LOST"),
        )
    }

    @Test fun fileNameRoundTripsAsOwnFile() {
        val name = AutoBackupPlan.fileName(
            1_767_225_599_000L, ZoneId.of("UTC"),
        )
        assertEquals("music-downloader-auto-backup-20251231-235959-000.json", name)
        assertTrue(AutoBackupPlan.isOwnBackupFile(name))
    }

    @Test fun onlyOwnFilesMatch() {
        assertTrue(
            AutoBackupPlan.isOwnBackupFile(
                "music-downloader-auto-backup-20261217-120000.json",
            ),
        )
        // SAF duplicate suffix still counts as ours.
        assertTrue(
            AutoBackupPlan.isOwnBackupFile(
                "music-downloader-auto-backup-20261217-120000 (1).json",
            ),
        )
        // Manual export, audio and lookalikes never match.
        assertFalse(AutoBackupPlan.isOwnBackupFile("music-downloader-backup.json"))
        assertFalse(AutoBackupPlan.isOwnBackupFile("song.mp3"))
        assertFalse(
            AutoBackupPlan.isOwnBackupFile(
                "music-downloader-auto-backup-20261217-120000.mp3",
            ),
        )
        assertFalse(
            AutoBackupPlan.isOwnBackupFile(
                "xmusic-downloader-auto-backup-20261217-120000.json",
            ),
        )
        assertFalse(AutoBackupPlan.isOwnBackupFile(null))
        assertFalse(AutoBackupPlan.isOwnBackupFile(""))
    }

    private fun own(dayOffset: Long, suffix: String = "") =
        AutoBackupPlan.FolderFile(
            name = "music-downloader-auto-backup-202612" +
                "%02d-120000%s.json".format(10 + dayOffset, suffix),
            lastModified = now + dayOffset * day,
            uri = "content://folder/$dayOffset$suffix",
        )

    @Test fun retentionKeepsNewestN() {
        val files = (0L..6L).map { own(it) }
        val deletions = AutoBackupPlan.retentionDeletions(files, keep = 5)
        assertEquals(2, deletions.size)
        // The two oldest go; the newest five stay.
        assertEquals(
            setOf(own(0).uri, own(1).uri),
            deletions.map { it.uri }.toSet(),
        )
    }

    @Test fun retentionNeverTouchesOtherFiles() {
        val others = listOf(
            AutoBackupPlan.FolderFile(
                "music-downloader-backup.json", now - 365 * day, "content://m",
            ),
            AutoBackupPlan.FolderFile(
                "favourite-song.mp3", now - 365 * day, "content://a",
            ),
            AutoBackupPlan.FolderFile(
                "notes.txt", now - 365 * day, "content://n",
            ),
        )
        val files = others + (0L..4L).map { own(it) }
        // Exactly keep-count own backups: nothing deleted at all.
        assertTrue(AutoBackupPlan.retentionDeletions(files, 5).isEmpty())
        // Even keep=1 only ever lists own backups.
        val deletions = AutoBackupPlan.retentionDeletions(files, 1)
        assertEquals(4, deletions.size)
        assertTrue(deletions.all { AutoBackupPlan.isOwnBackupFile(it.name) })
    }

    @Test fun retentionKeepIsClamped() {
        val files = (0L..4L).map { own(it) }
        // keep=0 must not delete the newest backup too.
        assertEquals(4, AutoBackupPlan.retentionDeletions(files, 0).size)
        assertTrue(AutoBackupPlan.retentionDeletions(files, 999).isEmpty())
        assertEquals(1, AutoBackupPlan.sanitizeKeep(0))
        assertEquals(30, AutoBackupPlan.sanitizeKeep(999))
    }

    @Test fun retentionTieBreakIsDeterministic() {
        val a = own(0).copy(lastModified = now)
        val b = own(1).copy(lastModified = now)
        val deletions = AutoBackupPlan.retentionDeletions(listOf(a, b), 1)
        assertEquals(listOf(a.uri), deletions.map { it.uri })
    }
}
