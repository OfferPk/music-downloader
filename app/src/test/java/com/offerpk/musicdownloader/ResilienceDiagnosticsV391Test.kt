package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiVault
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.JournalSnapshot
import com.offerpk.musicdownloader.data.JournalSnapshotEntry
import com.offerpk.musicdownloader.data.JournalSnapshotKind
import com.offerpk.musicdownloader.data.JournalSnapshotState
import com.offerpk.musicdownloader.data.JournalSnapshotStore
import com.offerpk.musicdownloader.data.PlaylistM3u
import com.offerpk.musicdownloader.data.RestoreJournalStore
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.diagnostics.DiagnosticsReport
import com.offerpk.musicdownloader.diagnostics.SecretScrub
import com.offerpk.musicdownloader.download.friendlyDownloadErrorMessage
import com.offerpk.musicdownloader.ui.RadioPlaybackPolicy
import com.offerpk.musicdownloader.ui.RadioPlaybackUiState
import com.offerpk.musicdownloader.ui.aiReasonRes
import java.io.File
import java.io.Reader
import java.io.StringReader
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v3.91 resilience & diagnostics hardening (asal gaps). */
class ResilienceDiagnosticsV391Test {

    private fun tempDir(): File =
        Files.createTempDirectory("v391").toFile()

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

    @Test fun noLiftRestoreSnapshotSkipsCleanly() {
        val dir = tempDir()
        val store = RestoreJournalStore(dir)
        // Empty planned entries: no snapshot written,
        // restore may proceed (was: decode-reject fail).
        assertTrue(store.writeRestoreSnapshot(emptyList(), 100L))
        assertNull(store.restoreSnapshot())
        assertFalse(
            File(dir, "restore.snapshot.json").exists(),
        )
        // Overwrite guard still first: an interrupted
        // snapshot refuses a new restore, empty or not.
        assertTrue(
            store.writeRestoreSnapshot(listOf(entry(1)), 200L),
        )
        assertFalse(store.writeRestoreSnapshot(emptyList(), 300L))
        assertFalse(
            store.writeRestoreSnapshot(listOf(entry(2)), 300L),
        )
    }

    @Test fun snapshotCapCoversFullBackup() {
        val dir = tempDir()
        val store = RestoreJournalStore(dir)
        val entries = (1L..10_001L).map { entry(it) }
        assertTrue(store.writeRestoreSnapshot(entries, 100L))
        assertEquals(
            10_001, store.restoreSnapshot()?.entries?.size,
        )
    }

    @Test fun vaultWriteCapRefusesBeforeRotation() {
        val dir = tempDir()
        val file = File(dir, "store.json")
        assertTrue(AiVault.write(file, "{\"ok\":1}"))
        val huge = "x".repeat(
            (AiVault.MAX_STORE_BYTES + 1).toInt(),
        )
        assertFalse(AiVault.write(file, huge))
        // Old main and bak untouched.
        assertEquals("{\"ok\":1}", file.readText())
        assertEquals(
            "{\"ok\":1}",
            File(dir, "store.json.bak").readText(),
        )
    }

    @Test fun boundedReadStopsPastCap() {
        val dir = tempDir()
        val file = File(dir, "big.txt")
        file.writeText("y".repeat(100_000))
        assertNull(AiVault.readBoundedText(file, 1_000L))
        assertEquals(
            100_000,
            AiVault.readBoundedText(file, 200_000L)?.length,
        )
        assertNull(
            AiVault.readBoundedText(File(dir, "nope"), 10L),
        )
    }

    @Test fun clearBakOnlySnapshotDoesNotResurrect() {
        val dir = tempDir()
        val store = JournalSnapshotStore(dir)
        val snapshot = JournalSnapshot(
            operationId = 100L,
            kind = JournalSnapshotKind.RESTORE,
            state = JournalSnapshotState.COMPLETED,
            startedAtMs = 100L,
            completedAtMs = 200L,
            entries = listOf(entry(1)),
        )
        assertTrue(store.write(snapshot))
        val main = File(dir, "restore.snapshot.json")
        val bak = File(dir, "restore.snapshot.json.bak")
        assertTrue(bak.isFile)
        main.delete()
        // Bak-only clear really clears (was: resurrect).
        assertTrue(store.clear(JournalSnapshotKind.RESTORE))
        assertFalse(bak.exists())
        assertNull(store.read(JournalSnapshotKind.RESTORE))
    }

    @Test fun transitionMissingOrCorruptIsFalse() {
        val dir = tempDir()
        val store = JournalSnapshotStore(dir)
        assertFalse(
            store.complete(JournalSnapshotKind.RESTORE),
        )
        File(dir, "restore.snapshot.json")
            .writeText("{corrupt")
        assertFalse(
            store.acknowledge(JournalSnapshotKind.RESTORE),
        )
        // Guard stays blocked on the corrupt file.
        assertTrue(
            store.guardBlocked(JournalSnapshotKind.RESTORE),
        )
    }

    @Test fun radioPausedAndIdleAreNotConnecting() {
        assertEquals(
            RadioPlaybackUiState.PAUSED,
            RadioPlaybackPolicy.state(true, 3, false, false),
        )
        assertEquals(
            RadioPlaybackUiState.PAUSED,
            RadioPlaybackPolicy.state(true, 1, false, false),
        )
        // v4.38 buffering truth: buffering with play
        // intent before first READY is Connecting;
        // paused mid-buffer reads Paused, and a
        // rebuffer after READY reads Buffering.
        assertEquals(
            RadioPlaybackUiState.LOADING,
            RadioPlaybackPolicy.state(true, 2, true, false),
        )
        assertEquals(
            RadioPlaybackUiState.PAUSED,
            RadioPlaybackPolicy.state(true, 2, false, false),
        )
        assertEquals(
            RadioPlaybackUiState.BUFFERING,
            RadioPlaybackPolicy.state(
                true, 2, true, false, everReady = true,
            ),
        )
        assertEquals(
            RadioPlaybackUiState.PLAYING,
            RadioPlaybackPolicy.state(true, 3, true, false),
        )
        assertEquals(
            RadioPlaybackUiState.FAILED,
            RadioPlaybackPolicy.state(true, 4, false, false),
        )
    }

    private fun friendly(raw: String) =
        friendlyDownloadErrorMessage(
            raw = raw,
            privateNeedle = "video is private",
            loginMessage = "login",
            unsupportedUrlMessage = "unsupported",
            unavailableMessage = "unavailable",
            rateLimitMessage = "rate",
            unableToDownloadMessage = "unable",
            blankMessage = "blank",
            fallbackMessage = "fallback",
            storageMessage = "storage",
            savePathMessage = "savepath",
            engineBrokenMessage = "engine",
        )

    @Test fun friendlyErrorAnchoredNeedles() {
        // Bare digits / warning words no longer blame
        // rate-limit, login or unavailable.
        assertEquals(
            "fallback",
            friendly("ffmpeg wrote 429000 bytes then stopped"),
        )
        assertEquals(
            "fallback",
            friendly(
                "WARNING: cookies file not found; " +
                    "connection timed out",
            ),
        )
        assertEquals(
            "fallback",
            friendly("thumbnail not found; network error"),
        )
        // Real shapes still name the real cause.
        assertEquals(
            "rate", friendly("HTTP Error 429: Too Many Requests"),
        )
        assertEquals(
            "login", friendly("ERROR: Login required, use --cookies"),
        )
        assertEquals(
            "login", friendly("This video is private"),
        )
        assertEquals(
            "unavailable", friendly("Video unavailable"),
        )
    }

    @Test fun aiReasonMappingReachableAndHonest() {
        assertEquals(
            R.string.ai_reason_next,
            aiReasonRes("waiting_next_batch"),
        )
        assertEquals(
            R.string.ai_reason_waiting,
            aiReasonRes("waiting_queue"),
        )
        assertEquals(
            R.string.ai_reason_unknown,
            aiReasonRes("something_new"),
        )
        assertEquals(
            R.string.ai_reason_backoff,
            aiReasonRes("search_backoff"),
        )
        assertEquals(
            R.string.ai_reason_added, aiReasonRes("added_5"),
        )
    }

    @Test fun sanitizeSpacedPathAndBareDomain() {
        val out = DiagnosticsReport.sanitize(
            "failed /storage/emulated/0/Music/" +
                "Dil Diyan Gallan/track.mp3 retry",
        )
        assertFalse(out.contains("Dil"))
        assertFalse(out.contains("Gallan"))
        val link = DiagnosticsReport.sanitize(
            "see facebook.com/watch?v=123456789 failed",
        )
        assertFalse(link.contains("123456789"))
        assertFalse(link.contains("facebook"))
        // Ordinary words survive.
        val plain = DiagnosticsReport.sanitize(
            "version 3.90 failed, example.com is down",
        )
        assertTrue(plain.contains("3.90"))
        assertTrue(plain.contains("example.com"))
    }

    @Test fun secretScrubEqualsForms() {
        val out = SecretScrub.scrub(
            "--cookies=/data/user/0/cookies.txt " +
                "--cookies-from-browser=chrome " +
                "Cookie=foo=bar; unknown=zzz\n" +
                "Authorization: Digest username=\"u\", " +
                "response=\"abc123\"\n" +
                "open https://x.test/v?key=SECRETKEY123&ok=1",
        )
        assertFalse(out.contains("cookies.txt"))
        assertFalse(out.contains("chrome"))
        assertFalse(out.contains("foo=bar"))
        assertFalse(out.contains("abc123"))
        assertFalse(out.contains("SECRETKEY123"))
        assertTrue(out.contains("ok=1"))
    }

    @Test fun m3uBoundedReadAbortsPastCap() {
        assertEquals(
            "abc",
            PlaylistM3u.readBounded(StringReader("abc"), 3),
        )
        assertNull(
            PlaylistM3u.readBounded(StringReader("abcd"), 3),
        )
        // Endless reader: reading stops at the cap.
        var pulled = 0
        val endless = object : Reader() {
            override fun read(
                cbuf: CharArray, off: Int, len: Int,
            ): Int {
                pulled += len
                cbuf.fill('x', off, off + len)
                return len
            }
            override fun close() {}
        }
        assertNull(PlaylistM3u.readBounded(endless, 10_000))
        assertTrue(pulled <= 10_000 + 8192)
    }

    @Test fun m3uPathKeyFormsMatchLibrary() {
        val song = Song(
            id = 1, videoId = "vid1", title = "My Song",
            uploader = "Artist", durationSec = 180,
            filePath = "/music/Songs/My Song.mp3",
            thumbnailPath = null, dateAdded = 1000,
            category = "SONGS",
        )
        val text = "#EXTM3U\n#EXTINF:180,Artist - Renamed\n" +
            "file:///music/Other/../Songs/My%20Song.mp3\n"
        val result = PlaylistM3u.match(
            PlaylistM3u.parse(text).entries, listOf(song), emptySet(),
        )
        assertEquals(listOf(song), result.matched)
        // Malformed percent never crashes, never matches
        // outside the library.
        val bad = PlaylistM3u.match(
            PlaylistM3u.parse(
                "#EXTM3U\n#EXTINF:1,X - Y\n/etc/%ZZpasswd\n",
            ).entries,
            listOf(song), emptySet(),
        )
        assertEquals(0, bad.matched.size)
        assertEquals(1, bad.unmatchedCount)
    }

    @Test fun m3uUnmatchedNameCapped() {
        val longTitle = "T".repeat(500)
        val result = PlaylistM3u.match(
            PlaylistM3u.parse(
                "#EXTM3U\n#EXTINF:1,A - $longTitle\n/nope.mp3\n",
            ).entries,
            emptyList(), emptySet(),
        )
        assertEquals(1, result.unmatchedTitles.size)
        assertTrue(result.unmatchedTitles[0].length <= 80)
    }

    @Test fun fileProviderGuardWiring() {
        fun find(relative: String): File {
            var dir: File? = File(".").absoluteFile
            repeat(10) {
                val base = dir ?: return@repeat
                for (c in listOf(
                    File(base, relative),
                    File(base, "app/$relative"),
                )) {
                    if (c.isFile) return c
                }
                dir = base.parentFile
            }
            error("not found $relative")
        }
        val manifest = find("src/main/AndroidManifest.xml")
            .readText()
        assertTrue(manifest.contains("FileProvider"))
        assertTrue(
            manifest.contains("android:exported=\"false\""),
        )
        assertTrue(
            manifest.contains(
                "android:grantUriPermissions=\"true\"",
            ),
        )
        val paths = find("src/main/res/xml/file_paths.xml")
            .readText()
        // No broad root may ever appear.
        assertFalse(paths.contains("path=\".\""))
        assertFalse(paths.contains("path=\"/\""))
        assertTrue(
            paths.contains("path=\"Music/MusicDownloader/\""),
        )
    }

    @Test fun workflowStepTimeoutsAndLintTop10Wiring() {
        fun find(relative: String): File {
            var dir: File? = File(".").absoluteFile
            repeat(10) {
                val base = dir ?: return@repeat
                for (c in listOf(
                    File(base, relative),
                    File(base, "../$relative"),
                    File(base, "app/$relative"),
                )) {
                    if (c.isFile) return c
                }
                dir = base.parentFile
            }
            error("not found $relative")
        }
        val workflow = find(".github/workflows/android.yml")
            .readText()
        assertTrue(
            workflow.split("timeout-minutes:").size - 1 >= 8,
        )
        assertTrue(workflow.contains("ranked[:10]"))
    }

    @Test fun exportMarkerFailureWiring() {
        fun find(relative: String): File {
            var dir: File? = File(".").absoluteFile
            repeat(10) {
                val base = dir ?: return@repeat
                for (c in listOf(
                    File(base, relative),
                    File(base, "app/$relative"),
                )) {
                    if (c.isFile) return c
                }
                dir = base.parentFile
            }
            error("not found $relative")
        }
        val section = find(
            "src/main/java/com/offerpk/musicdownloader/" +
                "ui/NetworkBackupSection.kt",
        ).readText()
        // All three launch sites gate on the marker.
        assertEquals(
            3,
            section.split("if (!marked)").size - 1,
        )
        assertTrue(
            section.contains("backup_export_marker_failed"),
        )
    }
}
