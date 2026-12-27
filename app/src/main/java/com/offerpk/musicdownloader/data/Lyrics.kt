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
 * timing adjustment for synced lyrics (see [LyricsOffset]);
 * [hasOffsetProfile] says the user set it for this track on purpose,
 * so an explicit 0 is honoured instead of falling back to the
 * all-songs default offset.
 *
 * The alternate* columns (v2.83) hold the user's own translation /
 * transliteration of these lyrics (see [LyricsTranslation]): pasted
 * by the user, cached offline in this row, shown under the original
 * and never replacing it. [alternateOriginalChecksum] binds the
 * alternate to the original it was written for; when the original
 * changes, the stale alternate is stripped, not shown.
 */
@Entity(tableName = "track_lyrics")
data class TrackLyrics(
    @PrimaryKey val songId: Long,
    val syncedLrc: String?,
    val plainLyrics: String?,
    val fetchedAt: Long = System.currentTimeMillis(),
    @ColumnInfo(defaultValue = "0") val isCustom: Boolean = false,
    @ColumnInfo(defaultValue = "0") val offsetMs: Long = 0L,
    @ColumnInfo(defaultValue = "0") val hasOffsetProfile: Boolean = false,
    val alternateLyrics: String? = null,
    val alternateKind: String? = null,
    val alternateLanguage: String? = null,
    val alternateOriginalChecksum: String? = null,
) {
    /** The stored alternate, or null when none was saved. */
    fun alternate(): LyricsAlternate? = LyricsTranslation.fromStored(
        alternateLyrics, alternateKind, alternateLanguage,
        alternateOriginalChecksum,
    )

    /** The alternate only while it still belongs to this original. */
    fun currentAlternate(): LyricsAlternate? =
        LyricsTranslation.currentOrNull(
            alternate(),
            LyricsTranslation.originalText(syncedLrc, plainLyrics),
        )

    /** Copy carrying [alternate] (null clears only the alternate). */
    fun withAlternate(alternate: LyricsAlternate?): TrackLyrics = copy(
        alternateLyrics = alternate?.text,
        alternateKind = alternate?.kind?.name,
        alternateLanguage = alternate?.language?.tag,
        alternateOriginalChecksum = alternate?.originalChecksum,
    )

    /**
     * Copy with a stale alternate stripped: if the alternate no
     * longer belongs to the original in this row, its columns are
     * cleared and everything else — original, offset, custom flag —
     * is preserved exactly.
     */
    fun stripStaleAlternate(): TrackLyrics =
        if (alternate() == null || currentAlternate() != null) {
            this
        } else {
            withAlternate(null)
        }
}

@Dao
interface LyricsDao {
    @Query("SELECT * FROM track_lyrics WHERE songId = :songId")
    suspend fun get(songId: Long): TrackLyrics?

    /** Every cached lyric row, for backup export. */
    @Query("SELECT * FROM track_lyrics")
    suspend fun getAll(): List<TrackLyrics>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(lyrics: TrackLyrics)

    @Query("DELETE FROM track_lyrics WHERE songId = :songId")
    suspend fun delete(songId: Long)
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

    /**
     * The offset that actually applies: this track's own profile when
     * the user saved one (an explicit 0 included), otherwise the
     * all-songs default. Both sides are clamped, so a hand-edited
     * backup or preference can never push lyrics minutes away.
     */
    fun resolve(
        hasPerSongProfile: Boolean,
        perSongOffsetMs: Long,
        globalDefaultMs: Long,
    ): Long = clamp(
        if (hasPerSongProfile) perSongOffsetMs else globalDefaultMs,
    )

    /**
     * Tap-to-sync: the user taps the line being sung right now, so
     * the offset that makes that line active at the current media
     * position is line-time minus position. Clamped like every
     * offset, so one stray tap cannot throw timing far away.
     */
    fun tapToSyncOffset(lineTimeMs: Long, positionMs: Long): Long =
        clamp(lineTimeMs - positionMs.coerceAtLeast(0L))

    /** A speed the timing maths can trust; anything odd is 1x. */
    fun sanitizeSpeed(speed: Float): Float =
        if (speed.isFinite() && speed > 0f) {
            speed.coerceIn(0.25f, 4f)
        } else {
            1f
        }

    /**
     * Media position [elapsedWallMs] after [positionMs] at [speed].
     * The offset itself lives in media time and is never scaled by
     * speed: at 2x the song reaches a line sooner in wall time, but
     * the line still starts at the same media timestamp, so the
     * highlight stays correct across speed changes. Negative elapsed
     * (clock hiccup) never moves the position backwards.
     */
    fun projectedPosition(
        positionMs: Long,
        elapsedWallMs: Long,
        speed: Float,
    ): Long {
        val elapsed = elapsedWallMs.coerceAtLeast(0L)
        val advanced = (elapsed * sanitizeSpeed(speed)).toLong()
        return (positionMs.coerceAtLeast(0L) + advanced).coerceAtLeast(0L)
    }

    /** Effective (offset-shifted) position after wall-clock elapsed. */
    fun effectivePositionAt(
        positionMs: Long,
        elapsedWallMs: Long,
        speed: Float,
        offsetMs: Long,
    ): Long = effectivePosition(
        projectedPosition(positionMs, elapsedWallMs, speed),
        offsetMs,
    )
}

/** Which lyrics view is safe to show for a cached row. */
enum class LyricsDisplay { SYNCED, PLAIN, NONE }

/**
 * Unsynced-lyrics safe fallback (pure, unit-tested): synced text that
 * parses to no timed lines (a pasted header, a broken fetch) must
 * never render as an empty synced list — the plain half shows
 * instead, and with neither half the honest "no lyrics" state shows.
 * Timing controls only ever attach to [LyricsDisplay.SYNCED].
 */
object LyricsDisplayPolicy {
    fun decide(syncedLrc: String?, plainLyrics: String?): LyricsDisplay =
        when {
            !syncedLrc.isNullOrBlank() &&
                LrcParser.parse(syncedLrc).isNotEmpty() ->
                LyricsDisplay.SYNCED
            !plainLyrics.isNullOrBlank() -> LyricsDisplay.PLAIN
            else -> LyricsDisplay.NONE
        }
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

    /** Remove a lyrics row entirely (restore undo, v3.08). */
    suspend fun delete(songId: Long) = dao.delete(songId)

    /** Every cached lyric row, for backup export. */
    suspend fun all(): List<TrackLyrics> = dao.getAll()

    /**
     * Saves [lyrics]. Unless [clearAlternate] is set (the user
     * explicitly removed their translation), an alternate already
     * stored for this track is preserved when the incoming row does
     * not carry one — no caller that rebuilds a row (paste, import,
     * offset save) can accidentally wipe the user's translation.
     * A stale alternate (written for different original words) is
     * stripped on the way in, never stored to be shown against the
     * wrong lyrics later.
     */
    suspend fun save(lyrics: TrackLyrics, clearAlternate: Boolean = false) {
        var toSave = lyrics.copy(
            offsetMs = LyricsOffset.clamp(lyrics.offsetMs),
        )
        if (!clearAlternate && toSave.alternate() == null) {
            dao.get(lyrics.songId)?.alternate()?.let { stored ->
                toSave = toSave.withAlternate(stored)
            }
        }
        dao.upsert(toSave.stripStaleAlternate())
    }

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
        val toSave = fetched.copy(
            offsetMs = existing?.offsetMs ?: 0L,
            hasOffsetProfile = existing?.hasOffsetProfile ?: false,
            // The user's translation/transliteration survives a
            // refresh only while the refreshed original is still the
            // words it was written for (checksum match); a different
            // original strips it instead of mislabelling new lyrics.
            alternateLyrics = existing?.alternateLyrics,
            alternateKind = existing?.alternateKind,
            alternateLanguage = existing?.alternateLanguage,
            alternateOriginalChecksum =
                existing?.alternateOriginalChecksum,
        ).stripStaleAlternate()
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

    /**
     * Response body on HTTP 200, null on any failure.
     * Bounded (v4.04): a broken/hostile lyrics response can
     * never fill memory; redirects are not followed away
     * from the fixed https endpoint.
     */
    private fun httpGet(url: String): String? {
        var connection: HttpURLConnection? = null
        return try {
            connection = URL(url).openConnection()
                as HttpURLConnection
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty(
                "User-Agent", "MusicDownloader (Android)",
            )
            if (connection.responseCode != 200) {
                null
            } else {
                connection.inputStream.use { input ->
                    BoundedTextReader.read(input, 512L * 1024L)
                }
            }
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun enc(value: String): String =
        URLEncoder.encode(value, "UTF-8")
}
