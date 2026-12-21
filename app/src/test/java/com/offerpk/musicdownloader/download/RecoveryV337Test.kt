package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategory
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v3.37 recovery batch: safe move, mirror, pending sweep, yt-dlp gate. */
class RecoveryV337Test {

    @Test fun safeMoveReplacesTargetAndRemovesSource() {
        val root = Files.createTempDirectory("v337").toFile()
        val source = File(root, "new.mp3").apply { writeText("fresh-bytes") }
        val dir = File(root, "Naat").apply { mkdirs() }
        val target = File(dir, "song.mp3").apply { writeText("old") }
        val result = CategoryCopyGuard.safeMove(source, target)
        assertEquals(target.absolutePath, result.absolutePath)
        assertEquals("fresh-bytes", target.readText())
        assertFalse(source.exists())
        assertFalse(File(dir, "song.mp3.moving").exists())
    }

    @Test fun safeMoveFailureKeepsOldTargetAndSource() {
        val root = Files.createTempDirectory("v337").toFile()
        val missing = File(root, "gone.mp3")
        val target = File(root, "song.mp3").apply { writeText("old-good") }
        val result = CategoryCopyGuard.safeMove(missing, target)
        assertEquals(missing.absolutePath, result.absolutePath)
        assertEquals("old-good", target.readText())
    }

    @Test fun safeMoveSamePathIsNoOp() {
        val root = Files.createTempDirectory("v337").toFile()
        val file = File(root, "song.mp3").apply { writeText("keep") }
        val result = CategoryCopyGuard.safeMove(file, file)
        assertEquals(file.absolutePath, result.absolutePath)
        assertEquals("keep", file.readText())
    }

    @Test fun mirrorKeepsNotYetRestoredJobs() {
        val saved = listOf(
            DownloadQueueUx.PendingJob(
                "youtube", "https://y/1", ContentCategory.NAAT,
            ),
        )
        val merged = DownloadQueueUx.mergePendingMirror(saved, emptyList())
        assertEquals(saved, DownloadQueueUx.decodePending(merged))
    }

    @Test fun mirrorCollapsesRestoredDuplicateKeepingCategory() {
        val saved = listOf(
            DownloadQueueUx.PendingJob("youtube", "https://y/1", null),
        )
        val current = listOf(
            DownloadQueueUx.PendingJob(
                "youtube", "https://y/1", ContentCategory.QAWWALI,
            ),
            DownloadQueueUx.PendingJob("tiktok", "https://t/1"),
        )
        val decoded = DownloadQueueUx.decodePending(
            DownloadQueueUx.mergePendingMirror(saved, current),
        )
        assertEquals(2, decoded.size)
        assertEquals(ContentCategory.QAWWALI, decoded[0].category)
    }

    @Test fun staleOwnPendingOnlyOursOldAndInOurFolders() {
        val now = 1_000_000L
        val old = now - DuplicateSafety.STALE_PENDING_AGE_SEC - 1
        fun check(
            owner: String? = "com.offerpk.musicdownloader",
            pending: Boolean = true,
            path: String? = "Music/MusicDownloader/Naat",
            added: Long = old,
        ) = DuplicateSafety.isStaleOwnPending(
            owner, "com.offerpk.musicdownloader", pending, path, added, now,
        )
        assertTrue(check())
        assertTrue(check(path = "Movies/MusicDownloader"))
        assertFalse(check(owner = "com.other.app"))
        assertFalse(check(pending = false))
        assertFalse(check(path = "Music/SomeoneElsesFolder"))
        assertFalse(check(path = "Music/MusicDownloaderEvil"))
        assertFalse(check(added = now - 60))
        assertFalse(check(added = now + 3600))
        assertFalse(check(added = 0L))
        assertFalse(check(path = null))
    }

    @Test fun ytdlpUpdateNeverStartsDuringDownload() {
        assertTrue(YtdlpUpdatePolicy.canStart(false, 0))
        assertFalse(YtdlpUpdatePolicy.canStart(false, 1))
        assertFalse(YtdlpUpdatePolicy.canStart(false, 3))
        assertFalse(YtdlpUpdatePolicy.canStart(true, 0))
        assertTrue(YtdlpUpdatePolicy.WATCHDOG_MS > 0L)
    }
}
