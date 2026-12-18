package com.offerpk.musicdownloader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure metadata-editor rules (v2.69): validation, preview, bulk
 * artist/album planning, undo planning and the database/file
 * consistency decision. No Android, no files.
 */
class MetadataEditorTest {

    private fun song(
        id: Long,
        title: String = "Song $id",
        artist: String = "Old Artist",
        album: String? = null,
        year: Int? = null,
        genre: String? = null,
        category: String = "SONGS",
        filePath: String = "/music/$id.mp3",
    ) = Song(
        id = id,
        videoId = "video$id",
        title = title,
        uploader = artist,
        durationSec = 180,
        filePath = filePath,
        thumbnailPath = null,
        category = category,
        album = album,
        releaseYear = year,
        genre = genre,
    )

    @Test fun validateNormalizesAndClearsOptionalFields() {
        val result = MetadataEditor.validate(
            MetadataDraft(
                title = "  Mera   Gaana ",
                artist = " Naya  Artist",
                album = "   ",
                year = " 2024 ",
                genre = "  ",
            ),
        )
        assertTrue(result.isValid)
        assertEquals(
            TrackMetadata("Mera Gaana", "Naya Artist", null, 2024, null),
            result.metadata,
        )
    }

    @Test fun validateRejectsBlankTitleAndArtist() {
        val result = MetadataEditor.validate(
            MetadataDraft(title = " ", artist = ""),
        )
        assertFalse(result.isValid)
        assertNull(result.metadata)
        assertEquals(
            listOf(
                MetadataError.TITLE_BLANK,
                MetadataError.ARTIST_BLANK,
            ),
            result.errors,
        )
    }

    @Test fun validateRejectsBadYears() {
        fun errors(year: String) = MetadataEditor.validate(
            MetadataDraft("T", "A", year = year),
        ).errors
        assertEquals(
            listOf(MetadataError.YEAR_NOT_A_YEAR), errors("24"),
        )
        assertEquals(
            listOf(MetadataError.YEAR_NOT_A_YEAR), errors("2024-01-01"),
        )
        assertEquals(
            listOf(MetadataError.YEAR_NOT_A_YEAR), errors("abcd"),
        )
        assertEquals(
            listOf(MetadataError.YEAR_OUT_OF_RANGE), errors("1899"),
        )
        assertEquals(
            listOf(MetadataError.YEAR_OUT_OF_RANGE), errors("2101"),
        )
        assertTrue(errors("").isEmpty())
        assertTrue(errors("1900").isEmpty())
        assertTrue(errors("2100").isEmpty())
    }

    @Test fun validateRejectsTooLongAndControlCharacters() {
        val long = "x".repeat(MetadataEditor.MAX_TEXT_LENGTH + 1)
        val result = MetadataEditor.validate(
            MetadataDraft(title = long, artist = "A\u0001B"),
        )
        assertTrue(MetadataError.TITLE_TOO_LONG in result.errors)
        assertTrue(MetadataError.CONTROL_CHARACTERS in result.errors)
        // Exactly at the limit is fine, nothing is truncated.
        assertTrue(
            MetadataEditor.validate(
                MetadataDraft(
                    title = "x".repeat(MetadataEditor.MAX_TEXT_LENGTH),
                    artist = "A",
                ),
            ).isValid,
        )
    }

    @Test fun previewListsOnlyChangedFieldsInOrder() {
        val old = TrackMetadata("Old", "Artist", null, null, "Pop")
        val new = TrackMetadata("New", "Artist", "Album", 2020, null)
        assertEquals(
            listOf(
                MetadataChange(MetadataField.TITLE, "Old", "New"),
                MetadataChange(MetadataField.ALBUM, null, "Album"),
                MetadataChange(MetadataField.YEAR, null, "2020"),
                MetadataChange(MetadataField.GENRE, "Pop", null),
            ),
            MetadataEditor.preview(old, new),
        )
        assertTrue(MetadataEditor.preview(old, old).isEmpty())
        assertFalse(MetadataEditor.hasChanges(old, old))
    }

    @Test fun bulkPlanChangesOnlyWhatDiffersAndNeedsConfirmation() {
        val selected = listOf(
            song(1, artist = "Old", album = "Old Album"),
            song(2, artist = "New Artist", album = "New Album"),
            song(1, artist = "Old", album = "Old Album"), // duplicate id
            song(3, artist = "Old", album = null, category = "NAAT"),
        )
        val plan = BulkMetadataPlanner.plan(
            selected, artist = " New Artist ", album = "New Album",
        )
        assertTrue(plan.isValid)
        assertTrue(plan.requiresConfirmation)
        assertEquals(listOf(1L, 3L), plan.toChange.map { it.songId })
        assertEquals(1, plan.unchangedCount)
        // Title/year/genre/category are never part of a bulk plan.
        val change = plan.toChange.first()
        assertEquals(change.old.title, change.new.title)
        assertEquals(change.old.year, change.new.year)
        assertEquals(change.old.genre, change.new.genre)
    }

    @Test fun bulkBlankFieldMeansLeaveAsIsNeverClear() {
        val selected = listOf(
            song(1, artist = "Keep Me", album = "Old"),
        )
        val plan = BulkMetadataPlanner.plan(
            selected, artist = "  ", album = "New Album",
        )
        assertEquals(1, plan.toChange.size)
        assertEquals("Keep Me", plan.toChange.single().new.artist)
        assertEquals("New Album", plan.toChange.single().new.album)
        // Both blank: empty plan, confirm stays disabled.
        val empty = BulkMetadataPlanner.plan(selected, null, null)
        assertTrue(empty.toChange.isEmpty())
        assertFalse(empty.requiresConfirmation)
    }

    @Test fun bulkPlanRejectsTooLongValues() {
        val plan = BulkMetadataPlanner.plan(
            listOf(song(1)),
            artist = "x".repeat(MetadataEditor.MAX_TEXT_LENGTH + 1),
            album = null,
        )
        assertFalse(plan.isValid)
        assertTrue(plan.toChange.isEmpty())
        assertEquals(
            listOf(MetadataError.ARTIST_TOO_LONG), plan.errors,
        )
    }

    @Test fun undoRestoresOnlyWhenNothingChangedSince() {
        val previous = TrackMetadata("Old", "A")
        val applied = TrackMetadata("New", "A", album = "Al")
        val undo = MetadataUndo(songId = 7, previous, applied)
        assertEquals(
            UndoPlan.Restore(previous),
            MetadataUndoPlanner.plan(applied, undo),
        )
        assertEquals(
            UndoPlan.AlreadyUndone,
            MetadataUndoPlanner.plan(previous, undo),
        )
        // Edited again after the edit: undo must not clobber it.
        assertEquals(
            UndoPlan.Conflict,
            MetadataUndoPlanner.plan(
                applied.copy(title = "Even Newer"), undo,
            ),
        )
    }

    @Test fun consistencyDecisionKeepsDatabaseAndFileAgreeing() {
        // Tag written: commit.
        assertEquals(
            MetadataCommitDecision.COMMIT,
            MetadataConsistency.decide(TagWriteOutcome.WRITTEN, false),
        )
        // Failed tag write: never commit, even with consent.
        assertEquals(
            MetadataCommitDecision.ABORT_KEEP_OLD,
            MetadataConsistency.decide(TagWriteOutcome.FAILED, true),
        )
        assertEquals(
            MetadataCommitDecision.ABORT_KEEP_OLD,
            MetadataConsistency.decide(TagWriteOutcome.FAILED, false),
        )
        // Unsupported format / missing file: library-only only
        // when the preview disclosed it and the user confirmed.
        for (outcome in listOf(
            TagWriteOutcome.UNSUPPORTED_FORMAT,
            TagWriteOutcome.FILE_MISSING,
        )) {
            assertEquals(
                MetadataCommitDecision.COMMIT_LIBRARY_ONLY,
                MetadataConsistency.decide(outcome, true),
            )
            assertEquals(
                MetadataCommitDecision.ABORT_KEEP_OLD,
                MetadataConsistency.decide(outcome, false),
            )
        }
    }

    @Test fun tagWriteSupportIsMp3Only() {
        assertTrue(MetadataConsistency.tagWriteSupported("/a/b.mp3"))
        assertTrue(MetadataConsistency.tagWriteSupported("/a/B.MP3"))
        assertFalse(MetadataConsistency.tagWriteSupported("/a/b.m4a"))
        assertFalse(MetadataConsistency.tagWriteSupported("/a/b"))
        assertFalse(MetadataConsistency.tagWriteSupported("/a/mp3"))
    }

    @Test fun backupRoundTripsAlbumYearGenreAndOldBackupsStillParse() {
        val data = BackupData(
            version = BackupFormat.VERSION,
            exportedAt = 1L,
            songs = listOf(
                BackupSong(
                    videoId = "abc",
                    title = "T",
                    uploader = "A",
                    isFavourite = false,
                    album = "Album",
                    releaseYear = 2021,
                    genre = "Qawwali",
                ),
                BackupSong(
                    videoId = "def",
                    title = "T2",
                    uploader = "A2",
                    isFavourite = true,
                ),
            ),
            libraries = emptyList(),
            settings = null,
        )
        val parsed = BackupFormat.parse(BackupFormat.toJson(data))
        assertEquals("Album", parsed.songs[0].album)
        assertEquals(2021, parsed.songs[0].releaseYear)
        assertEquals("Qawwali", parsed.songs[0].genre)
        assertNull(parsed.songs[1].album)
        assertNull(parsed.songs[1].releaseYear)
        assertNull(parsed.songs[1].genre)

        // A pre-v2.69 backup has none of the keys: absent means
        // "leave the phone value alone", never a reset.
        val old = BackupFormat.parse(
            """{"version":2,"exportedAt":1,"songs":[{"videoId":"x",""" +
                """"title":"T","uploader":"A","favourite":false}],""" +
                """"libraries":[]}""",
        )
        assertNull(old.songs.single().album)
        assertNull(old.songs.single().releaseYear)

        // Hand-edited impossible values are dropped, not stored.
        val edited = BackupFormat.parse(
            """{"version":2,"exportedAt":1,"songs":[{"videoId":"x",""" +
                """"title":"T","uploader":"A","favourite":false,""" +
                """"album":"","releaseYear":1700,"genre":"G"}],""" +
                """"libraries":[]}""",
        )
        assertNull(edited.songs.single().album)
        assertNull(edited.songs.single().releaseYear)
        assertEquals("G", edited.songs.single().genre)
    }
}
