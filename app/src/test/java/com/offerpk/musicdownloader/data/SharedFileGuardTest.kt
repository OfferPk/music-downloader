package com.offerpk.musicdownloader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Shared-file protection (v3.26): a trashed copy and its
 * re-downloaded live copy share the thumbnail path, duplicate
 * rows can share one audio path — trash/permanent-delete of
 * one must never move or delete the other's file.
 */
class SharedFileGuardTest {

    private fun song(
        id: Long,
        filePath: String,
        thumbnailPath: String? = null,
        customArtworkPath: String? = null,
        trashedAt: Long? = null,
    ) = Song(
        id = id,
        videoId = "v$id",
        title = "T$id",
        uploader = "U",
        durationSec = 10L,
        filePath = filePath,
        thumbnailPath = thumbnailPath,
        customArtworkPath = customArtworkPath,
        trashedAt = trashedAt,
    )

    @Test fun liveCopySharingThumbnailProtectsIt() {
        val trashed = song(
            1L, "/trash/1_song.m4a",
            thumbnailPath = "/music/abc.jpg",
            trashedAt = 1_700_000_000_000L,
        )
        val live = song(
            2L, "/music/Song [abc].m4a",
            thumbnailPath = "/music/abc.jpg",
        )
        val all = listOf(trashed, live)
        assertTrue(
            SharedFileGuard.isShared("/music/abc.jpg", 1L, all),
        )
        // The trashed copy's own audio is unshared: it may go.
        assertFalse(
            SharedFileGuard.isShared("/trash/1_song.m4a", 1L, all),
        )
    }

    @Test fun duplicateRowsSharingAudioProtectIt() {
        val all = listOf(
            song(1L, "/music/same.m4a"),
            song(2L, "/music/same.m4a"),
        )
        assertTrue(
            SharedFileGuard.isShared("/music/same.m4a", 1L, all),
        )
        assertTrue(
            SharedFileGuard.isShared("/music/same.m4a", 2L, all),
        )
    }

    @Test fun ownRowAndNullPathsNeverCountAsShared() {
        val all = listOf(song(1L, "/music/a.m4a"))
        assertFalse(
            SharedFileGuard.isShared("/music/a.m4a", 1L, all),
        )
        assertFalse(SharedFileGuard.isShared(null, 1L, all))
        assertFalse(SharedFileGuard.isShared("", 1L, all))
        assertFalse(
            SharedFileGuard.isShared("/music/other.m4a", 1L, all),
        )
    }

    @Test fun equivalentSpellingsStillMatch() {
        val all = listOf(
            song(1L, "/music/a.m4a", thumbnailPath = "/music/a.jpg"),
            song(2L, "/music/b.m4a", customArtworkPath = "/music/a.jpg/"),
        )
        assertTrue(
            SharedFileGuard.isShared("/music/a.jpg", 1L, all),
        )
    }

    @Test fun referencedCoverPathsIncludeTrashedRows() {
        // v3.27: the orphan-cover cleanup set must contain a
        // trashed song's cover, or the sweep deletes it while
        // the song is still restorable.
        val trashed = song(
            1L, "/trash/1_song.m4a",
            thumbnailPath = "/music/abc.jpg",
            customArtworkPath = "/files/custom_artwork/song-1.jpg",
            trashedAt = 1_700_000_000_000L,
        )
        val live = song(
            2L, "/music/Song [def].m4a",
            thumbnailPath = "/music/def.jpg",
        )
        assertEquals(
            setOf(
                "/music/abc.jpg",
                "/files/custom_artwork/song-1.jpg",
                "/music/def.jpg",
            ),
            SharedFileGuard.referencedCoverPaths(
                listOf(trashed, live),
            ),
        )
    }

    @Test fun referencedCoverPathsDropBlanksAndNulls() {
        val songs = listOf(
            song(1L, "/music/a.m4a", thumbnailPath = ""),
            song(2L, "/music/b.m4a", thumbnailPath = "  "),
            song(3L, "/music/c.m4a"),
        )
        assertEquals(
            emptySet<String>(),
            SharedFileGuard.referencedCoverPaths(songs),
        )
    }

    @Test fun categoryMoveKeepsOriginalSharedWithAnotherRow() {
        // v3.28: duplicate + trashed rows sharing the audio —
        // the moved row gets its copy, the original stays.
        val duplicate = listOf(
            song(1L, "/music/Songs/same.m4a"),
            song(2L, "/music/Songs/same.m4a"),
        )
        assertFalse(
            SharedFileGuard.mayDeleteOriginalAfterCategoryMove(
                "/music/Songs/same.m4a", 1L, duplicate,
            ),
        )
        val trashedSharer = listOf(
            song(1L, "/music/Songs/same.m4a"),
            song(
                2L, "/music/Songs/same.m4a",
                trashedAt = 1_700_000_000_000L,
            ),
        )
        assertFalse(
            SharedFileGuard.mayDeleteOriginalAfterCategoryMove(
                "/music/Songs/same.m4a", 1L, trashedSharer,
            ),
        )
    }

    @Test fun categoryMoveMayDeleteUnsharedOriginal() {
        val songs = listOf(
            song(1L, "/music/Songs/a.m4a"),
            song(2L, "/music/Naat/b.m4a"),
        )
        assertTrue(
            SharedFileGuard.mayDeleteOriginalAfterCategoryMove(
                "/music/Songs/a.m4a", 1L, songs,
            ),
        )
    }
}
