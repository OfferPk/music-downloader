package com.offerpk.musicdownloader.download

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CategoryCopyGuardTest {

    // --- Identification by deterministic id token ---

    @Test
    fun matchesYouTubeAndTitleIdNames() {
        assertTrue(
            CategoryCopyGuard.matchesDownload("abc123XYZ_-.mp3", "abc123XYZ_-"),
        )
        assertTrue(
            CategoryCopyGuard.matchesDownload(
                "Some Naat-123456789.mp3", "123456789",
            ),
        )
        // Titled public form (v3.11) and its renamed variant.
        assertTrue(
            CategoryCopyGuard.matchesDownload(
                "Some Naat [abc123XYZ_-].mp3", "abc123XYZ_-",
            ),
        )
        assertTrue(
            CategoryCopyGuard.matchesDownload(
                "Some Naat [abc123XYZ_-] (1).mp3", "abc123XYZ_-",
            ),
        )
        // MediaStore renamed variants of the same copy.
        assertTrue(
            CategoryCopyGuard.matchesDownload("abc123XYZ_- (1).mp3", "abc123XYZ_-"),
        )
        assertTrue(
            CategoryCopyGuard.matchesDownload(
                "Some Naat-123456789 (2).mp4", "123456789",
            ),
        )
    }

    @Test
    fun rejectsOtherDownloadsAndBlankToken() {
        assertFalse(
            CategoryCopyGuard.matchesDownload("otherId1234.mp3", "abc123XYZ_-"),
        )
        // Token merely inside a title is not this download.
        assertFalse(
            CategoryCopyGuard.matchesDownload(
                "abc123XYZ_- tribute.mp3", "abc123XYZ_-",
            ),
        )
        assertFalse(CategoryCopyGuard.matchesDownload("x.mp3", ""))
        assertFalse(
            CategoryCopyGuard.matchesDownload("Song (live).mp3", "live"),
        )
    }

    // --- Public MediaStore decision ---

    private fun publicDecision(
        displayName: String = "abc123XYZ_-.mp3",
        relativePath: String? = "Music/MusicDownloader/Songs",
        ownerPackage: String? = "com.offerpk.musicdownloader",
        isPending: Boolean = false,
        dataPath: String? = "/storage/Music/MusicDownloader/Songs/abc123XYZ_-.mp3",
        keepPath: String? = "/storage/Music/MusicDownloader/Naat/abc123XYZ_-.mp3",
    ): Boolean = CategoryCopyGuard.shouldRelocatePublic(
        displayName = displayName,
        relativePath = relativePath,
        ownerPackage = ownerPackage,
        isPending = isPending,
        dataPath = dataPath,
        idToken = "abc123XYZ_-",
        correctRelativePath = "Music/MusicDownloader/Naat",
        otherCategoryRelativePaths = listOf(
            "Music/MusicDownloader/Songs",
            "Music/MusicDownloader/Qawwali",
        ),
        quarantineRelativePath =
            "Music/MusicDownloader/MovedDuplicates",
        appPackage = "com.offerpk.musicdownloader",
        keepPath = keepPath,
    )

    @Test
    fun relocatesOwnedCopyInWrongCategory() {
        assertTrue(publicDecision())
        assertTrue(
            publicDecision(
                relativePath = "Music/MusicDownloader/Qawwali/",
            ),
        )
    }

    @Test
    fun neverRelocatesCorrectQuarantineOrKeptCopy() {
        assertFalse(
            publicDecision(
                relativePath = "Music/MusicDownloader/Naat",
            ),
        )
        assertFalse(
            publicDecision(
                relativePath =
                    "Music/MusicDownloader/MovedDuplicates",
            ),
        )
        assertFalse(
            publicDecision(
                dataPath =
                    "/storage/Music/MusicDownloader/Songs/abc123XYZ_-.mp3",
                keepPath =
                    "/storage/Music/MusicDownloader/Songs/abc123XYZ_-.mp3",
            ),
        )
        // Not a category folder at all: left alone.
        assertFalse(
            publicDecision(relativePath = "Music/OtherApp"),
        )
    }

    @Test
    fun neverRelocatesForeignPendingOrOtherSong() {
        assertFalse(publicDecision(ownerPackage = "com.other.app"))
        assertFalse(publicDecision(ownerPackage = null))
        assertFalse(publicDecision(isPending = true))
        assertFalse(publicDecision(displayName = "otherId1234.mp3"))
        assertFalse(publicDecision(relativePath = null))
    }

    // --- Private folder relocation (move, never delete) ---

    @Test
    fun privateRelocationMovesOnlyWrongCategoryCopy() {
        val root = Files.createTempDirectory("catcopy").toFile()
        try {
            val songs = File(root, "Songs").apply { mkdirs() }
            val naat = File(root, "Naat").apply { mkdirs() }
            val quarantine = File(root, "MovedDuplicates")
            val stale = File(songs, "abc123XYZ_-.mp3")
                .apply { writeText("old-naat-in-songs") }
            val current = File(naat, "abc123XYZ_-.mp3")
                .apply { writeText("new-naat") }
            val other = File(songs, "otherId1234.mp3")
                .apply { writeText("a real song") }

            val moved = CategoryCopyGuard.relocatePrivateCopies(
                categoryDirs = listOf(songs, naat),
                correctDir = naat,
                quarantineDir = quarantine,
                idToken = "abc123XYZ_-",
                keepPath = current.absolutePath,
            )

            assertEquals(1, moved)
            assertFalse(stale.exists())
            // Bytes preserved in quarantine, nothing deleted.
            assertEquals(
                "old-naat-in-songs",
                File(quarantine, "abc123XYZ_-.mp3").readText(),
            )
            assertEquals("new-naat", current.readText())
            assertEquals("a real song", other.readText())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun privateRelocationNeverOverwritesQuarantine() {
        val root = Files.createTempDirectory("catcopy").toFile()
        try {
            val songs = File(root, "Songs").apply { mkdirs() }
            val naat = File(root, "Naat").apply { mkdirs() }
            val quarantine = File(root, "MovedDuplicates")
                .apply { mkdirs() }
            File(quarantine, "abc123XYZ_-.mp3")
                .writeText("earlier moved copy")
            File(songs, "abc123XYZ_-.mp3").writeText("stale copy")

            val moved = CategoryCopyGuard.relocatePrivateCopies(
                categoryDirs = listOf(songs, naat),
                correctDir = naat,
                quarantineDir = quarantine,
                idToken = "abc123XYZ_-",
                keepPath = null,
            )

            assertEquals(1, moved)
            assertEquals(
                "earlier moved copy",
                File(quarantine, "abc123XYZ_-.mp3").readText(),
            )
            assertEquals(
                "stale copy",
                File(quarantine, "abc123XYZ_- (1).mp3").readText(),
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun privateRelocationKeepsKeptPathEvenInWrongFolder() {
        val root = Files.createTempDirectory("catcopy").toFile()
        try {
            val songs = File(root, "Songs").apply { mkdirs() }
            val naat = File(root, "Naat").apply { mkdirs() }
            val kept = File(songs, "abc123XYZ_-.mp3")
                .apply { writeText("library points here") }

            val moved = CategoryCopyGuard.relocatePrivateCopies(
                categoryDirs = listOf(songs, naat),
                correctDir = naat,
                quarantineDir = File(root, "MovedDuplicates"),
                idToken = "abc123XYZ_-",
                keepPath = kept.absolutePath,
            )

            assertEquals(0, moved)
            assertEquals("library points here", kept.readText())
        } finally {
            root.deleteRecursively()
        }
    }
}
