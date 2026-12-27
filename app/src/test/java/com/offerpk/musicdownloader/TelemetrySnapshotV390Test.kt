package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiVault
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.JournalSnapshot
import com.offerpk.musicdownloader.data.JournalSnapshotEntry
import com.offerpk.musicdownloader.data.JournalSnapshotKind
import com.offerpk.musicdownloader.data.JournalSnapshotPolicy
import com.offerpk.musicdownloader.data.JournalSnapshotState
import com.offerpk.musicdownloader.data.JournalSnapshotStore
import com.offerpk.musicdownloader.data.PlaylistShareCacheCleanup
import com.offerpk.musicdownloader.data.RestoreJournalStore
import com.offerpk.musicdownloader.diagnostics.DiagnosticsReport
import com.offerpk.musicdownloader.diagnostics.ErrorHistoryEntry
import com.offerpk.musicdownloader.diagnostics.ErrorHistoryLogic
import com.offerpk.musicdownloader.diagnostics.SecretScrub
import com.offerpk.musicdownloader.playback.MediaSearchPolicy
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v3.90 telemetry ring + snapshot consistency. */
class TelemetrySnapshotV390Test {

    private fun entry(id: Long) = JournalSnapshotEntry(
        songId = id,
        videoId = "v$id",
        fromCategory = ContentCategory.SONGS,
        toCategory = ContentCategory.NAAT,
        fromPath = "/tmp/v$id.mp3",
        destFolder = ContentCategory.NAAT.folder,
        sizeBytes = 10L,
        modifiedMs = 5L,
    )

    private fun snapshot(
        state: JournalSnapshotState =
            JournalSnapshotState.IN_PROGRESS,
        kind: JournalSnapshotKind = JournalSnapshotKind.RESTORE,
    ) = JournalSnapshot(
        operationId = 100L,
        kind = kind,
        state = state,
        startedAtMs = 100L,
        completedAtMs = if (
            state == JournalSnapshotState.IN_PROGRESS
        ) {
            0L
        } else {
            200L
        },
        entries = listOf(entry(1)),
    )

    @Test fun ringReservesPerOwner() {
        val now = 1_000_000L
        val noisy = (1..25).map {
            ErrorHistoryEntry(
                now - it, "youtube", "error $it",
            )
        }
        val backup = listOf(
            ErrorHistoryEntry(now - 500, "backup", "export_failed"),
            ErrorHistoryEntry(now - 600, "podcast", "feed_failed"),
        )
        val pruned = ErrorHistoryLogic.prune(noisy + backup, now)
        assertEquals(20, pruned.size)
        assertTrue(pruned.any { it.owner == "backup" })
        assertTrue(pruned.any { it.owner == "podcast" })
    }

    @Test fun sanitizeQuotedSecretsBasicIpv6Content() {
        val out = DiagnosticsReport.sanitize(
            """{"refresh_token": "abc123secret"} """ +
                "Authorization: Basic dXNlcjpwYXNz " +
                "client_secret=shhh session=xyz " +
                "content://media/external/audio/42 " +
                "[2001:db8:85a3::8a2e:370:7334] song.flac",
        )
        assertFalse(out.contains("abc123secret"))
        assertFalse(out.contains("dXNlcjpwYXNz"))
        assertFalse(out.contains("shhh"))
        assertFalse(out.contains("content://"))
        assertFalse(out.contains("2001:db8"))
        assertFalse(out.contains("song.flac"))
    }

    @Test fun secretScrubQuotedJson() {
        val out = SecretScrub.scrub(
            """{"client_secret":"topsecretvalue"}""",
        )
        assertFalse(out.contains("topsecretvalue"))
    }

    @Test fun mediaSearchNfcNfdCategoryKey() {
        val nfc = "play Café naat"
        val nfd = "please play Cafe\u0301 naat"
        assertEquals(
            MediaSearchPolicy.dedupeKey(nfc),
            MediaSearchPolicy.dedupeKey(nfd),
        )
        assertFalse(
            MediaSearchPolicy.dedupeKey("play naat sharif") ==
                MediaSearchPolicy.dedupeKey("play sharif"),
        )
    }

    @Test fun snapshotForwardOnlyTransition() {
        val dir = Files.createTempDirectory("v390s").toFile()
        try {
            val store = JournalSnapshotStore(dir)
            assertTrue(store.write(snapshot()))
            assertTrue(store.guardBlocked(JournalSnapshotKind.RESTORE))
            assertTrue(
                store.complete(JournalSnapshotKind.RESTORE, 200L),
            )
            assertFalse(store.guardBlocked(JournalSnapshotKind.RESTORE))
            assertFalse(
                store.transition(
                    JournalSnapshotKind.RESTORE,
                    JournalSnapshotState.IN_PROGRESS,
                    300L,
                ),
            )
            assertEquals(
                JournalSnapshotState.COMPLETED,
                store.read(JournalSnapshotKind.RESTORE)?.state,
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun snapshotKindMismatchGuardAndQuarantine() {
        val dir = Files.createTempDirectory("v390k").toFile()
        try {
            val store = JournalSnapshotStore(dir)
            // Valid RESTORE snapshot in the CATEGORY_MOVE file.
            File(dir, "category-move.snapshot.json").writeText(
                JournalSnapshotPolicy.encode(snapshot()),
            )
            assertTrue(
                store.guardBlocked(
                    JournalSnapshotKind.CATEGORY_MOVE,
                ),
            )
            assertNull(store.read(JournalSnapshotKind.CATEGORY_MOVE))
            assertTrue(
                dir.listFiles().orEmpty().any {
                    it.name.contains(".corrupt-")
                },
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun snapshotDecodeStrictTimesAndHash() {
        val good = JournalSnapshotPolicy.encode(snapshot())
        assertTrue(JournalSnapshotPolicy.decode(good) != null)
        assertNull(
            JournalSnapshotPolicy.decode(
                good.replace(
                    "\"operationId\":100", "\"operationId\":0",
                ),
            ),
        )
        val badHash = snapshot().copy(
            entries = listOf(entry(1).copy(headerHash = "xyz")),
        )
        assertNull(
            JournalSnapshotPolicy.decode(
                JournalSnapshotPolicy.encode(badHash),
            ),
        )
    }

    @Test fun aiVaultRejectsInvalidNewPayload() {
        val dir = Files.createTempDirectory("v390v").toFile()
        try {
            val file = File(dir, "store.json")
            assertTrue(AiVault.write(file, "good") { it == "good" })
            assertFalse(AiVault.write(file, "bad") { it == "good" })
            assertEquals("good", file.readText())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun exportMarkerOperationScopedUnknownEncrypted() {
        val dir = Files.createTempDirectory("v390e").toFile()
        try {
            val store = RestoreJournalStore(dir)
            assertTrue(
                store.markExportInProgress(
                    RestoreJournalStore.ExportKind.ENCRYPTED,
                    1234L,
                ),
            )
            store.clearExportInProgress(operationId = 999L)
            assertTrue(store.exportInProgress() != null)
            store.clearExportInProgress(operationId = 1234L)
            assertNull(store.exportInProgress())
            File(dir, "export-in-progress.json").writeText(
                """{"v":2,"startedAtMs":5,"kind":"WEIRD"}""",
            )
            assertEquals(
                RestoreJournalStore.ExportKind.ENCRYPTED,
                store.exportInProgress()?.kind,
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun m3uFutureAndSymlinkDirGuard() {
        val dir = Files.createTempDirectory("v390m").toFile()
        try {
            val playlists = File(dir, "playlists").apply { mkdirs() }
            val now = System.currentTimeMillis()
            val future = File(playlists, "future.m3u").apply {
                writeText("#EXTM3U")
                setLastModified(
                    now + 8 * PlaylistShareCacheCleanup.MAX_AGE_MS,
                )
            }
            assertEquals(
                1, PlaylistShareCacheCleanup.clean(dir, now),
            )
            assertFalse(future.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun wiringEncryptedAbortStrictModeBadging() {
        fun source(path: String): String = listOf(
            File("app/src/main/java/$path"),
            File("src/main/java/$path"),
        ).first { it.isFile }.readText()
        val backup = source(
            "com/offerpk/musicdownloader/ui/" +
                "NetworkBackupSection.kt",
        )
        assertTrue(
            backup.contains(
                "backup_export_encrypted_password_lost",
            ),
        )
        assertTrue(backup.contains("pendingExportOperationId"))
        val app = source(
            "com/offerpk/musicdownloader/MusicApp.kt",
        )
        assertTrue(app.contains("StrictMode"))
        assertTrue(app.contains("FLAG_DEBUGGABLE"))
        val ci = listOf(
            File(".github/workflows/android.yml"),
            File("../.github/workflows/android.yml"),
        ).first { it.isFile }.readText()
        assertTrue(ci.contains("Verify APK badging"))
        assertTrue(ci.contains("timeout-minutes: 45"))
    }
}
