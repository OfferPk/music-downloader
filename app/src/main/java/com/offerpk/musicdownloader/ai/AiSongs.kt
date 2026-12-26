package com.offerpk.musicdownloader.ai

import android.content.Context
import android.os.StatFs
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.offerpk.musicdownloader.MusicApp
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.ContentCategoryClassifier
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.download.ShareDownloadOutcome
import com.offerpk.musicdownloader.search.SearchResult
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.ln
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/**
 * AI Downloads (v3.63): five songs a day in the user's own
 * style, clearly marked in their own Library section.
 *
 * Style is learned per category from the real library —
 * play count, favourites, artist and genre — so Songs,
 * Naat and Qawwali profiles never mix and every AI song is
 * downloaded into the exact category it was picked for.
 * Removing an AI song only removes it from the AI section
 * (the file stays in the library unless the user deletes it
 * there themselves) and teaches the profile: that song never
 * returns and its artist/style weight drops.
 *
 * Guards: Settings on/off, Wi-Fi-only by default, free-space
 * floor, five new songs per local day at most, bounded
 * retries, existing/removed songs never re-downloaded.
 * Gemini (user's own key) only writes search queries from an
 * aggregate style summary; candidates are real search
 * results ranked locally. No key = local style still works.
 */

enum class AiSongStatus { QUEUED, DOWNLOADED, REMOVED, FAILED }

data class AiSongEntry(
    val videoId: String,
    val title: String,
    val artist: String,
    val category: ContentCategory,
    val day: String,
    val status: AiSongStatus = AiSongStatus.QUEUED,
    val attempts: Int = 0,
    val addedAtMs: Long = System.currentTimeMillis(),
    /** Search that found it (AI record source, v3.64). */
    val sourceQuery: String = "",
    /** Seconds, for the hard tombstone fingerprint (v3.68). */
    val durationSec: Long = 0L,
    /** Kyun Chuna one-line reason (v3.68). */
    val reason: String = "",
    /**
     * Where this entry came from (v3.69): daily / more /
     * review / index. Only daily entries eat the daily
     * five count; a manual Review/Index pick never does.
     */
    val origin: String = ORIGIN_DAILY,
    /**
     * Why a REMOVED entry was removed (v3.69): "" / user /
     * cleanup. Cleanup carries no tombstone and no taste
     * or source penalty.
     */
    val removedReason: String = "",
) {
    companion object {
        const val ORIGIN_DAILY = "daily"
        const val ORIGIN_MORE = "more"
        const val ORIGIN_REVIEW = "review"
        const val ORIGIN_INDEX = "index"
        const val REASON_USER = "user"
        const val REASON_CLEANUP = "cleanup"

        fun fromJson(obj: JSONObject): AiSongEntry? {
            val id = obj.optString("videoId").trim()
            if (id.isBlank()) return null
            // Strict (v3.70 Boundary): unknown category
            // drops the entry instead of filing it as Songs.
            val category = ContentCategory.parseStrict(
                obj.optString("category"),
            ) ?: return null
            return AiSongEntry(
                videoId = id,
                title = obj.optString("title"),
                artist = obj.optString("artist"),
                category = category,
                day = obj.optString("day"),
                status = runCatching {
                    AiSongStatus.valueOf(obj.optString("status"))
                }.getOrDefault(AiSongStatus.QUEUED),
                attempts = obj.optInt("attempts").coerceAtLeast(0),
                addedAtMs = obj.optLong("addedAtMs"),
                sourceQuery = obj.optString("sourceQuery"),
                durationSec = obj.optLong("durationSec")
                    .coerceAtLeast(0L),
                reason = obj.optString("reason"),
                origin = obj.optString("origin")
                    .ifBlank { ORIGIN_DAILY },
                removedReason = obj.optString("removedReason"),
            )
        }
    }

    fun toJson(): JSONObject = JSONObject()
        .put("videoId", videoId)
        .put("title", title)
        .put("artist", artist)
        .put("category", category.name)
        .put("day", day)
        .put("status", status.name)
        .put("attempts", attempts)
        .put("addedAtMs", addedAtMs)
        .put("sourceQuery", sourceQuery)
        .put("durationSec", durationSec)
        .put("reason", reason)
        .put("origin", origin)
        .put("removedReason", removedReason)

}

/**
 * Which library songs carry the clear AI tag (v3.65 fix):
 * Chief's AI-downloaded five showed as ordinary songs in the
 * main Library list, because only the AI Downloads section
 * marked them. Every AI entry that actually landed (queued
 * counts — it may already be in the library before the next
 * run marks it downloaded; removed counts too, it was still
 * AI-downloaded) tags its song, matched by videoId AND
 * category so a tag can never cross Songs/Naat/Qawwali.
 * FAILED entries never downloaded, so they never tag a song
 * the user later got themselves. Existing AI songs are
 * tagged from the stored entries — no migration, no rewrite.
 */
object AiTagPolicy {

    fun taggedKeys(
        entries: List<AiSongEntry>,
    ): Set<Pair<String, String>> =
        entries
            .filter { it.status != AiSongStatus.FAILED }
            .map { it.videoId to it.category.name }
            .toSet()

    fun isAiDownload(
        song: Song,
        taggedKeys: Set<Pair<String, String>>,
    ): Boolean = (song.videoId to song.category) in taggedKeys
}

data class AiCategoryProfile(
    val category: ContentCategory,
    val weight: Double,
    val artists: List<Pair<String, Double>>,
    val genres: List<Pair<String, Double>>,
    /** Playlist/library mood, strongest first (v3.66). */
    val moods: List<Pair<String, Double>> = emptyList(),
    /** Words from liked titles, strongest first (v3.66). */
    val titleWords: List<Pair<String, Double>> = emptyList(),
    val dislikedArtists: Set<String> = emptySet(),
    val dislikedMoods: Set<String> = emptySet(),
)

object AiSongsPolicy {

    const val DAILY_LIMIT = 5
    const val MAX_ATTEMPTS = 3
    const val MIN_FREE_BYTES = 500L * 1024 * 1024

    fun songWeight(song: Song): Double =
        1.0 + song.playCount.coerceAtLeast(0) * 2.0 +
            if (song.isFavourite) 5.0 else 0.0

    /**
     * Mood words recognised in titles, genres, albums and
     * playlist names (v3.66). Chief's first AI five did not
     * match his playlist mood, so mood is now learned from
     * the whole gallery — library, playlists, favourites,
     * plays, skips, likes and deletes — per category, and a
     * candidate that matches none of it is not downloaded
     * on a guess.
     */
    private val MOOD_KEYWORDS: Map<String, List<String>> = mapOf(
        "punjabi" to listOf("punjabi", "bhangra"),
        "sad" to listOf(
            "sad", "dard", "judai", "bewafa", "heartbreak",
            "alone", "rona", "tanha",
        ),
        "romantic" to listOf(
            "romantic", "love", "ishq", "mohabbat", "pyaar",
            "pyar", "dil",
        ),
        "party" to listOf(
            "party", "dance", "dj", "remix", "bass", "club",
            "wedding", "shaadi", "shadi",
        ),
        "chill" to listOf(
            "chill", "lofi", "lo-fi", "slow", "acoustic",
            "unplugged", "sukoon",
        ),
        "sufi" to listOf("sufi", "kalam", "kalaam"),
        "classic" to listOf(
            "old", "classic", "golden", "retro", "90s",
        ),
        "drive" to listOf("drive", "safar", "highway"),
        "workout" to listOf("workout", "gym", "motivation"),
        "urdu" to listOf("urdu"),
        "hindi" to listOf("hindi", "bollywood"),
    )

    private val TITLE_STOP_WORDS = setOf(
        "song", "songs", "video", "official", "audio",
        "lyrics", "full", "new", "latest", "hd", "feat",
        "featuring", "music", "youtube", "mp3", "with",
        "from", "the", "and", "for",
    )

    /** Mood tokens present in free text, lower-cased. */
    fun moodsIn(text: String): Set<String> {
        val lower = " ${text.lowercase()} "
        return MOOD_KEYWORDS.entries
            .filter { (_, words) ->
                words.any { word ->
                    lower.contains(" $word ") ||
                        lower.contains(" $word-") ||
                        lower.contains("-$word ")
                }
            }
            .map { it.key }
            .toSet()
    }

    private fun titleWordsIn(text: String): Set<String> =
        text.lowercase()
            .split(Regex("[^a-z0-9]+"))
            .filter { it.length >= 4 && it !in TITLE_STOP_WORDS }
            .toSet()

    fun profiles(
        songs: List<Song>,
        entries: List<AiSongEntry>,
        records: List<AiRecordEvent> = emptyList(),
        playlistNamesBySongId: Map<Long, List<String>> = emptyMap(),
        nowMs: Long = System.currentTimeMillis(),
    ): List<AiCategoryProfile> =
        ContentCategory.entries.map { category ->
            val inCategory = songs.filter {
                it.category == category.name && it.trashedAt == null
            }
            val artists = mutableMapOf<String, Double>()
            val genres = mutableMapOf<String, Double>()
            val moods = mutableMapOf<String, Double>()
            val titleWords = mutableMapOf<String, Double>()
            val dislikedArtists = mutableSetOf<String>()
            val dislikedMoods = mutableSetOf<String>()
            // (videoId, category) truth (v3.70 Boundary):
            // taste signals never cross sections; a legacy
            // unscoped record still speaks for its song.
            val recordByKey = records
                .filter { it.category != null }
                .associateBy { it.videoId to it.category }
            val legacyRecordById = records
                .filter { it.category == null }
                .associateBy { it.videoId }
            val entryByKey = entries.associateBy {
                it.videoId to it.category
            }
            // Quick adaptation (v3.66): the newest AI batch's
            // verdict counts double, so liking or deleting
            // today's five steers the very next batch.
            val latestEntryMs = entries.maxOfOrNull { it.addedAtMs }
                ?: 0L
            fun freshBoost(entry: AiSongEntry?): Double =
                if (entry != null && latestEntryMs > 0 &&
                    latestEntryMs - entry.addedAtMs <=
                    2L * 24 * 60 * 60 * 1000
                ) {
                    2.0
                } else {
                    1.0
                }
            fun addMoods(text: String, weight: Double) {
                moodsIn(text).forEach { mood ->
                    moods[mood] = (moods[mood] ?: 0.0) + weight
                }
            }
            inCategory.forEach { song ->
                val record = recordByKey[song.videoId to category]
                    ?: legacyRecordById[song.videoId]
                val entry = entryByKey[song.videoId to category]
                var weight = songWeight(song) +
                    AiRecordPolicy.signalWeight(record)
                // Playlist membership is the user's own curation:
                // the strongest mood evidence there is.
                val playlists = playlistNamesBySongId[song.id]
                    .orEmpty()
                weight += playlists.size * 6.0
                // Recently played = current mood.
                val lastPlayed = song.lastPlayedAt ?: 0L
                if (lastPlayed > 0) {
                    val ageDays = (nowMs - lastPlayed) /
                        (24L * 60 * 60 * 1000)
                    weight += when {
                        ageDays <= 7 -> 3.0
                        ageDays <= 30 -> 1.0
                        else -> 0.0
                    }
                }
                // Liked / kept / fully played AI song: learn
                // fast toward exactly that artist and mood.
                val aiLoved = entry != null &&
                    (song.isFavourite || record?.kept == true ||
                        (record?.fullPlays ?: 0) > 0)
                if (aiLoved) weight += 10.0 * freshBoost(entry)
                weight = weight.coerceAtLeast(0.1)
                if (song.uploader.isNotBlank()) {
                    artists[song.uploader.trim()] =
                        (artists[song.uploader.trim()] ?: 0.0) + weight
                }
                song.genre?.takeIf { it.isNotBlank() }?.let { genre ->
                    genres[genre.trim()] =
                        (genres[genre.trim()] ?: 0.0) + weight
                }
                addMoods(
                    listOf(
                        song.title, song.genre.orEmpty(),
                        song.album.orEmpty(),
                    ).joinToString(" "),
                    weight,
                )
                playlists.forEach { name -> addMoods(name, 8.0) }
                // Measured tempo/energy is mood evidence too,
                // never invented when unmeasured.
                val energy = song.djEnergy
                val bpm = song.djBpm
                if ((energy != null && energy >= 0.65f) ||
                    (bpm != null && bpm >= 120f)
                ) {
                    moods["party"] = (moods["party"] ?: 0.0) + weight
                }
                if ((energy != null && energy <= 0.35f) ||
                    (bpm != null && bpm <= 85f)
                ) {
                    moods["chill"] = (moods["chill"] ?: 0.0) + weight
                }
                if (song.isFavourite || song.playCount > 0 ||
                    playlists.isNotEmpty() || aiLoved
                ) {
                    titleWordsIn(song.title).forEach { word ->
                        titleWords[word] =
                            (titleWords[word] ?: 0.0) + weight
                    }
                }
                // Repeated skips with no full play: that mood
                // is not wanted, learn it quickly.
                if (record != null && record.skips >= 2 &&
                    record.fullPlays == 0 && !song.isFavourite
                ) {
                    moodsIn(song.title).forEach { mood ->
                        moods[mood] = (moods[mood] ?: 0.0) -
                            8.0 * freshBoost(entry)
                        dislikedMoods += mood
                    }
                }
            }
            // Removed/deleted AI songs teach dislike, fast:
            // that artist and that mood do not come back.
            val libraryKeys = songs.map {
                it.videoId to it.category
            }.toSet()
            entries.filter { it.category == category }.forEach { entry ->
                val deleted = entry.status ==
                    AiSongStatus.DOWNLOADED &&
                    (entry.videoId to category.name) !in libraryKeys
                if (entry.status != AiSongStatus.REMOVED &&
                    !deleted
                ) {
                    return@forEach
                }
                // 14-day cleanup is not dislike (v3.69): no
                // taste penalty for a song nobody played.
                if (entry.removedReason ==
                    AiSongEntry.REASON_CLEANUP && !deleted
                ) {
                    return@forEach
                }
                val penalty = (if (deleted) 10.0 else 8.0) *
                    freshBoost(entry)
                if (entry.artist.isNotBlank()) {
                    artists[entry.artist.trim()] =
                        (artists[entry.artist.trim()] ?: 0.0) - penalty
                    dislikedArtists += entry.artist.trim().lowercase()
                }
                moodsIn(entry.title).forEach { mood ->
                    moods[mood] = (moods[mood] ?: 0.0) - penalty
                    dislikedMoods += mood
                }
            }
            fun sorted(map: Map<String, Double>) =
                map.entries.filter { it.value > 0 }
                    .sortedByDescending { it.value }
                    .map { it.key to it.value }
            AiCategoryProfile(
                category = category,
                weight = inCategory.sumOf { songWeight(it) },
                artists = sorted(artists),
                genres = sorted(genres),
                moods = sorted(moods),
                titleWords = sorted(titleWords),
                dislikedArtists = dislikedArtists,
                dislikedMoods = dislikedMoods,
            )
        }

    /**
     * Split today's five across categories by listening
     * weight (largest remainder). An empty library starts
     * with Songs only — never invents a Naat/Qawwali taste.
     */
    fun allocation(
        profiles: List<AiCategoryProfile>,
        total: Int = DAILY_LIMIT,
    ): Map<ContentCategory, Int> {
        val active = profiles.filter { it.weight > 0 }
        if (active.isEmpty()) {
            return mapOf(ContentCategory.SONGS to total)
        }
        val sum = active.sumOf { it.weight }
        val exact = active.map {
            it.category to total * it.weight / sum
        }
        val result = exact.associate {
            it.first to it.second.toInt()
        }.toMutableMap()
        var left = total - result.values.sum()
        exact.sortedByDescending { it.second - it.second.toInt() }
            .forEach { (category, _) ->
                if (left > 0) {
                    result[category] = (result[category] ?: 0) + 1
                    left--
                }
            }
        return result.filterValues { it > 0 }
    }

    fun localQuery(profile: AiCategoryProfile): String {
        val artist = profile.artists.firstOrNull()?.first
        val mood = profile.moods.firstOrNull()?.first
        val genre = profile.genres.firstOrNull()?.first
            ?.takeIf { it.lowercase() != mood }
        val kind = when (profile.category) {
            ContentCategory.SONGS -> "song"
            ContentCategory.NAAT -> "naat"
            ContentCategory.QAWWALI -> "qawwali"
        }
        // Mood first, "latest" never: latest-only searching is
        // what brought mood-mismatched songs (v3.66).
        return listOfNotNull(artist, mood, genre, kind)
            .joinToString(" ")
            .ifBlank { "$kind Urdu" }
    }

    /**
     * A Gemini query is only used when it still carries the
     * learned mood or a liked artist; otherwise the local
     * mood query wins. Mood match is mandatory, not a guess.
     */
    fun ensureMoodQuery(
        query: String?,
        profile: AiCategoryProfile,
    ): String {
        val local = localQuery(profile)
        val candidate = query?.trim()
            ?.replace(Regex("\\s+"), " ").orEmpty()
        if (candidate.isBlank()) return local
        // Query validation (v3.70 Boundary): bounded,
        // no links, and the query itself must belong to
        // this category — a Gemini "naat sharif" query can
        // never drive a Songs Try More (or the reverse).
        // Anything doubtful falls back to the local query.
        if (candidate.length !in 3..120 ||
            candidate.split(" ").size > 12 ||
            candidate.contains("http", ignoreCase = true) ||
            candidate.contains("www.", ignoreCase = true) ||
            ContentCategoryClassifier.classify(candidate) !=
            profile.category
        ) {
            return local
        }
        val lower = candidate.lowercase()
        val mood = profile.moods.firstOrNull()?.first
        val artist = profile.artists.firstOrNull()?.first
        val carriesMood = mood == null || lower.contains(mood)
        val carriesArtist = artist != null &&
            lower.contains(artist.lowercase())
        return if (carriesMood || carriesArtist) {
            candidate
        } else {
            local
        }
    }

    fun rankCandidates(
        candidates: List<SearchResult>,
        profile: AiCategoryProfile,
        excludedIds: Set<String>,
        tombstones: List<AiTombstone> = emptyList(),
        mutedSources: Set<String> = emptySet(),
    ): List<SearchResult> {
        val artistWeights = profile.artists.toMap()
        val moodWeights = profile.moods.toMap()
        val genreWeights = profile.genres.toMap()
        val wordWeights = profile.titleWords.toMap()
        // Strong taste evidence = the mood gate is on. A weak
        // or empty profile may still learn from a first batch.
        val strongTaste = (profile.artists.firstOrNull()?.second
            ?: 0.0) >= 8.0 ||
            (profile.moods.firstOrNull()?.second ?: 0.0) >= 8.0
        fun artistMatch(result: SearchResult): Double =
            artistWeights.entries.firstOrNull {
                it.key.equals(result.artist.trim(), ignoreCase = true) ||
                    result.title.contains(it.key, ignoreCase = true)
            }?.value ?: 0.0
        fun moodMatch(result: SearchResult): Double =
            moodsIn("${result.title} ${result.artist}")
                .sumOf { moodWeights[it] ?: 0.0 }
        fun wordMatch(result: SearchResult): Double =
            titleWordsIn(result.title)
                .sumOf { wordWeights[it] ?: 0.0 }
        fun score(result: SearchResult): Double {
            var value = artistMatch(result) +
                moodMatch(result) * 2.0 +
                wordMatch(result)
            genreWeights.entries.firstOrNull {
                result.title.contains(it.key, ignoreCase = true)
            }?.let { value += it.value }
            val minutes = result.durationSec / 60.0
            value += when {
                result.durationSec <= 0L -> 0.0
                minutes < 1.5 -> -10.0
                minutes in 2.0..12.0 -> 4.0
                minutes > 20 -> -4.0
                else -> 1.0
            }
            result.viewCount?.takeIf { it > 0 }?.let {
                value += ln(it.toDouble()) / 8.0
            }
            return value
        }
        return candidates
            .filter { result ->
                if (result.videoId.isBlank() ||
                    result.videoId in excludedIds ||
                    // Category truth: a candidate the classifier
                    // puts in another category never enters this
                    // category's five.
                    ContentCategoryClassifier.classify(
                        result.title, result.artist,
                    ) != profile.category
                ) {
                    return@filter false
                }
                // Hard tombstone (v3.68): a deleted song
                // never returns, even as a re-upload with a
                // new videoId. Muted sources never download.
                if (AiGeminiIdeasPolicy.gateBlock(
                        result.title, result.artist,
                        result.durationSec, profile.category,
                        tombstones, mutedSources,
                    ) != null
                ) {
                    return@filter false
                }
                // Deleted/removed style never returns.
                if (result.artist.trim().lowercase() in
                    profile.dislikedArtists
                ) {
                    return@filter false
                }
                val candidateMoods = moodsIn(
                    "${result.title} ${result.artist}",
                )
                if (candidateMoods.any {
                        it in profile.dislikedMoods &&
                            (moodWeights[it] ?: 0.0) <= 0.0
                    }
                ) {
                    return@filter false
                }
                // Mood gate: with strong taste evidence, a
                // candidate matching no liked artist, mood,
                // genre or liked-title word is a guess — skip
                // it, do not download it.
                if (strongTaste &&
                    artistMatch(result) <= 0.0 &&
                    moodMatch(result) <= 0.0 &&
                    wordMatch(result) <= 0.0
                ) {
                    return@filter false
                }
                true
            }
            .distinctBy { it.videoId }
            .sortedByDescending { score(it) }
    }

    /**
     * Aggregate style only for Gemini: artist/mood/genre
     * names with counts. The actual library list, titles and
     * ids never leave the phone.
     */
    fun summaryForGemini(
        profiles: List<AiCategoryProfile>,
        totals: AiRecordTotals? = null,
    ): String {
        val base = profiles.filter { it.weight > 0 }
            .joinToString("; ") { profile ->
            "${profile.category.name}: artists " +
                profile.artists.take(4).joinToString(", ") { it.first } +
                ", moods " +
                profile.moods.take(3).joinToString(", ") { it.first }
                    .ifBlank { "unknown" } +
                ", genres " +
                profile.genres.take(3).joinToString(", ") { it.first }
                    .ifBlank { "unknown" }
            }.ifBlank { "no listening history yet" }
        return if (totals == null) {
            base
        } else {
            base + "; " + AiRecordPolicy.summaryForGemini(totals)
        }
    }

    fun geminiPrompt(
        profiles: List<AiCategoryProfile>,
        totals: AiRecordTotals? = null,
    ): String =
        """
        You write YouTube search queries for daily song discovery.
        Listener style by category (aggregate only): ${summaryForGemini(profiles, totals)}
        The mood is mandatory: every query must keep the same mood and language as the style above, and must contain the mood word. Never change the mood, never use "latest" alone.
        Reply with JSON only, no markdown, one query per category listed:
        {"SONGS":"<query>","NAAT":"<query>","QAWWALI":"<query>"}
        Each query max 8 words, in the style of that category only.
        Do not invent links or video titles.
        """.trimIndent()

    fun parseGeminiQueries(text: String): Map<ContentCategory, String> {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return emptyMap()
        val obj = runCatching {
            JSONObject(text.substring(start, end + 1))
        }.getOrNull() ?: return emptyMap()
        return ContentCategory.entries.mapNotNull { category ->
            val query = obj.optString(category.name).trim()
                .replace(Regex("""https?://\S+"""), "")
                .replace(Regex("""\s+"""), " ")
                .take(120).trim()
            if (query.length >= 3) category to query else null
        }.toMap()
    }

    /**
     * New AI songs still allowed today (v3.69 truthful
     * count): only daily-origin entries still queued or
     * downloaded eat the five. Manual Review/Index picks,
     * Try-More extras, failed and removed entries do not.
     */
    fun remainingToday(entries: List<AiSongEntry>, day: String): Int {
        // Distinct (videoId, category): a duplicated entry
        // never eats two of today's five.
        val today = entries.filter {
            it.day == day &&
                it.origin == AiSongEntry.ORIGIN_DAILY &&
                (it.status == AiSongStatus.QUEUED ||
                    it.status == AiSongStatus.DOWNLOADED)
        }.distinctBy { it.videoId to it.category }.size
        return (DAILY_LIMIT - today).coerceAtLeast(0)
    }

    /**
     * Queued picks a run may retry (v3.70 Boundary):
     * bounded attempts, a real PAST day only (never today,
     * never a "today+more" extra on the same day, never a
     * future-dated row), and a forced Try More run retries
     * only its own category's own Try-More extras — it
     * never re-downloads another section's or the daily
     * batch's queued picks as a side effect. The daily
     * run keeps retrying every origin, as before.
     */
    fun retryable(
        entries: List<AiSongEntry>,
        today: String,
        forcedCategory: ContentCategory?,
    ): List<AiSongEntry> = entries.filter { entry ->
        entry.status == AiSongStatus.QUEUED &&
            entry.attempts < MAX_ATTEMPTS &&
            entry.day.length == 10 && entry.day < today &&
            (forcedCategory == null ||
                (entry.category == forcedCategory &&
                    entry.origin == AiSongEntry.ORIGIN_MORE))
    }

    /**
     * Bounded fill (v3.70 Boundary): a batch that wants
     * [count] songs may try at most this many ranked
     * candidates, so failed starts backfill from the
     * ranked list instead of silently delivering fewer —
     * but never an unbounded download loop.
     */
    fun maxFillAttempts(count: Int): Int =
        (count.coerceAtLeast(0) * 2).coerceAtMost(count + 5)

    /** Daily count shown in Settings: same truth as above. */
    fun dailyCountToday(entries: List<AiSongEntry>, day: String): Int =
        DAILY_LIMIT - remainingToday(entries, day)
}

/** AI entries + last-run status, phone-only (noBackupFilesDir). */
class AiSongsStore(private val context: Context) {

    private val dir = File(context.noBackupFilesDir, "ai")
    private val file: File get() = File(dir, "ai-songs.json")

    data class State(
        val entries: List<AiSongEntry> = emptyList(),
        val lastRunDay: String = "",
        val lastStatus: String = "",
    )

    fun load(): State {
        val text = AiVault.read(file, ::isValidSchema)
            ?: return State()
        return runCatching {
            val root = JSONObject(text)
            val array = root.optJSONArray("entries") ?: JSONArray()
            State(
                entries = buildList {
                    for (i in 0 until array.length()) {
                        array.optJSONObject(i)
                            ?.let { AiSongEntry.fromJson(it) }
                            ?.let { add(it) }
                    }
                },
                lastRunDay = root.optString("lastRunDay"),
                lastStatus = root.optString("lastStatus"),
            )
        }.getOrDefault(State())
    }

    fun save(state: State): AiVault.WriteResult {
        val root = JSONObject()
                .put(
                    "entries",
                    JSONArray().apply {
                        state.entries.takeLast(MAX_ENTRIES).forEach {
                            put(it.toJson())
                        }
                    },
                )
                .put("lastRunDay", state.lastRunDay)
                .put("lastStatus", state.lastStatus)
        return AiVault.writeResult(
            file, root.toString(), ::isValidSchema,
        )
    }

    /**
     * Insert or replace one entry by videoId (v3.69): a
     * manual Review/Index pick for a song already in the
     * record (even REMOVED) becomes one fresh queued entry
     * with its manual origin, so the hisaab never double
     * counts and the daily five is never eaten.
     */
    fun upsert(entry: AiSongEntry) {
        AiVault.locked {
            val state = load()
            save(
                state.copy(
                    // (videoId, category) key (v3.70): a
                    // manual pick in Naat never replaces the
                    // same videoId's Songs entry.
                    entries = state.entries.filter {
                        !(it.videoId == entry.videoId &&
                            it.category == entry.category)
                    } + entry,
                ),
            )
        }
    }

    /** Mark one entry's status (outcome-aware picks). */
    fun setStatus(
        videoId: String,
        status: AiSongStatus,
        category: ContentCategory? = null,
    ) {
        AiVault.locked {
            val state = load()
            save(
                state.copy(
                    entries = state.entries.map {
                        if (it.videoId == videoId &&
                            (category == null ||
                                it.category == category)
                        ) {
                            it.copy(status = status)
                        } else {
                            it
                        }
                    },
                ),
            )
        }
    }

    /**
     * Remove from the AI section only; the file is untouched.
     * The song also gets a hard tombstone (v3.68) so it can
     * never auto-download again, even as a re-upload.
     */
    fun remove(
        videoId: String,
        category: ContentCategory? = null,
    ) {
        AiVault.locked {
            val state = load()
            state.entries.firstOrNull {
                it.videoId == videoId &&
                    (category == null || it.category == category)
            }
                ?.let { entry ->
                    AiGeminiIdeasStore(context).addTombstone(
                        AiGeminiIdeasPolicy.tombstoneFor(
                            entry.title, entry.artist,
                            entry.durationSec, entry.category,
                        ),
                    )
                }
            save(
                state.copy(
                    entries = state.entries.map {
                        if (it.videoId == videoId &&
                            (category == null ||
                                it.category == category)
                        ) {
                            it.copy(
                                status = AiSongStatus.REMOVED,
                                removedReason =
                                AiSongEntry.REASON_USER,
                            )
                        } else {
                            it
                        }
                    },
                ),
            )
        }
    }

    /**
     * 14-day cleanup removal (v3.69): its own reason — no
     * tombstone, no source-delete, no taste penalty. The
     * library file is untouched, exactly as before.
     */
    fun removeCleanup(
        videoId: String,
        category: ContentCategory? = null,
    ) {
        AiVault.locked {
            val state = load()
            save(
                state.copy(
                    entries = state.entries.map {
                        if (it.videoId == videoId &&
                            (category == null ||
                                it.category == category)
                        ) {
                            it.copy(
                                status = AiSongStatus.REMOVED,
                                removedReason =
                                AiSongEntry.REASON_CLEANUP,
                            )
                        } else {
                            it
                        }
                    },
                ),
            )
        }
    }

    fun resetLearning() {
        AiGeminiIdeasStore(context).reset()
        AiVault.delete(file)
    }

    companion object {
        /** Schema check (v3.70): entries array, string meta. */
        internal fun isValidSchema(text: String): Boolean {
            val root = runCatching { JSONObject(text) }
                .getOrNull() ?: return false
            if (root.optJSONArray("entries") == null) {
                return false
            }
            return listOf("lastRunDay", "lastStatus").all {
                !root.has(it) || root.isNull(it) ||
                    root.opt(it) is String
            }
        }

        private const val MAX_ENTRIES = 500
    }
}

object AiDailySongsManager {

    private val mutex = Mutex()

    /**
     * One bounded run: retry yesterday's queued picks (max
     * attempts), then fill today up to five. Safe to call on
     * app open and from WorkManager; the mutex + daily count
     * make double runs harmless.
     */
    suspend fun runIfDue(app: MusicApp): String =
        runBatch(app, extra = 0, forcedCategory = null)

    /**
     * "Do you like these songs? Try download more" (v3.66):
     * five more in the open category, same mood rules, on
     * top of the daily five. Same gates (on/off, Wi-Fi,
     * storage, engine); learning from likes/deletes so far
     * is applied before searching, so the next batch adapts.
     */
    suspend fun runMore(
        app: MusicApp,
        category: ContentCategory,
    ): String = runBatch(app, extra = DAILY_LIMIT, forcedCategory = category)

    private suspend fun runBatch(
        app: MusicApp,
        extra: Int,
        forcedCategory: ContentCategory?,
    ): String {
        return mutex.withLock {
            val settings = app.settings
            val store = AiSongsStore(app)
            var state = store.load()
            val today = PodcastAiPolicy.today()
            // Side-effect boundary (v3.70): only a daily
            // run that actually ran marks lastRunDay. A
            // forced Try More, or a gate failure (off /
            // Wi-Fi / storage / engine), never makes the
            // daily batch look done for today.
            fun finish(status: String, markDay: Boolean = false) {
                state = state.copy(
                    lastRunDay = if (markDay &&
                        forcedCategory == null
                    ) {
                        today
                    } else {
                        state.lastRunDay
                    },
                    lastStatus = status,
                )
                store.save(state)
            }
            if (!settings.aiDailySongsEnabled) {
                finish("off")
                return@withLock "off"
            }
            if (settings.aiDailyWifiOnly && app.downloadEngine.isMetered()) {
                finish("waiting_wifi")
                return@withLock "waiting_wifi"
            }
            val free = runCatching {
                StatFs(app.filesDir.absolutePath).availableBytes
            }.getOrDefault(0L)
            if (free < AiSongsPolicy.MIN_FREE_BYTES) {
                finish("low_storage")
                return@withLock "low_storage"
            }
            if (!app.downloadEngine.engineReady.value) {
                finish("engine_not_ready")
                return@withLock "engine_not_ready"
            }
            val songs = app.repository.getAllSongsOnce()
            val libraryIds = songs.map { it.videoId }.toSet()
            val libraryKeys = songs.map {
                it.videoId to it.category
            }.toSet()
            // Mark landed downloads (videoId+category, so a
            // same-videoId song in another section never
            // marks this entry landed); exhausted queued
            // picks from a past day fail honestly.
            state = state.copy(
                entries = state.entries.map { entry ->
                    when {
                        entry.status == AiSongStatus.QUEUED &&
                            (entry.videoId to
                                entry.category.name) in libraryKeys ->
                            entry.copy(status = AiSongStatus.DOWNLOADED)
                        entry.status == AiSongStatus.QUEUED &&
                            entry.day.length == 10 &&
                            entry.day < today &&
                            entry.attempts >= AiSongsPolicy.MAX_ATTEMPTS ->
                            entry.copy(status = AiSongStatus.FAILED)
                        else -> entry
                    }
                },
            )
            // Source Audit before retry (v3.70): the retry
            // gate must see today's mutes/tombstones. A
            // forced Try More only mutes sources in its
            // own category — no cross-section side effect.
            val records = AiRecordStore(app).load()
            val ideasStore = AiGeminiIdeasStore(app)
            var ideas = ideasStore.load()
            val newlyMuted = AiGeminiIdeasPolicy.newlyMuted(
                AiRecordPolicy.rows(state.entries, songs, records),
                ideas.muted,
            ).filter {
                forcedCategory == null ||
                    it.category == forcedCategory
            }
            if (newlyMuted.isNotEmpty()) {
                ideasStore.addMuted(newlyMuted)
                ideas = ideasStore.load()
            }
            val mutedKeys =
                AiGeminiIdeasPolicy.activeMutedKeys(ideas.muted)
            // Bounded, gated retry (v3.70): past-day only,
            // Try More only its own extras, and every retry
            // passes the common gate — a tombstoned or
            // muted queued pick fails instead of returning.
            AiSongsPolicy.retryable(
                state.entries, today, forcedCategory,
            ).forEach { entry ->
                val block = AiGeminiIdeasPolicy.gateBlock(
                    entry.title, entry.artist,
                    entry.durationSec, entry.category,
                    ideas.tombstones, mutedKeys,
                    userChoseCategory =
                    entry.origin == AiSongEntry.ORIGIN_REVIEW ||
                        entry.origin == AiSongEntry.ORIGIN_INDEX,
                )
                val outcome = if (block == null) {
                    app.downloadEngine.download(
                        "https://www.youtube.com/watch?v=${entry.videoId}",
                        category = entry.category,
                    )
                } else {
                    null
                }
                state = state.copy(
                    entries = state.entries.map {
                        if (it.videoId == entry.videoId &&
                            it.category == entry.category
                        ) {
                            it.copy(
                                attempts = it.attempts + 1,
                                status = when {
                                    block != null ->
                                        AiSongStatus.FAILED
                                    outcome ==
                                        ShareDownloadOutcome
                                            .NOT_STARTED &&
                                        it.attempts + 1 >=
                                        AiSongsPolicy
                                            .MAX_ATTEMPTS ->
                                        AiSongStatus.FAILED
                                    else -> AiSongStatus.QUEUED
                                },
                            )
                        } else {
                            it
                        }
                    },
                )
            }
            val remaining = if (extra > 0) {
                extra
            } else {
                AiSongsPolicy.remainingToday(state.entries, today)
            }
            if (remaining == 0) {
                finish("done_today", markDay = true)
                return@withLock "done_today"
            }
            // Playlist mood (v3.66): the user's own playlists
            // are the strongest style evidence. Names and
            // membership stay on the phone; only aggregate
            // mood/artist counts ever reach Gemini.
            val playlistNamesBySongId =
                mutableMapOf<Long, MutableList<String>>()
            runCatching {
                app.libraryRepository.getLibrariesOnce()
                    .take(50)
                    .forEach { library ->
                        app.libraryRepository
                            .getLibrarySongsOnce(library.id)
                            .forEach { song ->
                                playlistNamesBySongId
                                    .getOrPut(song.id) {
                                        mutableListOf()
                                    } += library.name
                            }
                    }
            }
            val profiles = AiSongsPolicy.profiles(
                songs, state.entries, records,
                playlistNamesBySongId,
            )
            // Gemini scope (v3.70): a forced Try More sends
            // only its own category's aggregate profile and
            // totals — other sections' taste never rides
            // along. Key and titles never leave the phone.
            val geminiProfiles = if (forcedCategory != null) {
                profiles.filter { it.category == forcedCategory }
            } else {
                profiles
            }
            val totals = AiRecordPolicy.totals(
                AiRecordPolicy.rows(
                    if (forcedCategory != null) {
                        state.entries.filter {
                            it.category == forcedCategory
                        }
                    } else {
                        state.entries
                    },
                    songs, records,
                ),
            )
            val allocation = if (forcedCategory != null) {
                mapOf(forcedCategory to remaining)
            } else {
                AiSongsPolicy.allocation(profiles, remaining)
            }
            // Gemini writes queries only; local style is the fallback.
            val geminiQueries = GeminiKeyStore(app).read()?.let { key ->
                GeminiPodcastClient.songQueries(
                    key, geminiProfiles, totals,
                )
            }.orEmpty()
            val excluded = (libraryIds +
                state.entries.map { it.videoId }.toSet())
                .toMutableSet()
            var added = 0
            for ((category, count) in allocation) {
                val profile = profiles.first { it.category == category }
                val query = AiSongsPolicy.ensureMoodQuery(
                    geminiQueries[category], profile,
                )
                var candidates = app.searchEngine
                    .search(query, maxResults = 30)
                    .getOrDefault(emptyList())
                var ranked = AiSongsPolicy.rankCandidates(
                    candidates, profile, excluded,
                    ideas.tombstones, mutedKeys,
                )
                // Mood gate left too few: search the local
                // mood query too, same gate, before giving up.
                val localQuery = AiSongsPolicy.localQuery(profile)
                if (ranked.size < count && localQuery != query) {
                    candidates = candidates + app.searchEngine
                        .search(localQuery, maxResults = 30)
                        .getOrDefault(emptyList())
                    ranked = AiSongsPolicy.rankCandidates(
                        candidates, profile, excluded,
                        ideas.tombstones, mutedKeys,
                    )
                }
                // Anti-Mix Firewall (v3.68): doubtful
                // category candidates are held for Review,
                // never auto-downloaded into a category.
                ideasStore.addReview(
                    AiGeminiIdeasPolicy.reviewCandidates(
                        candidates, profile, excluded,
                        ideas.tombstones, mutedKeys,
                        ideas.dismissedReviewIds.toSet(),
                    ).map { it.copy(sourceQuery = query) },
                )
                // Bounded fill (v3.70): backfill past a
                // failed start from the ranked list, at
                // most maxFillAttempts tries for [count].
                var filled = 0
                var fillAttempts = 0
                for (result in ranked) {
                    if (filled >= count ||
                        fillAttempts >=
                        AiSongsPolicy.maxFillAttempts(count)
                    ) {
                        break
                    }
                    fillAttempts++
                    excluded += result.videoId
                    val entry = AiSongEntry(
                        videoId = result.videoId,
                        title = result.title,
                        artist = result.artist,
                        category = category,
                        // Extra "more" batch does not eat the
                        // daily five's count.
                        day = if (extra > 0) {
                            "$today+more"
                        } else {
                            today
                        },
                        attempts = 1,
                        sourceQuery = query,
                        durationSec = result.durationSec,
                        origin = if (extra > 0) {
                            AiSongEntry.ORIGIN_MORE
                        } else {
                            AiSongEntry.ORIGIN_DAILY
                        },
                        reason = AiGeminiIdeasPolicy.reasonFor(
                            result, profile,
                        ),
                    )
                    state = state.copy(entries = state.entries + entry)
                    store.save(state)
                    val outcome = app.downloadEngine.download(
                        result.watchUrl,
                        category = category,
                    )
                    if (outcome == ShareDownloadOutcome.NOT_STARTED) {
                        state = state.copy(
                            entries = state.entries.map {
                                if (it.videoId == entry.videoId &&
                                    it.category == entry.category
                                ) {
                                    it.copy(
                                        status = AiSongStatus.FAILED,
                                    )
                                } else {
                                    it
                                }
                            },
                        )
                    } else {
                        added++
                        filled++
                    }
                }
            }
            val status = when {
                added > 0 && forcedCategory != null ->
                    "added_${added}_${forcedCategory.name}"
                added > 0 -> "added_$added"
                else -> "no_candidates"
            }
            finish(status, markDay = true)
            status
        }
    }

    private const val DAILY_LIMIT = AiSongsPolicy.DAILY_LIMIT
}

class AiDailySongsWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? MusicApp
            ?: return Result.success()
        if (!app.downloadEngine.engineReady.value) return Result.retry()
        runCatching { AiDailySongsManager.runIfDue(app) }
        return Result.success()
    }
}

object AiDailySongsWork {

    private const val UNIQUE_WORK = "ai-daily-songs"

    fun sync(context: Context) {
        val app = context.applicationContext as? MusicApp ?: return
        val workManager = WorkManager.getInstance(context)
        if (!app.settings.aiDailySongsEnabled) {
            workManager.cancelUniqueWork(UNIQUE_WORK)
            return
        }
        val request = PeriodicWorkRequestBuilder<AiDailySongsWorker>(
            24, TimeUnit.HOURS,
        )
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(
                        if (app.settings.aiDailyWifiOnly) {
                            NetworkType.UNMETERED
                        } else {
                            NetworkType.CONNECTED
                        },
                    )
                    .setRequiresBatteryNotLow(true)
                    .build(),
            )
            .build()
        workManager.enqueueUniquePeriodicWork(
            UNIQUE_WORK,
            ExistingPeriodicWorkPolicy.UPDATE,
            request,
        )
    }
}
