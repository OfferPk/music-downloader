package com.offerpk.musicdownloader.download

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StorageSafetyTest {

    private fun entry(
        name: String,
        bytes: Long,
        bucket: StorageSafety.Bucket,
        modified: Long = 0L,
    ) = StorageSafety.Entry(name, bytes, modified, bucket)

    @Test
    fun summaryCountsEveryFileOnceInItsRealBucket() {
        val summary = StorageSafety.summarize(
            listOf(
                entry("song.mp3", 100, StorageSafety.Bucket.LIBRARY),
                entry("clip.mp3", 50, StorageSafety.Bucket.TIKTOK),
                entry("video.mp4", 200, StorageSafety.Bucket.VIDEO),
                // Leftovers inside the music folder are not library.
                entry("song.mp3.part", 30, StorageSafety.Bucket.LIBRARY),
                entry(
                    "bad.mp3.corrupt-123",
                    40,
                    StorageSafety.Bucket.LIBRARY,
                ),
                entry(
                    ".autosort-123.tmp",
                    60,
                    StorageSafety.Bucket.LIBRARY,
                ),
                entry("img.jpg", 10, StorageSafety.Bucket.CACHE),
                // Even a partial-looking name in cache is cache.
                entry("x.part", 5, StorageSafety.Bucket.CACHE),
            ),
        )
        assertEquals(1, summary.total(StorageSafety.Bucket.LIBRARY).count)
        assertEquals(100L, summary.total(StorageSafety.Bucket.LIBRARY).bytes)
        assertEquals(50L, summary.total(StorageSafety.Bucket.TIKTOK).bytes)
        assertEquals(200L, summary.total(StorageSafety.Bucket.VIDEO).bytes)
        assertEquals(30L, summary.total(StorageSafety.Bucket.PARTIAL).bytes)
        assertEquals(
            40L,
            summary.total(StorageSafety.Bucket.QUARANTINE).bytes,
        )
        assertEquals(
            60L,
            summary.total(StorageSafety.Bucket.ORPHAN_TEMP).bytes,
        )
        assertEquals(2, summary.total(StorageSafety.Bucket.CACHE).count)
        assertEquals(15L, summary.total(StorageSafety.Bucket.CACHE).bytes)
        assertEquals(8, summary.totalCount)
        assertEquals(495L, summary.totalBytes)
    }

    @Test
    fun quarantineAndTempPatternsNeverMatchUserAudio() {
        assertTrue(DownloadIntegrity.isQuarantineFile("song.mp3.corrupt-123"))
        assertTrue(
            DownloadIntegrity.isQuarantineFile("song.mp3.corrupt-123-2"),
        )
        // Finished songs whose titles merely contain the marker.
        assertFalse(DownloadIntegrity.isQuarantineFile("my.corrupt-2020.mp3"))
        assertFalse(DownloadIntegrity.isQuarantineFile("corrupt-123.mp3"))

        assertTrue(DownloadIntegrity.isOrphanTempFile(".autosort-123.tmp"))
        assertTrue(DownloadIntegrity.isOrphanTempFile("trim-pcm-123.tmp"))
        assertFalse(DownloadIntegrity.isOrphanTempFile("notes.tmp"))
        assertFalse(DownloadIntegrity.isOrphanTempFile("trim-pcm-song.tmp"))
        assertFalse(DownloadIntegrity.isOrphanTempFile("song.mp3"))
    }

    @Test
    fun sweepKeepsFreshTempsAndCorruptTitledSongs() {
        val now = 1_000_000_000_000L
        val day = 24L * 60L * 60L * 1000L
        // Cancel sweep (cutoff = now) must not kill a temp an
        // auto-sort/trim may still be writing.
        assertFalse(
            DownloadIntegrity.shouldSweep(
                ".autosort-123.tmp", now - 60_000, now, now,
            ),
        )
        assertFalse(
            DownloadIntegrity.shouldSweep(
                "trim-pcm-123.tmp", now - 60_000, now, now,
            ),
        )
        // Day-old orphan temps go.
        assertTrue(
            DownloadIntegrity.shouldSweep(
                ".autosort-123.tmp", now - 2 * day, now, now,
            ),
        )
        // A user song with ".corrupt-" in its title never goes.
        assertFalse(
            DownloadIntegrity.shouldSweep(
                "my.corrupt-2020.mp3", now - 365 * day, now, now,
            ),
        )
    }

    @Test
    fun cacheTrimPlanIsOldestFirstAndStopsAtLimit() {
        val entries = listOf(
            entry("new.jpg", 100, StorageSafety.Bucket.CACHE, 300),
            entry("old.jpg", 100, StorageSafety.Bucket.CACHE, 100),
            entry("mid.jpg", 100, StorageSafety.Bucket.CACHE, 200),
        )
        assertTrue(StorageSafety.cacheTrimPlan(entries, 300).isEmpty())
        assertEquals(
            listOf("old.jpg"),
            StorageSafety.cacheTrimPlan(entries, 250).map { it.name },
        )
        assertEquals(
            listOf("old.jpg", "mid.jpg"),
            StorageSafety.cacheTrimPlan(entries, 100).map { it.name },
        )
    }

    @Test
    fun scanClaimsTikTokSubtreeOnce() {
        val root = Files.createTempDirectory("storage-test").toFile()
        try {
            val music = File(root, "MusicDownloader").apply { mkdirs() }
            val tiktok = File(music, "TikTok").apply { mkdirs() }
            File(music, "song.mp3").writeBytes(ByteArray(100))
            File(music, "song.mp3.part").writeBytes(ByteArray(30))
            File(tiktok, "clip.mp3").writeBytes(ByteArray(50))
            val summary = StorageSafety.scan(
                listOf(
                    tiktok to StorageSafety.Bucket.TIKTOK,
                    music to StorageSafety.Bucket.LIBRARY,
                ),
            )
            assertEquals(
                100L,
                summary.total(StorageSafety.Bucket.LIBRARY).bytes,
            )
            assertEquals(
                50L,
                summary.total(StorageSafety.Bucket.TIKTOK).bytes,
            )
            assertEquals(
                30L,
                summary.total(StorageSafety.Bucket.PARTIAL).bytes,
            )
            assertEquals(3, summary.totalCount)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun trimAndClearOnlyTouchCacheContents() {
        val root = Files.createTempDirectory("storage-test").toFile()
        try {
            val cache = File(root, "cache").apply { mkdirs() }
            val library = File(root, "library").apply { mkdirs() }
            val song = File(library, "song.mp3")
            song.writeBytes(ByteArray(500))
            val old = File(cache, "old.jpg").apply {
                writeBytes(ByteArray(100))
                setLastModified(1_000)
            }
            val fresh = File(cache, "fresh.jpg").apply {
                writeBytes(ByteArray(100))
                setLastModified(9_000)
            }
            // Trim to 150: oldest cache file goes, song untouched.
            assertEquals(100L, StorageSafety.trimCache(listOf(cache), 150))
            assertFalse(old.exists())
            assertTrue(fresh.exists())
            assertTrue(song.exists())
            assertTrue(cache.isDirectory)
            // Clear: contents go, root and library stay, freed is real.
            assertEquals(
                100L,
                StorageSafety.clearCacheContents(listOf(cache)),
            )
            assertFalse(fresh.exists())
            assertTrue(cache.isDirectory)
            assertTrue(song.exists())
            assertEquals(500L, song.length())
        } finally {
            root.deleteRecursively()
        }
    }
}
