package com.offerpk.musicdownloader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure import planning/dedupe rules (v2.76). */
class LibraryImportTest {

    private fun candidate(
        uri: String = "content://tree/doc/1",
        name: String = "track.mp3",
        path: String = name,
        mime: String? = "audio/mpeg",
        size: Long = 1_000L,
        title: String = "Track",
        artist: String = "Artist",
        duration: Long = 200L,
        artwork: Boolean = false,
    ) = ImportCandidate(
        uri = uri,
        displayName = name,
        relativePath = path,
        mimeType = mime,
        sizeBytes = size,
        title = title,
        artist = artist,
        durationSec = duration,
        hasArtwork = artwork,
    )

    private fun song(
        title: String = "Track",
        artist: String = "Artist",
        duration: Long = 200L,
        filePath: String = "/music/track.mp3",
        sourceHash: String? = null,
    ) = Song(
        videoId = "v1",
        title = title,
        uploader = artist,
        durationSec = duration,
        filePath = filePath,
        thumbnailPath = null,
        sourceHash = sourceHash,
    )

    @Test
    fun `category guess uses title artist and folder path`() {
        val plan = LibraryImportPlanner.plan(
            listOf(
                candidate(
                    uri = "content://t/1",
                    title = "Naat Sharif",
                    artist = "Owais Raza Qadri",
                ),
                candidate(
                    uri = "content://t/2",
                    name = "live.mp3",
                    path = "Qawwali/live.mp3",
                    title = "Live Session",
                    artist = "Someone",
                    duration = 300L,
                ),
                candidate(
                    uri = "content://t/3",
                    title = "Summer Song",
                    artist = "Pop Star",
                    duration = 180L,
                ),
            ),
            existing = emptyList(),
        )
        assertEquals(3, plan.importCount)
        assertEquals(1, plan.countFor(ContentCategory.NAAT))
        assertEquals(1, plan.countFor(ContentCategory.QAWWALI))
        assertEquals(1, plan.countFor(ContentCategory.SONGS))
        assertTrue(plan.importable.none { it.manualCategory })
    }

    @Test
    fun `manual assignment wins over guess per track and for all`() {
        val items = listOf(
            candidate(uri = "content://t/1", title = "Naat Sharif"),
            candidate(
                uri = "content://t/2",
                title = "Other",
                duration = 210L,
            ),
        )
        val perTrack = LibraryImportPlanner.plan(
            items,
            emptyList(),
            manualCategories = mapOf(
                "content://t/1" to ContentCategory.SONGS,
            ),
        )
        assertEquals(
            ContentCategory.SONGS,
            perTrack.importable[0].category,
        )
        assertTrue(perTrack.importable[0].manualCategory)
        assertFalse(perTrack.importable[1].manualCategory)

        val all = LibraryImportPlanner.plan(
            items,
            emptyList(),
            manualCategories = mapOf(
                "content://t/2" to ContentCategory.QAWWALI,
            ),
            manualAll = ContentCategory.NAAT,
        )
        // Whole-folder assignment applies, per-track still wins.
        assertEquals(ContentCategory.NAAT, all.importable[0].category)
        assertEquals(
            ContentCategory.QAWWALI,
            all.importable[1].category,
        )
        assertEquals(1, all.countFor(ContentCategory.NAAT))
        assertEquals(1, all.countFor(ContentCategory.QAWWALI))
    }

    @Test
    fun `existing duplicate is skipped by title artist duration`() {
        val plan = LibraryImportPlanner.plan(
            listOf(
                candidate(title = "  TRACK!! ", artist = "artist"),
                candidate(
                    uri = "content://t/2",
                    title = "Track",
                    artist = "Artist",
                    duration = 400L,
                ),
            ),
            existing = listOf(song()),
        )
        // Same normalised identity -> duplicate; a different-length
        // recording of the same title is not.
        assertEquals(1, plan.importCount)
        assertEquals(
            1,
            plan.countSkipped(ImportSkipReason.DUPLICATE_EXISTING),
        )
    }

    @Test
    fun `duplicate is skipped when duration is unknown`() {
        val plan = LibraryImportPlanner.plan(
            listOf(candidate(duration = 0L)),
            existing = listOf(song()),
        )
        assertEquals(0, plan.importCount)
        assertEquals(1, plan.duplicateCount)
    }

    @Test
    fun `re-import of same uri or hash is skipped`() {
        val uri = "content://tree/doc/9"
        val byUri = LibraryImportPlanner.plan(
            listOf(candidate(uri = uri, title = "Renamed")),
            existing = listOf(song(filePath = uri)),
        )
        assertEquals(0, byUri.importCount)

        val byHash = LibraryImportPlanner.plan(
            listOf(candidate(uri = uri, title = "Renamed")),
            existing = listOf(
                song(
                    sourceHash =
                        LibraryImportPlanner.importSourceHash(uri),
                ),
            ),
        )
        assertEquals(0, byHash.importCount)
    }

    @Test
    fun `duplicate inside the scan is skipped once`() {
        val plan = LibraryImportPlanner.plan(
            listOf(
                candidate(uri = "content://t/1"),
                candidate(uri = "content://t/2", path = "copy/track.mp3"),
                candidate(uri = "content://t/1", title = "Again"),
            ),
            existing = emptyList(),
        )
        assertEquals(1, plan.importCount)
        assertEquals(
            2,
            plan.countSkipped(ImportSkipReason.DUPLICATE_IN_SCAN),
        )
    }

    @Test
    fun `unsupported and empty files are skipped with reasons`() {
        val plan = LibraryImportPlanner.plan(
            listOf(
                candidate(
                    uri = "content://t/1",
                    name = "clip.mp4",
                    mime = "video/mp4",
                    title = "Clip",
                ),
                candidate(
                    uri = "content://t/2",
                    name = "notes.txt",
                    mime = "text/plain",
                    title = "Notes",
                ),
                candidate(
                    uri = "content://t/3",
                    name = "empty.mp3",
                    size = 0L,
                    title = "Empty",
                ),
                candidate(
                    uri = "content://t/4",
                    name = "song.flac",
                    mime = "audio/flac",
                    title = "Flac Song",
                    duration = 190L,
                ),
            ),
            existing = emptyList(),
        )
        assertEquals(1, plan.importCount)
        assertEquals(
            2,
            plan.countSkipped(ImportSkipReason.UNSUPPORTED),
        )
        assertEquals(1, plan.countSkipped(ImportSkipReason.EMPTY))
    }

    @Test
    fun `supported audio detection`() {
        assertTrue(
            LibraryImportPlanner.isSupportedAudio("a.MP3", null),
        )
        assertTrue(
            LibraryImportPlanner.isSupportedAudio("a.opus", "audio/ogg"),
        )
        assertTrue(
            LibraryImportPlanner.isSupportedAudio("noext", "audio/mpeg"),
        )
        assertFalse(
            LibraryImportPlanner.isSupportedAudio("a.wma", "audio/x-ms-wma"),
        )
        assertFalse(
            LibraryImportPlanner.isSupportedAudio("a.mp4", "audio/mp4"),
        )
        assertFalse(
            LibraryImportPlanner.isSupportedAudio("a.jpg", "image/jpeg"),
        )
    }

    @Test
    fun `plan totals bytes and artwork`() {
        val plan = LibraryImportPlanner.plan(
            listOf(
                candidate(uri = "content://t/1", size = 100L, artwork = true),
                candidate(
                    uri = "content://t/2",
                    title = "Two",
                    size = 250L,
                    duration = 201L,
                ),
            ),
            existing = emptyList(),
        )
        assertEquals(350L, plan.totalBytes)
        assertEquals(1, plan.artworkCount)
    }

    @Test
    fun `reference path and category cycling`() {
        assertTrue(
            LibraryImportPlanner.isReferencePath("content://tree/doc/1"),
        )
        assertFalse(
            LibraryImportPlanner.isReferencePath("/storage/Music/a.mp3"),
        )
        assertEquals(
            ContentCategory.NAAT,
            LibraryImportPlanner.nextCategory(ContentCategory.SONGS),
        )
        assertEquals(
            ContentCategory.SONGS,
            LibraryImportPlanner.nextCategory(ContentCategory.QAWWALI),
        )
    }

    @Test
    fun `safe display name and quality label`() {
        assertEquals(
            "a_b.mp3",
            LibraryImportPlanner.safeDisplayName("a/b.mp3"),
        )
        assertEquals(
            "hidden.mp3",
            LibraryImportPlanner.safeDisplayName(".hidden.mp3"),
        )
        assertEquals(
            "imported-audio.mp3",
            LibraryImportPlanner.safeDisplayName("  "),
        )
        assertEquals("MP3", LibraryImportPlanner.qualityLabel("a.mp3"))
        assertEquals("AUDIO", LibraryImportPlanner.qualityLabel("noext"))
    }

    @Test
    fun `normalize strips punctuation and case`() {
        assertEquals(
            "har vele channa",
            LibraryImportPlanner.normalize("  Har-Vele,  CHANNA! "),
        )
    }
}
