package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TikTok songs in the main library (v3.12): id/title parsing
 * from the file name this engine has always written, section
 * resolution that never mixes Songs/Naat/Qawwali, and the
 * one-time backfill plan that adds rows for songs downloaded
 * before v3.12 without resurrecting deleted ones or
 * duplicating known ones.
 */
class TikTokLibraryTest {

    private fun entry(
        name: String,
        folder: String = "TikTok",
        size: Long = 1_000L,
        modified: Long = 100L,
    ) = TikTokLibrary.Entry(
        path = "/music/TikTok/$folder/$name",
        fileName = name,
        parentFolder = folder,
        sizeBytes = size,
        modifiedAt = modified,
    )

    @Test fun videoIdAndTitleComeFromFileName() {
        val name = "Meri Kahani-7711652147909250318.mp3"
        assertEquals(
            "7711652147909250318",
            TikTokLibrary.videoIdFromFileName(name),
        )
        assertEquals(
            "Meri Kahani",
            TikTokLibrary.titleFromFileName(name),
        )
        // Titled public form parses too.
        assertEquals(
            "7711652147909250318",
            TikTokLibrary.videoIdFromFileName(
                "Meri Kahani [7711652147909250318].mp3",
            ),
        )
        assertEquals(
            "Meri Kahani",
            TikTokLibrary.titleFromFileName(
                "Meri Kahani [7711652147909250318].mp3",
            ),
        )
    }

    @Test fun nonTikTokNamesNeverParse() {
        // YouTube id name, short digit tail, no id at all.
        assertNull(TikTokLibrary.videoIdFromFileName("dQw4w9WgXcQ.mp3"))
        assertNull(TikTokLibrary.videoIdFromFileName("Song-12345.mp3"))
        assertNull(TikTokLibrary.videoIdFromFileName("Song.mp3"))
        assertFalse(TikTokLibrary.isTikTokVideoId("dQw4w9WgXcQ"))
        assertFalse(TikTokLibrary.isTikTokVideoId(null))
        assertTrue(
            TikTokLibrary.isTikTokVideoId("7711652147909250318"),
        )
    }

    @Test fun explicitChoiceAlwaysWins() {
        assertEquals(
            ContentCategory.SONGS,
            TikTokLibrary.resolveCategory(
                explicit = ContentCategory.SONGS,
                existingCategoryName = "NAAT",
                title = "Naat Sharif",
                uploader = "",
            ),
        )
        assertEquals(
            ContentCategory.QAWWALI,
            TikTokLibrary.resolveCategory(
                explicit = ContentCategory.QAWWALI,
                existingCategoryName = null,
                title = "Anything",
                uploader = "",
            ),
        )
    }

    @Test fun redownloadKeepsExistingSection() {
        // No chip: a Naat row stays Naat even if the new title
        // would classify as a plain song.
        assertEquals(
            ContentCategory.NAAT,
            TikTokLibrary.resolveCategory(
                explicit = null,
                existingCategoryName = "NAAT",
                title = "Plain Title",
                uploader = "",
            ),
        )
        // Existing SONGS does not block classification.
        assertEquals(
            ContentCategory.NAAT,
            TikTokLibrary.resolveCategory(
                explicit = null,
                existingCategoryName = "SONGS",
                title = "Naat Sharif",
                uploader = "",
            ),
        )
        assertEquals(
            ContentCategory.SONGS,
            TikTokLibrary.resolveCategory(
                explicit = null,
                existingCategoryName = null,
                title = "Plain Title",
                uploader = "",
            ),
        )
    }

    @Test fun existingFileSectionFromFolderThenTitle() {
        assertEquals(
            ContentCategory.NAAT,
            TikTokLibrary.categoryForExisting("Naat", "Plain"),
        )
        assertEquals(
            ContentCategory.QAWWALI,
            TikTokLibrary.categoryForExisting("Qawwali", "Plain"),
        )
        // Root folder: classify from the title.
        assertEquals(
            ContentCategory.NAAT,
            TikTokLibrary.categoryForExisting(
                "TikTok",
                "Naat Sharif",
            ),
        )
        assertEquals(
            ContentCategory.SONGS,
            TikTokLibrary.categoryForExisting("TikTok", "Plain"),
        )
        // An unknown folder is not a section.
        assertEquals(
            ContentCategory.SONGS,
            TikTokLibrary.categoryForExisting("MovedDuplicates", "Plain"),
        )
    }

    @Test fun backfillPlansUnknownSongsOldestFirst() {
        val plan = TikTokLibrary.planBackfill(
            entries = listOf(
                entry(
                    "Newer-7711652147909250319.mp3",
                    modified = 200L,
                ),
                entry(
                    "Older-7711652147909250318.mp3",
                    folder = "Naat",
                    modified = 100L,
                ),
            ),
            knownVideoIds = emptySet(),
            knownPaths = emptySet(),
        )
        assertEquals(2, plan.size)
        assertEquals("Older", plan[0].title)
        assertEquals(ContentCategory.NAAT, plan[0].category)
        assertEquals("Newer", plan[1].title)
        assertEquals(ContentCategory.SONGS, plan[1].category)
    }

    @Test fun backfillNeverResurrectsOrDuplicates() {
        val known = entry("Known-7711652147909250318.mp3")
        val byPath = entry("Imported-7711652147909250320.mp3")
        val plan = TikTokLibrary.planBackfill(
            entries = listOf(known, byPath),
            // Live or trashed row with this id: never again.
            knownVideoIds = setOf("7711652147909250318"),
            // Row already points at this exact file.
            knownPaths = setOf(byPath.path),
        )
        assertTrue(plan.isEmpty())
    }

    @Test fun backfillSkipsEmptyAndForeignFiles() {
        val plan = TikTokLibrary.planBackfill(
            entries = listOf(
                entry("Empty-7711652147909250318.mp3", size = 0L),
                entry("dQw4w9WgXcQ.mp3"),
                entry("Notes.txt"),
                entry("Real-7711652147909250319.mp3"),
            ),
            knownVideoIds = emptySet(),
            knownPaths = emptySet(),
        )
        assertEquals(1, plan.size)
        assertEquals("Real", plan[0].title)
    }

    @Test fun sameSongInTwoFoldersPlansOnceSectionCopyWins() {
        val plan = TikTokLibrary.planBackfill(
            entries = listOf(
                // Root copy is newer, section copy still wins:
                // the row must point at the section file so
                // playback queues never mix.
                entry(
                    "Song-7711652147909250318.mp3",
                    modified = 300L,
                ),
                entry(
                    "Song-7711652147909250318.mp3",
                    folder = "Qawwali",
                    modified = 100L,
                ),
            ),
            knownVideoIds = emptySet(),
            knownPaths = emptySet(),
        )
        assertEquals(1, plan.size)
        assertEquals(ContentCategory.QAWWALI, plan[0].category)
        assertEquals(
            "/music/TikTok/Qawwali/Song-7711652147909250318.mp3",
            plan[0].entry.path,
        )
    }
}
