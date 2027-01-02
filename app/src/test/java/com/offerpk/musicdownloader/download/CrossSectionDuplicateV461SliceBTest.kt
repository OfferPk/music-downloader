package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.ExactCategoryCopyPolicy
import com.offerpk.musicdownloader.data.Song
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.61 slice B: Songs cross-section duplicate
 * warning.
 *
 * Duplicate audit: the v4.60 Link Doctor already
 * names a copy held in another section before
 * Download is tapped, and the exact-section
 * duplicate dialog already fires at submit time
 * when the picked section itself holds the song.
 * The gap: an explicit-section submit whose only
 * live copy sits in a different section enqueued
 * silently — no warning naming that section, no
 * keep/cancel choice. This slice closes only that
 * gap: warn which section holds it, keep-both
 * downloads a separate copy into the picked
 * section, cancel touches nothing. Never a move,
 * never a delete, sections never mix, and the
 * warning never blocks a keep-both choice.
 * Signing and library data are untouched.
 */
class CrossSectionDuplicateV461SliceBTest {

    private fun song(id: Long, category: String) = Song(
        id = id,
        videoId = "samevideo01",
        title = "Pattern title",
        uploader = "Pattern artist",
        durationSec = 240L,
        filePath = "/pattern/$category-$id.m4a",
        thumbnailPath = null,
        category = category,
    )

    private fun warning(
        copies: List<Song>,
        chosen: ContentCategory?,
        liveIds: Set<Long>,
    ) = ExactCategoryCopyPolicy.crossSectionWarning(
        copies, chosen,
    ) { it.id in liveIds }

    private fun source(rel: String): String {
        val candidates = listOf(
            File("src/main/java/com/offerpk/musicdownloader/$rel"),
            File(
                "app/src/main/java/com/offerpk/" +
                    "musicdownloader/$rel",
            ),
        )
        return candidates.firstOrNull { it.exists() }
            ?.readText() ?: error("missing source $rel")
    }

    private fun resSource(rel: String): String {
        val candidates = listOf(
            File("src/main/res/$rel"),
            File("app/src/main/res/$rel"),
        )
        return candidates.firstOrNull { it.exists() }
            ?.readText() ?: error("missing res $rel")
    }

    @Test fun naatCopyWarnsWhenSongsPicked() {
        val result = warning(
            listOf(song(2, "NAAT")),
            ContentCategory.SONGS,
            liveIds = setOf(2L),
        )
        assertEquals(
            ContentCategory.SONGS, result?.chosenSection,
        )
        assertEquals(
            listOf(ContentCategory.NAAT),
            result?.existingSections,
        )
        assertEquals(2L, result?.representative?.id)
    }

    @Test fun everyOtherSectionIsNamedInEntryOrder() {
        // Input order shuffled on purpose: the warning
        // always reads Songs, Naat, Qawwali order.
        val result = warning(
            listOf(
                song(3, "QAWWALI"),
                song(1, "SONGS"),
            ),
            ContentCategory.NAAT,
            liveIds = setOf(1L, 3L),
        )
        assertEquals(
            listOf(
                ContentCategory.SONGS,
                ContentCategory.QAWWALI,
            ),
            result?.existingSections,
        )
        // Representative is deterministic too.
        assertEquals(1L, result?.representative?.id)
    }

    @Test fun duplicateRowsInOneSectionNamedOnce() {
        val result = warning(
            listOf(song(2, "NAAT"), song(5, "NAAT")),
            ContentCategory.QAWWALI,
            liveIds = setOf(2L, 5L),
        )
        assertEquals(
            listOf(ContentCategory.NAAT),
            result?.existingSections,
        )
    }

    @Test fun liveExactCopyKeepsOldDialogOnly() {
        // Exact + other live: no cross warning, the
        // exact duplicate dialog governs alone.
        assertNull(
            warning(
                listOf(
                    song(1, "SONGS"),
                    song(2, "NAAT"),
                ),
                ContentCategory.SONGS,
                liveIds = setOf(1L, 2L),
            ),
        )
        // One live exact row among stale exact rows
        // is still an exact duplicate, not cross.
        assertNull(
            warning(
                listOf(
                    song(1, "SONGS"),
                    song(4, "SONGS"),
                    song(2, "NAAT"),
                ),
                ContentCategory.SONGS,
                liveIds = setOf(4L, 2L),
            ),
        )
    }

    @Test fun autoHasNoOtherSectionToCrossFrom() {
        assertNull(
            warning(
                listOf(song(2, "NAAT")),
                null,
                liveIds = setOf(2L),
            ),
        )
    }

    @Test fun staleOtherCopyDoesNotWarn() {
        // Row exists in Naat but its file is gone: it
        // is not really held there, so no warning and
        // the stale row is left exactly as it is.
        assertNull(
            warning(
                listOf(song(2, "NAAT")),
                ContentCategory.SONGS,
                liveIds = emptySet(),
            ),
        )
        assertNull(
            warning(
                emptyList(),
                ContentCategory.SONGS,
                liveIds = emptySet(),
            ),
        )
    }

    @Test fun staleExactPlusLiveOtherStillWarns() {
        // Keeping both repairs the picked section's
        // stale row; the live Naat copy stays put.
        val result = warning(
            listOf(song(1, "SONGS"), song(2, "NAAT")),
            ContentCategory.SONGS,
            liveIds = setOf(2L),
        )
        assertEquals(
            listOf(ContentCategory.NAAT),
            result?.existingSections,
        )
    }

    @Test fun unknownCategoryIsNeverGuessed() {
        assertNull(
            warning(
                listOf(song(9, "LEGACY")),
                ContentCategory.SONGS,
                liveIds = setOf(9L),
            ),
        )
        val result = warning(
            listOf(
                song(9, "LEGACY"),
                song(3, "QAWWALI"),
            ),
            ContentCategory.SONGS,
            liveIds = setOf(9L, 3L),
        )
        assertEquals(
            listOf(ContentCategory.QAWWALI),
            result?.existingSections,
        )
    }

    @Test fun crossStateCarriesChoiceFields() {
        val cross = DownloadState.Duplicate(
            title = "Pattern title",
            songId = 2L,
            url = "https://youtu.be/samevideo01",
            category = ContentCategory.SONGS,
            options = "snapshot",
            wifiOnly = true,
            gateOverride = true,
            gateOverrideAtMs = 123L,
            manualAsk = true,
            heldLabel = "Pattern title",
            crossSectionSections =
                listOf(ContentCategory.NAAT),
        )
        assertEquals(
            listOf(ContentCategory.NAAT),
            cross.crossSectionSections,
        )
        assertEquals(
            ContentCategory.SONGS, cross.category,
        )
        assertTrue(cross.wifiOnly)
        assertTrue(cross.gateOverride)
        assertEquals(123L, cross.gateOverrideAtMs)
        // The exact-section dialog state is unchanged:
        // no cross sections by default.
        val exact = DownloadState.Duplicate(
            "Pattern title", 1L,
            "https://youtu.be/samevideo01",
            ContentCategory.SONGS,
        )
        assertTrue(exact.crossSectionSections.isEmpty())
    }

    @Test fun engineWarnsAndHeldLinkRechecks() {
        val engine = source("download/DownloadEngine.kt")
        assertTrue(engine.contains("crossSectionWarning("))
        assertTrue(
            engine.contains("crossSectionSections ="),
        )
        // Busy slot: the link is held, not dropped,
        // and starting a held link re-runs download()
        // so the warning fires then instead of a
        // silent start.
        assertTrue(engine.contains("saveHeldLink("))
        val heldStart = engine.indexOf("fun startHeldLink(")
        assertTrue(heldStart >= 0)
        assertTrue(
            engine.substring(heldStart, heldStart + 2500)
                .contains("download("),
        )
        // Keep-both path: downloadAnyway enqueues past
        // the duplicate check, so the warning can
        // never block or loop on Chief's choice.
        val anyway = engine.indexOf("fun downloadAnyway(")
        assertTrue(anyway >= 0)
        assertTrue(
            engine.substring(anyway, anyway + 2500)
                .contains("enqueueDownload("),
        )
        // Landing stays exact-section: finish merges
        // into the picked section's row only, and a
        // live other-section copy blocks the stale
        // quarantine, so keep-both never moves or
        // deletes the copy that was already there.
        assertTrue(
            engine.contains(
                "ExactCategoryCopyPolicy.exactCopy(",
            ),
        )
        assertTrue(
            engine.contains("hasOtherLiveCategory("),
        )
    }

    @Test fun dialogOffersKeepBothOrCancelOnly() {
        val screen = source("ui/DownloadScreen.kt")
        val start = screen.indexOf(
            "is DownloadState.Duplicate -> {",
        )
        assertTrue(start >= 0)
        val dialog = screen.substring(
            start,
            screen.indexOf(
                "is DownloadState.QueuedForWifi",
                start,
            ),
        )
        assertTrue(dialog.contains("v461_cross_title"))
        assertTrue(dialog.contains("v461_cross_body"))
        assertTrue(dialog.contains("v461_cross_keep"))
        assertTrue(dialog.contains("library_cancel"))
        assertTrue(dialog.contains("downloadAnyway("))
        assertTrue(dialog.contains("clearState()"))
        // The exact-section choices survive untouched
        // in the same branch.
        assertTrue(dialog.contains("duplicate_play"))
        assertTrue(dialog.contains("duplicate_anyway"))
        // No move/delete machinery in this dialog:
        // keep downloads a separate copy, cancel and
        // dismiss only clear the state.
        assertFalse(dialog.contains(".delete("))
        assertFalse(dialog.contains("relocate"))
        assertFalse(dialog.contains("deleteSong"))
        // Section names come from the localized
        // labels in fixed entry order (360px EN/UR).
        assertTrue(dialog.contains("ContentCategory.entries"))
        assertTrue(dialog.contains("labelRes"))
    }

    @Test fun crossStringsExistInEnglishAndUrdu() {
        val en = resSource("values/strings.xml")
        val ur = resSource("values-ur/strings.xml")
        val keys = Regex("name=\"(v461_cross_[^\"]+)\"")
            .findAll(en).map { it.groupValues[1] }.toList()
        assertEquals(3, keys.size)
        assertEquals(keys.size, keys.distinct().size)
        for (key in keys) {
            assertTrue("missing UR $key", ur.contains(key))
        }
        // Title, existing section(s) and picked
        // section placeholders survive translation.
        val enBody = en.lineSequence()
            .first { it.contains("v461_cross_body") }
        val urBody = ur.lineSequence()
            .first { it.contains("v461_cross_body") }
        val args = Regex("%\\d+\\$[sd]")
        assertEquals(
            args.findAll(enBody).map { it.value }.toSet(),
            args.findAll(urBody).map { it.value }.toSet(),
        )
        assertTrue(enBody.contains("not be moved or deleted"))
        assertTrue(ur.contains("دونوں رکھیں"))
    }
}
