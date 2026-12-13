package com.offerpk.musicdownloader.data

import java.io.File
import kotlinx.coroutines.flow.Flow

class SongRepository(private val dao: SongDao) {
    fun getAllSongs(): Flow<List<Song>> = dao.getAllSongs()
    fun getFavouriteSongs(): Flow<List<Song>> = dao.getFavouriteSongs()
    suspend fun getAllSongsOnce(): List<Song> = dao.getAllSongsOnce()
    suspend fun getSongById(id: Long): Song? = dao.getSongById(id)
    suspend fun getSongByVideoId(videoId: String): Song? = dao.getSongByVideoId(videoId)

    suspend fun addSong(song: Song): Long = dao.insert(song)

    suspend fun toggleFavourite(song: Song) {
        dao.setFavourite(song.id, !song.isFavourite)
    }

    /** Sets the favourite flag outright (backup import restores it). */
    suspend fun setFavourite(songId: Long, favourite: Boolean) {
        dao.setFavourite(songId, favourite)
    }

    suspend fun savePosition(songId: Long, positionMs: Long) {
        dao.savePosition(songId, positionMs)
    }

    /** Deletes the record and the audio + thumbnail files from the phone. */
    suspend fun deleteSong(song: Song) {
        dao.delete(song)
        File(song.filePath).takeIf { it.exists() }?.delete()
        song.thumbnailPath?.let { path ->
            File(path).takeIf { it.exists() }?.delete()
        }
    }
}
