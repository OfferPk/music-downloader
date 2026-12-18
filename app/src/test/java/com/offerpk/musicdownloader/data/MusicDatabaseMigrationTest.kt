package com.offerpk.musicdownloader.data

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Migration chain after the v2.63/v2.64 merge train: custom artwork
 * owns 10 -> 11 (songs + libraries customArtworkPath) and the lyrics
 * offset profile owns 11 -> 12 (track_lyrics.hasOffsetProfile with
 * the non-zero-offset backfill). Both are additive only; if either
 * step is renumbered or dropped, an upgraded library would fail to
 * open instead of silently losing data, and this test names the
 * broken step.
 */
class MusicDatabaseMigrationTest {

    @Test fun artworkMigrationIs10To11() {
        assertEquals(10, MIGRATION_10_11.startVersion)
        assertEquals(11, MIGRATION_10_11.endVersion)
    }

    @Test fun lyricsOffsetMigrationIs11To12() {
        assertEquals(11, MIGRATION_11_12.startVersion)
        assertEquals(12, MIGRATION_11_12.endVersion)
    }

    /** v2.69 metadata editor: album/releaseYear/genre columns. */
    @Test fun metadataMigrationIs12To13() {
        assertEquals(12, MIGRATION_12_13.startVersion)
        assertEquals(13, MIGRATION_12_13.endVersion)
    }

    /** v2.72 loudness: five nullable measurement columns. */
    @Test fun loudnessMigrationIs13To14() {
        assertEquals(13, MIGRATION_13_14.startVersion)
        assertEquals(14, MIGRATION_13_14.endVersion)
    }

    /** v2.79 bookmarks/chapters: one new additive table. */
    @Test fun bookmarksMigrationIs14To15() {
        assertEquals(14, MIGRATION_14_15.startVersion)
        assertEquals(15, MIGRATION_14_15.endVersion)
    }

    /** v2.83 lyrics translation: four nullable alternate columns. */
    @Test fun lyricsAlternateMigrationIs15To16() {
        assertEquals(15, MIGRATION_15_16.startVersion)
        assertEquals(16, MIGRATION_15_16.endVersion)
    }
}
