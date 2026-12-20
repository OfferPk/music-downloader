package com.offerpk.musicdownloader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Relink rules (v3.10): a missing row is paired with an orphan
 * file only on an exact id or a unique title, never across
 * sections, and ambiguity pairs nothing. The plan is read-only:
 * applying it is the caller's confirmed action.
 */
class RelinkPlannerTest {

    private fun song(
        id: Long,
        videoId: String,
        title: String,
        category: String = "SONGS",
        trashedAt: Long? = null,
    ) = Song(
        id = id,
        videoId = videoId,
        title = title,
        uploader = "Uploader",
        durationSec = 180L,
        filePath = "/gone/$videoId.mp3",
        thumbnailPath = null,
        category = category,
        trashedAt = trashedAt,
    )

    private fun orphan(
        name: String,
        folder: ContentCategory? = ContentCategory.SONGS,
        size: Long = 1_000L,
        dir: String = "/music/${folder?.folder ?: ""}",
    ) = OrphanFile(
        path = "$dir/$name",
        displayName = name,
        sizeBytes = size,
        folderCategory = folder,
    )

    @Test fun videoIdReadFromEveryNameForm() {
        assertEquals(
            "dQw4w9WgXcQ",
            RelinkPlanner.videoIdInName("dQw4w9WgXcQ.mp3"),
        )
        assertEquals(
            "dQw4w9WgXcQ",
            RelinkPlanner.videoIdInName("dQw4w9WgXcQ (1).mp3"),
        )
        assertEquals(
            "dQw4w9WgXcQ",
            RelinkPlanner.videoIdInName(
                "My Song [dQw4w9WgXcQ].m4a",
            ),
        )
        assertEquals(
            "dQw4w9WgXcQ",
            RelinkPlanner.videoIdInName(
                "My Song [dQw4w9WgXcQ] (2).mp3",
            ),
        )
        // A title word of id length is not an id.
        assertNull(
            RelinkPlanner.videoIdInName("abcdefghijk song.mp3"),
        )
        assertNull(RelinkPlanner.videoIdInName("My Song.mp3"))
    }

    @Test fun titleReadFromNameStripsIdAndCopySuffix() {
        assertEquals(
            "My Song",
            RelinkPlanner.titleInName("My Song [dQw4w9WgXcQ].mp3"),
        )
        assertEquals(
            "My Song",
            RelinkPlanner.titleInName("My Song (1).mp3"),
        )
        assertEquals(
            "",
            RelinkPlanner.titleInName("dQw4w9WgXcQ.mp3"),
        )
    }

    @Test fun exactIdPairsMissingSongWithOrphan() {
        val missing = song(1L, "dQw4w9WgXcQ", "My Song")
        val file = orphan("dQw4w9WgXcQ.mp3")
        val plan = RelinkPlanner.plan(
            listOf(missing), listOf(file), emptySet(),
        )
        assertEquals(1, plan.matches.size)
        assertEquals(RelinkReason.EXACT_ID, plan.matches[0].reason)
        assertEquals(file.path, plan.matches[0].orphan.path)
        assertTrue(plan.unmatchedMissing.isEmpty())
        assertTrue(plan.unmatchedOrphans.isEmpty())
    }

    @Test fun exactIdNeverCrossesSections() {
        // A Naat-folder file must never relink a Songs row, even
        // with the exact id: sections stay separate everywhere.
        val missing = song(1L, "dQw4w9WgXcQ", "My Song", "SONGS")
        val file = orphan(
            "dQw4w9WgXcQ.mp3", folder = ContentCategory.NAAT,
        )
        val plan = RelinkPlanner.plan(
            listOf(missing), listOf(file), emptySet(),
        )
        assertTrue(plan.matches.isEmpty())
        assertEquals(listOf(missing), plan.unmatchedMissing)
        assertEquals(listOf(file), plan.unmatchedOrphans)
    }

    @Test fun sameSectionCopyPreferredOverNeutralRoot() {
        val missing = song(1L, "dQw4w9WgXcQ", "My Song")
        val root = orphan("dQw4w9WgXcQ.mp3", folder = null)
        val section = orphan("dQw4w9WgXcQ.mp3")
        val plan = RelinkPlanner.plan(
            listOf(missing), listOf(root, section), emptySet(),
        )
        assertEquals(section.path, plan.matches.single().orphan.path)
        // The spare copy stays listed, never deleted or hidden.
        assertEquals(listOf(root), plan.unmatchedOrphans)
    }

    @Test fun neutralRootFileCanRelinkAnySection() {
        val missing = song(1L, "dQw4w9WgXcQ", "Naat One", "NAAT")
        val root = orphan("dQw4w9WgXcQ.mp3", folder = null)
        val plan = RelinkPlanner.plan(
            listOf(missing), listOf(root), emptySet(),
        )
        assertEquals(1, plan.matches.size)
    }

    @Test fun uniqueTitlePairsWhenNameHasNoId() {
        val missing = song(1L, "dQw4w9WgXcQ", "My Song!")
        val file = orphan("my song.mp3")
        val plan = RelinkPlanner.plan(
            listOf(missing), listOf(file), emptySet(),
        )
        assertEquals(1, plan.matches.size)
        assertEquals(
            RelinkReason.UNIQUE_TITLE, plan.matches[0].reason,
        )
    }

    @Test fun ambiguousTitlePairsNothing() {
        // Two missing songs share the title: guessing which
        // recording this file is would attach the wrong audio
        // to a row's favourite and playlists.
        val a = song(1L, "aaaaaaaaaaa", "Same Title")
        val b = song(2L, "bbbbbbbbbbb", "Same Title")
        val file = orphan("Same Title.mp3")
        val plan = RelinkPlanner.plan(
            listOf(a, b), listOf(file), emptySet(),
        )
        assertTrue(plan.matches.isEmpty())
        assertEquals(2, plan.unmatchedMissing.size)
        assertEquals(listOf(file), plan.unmatchedOrphans)
    }

    @Test fun twoTitleFilesForOneSongPairNothing() {
        val missing = song(1L, "dQw4w9WgXcQ", "My Song")
        val one = orphan("My Song.mp3")
        val two = orphan("My Song.m4a")
        val plan = RelinkPlanner.plan(
            listOf(missing), listOf(one, two), emptySet(),
        )
        assertTrue(plan.matches.isEmpty())
        assertEquals(2, plan.unmatchedOrphans.size)
    }

    @Test fun referencedAndEmptyAndNonAudioFilesAreIgnored() {
        val missing = song(1L, "dQw4w9WgXcQ", "My Song")
        val inUse = orphan("dQw4w9WgXcQ.mp3")
        val empty = orphan(
            "dQw4w9WgXcQ.m4a", size = 0L, dir = "/other",
        )
        val thumb = orphan("dQw4w9WgXcQ.jpg", dir = "/thumb")
        val plan = RelinkPlanner.plan(
            listOf(missing),
            listOf(inUse, empty, thumb),
            referencedPaths = setOf(inUse.path),
        )
        assertTrue(plan.matches.isEmpty())
        assertTrue(plan.unmatchedOrphans.isEmpty())
    }

    @Test fun trashedSongsAreNeverRelinked() {
        val trashed = song(
            1L, "dQw4w9WgXcQ", "My Song", trashedAt = 123L,
        )
        val file = orphan("dQw4w9WgXcQ.mp3")
        val plan = RelinkPlanner.plan(
            listOf(trashed), listOf(file), emptySet(),
        )
        assertTrue(plan.matches.isEmpty())
        assertTrue(plan.unmatchedMissing.isEmpty())
    }

    @Test fun importableNeedsSectionFolderAndNewId() {
        val inSection = orphan("Brand New.mp3")
        val inRoot = orphan("Root Song.mp3", folder = null)
        val spare = orphan("dQw4w9WgXcQ.mp3", dir = "/spare")
        val plan = RelinkPlanner.plan(
            missingSongs = emptyList(),
            orphans = listOf(inSection, inRoot, spare),
            referencedPaths = emptySet(),
            libraryVideoIds = setOf("dQw4w9WgXcQ"),
        )
        // All three stay listed as orphans...
        assertEquals(3, plan.unmatchedOrphans.size)
        // ...but only the section-folder file with no library
        // row may be imported. The root file's section is
        // unknown and the spare copy already has a row.
        assertEquals(listOf(inSection), plan.importableOrphans)
    }

    @Test fun oneFileRelinksAtMostOneSong() {
        val a = song(1L, "dQw4w9WgXcQ", "My Song")
        val b = song(2L, "dQw4w9WgXcQ", "My Song Copy")
        val file = orphan("dQw4w9WgXcQ.mp3")
        val plan = RelinkPlanner.plan(
            listOf(a, b), listOf(file), emptySet(),
        )
        assertEquals(1, plan.matches.size)
        assertEquals(1, plan.unmatchedMissing.size)
    }
}
