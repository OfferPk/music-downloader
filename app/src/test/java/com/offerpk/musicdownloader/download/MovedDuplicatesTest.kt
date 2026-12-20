package com.offerpk.musicdownloader.download

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MovedDuplicatesTest {

    private fun quarantine(): File {
        val root = Files.createTempDirectory("moved-dup").toFile()
        return File(root, CategoryCopyGuard.QUARANTINE_FOLDER)
            .apply { mkdirs() }
    }

    private fun copy(
        id: String,
        path: String? = "/x/MovedDuplicates/$id.mp3",
        inLibrary: Boolean = false,
        size: Long = 10L,
    ) = MovedCopy(
        id = id,
        displayName = "$id.mp3",
        sizeBytes = size,
        modifiedMs = 1L,
        location = MovedCopyLocation.PUBLIC_MUSIC,
        path = path,
        mediaStoreId = 7L,
        inLibrary = inLibrary,
    )

    @Test
    fun listPrivateShowsFilesNewestFirstAndMarksLibraryCopy() {
        val dir = quarantine()
        val old = File(dir, "old.mp3").apply {
            writeBytes(ByteArray(3)); setLastModified(1_000L)
        }
        val kept = File(dir, "kept.mp3").apply {
            writeBytes(ByteArray(5)); setLastModified(2_000L)
        }
        File(dir, "sub").mkdirs()
        val listed = MovedDuplicates.listPrivate(
            dir,
            MovedCopyLocation.PRIVATE_MUSIC,
            setOf(kept.absolutePath),
        )
        assertEquals(listOf("kept.mp3", "old.mp3"), listed.map { it.displayName })
        assertTrue(listed[0].inLibrary)
        assertFalse(listed[0].deletable)
        assertTrue(listed[1].deletable)
        assertEquals(old.absolutePath, listed[1].path)
    }

    @Test
    fun planIsEmptyWithoutExplicitConfirmation() {
        val copies = listOf(copy("a"), copy("b"))
        assertTrue(
            MovedDuplicates.plan(
                copies, setOf("a", "b"), emptySet(), confirmed = false,
            ).isEmpty(),
        )
    }

    @Test
    fun planOnlyTickedDeletableNonLibraryCopies() {
        val copies = listOf(
            copy("a"),
            copy("b"),
            copy("c", inLibrary = true),
            copy("d", path = "/lib/d.mp3"),
        )
        val planned = MovedDuplicates.plan(
            copies,
            setOf("a", "c", "d"),
            setOf("/lib/d.mp3"),
            confirmed = true,
        )
        assertEquals(listOf("a"), planned.map { it.id })
    }

    @Test
    fun deletePrivateRefusesWithoutConfirmationAndKeepsFile() {
        val dir = quarantine()
        val file = File(dir, "song.mp3").apply { writeBytes(ByteArray(4)) }
        val listed = MovedDuplicates.listPrivate(
            dir, MovedCopyLocation.PRIVATE_MUSIC, emptySet(),
        ).single()
        assertFalse(
            MovedDuplicates.deletePrivate(
                listed, dir, emptySet(), confirmed = false,
            ),
        )
        assertTrue(file.isFile)
    }

    @Test
    fun deletePrivateDeletesOnlyInsideQuarantine() {
        val dir = quarantine()
        val inside = File(dir, "in.mp3").apply { writeBytes(ByteArray(4)) }
        val outside = File(dir.parentFile, "out.mp3")
            .apply { writeBytes(ByteArray(4)) }
        val inCopy = MovedDuplicates.listPrivate(
            dir, MovedCopyLocation.PRIVATE_MUSIC, emptySet(),
        ).single()
        assertTrue(
            MovedDuplicates.deletePrivate(
                inCopy, dir, emptySet(), confirmed = true,
            ),
        )
        assertFalse(inside.exists())
        val outCopy = inCopy.copy(
            id = "file:out",
            displayName = "out.mp3",
            path = outside.absolutePath,
        )
        assertFalse(
            MovedDuplicates.deletePrivate(
                outCopy, dir, emptySet(), confirmed = true,
            ),
        )
        assertTrue(outside.isFile)
    }

    @Test
    fun deletePrivateNeverDeletesLibraryCopy() {
        val dir = quarantine()
        val file = File(dir, "kept.mp3").apply { writeBytes(ByteArray(4)) }
        val listed = MovedDuplicates.listPrivate(
            dir,
            MovedCopyLocation.PRIVATE_MUSIC,
            setOf(file.absolutePath),
        ).single()
        assertFalse(
            MovedDuplicates.deletePrivate(
                listed, dir, setOf(file.absolutePath), confirmed = true,
            ),
        )
        // Even a stale copy object that claims deletable is
        // stopped by the fresh library-path check.
        assertFalse(
            MovedDuplicates.deletePrivate(
                listed.copy(inLibrary = false),
                dir,
                setOf(file.absolutePath),
                confirmed = true,
            ),
        )
        assertTrue(file.isFile)
    }

    @Test
    fun mergeDedupesByPathAndTotalsBytes() {
        val a = copy("a", size = 100L)
        val samePath = copy("a2", path = a.path, size = 100L)
        val b = copy("b", size = 50L)
        val merged = MovedDuplicates.merge(listOf(listOf(a, b), listOf(samePath)))
        assertEquals(2, merged.size)
        assertEquals(150L, MovedDuplicates.totalBytes(merged))
    }

    @Test
    fun missingFolderListsEmpty() {
        val dir = File(quarantine().parentFile, "nope")
        assertTrue(
            MovedDuplicates.listPrivate(
                dir, MovedCopyLocation.PRIVATE_VIDEO, emptySet(),
            ).isEmpty(),
        )
    }
}
