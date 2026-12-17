package com.offerpk.musicdownloader.download

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Orphan thumbnail cleanup must be provably unable to touch user
 * audio, referenced covers, or anything that is not a cover this
 * app itself wrote (`<videoId>.jpg` in the music folder root).
 */
class ThumbnailCacheTest {

    private val now = 1_800_000_000_000L
    private val dayMs = 24L * 60L * 60L * 1000L

    private fun tempRoot(): File =
        Files.createTempDirectory("thumb-cache-test").toFile()

    private fun write(
        dir: File,
        name: String,
        bytes: Int,
        ageMs: Long,
    ): File {
        val file = File(dir, name)
        file.parentFile?.mkdirs()
        file.writeBytes(ByteArray(bytes) { 1 })
        assertTrue(file.setLastModified(now - ageMs))
        return file
    }

    @Test
    fun onlyVideoIdImageNamesQualify() {
        assertTrue(ThumbnailCache.isThumbnailFileName("dQw4w9WgXcQ.jpg"))
        assertTrue(ThumbnailCache.isThumbnailFileName("dQw4w9WgXcQ.webp"))
        assertTrue(ThumbnailCache.isThumbnailFileName("a-b_c123456.JPG"))
        // Audio/video can never qualify, whatever the basename.
        assertFalse(ThumbnailCache.isThumbnailFileName("dQw4w9WgXcQ.mp3"))
        assertFalse(ThumbnailCache.isThumbnailFileName("dQw4w9WgXcQ.m4a"))
        assertFalse(ThumbnailCache.isThumbnailFileName("dQw4w9WgXcQ.mp4"))
        assertFalse(ThumbnailCache.isThumbnailFileName("dQw4w9WgXcQ.part"))
        // User-named images never qualify.
        assertFalse(ThumbnailCache.isThumbnailFileName("cover.jpg"))
        assertFalse(ThumbnailCache.isThumbnailFileName("my-photo-2026.jpg"))
        assertFalse(ThumbnailCache.isThumbnailFileName(".jpg"))
        assertFalse(ThumbnailCache.isThumbnailFileName("noextension"))
    }

    @Test
    fun autoCleanupTakesOnlyOldUnreferencedCovers() {
        val root = tempRoot()
        val referenced = write(root, "aaaaaaaaaaa.jpg", 100, 30 * dayMs)
        val orphanOld = write(root, "bbbbbbbbbbb.jpg", 200, 30 * dayMs)
        val orphanWebp = write(root, "ccccccccccc.webp", 50, 8 * dayMs)
        val orphanFresh = write(root, "ddddddddddd.jpg", 70, 1 * dayMs)
        val audio = write(root, "eeeeeeeeeee.mp3", 999, 30 * dayMs)
        val userImage = write(root, "cover.jpg", 60, 30 * dayMs)
        val subfolderCover = write(
            File(root, "Songs"), "fffffffffff.jpg", 80, 30 * dayMs,
        )

        val freed = ThumbnailCache.cleanOrphans(
            roots = listOf(root),
            referencedPaths = setOf(referenced.absolutePath),
            nowMs = now,
        )

        assertEquals(250L, freed)
        assertTrue("referenced cover kept", referenced.isFile)
        assertFalse("old orphan deleted", orphanOld.exists())
        assertFalse("old orphan webp deleted", orphanWebp.exists())
        assertTrue("fresh orphan kept by grace", orphanFresh.isFile)
        assertTrue("user audio never touched", audio.isFile)
        assertTrue("user image kept", userImage.isFile)
        assertTrue("subfolder cover not scanned", subfolderCover.isFile)
    }

    @Test
    fun referencedCoverKeptEvenWhenPathSpellingDiffers() {
        val root = tempRoot()
        val referenced = write(root, "aaaaaaaaaaa.jpg", 100, 30 * dayMs)
        // Same file reached through a `./` spelling: canonical
        // matching (and the file-name guard) must protect it.
        val spelled = File(root, "./aaaaaaaaaaa.jpg").path
        val orphans = ThumbnailCache.findOrphans(
            roots = listOf(root),
            referencedPaths = setOf(spelled),
            nowMs = now,
        )
        assertTrue(orphans.isEmpty())
        assertTrue(referenced.isFile)
    }

    @Test
    fun confirmedCleanupStillKeepsVeryFreshCovers() {
        val root = tempRoot()
        val twoHoursOld = write(
            root, "aaaaaaaaaaa.jpg", 100, 2 * 60 * 60 * 1000L,
        )
        val tenMinutesOld = write(
            root, "bbbbbbbbbbb.jpg", 100, 10 * 60 * 1000L,
        )
        val audio = write(root, "ccccccccccc.mp3", 500, 2 * dayMs)

        // Without confirmation nothing here is old enough.
        assertEquals(
            0L,
            ThumbnailCache.cleanOrphans(
                listOf(root), emptySet(), nowMs = now,
            ),
        )
        assertTrue(twoHoursOld.isFile)

        val freed = ThumbnailCache.cleanOrphans(
            roots = listOf(root),
            referencedPaths = emptySet(),
            nowMs = now,
            confirmed = true,
        )
        assertEquals(100L, freed)
        assertFalse(twoHoursOld.exists())
        // In-progress download protection: under an hour stays
        // even after the user confirms.
        assertTrue(tenMinutesOld.isFile)
        assertTrue("audio untouched", audio.isFile)
    }

    @Test
    fun futureTimestampAndSymlinkAreKept() {
        val root = tempRoot()
        val future = File(root, "aaaaaaaaaaa.jpg")
        future.writeBytes(ByteArray(10) { 1 })
        assertTrue(future.setLastModified(now + dayMs))

        val target = write(root, "real-cover.bin", 40, 30 * dayMs)
        val link = File(root, "bbbbbbbbbbb.jpg")
        val linkCreated = runCatching {
            Files.createSymbolicLink(link.toPath(), target.toPath())
        }.isSuccess

        val freed = ThumbnailCache.cleanOrphans(
            roots = listOf(root),
            referencedPaths = emptySet(),
            nowMs = now,
            confirmed = true,
        )
        assertEquals(0L, freed)
        assertTrue(future.isFile)
        if (linkCreated) {
            assertTrue("symlink itself kept", Files.isSymbolicLink(link.toPath()))
            assertTrue("symlink target kept", target.isFile)
        }
    }

    @Test
    fun summaryCountsOrphansOldestFirst() {
        val root = tempRoot()
        write(root, "bbbbbbbbbbb.jpg", 200, 10 * dayMs)
        write(root, "aaaaaaaaaaa.jpg", 100, 20 * dayMs)
        write(root, "ccccccccccc.mp3", 999, 20 * dayMs)

        val orphans = ThumbnailCache.findOrphans(
            roots = listOf(root, root),
            referencedPaths = emptySet(),
            nowMs = now,
        )
        // Duplicate root must not double-count.
        assertEquals(
            listOf("aaaaaaaaaaa.jpg", "bbbbbbbbbbb.jpg"),
            orphans.map { it.file.name },
        )
        val summary = ThumbnailCache.summarize(orphans)
        assertEquals(2, summary.count)
        assertEquals(300L, summary.bytes)
    }

    @Test
    fun artworkCacheLimitsAreBounded() {
        // Remote artwork cache stays a small, fixed slice of the
        // 256 MB overall cache cap StorageSafety enforces.
        assertTrue(
            ThumbnailCache.ARTWORK_DISK_CACHE_LIMIT_BYTES in
                1..StorageSafety.CACHE_LIMIT_BYTES,
        )
        assertTrue(
            ThumbnailCache.ARTWORK_MEMORY_CACHE_PERCENT in 0.01..0.25,
        )
        assertTrue(
            ThumbnailCache.ORPHAN_MANUAL_MIN_AGE_MS <
                ThumbnailCache.ORPHAN_AUTO_GRACE_MS,
        )
    }
}
