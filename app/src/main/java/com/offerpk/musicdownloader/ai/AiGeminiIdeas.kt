package com.offerpk.musicdownloader.ai

import android.content.Context
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.ContentCategoryClassifier
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.search.SearchResult
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * Gemini-ideas batch (v3.68): Anti-Mix Review, Hard
 * Tombstone, Kyun Chuna reason, play-percent signals,
 * 5-Song Mini Radio Arc and Source Audit.
 *
 * Everything here is phone-only (noBackupFilesDir): taste,
 * tombstones, review rows and source mutes never leave the
 * phone, never enter backup, and never reach GitHub or
 * Gemini. Gemini still only sees aggregate counts.
 */

/** A deleted/removed AI song that must never return. */
data class AiTombstone(
    val titleKey: String,
    val artistKey: String,
    val durationSec: Long = 0L,
    val atMs: Long = System.currentTimeMillis(),
) {
    fun toJson(): JSONObject = JSONObject()
        .put("titleKey", titleKey)
        .put("artistKey", artistKey)
        .put("durationSec", durationSec)
        .put("atMs", atMs)

    companion object {
        fun fromJson(obj: JSONObject): AiTombstone? {
            val title = obj.optString("titleKey").trim()
            if (title.isBlank()) return null
            return AiTombstone(
                titleKey = title,
                artistKey = obj.optString("artistKey").trim(),
                durationSec = obj.optLong("durationSec")
                    .coerceAtLeast(0L),
                atMs = obj.optLong("atMs"),
            )
        }
    }
}

/** A candidate held back because its category is in doubt. */
data class AiReviewItem(
    val videoId: String,
    val title: String,
    val artist: String,
    val durationSec: Long = 0L,
    /** Category the search was for. */
    val wantedCategory: ContentCategory,
    /** Category the classifier saw instead. */
    val detectedCategory: ContentCategory,
    val sourceQuery: String = "",
    val atMs: Long = System.currentTimeMillis(),
) {
    fun toJson(): JSONObject = JSONObject()
        .put("videoId", videoId)
        .put("title", title)
        .put("artist", artist)
        .put("durationSec", durationSec)
        .put("wantedCategory", wantedCategory.name)
        .put("detectedCategory", detectedCategory.name)
        .put("sourceQuery", sourceQuery)
        .put("atMs", atMs)

    companion object {
        fun fromJson(obj: JSONObject): AiReviewItem? {
            val id = obj.optString("videoId").trim()
            if (id.isBlank()) return null
            return AiReviewItem(
                videoId = id,
                title = obj.optString("title"),
                artist = obj.optString("artist"),
                durationSec = obj.optLong("durationSec")
                    .coerceAtLeast(0L),
                wantedCategory = ContentCategory.fromName(
                    obj.optString("wantedCategory"),
                ),
                detectedCategory = ContentCategory.fromName(
                    obj.optString("detectedCategory"),
                ),
                sourceQuery = obj.optString("sourceQuery"),
                atMs = obj.optLong("atMs"),
            )
        }
    }
}

data class AiMutedSource(
    val sourceKey: String,
    val deletes: Int,
    val atMs: Long = System.currentTimeMillis(),
) {
    fun toJson(): JSONObject = JSONObject()
        .put("sourceKey", sourceKey)
        .put("deletes", deletes)
        .put("atMs", atMs)

    companion object {
        fun fromJson(obj: JSONObject): AiMutedSource? {
            val key = obj.optString("sourceKey").trim()
            if (key.isBlank()) return null
            return AiMutedSource(
                sourceKey = key,
                deletes = obj.optInt("deletes").coerceAtLeast(0),
                atMs = obj.optLong("atMs"),
            )
        }
    }
}

object AiGeminiIdeasPolicy {

    const val EARLY_SKIP_PERCENT = 20
    const val LIKED_PERCENT = 80
    const val SOURCE_MUTE_DELETES = 3
    const val STALE_DAYS = 14L
    const val MAX_REVIEW = 12

    private val NOISE_WORDS = setOf(
        "official", "video", "audio", "lyrics", "lyric",
        "full", "song", "songs", "hd", "4k", "mp3",
        "youtube", "feat", "featuring", "ft", "remix",
        "version", "new", "latest",
    )

    /**
     * Fingerprint key: lower-cased, punctuation and upload
     * noise ("official video", "lyrics"...) removed, so a
     * re-upload of the same song under a new videoId still
     * matches the tombstone.
     */
    fun normalizeKey(text: String): String =
        text.lowercase()
            .replace(Regex("[^a-z0-9\\u0600-\\u06FF ]"), " ")
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() && it !in NOISE_WORDS }
            .joinToString(" ")

    fun tombstoneFor(
        title: String,
        artist: String,
        durationSec: Long,
    ): AiTombstone = AiTombstone(
        titleKey = normalizeKey(title),
        artistKey = normalizeKey(artist),
        durationSec = durationSec.coerceAtLeast(0L),
    )

    /**
     * Same song again? Title key must match, artist key must
     * match or be unknown on one side, and durations must be
     * within 3 seconds when both are known.
     */
    fun isTombstoned(
        title: String,
        artist: String,
        durationSec: Long,
        tombstones: List<AiTombstone>,
    ): Boolean {
        val titleKey = normalizeKey(title)
        if (titleKey.isBlank()) return false
        val artistKey = normalizeKey(artist)
        return tombstones.any { stone ->
            stone.titleKey == titleKey &&
                (stone.artistKey.isBlank() ||
                    artistKey.isBlank() ||
                    stone.artistKey == artistKey ||
                    stone.artistKey in artistKey ||
                    artistKey in stone.artistKey) &&
                (stone.durationSec <= 0L || durationSec <= 0L ||
                    kotlin.math.abs(
                        stone.durationSec - durationSec,
                    ) <= 3L)
        }
    }

    /**
     * Anti-Mix Firewall: a candidate the classifier puts in
     * another category than the one searched for is never
     * auto-downloaded. When it still matches the taste
     * (liked artist or mood) it goes to Review instead of
     * being silently dropped, so the user decides.
     */
    fun reviewCandidates(
        candidates: List<SearchResult>,
        profile: AiCategoryProfile,
        excludedIds: Set<String>,
        tombstones: List<AiTombstone>,
        mutedSources: Set<String>,
    ): List<AiReviewItem> {
        val likedArtists = profile.artists.map {
            it.first.lowercase()
        }
        return candidates
            .filter { result ->
                result.videoId.isNotBlank() &&
                    result.videoId !in excludedIds &&
                    ContentCategoryClassifier.classify(
                        result.title, result.artist,
                    ) != profile.category &&
                    !isTombstoned(
                        result.title, result.artist,
                        result.durationSec, tombstones,
                    ) &&
                    sourceKey(result.artist) !in mutedSources &&
                    (likedArtists.any { artist ->
                        artist.isNotBlank() &&
                            (result.artist.contains(
                                artist, ignoreCase = true,
                            ) || result.title.contains(
                                artist, ignoreCase = true,
                            ))
                    } || AiSongsPolicy.moodsIn(
                        "${result.title} ${result.artist}",
                    ).any { mood ->
                        profile.moods.any { it.first == mood }
                    })
            }
            .distinctBy { it.videoId }
            .take(3)
            .map { result ->
                AiReviewItem(
                    videoId = result.videoId,
                    title = result.title,
                    artist = result.artist,
                    durationSec = result.durationSec,
                    wantedCategory = profile.category,
                    detectedCategory =
                    ContentCategoryClassifier.classify(
                        result.title, result.artist,
                    ),
                    sourceQuery = "",
                )
            }
    }

    /**
     * Kyun Chuna: one Roman Urdu line from the real signal
     * that picked this song — never an invented reason.
     */
    fun reasonFor(
        result: SearchResult,
        profile: AiCategoryProfile,
    ): String {
        val artist = profile.artists.firstOrNull {
            it.first.equals(result.artist.trim(), true) ||
                result.title.contains(it.first, true)
        }?.first
        if (artist != null) {
            return "Kyun chuna: aap $artist sunte hain, " +
                "yeh unhi ke andaaz ka hai."
        }
        val mood = AiSongsPolicy.moodsIn(
            "${result.title} ${result.artist}",
        ).firstOrNull { candidate ->
            profile.moods.any { it.first == candidate }
        }
        if (mood != null) {
            return "Kyun chuna: aap ka $mood mood " +
                "library mein zyada hai."
        }
        val genre = profile.genres.firstOrNull {
            result.title.contains(it.first, true)
        }?.first
        if (genre != null) {
            return "Kyun chuna: aap ki pasand wala " +
                "$genre andaaz hai."
        }
        return "Kyun chuna: aap ki library ke andaaz " +
            "se qareeb hai."
    }

    /** Play-percent verdict: -1 dislike, 0 mild, +1 like. */
    fun playPercentVerdict(percent: Int): Int = when {
        percent in 0 until EARLY_SKIP_PERCENT -> -1
        percent >= LIKED_PERCENT -> 1
        else -> 0
    }

    fun sourceKey(artist: String): String =
        normalizeKey(artist)

    data class SourceScore(
        val sourceKey: String,
        val brought: Int,
        val liked: Int,
        val deleted: Int,
        val score: Int,
        val muted: Boolean,
    )

    /**
     * Source Audit: per channel/artist score from the AI
     * record. Liked/kept/full-played raise it, deleted and
     * removed lower it. Three deletes mute the source.
     */
    fun sourceScores(
        rows: List<AiRecordRow>,
        muted: List<AiMutedSource>,
    ): List<SourceScore> {
        val mutedKeys = muted.map { it.sourceKey }.toSet()
        return rows
            .groupBy { sourceKey(it.entry.artist) }
            .filterKeys { it.isNotBlank() }
            .map { (key, group) ->
                val liked = group.count {
                    it.liked || it.kept || it.fullPlays > 0
                }
                val deleted = group.count {
                    it.deleted || it.removed
                }
                SourceScore(
                    sourceKey = key,
                    brought = group.size,
                    liked = liked,
                    deleted = deleted,
                    score = liked * 3 +
                        group.sumOf { it.fullPlays } * 2 -
                        group.sumOf { it.skips } -
                        deleted * 4,
                    muted = key in mutedKeys ||
                        deleted >= SOURCE_MUTE_DELETES,
                )
            }
            .sortedByDescending { it.score }
    }

    /** Sources that crossed the mute line and are not muted yet. */
    fun newlyMuted(
        rows: List<AiRecordRow>,
        muted: List<AiMutedSource>,
    ): List<AiMutedSource> {
        val mutedKeys = muted.map { it.sourceKey }.toSet()
        return sourceScores(rows, muted)
            .filter {
                it.deleted >= SOURCE_MUTE_DELETES &&
                    it.sourceKey !in mutedKeys
            }
            .map {
                AiMutedSource(
                    sourceKey = it.sourceKey,
                    deletes = it.deleted,
                )
            }
    }

    /**
     * 14-day cleanup candidates: AI songs still in the
     * library, never played, brought at least 14 days ago.
     * Only ever shown for a user-confirmed cleanup.
     */
    fun staleAiSongs(
        rows: List<AiRecordRow>,
        nowMs: Long = System.currentTimeMillis(),
    ): List<AiRecordRow> = rows.filter { row ->
        row.song != null && !row.deleted && !row.removed &&
            row.plays == 0 && row.fullPlays == 0 &&
            !row.liked && !row.kept &&
            row.entry.addedAtMs > 0 &&
            nowMs - row.entry.addedAtMs >=
            STALE_DAYS * 24 * 60 * 60 * 1000
    }

    enum class ArcSlot { WARM_UP, HIGH_ENERGY, CLASSIC, COOL_DOWN }

    /**
     * 5-Song Mini Radio Arc: order today's AI songs
     * warm-up -> high-energy -> classic -> cool-down using
     * measured energy/BPM when present, title mood words
     * otherwise. Unknown energy is never invented as a
     * number; it simply sits in the middle slots.
     */
    fun arcOrder(
        songs: List<Song>,
    ): List<Pair<Song, ArcSlot>> {
        if (songs.size <= 1) {
            return songs.map { it to ArcSlot.WARM_UP }
        }
        fun energy(song: Song): Double {
            song.djEnergy?.let { return it.toDouble() }
            song.djBpm?.let {
                return ((it - 60f) / 120f).coerceIn(0f, 1f)
                    .toDouble()
            }
            val moods = AiSongsPolicy.moodsIn(song.title)
            return when {
                "party" in moods || "workout" in moods -> 0.85
                "chill" in moods || "sad" in moods -> 0.2
                "classic" in moods -> 0.45
                else -> 0.55
            }
        }
        val sorted = songs.sortedBy { energy(it) }
        val result = mutableListOf<Pair<Song, ArcSlot>>()
        val remaining = sorted.toMutableList()
        // Warm-up: gentlest. Cool-down: second gentlest, last.
        val warmUp = remaining.removeAt(0)
        val coolDown = if (remaining.isNotEmpty()) {
            remaining.removeAt(0)
        } else {
            null
        }
        result += warmUp to ArcSlot.WARM_UP
        // High-energy: the strongest remaining, early.
        if (remaining.isNotEmpty()) {
            val high = remaining.maxByOrNull { energy(it) }!!
            remaining.remove(high)
            result += high to ArcSlot.HIGH_ENERGY
        }
        // Classic/middle: whatever is left, gentlest first.
        remaining.forEach { result += it to ArcSlot.CLASSIC }
        if (coolDown != null) result += coolDown to ArcSlot.COOL_DOWN
        return result
    }
}

/** Phone-only store for review/tombstone/mute state. */
class AiGeminiIdeasStore(context: Context) {

    private val dir = File(context.noBackupFilesDir, "ai")
    private val file: File
        get() = File(dir, "ai-gemini-ideas.json")

    data class State(
        val review: List<AiReviewItem> = emptyList(),
        val tombstones: List<AiTombstone> = emptyList(),
        val muted: List<AiMutedSource> = emptyList(),
    )

    fun load(): State {
        val text = runCatching {
            if (file.isFile) file.readText() else null
        }.getOrNull() ?: return State()
        return runCatching {
            val root = JSONObject(text)
            fun <T> list(
                key: String,
                parse: (JSONObject) -> T?,
            ): List<T> {
                val array = root.optJSONArray(key) ?: JSONArray()
                return buildList {
                    for (i in 0 until array.length()) {
                        array.optJSONObject(i)?.let(parse)
                            ?.let { add(it) }
                    }
                }
            }
            State(
                review = list("review", AiReviewItem::fromJson),
                tombstones = list(
                    "tombstones", AiTombstone::fromJson,
                ),
                muted = list("muted", AiMutedSource::fromJson),
            )
        }.getOrDefault(State())
    }

    fun save(state: State) {
        runCatching {
            val root = JSONObject()
                .put(
                    "review",
                    JSONArray().apply {
                        state.review
                            .takeLast(
                                AiGeminiIdeasPolicy.MAX_REVIEW,
                            )
                            .forEach { put(it.toJson()) }
                    },
                )
                .put(
                    "tombstones",
                    JSONArray().apply {
                        state.tombstones.takeLast(MAX_TOMBSTONES)
                            .forEach { put(it.toJson()) }
                    },
                )
                .put(
                    "muted",
                    JSONArray().apply {
                        state.muted.takeLast(MAX_MUTED)
                            .forEach { put(it.toJson()) }
                    },
                )
            dir.mkdirs()
            val tmp = File(dir, "ai-gemini-ideas.json.tmp")
            tmp.writeText(root.toString())
            tmp.setReadable(true, true)
            tmp.setWritable(true, true)
            if (!tmp.renameTo(file)) tmp.delete()
        }
    }

    fun addReview(items: List<AiReviewItem>) {
        if (items.isEmpty()) return
        val state = load()
        val known = state.review.map { it.videoId }.toSet()
        save(
            state.copy(
                review = state.review +
                    items.filter { it.videoId !in known },
            ),
        )
    }

    fun removeReview(videoId: String) {
        val state = load()
        save(
            state.copy(
                review = state.review.filter {
                    it.videoId != videoId
                },
            ),
        )
    }

    fun addTombstone(stone: AiTombstone) {
        if (stone.titleKey.isBlank()) return
        val state = load()
        if (state.tombstones.any {
                it.titleKey == stone.titleKey &&
                    it.artistKey == stone.artistKey
            }
        ) {
            return
        }
        save(state.copy(tombstones = state.tombstones + stone))
    }

    fun addMuted(sources: List<AiMutedSource>) {
        if (sources.isEmpty()) return
        val state = load()
        val known = state.muted.map { it.sourceKey }.toSet()
        save(
            state.copy(
                muted = state.muted +
                    sources.filter { it.sourceKey !in known },
            ),
        )
    }

    fun unmute(sourceKey: String) {
        val state = load()
        save(
            state.copy(
                muted = state.muted.filter {
                    it.sourceKey != sourceKey
                },
            ),
        )
    }

    fun reset() {
        file.delete()
        File(dir, "ai-gemini-ideas.json.tmp").delete()
    }

    private companion object {
        const val MAX_TOMBSTONES = 1000
        const val MAX_MUTED = 200
    }
}
