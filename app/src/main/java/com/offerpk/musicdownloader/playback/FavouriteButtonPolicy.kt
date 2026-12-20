package com.offerpk.musicdownloader.playback

/**
 * Which custom button the media notification / Android Auto
 * now-playing screen shows for the current item (v3.19).
 *
 * A library song (numeric media id) gets a favourite toggle
 * whose face follows the stored flag; a podcast keeps its Stop
 * button; a preview stream, an unknown id or an empty player
 * gets nothing — a heart there would have no library row to
 * write to. The button carries the song id it was built for,
 * so a tap that arrives after the track changed (stale
 * notification face) is ignored instead of toggling whichever
 * song happens to be playing now.
 */
enum class FavouriteButtonFace {
    NONE,
    STOP_PODCAST,
    ADD_FAVOURITE,
    REMOVE_FAVOURITE,
}

object FavouriteButtonPolicy {

    fun face(
        mediaId: String?,
        isFavourite: Boolean?,
        podcastPrefix: String = "podcast:",
    ): FavouriteButtonFace {
        if (mediaId.isNullOrBlank()) return FavouriteButtonFace.NONE
        if (mediaId.startsWith(podcastPrefix)) {
            return FavouriteButtonFace.STOP_PODCAST
        }
        // Library songs carry their numeric row id. Anything
        // else (preview streams, browse nodes) has no row.
        if (mediaId.toLongOrNull() == null) {
            return FavouriteButtonFace.NONE
        }
        // Unknown flag (row not loaded yet / deleted): show no
        // button rather than a heart that lies about the state.
        if (isFavourite == null) return FavouriteButtonFace.NONE
        return if (isFavourite) {
            FavouriteButtonFace.REMOVE_FAVOURITE
        } else {
            FavouriteButtonFace.ADD_FAVOURITE
        }
    }

    /**
     * The song a favourite tap may toggle, or null to ignore
     * the tap: the button must name the song still playing,
     * and no other toggle for it may already be in flight
     * (a double-tap on a slow car screen must not flip the
     * flag twice and land back where it started).
     */
    fun toggleTarget(
        buttonSongId: Long,
        currentSongId: Long?,
        toggleInFlightFor: Long?,
    ): Long? {
        if (buttonSongId <= 0L) return null
        if (currentSongId == null || currentSongId != buttonSongId) {
            return null
        }
        if (toggleInFlightFor == buttonSongId) return null
        return buttonSongId
    }
}
