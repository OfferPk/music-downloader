package com.offerpk.musicdownloader.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Now Playing widget rules (v2.65): the widget shows and controls
 * only the session that already exists. No session = empty face
 * and every tap is a no-op (never auto-play, never a default
 * queue, never a category pick); a stopped/idle player leaves no
 * stale track; remote artwork is never fetched.
 */
class NowPlayingWidgetStateTest {

    private fun state(
        mediaId: String? = "42",
        title: String? = "Track",
        artist: String? = "Artist",
        categoryExtra: String? = "SONGS",
        isPlaying: Boolean = true,
        hasNext: Boolean = true,
        hasPrevious: Boolean = true,
        artworkUri: String? = "file:///music/cover.jpg",
        queueSize: Int = 3,
        playerIdle: Boolean = false,
    ) = NowPlayingWidgetPolicy.stateFor(
        mediaId = mediaId,
        title = title,
        artist = artist,
        categoryExtra = categoryExtra,
        isPlaying = isPlaying,
        hasNext = hasNext,
        hasPrevious = hasPrevious,
        artworkUri = artworkUri,
        queueSize = queueSize,
        playerIdle = playerIdle,
    )

    // ---- state building / empty state ----

    @Test fun liveSessionBuildsState() {
        val s = state()!!
        assertEquals("42", s.mediaId)
        assertEquals("Track", s.title)
        assertEquals("Artist", s.artist)
        assertEquals(WidgetCategory.SONGS, s.category)
        assertTrue(s.isPlaying)
        assertTrue(s.hasNext)
        assertEquals("file:///music/cover.jpg", s.artworkUri)
    }

    @Test fun noSessionIsEmpty() {
        assertNull(state(mediaId = null))
        assertNull(state(mediaId = ""))
        assertNull(state(mediaId = "   "))
        assertNull(state(queueSize = 0))
    }

    @Test fun stoppedPlayerLeavesNoStaleTrack() {
        // After Stop (podcast/preview) the item may still be in the
        // player, but idle means no session: empty face, and Play
        // cannot resurrect it.
        assertNull(state(playerIdle = true))
        assertNull(
            state(
                mediaId = "podcast:abc",
                categoryExtra = "PODCAST",
                playerIdle = true,
            ),
        )
    }

    @Test fun pausedSessionStillShows() {
        val s = state(isPlaying = false)!!
        assertFalse(s.isPlaying)
        assertEquals(
            WidgetCommand.PLAY,
            NowPlayingWidgetPolicy.resolve(WidgetAction.PLAY_PAUSE, s),
        )
    }

    // ---- category label ----

    @Test fun libraryCategoriesComeFromExtra() {
        assertEquals(WidgetCategory.SONGS, state(categoryExtra = "SONGS")!!.category)
        assertEquals(WidgetCategory.NAAT, state(categoryExtra = "NAAT")!!.category)
        assertEquals(
            WidgetCategory.QAWWALI,
            state(categoryExtra = "QAWWALI")!!.category,
        )
        assertEquals(
            WidgetCategory.NAAT,
            state(categoryExtra = " naat ")!!.category,
        )
    }

    @Test fun streamsAreLabelledFromMediaId() {
        assertEquals(
            WidgetCategory.PODCAST,
            state(mediaId = "podcast:xyz", categoryExtra = null)!!.category,
        )
        assertEquals(
            WidgetCategory.PREVIEW,
            state(mediaId = "preview:xyz", categoryExtra = null)!!.category,
        )
        // A stream id wins even over a wrong extra: never label a
        // podcast as a library section.
        assertEquals(
            WidgetCategory.PODCAST,
            state(mediaId = "podcast:xyz", categoryExtra = "NAAT")!!.category,
        )
    }

    @Test fun unknownCategoryIsNotGuessedAsSongs() {
        assertEquals(
            WidgetCategory.UNKNOWN,
            state(categoryExtra = null)!!.category,
        )
        assertEquals(
            WidgetCategory.UNKNOWN,
            state(categoryExtra = "SOMETHING")!!.category,
        )
    }

    // ---- actions: existing session only, never auto-play ----

    @Test fun noSessionEveryTapIsNoOp() {
        for (action in WidgetAction.entries) {
            assertEquals(
                WidgetCommand.NONE,
                NowPlayingWidgetPolicy.resolve(action, null),
            )
        }
    }

    @Test fun playPauseTogglesExistingSession() {
        assertEquals(
            WidgetCommand.PAUSE,
            NowPlayingWidgetPolicy.resolve(
                WidgetAction.PLAY_PAUSE,
                state(isPlaying = true),
            ),
        )
        assertEquals(
            WidgetCommand.PLAY,
            NowPlayingWidgetPolicy.resolve(
                WidgetAction.PLAY_PAUSE,
                state(isPlaying = false),
            ),
        )
    }

    @Test fun nextOnlyWhenThereIsANext() {
        assertEquals(
            WidgetCommand.NEXT,
            NowPlayingWidgetPolicy.resolve(
                WidgetAction.NEXT,
                state(hasNext = true),
            ),
        )
        assertEquals(
            WidgetCommand.NONE,
            NowPlayingWidgetPolicy.resolve(
                WidgetAction.NEXT,
                state(hasNext = false),
            ),
        )
    }

    @Test fun previousRestartsWhenNoPrevious() {
        assertEquals(
            WidgetCommand.PREVIOUS_OR_RESTART,
            NowPlayingWidgetPolicy.resolve(
                WidgetAction.PREVIOUS,
                state(hasPrevious = true),
            ),
        )
        assertEquals(
            WidgetCommand.PREVIOUS_OR_RESTART,
            NowPlayingWidgetPolicy.resolve(
                WidgetAction.PREVIOUS,
                state(hasPrevious = false),
            ),
        )
    }

    @Test fun singleTrackQueueHasNoNext() {
        val s = state(queueSize = 1, hasNext = false, hasPrevious = false)!!
        assertEquals(
            WidgetCommand.NONE,
            NowPlayingWidgetPolicy.resolve(WidgetAction.NEXT, s),
        )
    }

    // ---- artwork / text hygiene ----

    @Test fun remoteArtworkIsNeverFetched() {
        assertNull(state(artworkUri = "https://example.com/cover.jpg")!!.artworkUri)
        assertNull(state(artworkUri = "http://example.com/cover.jpg")!!.artworkUri)
        assertNull(state(artworkUri = null)!!.artworkUri)
        assertNull(state(artworkUri = "")!!.artworkUri)
        assertEquals(
            "content://media/external/audio/albumart/7",
            state(
                artworkUri = "content://media/external/audio/albumart/7",
            )!!.artworkUri,
        )
    }

    @Test fun textIsCleanedAndCapped() {
        assertEquals(
            "A B C",
            state(title = "  A\n B\t C  ")!!.title,
        )
        assertEquals("", state(title = null, artist = null)!!.title)
        val long = state(title = "x".repeat(300))!!.title
        assertTrue(long.length <= NowPlayingWidgetPolicy.MAX_TEXT_LENGTH)
        assertTrue(long.endsWith("…"))
    }

    // ---- battery: dedupe updates ----

    @Test fun unchangedStateDoesNotUpdateWidget() {
        val s = state()
        assertFalse(NowPlayingWidgetPolicy.shouldUpdate(s, state()))
        assertFalse(NowPlayingWidgetPolicy.shouldUpdate(null, null))
        assertTrue(NowPlayingWidgetPolicy.shouldUpdate(null, s))
        assertTrue(NowPlayingWidgetPolicy.shouldUpdate(s, null))
        assertTrue(
            NowPlayingWidgetPolicy.shouldUpdate(s, state(isPlaying = false)),
        )
        assertTrue(
            NowPlayingWidgetPolicy.shouldUpdate(
                s,
                state(mediaId = "43", title = "Next track"),
            ),
        )
    }
}
