package com.offerpk.musicdownloader.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Cached lyrics, one row per track; works fully offline after fetch.
 * [isCustom] marks lyrics the user pasted/edited themselves: a network
 * refresh must never replace them. [offsetMs] is the user's per-track
 * timing adjustment for synced lyrics (see [LyricsOffset]).
 */
@Entity(tableName = "track_lyrics")
data class TrackLyrics(
    @PrimaryKey val songId: Long,
    val syncedLrc: String?,
    val plainLyrics: String?,
    val fetchedAt: Long = System.currentTimeMillis(),
    @ColumnInfo(defaultValue = "0") val isCustom: Boolean = false,
    @ColumnInfo(defaultValue = "0") val offsetMs: Long = 0L,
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
    private val OFFSET_TAG = Regex("""\[offset:\s*([+-]?\d+)\s*]""", RegexOption.IGNORE_CASE)

    fun parse(lrc: String): List<LrcLine> {
        // Standard LRC [offset:+500] tag: a positive value shifts the
        // lyrics earlier, so each timestamp moves by -offset.
        val shiftMs = -(OFFSET_TAG.find(lrc)?.groupValues?.get(1)?.toLongOrNull() ?: 0L)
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
                val timeMs = (minutes * 60 + seconds) * 1000 + millis + shiftMs
                lines.add(LrcLine(timeMs.coerceAtLeast(0L), text))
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

/**
 * Per-track synced-lyrics timing adjustment. A positive offset makes
 * lines become active earlier (the lyrics were running late); tapping
 * a line seeks to line-time minus the offset so playback and highlight
 * stay in step. Bounded so a stray tap can never throw lyrics minutes
 * away from the song.
 */
object LyricsOffset {
    const val MAX_MS = 10_000L
    const val STEP_MS = 500L

    fun clamp(offsetMs: Long): Long = offsetMs.coerceIn(-MAX_MS, MAX_MS)

    /** [steps] > 0 = lyrics earlier, < 0 = lyrics later. */
    fun adjust(currentMs: Long, steps: Int): Long =
        clamp(currentMs + steps * STEP_MS)

    fun effectivePosition(positionMs: Long, offsetMs: Long): Long =
        (positionMs + clamp(offsetMs)).coerceAtLeast(0L)

    fun seekTarget(lineTimeMs: Long, offsetMs: Long): Long =
        (lineTimeMs - clamp(offsetMs)).coerceAtLeast(0L)
}

/** One LRCLIB result, before the match guard decides to trust it. */
data class LrclibCandidate(
    val trackName: String,
    val artistName: String,
    val durationSec: Long,
    val syncedLrc: String?,
    val plainLyrics: String?,
    val instrumental: Boolean = false,
)

/**
 * LRCLIB matching confidence + wrong-lyrics guard (pure, unit-tested).
 *
 * Downloaded tracks carry YouTube-style titles ("Song | Official
 * Video") and channel names as the uploader, so an exact string match
 * against LRCLIB almost never happens — and blindly trusting the
 * first 200 response can cache a different song's lyrics forever.
 * Candidates are therefore scored on normalised title, artist and
 * duration, and anything below the bar is rejected: no lyrics is
 * better than wrong lyrics, and the user can still paste their own.
 */
object LyricsMatch {
    const val ACCEPT_THRESHOLD = 0.62
    const val MIN_TITLE_SIMILARITY = 0.5

    /** Beyond this the candidate is a different version, not this track. */
    const val MAX_DURATION_DIFF_SEC = 20L

    private val NOISE_TOKENS = setOf(
        "official", "video", "audio", "lyrics", "lyric", "hd", "4k",
        "visualizer", "topic", "vevo", "officialvideo",
    )
    private val BRACKETED = Regex("""[\(\[\{][^\)\]\}]*[\)\]\}]""")
    private val FEATURING = Regex(
        """\b(feat|ft|featuring)\b.*$""", RegexOption.IGNORE_CASE,
    )

    /** Lowercase, noise/brackets/featuring stripped, words only. */
    fun normalize(value: String): String {
        val withoutBrackets = BRACKETED.replace(value.lowercase(), " ")
        val withoutFeaturing = FEATURING.replace(withoutBrackets, " ")
        return withoutFeaturing
            .replace(Regex("""[^\p{L}\p{N}]+"""), " ")
            .split(' ')
            .filter { it.isNotEmpty() && it !in NOISE_TOKENS }
            .joinToString(" ")
    }

    /** Title as sent to LRCLIB: YouTube decoration removed. */
    fun cleanTitleForSearch(title: String): String {
        val cleaned = FEATURING.replace(BRACKETED.replace(title, " "), " ")
            .substringBefore('|')
            .replace(Regex("""\s+"""), " ")
            .trim(' ', '-', '–', '—')
        return cleaned.ifBlank { title.trim() }
    }

    /** Uploader as sent to LRCLIB: channel decoration removed. */
    fun cleanArtistForSearch(artist: String): String {
        val cleaned = artist.trim()
            .removeSuffix("- Topic").removeSuffix("- topic")
            .removeSuffix("VEVO").removeSuffix("Vevo")
            .trim(' ', '-', '–', '—')
        return cleaned.ifBlank { artist.trim() }
    }

    /** Token similarity of two already-normalised strings, 0..1. */
    fun similarity(a: String, b: String): Double {
        val tokensA = normalize(a).split(' ').filter { it.isNotEmpty() }.toSet()
        val tokensB = normalize(b).split(' ').filter { it.isNotEmpty() }.toSet()
        if (tokensA.isEmpty() || tokensB.isEmpty()) return 0.0
        if (tokensA == tokensB) return 1.0
        val intersection = tokensA.intersect(tokensB).size
        if (intersection == 0) return 0.0
        val smaller = minOf(tokensA.size, tokensB.size)
        val larger = maxOf(tokensA.size, tokensB.size)
        // One title fully inside the other ("Song" vs "Song Live"):
        // likely the same song, but not certain enough for a 1.0.
        if (intersection == smaller) {
            return 0.75 + 0.25 * smaller.toDouble() / larger
        }
        return 2.0 * intersection / (tokensA.size + tokensB.size)
    }

    fun durationScore(songDurationSec: Long, candidateDurationSec: Long): Double {
        if (songDurationSec <= 0 || candidateDurationSec <= 0) return 0.0
        return when (abs(songDurationSec - candidateDurationSec)) {
            in 0L..2L -> 1.0
            in 3L..5L -> 0.85
            in 6L..10L -> 0.6
            in 11L..MAX_DURATION_DIFF_SEC -> 0.3
            else -> 0.0
        }
    }

    /**
     * Weighted confidence 0..1. Title dominates; artist is worth less
     * because the uploader is often a channel, not the singer; unknown
     * artist/duration redistribute their weight instead of scoring 0.
     */
    fun confidence(
        songTitle: String,
        songArtist: String,
        songDurationSec: Long,
        candidate: LrclibCandidate,
    ): Double {
        if (candidate.trackName.isBlank()) return 0.0
        var weighted = 0.55 * similarity(songTitle, candidate.trackName)
        var totalWeight = 0.55
        if (songArtist.isNotBlank() && candidate.artistName.isNotBlank()) {
            weighted += 0.20 * similarity(songArtist, candidate.artistName)
            totalWeight += 0.20
        }
        if (songDurationSec > 0 && candidate.durationSec > 0) {
            weighted += 0.25 * durationScore(songDurationSec, candidate.durationSec)
            totalWeight += 0.25
        }
        return (weighted / totalWeight).coerceIn(0.0, 1.0)
    }

    /**
     * Lyrics halves worth keeping. Drops a synced half that cannot
     * belong to this track (fewer than two timed lines, or lines
     * running far past the end of the song) and a stub plain half.
     */
    fun usableLyrics(
        candidate: LrclibCandidate,
        songDurationSec: Long,
    ): Pair<String?, String?> {
        val synced = candidate.syncedLrc?.takeIf { it.isNotBlank() }?.takeIf { lrc ->
            val lines = LrcParser.parse(lrc)
            lines.size >= 2 &&
                (songDurationSec <= 0 ||
                    lines.last().timeMs <= (songDurationSec + 45) * 1000)
        }
        val plain = candidate.plainLyrics?.takeIf { it.trim().length >= 10 }
        return synced to plain
    }

    /** The wrong-lyrics guard: every check must pass to cache a result. */
    fun isAcceptable(
        songTitle: String,
        songArtist: String,
        songDurationSec: Long,
        candidate: LrclibCandidate,
    ): Boolean {
        if (candidate.instrumental) return false
        val (synced, plain) = usableLyrics(candidate, songDurationSec)
        if (synced == null && plain == null) return false
        if (similarity(songTitle, candidate.trackName) < MIN_TITLE_SIMILARITY) {
            return false
        }
        if (songDurationSec > 0 && candidate.durationSec > 0 &&
            abs(songDurationSec - candidate.durationSec) > MAX_DURATION_DIFF_SEC
        ) {
            return false
        }
        return confidence(songTitle, songArtist, songDurationSec, candidate) >=
            ACCEPT_THRESHOLD
    }

    /** Best acceptable candidate, or null when none can be trusted. */
    fun pickBest(
        songTitle: String,
        songArtist: String,
        songDurationSec: Long,
        candidates: List<LrclibCandidate>,
    ): LrclibCandidate? = candidates
        .filter { isAcceptable(songTitle, songArtist, songDurationSec, it) }
        .maxWithOrNull(
            compareBy<LrclibCandidate> {
                confidence(songTitle, songArtist, songDurationSec, it)
            }.thenBy { usableLyrics(it, songDurationSec).first != null }
                .thenBy {
                    -abs(songDurationSec - it.durationSec)
                },
        )
}

/** LRCLIB (free, no key) fetch + Room cache. */
class LyricsRepository(private val dao: LyricsDao) {

    suspend fun cached(songId: Long): TrackLyrics? = dao.get(songId)

    /** Every cached lyric row, for backup export. */
    suspend fun all(): List<TrackLyrics> = dao.getAll()

    suspend fun save(lyrics: TrackLyrics) =
        dao.upsert(lyrics.copy(offsetMs = LyricsOffset.clamp(lyrics.offsetMs)))

    /**
     * Fetches from LRCLIB and caches the result — unless the user has
     * pasted their own lyrics for this track, which a refresh must
     * never replace, or no candidate passes the match guard, in which
     * case whatever is already cached is kept as-is.
     */
    suspend fun fetchAndCache(song: Song): TrackLyrics? {
        val existing = dao.get(song.id)
        if (existing?.isCustom == true) return existing
        val fetched = fetchFromLrclib(song) ?: return existing
        val toSave = fetched.copy(offsetMs = existing?.offsetMs ?: 0L)
        dao.upsert(toSave)
        return toSave
    }

    private suspend fun fetchFromLrclib(song: Song): TrackLyrics? =
        withContext(Dispatchers.IO) {
            val title = LyricsMatch.cleanTitleForSearch(song.title)
            val artist = LyricsMatch.cleanArtistForSearch(song.uploader)
            // Exact lookup first; if its answer fails the guard (or it
            // has none), search and let the guard pick the best match.
            val exactQuery = "track_name=${enc(title)}" +
                "&artist_name=${enc(artist)}" +
                if (song.durationSec > 0) "&duration=${song.durationSec}" else ""
            val exact = httpGet("https://lrclib.net/api/get?$exactQuery")
                ?.let { runCatching { parseCandidate(JSONObject(it)) }.getOrNull() }
            val chosen = exact?.takeIf {
                LyricsMatch.isAcceptable(song.title, song.uploader, song.durationSec, it)
            } ?: run {
                val searchQuery = "track_name=${enc(title)}" +
                    "&artist_name=${enc(artist)}"
                val body = httpGet("https://lrclib.net/api/search?$searchQuery")
                    ?: return@withContext null
                val array = runCatching { JSONArray(body) }.getOrNull()
                    ?: return@withContext null
                val candidates = (0 until minOf(array.length(), 20)).mapNotNull { i ->
                    array.optJSONObject(i)?.let { parseCandidate(it) }
                }
                LyricsMatch.pickBest(song.title, song.uploader, song.durationSec, candidates)
            } ?: return@withContext null
            val (synced, plain) = LyricsMatch.usableLyrics(chosen, song.durationSec)
            if (synced == null && plain == null) {
                null
            } else {
                TrackLyrics(song.id, synced, plain)
            }
        }

    private fun parseCandidate(json: JSONObject): LrclibCandidate =
        LrclibCandidate(
            trackName = json.optString("trackName"),
            artistName = json.optString("artistName"),
            durationSec = json.optDouble("duration", 0.0).toLong(),
            syncedLrc = json.optString("syncedLyrics").takeIf { it.isNotBlank() },
            plainLyrics = json.optString("plainLyrics").takeIf { it.isNotBlank() },
            instrumental = json.optBoolean("instrumental", false),
        )

    /** Response body on HTTP 200, null on any failure. */
    private fun httpGet(url: String): String? = try {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 10_000
        connection.readTimeout = 10_000
        connection.setRequestProperty("User-Agent", "MusicDownloader (Android)")
        if (connection.responseCode != 200) {
            null
        } else {
            connection.inputStream.bufferedReader().readText()
        }
    } catch (_: Exception) {
        null
    }

    private fun enc(value: String): String =
        URLEncoder.encode(value, "UTF-8")
}
