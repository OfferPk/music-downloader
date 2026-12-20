package com.offerpk.musicdownloader.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FavouriteButtonPolicyTest {

    @Test
    fun librarySongNotFavouriteShowsAdd() {
        assertEquals(
            FavouriteButtonFace.ADD_FAVOURITE,
            FavouriteButtonPolicy.face("42", isFavourite = false),
        )
    }

    @Test
    fun librarySongFavouriteShowsRemove() {
        assertEquals(
            FavouriteButtonFace.REMOVE_FAVOURITE,
            FavouriteButtonPolicy.face("42", isFavourite = true),
        )
    }

    @Test
    fun podcastKeepsStopButton() {
        assertEquals(
            FavouriteButtonFace.STOP_PODCAST,
            FavouriteButtonPolicy.face("podcast:ep1", isFavourite = null),
        )
    }

    @Test
    fun previewStreamGetsNoButton() {
        assertEquals(
            FavouriteButtonFace.NONE,
            FavouriteButtonPolicy.face("preview:abc", isFavourite = false),
        )
    }

    @Test
    fun emptyOrBlankGetsNoButton() {
        assertEquals(
            FavouriteButtonFace.NONE,
            FavouriteButtonPolicy.face(null, isFavourite = false),
        )
        assertEquals(
            FavouriteButtonFace.NONE,
            FavouriteButtonPolicy.face("", isFavourite = true),
        )
    }

    @Test
    fun unknownFlagShowsNoLyingHeart() {
        assertEquals(
            FavouriteButtonFace.NONE,
            FavouriteButtonPolicy.face("42", isFavourite = null),
        )
    }

    @Test
    fun tapTogglesThePlayingSong() {
        assertEquals(
            42L,
            FavouriteButtonPolicy.toggleTarget(42L, 42L, null),
        )
    }

    @Test
    fun staleTapAfterTrackChangeIsIgnored() {
        assertNull(FavouriteButtonPolicy.toggleTarget(42L, 43L, null))
        assertNull(FavouriteButtonPolicy.toggleTarget(42L, null, null))
    }

    @Test
    fun doubleTapWhileWritingIsIgnored() {
        assertNull(FavouriteButtonPolicy.toggleTarget(42L, 42L, 42L))
    }

    @Test
    fun invalidButtonIdIsIgnored() {
        assertNull(FavouriteButtonPolicy.toggleTarget(0L, 0L, null))
        assertNull(FavouriteButtonPolicy.toggleTarget(-1L, -1L, null))
    }
}
