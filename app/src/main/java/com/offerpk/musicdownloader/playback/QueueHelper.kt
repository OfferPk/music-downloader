package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.data.Song

/**
 * The lazy queue: favourites first (shuffled), then everything else
 * (shuffled). Build it once and the music just keeps playing — the user
 * never has to pick the next song. With [startSong], that song plays
 * first and the rest of the queue follows the same order.
 */
fun buildLazyQueue(songs: List<Song>, startSong: Song? = null): List<Song> {
    val favourites = songs.filter { it.isFavourite && it.id != startSong?.id }.shuffled()
    val rest = songs.filter { !it.isFavourite && it.id != startSong?.id }.shuffled()
    return (startSong?.let { listOf(it) } ?: emptyList()) + favourites + rest
}
