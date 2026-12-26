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
) {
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

    companion object {
        fun fromJson(obj: JSONObject): AiSongEntry? {
            val id = obj.optString("videoId").trim()
            if (id.isBlank()) return null
            return AiSongEntry(
                videoId = id,
                title = obj.optString("title"),
                artist = obj.optString("artist"),
                category = ContentCategory.fromName(
                    obj.optString("category"),
                ),
                day = obj.optString("day"),
                status = runCatching {
                    AiSongStatus.valueOf(obj.optString("status"))
                }.getOrDefault(AiSongStatus.QUEUED),
                attempts = obj.optInt("attempts").coerceAtLeast(0),
                addedAtMs = obj.optLong("addedAtMs"),
                sourceQuery = obj.optString("sourceQuery"),
            )
        }
    }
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
)

object AiSongsPolicy {

    const val DAILY_LIMIT = 5
    const val MAX_ATTEMPTS = 3
    const val MIN_FREE_BYTES = 500L * 1024 * 1024

    fun songWeight(song: Song): Double =
        1.0 + song.playCount.coerceAtLeast(0) * 2.0 +
            if (song.isFavourite) 5.0 else 0.0

    fun profiles(
        songs: List<Song>,
        removed: List<AiSongEntry>,
        records: List<AiRecordEvent> = emptyList(),
    ): List<AiCategoryProfile> =
        ContentCategory.entries.map { category ->
            val inCategory = songs.filter {
                it.category == category.name && it.trashedAt == null
            }
            val artists = mutableMapOf<String, Double>()
            val genres = mutableMapOf<String, Double>()
            val recordById = records.associateBy { it.videoId }
            inCategory.forEach { song ->
                // Record signals (v3.64): full/kept raise the
                // style, skips lower it. Never below a floor.
                val weight = (songWeight(song) +
                    AiRecordPolicy.signalWeight(recordById[song.videoId]))
                    .coerceAtLeast(0.1)
                if (song.uploader.isNotBlank()) {
                    artists[song.uploader.trim()] =
                        (artists[song.uploader.trim()] ?: 0.0) + weight
                }
                song.genre?.takeIf { it.isNotBlank() }?.let { genre ->
                    genres[genre.trim()] =
                        (genres[genre.trim()] ?: 0.0) + weight
                }
            }
            // Removed/deleted AI songs teach dislike (v3.64:
            // deleted from the library weighs more).
            val libraryIds = songs.map { it.videoId }.toSet()
            removed.filter { it.category == category }.forEach { entry ->
                if (entry.artist.isNotBlank()) {
                    val penalty = if (entry.videoId !in libraryIds) {
                        8.0
                    } else {
                        6.0
                    }
                    artists[entry.artist.trim()] =
                        (artists[entry.artist.trim()] ?: 0.0) - penalty
                }
            }
            AiCategoryProfile(
                category = category,
                weight = inCategory.sumOf { songWeight(it) },
                artists = artists.entries.filter { it.value > 0 }
                    .sortedByDescending { it.value }
                    .map { it.key to it.value },
                genres = genres.entries.filter { it.value > 0 }
                    .sortedByDescending { it.value }
                    .map { it.key to it.value },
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
        val genre = profile.genres.firstOrNull()?.first
        val kind = when (profile.category) {
            ContentCategory.SONGS -> "song"
            ContentCategory.NAAT -> "naat"
            ContentCategory.QAWWALI -> "qawwali"
        }
        return listOfNotNull(artist, genre, kind, "latest")
            .joinToString(" ")
            .ifBlank { "latest $kind Urdu" }
    }

    fun rankCandidates(
        candidates: List<SearchResult>,
        profile: AiCategoryProfile,
        excludedIds: Set<String>,
    ): List<SearchResult> {
        val artistWeights = profile.artists.toMap()
        fun score(result: SearchResult): Double {
            var value = 0.0
            artistWeights.entries.firstOrNull {
                it.key.equals(result.artist.trim(), ignoreCase = true) ||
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
                result.videoId.isNotBlank() &&
                    result.videoId !in excludedIds &&
                    // Category truth: a candidate the classifier
                    // puts in another category never enters this
                    // category's five.
                    ContentCategoryClassifier.classify(
                        result.title, result.artist,
                    ) == profile.category
            }
            .distinctBy { it.videoId }
            .sortedByDescending { score(it) }
    }

    fun summaryForGemini(
        profiles: List<AiCategoryProfile>,
        totals: AiRecordTotals? = null,
    ): String {
        val base = profiles.filter { it.weight > 0 }
            .joinToString("; ") { profile ->
            "${profile.category.name}: artists " +
                profile.artists.take(4).joinToString(", ") { it.first } +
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

    /** New AI songs still allowed today. */
    fun remainingToday(entries: List<AiSongEntry>, day: String): Int {
        val today = entries.count {
            it.day == day && it.status != AiSongStatus.FAILED
        }
        return (DAILY_LIMIT - today).coerceAtLeast(0)
    }
}

/** AI entries + last-run status, phone-only (noBackupFilesDir). */
class AiSongsStore(context: Context) {

    private val dir = File(context.noBackupFilesDir, "ai")
    private val file: File get() = File(dir, "ai-songs.json")

    data class State(
        val entries: List<AiSongEntry> = emptyList(),
        val lastRunDay: String = "",
        val lastStatus: String = "",
    )

    fun load(): State {
        val text = runCatching {
            if (file.isFile) file.readText() else null
        }.getOrNull() ?: return State()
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

    fun save(state: State) {
        runCatching {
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
            dir.mkdirs()
            val tmp = File(dir, "ai-songs.json.tmp")
            tmp.writeText(root.toString())
            tmp.setReadable(true, true)
            tmp.setWritable(true, true)
            if (!tmp.renameTo(file)) tmp.delete()
        }
    }

    /** Remove from the AI section only; the file is untouched. */
    fun remove(videoId: String) {
        val state = load()
        save(
            state.copy(
                entries = state.entries.map {
                    if (it.videoId == videoId) {
                        it.copy(status = AiSongStatus.REMOVED)
                    } else {
                        it
                    }
                },
            ),
        )
    }

    fun resetLearning() {
        file.delete()
        File(dir, "ai-songs.json.tmp").delete()
    }

    private companion object {
        const val MAX_ENTRIES = 500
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
    suspend fun runIfDue(app: MusicApp) {
        mutex.withLock {
            val settings = app.settings
            val store = AiSongsStore(app)
            var state = store.load()
            val today = PodcastAiPolicy.today()
            fun finish(status: String) {
                state = state.copy(lastRunDay = today, lastStatus = status)
                store.save(state)
            }
            if (!settings.aiDailySongsEnabled) {
                finish("off")
                return
            }
            if (settings.aiDailyWifiOnly && app.downloadEngine.isMetered()) {
                finish("waiting_wifi")
                return
            }
            val free = runCatching {
                StatFs(app.filesDir.absolutePath).availableBytes
            }.getOrDefault(0L)
            if (free < AiSongsPolicy.MIN_FREE_BYTES) {
                finish("low_storage")
                return
            }
            if (!app.downloadEngine.engineReady.value) {
                finish("engine_not_ready")
                return
            }
            val songs = app.repository.getAllSongsOnce()
            val libraryIds = songs.map { it.videoId }.toSet()
            // Mark landed downloads; retry bounded queued picks.
            state = state.copy(
                entries = state.entries.map { entry ->
                    when {
                        entry.status == AiSongStatus.QUEUED &&
                            entry.videoId in libraryIds ->
                            entry.copy(status = AiSongStatus.DOWNLOADED)
                        entry.status == AiSongStatus.QUEUED &&
                            entry.day != today &&
                            entry.attempts >= AiSongsPolicy.MAX_ATTEMPTS ->
                            entry.copy(status = AiSongStatus.FAILED)
                        else -> entry
                    }
                },
            )
            state.entries
                .filter {
                    it.status == AiSongStatus.QUEUED && it.day != today
                }
                .forEach { entry ->
                    val outcome = app.downloadEngine.download(
                        "https://www.youtube.com/watch?v=${entry.videoId}",
                        category = entry.category,
                    )
                    state = state.copy(
                        entries = state.entries.map {
                            if (it.videoId == entry.videoId) {
                                it.copy(
                                    attempts = it.attempts + 1,
                                    status = if (
                                        outcome ==
                                        ShareDownloadOutcome.NOT_STARTED &&
                                        it.attempts + 1 >=
                                        AiSongsPolicy.MAX_ATTEMPTS
                                    ) {
                                        AiSongStatus.FAILED
                                    } else {
                                        AiSongStatus.QUEUED
                                    },
                                )
                            } else {
                                it
                            }
                        },
                    )
                }
            val remaining = AiSongsPolicy.remainingToday(
                state.entries, today,
            )
            if (remaining == 0) {
                finish("done_today")
                return
            }
            val removed = state.entries.filter {
                it.status == AiSongStatus.REMOVED
            }
            val records = AiRecordStore(app).load()
            val profiles = AiSongsPolicy.profiles(
                songs, removed, records,
            )
            val totals = AiRecordPolicy.totals(
                AiRecordPolicy.rows(state.entries, songs, records),
            )
            val allocation = AiSongsPolicy.allocation(
                profiles, remaining,
            )
            // Gemini writes queries only; local style is the fallback.
            val geminiQueries = GeminiKeyStore(app).read()?.let { key ->
                GeminiPodcastClient.songQueries(key, profiles, totals)
            }.orEmpty()
            val excluded = libraryIds +
                state.entries.map { it.videoId }.toSet()
            var added = 0
            for ((category, count) in allocation) {
                val profile = profiles.first { it.category == category }
                val query = geminiQueries[category]
                    ?: AiSongsPolicy.localQuery(profile)
                val candidates = app.searchEngine
                    .search(query, maxResults = 20)
                    .getOrDefault(emptyList())
                val ranked = AiSongsPolicy.rankCandidates(
                    candidates, profile, excluded,
                )
                ranked.take(count).forEach { result ->
                    val entry = AiSongEntry(
                        videoId = result.videoId,
                        title = result.title,
                        artist = result.artist,
                        category = category,
                        day = today,
                        attempts = 1,
                        sourceQuery = query,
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
                                if (it.videoId == entry.videoId) {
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
                    }
                }
            }
            finish(if (added > 0) "added_$added" else "no_candidates")
        }
    }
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
