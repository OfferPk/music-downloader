package com.offerpk.musicdownloader.data

import androidx.sqlite.db.SupportSQLiteDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.DriverManager

/**
 * Migration chain after the v2.63/v2.64 merge train: custom artwork
 * owns 10 -> 11 (songs + libraries customArtworkPath) and the lyrics
 * offset profile owns 11 -> 12 (track_lyrics.hasOffsetProfile with
 * the non-zero-offset backfill). Both are additive only; if either
 * step is renumbered or dropped, an upgraded library would fail to
 * open instead of silently losing data, and this test names the
 * broken step.
 *
 * v3.03: the migrations now actually RUN here. Before, only the
 * version numbers were asserted, so a typo in any migration's SQL
 * would first surface on the phone as a library that will not open
 * after an update. These tests build a real v1 database (in-memory
 * SQLite over JDBC, test-only dependency), seed it, run the exact
 * production chain ([ALL_MIGRATIONS], the same list the database
 * builder registers) step by step, and prove at every stage that
 * existing rows, favourites, playlist membership/order, lyrics and
 * backfills survive. Nothing here touches a real library or audio.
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

    /** v3.09 trash: two nullable songs columns, additive only. */
    @Test fun trashMigrationIs16To17() {
        assertEquals(16, MIGRATION_16_17.startVersion)
        assertEquals(17, MIGRATION_16_17.endVersion)
    }

    @Test fun skipBoostMigrationIs17To18() {
        assertEquals(17, MIGRATION_17_18.startVersion)
        assertEquals(18, MIGRATION_17_18.endVersion)
    }

    @Test fun autoDjMigrationIs18To19() {
        assertEquals(18, MIGRATION_18_19.startVersion)
        assertEquals(19, MIGRATION_18_19.endVersion)
    }

    /** v4.32 AI tag: one add-only boolean column. */
    @Test fun aiTagMigrationIs19To20() {
        assertEquals(19, MIGRATION_19_20.startVersion)
        assertEquals(20, MIGRATION_19_20.endVersion)
    }

    /**
     * The production chain is contiguous from v1 to the current
     * database version (20): no gap an old install could fall into,
     * no duplicate step. Bump the expected end together with the
     * @Database version and the new migration.
     */
    @Test fun productionChainIsContiguousFromV1ToV20() {
        assertEquals(19, ALL_MIGRATIONS.size)
        ALL_MIGRATIONS.forEachIndexed { index, migration ->
            assertEquals(index + 1, migration.startVersion)
            assertEquals(index + 2, migration.endVersion)
        }
        assertEquals(20, ALL_MIGRATIONS.last().endVersion)
    }

    /**
     * Full upgrade of a seeded v1 library, asserting preservation
     * and each backfill at the stage that creates it.
     */
    @Test fun fullChainPreservesSeededLibrary() {
        openV1().use { conn ->
            val db = supportDb(conn)
            fun step(version: Int) {
                ALL_MIGRATIONS[version - 1].migrate(db)
            }

            // 1 -> 2: libraries + membership appear, songs untouched.
            step(1)
            conn.exec(
                "INSERT INTO libraries (id, name, createdAt) " +
                    "VALUES (1, 'Driving', 111)",
            )
            conn.exec(
                "INSERT INTO library_songs (libraryId, songId, addedAt) " +
                    "VALUES (1, 1, 222)",
            )
            assertEquals(3L, conn.long("SELECT COUNT(*) FROM songs"))

            // 2 -> 3: qualityLabel starts null on old rows.
            step(2)
            assertNull(conn.string(
                "SELECT qualityLabel FROM songs WHERE id = 1",
            ))
            conn.exec("UPDATE songs SET qualityLabel = '320k MP3' WHERE id = 1")

            // 3 -> 4: updatedAt/sortOrder backfilled, order preserved.
            step(3)
            assertEquals(111L, conn.long(
                "SELECT updatedAt FROM libraries WHERE id = 1",
            ))
            assertEquals(222L, conn.long(
                "SELECT sortOrder FROM library_songs WHERE songId = 1",
            ))
            assertNull(conn.string(
                "SELECT favoritedAt FROM songs WHERE id = 1",
            ))

            // 4 -> 5: sourceHash backfilled from the videoId.
            step(4)
            assertEquals("videoOne", conn.string(
                "SELECT sourceHash FROM songs WHERE id = 1",
            ))

            // 5 -> 6: lyrics table; seed two rows for later stages.
            step(5)
            conn.exec(
                "INSERT INTO track_lyrics " +
                    "(songId, syncedLrc, plainLyrics, fetchedAt) VALUES " +
                    "(1, '[00:01] line', 'line', 333), " +
                    "(2, NULL, 'naat words', 444)",
            )

            // 6 -> 7: existing tracks default to SONGS; a later user
            // categorisation must survive every following step.
            step(6)
            assertEquals("SONGS", conn.string(
                "SELECT category FROM songs WHERE id = 1",
            ))
            conn.exec("UPDATE songs SET category = 'NAAT' WHERE id = 2")

            // 7 -> 8: performance indexes only.
            step(7)
            assertTrue(conn.indexes().containsAll(listOf(
                "index_songs_dateAdded",
                "index_songs_isFavourite_dateAdded",
                "index_songs_videoId",
            )))

            // 8 -> 9: lyrics flag/offset default 0, then user offsets.
            step(8)
            assertEquals(0L, conn.long(
                "SELECT offsetMs FROM track_lyrics WHERE songId = 1",
            ))
            conn.exec(
                "UPDATE track_lyrics SET offsetMs = 500 WHERE songId = 1",
            )

            // 9 -> 10: stats start at 0/null, never invented history.
            step(9)
            assertEquals(0L, conn.long(
                "SELECT playCount FROM songs WHERE id = 1",
            ))
            assertNull(conn.string(
                "SELECT lastPlayedAt FROM songs WHERE id = 1",
            ))
            conn.exec("UPDATE songs SET playCount = 7 WHERE id = 1")

            // 10 -> 11: custom artwork pointers start null.
            step(10)
            assertNull(conn.string(
                "SELECT customArtworkPath FROM songs WHERE id = 1",
            ))
            assertNull(conn.string(
                "SELECT customArtworkPath FROM libraries WHERE id = 1",
            ))

            // 11 -> 12: only the non-zero offset becomes a profile.
            step(11)
            assertEquals(1L, conn.long(
                "SELECT hasOffsetProfile FROM track_lyrics WHERE songId = 1",
            ))
            assertEquals(0L, conn.long(
                "SELECT hasOffsetProfile FROM track_lyrics WHERE songId = 2",
            ))

            // 12 -> 13 / 13 -> 14: metadata + loudness start null.
            step(12)
            step(13)
            assertNull(conn.string("SELECT album FROM songs WHERE id = 1"))
            assertNull(conn.string(
                "SELECT loudnessLufs FROM songs WHERE id = 1",
            ))

            // 14 -> 15: bookmarks table; seed one bookmark.
            step(14)
            conn.exec(
                "INSERT INTO track_bookmarks (songId, positionMs, " +
                    "endPositionMs, title, note, kind, category, " +
                    "createdAt, updatedAt) VALUES " +
                    "(1, 60000, NULL, 'Chorus', '', 'BOOKMARK', " +
                    "'SONGS', 555, 555)",
            )

            // 15 -> 16: alternate lyrics start null, originals intact.
            step(15)
            assertNull(conn.string(
                "SELECT alternateLyrics FROM track_lyrics WHERE songId = 1",
            ))

            // 16 -> 17: trash columns start null (nothing trashed).
            step(16)
            assertNull(conn.string(
                "SELECT trashedAt FROM songs WHERE id = 1",
            ))
            assertNull(conn.string(
                "SELECT trashOriginalPath FROM songs WHERE id = 1",
            ))

            // 17 -> 18: skip/boost columns start null on old rows.
            step(17)
            assertNull(conn.string(
                "SELECT skipStartMs FROM songs WHERE id = 1",
            ))
            assertNull(conn.string(
                "SELECT boostCarDb FROM songs WHERE id = 1",
            ))

            // 18 -> 19: Auto-DJ columns start null (unmeasured).
            step(18)
            assertNull(conn.string(
                "SELECT djBpm FROM songs WHERE id = 1",
            ))
            assertNull(conn.string(
                "SELECT djEnergy FROM songs WHERE id = 1",
            ))

            // Everything the user had is still there, exactly.
            assertEquals(3L, conn.long("SELECT COUNT(*) FROM songs"))
            assertEquals("Dil Diyan Gallan", conn.string(
                "SELECT title FROM songs WHERE id = 1",
            ))
            assertEquals(1L, conn.long(
                "SELECT isFavourite FROM songs WHERE id = 1",
            ))
            assertEquals(42000L, conn.long(
                "SELECT lastPositionMs FROM songs WHERE id = 1",
            ))
            assertEquals("320k MP3", conn.string(
                "SELECT qualityLabel FROM songs WHERE id = 1",
            ))
            assertEquals(7L, conn.long(
                "SELECT playCount FROM songs WHERE id = 1",
            ))
            assertEquals("NAAT", conn.string(
                "SELECT category FROM songs WHERE id = 2",
            ))
            assertEquals("Driving", conn.string(
                "SELECT name FROM libraries WHERE id = 1",
            ))
            assertEquals(1L, conn.long(
                "SELECT COUNT(*) FROM library_songs WHERE libraryId = 1",
            ))
            assertEquals("line", conn.string(
                "SELECT plainLyrics FROM track_lyrics WHERE songId = 1",
            ))
            assertEquals(500L, conn.long(
                "SELECT offsetMs FROM track_lyrics WHERE songId = 1",
            ))
            assertEquals("Chorus", conn.string(
                "SELECT title FROM track_bookmarks WHERE songId = 1",
            ))
            assertEquals("ok", conn.string("PRAGMA integrity_check"))
            assertEquals(0L, conn.long(
                "SELECT COUNT(*) FROM pragma_foreign_key_check",
            ))
        }
    }

    /** Final column sets match the current entities exactly. */
    @Test fun finalSchemaMatchesEntities() {
        openV1().use { conn ->
            val db = supportDb(conn)
            ALL_MIGRATIONS.forEach { it.migrate(db) }
            assertEquals(
                setOf(
                    "id", "videoId", "title", "uploader", "durationSec",
                    "filePath", "thumbnailPath", "isFavourite",
                    "dateAdded", "lastPositionMs", "qualityLabel",
                    "favoritedAt", "sourceHash", "category", "playCount",
                    "lastPlayedAt", "customArtworkPath", "album",
                    "releaseYear", "genre", "loudnessLufs",
                    "loudnessPeakDbfs", "loudnessMeasuredAt",
                    "loudnessFileSize", "loudnessFileModifiedAt",
                    "trashedAt", "trashOriginalPath",
                    "skipStartMs", "skipEndMs", "skipUpdatedAt",
                    "boostSpeakerDb", "boostHeadphoneDb", "boostCarDb",
                    "djBpm", "djEnergy", "djConfidence", "djAnalyzedAt",
                    "djFileSize", "djFileModifiedAt", "isAiDownload",
                ),
                conn.columns("songs"),
            )
            assertEquals(
                setOf("id", "name", "createdAt", "updatedAt",
                    "customArtworkPath"),
                conn.columns("libraries"),
            )
            assertEquals(
                setOf("libraryId", "songId", "addedAt", "sortOrder"),
                conn.columns("library_songs"),
            )
            assertEquals(
                setOf(
                    "songId", "syncedLrc", "plainLyrics", "fetchedAt",
                    "isCustom", "offsetMs", "hasOffsetProfile",
                    "alternateLyrics", "alternateKind",
                    "alternateLanguage", "alternateOriginalChecksum",
                ),
                conn.columns("track_lyrics"),
            )
            assertEquals(
                setOf(
                    "id", "songId", "positionMs", "endPositionMs",
                    "title", "note", "kind", "category", "createdAt",
                    "updatedAt",
                ),
                conn.columns("track_bookmarks"),
            )
            assertTrue(conn.indexes().containsAll(listOf(
                "index_songs_sourceHash",
                "index_songs_lastPlayedAt",
                "index_songs_playCount",
                "index_library_songs_libraryId",
                "index_library_songs_songId",
                "index_track_bookmarks_songId",
                "index_track_bookmarks_songId_positionMs",
            )))
        }
    }

    /**
     * The cascades the migrations create remove only membership /
     * bookmark rows when a song row goes — never the library or the
     * other songs.
     */
    @Test fun cascadesRemoveOnlyDependentRows() {
        openV1().use { conn ->
            val db = supportDb(conn)
            ALL_MIGRATIONS.forEach { it.migrate(db) }
            conn.exec(
                "INSERT INTO libraries (id, name, createdAt, updatedAt) " +
                    "VALUES (1, 'Driving', 111, 111)",
            )
            conn.exec(
                "INSERT INTO library_songs " +
                    "(libraryId, songId, addedAt, sortOrder) " +
                    "VALUES (1, 1, 222, 222), (1, 3, 223, 223)",
            )
            conn.exec(
                "INSERT INTO track_bookmarks (songId, positionMs, " +
                    "title, note, kind, category, createdAt, updatedAt) " +
                    "VALUES (3, 1000, 'Mark', '', 'BOOKMARK', 'SONGS', " +
                    "555, 555)",
            )
            conn.exec("DELETE FROM songs WHERE id = 3")
            assertEquals(2L, conn.long("SELECT COUNT(*) FROM songs"))
            assertEquals(1L, conn.long("SELECT COUNT(*) FROM libraries"))
            assertEquals(1L, conn.long(
                "SELECT COUNT(*) FROM library_songs",
            ))
            assertEquals(0L, conn.long(
                "SELECT COUNT(*) FROM track_bookmarks",
            ))
        }
    }

    // ---- harness ----

    /**
     * A v1 database exactly as the first release created it: only
     * the songs table, pre-library columns, three seeded rows (one
     * favourite with a resume point, one later categorised NAAT,
     * one disposable for cascade checks). Pattern-fake data only.
     */
    private fun openV1(): Connection {
        Class.forName("org.sqlite.JDBC")
        val conn = DriverManager.getConnection("jdbc:sqlite::memory:")
        conn.exec("PRAGMA foreign_keys = ON")
        conn.exec(
            "CREATE TABLE IF NOT EXISTS `songs` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`videoId` TEXT NOT NULL, `title` TEXT NOT NULL, " +
                "`uploader` TEXT NOT NULL, " +
                "`durationSec` INTEGER NOT NULL, " +
                "`filePath` TEXT NOT NULL, `thumbnailPath` TEXT, " +
                "`isFavourite` INTEGER NOT NULL, " +
                "`dateAdded` INTEGER NOT NULL, " +
                "`lastPositionMs` INTEGER NOT NULL)",
        )
        conn.exec(
            "INSERT INTO songs (id, videoId, title, uploader, " +
                "durationSec, filePath, thumbnailPath, isFavourite, " +
                "dateAdded, lastPositionMs) VALUES " +
                "(1, 'videoOne', 'Dil Diyan Gallan', 'Artist One', " +
                "180, '/music/one.mp3', '/music/one.jpg', 1, 1000, " +
                "42000), " +
                "(2, 'videoTwo', 'Ya Nabi Salam', 'Artist Two', 240, " +
                "'/music/two.mp3', NULL, 0, 2000, 0), " +
                "(3, 'videoThree', 'Disposable', 'Artist Three', 60, " +
                "'/music/three.mp3', NULL, 0, 3000, 0)",
        )
        return conn
    }

    /**
     * The migrations only call execSQL; anything else fails loudly
     * here instead of silently passing, so a future migration using
     * a wider SupportSQLiteDatabase API must extend this harness.
     */
    private fun supportDb(conn: Connection): SupportSQLiteDatabase =
        Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java),
        ) { _, method, args ->
            when (method.name) {
                "execSQL" -> {
                    conn.exec(args[0] as String)
                    null
                }
                "close" -> {
                    conn.close()
                    null
                }
                "isOpen" -> !conn.isClosed
                "inTransaction", "isDbLockedByCurrentThread" -> false
                "getVersion" -> conn.long("PRAGMA user_version").toInt()
                "setVersion" -> {
                    conn.exec("PRAGMA user_version = ${args[0]}")
                    null
                }
                "toString" -> "JdbcSupportSQLiteDatabase"
                "hashCode" -> System.identityHashCode(conn)
                "equals" -> false
                else -> throw UnsupportedOperationException(
                    "migration used SupportSQLiteDatabase.${method.name}; " +
                        "extend the migration test harness",
                )
            }
        } as SupportSQLiteDatabase

    private fun Connection.exec(sql: String) {
        createStatement().use { it.execute(sql) }
    }

    private fun Connection.long(sql: String): Long =
        createStatement().use { st ->
            st.executeQuery(sql).use { rs ->
                check(rs.next()) { "no row for: $sql" }
                rs.getLong(1)
            }
        }

    private fun Connection.string(sql: String): String? =
        createStatement().use { st ->
            st.executeQuery(sql).use { rs ->
                check(rs.next()) { "no row for: $sql" }
                rs.getString(1)
            }
        }

    private fun Connection.columns(table: String): Set<String> =
        createStatement().use { st ->
            st.executeQuery("PRAGMA table_info(`$table`)").use { rs ->
                buildSet { while (rs.next()) add(rs.getString(2)) }
            }
        }

    private fun Connection.indexes(): Set<String> =
        createStatement().use { st ->
            st.executeQuery(
                "SELECT name FROM sqlite_master WHERE type = 'index'",
            ).use { rs ->
                buildSet { while (rs.next()) add(rs.getString(1)) }
            }
        }
}
