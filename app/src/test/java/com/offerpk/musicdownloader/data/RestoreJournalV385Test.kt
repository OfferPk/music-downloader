package com.offerpk.musicdownloader.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * v3.85 Slice A: restore journal pref-string -> atomic file
 * (migration, corrupt = no undo offer), in-progress marker
 * surviving a crash without rollback/delete, and the
 * category-move hook contract (fail = label/count truthful).
 */
class RestoreJournalV385Test {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun journal(restoredAt: Long): RestoreUndoJournal {
        val before = SongRestoreState(
            songId = 7L,
            isFavourite = false,
            favoritedAt = null,
            category = "SONGS",
            durationSec = 0L,
            qualityLabel = null,
            title = "Title",
            uploader = "Artist",
            album = null,
            releaseYear = null,
            genre = null,
            customArtworkPath = null,
            playCount = 1,
            lastPlayedAt = null,
        )
        return RestoreUndoJournal(
            restoredAt = restoredAt,
            songs = listOf(
                SongUndoEntry(
                    before,
                    before.copy(isFavourite = true, category = "NAAT"),
                ),
            ),
        )
    }

    private fun store(
        dir: File,
        legacy: () -> String = { "" },
        clear: () -> Unit = {},
    ) = RestoreJournalStore(dir, legacy, clear)

    @Test fun legacyPrefMigratesToFileThenPrefClears() {
        val dir = tmp.newFolder("backup")
        var legacy = RestoreUndoJournalCodec.encode(journal(111L))
        val store = store(dir, { legacy }, { legacy = "" })

        assertEquals(journal(111L), store.readJournal())
        assertTrue(
            File(dir, RestoreJournalStore.JOURNAL_FILE_NAME).isFile,
        )
        assertEquals("", legacy)
        // File alone now serves the journal (pref already gone).
        assertEquals(journal(111L), store(dir).readJournal())
        assertTrue(store(dir).state().undoAvailable)
    }

    @Test fun corruptLegacyOffersNoUndoAndKeepsBytes() {
        val dir = tmp.newFolder("backup")
        var legacy = "not json at all {"
        val store = store(dir, { legacy }, { legacy = "" })

        assertNull(store.readJournal())
        assertFalse(store.state().undoAvailable)
        // Zero deletion: unreadable legacy bytes stay put.
        assertEquals("not json at all {", legacy)
        assertFalse(
            File(dir, RestoreJournalStore.JOURNAL_FILE_NAME).exists(),
        )
    }

    @Test fun writeReadReplaceAndClearJournal() {
        val dir = tmp.newFolder("backup")
        var legacy = RestoreUndoJournalCodec.encode(journal(1L))
        val store = store(dir, { legacy }, { legacy = "" })

        assertTrue(store.writeJournal(journal(222L)))
        assertEquals("", legacy)
        assertEquals(journal(222L), store.readJournal())

        // Empty import replaces the journal with nothing.
        assertTrue(store.writeJournal(null))
        assertNull(store.readJournal())
        assertFalse(store.state().undoAvailable)
    }

    @Test fun corruptMainServesLastGoodBakAndQuarantines() {
        val dir = tmp.newFolder("backup")
        val store = store(dir)
        assertTrue(store.writeJournal(journal(1L)))
        assertTrue(store.writeJournal(journal(2L)))
        val main = File(dir, RestoreJournalStore.JOURNAL_FILE_NAME)
        main.writeText("torn write {{{")

        // Last-good .bak (journal 1) is served, corrupt main is
        // quarantined aside, never deleted.
        assertEquals(journal(1L), store.readJournal())
        assertTrue(
            dir.listFiles().orEmpty().any {
                it.name.contains(".corrupt-")
            },
        )
    }

    @Test fun corruptMainAndBakOfferNoUndo() {
        val dir = tmp.newFolder("backup")
        val store = store(dir)
        assertTrue(store.writeJournal(journal(1L)))
        assertTrue(store.writeJournal(journal(2L)))
        File(dir, RestoreJournalStore.JOURNAL_FILE_NAME)
            .writeText("garbage")
        File(
            dir,
            RestoreJournalStore.JOURNAL_FILE_NAME + ".bak",
        ).writeText("also garbage")

        assertNull(store.readJournal())
        assertFalse(store.state().undoAvailable)
    }

    @Test fun markerSurvivesRestartAndClearsOnComplete() {
        val dir = tmp.newFolder("backup")
        assertTrue(store(dir).markInProgress(1234L, 45))

        // A fresh store (app restarted after a crash) sees it.
        val afterCrash = store(dir)
        assertEquals(
            RestoreJournalStore.InProgress(1234L, 45),
            afterCrash.inProgress(),
        )
        assertEquals(
            RestoreJournalStore.InProgress(1234L, 45),
            afterCrash.state().inProgress,
        )

        afterCrash.clearInProgress()
        assertNull(store(dir).inProgress())
    }

    @Test fun corruptMarkerStillReportsInterrupted() {
        val dir = tmp.newFolder("backup")
        File(dir, RestoreJournalStore.MARKER_FILE_NAME)
            .writeText("torn")
        val marker = store(dir).inProgress()
        assertNotNull(marker)
        assertEquals(0L, marker!!.startedAtMs)
        assertNull(marker.songsTotal)
    }

    @Test fun markerNeverTouchesJournal() {
        val dir = tmp.newFolder("backup")
        val store = store(dir)
        assertTrue(store.writeJournal(journal(9L)))
        assertTrue(store.markInProgress(99L, 3))

        val state = store.state()
        assertEquals(journal(9L), state.journal)
        assertNotNull(state.inProgress)

        // Dismiss/complete clears only the marker.
        store.clearInProgress()
        assertEquals(journal(9L), store.readJournal())
        assertNull(store.inProgress())
    }

    @Test fun categoryMoveWithoutHookUsesFallback() = runBlocking {
        var fallbackRan = false
        val moved = applyCategoryMove(
            hook = null,
            songId = 7L,
            fromCategory = "SONGS",
            toCategory = "NAAT",
            fallbackSetCategory = { fallbackRan = true },
            verifyCategory = { "SONGS" },
        )
        assertTrue(moved)
        assertTrue(fallbackRan)
    }

    @Test fun categoryMoveHookSuccessVerified() = runBlocking {
        var seen: Triple<Long, String, String>? = null
        var fallbackRan = false
        val moved = applyCategoryMove(
            hook = { id, from, to ->
                seen = Triple(id, from, to)
                true
            },
            songId = 7L,
            fromCategory = "SONGS",
            toCategory = "QAWWALI",
            fallbackSetCategory = { fallbackRan = true },
            verifyCategory = { "QAWWALI" },
        )
        assertTrue(moved)
        assertEquals(Triple(7L, "SONGS", "QAWWALI"), seen)
        assertFalse(fallbackRan)
    }

    @Test fun categoryMoveHookClaimingSuccessWithoutLabelFails() =
        runBlocking {
            // Hook says true but the label never landed: the
            // move must count as failed, never as restored.
            val moved = applyCategoryMove(
                hook = { _, _, _ -> true },
                songId = 7L,
                fromCategory = "SONGS",
                toCategory = "NAAT",
                fallbackSetCategory = {},
                verifyCategory = { "SONGS" },
            )
            assertFalse(moved)
        }

    @Test fun categoryMoveHookFalseAndThrowFail() = runBlocking {
        assertFalse(
            applyCategoryMove(
                hook = { _, _, _ -> false },
                songId = 7L,
                fromCategory = "NAAT",
                toCategory = "SONGS",
                fallbackSetCategory = {},
                verifyCategory = { "SONGS" },
            ),
        )
        assertFalse(
            applyCategoryMove(
                hook = { _, _, _ -> error("disk full") },
                songId = 7L,
                fromCategory = "NAAT",
                toCategory = "SONGS",
                fallbackSetCategory = {},
                verifyCategory = { "SONGS" },
            ),
        )
    }
}
