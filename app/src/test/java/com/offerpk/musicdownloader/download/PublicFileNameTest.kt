package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Public title file names (v3.11): "<Title> [<id>].<ext>" for
 * new downloads, and a confirmation-only rename plan for the
 * public files already on the phone. A hand-renamed file, a
 * private file and a wrong-section file are never renamed.
 */
class PublicFileNameTest {

    @Test fun titledNameCarriesTitleAndBracketId() {
        assertEquals(
            "My Song [dQw4w9WgXcQ].mp3",
            PublicFileName.displayName(
                "My Song", "dQw4w9WgXcQ", "mp3",
            ),
        )
        assertEquals(
            "My Song [dQw4w9WgXcQ].m4a",
            PublicFileName.displayName(
                "My Song", "dQw4w9WgXcQ", ".M4A",
            ),
        )
    }

    @Test fun illegalCharactersAndClutterAreRemoved() {
        assertEquals(
            "A B C [dQw4w9WgXcQ].mp3",
            PublicFileName.displayName(
                "A/B: C? [Official Video]",
                "dQw4w9WgXcQ",
                "mp3",
            ),
        )
        // Leading dots would hide the file; trailing dots
        // break on FAT car-USB sticks.
        assertEquals(
            "Hidden Song [dQw4w9WgXcQ].mp3",
            PublicFileName.displayName(
                "...Hidden Song...",
                "dQw4w9WgXcQ",
                "mp3",
            ),
        )
    }

    @Test fun blankTitleFallsBackToLegacyIdName() {
        assertEquals(
            "dQw4w9WgXcQ.mp3",
            PublicFileName.displayName("", "dQw4w9WgXcQ", "mp3"),
        )
        assertEquals(
            "My Song.mp3",
            PublicFileName.displayName("My Song", "", "mp3"),
        )
        assertEquals(
            "My Song [dQw4w9WgXcQ].mp3",
            PublicFileName.displayName(
                "My Song", "dQw4w9WgXcQ", "not an ext!",
            ),
        )
    }

    @Test fun urduTitleKeptAndByteBudgetRespected() {
        val urdu = "میرا گانا ".repeat(40).trim()
        val name = PublicFileName.displayName(
            urdu, "dQw4w9WgXcQ", "mp3",
        )
        assertTrue(name.startsWith("میرا گانا"))
        assertTrue(name.endsWith(" [dQw4w9WgXcQ].mp3"))
        assertTrue(
            name.toByteArray(Charsets.UTF_8).size <=
                PublicFileName.MAX_NAME_BYTES,
        )
    }

    @Test fun longTitleTruncatesButIdStaysWhole() {
        val name = PublicFileName.displayName(
            "x".repeat(500), "dQw4w9WgXcQ", "mp3",
        )
        assertTrue(name.endsWith(" [dQw4w9WgXcQ].mp3"))
        assertTrue(
            name.toByteArray(Charsets.UTF_8).size <=
                PublicFileName.MAX_NAME_BYTES,
        )
    }

    @Test fun sameTitleDifferentSongsNeverCollide() {
        val a = PublicFileName.displayName(
            "Same", "aaaaaaaaaaa", "mp3",
        )
        val b = PublicFileName.displayName(
            "Same", "bbbbbbbbbbb", "mp3",
        )
        assertTrue(a != b)
    }

    private fun song(
        id: Long = 1L,
        videoId: String = "dQw4w9WgXcQ",
        title: String = "My Song",
        category: String = "SONGS",
        path: String =
            "/storage/emulated/0/Music/MusicDownloader/" +
                "Songs/dQw4w9WgXcQ.mp3",
        trashedAt: Long? = null,
    ) = Song(
        id = id,
        videoId = videoId,
        title = title,
        uploader = "Uploader",
        durationSec = 180L,
        filePath = path,
        thumbnailPath = null,
        category = category,
        trashedAt = trashedAt,
    )

    @Test fun legacyPublicFileIsPlannedForTitleRename() {
        val plan = PublicRenamePlanner.plan(listOf(song()))
        assertEquals(1, plan.size)
        assertEquals("dQw4w9WgXcQ.mp3", plan[0].currentName)
        assertEquals(
            "My Song [dQw4w9WgXcQ].mp3", plan[0].desiredName,
        )
    }

    @Test fun staleBracketTitleIsPlannedAgain() {
        val plan = PublicRenamePlanner.plan(
            listOf(
                song(
                    path = "/storage/emulated/0/Music/" +
                        "MusicDownloader/Songs/" +
                        "Old Title [dQw4w9WgXcQ].mp3",
                ),
            ),
        )
        assertEquals(1, plan.size)
        assertEquals(
            "My Song [dQw4w9WgXcQ].mp3", plan[0].desiredName,
        )
    }

    @Test fun alreadyTitledFileIsNotPlanned() {
        val plan = PublicRenamePlanner.plan(
            listOf(
                song(
                    path = "/storage/emulated/0/Music/" +
                        "MusicDownloader/Songs/" +
                        "My Song [dQw4w9WgXcQ].mp3",
                ),
            ),
        )
        assertTrue(plan.isEmpty())
    }

    @Test fun handRenamedFileIsNeverTouched() {
        // No id of this song in the name: the user's own name
        // wins, even in the public section folder.
        val plan = PublicRenamePlanner.plan(
            listOf(
                song(
                    path = "/storage/emulated/0/Music/" +
                        "MusicDownloader/Songs/" +
                        "My Favourite Name.mp3",
                ),
            ),
        )
        assertTrue(plan.isEmpty())
    }

    @Test fun privateAndWrongSectionFilesAreSkipped() {
        val private = song(
            id = 1L,
            path = "/storage/emulated/0/Android/data/" +
                "com.offerpk.musicdownloader/files/Music/" +
                "MusicDownloader/Songs/dQw4w9WgXcQ.mp3",
        )
        val wrongSection = song(
            id = 2L,
            videoId = "aaaaaaaaaaa",
            category = "NAAT",
            path = "/storage/emulated/0/Music/" +
                "MusicDownloader/Songs/aaaaaaaaaaa.mp3",
        )
        val root = song(
            id = 3L,
            videoId = "bbbbbbbbbbb",
            path = "/storage/emulated/0/Music/" +
                "MusicDownloader/bbbbbbbbbbb.mp3",
        )
        val trashed = song(id = 4L, trashedAt = 99L)
        val reference = song(
            id = 5L, path = "content://media/external/123",
        )
        val plan = PublicRenamePlanner.plan(
            listOf(private, wrongSection, root, trashed, reference),
        )
        assertTrue(plan.isEmpty())
    }

    @Test fun publicSectionPathDetection() {
        assertTrue(
            PublicRenamePlanner.isPublicSectionPath(
                "/storage/emulated/0/Music/MusicDownloader/" +
                    "Naat/x.mp3",
                ContentCategory.NAAT,
            ),
        )
        assertFalse(
            PublicRenamePlanner.isPublicSectionPath(
                "/storage/emulated/0/Music/MusicDownloader/" +
                    "Naat/x.mp3",
                ContentCategory.SONGS,
            ),
        )
        assertFalse(
            PublicRenamePlanner.isPublicSectionPath(
                "/storage/emulated/0/Android/data/pkg/files/" +
                    "Music/MusicDownloader/Songs/x.mp3",
                ContentCategory.SONGS,
            ),
        )
    }

    @Test fun carriesSongIdForms() {
        assertTrue(
            PublicRenamePlanner.carriesSongId(
                "dQw4w9WgXcQ.mp3", "dQw4w9WgXcQ",
            ),
        )
        assertTrue(
            PublicRenamePlanner.carriesSongId(
                "Title [dQw4w9WgXcQ] (1).mp3", "dQw4w9WgXcQ",
            ),
        )
        assertTrue(
            PublicRenamePlanner.carriesSongId(
                "Title-dQw4w9WgXcQ.mp3", "dQw4w9WgXcQ",
            ),
        )
        assertFalse(
            PublicRenamePlanner.carriesSongId(
                "Title [aaaaaaaaaaa].mp3", "dQw4w9WgXcQ",
            ),
        )
        assertFalse(
            PublicRenamePlanner.carriesSongId(
                "dQw4w9WgXcQ.mp3", "",
            ),
        )
    }

    @Test fun sharedPathIsNeverPlannedForRename() {
        // v3.28: a duplicate row sharing the file — renaming
        // and updating one row would break the other.
        val plan = PublicRenamePlanner.plan(
            listOf(song(id = 1L), song(id = 2L)),
        )
        assertTrue(plan.isEmpty())
    }

    @Test fun pathSharedWithTrashedRowIsNeverPlanned() {
        // v3.28: the trashed copy still points at this path;
        // it must be restorable after any rename round.
        val plan = PublicRenamePlanner.plan(
            listOf(
                song(id = 1L),
                song(id = 2L, trashedAt = 99L),
            ),
        )
        assertTrue(plan.isEmpty())
        // The same live song alone is still planned.
        assertEquals(
            1,
            PublicRenamePlanner.plan(listOf(song(id = 1L))).size,
        )
    }
}
