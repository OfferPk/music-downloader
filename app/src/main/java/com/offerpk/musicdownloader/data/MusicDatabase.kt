package com.offerpk.musicdownloader.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * v2 adds custom libraries (libraries + library_songs). The 1 → 2
 * migration only creates the two new tables — the user's downloaded
 * songs are never touched.
 */
val MIGRATION_1_2: Migration = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `libraries` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`name` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `library_songs` (" +
                "`libraryId` INTEGER NOT NULL, `songId` INTEGER NOT NULL, " +
                "`addedAt` INTEGER NOT NULL, " +
                "PRIMARY KEY(`libraryId`, `songId`), " +
                "FOREIGN KEY(`libraryId`) REFERENCES `libraries`(`id`) " +
                "ON UPDATE NO ACTION ON DELETE CASCADE, " +
                "FOREIGN KEY(`songId`) REFERENCES `songs`(`id`) " +
                "ON UPDATE NO ACTION ON DELETE CASCADE)",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_library_songs_libraryId` " +
                "ON `library_songs` (`libraryId`)",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_library_songs_songId` " +
                "ON `library_songs` (`songId`)",
        )
    }
}

/**
 * v3 adds songs.qualityLabel (the "320k MP3" badge). One nullable
 * column — existing rows keep every value, nothing is rewritten.
 */
val MIGRATION_2_3: Migration = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `songs` ADD COLUMN `qualityLabel` TEXT")
    }
}

/**
 * v4: playlists gain updatedAt + per-track sortOrder, songs gain
 * favoritedAt. Additive columns only, sortOrder backfilled from
 * addedAt so existing playlist order is preserved exactly.
 */
val MIGRATION_3_4: Migration = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `songs` ADD COLUMN `favoritedAt` INTEGER")
        db.execSQL(
            "ALTER TABLE `libraries` ADD COLUMN `updatedAt` INTEGER NOT NULL DEFAULT 0",
        )
        db.execSQL("UPDATE `libraries` SET `updatedAt` = `createdAt`")
        db.execSQL(
            "ALTER TABLE `library_songs` ADD COLUMN `sortOrder` INTEGER NOT NULL DEFAULT 0",
        )
        db.execSQL("UPDATE `library_songs` SET `sortOrder` = `addedAt`")
    }
}

/**
 * v5: songs.sourceHash for duplicate detection, backfilled with the
 * videoId itself (the normalised source id old rows already carry).
 */
val MIGRATION_4_5: Migration = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `songs` ADD COLUMN `sourceHash` TEXT")
        db.execSQL("UPDATE `songs` SET `sourceHash` = `videoId`")
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_songs_sourceHash` " +
                "ON `songs` (`sourceHash`)",
        )
    }
}

/** v6: track_lyrics cache table (additive only). */
val MIGRATION_5_6: Migration = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `track_lyrics` (" +
                "`songId` INTEGER NOT NULL, `syncedLrc` TEXT, " +
                "`plainLyrics` TEXT, `fetchedAt` INTEGER NOT NULL, " +
                "PRIMARY KEY(`songId`))",
        )
    }
}

/** v7: songs.category, existing tracks default SONGS. */
val MIGRATION_6_7: Migration = object : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "ALTER TABLE `songs` ADD COLUMN `category` TEXT NOT NULL " +
                "DEFAULT 'SONGS'",
        )
    }
}

/**
 * v8: library-performance indexes on songs (dateAdded,
 * isFavourite+dateAdded, videoId). Indexes only — no table or
 * column change, existing rows untouched.
 */
val MIGRATION_7_8: Migration = object : Migration(7, 8) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_songs_dateAdded` " +
                "ON `songs` (`dateAdded`)",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS " +
                "`index_songs_isFavourite_dateAdded` " +
                "ON `songs` (`isFavourite`, `dateAdded`)",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_songs_videoId` " +
                "ON `songs` (`videoId`)",
        )
    }
}

/** v9: lyrics custom flag + per-track timing offset (additive only). */
val MIGRATION_8_9: Migration = object : Migration(8, 9) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "ALTER TABLE `track_lyrics` ADD COLUMN `isCustom` " +
                "INTEGER NOT NULL DEFAULT 0",
        )
        db.execSQL(
            "ALTER TABLE `track_lyrics` ADD COLUMN `offsetMs` " +
                "INTEGER NOT NULL DEFAULT 0",
        )
    }
}

/** v10: songs.playCount + lastPlayedAt (listening stats, additive only). */
val MIGRATION_9_10: Migration = object : Migration(9, 10) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "ALTER TABLE `songs` ADD COLUMN `playCount` INTEGER NOT NULL " +
                "DEFAULT 0",
        )
        db.execSQL("ALTER TABLE `songs` ADD COLUMN `lastPlayedAt` INTEGER")
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_songs_lastPlayedAt` " +
                "ON `songs` (`lastPlayedAt`)",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_songs_playCount` " +
                "ON `songs` (`playCount`)",
        )
    }
}

/** v11: custom artwork pointers on songs + libraries (additive only). */
val MIGRATION_10_11: Migration = object : Migration(10, 11) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `songs` ADD COLUMN `customArtworkPath` TEXT")
        db.execSQL("ALTER TABLE `libraries` ADD COLUMN `customArtworkPath` TEXT")
    }
}

/** v12: track_lyrics.hasOffsetProfile (additive only). Existing
 * non-zero offsets were set by the user, so they backfill as a saved
 * per-song profile; zero rows keep following the all-songs default. */
val MIGRATION_11_12: Migration = object : Migration(11, 12) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "ALTER TABLE `track_lyrics` ADD COLUMN `hasOffsetProfile` " +
                "INTEGER NOT NULL DEFAULT 0",
        )
        db.execSQL(
            "UPDATE `track_lyrics` SET `hasOffsetProfile` = 1 " +
                "WHERE `offsetMs` != 0",
        )
    }
}

/**
 * v13: songs.album + releaseYear + genre for the metadata editor
 * (v2.69). Three nullable columns, additive only — existing rows
 * keep every value and simply have no album/year/genre until the
 * user edits them. No table rebuild, nothing deleted.
 */
val MIGRATION_12_13: Migration = object : Migration(12, 13) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `songs` ADD COLUMN `album` TEXT")
        db.execSQL("ALTER TABLE `songs` ADD COLUMN `releaseYear` INTEGER")
        db.execSQL("ALTER TABLE `songs` ADD COLUMN `genre` TEXT")
    }
}

/**
 * v14: songs loudness measurement columns (v2.72). Five nullable
 * columns, additive only — existing rows keep every value and
 * simply have no measurement (gain 1) until the background
 * analyser measures the file. No table rebuild, nothing deleted,
 * no audio touched.
 */
val MIGRATION_13_14: Migration = object : Migration(13, 14) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `songs` ADD COLUMN `loudnessLufs` REAL")
        db.execSQL(
            "ALTER TABLE `songs` ADD COLUMN `loudnessPeakDbfs` REAL",
        )
        db.execSQL(
            "ALTER TABLE `songs` ADD COLUMN `loudnessMeasuredAt` INTEGER",
        )
        db.execSQL(
            "ALTER TABLE `songs` ADD COLUMN `loudnessFileSize` INTEGER",
        )
        db.execSQL(
            "ALTER TABLE `songs` ADD COLUMN " +
                "`loudnessFileModifiedAt` INTEGER",
        )
    }
}

/** v15: track_bookmarks (bookmarks/chapters/notes + A-B loop
 * ranges, v2.79). One new table, additive only - existing rows and
 * audio untouched. The FK cascade removes only bookmark rows if
 * their song row is deleted. */
val MIGRATION_14_15: Migration = object : Migration(14, 15) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `track_bookmarks` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`songId` INTEGER NOT NULL, " +
                "`positionMs` INTEGER NOT NULL, " +
                "`endPositionMs` INTEGER, " +
                "`title` TEXT NOT NULL, `note` TEXT NOT NULL, " +
                "`kind` TEXT NOT NULL, `category` TEXT NOT NULL, " +
                "`createdAt` INTEGER NOT NULL, " +
                "`updatedAt` INTEGER NOT NULL, " +
                "FOREIGN KEY(`songId`) REFERENCES `songs`(`id`) " +
                "ON UPDATE NO ACTION ON DELETE CASCADE)",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_track_bookmarks_songId` " +
                "ON `track_bookmarks` (`songId`)",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS " +
                "`index_track_bookmarks_songId_positionMs` " +
                "ON `track_bookmarks` (`songId`, `positionMs`)",
        )
    }
}

/** v16: track_lyrics alternate translation/transliteration columns
 * (v2.83). Four nullable columns, additive only — existing lyrics,
 * offsets and custom flags keep every value, and rows simply have no
 * alternate until the user pastes one. No table rebuild, nothing
 * deleted, no audio touched. */
val MIGRATION_15_16: Migration = object : Migration(15, 16) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "ALTER TABLE `track_lyrics` ADD COLUMN `alternateLyrics` TEXT",
        )
        db.execSQL(
            "ALTER TABLE `track_lyrics` ADD COLUMN `alternateKind` TEXT",
        )
        db.execSQL(
            "ALTER TABLE `track_lyrics` " +
                "ADD COLUMN `alternateLanguage` TEXT",
        )
        db.execSQL(
            "ALTER TABLE `track_lyrics` " +
                "ADD COLUMN `alternateOriginalChecksum` TEXT",
        )
    }
}

/**
 * The one migration chain, in order. The database builder below and
 * the migration tests both use this exact list (v3.03), so a step
 * can never be registered in the app but missing from the tests
 * that actually run its SQL, or the other way round. Additive only:
 * a new database version appends one migration here, never edits
 * or renumbers an old one — installed libraries upgrade through
 * every step from wherever they are.
 */
/**
 * v17: 30-day trash (v3.09). Two nullable columns on songs —
 * trashedAt (null = in the library) and trashOriginalPath.
 * Additive only: existing rows are simply not trashed, no row
 * or audio file is touched, and there is no destructive path.
 */
val MIGRATION_16_17: Migration = object : Migration(16, 17) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "ALTER TABLE `songs` ADD COLUMN `trashedAt` INTEGER",
        )
        db.execSQL(
            "ALTER TABLE `songs` ADD COLUMN `trashOriginalPath` TEXT",
        )
    }
}

/** v18: per-song skip range + per-output volume boost (v3.59).
 * Six nullable columns, additive only; existing rows keep every
 * value and simply have no skip/boost until the user sets one. */
val MIGRATION_17_18: Migration = object : Migration(17, 18) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `songs` ADD COLUMN `skipStartMs` INTEGER")
        db.execSQL("ALTER TABLE `songs` ADD COLUMN `skipEndMs` INTEGER")
        db.execSQL("ALTER TABLE `songs` ADD COLUMN `skipUpdatedAt` INTEGER")
        db.execSQL("ALTER TABLE `songs` ADD COLUMN `boostSpeakerDb` REAL")
        db.execSQL("ALTER TABLE `songs` ADD COLUMN `boostHeadphoneDb` REAL")
        db.execSQL("ALTER TABLE `songs` ADD COLUMN `boostCarDb` REAL")
    }
}

/** v19: Auto-DJ tempo/energy measurement (v3.60). Six nullable
 * columns, additive only; existing rows simply have no measured
 * tempo until the background scan reaches them. */
val MIGRATION_18_19: Migration = object : Migration(18, 19) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `songs` ADD COLUMN `djBpm` REAL")
        db.execSQL("ALTER TABLE `songs` ADD COLUMN `djEnergy` REAL")
        db.execSQL("ALTER TABLE `songs` ADD COLUMN `djConfidence` REAL")
        db.execSQL("ALTER TABLE `songs` ADD COLUMN `djAnalyzedAt` INTEGER")
        db.execSQL("ALTER TABLE `songs` ADD COLUMN `djFileSize` INTEGER")
        db.execSQL("ALTER TABLE `songs` ADD COLUMN `djFileModifiedAt` INTEGER")
    }
}

val MIGRATION_19_20: Migration = object : Migration(19, 20) {
    override fun migrate(db: SupportSQLiteDatabase) {
        // v4.32 add-only: AI tag column, default false.
        db.execSQL(
            "ALTER TABLE `songs` ADD COLUMN " +
                "`isAiDownload` INTEGER NOT NULL DEFAULT 0",
        )
    }
}

val ALL_MIGRATIONS: Array<Migration> = arrayOf(
    MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5,
    MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9,
    MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12,
    MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15,
    MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18,
    MIGRATION_18_19, MIGRATION_19_20,
)

@Database(
    entities = [
        Song::class, Library::class, LibrarySong::class,
        TrackLyrics::class, TrackBookmark::class,
    ],
    version = 20,
    exportSchema = true,
)
abstract class MusicDatabase : RoomDatabase() {
    abstract fun songDao(): SongDao
    abstract fun libraryDao(): LibraryDao
    abstract fun lyricsDao(): LyricsDao
    abstract fun trackBookmarkDao(): TrackBookmarkDao

    companion object {
        @Volatile
        private var INSTANCE: MusicDatabase? = null

        fun getInstance(context: Context): MusicDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    MusicDatabase::class.java,
                    "music-downloader.db",
                ).addMigrations(*ALL_MIGRATIONS)
                    // No destructive fallback: if a future migration is
                    // missing or wrong, opening must fail loudly instead
                    // of deleting the user's whole library.
                    .build().also { INSTANCE = it }
            }
        }
    }
}
