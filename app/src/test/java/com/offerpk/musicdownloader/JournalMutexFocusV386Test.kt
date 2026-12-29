package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.data.CategoryMoveGate
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.FreshMoveDecision
import com.offerpk.musicdownloader.data.FreshMovePolicy
import com.offerpk.musicdownloader.data.JournalSnapshot
import com.offerpk.musicdownloader.data.JournalSnapshotEntry
import com.offerpk.musicdownloader.data.JournalSnapshotKind
import com.offerpk.musicdownloader.data.JournalSnapshotPolicy
import com.offerpk.musicdownloader.data.JournalSnapshotState
import com.offerpk.musicdownloader.data.JournalSnapshotStore
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.download.MediaStorePublisher
import com.offerpk.musicdownloader.playback.CategoryBoundaryValidator
import com.offerpk.musicdownloader.playback.MediaContentKind
import com.offerpk.musicdownloader.widget.NowPlayingWidgetPolicy
import com.offerpk.musicdownloader.widget.WidgetCategory
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v3.86: write-ahead snapshot, mover mutex + fresh row,
 * final category boundary, strict media tag, renamed
 * public-copy variant, focus/TalkBack wiring guards.
 */
class JournalMutexFocusV386Test {

    private fun song(
        id: Long,
        category: String = "SONGS",
        videoId: String = "v$id",
        trashedAt: Long? = null,
    ) = Song(
        id = id,
        videoId = videoId,
        title = "Title $id",
        uploader = "Artist",
        durationSec = 240,
        filePath = "/tmp/v$id.mp3",
        thumbnailPath = null,
        category = category,
        trashedAt = trashedAt,
    )

    private fun entry(
        id: Long,
        from: ContentCategory = ContentCategory.SONGS,
        to: ContentCategory = ContentCategory.NAAT,
    ) = JournalSnapshotEntry(
        songId = id,
        videoId = "v$id",
        fromCategory = from,
        toCategory = to,
        fromPath = "/tmp/v$id.mp3",
        destFolder = to.folder,
        sizeBytes = 10L,
        modifiedMs = 5L,
    )

    private fun snapshot(
        state: JournalSnapshotState =
            JournalSnapshotState.IN_PROGRESS,
        completedAtMs: Long = 0L,
        entries: List<JournalSnapshotEntry> =
            listOf(entry(1), entry(2), entry(3), entry(4)),
    ) = JournalSnapshot(
        operationId = 100L,
        kind = JournalSnapshotKind.RESTORE,
        state = state,
        startedAtMs = 100L,
        completedAtMs = completedAtMs,
        entries = entries,
    )

    private fun src(path: String): String {
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            val f = File(dir, "app/src/main/java/$path")
            if (f.exists()) return f.readText()
            val g = File(dir, "src/main/java/$path")
            if (g.exists()) return g.readText()
            dir = dir.parentFile
        }
        error("not found: $path")
    }

    // ---- Snapshot codec / classification / cleanup ----

    @Test fun snapshotRoundTripAndNoPrivateFields() {
        val encoded = JournalSnapshotPolicy.encode(snapshot())
        assertEquals(
            snapshot(), JournalSnapshotPolicy.decode(encoded),
        )
        assertFalse(encoded.contains("Title"))
        assertFalse(encoded.contains("Artist"))
        assertFalse(encoded.contains("key", ignoreCase = true))
        assertFalse(encoded.contains("taste", ignoreCase = true))
    }

    @Test fun snapshotStrictDecodeRejectsCorrupt() {
        val good = JournalSnapshotPolicy.encode(snapshot())
        assertNull(JournalSnapshotPolicy.decode(""))
        assertNull(JournalSnapshotPolicy.decode("{}"))
        assertNull(
            JournalSnapshotPolicy.decode(
                good.replace("\"NAAT\"", "\"PODCAST\""),
            ),
        )
        assertNull(
            JournalSnapshotPolicy.decode(
                good.replace("\"v2\"", "\"\""),
            ),
        )
        // Duplicate song id.
        val dup = snapshot(
            entries = listOf(entry(1), entry(1)),
        )
        assertNull(
            JournalSnapshotPolicy.decode(
                JournalSnapshotPolicy.encode(dup),
            ),
        )
    }

    @Test fun snapshotClassificationExactCounts() {
        val recovery = JournalSnapshotPolicy.classify(
            snapshot(),
            listOf(
                song(1, "NAAT"),
                song(2, "SONGS"),
                song(3, "QAWWALI"),
                // 4 missing
            ),
        )
        assertEquals(1, recovery.alreadyTarget)
        assertEquals(1, recovery.stillSource)
        assertEquals(1, recovery.changed)
        assertEquals(1, recovery.missing)
        assertEquals(4, recovery.total)
        // Identity replaced counts changed, never target.
        val replaced = JournalSnapshotPolicy.classify(
            snapshot(entries = listOf(entry(1))),
            listOf(song(1, "NAAT", videoId = "other")),
        )
        assertEquals(1, replaced.changed)
    }

    @Test fun snapshotCleanupOnlyCompletedOld() {
        val now = 100L + JournalSnapshotPolicy.CLEANUP_AGE_MS + 1
        assertTrue(
            JournalSnapshotPolicy.shouldCleanup(
                snapshot(
                    JournalSnapshotState.COMPLETED, 100L,
                ),
                now,
            ),
        )
        assertTrue(
            JournalSnapshotPolicy.shouldCleanup(
                snapshot(
                    JournalSnapshotState.ACKNOWLEDGED, 100L,
                ),
                now,
            ),
        )
        assertFalse(
            JournalSnapshotPolicy.shouldCleanup(
                snapshot(
                    JournalSnapshotState.IN_PROGRESS, 100L,
                ),
                now,
            ),
        )
        assertFalse(
            JournalSnapshotPolicy.shouldCleanup(null, now),
        )
        assertFalse(
            JournalSnapshotPolicy.shouldCleanup(
                snapshot(
                    JournalSnapshotState.COMPLETED, now,
                ),
                now,
            ),
        )
    }

    @Test fun snapshotStoreWriteReadCompleteCleanup() {
        val dir = Files.createTempDirectory("snap386").toFile()
        try {
            val store = JournalSnapshotStore(dir)
            assertTrue(store.write(snapshot()))
            assertEquals(
                snapshot(),
                store.read(JournalSnapshotKind.RESTORE),
            )
            // Identical rewrite is a no-op success.
            assertTrue(store.write(snapshot()))
            assertTrue(
                store.complete(
                    JournalSnapshotKind.RESTORE, 200L,
                ),
            )
            val done = store.read(JournalSnapshotKind.RESTORE)
            assertNotNull(done)
            assertEquals(
                JournalSnapshotState.COMPLETED, done!!.state,
            )
            assertTrue(
                store.cleanupOld(
                    JournalSnapshotKind.RESTORE,
                    200L +
                        JournalSnapshotPolicy.CLEANUP_AGE_MS + 1,
                ),
            )
            assertNull(store.read(JournalSnapshotKind.RESTORE))
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---- Mutex + fresh row ----

    @Test fun moveGateNeverRunsTwoMovesAtOnce() = runBlocking {
        var inside = 0
        var maxInside = 0
        val jobs = (1..8).map {
            async {
                CategoryMoveGate.withMoveLock {
                    inside++
                    maxInside = maxOf(maxInside, inside)
                    delay(5)
                    inside--
                }
            }
        }
        jobs.awaitAll()
        assertEquals(1, maxInside)
        assertFalse(CategoryMoveGate.isLocked())
    }

    @Test fun moveGateReleasesOnException() = runBlocking {
        runCatching {
            CategoryMoveGate.withMoveLock {
                error("boom")
            }
        }
        assertFalse(CategoryMoveGate.isLocked())
        // Next move still runs.
        var ran = false
        CategoryMoveGate.withMoveLock { ran = true }
        assertTrue(ran)
    }

    @Test fun freshMoveDecisions() {
        assertEquals(
            FreshMoveDecision.PROCEED,
            FreshMovePolicy.decide(
                "v1", ContentCategory.SONGS,
                ContentCategory.NAAT, song(1, "SONGS"),
            ),
        )
        assertEquals(
            FreshMoveDecision.ALREADY_TARGET,
            FreshMovePolicy.decide(
                "v1", ContentCategory.SONGS,
                ContentCategory.NAAT, song(1, "NAAT"),
            ),
        )
        assertEquals(
            FreshMoveDecision.FAILED_CHANGED,
            FreshMovePolicy.decide(
                "v1", ContentCategory.SONGS,
                ContentCategory.NAAT, song(1, "QAWWALI"),
            ),
        )
        assertEquals(
            FreshMoveDecision.FAILED_CHANGED,
            FreshMovePolicy.decide(
                "v1", null,
                ContentCategory.NAAT, song(1, "PODCAST"),
            ),
        )
        assertEquals(
            FreshMoveDecision.FAILED_IDENTITY,
            FreshMovePolicy.decide(
                "v1", null,
                ContentCategory.NAAT,
                song(1, "SONGS", videoId = "other"),
            ),
        )
        assertEquals(
            FreshMoveDecision.FAILED_MISSING,
            FreshMovePolicy.decide(
                "v1", null, ContentCategory.NAAT, null,
            ),
        )
        assertEquals(
            FreshMoveDecision.FAILED_MISSING,
            FreshMovePolicy.decide(
                "v1", null, ContentCategory.NAAT,
                song(1, "SONGS", trashedAt = 9L),
            ),
        )
    }

    // ---- Final boundary + strict tag ----

    @Test fun taggedQueueMixedRefusedUntaggedPreserved() {
        val mixed = listOf(song(1, "SONGS"), song(2, "NAAT"))
        assertFalse(
            CategoryBoundaryValidator.allows(mixed, "autodj:5"),
        )
        assertFalse(
            CategoryBoundaryValidator.allows(mixed, "aiarc:3"),
        )
        // Intentional mixed playlist: untagged, untouched.
        assertTrue(
            CategoryBoundaryValidator.allows(mixed, null),
        )
        assertTrue(
            CategoryBoundaryValidator.allows(
                mixed, "library:5",
            ),
        )
        assertTrue(
            CategoryBoundaryValidator.allows(
                listOf(song(1, "NAAT"), song(2, "NAAT")),
                "autodj:3",
            ),
        )
        assertFalse(
            CategoryBoundaryValidator.allows(
                listOf(song(1, "PODCAST")), "autodj:3",
            ),
        )
        assertFalse(
            CategoryBoundaryValidator.allows(
                emptyList(), "aiarc:3",
            ),
        )
    }

    @Test fun exactQueueRefusesMixedCollapsesDuplicates() {
        assertNull(
            CategoryBoundaryValidator.exactQueue(
                listOf(song(1, "SONGS"), song(2, "NAAT")),
                null,
            ),
        )
        val exact = CategoryBoundaryValidator.exactQueue(
            listOf(song(1, "NAAT"), song(1, "NAAT")),
            ContentCategory.NAAT,
        )
        assertEquals(1, exact!!.size)
    }

    @Test fun strictMediaKindCorruptLibraryUnknown() {
        assertEquals(
            MediaContentKind.SONGS,
            MediaContentKind.forLibraryCategory("SONGS"),
        )
        assertEquals(
            MediaContentKind.UNKNOWN,
            MediaContentKind.forLibraryCategory("PODCAST"),
        )
        assertEquals(
            MediaContentKind.UNKNOWN,
            MediaContentKind.forLibraryCategory(""),
        )
        assertEquals(
            MediaContentKind.UNKNOWN,
            MediaContentKind.forLibraryCategory(null),
        )
        // Widget: podcast only from the stream prefix.
        assertEquals(
            WidgetCategory.PODCAST,
            NowPlayingWidgetPolicy.categoryFor(
                "podcast:abc", "PODCAST",
            ),
        )
        assertEquals(
            WidgetCategory.UNKNOWN,
            NowPlayingWidgetPolicy.categoryFor(
                "42", "PODCAST",
            ),
        )
        assertEquals(
            WidgetCategory.NAAT,
            NowPlayingWidgetPolicy.categoryFor("42", "NAAT"),
        )
    }

    // ---- Renamed public copy variant ----

    @Test fun publicCopyNameVariantRules() {
        val v = MediaStorePublisher::isPublicCopyNameVariant
        assertTrue(v("song.mp3", "song.mp3"))
        assertTrue(v("song.mp3", "song (1).mp3"))
        assertTrue(v("song.mp3", "song (12).mp3"))
        assertFalse(v("song.mp3", "song (0).mp3"))
        assertFalse(v("song.mp3", "song (1).m4a"))
        assertFalse(v("song.mp3", "other (1).mp3"))
        assertFalse(v("song.mp3", "song (x).mp3"))
        assertFalse(v("song.mp3", "song1.mp3"))
    }

    @Test fun renamedIdenticalCandidateNeedsHashProof() {
        val candidate =
            MediaStorePublisher.PublicCopyCandidate(
                displayName = "song (1).mp3",
                relativePath = "Music/MusicDownloader/Songs",
                sizeBytes = 100L,
                isPending = false,
                contentHash = "abc",
            )
        assertTrue(
            MediaStorePublisher.isIdenticalPublicCopy(
                candidate, "song.mp3",
                "Music/MusicDownloader/Songs", 100L, "abc",
            ),
        )
        assertFalse(
            MediaStorePublisher.isIdenticalPublicCopy(
                candidate, "song.mp3",
                "Music/MusicDownloader/Songs", 100L, "xyz",
            ),
        )
        assertFalse(
            MediaStorePublisher.isIdenticalPublicCopy(
                candidate.copy(isPending = true), "song.mp3",
                "Music/MusicDownloader/Songs", 100L, "abc",
            ),
        )
        assertFalse(
            MediaStorePublisher.isIdenticalPublicCopy(
                candidate.copy(
                    relativePath =
                        "Music/MusicDownloader/Songs/sub",
                ),
                "song.mp3",
                "Music/MusicDownloader/Songs", 100L, "abc",
            ),
        )
    }

    // ---- Wiring guards ----

    @Test fun restoreWriteAheadAndTruthGateWired() {
        val backup = src(
            "com/offerpk/musicdownloader/data/BackupExport.kt",
        )
        assertTrue(backup.contains("writeRestoreSnapshot"))
        assertTrue(
            backup.contains("restore snapshot could not be saved"),
        )
        assertTrue(backup.contains("val landed = store.writeJournal(journal)"))
        assertTrue(backup.contains("restoreSnapshotRecovery"))
    }

    @Test fun moverMutexFreshAndPublicRelocationWired() {
        val vm = src(
            "com/offerpk/musicdownloader/ui/LibraryViewModel.kt",
        )
        assertTrue(vm.contains("CategoryMoveGate.withMoveLock"))
        assertTrue(vm.contains("FreshMovePolicy.decide"))
        assertTrue(vm.contains("writeMoveSnapshot"))
        assertTrue(vm.contains("relocateStaleCategoryCopies"))
        assertTrue(vm.contains("publicCopyRunning"))
        assertTrue(vm.contains("move_failed_stayed"))
        assertTrue(vm.contains("bulk_category_only_part"))
    }

    @Test fun hubFocusAndAnchorFocusWired() {
        val hub = src(
            "com/offerpk/musicdownloader/ui/ToolsStudioHub.kt",
        )
        assertTrue(hub.contains("focusEntryId"))
        assertTrue(hub.contains("cardFocus"))
        val main = src(
            "com/offerpk/musicdownloader/MainActivity.kt",
        )
        assertTrue(main.contains("lastHubEntryId"))
        assertTrue(main.contains("returnToHub()"))
        val network = src(
            "com/offerpk/musicdownloader/ui/NetworkBackupSection.kt",
        )
        assertTrue(network.contains("anchorFocus"))
        assertTrue(network.contains("focusable = false"))
        // Encrypted dialog still opens only on tap.
        assertTrue(
            network.contains(
                "onClick = { showExportDialog = true }",
            ),
        )
    }

    @Test fun qualityHeadingAndLiveNonceWired() {
        val download = src(
            "com/offerpk/musicdownloader/ui/DownloadScreen.kt",
        )
        assertTrue(
            download.contains(
                "anchorModifier(DownloadAnchor.QUALITY)",
            ),
        )
        val library = src(
            "com/offerpk/musicdownloader/ui/LibraryScreen.kt",
        )
        assertTrue(library.contains("key(moveAnnouncementNonce)"))
        assertTrue(library.contains("key(bulkAnnouncementNonce)"))
        assertTrue(
            library.contains("key(autoSortAnnouncementNonce)"),
        )
        val controller = src(
            "com/offerpk/musicdownloader/playback/PlayerController.kt",
        )
        assertTrue(
            controller.contains("CategoryBoundaryValidator.allows"),
        )
    }
}
