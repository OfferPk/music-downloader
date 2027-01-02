package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.SettingsStore
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.59 slice B: Songs batch (playlist) preview.
 *
 * Audit gaps closed: the 200-link reparse cap
 * silently dropping confirmed songs past 200, no
 * owned/queued duplicate marking in the preview,
 * no storage verdict, no section lock in the
 * dialog (Auto could mix sections per title), and
 * no loading/error state. Owned marking is
 * exact-section + real file, owned/queued start
 * deselected but may be reselected, the estimate
 * excludes owned/queued bytes, storage warns but
 * never blocks, and confirming queues in chunks
 * with honest refusal counts. Nothing is deleted;
 * signing and library data are untouched.
 */
class PlaylistPreviewV459SliceBTest {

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

    // ---- Marking + default selection ----

    @Test fun ownedWinsOverQueuedAndNewIsNew() {
        val owned = setOf("a")
        val queued = setOf("a", "b")
        assertEquals(
            PlaylistPreviewPolicy.Mark.OWNED,
            PlaylistPreviewPolicy.mark("a", owned, queued),
        )
        assertEquals(
            PlaylistPreviewPolicy.Mark.QUEUED,
            PlaylistPreviewPolicy.mark("b", owned, queued),
        )
        assertEquals(
            PlaylistPreviewPolicy.Mark.NEW,
            PlaylistPreviewPolicy.mark("c", owned, queued),
        )
    }

    @Test fun countsAreDistinctAndSumToTotal() {
        val counts = PlaylistPreviewPolicy.counts(
            listOf("a", "b", "c", "c", "d"),
            ownedIds = setOf("a"),
            queuedIds = setOf("b"),
        )
        assertEquals(1, counts.owned)
        assertEquals(1, counts.queued)
        assertEquals(2, counts.new)
        assertEquals(4, counts.total)
    }

    @Test fun defaultDeselectsOwnedAndQueued() {
        val selected = PlaylistPreviewPolicy
            .defaultSelected(
                listOf("a", "b", "c", "d"),
                ownedIds = setOf("a"),
                queuedIds = setOf("b"),
            )
        assertEquals(setOf("c", "d"), selected)
    }

    @Test fun reselectOwnedAndQueuedIsAllowed() {
        var selected = PlaylistPreviewPolicy
            .defaultSelected(
                listOf("a", "b", "c"),
                ownedIds = setOf("a"),
                queuedIds = setOf("b"),
            )
        selected = PlaylistPreviewPolicy
            .toggle(selected, "a", checked = true)
        selected = PlaylistPreviewPolicy
            .toggle(selected, "b", checked = true)
        assertEquals(setOf("a", "b", "c"), selected)
        selected = PlaylistPreviewPolicy
            .toggle(selected, "a", checked = false)
        assertEquals(setOf("b", "c"), selected)
    }

    @Test fun lockedSectionDefaultsToSongsNeverAuto() {
        assertEquals(
            ContentCategory.SONGS,
            PlaylistPreviewPolicy.lockedSection(null),
        )
        assertEquals(
            ContentCategory.NAAT,
            PlaylistPreviewPolicy
                .lockedSection(ContentCategory.NAAT),
        )
        assertEquals(
            ContentCategory.QAWWALI,
            PlaylistPreviewPolicy
                .lockedSection(ContentCategory.QAWWALI),
        )
    }

    // ---- Estimate excludes owned/queued ----

    @Test fun estimateExcludesOwnedQueuedUnselected() {
        val entries = listOf(
            "owned" to 600L,
            "queued" to 600L,
            "new" to 240L,
            "unknown" to 0L,
            "unselected" to 600L,
        )
        val estimate = PlaylistPreviewPolicy.estimate(
            SettingsStore.QUALITY_MP3_128,
            entries,
            selected = setOf(
                "owned", "queued", "new", "unknown",
            ),
            ownedIds = setOf("owned"),
            queuedIds = setOf("queued"),
        )
        // Only the new 4-minute song counts: 3.84 MB.
        assertEquals(3.84, estimate.totalMb, 0.0001)
        assertEquals(1, estimate.knownCount)
        assertEquals(1, estimate.unknownCount)
    }

    // ---- Storage verdict: warn, never block ----

    private fun estimateOf(
        totalMb: Double,
        known: Int,
        unknown: Int,
    ) = DownloadQualityPolicy.PlaylistEstimate(
        totalMb, known, unknown,
    )

    @Test fun storageFitsWithReserveAndKnownLengths() {
        val result = PlaylistPreviewPolicy
            .storageAssessment(
                estimateOf(10.0, known = 3, unknown = 0),
                freeBytes = 200_000_000L,
            )
        assertEquals(
            PlaylistPreviewPolicy.StorageVerdict.FITS,
            result.verdict,
        )
        assertEquals(10_000_000L, result.estimatedBytes)
        assertTrue(result.confirmAllowed)
    }

    @Test fun storageTightOnReserveOrUnknownLengths() {
        // Fits the estimate but breaches the 50 MB
        // free-space floor the preflight keeps.
        assertEquals(
            PlaylistPreviewPolicy.StorageVerdict.TIGHT,
            PlaylistPreviewPolicy.storageAssessment(
                estimateOf(10.0, known = 3, unknown = 0),
                freeBytes = 55_000_000L,
            ).verdict,
        )
        // Unknown lengths can never read as a false FITS.
        assertEquals(
            PlaylistPreviewPolicy.StorageVerdict.TIGHT,
            PlaylistPreviewPolicy.storageAssessment(
                estimateOf(10.0, known = 3, unknown = 2),
                freeBytes = 900_000_000L,
            ).verdict,
        )
    }

    @Test fun storageNotEnoughWarnsButNeverBlocks() {
        val result = PlaylistPreviewPolicy
            .storageAssessment(
                estimateOf(500.0, known = 40, unknown = 0),
                freeBytes = 100_000_000L,
            )
        assertEquals(
            PlaylistPreviewPolicy.StorageVerdict
                .NOT_ENOUGH,
            result.verdict,
        )
        // The whole point: warn-not-block.
        assertTrue(result.confirmAllowed)
    }

    @Test fun storageUnknownIsHonest() {
        // Unmeasurable free space.
        assertEquals(
            PlaylistPreviewPolicy.StorageVerdict.UNKNOWN,
            PlaylistPreviewPolicy.storageAssessment(
                estimateOf(10.0, known = 3, unknown = 0),
                freeBytes = -1L,
            ).verdict,
        )
        // No selected song shows a length.
        assertEquals(
            PlaylistPreviewPolicy.StorageVerdict.UNKNOWN,
            PlaylistPreviewPolicy.storageAssessment(
                estimateOf(0.0, known = 0, unknown = 4),
                freeBytes = 900_000_000L,
            ).verdict,
        )
        // Nothing selected at all: no estimate, and
        // free space above the floor reads FITS.
        assertEquals(
            PlaylistPreviewPolicy.StorageVerdict.FITS,
            PlaylistPreviewPolicy.storageAssessment(
                estimateOf(0.0, known = 0, unknown = 0),
                freeBytes = 900_000_000L,
            ).verdict,
        )
    }

    @Test fun formatSpaceMbThenGb() {
        assertEquals(
            "0 MB",
            PlaylistPreviewPolicy.formatSpace(0L),
        )
        assertEquals(
            "500 MB",
            PlaylistPreviewPolicy
                .formatSpace(500_000_000L),
        )
        assertEquals(
            "1.5 GB",
            PlaylistPreviewPolicy
                .formatSpace(1_500_000_000L),
        )
        assertEquals(
            "12 GB",
            PlaylistPreviewPolicy
                .formatSpace(12_000_000_000L),
        )
    }

    // ---- Cap honesty + chunked queue ----

    @Test fun capHonestyNamesTheRefusedRemainder() {
        val cap = PlaylistPreviewPolicy.capHonesty(
            totalDistinct = 2500,
            shown = 2000,
            refusedBeyondCap = 500,
        )
        assertEquals(2500, cap.totalDistinct)
        assertEquals(2000, cap.shown)
        assertEquals(500, cap.refusedBeyondCap)
        assertTrue(cap.hasRefused)
        val noRefusal = PlaylistPreviewPolicy.capHonesty(
            totalDistinct = 12,
            shown = 12,
            refusedBeyondCap = 0,
        )
        assertFalse(noRefusal.hasRefused)
        // Inconsistent inputs never print negatives
        // or a total smaller than shown + refused.
        val clamped = PlaylistPreviewPolicy.capHonesty(
            totalDistinct = 3,
            shown = 10,
            refusedBeyondCap = -2,
        )
        assertEquals(10, clamped.totalDistinct)
        assertEquals(0, clamped.refusedBeyondCap)
    }

    @Test fun queueChunksNeverDropPast200() {
        val chosen = (1..2000).toList()
        val chunks = PlaylistPreviewPolicy
            .queueChunks(chosen)
        assertEquals(40, chunks.size)
        assertTrue(
            chunks.all {
                it.size ==
                    PlaylistPreviewPolicy.QUEUE_CHUNK_SIZE
            },
        )
        // The 200-reparse trap is gone: every chosen
        // song survives chunking, in order.
        assertEquals(chosen, chunks.flatten())
        assertEquals(
            listOf(listOf(1, 2), listOf(3)),
            PlaylistPreviewPolicy.queueChunks(
                listOf(1, 2, 3), chunkSize = 2,
            ),
        )
        // A non-positive chunk size cannot crash.
        assertEquals(
            3,
            PlaylistPreviewPolicy.queueChunks(
                listOf(1, 2, 3), chunkSize = 0,
            ).size,
        )
        assertTrue(
            PlaylistPreviewPolicy
                .queueChunks(emptyList<Int>()).isEmpty(),
        )
    }

    @Test fun queueTallyCountsEveryOutcomeOnce() {
        val tally = PlaylistPreviewPolicy.tally(
            ShareDownloadOutcome.entries,
        )
        assertEquals(
            ShareDownloadOutcome.entries.size,
            tally.total,
        )
        assertEquals(2, tally.accepted)
        assertEquals(1, tally.alreadyQueued)
        assertEquals(3, tally.waiting)
        assertEquals(1, tally.heldSaved)
        assertEquals(3, tally.refused)
        val empty = PlaylistPreviewPolicy.tally(
            emptyList(),
        )
        assertEquals(0, empty.total)
        assertEquals(0, empty.refused)
    }

    // ---- Engine / repository wiring ----

    @Test fun previewReturnsCountsMarkingAndFreeBytes() {
        val engine = source("download/DownloadEngine.kt")
        assertTrue(engine.contains("data class PlaylistPreview("))
        assertTrue(engine.contains("totalDistinct"))
        assertTrue(engine.contains("refusedBeyondCap"))
        assertTrue(engine.contains("ownedIdsByCategory"))
        assertTrue(engine.contains("queuedIdsByCategory"))
        assertTrue(engine.contains("freeBytesIn(musicDir)"))
        // Exact-section owned: strict category parse
        // plus a real file, never a stale row.
        assertTrue(engine.contains("getSongsByVideoIds("))
        assertTrue(engine.contains("audioFileExists(it)"))
        assertTrue(engine.contains("parseStrict(categoryName)"))
        // Queued marking reads queue + held + waiting.
        assertTrue(engine.contains("DownloadQueue.snapshots"))
        assertTrue(engine.contains("_heldJobs.value"))
        assertTrue(engine.contains("QueuedForWifi"))
        assertTrue(engine.contains("QueuedForBudget"))
        assertTrue(engine.contains("QueuedForSchedule"))
    }

    @Test fun ownedQueryIsChunkedAndTrashedExcluded() {
        val dao = source("data/SongDao.kt")
        assertTrue(dao.contains("videoId IN (:videoIds)"))
        assertTrue(dao.contains("trashedAt IS NULL"))
        val repo = source("data/SongRepository.kt")
        assertTrue(repo.contains("chunked(OWNED_QUERY_CHUNK)"))
        assertTrue(repo.contains("OWNED_QUERY_CHUNK = 400"))
    }

    @Test fun viewModelLoadingErrorRetryAndChunkedQueue() {
        val vm = source("download/DownloadViewModel.kt")
        assertTrue(vm.contains("PlaylistPreviewState.Loading"))
        assertTrue(vm.contains("PlaylistPreviewState.Error"))
        assertTrue(vm.contains("PlaylistPreviewState.Ready"))
        assertTrue(vm.contains("fun retryPlaylistPreview()"))
        // Cancellation is never swallowed as an error.
        assertTrue(vm.contains("catch (e: CancellationException)"))
        // Confirm: chunked, one locked category,
        // manual ask, known title, tallied outcomes.
        assertTrue(vm.contains("queueChunks(entries)"))
        assertTrue(vm.contains("category = category"))
        assertTrue(vm.contains("manualAsk = true"))
        assertTrue(vm.contains("heldLabel = entry.title"))
        assertTrue(vm.contains("PlaylistQueueState.Done"))
    }

    // ---- Dialog wiring: 360dp + TalkBack ----

    @Test fun dialogBadgesSelectorStorageCapAndStates() {
        val screen = source("ui/DownloadScreen.kt")
        // Loading / error / retry surfaces.
        assertTrue(screen.contains("PlaylistPreviewState.Loading"))
        assertTrue(screen.contains("PlaylistPreviewState.Error"))
        assertTrue(screen.contains("retryPlaylistPreview()"))
        assertTrue(screen.contains("v459_playlist_loading"))
        assertTrue(screen.contains("v459_playlist_error"))
        assertTrue(screen.contains("v459_playlist_empty"))
        // Section selector + hard lock note.
        assertTrue(screen.contains("SingleChoiceSegmentedButtonRow"))
        assertTrue(screen.contains("v459_playlist_section_note"))
        assertTrue(screen.contains("lockedSection("))
        // Badges + counts.
        assertTrue(screen.contains("v459_playlist_badge_owned"))
        assertTrue(screen.contains("v459_playlist_badge_queued"))
        assertTrue(screen.contains("v459_playlist_counts"))
        assertTrue(screen.contains("defaultSelected("))
        // Cap honesty + no-200-cut line.
        assertTrue(screen.contains("v459_playlist_cap_refused"))
        assertTrue(screen.contains("v459_playlist_queue_all"))
        // Storage verdict lines, warn-not-block.
        assertTrue(screen.contains("v459_playlist_storage_fits"))
        assertTrue(screen.contains("v459_playlist_storage_tight"))
        assertTrue(
            screen.contains("v459_playlist_storage_not_enough"),
        )
        assertTrue(screen.contains("v459_playlist_storage_unknown"))
        assertTrue(screen.contains("storageAssessment("))
        // Queue progress + refusal counts.
        assertTrue(screen.contains("v459_playlist_queueing"))
        assertTrue(screen.contains("v459_playlist_queue_result"))
        assertTrue(screen.contains("v459_playlist_queue_refused"))
        // The reparse trap stays dead: chosen songs
        // are never joined back into paste text.
        assertFalse(screen.contains("chosen.joinToString"))
        assertTrue(screen.contains("queuePlaylistPreview("))
    }

    @Test fun dialogFits360AndSpeaksToTalkBack() {
        val screen = source("ui/DownloadScreen.kt")
        // Bounded list + 48dp rows on a 360dp phone.
        assertTrue(screen.contains("max = 320.dp"))
        assertTrue(screen.contains("min = 48.dp"))
        assertTrue(screen.contains("maxLines = 2"))
        // Badge rides in the checkbox description and
        // summary lines are polite live regions.
        assertTrue(screen.contains("v459_playlist_row_a11y"))
        assertTrue(screen.contains("LiveRegionMode"))
        assertTrue(screen.contains("contentDescription ="))
        assertTrue(screen.contains("heading()"))
    }

    // ---- EN/UR parity ----

    @Test fun v459StringsExistInEnglishAndUrdu() {
        val en = resSource("values/strings.xml")
        val ur = resSource("values-ur/strings.xml")
        fun v459Keys(xml: String): Set<String> =
            Regex("""name="(v459_[^"]+)"""")
                .findAll(xml)
                .map { it.groupValues[1] }
                .toSet()
        val enKeys = v459Keys(en)
        val urKeys = v459Keys(ur)
        assertTrue(enKeys.size >= 19)
        assertEquals(enKeys, urKeys)
        // Same format placeholders in both languages.
        fun placeholders(xml: String, key: String): Set<String> {
            val line = xml.lineSequence()
                .first { it.contains("name=\"$key\"") }
            return Regex("""%\d+\$[ds]""")
                .findAll(line)
                .map { it.value }
                .toSet()
        }
        for (key in enKeys) {
            assertEquals(
                "placeholders for $key",
                placeholders(en, key),
                placeholders(ur, key),
            )
        }
    }
}
