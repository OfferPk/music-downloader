package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.data.BackupCorruptException
import com.offerpk.musicdownloader.data.BookmarkPolicy
import com.offerpk.musicdownloader.download.BulkMoveSpacePolicy
import com.offerpk.musicdownloader.download.DownloadIntegrity
import com.offerpk.musicdownloader.download.StorageSafety
import com.offerpk.musicdownloader.ui.AccentPalette
import com.offerpk.musicdownloader.ui.ContrastGuard
import com.offerpk.musicdownloader.ui.ThemeMode
import com.offerpk.musicdownloader.ui.ThemeStudio
import com.offerpk.musicdownloader.ui.ThemeStudioConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AsalGapsV401Test {

    @Test
    fun urduAndArabicDigitsParseAsTimestamp() {
        // Extended Arabic-Indic (Urdu keyboard) ۱:۳۰
        assertEquals(90_000L, BookmarkPolicy.parseTimestamp("۱:۳۰"))
        // Arabic-Indic ١:٣٠
        assertEquals(90_000L, BookmarkPolicy.parseTimestamp("١:٣٠"))
        // Mixed digits and hours.
        assertEquals(90_000L, BookmarkPolicy.parseTimestamp("1:۳۰"))
        assertEquals(
            3_723_000L,
            BookmarkPolicy.parseTimestamp("۱:۰۲:۰۳"),
        )
        assertEquals(90_000L, BookmarkPolicy.parseTimestamp("۹۰"))
        // Still strict: clock fields and garbage rejected.
        assertNull(BookmarkPolicy.parseTimestamp("۱:۹۰"))
        assertNull(BookmarkPolicy.parseTimestamp("abc"))
    }

    @Test
    fun leftoverReportPatternsNeverSweep() {
        for (name in listOf(
            "remix-pcm-123.tmp",
            ".import-abc.tmp",
            ".metadata-xyz.tmp",
        )) {
            assertTrue(StorageSafety.isLeftoverReportFile(name))
            assertEquals(
                StorageSafety.Bucket.ORPHAN_TEMP,
                StorageSafety.classify(
                    name, StorageSafety.Bucket.LIBRARY,
                ),
            )
            // Report-only: sweep must never delete these.
            assertFalse(
                DownloadIntegrity.shouldSweep(
                    name, 0L, Long.MAX_VALUE / 2, Long.MAX_VALUE / 2,
                ),
            )
        }
        assertFalse(
            StorageSafety.isLeftoverReportFile("notes.tmp"),
        )
        assertFalse(
            StorageSafety.isLeftoverReportFile("song.mp3"),
        )
    }

    @Test
    fun bulkMoveSpaceGateMeasuredOnly() {
        // Peak is largest single file, not the batch total.
        assertTrue(
            BulkMoveSpacePolicy.canBulkMove(
                listOf(10L, 50L, 20L), 50L,
            ),
        )
        assertFalse(
            BulkMoveSpacePolicy.canBulkMove(
                listOf(10L, 50L, 20L), 49L,
            ),
        )
        // Unknown reading proceeds, never false full.
        assertTrue(
            BulkMoveSpacePolicy.canBulkMove(listOf(50L), -1L),
        )
        assertTrue(BulkMoveSpacePolicy.canCopy(0L, 0L))
        assertEquals(
            0L, BulkMoveSpacePolicy.largestFileBytes(emptyList()),
        )
    }

    @Test
    fun inversePrimaryIsAaOnInverseSurfaceEveryPalette() {
        for (palette in AccentPalette.entries) {
            for (mode in listOf(ThemeMode.LIGHT, ThemeMode.DARK)) {
                val colors = ThemeStudio.resolve(
                    ThemeStudioConfig(mode = mode, accent = palette),
                    systemDark = false,
                )
                assertTrue(
                    "$palette $mode",
                    ContrastGuard.meetsAa(
                        colors.inversePrimary, colors.onSurface,
                    ),
                )
            }
        }
        for (dark in listOf(false, true)) {
            val colors = ThemeStudio.resolve(
                ThemeStudioConfig(
                    mode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT,
                    highContrast = true,
                ),
                systemDark = false,
            )
            assertTrue(
                ContrastGuard.meetsAa(
                    colors.inversePrimary, colors.onSurface,
                ),
            )
        }
    }

    @Test
    fun backupCorruptExceptionIsTyped() {
        val e = BackupCorruptException()
        assertTrue(e is IllegalArgumentException)
        assertTrue(e.message!!.contains("integrity"))
    }
}
