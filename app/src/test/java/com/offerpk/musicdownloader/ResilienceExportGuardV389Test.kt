package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiVault
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.JournalSnapshot
import com.offerpk.musicdownloader.data.JournalSnapshotEntry
import com.offerpk.musicdownloader.data.JournalSnapshotFileProbe
import com.offerpk.musicdownloader.data.JournalSnapshotKind
import com.offerpk.musicdownloader.data.JournalSnapshotPolicy
import com.offerpk.musicdownloader.data.JournalSnapshotState
import com.offerpk.musicdownloader.data.PlaylistShareCacheCleanup
import com.offerpk.musicdownloader.data.RestoreJournalStore
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.diagnostics.DiagnosticsReport
import com.offerpk.musicdownloader.diagnostics.ErrorHistoryLogic
import com.offerpk.musicdownloader.playback.MediaSearchPolicy
import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v3.89 Resilience & Export Guard: current-path probes
 * (already-moved is not changed), blank-hash truth,
 * snapshot v3 root checksum + downgrade reject, export
 * marker, boot guard state, AiVault transient retry,
 * M3U share-cache cleanup, diagnostic owner, media
 * search dedupe, lint gating wiring.
 */
class ResilienceExportGuardV389Test {

    private fun song(
        id: Long,
        category: String = "SONGS",
        path: String = "/tmp/v$id.mp3",
    ) = Song(
        id = id,
        videoId = "v$id",
        title = "Title $id",
        uploader = "Artist",
        durationSec = 240,
        filePath = path,
        thumbnailPath = null,
        category = category,
    )

    private fun entry(
        id: Long,
        hash: String = "a".repeat(64),
        size: Long = 10L,
        fromPath: String = "/tmp/v$id.mp3",
    ) = JournalSnapshotEntry(
        songId = id,
        videoId = "v$id",
        fromCategory = ContentCategory.SONGS,
        toCategory = ContentCategory.NAAT,
        fromPath = fromPath,
        destFolder = ContentCategory.NAAT.folder,
        sizeBytes = size,
        modifiedMs = 5L,
        headerHash = hash,
    )

    private fun snapshot(
        entries: List<JournalSnapshotEntry>,
    ) = JournalSnapshot(
        operationId = 7L,
        kind = JournalSnapshotKind.CATEGORY_MOVE,
        state = JournalSnapshotState.IN_PROGRESS,
        startedAtMs = 1L,
        completedAtMs = 0L,
        entries = entries,
    )

    @Test
    fun alreadyMovedProbesCurrentPathNotFromPath() {
        val dir = Files.createTempDirectory("v389").toFile()
        try {
            val moved = File(dir, "Naat").apply { mkdirs() }
            val file = File(moved, "v1.mp3")
            file.writeBytes(ByteArray(10) { 3 })
            val hash = JournalSnapshotPolicy.headerHashOf(file)
            val snap = snapshot(
                listOf(
                    entry(
                        1,
                        hash = hash,
                        fromPath = File(dir, "Songs/v1.mp3").path,
                    ),
                ),
            )
            val current = listOf(song(1, "NAAT", file.path))
            val recovery = JournalSnapshotPolicy.classify(
                snap,
                current,
                JournalSnapshotPolicy.probesFor(snap, current),
            )
            assertEquals(1, recovery.alreadyTarget)
            assertEquals(0, recovery.changed)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun restoreMissingFileCountsChanged() {
        val snap = snapshot(listOf(entry(1)))
        val current = listOf(
            song(1, "NAAT", "/tmp/definitely-missing-v389.mp3"),
        )
        val recovery = JournalSnapshotPolicy.classify(
            snap,
            current,
            JournalSnapshotPolicy.probesFor(snap, current),
        )
        assertEquals(1, recovery.changed)
        assertEquals(0, recovery.alreadyTarget)
    }

    @Test
    fun blankEntryHashStillChecksExistsAndSize() {
        val snap = snapshot(listOf(entry(1, hash = "")))
        val recovery = JournalSnapshotPolicy.classify(
            snap,
            listOf(song(1, "NAAT")),
            mapOf(
                1L to JournalSnapshotFileProbe(
                    exists = true,
                    sizeBytes = 99L,
                    headerHash = "",
                ),
            ),
        )
        assertEquals(1, recovery.changed)
    }

    @Test
    fun blankProbeHashWithRecordedHashIsChanged() {
        val snap = snapshot(listOf(entry(1)))
        val recovery = JournalSnapshotPolicy.classify(
            snap,
            listOf(song(1, "NAAT")),
            mapOf(
                1L to JournalSnapshotFileProbe(
                    exists = true,
                    sizeBytes = 10L,
                    headerHash = "",
                ),
            ),
        )
        assertEquals(1, recovery.changed)
        assertEquals(0, recovery.alreadyTarget)
    }

    @Test
    fun plannedMissingKeepsCategoryVerdict() {
        val snap = snapshot(
            listOf(entry(1, hash = "", size = 0L)),
        )
        val recovery = JournalSnapshotPolicy.classify(
            snap,
            listOf(song(1, "NAAT")),
            mapOf(
                1L to JournalSnapshotFileProbe(exists = false),
            ),
        )
        assertEquals(1, recovery.alreadyTarget)
    }

    @Test
    fun zeroByteFileHashIsBlank() {
        val dir = Files.createTempDirectory("v389z").toFile()
        try {
            val file = File(dir, "empty.mp3").apply {
                writeBytes(ByteArray(0))
            }
            assertEquals(
                "",
                JournalSnapshotPolicy.headerHashOf(file),
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun snapshotV3StateTamperDecodesNull() {
        val encoded = JournalSnapshotPolicy.encode(
            snapshot(listOf(entry(1))),
        )
        assertTrue(encoded.contains("\"v\":3"))
        val tampered = encoded.replace(
            "\"state\":\"IN_PROGRESS\"",
            "\"state\":\"COMPLETED\"",
        )
        assertTrue(tampered != encoded)
        assertNull(JournalSnapshotPolicy.decode(tampered))
        // Untouched v3 round-trips.
        assertEquals(
            snapshot(listOf(entry(1))),
            JournalSnapshotPolicy.decode(encoded),
        )
    }

    @Test
    fun snapshotDowngradeToV1DecodesNull() {
        val encoded = JournalSnapshotPolicy.encode(
            snapshot(listOf(entry(1))),
        )
        val downgraded = encoded.replace("\"v\":3", "\"v\":1")
        assertNull(JournalSnapshotPolicy.decode(downgraded))
    }

    @Test
    fun exportMarkerRoundTripAndClear() {
        val dir = Files.createTempDirectory("v389e").toFile()
        try {
            val store = RestoreJournalStore(dir)
            assertNull(store.exportInProgress())
            assertTrue(
                store.markExportInProgress(
                    RestoreJournalStore.ExportKind.ENCRYPTED,
                    123L,
                ),
            )
            val marker = store.exportInProgress()
            assertNotNull(marker)
            assertEquals(123L, marker!!.startedAtMs)
            assertEquals(
                RestoreJournalStore.ExportKind.ENCRYPTED,
                marker.kind,
            )
            // Marker carries no URI/password/content.
            val raw = File(
                dir,
                RestoreJournalStore.EXPORT_MARKER_FILE_NAME,
            ).readText()
            assertFalse(raw.contains("content://"))
            assertFalse(raw.contains("password", true))
            store.clearExportInProgress()
            assertNull(store.exportInProgress())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun corruptExportMarkerStillCounts() {
        val dir = Files.createTempDirectory("v389c").toFile()
        try {
            File(
                dir,
                RestoreJournalStore.EXPORT_MARKER_FILE_NAME,
            ).writeText("not json")
            val store = RestoreJournalStore(dir)
            assertNotNull(store.exportInProgress())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun restoreOverwriteGuardAndBootGuardState() {
        val dir = Files.createTempDirectory("v389b").toFile()
        try {
            val store = RestoreJournalStore(dir)
            assertFalse(store.anySnapshotInProgress())
            assertTrue(
                store.writeRestoreSnapshot(
                    listOf(entry(1)), 100L,
                ),
            )
            assertTrue(store.anySnapshotInProgress())
            // A different restore may not overwrite the
            // unacknowledged evidence.
            assertFalse(
                store.writeRestoreSnapshot(
                    listOf(entry(2)), 200L,
                ),
            )
            store.acknowledgeRestoreSnapshot()
            assertFalse(store.anySnapshotInProgress())
            assertTrue(
                store.writeRestoreSnapshot(
                    listOf(entry(2)), 200L,
                ),
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aiVaultTransientReadRetriesBeforeQuarantine() {
        val dir = Files.createTempDirectory("v389v").toFile()
        val oldRead = AiVault.readAttempt
        val oldPause = AiVault.retryPause
        try {
            val file = File(dir, "store.json")
            assertTrue(AiVault.write(file, "good") { it == "good" })
            var attempts = 0
            AiVault.readAttempt = { f ->
                attempts++
                if (attempts < 3) throw IOException("transient")
                f.readText()
            }
            AiVault.retryPause = {}
            assertEquals(
                "good",
                AiVault.read(file) { it == "good" },
            )
            assertEquals(3, attempts)
            // Good file was not quarantined.
            assertTrue(file.isFile)
            assertEquals(
                0,
                dir.listFiles()
                    ?.count { it.name.contains(".corrupt-") }
                    ?: 0,
            )
        } finally {
            AiVault.readAttempt = oldRead
            AiVault.retryPause = oldPause
            dir.deleteRecursively()
        }
    }

    @Test
    fun playlistShareCacheCleanupOnlyStaleM3u() {
        val dir = Files.createTempDirectory("v389m").toFile()
        try {
            val playlists = File(dir, "playlists").apply {
                mkdirs()
            }
            val now = System.currentTimeMillis()
            val stale = File(playlists, "old.m3u").apply {
                writeText("#EXTM3U")
                setLastModified(
                    now - PlaylistShareCacheCleanup
                        .MAX_AGE_MS - 1_000L,
                )
            }
            val fresh = File(playlists, "new.m3u").apply {
                writeText("#EXTM3U")
            }
            val audio = File(playlists, "song.mp3").apply {
                writeBytes(ByteArray(4))
                setLastModified(
                    now - PlaylistShareCacheCleanup
                        .MAX_AGE_MS - 1_000L,
                )
            }
            val removed = PlaylistShareCacheCleanup.clean(
                dir, now,
            )
            assertEquals(1, removed)
            assertFalse(stale.exists())
            assertTrue(fresh.exists())
            assertTrue(audio.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun diagnosticBackupOwnerFixedCodeOnly() {
        assertEquals(
            "backup",
            DiagnosticsReport.safeOwner("backup"),
        )
        val entries = ErrorHistoryLogic.add(
            emptyList(), "backup", "export_failed", null,
            nowMs = 10_000L,
        )
        assertEquals(1, entries.size)
        assertEquals("backup", entries[0].owner)
        assertEquals("export_failed", entries[0].message)
    }

    @Test
    fun mediaSearchDedupeNormalizedBothForms() {
        val key = MediaSearchPolicy.dedupeKey("Play  Naat Sharif")
        assertEquals("naat sharif", key)
        assertFalse(
            MediaSearchPolicy.shouldRunSearch(
                key, 1_000L, "naat sharif", 2_000L,
            ),
        )
        assertTrue(
            MediaSearchPolicy.shouldRunSearch(
                key, 1_000L, "naat sharif", 5_000L,
            ),
        )
        assertTrue(
            MediaSearchPolicy.shouldRunSearch(
                key, 1_000L, "qawwali", 2_000L,
            ),
        )
    }

    @Test
    fun wiringLintGatingExportBannerBootGuard() {
        fun source(path: String): String {
            val candidates = listOf(
                File("app/src/main/java/$path"),
                File("src/main/java/$path"),
            )
            return candidates.first { it.isFile }.readText()
        }
        val ci = listOf(
            File(".github/workflows/android.yml"),
            File("../.github/workflows/android.yml"),
        ).first { it.isFile }.readText()
        assertTrue(
            ci.contains("needs: [build, update-proof, lint]"),
        )
        assertFalse(ci.contains("lintDebug --stacktrace || true"))
        assertTrue(ci.contains("suppress_guard.py"))
        val backup = source(
            "com/offerpk/musicdownloader/ui/" +
                "NetworkBackupSection.kt",
        )
        assertTrue(backup.contains("backup_export_interrupted"))
        assertTrue(backup.contains("markExportInProgress"))
        assertTrue(backup.contains("export_failed"))
        val app = source(
            "com/offerpk/musicdownloader/MusicApp.kt",
        )
        assertTrue(app.contains("anySnapshotInProgress"))
        assertTrue(app.contains("PlaylistShareCacheCleanup"))
    }
}
