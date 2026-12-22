package com.offerpk.musicdownloader.download

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v3.53 surgical hotfix: Chief's phone said "Phone
 * storage is full or unavailable" on Download tap with
 * space free. Storage-full may now only be said for a
 * measured available space below 50 MB or ENOSPC, and a
 * nonexistent directory is created before any measure.
 */
class StorageHotfixV353Test {

    @Test fun nonexistentDirectoryIsCreatedBeforeMeasure() {
        val root = Files.createTempDirectory("v353").toFile()
        try {
            val dir = File(root, "downloads/Songs")
            assertFalse(dir.exists())
            assertTrue(SaveFolderPolicy.ensureDirectory(dir))
            assertTrue(dir.isDirectory)
            // Idempotent: existing dir stays, no error.
            assertTrue(SaveFolderPolicy.ensureDirectory(dir))
            // A file in the way is honest false, not full.
            val blocked = File(root, "blocked")
            blocked.writeText("x")
            assertFalse(
                SaveFolderPolicy.ensureDirectory(
                    File(blocked, "child"),
                ),
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun storageFullOnlyBelowFiftyMbMeasured() {
        assertEquals(
            50L * 1024L * 1024L,
            SaveFolderPolicy.MIN_FREE_BYTES,
        )
        assertTrue(SaveFolderPolicy.isStorageFull(0L))
        assertTrue(
            SaveFolderPolicy.isStorageFull(
                SaveFolderPolicy.MIN_FREE_BYTES - 1L,
            ),
        )
        assertFalse(
            SaveFolderPolicy.isStorageFull(
                SaveFolderPolicy.MIN_FREE_BYTES,
            ),
        )
        assertFalse(
            SaveFolderPolicy.isStorageFull(
                5L * 1024L * 1024L * 1024L,
            ),
        )
        // Unknown is never full: no false storage-full.
        assertFalse(SaveFolderPolicy.isStorageFull(-1L))
    }

    @Test fun enospcOnlyEarnsStorageKind() {
        assertEquals(
            DownloadErrorKind.STORAGE,
            classifyDownloadError(
                "ERROR: [Errno 28] No space left on device",
            ),
        )
        assertEquals(
            DownloadErrorKind.STORAGE,
            classifyDownloadError("write failed: ENOSPC"),
        )
        // Read-only / permission / vague wording is a
        // save-path failure with its real cause, never
        // "storage is full" (v3.53).
        for (raw in listOf(
            "Read-only file system",
            "Permission denied",
            "disk full",
            "not enough space",
            "insufficient storage",
            "unable to write file",
        )) {
            assertEquals(
                raw,
                DownloadErrorKind.SAVE_PATH,
                classifyDownloadError(raw),
            )
            assertFalse(raw, isStrongStorageFailure(raw.lowercase()))
        }
    }

    @Test fun enospcExceptionDetectionAndEvidence() {
        assertTrue(
            SaveFolderPolicy.isEnospc(
                IOException("No space left on device"),
            ),
        )
        assertTrue(
            SaveFolderPolicy.isEnospc(
                RuntimeException(
                    "wrap",
                    IOException("write failed ENOSPC"),
                ),
            ),
        )
        assertFalse(
            SaveFolderPolicy.isEnospc(
                IOException("Permission denied"),
            ),
        )
        assertFalse(SaveFolderPolicy.isEnospc(null))
        val evidence = SaveFolderPolicy.exceptionEvidence(
            IOException("Permission denied"),
            "/data/user/0/app/files/downloads/song.mp3",
        )
        assertTrue(evidence.contains("exception=IOException"))
        assertTrue(evidence.contains("Permission denied"))
        assertTrue(evidence.contains("path=/data/user/0/"))
    }
}
