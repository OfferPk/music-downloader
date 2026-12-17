package com.offerpk.musicdownloader.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Cached lyrics, one row per track; works fully offline after fetch. */
@Entity(tableName = "track_lyrics")
data class TrackLyrics(
    @PrimaryKey val songId: Long,
    val syncedLrc: String?,
    val plainLyrics: String?,
    val fetchedAt: Long = System.currentTimeMillis(),
)

@Dao
interface LyricsDao {
    @Query("SELECT * FROM track_lyrics WHERE songId = :songId")
    suspend fun get(songId: Long): TrackLyrics?

    /** Every cached lyric row, for backup export. */
    @Query("SELECT * FROM track_lyrics")
    suspend fun getAll(): List<TrackLyrics>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(lyrics: TrackLyrics)
}

data class LrcLine(val timeMs: Long, val text: String)

object LrcParser {
    private val TIMESTAMP = Regex("""\[(\d+):(\d{1,2})(?:[.:](\d{1,3}))?]""")

    fun parse(lrc: String): List<LrcLine> {
        val lines = mutableListOf<LrcLine>()
        for (raw in lrc.lineSequence()) {
            val matches = TIMESTAMP.findAll(raw).toList()
            if (matches.isEmpty()) continue
            val text = raw.substring(matches.last().range.last + 1).trim()
            for (match in matches) {
                val minutes = match.groupValues[1].toLong()
                val seconds = match.groupValues[2].toLong()
                val fraction = match.groupValues[3]
                val millis = when (fraction.length) {
                    0 -> 0L
                    1 -> fraction.toLong() * 100
                    2 -> fraction.toLong() * 10
                    else -> fraction.take(3).toLong()
                }
                lines.add(LrcLine((minutes * 60 + seconds) * 1000 + millis, text))
            }
        }
        return lines.sortedBy { it.timeMs }
    }

    /** Index of the line active at [positionMs], or -1 before the first. */
    fun activeIndex(lines: List<LrcLine>, positionMs: Long): Int {
        var index = -1
        for ((i, line) in lines.withIndex()) {
            if (line.timeMs <= positionMs) index = i else break
        }
        return index
    }
}

/** LRCLIB (free, no key) fetch + Room cache. */
class LyricsRepository(private val dao: LyricsDao) {

    suspend fun cached(songId: Long): TrackLyrics? = dao.get(songId)

    /** Every cached lyric row, for backup export. */
    suspend fun all(): List<TrackLyrics> = dao.getAll()

    suspend fun save(lyrics: TrackLyrics) = dao.upsert(lyrics)

    suspend fun fetchAndCache(song: Song): TrackLyrics? {
        val fetched = fetchFromLrclib(song) ?: return dao.get(song.id)
        dao.upsert(fetched)
        return fetched
    }

    private suspend fun fetchFromLrclib(song: Song): TrackLyrics? =
        withContext(Dispatchers.IO) {
            try {
                val query = "track_name=${enc(song.title)}" +
                    "&artist_name=${enc(song.uploader)}" +
                    if (song.durationSec > 0) "&duration=${song.durationSec}" else ""
                val connection = URL("https://lrclib.net/api/get?$query")
                    .openConnection() as HttpURLConnection
                connection.connectTimeout = 10_000
                connection.readTimeout = 10_000
                connection.setRequestProperty(
                    "User-Agent", "MusicDownloader (Android)",
                )
                if (connection.responseCode != 200) return@withContext null
                val json = JSONObject(
                    connection.inputStream.bufferedReader().readText(),
                )
                val synced = json.optString("syncedLyrics")
                    .takeIf { it.isNotBlank() }
                val plain = json.optString("plainLyrics")
                    .takeIf { it.isNotBlank() }
                if (synced == null && plain == null) {
                    null
                } else {
                    TrackLyrics(song.id, synced, plain)
                }
            } catch (_: Exception) {
                null
            }
        }

    private fun enc(value: String): String =
        URLEncoder.encode(value, "UTF-8")
}
