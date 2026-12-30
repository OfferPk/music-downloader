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
import com.offerpk.musicdownloader.data.ListeningDailyRecord
import com.offerpk.musicdownloader.data.ListeningLedgerStore
import com.offerpk.musicdownloader.data.RomanUrduAliases
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.download.AiJobOrigin
import com.offerpk.musicdownloader.download.ShareDownloadOutcome
import com.offerpk.musicdownloader.playback.AutoDjFreshness
import com.offerpk.musicdownloader.search.SearchResult
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.ln
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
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

/**
 * Which duty one batch run serves (v4.55 slice B).
 * WEEKLY is its own path end to end — its own origin,
 * owed allocation, week marker, status and backoff —
 * so a weekly batch can never eat the daily 2-hour
 * clock, daily owed top-up, allocation epoch or daily
 * search backoff, and the daily batch never eats the
 * weekly duty. MORE is the manual Try More extra.
 */
enum class AiBatchKind { DAILY, WEEKLY, MORE }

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
    /** When removed/deleted verdict happened (v4.09). */
    val removedAtMs: Long = 0L,
    /**
     * Why this entry FAILED (v4.37): one of
     * [FAILED_EXHAUSTED] / [FAILED_QUEUE_REJECTED] /
     * [FAILED_UNKNOWN], empty when not failed. This is
     * the failure cause — [reason] is why the song was
     * CHOSEN and must never be shown as why it failed.
     * Old JSON without the field loads as
     * [FAILED_UNKNOWN] for a FAILED row, empty else.
     */
    val failedReason: String = "",
) {
    companion object {
        const val ORIGIN_DAILY = "daily"
        const val ORIGIN_WEEKLY = "weekly"
        const val ORIGIN_MORE = "more"
        const val ORIGIN_REVIEW = "review"
        const val ORIGIN_INDEX = "index"
        const val REASON_USER = "user"
        const val REASON_CLEANUP = "cleanup"
        /** Attempts ran out without landing (v4.37). */
        const val FAILED_EXHAUSTED = "exhausted"
        /** The queue/gate would not take it (v4.37). */
        const val FAILED_QUEUE_REJECTED = "queue-rejected"
        /** Legacy FAILED row, cause never saved (v4.37). */
        const val FAILED_UNKNOWN = "unknown"

        /**
         * The user cancelled this queued AI job in
         * the download queue (v4.45, Core 7): the
         * entry fails terminally so AI never queues
         * it again — with NO tombstone and NO taste
         * penalty, unlike an AI Remove.
         */
        const val FAILED_CANCELLED = "cancelled"

        /** Stored code -> honest code (v4.37). */
        fun sanitizeFailedReason(
            raw: String?,
            status: AiSongStatus,
        ): String {
            val code = raw?.trim().orEmpty()
            if (status != AiSongStatus.FAILED) return ""
            return when (code) {
                FAILED_EXHAUSTED,
                FAILED_QUEUE_REJECTED,
                FAILED_UNKNOWN,
                FAILED_CANCELLED,
                -> code
                else -> FAILED_UNKNOWN
            }
        }

        fun fromJson(obj: JSONObject): AiSongEntry? {
            val id = obj.optString("videoId").trim()
            if (id.isBlank()) return null
            // Strict (v3.70 Boundary): unknown category
            // drops the entry instead of filing it as Songs.
            val category = ContentCategory.parseStrict(
                obj.optString("category"),
            ) ?: return null
            val status = runCatching {
                AiSongStatus.valueOf(obj.optString("status"))
            }.getOrDefault(AiSongStatus.QUEUED)
            return AiSongEntry(
                videoId = id,
                title = obj.optString("title"),
                artist = obj.optString("artist"),
                category = category,
                day = obj.optString("day"),
                status = status,
                attempts = obj.optInt("attempts").coerceAtLeast(0),
                addedAtMs = obj.optLong("addedAtMs"),
                sourceQuery = obj.optString("sourceQuery"),
                durationSec = obj.optLong("durationSec")
                    .coerceAtLeast(0L),
                reason = obj.optString("reason"),
                origin = obj.optString("origin")
                    .ifBlank { ORIGIN_DAILY },
                removedReason = obj.optString("removedReason"),
                removedAtMs = obj.optLong("removedAtMs")
                    .coerceAtLeast(0L),
                // Absent in old JSON: FAILED loads as
                // unknown, never as the chosen-reason.
                failedReason = sanitizeFailedReason(
                    obj.optString("failedReason"), status,
                ),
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
        .put("removedAtMs", removedAtMs)
        .put(
            "failedReason",
            sanitizeFailedReason(failedReason, status),
        )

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
    ): Boolean =
        // v4.32: the durable row column counts even
        // when the AI entry was evicted; the entry key
        // still tags rows not yet backfilled.
        song.isAiDownload ||
            (song.videoId to song.category) in taggedKeys

    /**
     * Exact (videoId, category) pairs proven AI in
     * [songs] (v4.50 Core 9), for surfaces that hold
     * a result rather than the song row (Search):
     * the badge shows only when the downloaded copy
     * in that exact section is the AI one — an AI
     * Naat never badges the Songs copy.
     */
    fun aiPairs(
        songs: List<Song>,
        taggedKeys: Set<Pair<String, String>>,
    ): Set<Pair<String, String>> =
        songs.filter { isAiDownload(it, taggedKeys) }
            .map { it.videoId to it.category }
            .toSet()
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

    /** Songs per batch (v3.82): NO hard daily cap any more. */
    const val BATCH_SIZE = 5
    const val DAILY_LIMIT = BATCH_SIZE

    /** Weekly most-listened-like batch (v4.55 slice B). */
    const val WEEKLY_SIZE = 10

    /**
     * One verdict per (videoId, category) (v4.29): the
     * shared dedupe for profiles AND record rows. Latest
     * verdict time wins, REMOVED breaks ties, and a
     * user removal beats a cleanup removal at the same
     * instant — the two surfaces can never disagree
     * about whether Chief removed a song.
     */
    fun dedupeEntries(
        entries: List<AiSongEntry>,
    ): List<AiSongEntry> = entries
        .groupBy { it.videoId to it.category }
        .values.map { rows ->
            rows.maxWithOrNull(
                compareBy<AiSongEntry> {
                    maxOf(it.addedAtMs, it.removedAtMs)
                }.thenBy {
                    it.status == AiSongStatus.REMOVED
                }.thenBy {
                    it.removedReason ==
                        AiSongEntry.REASON_USER
                }.thenBy { it.addedAtMs },
            )!!
        }

    /**
     * Category-wise owed top-up (v4.29): sanitize a stored
     * allocation — positive counts only, total capped at
     * one batch, category order preserved when trimming.
     * Phone-only state; never backed up or sent out.
     */
    fun sanitizeOwedAllocation(
        allocation: Map<ContentCategory, Int>,
    ): Map<ContentCategory, Int> =
        sanitizeAllocation(allocation, BATCH_SIZE)

    /**
     * Weekly owed top-up sanitize (v4.55 slice B):
     * same shape as the daily owed duty but capped at
     * one weekly batch of [WEEKLY_SIZE] — a stored or
     * corrupt weekly allocation can never grow past
     * ten, and it is sanitized separately so the daily
     * cap of five never trims a real weekly duty.
     */
    fun sanitizeWeeklyOwedAllocation(
        allocation: Map<ContentCategory, Int>,
    ): Map<ContentCategory, Int> =
        sanitizeAllocation(allocation, WEEKLY_SIZE)

    private fun sanitizeAllocation(
        allocation: Map<ContentCategory, Int>,
        cap: Int,
    ): Map<ContentCategory, Int> {
        var left = cap
        val out = LinkedHashMap<ContentCategory, Int>()
        for (category in ContentCategory.entries) {
            val count = allocation[category] ?: continue
            if (count <= 0 || left <= 0) continue
            val kept = minOf(count, left)
            out[category] = kept
            left -= kept
        }
        return out
    }

    /** Exact category shortfall after a partial batch. */
    fun owedShortfall(
        allocation: Map<ContentCategory, Int>,
        filledByCategory: Map<ContentCategory, Int>,
        alreadyByCategory: Map<ContentCategory, Int>,
    ): Map<ContentCategory, Int> = sanitizeOwedAllocation(
        allocation.mapValues { (category, count) ->
            count - (filledByCategory[category] ?: 0) -
                (alreadyByCategory[category] ?: 0)
        },
    )

    /** Exact weekly category shortfall (cap ten). */
    fun weeklyOwedShortfall(
        allocation: Map<ContentCategory, Int>,
        filledByCategory: Map<ContentCategory, Int>,
        alreadyByCategory: Map<ContentCategory, Int>,
    ): Map<ContentCategory, Int> =
        sanitizeWeeklyOwedAllocation(
            allocation.mapValues { (category, count) ->
                count - (filledByCategory[category] ?: 0) -
                    (alreadyByCategory[category] ?: 0)
            },
        )

    /**
     * Which allocation a daily batch runs (v4.29): an app
     * update always earns a fresh five, even with an owed
     * top-up pending; otherwise the exact owed categories
     * run, a legacy count-only duty allocates by profile
     * once, and no duty means a fresh profile five.
     */
    fun batchAllocation(
        profiles: List<AiCategoryProfile>,
        owedAllocation: Map<ContentCategory, Int>,
        owedCount: Int,
        partialRemaining: Int,
        versionChanged: Boolean,
        epoch: Long = 0L,
    ): Map<ContentCategory, Int> {
        val owed = sanitizeOwedAllocation(owedAllocation)
        return when {
            versionChanged -> allocation(
                profiles, BATCH_SIZE, epoch = epoch,
            )
            owed.isNotEmpty() -> owed
            owedCount > 0 -> allocation(
                profiles,
                owedCount.coerceIn(1, BATCH_SIZE),
                epoch = epoch,
            )
            else -> allocation(
                profiles, partialRemaining, epoch = epoch,
            )
        }
    }

    // ---- Weekly most-listened-like batch (v4.55 B) ----

    /**
     * Monday epochDay of the week holding
     * [todayEpochDay] (epochDay 0 was a Thursday).
     * The weekly duty is keyed by this marker only.
     */
    fun weekStartEpochDay(todayEpochDay: Long): Long =
        todayEpochDay - Math.floorMod(todayEpochDay + 3L, 7L)

    /**
     * Real listening evidence in the last seven days
     * (today and the six days before it) from the
     * phone-only listening ledger. Future-dated rows
     * and empty rows are not history; lifetime
     * playCount is never read here, so a first run
     * with no ledger week honestly waits instead of
     * dressing lifetime plays up as a weekly taste.
     */
    fun weeklyHistoryPresent(
        records: List<ListeningDailyRecord>,
        todayEpochDay: Long,
    ): Boolean = records.any { record ->
        record.epochDay in (todayEpochDay - 6L)..todayEpochDay &&
            (record.listenedMs > 0L || record.plays > 0)
    }

    /**
     * Split the weekly ten across categories by real
     * last-seven-days listening share (listened time,
     * each play worth one minute of evidence), largest
     * remainder, deterministic on ties. A category
     * with zero listening that week gets exactly
     * zero — unlike the daily allocation there is NO
     * Songs-only fallback and no taste is invented:
     * no history at all allocates nothing.
     */
    fun weeklyAllocation(
        records: List<ListeningDailyRecord>,
        todayEpochDay: Long,
        total: Int = WEEKLY_SIZE,
    ): Map<ContentCategory, Int> {
        val safeTotal = total.coerceIn(0, WEEKLY_SIZE)
        if (safeTotal == 0) return emptyMap()
        val scores = LinkedHashMap<ContentCategory, Double>()
        records.forEach { record ->
            if (record.epochDay !in
                (todayEpochDay - 6L)..todayEpochDay
            ) {
                return@forEach
            }
            val score = record.listenedMs.coerceAtLeast(0L)
                .toDouble() +
                record.plays.coerceAtLeast(0) * 60_000.0
            if (score > 0.0 && score.isFinite()) {
                scores[record.category] =
                    (scores[record.category] ?: 0.0) + score
            }
        }
        val active = scores.entries.filter {
            it.value.isFinite() && it.value > 0.0
        }
        if (active.isEmpty()) return emptyMap()
        val sum = active.sumOf { it.value }
        if (!sum.isFinite() || sum <= 0.0) return emptyMap()
        val exact = active.map {
            it.key to safeTotal * (it.value / sum)
        }
        val result = exact.associate {
            it.first to it.second.toInt()
        }.toMutableMap()
        var left = safeTotal - result.values.sum()
        exact.sortedWith(
            compareByDescending<Pair<ContentCategory, Double>> {
                it.second - it.second.toInt()
            }.thenBy { it.first.ordinal },
        ).forEach { (category, _) ->
            if (left > 0) {
                result[category] =
                    (result[category] ?: 0) + 1
                left--
            }
        }
        return ContentCategory.entries.mapNotNull { category ->
            val count = result[category] ?: 0
            if (count > 0) category to count else null
        }.toMap()
    }

    /**
     * Per-song taste boost from the same last seven
     * ledger days, keyed by exact (videoId, category)
     * so listening in one section can never boost
     * another section's profile. Bounded, positive
     * only, phone-only: the boost feeds [profiles]
     * locally and never leaves the phone. The full
     * library still goes into [profiles] unchanged,
     * so deleted-song detection is untouched.
     */
    fun weeklyBoostBySong(
        records: List<ListeningDailyRecord>,
        todayEpochDay: Long,
    ): Map<Pair<String, ContentCategory>, Double> {
        val raw = mutableMapOf<Pair<String, ContentCategory>, Double>()
        records.forEach { record ->
            if (record.epochDay !in
                (todayEpochDay - 6L)..todayEpochDay ||
                record.videoId.isBlank()
            ) {
                return@forEach
            }
            val boost = record.listenedMs.coerceAtLeast(0L) /
                60_000.0 / 5.0 +
                record.plays.coerceAtLeast(0).toDouble()
            if (boost > 0.0 && boost.isFinite()) {
                val key = record.videoId to record.category
                raw[key] = (raw[key] ?: 0.0) + boost
            }
        }
        return raw.mapValues { (_, boost) ->
            boost.coerceIn(0.0, MAX_WEEKLY_BOOST)
        }.filterValues { it > 0.0 }
    }

    /** One song's weekly boost ceiling (v4.55 B). */
    const val MAX_WEEKLY_BOOST = 24.0

    /** Weekly duty truth for one trigger (v4.55 B). */
    data class WeeklyDecision(
        val due: Boolean,
        /** Exact allocation to run when [due]. */
        val allocation: Map<ContentCategory, Int>,
        /** Monday epochDay of the current week. */
        val weekStart: Long,
        /** No real last-7-days history: wait, never guess. */
        val waitingHistory: Boolean,
        /** True when [allocation] is a partial top-up. */
        val topUp: Boolean,
    )

    /**
     * One weekly duty per calendar week, never a
     * catch-up stack: three weeks away still earns
     * exactly one fresh ten, allocated from the last
     * seven days. A partial batch tops up its exact
     * owed categories inside the same week; when the
     * week rolls over, last week's owed duty expires
     * and is replaced by the fresh ten. First run
     * (no week marker) is due only with real ledger
     * history in the last seven days, else
     * waiting_history. A future week marker (clock
     * moved back) is not due and invents nothing.
     */
    fun weeklyDecision(
        lastWeeklyWeekStart: Long,
        weeklyOwedAllocation: Map<ContentCategory, Int>,
        records: List<ListeningDailyRecord>,
        todayEpochDay: Long,
    ): WeeklyDecision {
        val weekStart = weekStartEpochDay(todayEpochDay)
        if (lastWeeklyWeekStart > weekStart) {
            return WeeklyDecision(
                due = false, allocation = emptyMap(),
                weekStart = weekStart,
                waitingHistory = false, topUp = false,
            )
        }
        if (lastWeeklyWeekStart == weekStart &&
            lastWeeklyWeekStart > 0L
        ) {
            val owed = sanitizeWeeklyOwedAllocation(
                weeklyOwedAllocation,
            )
            return WeeklyDecision(
                due = owed.isNotEmpty(),
                allocation = owed,
                weekStart = weekStart,
                waitingHistory = false,
                topUp = owed.isNotEmpty(),
            )
        }
        val allocation = weeklyAllocation(
            records, todayEpochDay,
        )
        return WeeklyDecision(
            due = allocation.isNotEmpty(),
            allocation = allocation,
            weekStart = weekStart,
            waitingHistory = allocation.isEmpty(),
            topUp = false,
        )
    }

    /**
     * Weekly search-failure rest (v4.55 B): the weekly
     * path keeps its own status + attempt time, so a
     * weekly failure never starts the daily backoff
     * and a daily failure never rests the weekly duty.
     * waiting_wifi / waiting_history / waiting_budget
     * never rest — the moment the gate clears, the
     * next trigger may run.
     */
    fun weeklyBackoffActive(
        weeklyStatus: String,
        weeklyAttemptAtMs: Long,
        nowMs: Long,
    ): Boolean = (weeklyStatus.startsWith("search_failed") ||
        weeklyStatus.startsWith("no_candidates") ||
        weeklyStatus.startsWith("queue_refused") ||
        weeklyStatus.startsWith("partial_") ||
        weeklyStatus.startsWith("already_queued")) &&
        weeklyAttemptAtMs > 0L &&
        nowMs - weeklyAttemptAtMs in 0 until SEARCH_BACKOFF_MS

    /**
     * Truthful weekly status (v4.55 B): waiting_wifi /
     * waiting_budget are reported as themselves and
     * never dressed as added; a partial batch keeps
     * the partial_<landed>_of_<remaining> grammar so
     * the owed top-up stays exact. "added" is claimed
     * only for songs the queue actually accepted,
     * through the shared [batchStatus] grammar.
     */
    fun weeklyBatchStatus(
        queued: Int,
        waitingWifi: Int,
        waitingBudget: Int,
        waitingOther: Int,
        checking: Int,
        already: Int,
        notAdded: Int,
        searchFailed: Boolean,
        remaining: Int,
    ): String {
        val waiting = waitingWifi + waitingBudget + waitingOther
        val landed = queued + waiting + checking
        val complete = batchComplete(landed, already, remaining)
        return when {
            !complete && landed > 0 ->
                "partial_${landed}_of_$remaining"
            landed > 0 && queued == 0 && checking == 0 &&
                waitingBudget > 0 && waitingWifi == 0 &&
                waitingOther == 0 -> "waiting_budget"
            landed > 0 && queued == 0 && checking == 0 &&
                waitingWifi > 0 && waitingBudget == 0 &&
                waitingOther == 0 -> "waiting_wifi"
            else -> batchStatus(
                queued = queued,
                waiting = waiting,
                checking = checking,
                already = already,
                forcedCategory = null,
                searchFailed = searchFailed,
                notAdded = notAdded,
            )
        }
    }

    /** New batch every 2 hours (Chief: har 2-3 ghantay). */
    const val BATCH_INTERVAL_MS = 2L * 60 * 60 * 1000
    const val MAX_ATTEMPTS = 3

    /** FAILED entry dobara eligible honay ki muddat (v4.10). */
    const val FAILED_COOLDOWN_MS = 7L * 24 * 60 * 60 * 1000

    /**
     * Excluded ids for ONE category (v4.10): QUEUED /
     * DOWNLOADED / user-REMOVED in that category only.
     * Cleanup-removed is not dislike and never bans; a
     * FAILED entry is eligible again after the cooldown
     * instead of being banned forever; another section's
     * entry never excludes this section's candidate.
     */
    fun excludedIdsForCategory(
        entries: List<AiSongEntry>,
        category: ContentCategory,
        nowMs: Long,
    ): Set<String> = entries
        .filter { it.category == category }
        .filter { entry ->
            when (entry.status) {
                AiSongStatus.QUEUED,
                AiSongStatus.DOWNLOADED,
                -> true
                AiSongStatus.REMOVED ->
                    entry.removedReason !=
                        AiSongEntry.REASON_CLEANUP
                AiSongStatus.FAILED -> {
                    val since = maxOf(
                        entry.addedAtMs, entry.removedAtMs,
                    )
                    since > 0L &&
                        nowMs - since < FAILED_COOLDOWN_MS
                }
            }
        }
        .map { it.videoId }
        .toSet()

    /**
     * Whole-artist block threshold (v4.10): one deleted
     * song tombstones that song, never the whole artist
     * forever. Block only on repeated deletes — three
     * outright, or two when the artist's net taste
     * weight is not positive.
     */
    fun dislikedArtistBlocked(
        deleteCount: Int,
        netArtistWeight: Double,
    ): Boolean = deleteCount >= 3 ||
        (deleteCount >= 2 && netArtistWeight <= 0.0)

    /**
     * Batch due truth (v3.82): after every app update a
     * fresh batch of five is due at once, then every
     * [BATCH_INTERVAL_MS]. No per-day ceiling: a day can
     * bring several batches, each taste-matched, deleted
     * songs still never return.
     */
    fun batchDue(
        lastBatchAtMs: Long,
        lastVersionCode: Long,
        currentVersionCode: Long,
        nowMs: Long,
        force: Boolean = false,
    ): Boolean = force ||
        currentVersionCode != lastVersionCode ||
        lastBatchAtMs <= 0L ||
        nowMs - lastBatchAtMs >= BATCH_INTERVAL_MS ||
        nowMs < lastBatchAtMs
    const val MIN_FREE_BYTES = 500L * 1024 * 1024

    fun songWeight(song: Song): Double =
        // v4.26 diminishing returns: the first play keeps
        // its old weight, a 100-play song no longer speaks
        // 100x louder than a 1-play song in allocation or
        // artist/mood taste.
        1.0 + 2.0 * sqrt(
            song.playCount.coerceAtLeast(0).toDouble(),
        ) + if (song.isFavourite) 5.0 else 0.0

    /**
     * Legacy playlist baseline (v3.72, Gemini item 7): a
     * track the user curated into a playlist but has no
     * listening history for yet (imported/legacy playlist,
     * zero plays, not a favourite) still carries real taste
     * evidence. Before this, playlist membership spoke in
     * the artist/mood profile but the category allocation
     * weight ignored it, so a category whose only evidence
     * was a legacy playlist could be starved out of the
     * daily five entirely. Baseline is per distinct
     * playlist, capped, and only for history-less tracks —
     * a played/favourited track already speaks through
     * [songWeight], so nothing is double-counted. Category
     * stays the track's own: no section ever borrows weight
     * from another.
     */
    const val LEGACY_PLAYLIST_BASELINE: Double = 4.0
    const val LEGACY_PLAYLIST_CAP: Int = 3

    fun legacyPlaylistBaseline(
        song: Song,
        playlistNames: List<String>,
    ): Double {
        if (song.playCount > 0 || song.isFavourite) return 0.0
        val distinct = playlistNames
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct().size
        return minOf(distinct, LEGACY_PLAYLIST_CAP) *
            LEGACY_PLAYLIST_BASELINE
    }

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
        "punjabi" to listOf("punjabi", "panjabi", "bhangra", "پنجابی", "بھنگڑا"),
        "sad" to listOf(
            "sad", "dard", "judai", "bewafa", "heartbreak",
            "alone", "rona", "tanha", "gham", "udasi", "اداس", "اداسی", "درد", "جدائی", "بے وفا", "تنہا", "غم",
        ),
        "romantic" to listOf(
            "romantic", "love", "ishq", "mohabbat", "pyaar", "khushi", "happy",
            "pyar", "dil", "محبت", "عشق", "دل", "پیار",
        ),
        "party" to listOf(
            "party", "dance", "dj", "remix", "bass", "club",
            "wedding", "shaadi", "shadi", "mehndi", "شادی", "مہندی",
            "رقص",
        ),
        "chill" to listOf(
            "chill", "lofi", "lo-fi", "slow", "acoustic",
            "unplugged", "sukoon", "aaram", "سکون", "آرام",
        ),
        "sufi" to listOf("sufi", "kalam", "kalaam", "صوفی", "کلام"),
        "classic" to listOf(
            "old", "classic", "golden", "retro", "90s", "purana",
            "پرانا", "پرانے", "کلاسک",
        ),
        "drive" to listOf(
            "drive", "safar", "highway", "سفر", "راستہ",
        ),
        "workout" to listOf(
            "workout", "gym", "motivation", "ورزش", "جم",
        ),
        "urdu" to listOf("urdu", "اردو"),
        "hindi" to listOf("hindi", "bollywood", "ہندی"),
    )

    private val TITLE_WORD_SPLIT = Regex("[^\\p{L}\\p{N}]+")

    private val TITLE_STOP_WORDS = setOf(
        "song", "songs", "video", "official", "audio",
        "lyrics", "full", "new", "latest", "hd", "feat",
        "featuring", "music", "youtube", "mp3", "with",
        "from", "the", "and", "for",
    )

    /** Mood tokens present in free text, lower-cased. */
    fun moodsIn(text: String): Set<String> {
        // v4.05: Unicode tokens, so (Sad), Sad, and 【Romantic】
        // count while saddle does not. Multi-word moods are
        // checked as consecutive tokens.
        val tokens = text.lowercase().split(TITLE_WORD_SPLIT)
            .filter { it.isNotBlank() }
        val tokenSet = tokens.toSet()
        return MOOD_KEYWORDS.entries.filter { (_, words) ->
            words.any { word ->
                val parts = word.lowercase()
                    .split(TITLE_WORD_SPLIT)
                    .filter { it.isNotBlank() }
                when {
                    parts.size == 1 -> parts[0] in tokenSet
                    parts.isEmpty() -> false
                    else -> tokens.windowed(parts.size)
                        .any { it == parts }
                }
            }
        }.map { it.key }.toSet()
    }

    /**
     * v4.05 retention: a plain takeLast(500) evicted the
     * oldest REMOVED/DOWNLOADED rows first, so a deleted AI
     * song could return and a kept song lost its AI tag.
     * User-removed and downloaded rows are retained first,
     * then queued, then failed; newest wins inside a class.
     * The cap is far larger, and order is restored.
     */
    fun retainEntries(
        entries: List<AiSongEntry>,
        max: Int = MAX_RETAINED_ENTRIES,
    ): List<AiSongEntry> {
        if (max <= 0) return emptyList()
        if (entries.size <= max) return entries
        fun rank(e: AiSongEntry): Int = when {
            e.status == AiSongStatus.REMOVED &&
                e.removedReason != AiSongEntry.REASON_CLEANUP -> 0
            e.status == AiSongStatus.DOWNLOADED -> 1
            e.status == AiSongStatus.QUEUED -> 2
            e.status == AiSongStatus.REMOVED -> 3
            else -> 4
        }
        val keep = entries.withIndex()
            .sortedWith(
                compareBy<IndexedValue<AiSongEntry>> {
                    rank(it.value)
                }.thenByDescending { it.index },
            )
            .take(max)
            .map { it.index }
            .toSet()
        return entries.filterIndexed { i, _ -> i in keep }
    }

    /**
     * Batch save merge (v4.27): a long batch works from a
     * snapshot, but the user may remove, move or manually
     * pick songs while it runs. Fresh [current] verdicts
     * always win over the batch snapshot; only entries the
     * batch itself added or advanced are merged in. A
     * learning reset (generation change) is never undone.
     */
    fun mergeBatchState(
        baseline: AiSongsStore.State,
        current: AiSongsStore.State,
        batch: AiSongsStore.State,
    ): AiSongsStore.State {
        if (current.learningGeneration !=
            baseline.learningGeneration
        ) {
            return current.copy(
                // Adopt only a status the batch itself
                // changed (v4.55 B): a weekly batch
                // preserves the daily lastStatus, so
                // adopting its snapshot after a reset
                // would rewind a fresher daily status.
                lastStatus = if (
                    batch.lastStatus != baseline.lastStatus
                ) {
                    batch.lastStatus
                } else {
                    current.lastStatus
                },
                lastAttemptAtMs = maxOf(
                    current.lastAttemptAtMs,
                    batch.lastAttemptAtMs,
                ),
                // Weekly fields are NOT adopted at
                // all (v4.55 B): a reset clears the
                // whole weekly duty — status, attempt,
                // owed allocation and week marker —
                // and a batch started before it must
                // never resurrect any of it.
                weeklyStatus = current.weeklyStatus,
                weeklyAttemptAtMs = current.weeklyAttemptAtMs,
            )
        }
        fun key(e: AiSongEntry) = e.videoId to e.category
        val baseByKey = baseline.entries.associateBy(::key)
        val currentByKey = current.entries.associateBy(::key)
        val merged = LinkedHashMap<Pair<String, ContentCategory>, AiSongEntry>()
        current.entries.forEach { merged[key(it)] = it }
        batch.entries.forEach { entry ->
            val k = key(entry)
            val base = baseByKey[k]
            val fresh = currentByKey[k]
            when {
                // New batch entry: add unless the user
                // already created/removed the same pair.
                base == null -> {
                    if (fresh == null) merged[k] = entry
                }
                // User verdict changed during the batch
                // (remove/cleanup/manual status): keep it.
                fresh != null && fresh != base -> Unit
                // Category move during the batch: the old
                // pair is gone from fresh state while the
                // same video lives in another section.
                fresh == null && current.entries.any {
                    it.videoId == entry.videoId &&
                        it.category != entry.category
                } -> Unit
                // Ordinary batch progress on an untouched
                // row (queued/downloaded/failed/attempts).
                else -> merged[k] = entry
            }
        }
        // v4.29: an owed duty changed under the batch
        // (concurrent finish) is never rewound to the
        // batch snapshot; a reset already returned above,
        // so owed duty cannot resurrect after reset.
        val owedChangedUnderBatch =
            sanitizeOwedAllocation(batch.owedAllocation) ==
                sanitizeOwedAllocation(
                    baseline.owedAllocation,
                ) && batch.owedTopUpCount ==
                baseline.owedTopUpCount &&
                (sanitizeOwedAllocation(
                    current.owedAllocation,
                ) != sanitizeOwedAllocation(
                    baseline.owedAllocation,
                ) || current.owedTopUpCount !=
                    baseline.owedTopUpCount)
        // v4.55 B: the same protection for the weekly
        // duty — a daily/Try More batch that never
        // touched the weekly fields must not rewind a
        // weekly finish that landed under it, and a
        // weekly batch must not rewind the daily owed
        // duty above. Each duty only ever moves on
        // its own path.
        fun weeklyFields(state: AiSongsStore.State) = listOf(
            state.lastWeeklyWeekStart,
            AiSongsPolicy.sanitizeWeeklyOwedAllocation(
                state.weeklyOwedAllocation,
            ),
            state.weeklyStatus,
            state.weeklyAttemptAtMs,
        )
        val weeklyChangedUnderBatch =
            weeklyFields(batch) == weeklyFields(baseline) &&
                weeklyFields(current) != weeklyFields(baseline)
        return batch.copy(
            entries = merged.values.toList(),
            lastWeeklyWeekStart = if (weeklyChangedUnderBatch) {
                current.lastWeeklyWeekStart
            } else {
                batch.lastWeeklyWeekStart
            },
            weeklyOwedAllocation = if (weeklyChangedUnderBatch) {
                current.weeklyOwedAllocation
            } else {
                batch.weeklyOwedAllocation
            },
            weeklyStatus = if (weeklyChangedUnderBatch) {
                current.weeklyStatus
            } else {
                batch.weeklyStatus
            },
            weeklyAttemptAtMs = if (weeklyChangedUnderBatch) {
                current.weeklyAttemptAtMs
            } else {
                batch.weeklyAttemptAtMs
            },
            owedAllocation = if (owedChangedUnderBatch) {
                current.owedAllocation
            } else {
                batch.owedAllocation
            },
            owedTopUpCount = if (owedChangedUnderBatch) {
                current.owedTopUpCount
            } else {
                batch.owedTopUpCount
            },
            learningGeneration = current.learningGeneration,
            // A manual action cannot change these, but a
            // concurrent daily finish must not be rewound.
            lastBatchAtMs = maxOf(
                batch.lastBatchAtMs, current.lastBatchAtMs,
            ),
            allocationEpoch = maxOf(
                batch.allocationEpoch, current.allocationEpoch,
            ),
        )
    }

    const val MAX_RETAINED_ENTRIES = 5_000

    private fun titleWordsIn(text: String): Set<String> =
        // v4.26: canonical Roman/Urdu alias words, so a
        // liked "Dil Mohabbat" teaches دل/محبت and an Urdu
        // candidate matches the same taste words. Short
        // alias targets (دل، عشق، یاد) still count.
        AiGeminiIdeasPolicy.normalizeKey(text)
            .split(' ')
            .filter {
                it.isNotBlank() && it !in TITLE_STOP_WORDS &&
                    (it.length >= 4 ||
                        RomanUrduAliases.isCanonicalAlias(it))
            }
            .toSet()

    /** v4.25: canonical genre taste key. */
    fun genreKey(raw: String): String =
        AiGeminiIdeasPolicy.normalizeKey(raw)

    fun profiles(
        songs: List<Song>,
        entries: List<AiSongEntry>,
        records: List<AiRecordEvent> = emptyList(),
        playlistNamesBySongId: Map<Long, List<String>> = emptyMap(),
        nowMs: Long = System.currentTimeMillis(),
        /**
         * Weekly most-listened boost (v4.55 B), exact
         * (videoId, category) keys from
         * [weeklyBoostBySong]. Optional: daily and Try
         * More pass nothing and taste is byte-identical
         * to before. The full library input is never
         * narrowed for the weekly batch, so deleted
         * detection below sees exactly what it saw.
         */
        weeklyBoost: Map<Pair<String, ContentCategory>, Double> =
            emptyMap(),
    ): List<AiCategoryProfile> {
        // v4.11: duplicate (videoId, category) entry rows
        // (old merge / corrupt recovery) must not count one
        // delete two or three times and block a whole
        // artist. Latest verdict wins, REMOVED breaks ties.
        // v4.29: shared verdict with record rows.
        val dedupedEntries = dedupeEntries(entries)
        // v4.11 claim-once: a legacy unscoped record speaks
        // for ONE section only — the entry's category when
        // known, else the first section holding the song.
        // The same videoId in Songs and Naat must not teach
        // both profiles (taste never crosses sections).
        val legacyOwnerById = records
            .filter { it.category == null }
            .associate { record ->
                val owner = dedupedEntries
                    .firstOrNull { it.videoId == record.videoId }
                    ?.category
                    ?: ContentCategory.entries.firstOrNull { cat ->
                        songs.any {
                            it.videoId == record.videoId &&
                                it.category == cat.name &&
                                it.trashedAt == null
                        }
                    }
                record.videoId to owner
            }
        return ContentCategory.entries.map { category ->
            val inCategory = songs.filter {
                it.category == category.name && it.trashedAt == null
            }
            // v4.24: canonical source identity — "X",
            // "X - Topic", "X VEVO", "X feat. Y" are one
            // taste source; the shortest label displays.
            val artists = mutableMapOf<String, Double>()
            val artistLabels = mutableMapOf<String, String>()
            fun addArtist(raw: String, weight: Double) {
                val key = AiGeminiIdeasPolicy
                    .canonicalSourceKey(raw)
                if (key.isBlank()) return
                artists[key] = (artists[key] ?: 0.0) + weight
                val label = raw.trim()
                val old = artistLabels[key]
                if (old == null || label.length < old.length) {
                    artistLabels[key] = label
                }
            }
            val genres = mutableMapOf<String, Double>()
            val moods = mutableMapOf<String, Double>()
            val titleWords = mutableMapOf<String, Double>()
            val dislikedArtists = mutableSetOf<String>()
            val artistDeleteCounts = mutableMapOf<String, Int>()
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
            val entryByKey = dedupedEntries.associateBy {
                it.videoId to it.category
            }
            // Quick adaptation (v3.66): the newest AI batch's
            // verdict counts double, so liking or deleting
            // today's five steers the very next batch.
            // v4.07: freshness is measured from NOW, per
            // category — the last batch's verdict must not
            // stay double-weighted for months, and a Naat
            // batch must not shrink Songs freshness.
            fun freshBoost(
                entry: AiSongEntry?,
                verdictAtMs: Long = 0L,
            ): Double =
                if (entry != null &&
                    nowMs - maxOf(
                        entry.addedAtMs,
                        entry.removedAtMs,
                        verdictAtMs,
                    ) in 0..2L * 24 * 60 * 60 * 1000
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
                    ?: legacyRecordById[song.videoId]?.takeIf {
                        legacyOwnerById[song.videoId] == category
                    }
                val entry = entryByKey[song.videoId to category]
                var weight = songWeight(song) +
                    AiRecordPolicy.signalWeight(record) +
                    // v4.55 B: this week's real listening
                    // speaks louder in the weekly batch.
                    // Exact category key only, bounded,
                    // and the un-kept/user-removed cap
                    // below still clamps it to zero — a
                    // removed song's boost never teaches
                    // positive taste back.
                    (weeklyBoost[song.videoId to category]
                        ?: 0.0).coerceIn(0.0, MAX_WEEKLY_BOOST)
                // Playlist membership is the user's own curation:
                // the strongest mood evidence there is.
                val playlists = playlistNamesBySongId[song.id]
                    .orEmpty().distinct()
                // v4.22: an explicitly un-kept song must not
                // teach positive taste through playlist or
                // loved evidence.
                val unKept = record?.keptChoice == false
                // v4.43: a song Chief REMOVED from the AI
                // section (file kept in the library) is
                // the same verdict as un-kept for taste:
                // favourite/playlist/aiLoved evidence from
                // before the removal must not teach net
                // positive taste for that artist/mood —
                // the -8 penalty alone was outweighed by
                // +25 of stale love. Cleanup removal is
                // housekeeping, not a verdict, and stays
                // distinct: it caps nothing. A legacy
                // REMOVED row with no reason predates
                // cleanup and was a user removal.
                val userRemoved = entry?.status ==
                    AiSongStatus.REMOVED &&
                    entry.removedReason !=
                    AiSongEntry.REASON_CLEANUP
                val capped = unKept || userRemoved
                // v4.26: playlist curation is strong but
                // bounded — ten playlists must not drown
                // every play/favourite signal.
                if (!capped) {
                    weight += minOf(playlists.size, 3) * 6.0
                }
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
                val aiLoved = entry != null && !capped &&
                    (song.isFavourite ||
                        (record?.keptChoice ?: record?.kept) == true ||
                        (record?.fullPlays ?: 0) > 0)
                if (aiLoved) weight += 10.0 * freshBoost(entry)
                // v4.23: explicit un-keep caps ALL positive
                // evidence (favourite/plays/recent/genre/
                // mood/titleWords/energy) at zero — v4.22
                // only stopped playlist/loved, so a favourite
                // un-kept song still taught +25 taste.
                // v4.43: user removal caps the same way;
                // the removal penalty below then makes the
                // net signal honestly negative.
                if (capped) weight = minOf(weight, 0.0)
                // v4.21: a repeatedly skipped song must teach
                // dislike, not positive taste. sorted() already
                // drops non-positive totals from the profile;
                // clamping to +0.1 erased the skip signal.
                if (song.uploader.isNotBlank()) {
                    addArtist(song.uploader, weight)
                }
                song.genre?.takeIf { it.isNotBlank() }?.let { genre ->
                    // v4.25: one canonical genre key —
                    // "Punjabi"/"punjabi"/Urdu spellings
                    // must not split the taste weight.
                    val key = genreKey(genre)
                    if (key.isNotEmpty()) {
                        genres[key] = (genres[key] ?: 0.0) + weight
                    }
                }
                addMoods(
                    listOf(
                        song.title, song.genre.orEmpty(),
                        song.album.orEmpty(),
                    ).joinToString(" "),
                    weight,
                )
                if (!capped) {
                    // v4.27: playlist mood is capped distinct
                    // evidence too; ten playlists carrying
                    // the same mood must not drown plays.
                    playlists.distinct().take(3)
                        .forEach { name ->
                            addMoods(name, 8.0)
                        }
                }
                // Measured tempo/energy is mood evidence too,
                // never invented when unmeasured.
                // v3.72: stale analysis does not teach taste.
                val energy = AutoDjFreshness.effectiveEnergy(
                    song.djBpm, song.djEnergy,
                    song.djAnalyzedAt, nowMs,
                )
                val bpm = AutoDjFreshness.effectiveBpm(
                    song.djBpm, song.djAnalyzedAt, nowMs,
                )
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
            val libraryKeys = songs
                .filter { it.trashedAt == null }
                .map { it.videoId to it.category }
                .toSet()
            val trashedAtByKey = songs
                .filter { it.trashedAt != null }
                .associate {
                    (it.videoId to it.category) to
                        (it.trashedAt ?: 0L)
                }
            dedupedEntries.filter { it.category == category }.forEach { entry ->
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
                    freshBoost(
                        entry,
                        trashedAtByKey[
                            entry.videoId to category.name
                        ] ?: 0L,
                    )
                if (entry.artist.isNotBlank()) {
                    addArtist(entry.artist, -penalty)
                    val artistKey = AiGeminiIdeasPolicy
                        .canonicalSourceKey(entry.artist)
                    if (artistKey.isNotBlank()) {
                        artistDeleteCounts[artistKey] =
                            (artistDeleteCounts[artistKey] ?: 0) + 1
                    }
                }
                moodsIn(entry.title).forEach { mood ->
                    moods[mood] = (moods[mood] ?: 0.0) - penalty
                    dislikedMoods += mood
                }
            }
            // v4.10: threshold, not one-delete-forever.
            // Artists map is already canonical (v4.24).
            val netWeightByArtistKey = artists
            artistDeleteCounts.forEach { (key, count) ->
                if (dislikedArtistBlocked(
                        count,
                        netWeightByArtistKey[key] ?: 0.0,
                    )
                ) {
                    dislikedArtists += key
                }
            }
            fun sorted(map: Map<String, Double>) =
                map.entries.filter { it.value > 0 }
                    .sortedByDescending { it.value }
                    .map { it.key to it.value }
            AiCategoryProfile(
                category = category,
                // v4.27: allocation follows positive taste
                // evidence, not mere AI/library bulk. An
                // unplayed AI download, a skipped song or
                // an explicitly un-kept song cannot make
                // its own category claim more of the five.
                weight = inCategory.sumOf { song ->
                    val record = recordByKey[
                        song.videoId to category
                    ] ?: legacyRecordById[song.videoId]?.takeIf {
                        legacyOwnerById[song.videoId] ==
                            category
                    }
                    val entry = entryByKey[
                        song.videoId to category
                    ]
                    val playlists = playlistNamesBySongId[
                        song.id
                    ].orEmpty().distinct()
                    // v4.43: user-removed claims no
                    // allocation; cleanup-removed is
                    // housekeeping and its real favourite/
                    // playlist evidence still counts.
                    val positive = record?.keptChoice != false &&
                        !(entry?.status ==
                            AiSongStatus.REMOVED &&
                            entry.removedReason !=
                            AiSongEntry.REASON_CLEANUP) &&
                        (song.isFavourite ||
                            song.playCount > 0 ||
                            playlists.isNotEmpty() ||
                            record?.keptChoice == true ||
                            (record?.fullPlays ?: 0) > 0 ||
                            (record?.likedPlays ?: 0) > 0)
                    if (!positive) {
                        0.0
                    } else {
                        (songWeight(song) - 1.0).coerceAtLeast(0.0) +
                            legacyPlaylistBaseline(
                                song, playlists,
                            ) + AiRecordPolicy.signalWeight(record)
                                .coerceAtLeast(0.0) +
                            if (playlists.isNotEmpty()) 1.0 else 0.0
                    }
                },
                artists = sorted(artists).map { (key, weight) ->
                    (artistLabels[key] ?: key) to weight
                },
                genres = sorted(genres),
                moods = sorted(moods),
                titleWords = sorted(titleWords),
                dislikedArtists = dislikedArtists,
                dislikedMoods = dislikedMoods,
            )
        }
    }

    /**
     * Split today's five across categories by listening
     * weight (largest remainder). An empty library starts
     * with Songs only — never invents a Naat/Qawwali taste.
     */
    fun allocation(
        profiles: List<AiCategoryProfile>,
        total: Int = DAILY_LIMIT,
        epoch: Long = 0L,
    ): Map<ContentCategory, Int> {
        // v3.73 edge guard: a legacy/imported profile can
        // carry a non-finite or duplicate-category weight.
        // NaN/Infinity/negative weights never speak, duplicate
        // categories merge (never overwrite), and a zero or
        // negative total allocates nothing instead of a
        // negative daily count. Category stays its own.
        val safeTotal = total.coerceAtLeast(0)
        if (safeTotal == 0) return emptyMap()
        // Scale before merging/summing (v3.74): finite
        // weights at the 1e308 scale (e.g. 1.2e308 vs
        // 0.8e308, a true 3:2 split) overflowed the raw
        // sum to Infinity and fell back to Songs-only,
        // and duplicate 1e308 entries merged to Infinity
        // and vanished. Dividing every weight by the
        // largest one first keeps every scaled weight in
        // (0, 1], so merges and the sum can never
        // overflow, at any input scale; ratios — the only
        // thing allocation reads — are unchanged. Tiny
        // weights scale up the same way instead of
        // underflowing against a huge neighbour.
        val usable = profiles.filter {
            it.weight.isFinite() && it.weight > 0.0
        }
        if (usable.isEmpty()) {
            return mapOf(ContentCategory.SONGS to safeTotal)
        }
        val scale = usable.maxOf { it.weight }
        val merged = LinkedHashMap<ContentCategory, Double>()
        usable.forEach { profile ->
            val scaled = profile.weight / scale
            if (scaled.isFinite() && scaled > 0.0) {
                merged[profile.category] =
                    (merged[profile.category] ?: 0.0) + scaled
            }
        }
        val active = merged.entries
            .filter { it.value.isFinite() && it.value > 0.0 }
        if (active.isEmpty()) {
            return mapOf(ContentCategory.SONGS to safeTotal)
        }
        val sum = active.sumOf { it.value }
        if (!sum.isFinite() || sum <= 0.0) {
            return mapOf(ContentCategory.SONGS to safeTotal)
        }
        fun largestRemainder(
            cumulativeTotal: Int,
        ): Map<ContentCategory, Int> {
            // Share first, then scale by the total: the
            // share is in (0, 1], so this product cannot
            // overflow the way total * rawWeight could.
            val exact = active.map {
                it.key to cumulativeTotal * (it.value / sum)
            }
            val result = exact.associate {
                it.first to it.second.toInt()
            }.toMutableMap()
            var left = cumulativeTotal - result.values.sum()
            // Deterministic largest remainder: fraction
            // first, then category order, so equal weights
            // never depend on input order.
            exact.sortedWith(
                compareByDescending<
                    Pair<ContentCategory, Double>> {
                    it.second - it.second.toInt()
                }.thenBy { it.first.ordinal },
            ).forEach { (category, _) ->
                if (left > 0) {
                    result[category] =
                        (result[category] ?: 0) + 1
                    left--
                }
            }
            return result
        }
        // v4.26 deficit carry: a real small category
        // (90% Songs / 10% Naat) used to lose the 4.5/0.5
        // remainder tie every batch and starve forever.
        // Epoch N allocates the cumulative (N+1) batches
        // minus the cumulative N, so the owed seat lands
        // in a later batch. Zero-weight categories still
        // get zero; no taste is invented.
        val safeEpoch = epoch.coerceIn(0L, 10_000L).toInt()
        if (safeEpoch == 0) {
            return largestRemainder(safeTotal)
                .filterValues { it > 0 }
        }
        val before = largestRemainder(safeTotal * safeEpoch)
        val after = largestRemainder(
            safeTotal * (safeEpoch + 1),
        )
        return ContentCategory.entries.mapNotNull { category ->
            val count = (after[category] ?: 0) -
                (before[category] ?: 0)
            if (count > 0) category to count else null
        }.toMap().ifEmpty {
            largestRemainder(safeTotal)
                .filterValues { it > 0 }
        }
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
        // Query validation (v3.70 Boundary, v3.71 unknown):
        // bounded, no links, and the query itself must
        // carry explicit evidence of this category — a
        // Gemini "naat sharif" query can never drive a
        // Songs Try More (or the reverse), and an unknown
        // query is never read as Songs. Anything doubtful
        // falls back to the local query.
        if (candidate.length !in 3..120 ||
            candidate.split(" ").size > 12 ||
            candidate.contains("http", ignoreCase = true) ||
            candidate.contains("www.", ignoreCase = true) ||
            ContentCategoryClassifier.classifyForAi(candidate) !=
            profile.category
        ) {
            return local
        }
        val mood = profile.moods.firstOrNull()?.first
        val artist = profile.artists.firstOrNull()?.first
        // v4.27: token/alias evidence, never substring —
        // "saddle" does not carry sad, and دل carries
        // romantic just as dil does.
        val carriesMood = mood == null ||
            mood in moodsIn(candidate)
        val carriesArtist = artist != null &&
            AiGeminiIdeasPolicy.tokenBoundaryContains(
                AiGeminiIdeasPolicy.normalizeKey(candidate),
                AiGeminiIdeasPolicy.normalizeKey(artist),
            )
        return if (carriesMood || carriesArtist) {
            candidate
        } else {
            local
        }
    }

    /** One recording already owned/brought, for fingerprinting. */
    data class OwnedFingerprint(
        val title: String,
        val artist: String,
        val durationSec: Long,
    )

    /**
     * Duration/live gate (v3.71): unknown length, shorts
     * and clips under a minute, over-long uploads for the
     * category, and explicit live streams never auto-pick.
     * A live RECORDING of a normal-length track still can.
     */
    fun passesDurationLiveGate(
        result: SearchResult,
        category: ContentCategory,
    ): Boolean {
        val maxSec = when (category) {
            ContentCategory.SONGS -> 15L * 60L
            ContentCategory.NAAT -> 20L * 60L
            ContentCategory.QAWWALI -> 30L * 60L
        }
        if (result.durationSec < 60L ||
            result.durationSec > maxSec
        ) {
            return false
        }
        val title = result.title.lowercase()
        return listOf(
            "#shorts", "live stream", "livestream",
            "live now", "🔴", "24/7", "non stop",
            "nonstop", "jukebox",
        ).none { it in title }
    }

    /**
     * Artist soft cap (v3.71): in one batch of [batchLimit]
     * at most 2 picks per artist lead the list; extra
     * same-artist candidates stay behind as backfill, so
     * diversity never costs a filled batch.
     */
    const val MAX_PER_ARTIST_IN_BATCH = 2

    fun rankCandidates(
        candidates: List<SearchResult>,
        profile: AiCategoryProfile,
        excludedIds: Set<String>,
        tombstones: List<AiTombstone> = emptyList(),
        mutedSources: Set<String> = emptySet(),
        batchLimit: Int = 0,
        owned: List<OwnedFingerprint> = emptyList(),
        relaxed: Boolean = false,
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
            artistWeights.entries.firstOrNull { entry ->
                val likedKey = AiGeminiIdeasPolicy
                    .canonicalSourceKey(entry.key)
                // v4.11: blank uploader is not evidence; an
                // unknown candidate needs a real artist hit.
                AiGeminiIdeasPolicy.artistEvidenceMatch(
                    likedKey,
                    AiGeminiIdeasPolicy
                        .canonicalSourceKey(result.artist),
                ) || AiGeminiIdeasPolicy.tokenBoundaryContains(
                    AiGeminiIdeasPolicy
                        .normalizeKey(result.title),
                    likedKey,
                )
            }?.value ?: 0.0
        fun moodMatch(result: SearchResult): Double =
            moodsIn("${result.title} ${result.artist}")
                .sumOf { moodWeights[it] ?: 0.0 }
        fun wordMatch(result: SearchResult): Double =
            titleWordsIn(result.title)
                .sumOf { wordWeights[it] ?: 0.0 }
        // One genre helper for score AND the mood
        // gate (v4.53 Extra): token-boundary match on
        // the canonical key — genre "pop" must not
        // score (or admit) on the word "popular".
        fun genreMatch(result: SearchResult): Double =
            genreWeights.entries.firstOrNull {
                AiGeminiIdeasPolicy.tokenBoundaryContains(
                    AiGeminiIdeasPolicy.normalizeKey(
                        result.title,
                    ),
                    AiGeminiIdeasPolicy.normalizeKey(it.key),
                )
            }?.value ?: 0.0
        fun score(result: SearchResult): Double {
            var value = artistMatch(result) +
                moodMatch(result) * 2.0 +
                wordMatch(result) +
                genreMatch(result)
            val minutes = result.durationSec / 60.0
            value += when {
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
        val ranked = candidates
            .filter { result ->
                if (result.videoId.isBlank() ||
                    result.videoId in excludedIds
                ) {
                    return@filter false
                }
                // Category truth (v3.71 unknown-aware): an
                // explicit other category never enters this
                // section; unknown (no explicit evidence,
                // never Songs by default) enters only with
                // category-scoped taste evidence — a liked
                // artist of THIS category. Mood-only unknown
                // candidates go to Review instead.
                // v4.53 Core 5: conflicting Naat +
                // Qawwali evidence is unknown AND
                // unrankable — no liked artist, mood,
                // word or relaxed pass auto-files it
                // into either section; Review (taste
                // match) is its only door.
                if (ContentCategoryClassifier
                        .hasConflictingStrongEvidence(
                            result.title, result.artist,
                        )
                ) {
                    return@filter false
                }
                val detected = ContentCategoryClassifier
                    .classifyForAiUnambiguous(
                        result.title, result.artist,
                    )
                // Relaxed second pass (v3.82, gate sakht
                // zero nahi): unknown category may enter
                // with mood/word evidence too; an explicit
                // OTHER category still never mixes in.
                // Genre alone never admits an unknown
                // (v4.53 Extra) — it only satisfies the
                // mood gate below for an explicit
                // correct-category candidate.
                if (detected != profile.category &&
                    !(detected == null &&
                        (artistMatch(result) > 0.0 ||
                            (relaxed &&
                                (moodMatch(result) > 0.0 ||
                                    wordMatch(result) > 0.0))))
                ) {
                    return@filter false
                }
                if (!passesDurationLiveGate(
                        result, profile.category,
                    )
                ) {
                    return@filter false
                }
                // Fingerprint (v3.71): the same recording
                // already in this section's library/AI
                // record never re-downloads as a re-upload.
                if (owned.any { item ->
                        AiGeminiIdeasPolicy.sameOwnedVariant(
                            result.title, result.artist,
                            result.durationSec,
                            item.title, item.artist,
                            item.durationSec,
                        )
                    }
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
                        unknownAllowed = detected == null,
                    ) != null
                ) {
                    return@filter false
                }
                // Deleted/removed style never returns.
                if (profile.dislikedArtists.any { disliked ->
                        // v4.12: title evidence counts too —
                        // a blocked artist re-uploaded by an
                        // unknown channel ("Artist - song")
                        // must not return; blank uploader
                        // alone proves nothing either way.
                        val dislikedKey = AiGeminiIdeasPolicy
                            .canonicalSourceKey(disliked)
                        AiGeminiIdeasPolicy
                            .artistEvidenceMatch(
                                dislikedKey,
                                AiGeminiIdeasPolicy
                                    .canonicalSourceKey(
                                        result.artist,
                                    ),
                            ) || AiGeminiIdeasPolicy
                            .tokenBoundaryContains(
                                AiGeminiIdeasPolicy
                                    .normalizeKey(result.title),
                                dislikedKey,
                            )
                    }
                ) {
                    return@filter false
                }
                val candidateMoods = moodsIn(
                    "${result.title} ${result.artist}",
                )
                // v4.28: a deleted mood is vetoed unless
                // taste for it is strongly positive; one
                // old liked song no longer resurrects it.
                if (candidateMoods.any {
                        it in profile.dislikedMoods &&
                            (moodWeights[it] ?: 0.0) <= 2.0
                    }
                ) {
                    return@filter false
                }
                // Mood gate: with strong taste evidence, a
                // candidate matching no liked artist, mood,
                // genre or liked-title word is a guess — skip
                // it, do not download it. Genre counts
                // here (v4.53 Extra, score already counted
                // it) ONLY for an explicit correct-category
                // candidate; an unknown admitted by artist
                // evidence still needs artist/mood/word, and
                // the disliked vetoes above stay first.
                if (strongTaste && !relaxed &&
                    artistMatch(result) <= 0.0 &&
                    moodMatch(result) <= 0.0 &&
                    wordMatch(result) <= 0.0 &&
                    !(detected == profile.category &&
                        genreMatch(result) > 0.0)
                ) {
                    return@filter false
                }
                true
            }
            .distinctBy { it.videoId }
            .sortedByDescending { score(it) }
        // Fingerprint dedupe inside the batch (v3.71):
        // keep the best-ranked copy of each recording.
        val deduped = mutableListOf<SearchResult>()
        for (result in ranked) {
            val duplicate = deduped.any { other ->
                AiGeminiIdeasPolicy.sameOwnedVariant(
                    result.title, result.artist,
                    result.durationSec,
                    other.title, other.artist,
                    other.durationSec,
                )
            }
            if (!duplicate) deduped += result
        }
        if (batchLimit <= 0) return deduped
        // Artist soft cap: first [batchLimit] picks hold
        // at most MAX_PER_ARTIST_IN_BATCH per artist; the
        // rest follow in score order as backfill.
        val lead = mutableListOf<SearchResult>()
        val overflow = mutableListOf<SearchResult>()
        val perArtist = mutableMapOf<String, Int>()
        for (result in deduped) {
            val key = AiGeminiIdeasPolicy
                .canonicalSourceKey(result.artist)
                .ifBlank { result.videoId }
            val count = perArtist[key] ?: 0
            if (lead.size < batchLimit &&
                count < MAX_PER_ARTIST_IN_BATCH
            ) {
                lead += result
                perArtist[key] = count + 1
            } else {
                overflow += result
            }
        }
        // Soft cap orders picks, never truncates a short
        // batch (v4.09): same-artist overflow backfills.
        return lead + overflow
    }

    /**
     * Aggregate style only for Gemini (v4.14): category
     * counts plus generic mood/genre words. Artist names
     * are taste and never leave the phone, like titles and
     * ids; local ranking still uses them on-device.
     */
    fun summaryForGemini(
        profiles: List<AiCategoryProfile>,
        totals: AiRecordTotals? = null,
        allocatedCategories: Set<ContentCategory>? = null,
    ): String {
        // Aggregate only (v3.71, names out v4.14): generic
        // mood/genre words are sanitised (no links/control/
        // instruction punctuation from remote metadata) and
        // capped; artist names, titles, ids, the library
        // list and the key never leave the phone.
        // v4.26: only categories receiving songs in this
        // batch send aggregate taste; a zero-allocation
        // section's mood/genre words stay on the phone.
        val base = profiles.filter {
            it.weight > 0 && (allocatedCategories == null ||
                it.category in allocatedCategories)
        }
            .joinToString("; ") { profile ->
                "${profile.category.name}: " +
                    "${profile.artists.size} artists, moods " +
                    AiAggregatePolicy.cleanNames(
                        profile.moods.map { it.first }, 3,
                    ).joinToString(", ").ifBlank { "unknown" } +
                    ", genres " +
                    AiAggregatePolicy.cleanGenres(
                        profile.genres.map { it.first }, 3,
                    ).joinToString(", ").ifBlank { "unknown" }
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
        allocatedCategories: Set<ContentCategory>? = null,
    ): String =
        """
        You write YouTube search queries for daily song discovery.
        Listener style by category (aggregate only): ${summaryForGemini(profiles, totals, allocatedCategories)}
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
     * Production day of an entry (v3.71): Try More rows
     * were stored as "yyyy-MM-dd+more", which the old
     * length-10 retry check could never match — a queued
     * Try More pick neither retried nor failed, ever.
     * The base day is the real calendar day it was made.
     */
    fun productionDay(day: String): String? {
        val base = day.removeSuffix("+more")
        if (base.length != 10) return null
        val valid = runCatching {
            java.time.LocalDate.parse(base)
        }.isSuccess
        return if (valid) base else null
    }

    /**
     * Queued picks a run may retry (v3.70 Boundary,
     * v3.71 production day): bounded attempts, a real
     * PAST production day only (never today, never a
     * future-dated row; yesterday's "day+more" extra
     * retries like any other past pick), and a forced
     * Try More run retries only its own category's own
     * Try-More extras — it never re-downloads another
     * section's or the daily batch's queued picks as a
     * side effect. The daily run retries every origin.
     */
    fun retryable(
        entries: List<AiSongEntry>,
        today: String,
        forcedCategory: ContentCategory?,
        /**
         * Exact-origin retry scope (v4.55 B): a weekly
         * run retries only its own weekly picks, never
         * the daily batch's queued songs as a side
         * effect. Null keeps the daily behaviour of
         * retrying every origin.
         */
        originFilter: String? = null,
    ): List<AiSongEntry> = entries.filter { entry ->
        val day = productionDay(entry.day)
        entry.status == AiSongStatus.QUEUED &&
            entry.attempts < MAX_ATTEMPTS &&
            day != null && day < today &&
            (originFilter == null ||
                entry.origin == originFilter) &&
            (forcedCategory == null ||
                (entry.category == forcedCategory &&
                    entry.origin == AiSongEntry.ORIGIN_MORE))
    }

    /**
     * Exhausted queued picks from a past production day
     * fail honestly (v3.71) instead of sitting QUEUED
     * forever, Try More rows included.
     */
    fun isExhausted(entry: AiSongEntry, today: String): Boolean {
        val day = productionDay(entry.day) ?: return false
        return entry.status == AiSongStatus.QUEUED &&
            day < today && entry.attempts >= MAX_ATTEMPTS
    }

    /**
     * User terminal cancel of an AI queue job
     * (v4.45, Core 7): which origin, if any, a
     * cancelled job may fail. Only a job the AI
     * itself queued ([AiJobOrigin] present) with
     * no manual ask counts — a manual copy of the
     * same song is the user's own job and its
     * cancel never fails the AI entry.
     */
    fun userCancelOrigin(
        aiOrigin: AiJobOrigin?,
        manualAsk: Boolean,
    ): AiJobOrigin? =
        aiOrigin?.takeIf { !manualAsk }

    /**
     * Fail exactly the QUEUED entries the user
     * cancelled in the queue (v4.45, Core 7):
     * status FAILED, cause cancelled, attempts
     * exhausted — so [retryable] never queues the
     * pick again and it does not come back. No
     * tombstone is written and no taste penalty
     * is recorded: cancelling a download is not
     * removing a song (AI Remove and the AI-off
     * bulk cancel keep their own paths and never
     * call this). DOWNLOADED / REMOVED / already
     * FAILED entries and every other category's
     * copy stay byte-identical.
     */
    fun markUserCancelled(
        entries: List<AiSongEntry>,
        origins: Set<AiJobOrigin>,
    ): List<AiSongEntry> {
        if (origins.isEmpty()) return entries
        return entries.map { entry ->
            val hit = entry.status ==
                AiSongStatus.QUEUED &&
                origins.any {
                    it.videoId == entry.videoId &&
                        it.category == entry.category
                }
            if (!hit) {
                entry
            } else {
                entry.copy(
                    status = AiSongStatus.FAILED,
                    attempts = maxOf(
                        entry.attempts, MAX_ATTEMPTS,
                    ),
                    failedReason =
                    AiSongEntry.FAILED_CANCELLED,
                )
            }
        }
    }

    /**
     * Publish gate (v4.50 Core 4): may this finished
     * AI download land in the library / public
     * folder? The caller re-reads [entries] and
     * [tombstones] fresh at publish time, so a
     * Remove/delete that landed while the song was
     * downloading still wins the race: a REMOVED
     * verdict for the exact (videoId, category)
     * pair, or a fresh tombstone matching the
     * downloaded title/artist or the entry's own
     * title/artist, blocks the publish — a deleted
     * song never lands or returns. A manual copy
     * ([manualAsk], or no AI origin at all) is the
     * user's own job and is never blocked here.
     */
    fun aiPublishBlocked(
        origin: AiJobOrigin?,
        manualAsk: Boolean,
        entries: List<AiSongEntry>,
        tombstones: List<AiTombstone>,
        title: String,
        artist: String,
        durationSec: Long,
    ): Boolean {
        if (origin == null || manualAsk) return false
        val entry = dedupeEntries(entries).firstOrNull {
            it.videoId == origin.videoId &&
                it.category == origin.category
        }
        if (entry?.status == AiSongStatus.REMOVED) {
            return true
        }
        if (AiGeminiIdeasPolicy.isTombstoned(
                title, artist, durationSec,
                tombstones, origin.category,
            )
        ) {
            return true
        }
        return entry != null &&
            AiGeminiIdeasPolicy.isTombstoned(
                entry.title, entry.artist,
                entry.durationSec, tombstones,
                origin.category,
            )
    }

    /**
     * Exact origins a tombstone write must cancel
     * (v4.50 Core 4): QUEUED entries in [category]
     * (every category when null) whose own
     * title/artist/duration a fresh tombstone now
     * blocks. Index delete and orphan backfill
     * write tombstones without a videoId; this is
     * how their exact queued/held/waiting/running
     * AI jobs are still found and cancelled.
     * REMOVED/FAILED/DOWNLOADED entries queue no
     * job and are never named here.
     */
    fun originsBlockedByTombstones(
        entries: List<AiSongEntry>,
        tombstones: List<AiTombstone>,
        category: ContentCategory? = null,
    ): Set<AiJobOrigin> = dedupeEntries(entries)
        .filter { entry ->
            entry.status == AiSongStatus.QUEUED &&
                (category == null ||
                    entry.category == category) &&
                AiGeminiIdeasPolicy.isTombstoned(
                    entry.title, entry.artist,
                    entry.durationSec, tombstones,
                    entry.category,
                )
        }
        .mapNotNull {
            AiJobOrigin.of(it.videoId, it.category)
        }
        .toSet()

    /**
     * Bounded fill (v3.70 Boundary): a batch that wants
     * [count] songs may try at most this many ranked
     * candidates, so failed starts backfill from the
     * ranked list instead of silently delivering fewer —
     * but never an unbounded download loop.
     */
    fun maxFillAttempts(count: Int): Int =
        (count.coerceAtLeast(0) * 2).coerceAtMost(count + 5)

    /** What one queue hand-off actually did (v3.71). */
    enum class QueueTruth {
        /** Accepted into the download queue. */
        QUEUED,

        /** Saved and held (Wi-Fi/budget/schedule/held). */
        WAITING,

        /** Duplicate check running; not queued yet. */
        CHECKING,

        /** Already in the queue; AI added nothing. */
        ALREADY,

        /** Not started / not saved; nothing was added. */
        NOT_ADDED,
    }

    /**
     * Queue outcome truth (v3.71): only QUEUED may ever
     * be reported as added/downloading. WAITING and
     * CHECKING fill a batch slot (so a later queueing
     * cannot overfill the five) but must be reported as
     * waiting/checking; ALREADY and NOT_ADDED fill
     * nothing and the batch backfills past them.
     */
    fun queueTruth(
        outcome: ShareDownloadOutcome,
    ): QueueTruth = when (outcome) {
        ShareDownloadOutcome.QUEUED -> QueueTruth.QUEUED
        ShareDownloadOutcome.WAITING_WIFI,
        ShareDownloadOutcome.WAITING_BUDGET,
        ShareDownloadOutcome.WAITING_SCHEDULE,
        ShareDownloadOutcome.HELD_SAVED,
        -> QueueTruth.WAITING
        ShareDownloadOutcome.CHECKING_DUPLICATE ->
            QueueTruth.CHECKING
        ShareDownloadOutcome.ALREADY_QUEUED ->
            QueueTruth.ALREADY
        ShareDownloadOutcome.PAUSED_NOT_SAVED,
        ShareDownloadOutcome.HELD_REFUSED_FULL,
        ShareDownloadOutcome.NOT_STARTED,
        -> QueueTruth.NOT_ADDED
    }

    fun fillsBatch(truth: QueueTruth): Boolean =
        truth == QueueTruth.QUEUED ||
            truth == QueueTruth.WAITING ||
            truth == QueueTruth.CHECKING

    /**
     * One auto batch claims a recording across every
     * category (v4.13): an unknown candidate liked in
     * two sections must never auto-download into both.
     * Manual intentional copies are untouched.
     */
    fun claimInBatch(truth: QueueTruth): Boolean =
        truth != QueueTruth.NOT_ADDED

    /**
     * Truthful batch status (v3.71), one grammar for the
     * daily run and Try More:
     * added_<n> / waiting_<n> / checking_<n> when uniform,
     * mixed_q<q>_w<w>_c<c> when mixed, already_queued
     * when every try was already queued, queue_refused_<n>
     * (v4.49 Enh 3) when the queue refused the tries it
     * was handed, no_candidates only when nothing
     * matched. A forced category appends _<CATEGORY>.
     * "added" is claimed only for songs the queue
     * actually accepted.
     */
    /** Search-failure backoff window (v3.75): 3 hours. */
    const val SEARCH_BACKOFF_MS = 30L * 60 * 1000

    /**
     * After a search failure the daily run rests (v3.75)
     * instead of re-spending Gemini/search on every app
     * open. Manual Try More is never gated by this.
     */
    fun searchBackoffActive(
        lastStatus: String,
        lastAttemptAtMs: Long,
        nowMs: Long,
    ): Boolean = ContentCategory.entries.none {
            lastStatus.endsWith("_" + it.name)
        } && !lastStatus.endsWith("_PODCAST") &&
        (lastStatus.startsWith("search_failed") ||
        lastStatus.startsWith("no_candidates") ||
        // v4.49 Enh 3: the queue refused every try —
        // rest the same way instead of re-spending
        // search on every app open.
        lastStatus.startsWith("queue_refused") ||
        lastStatus.startsWith("partial_") ||
        lastStatus.startsWith("already_queued")) &&
        lastAttemptAtMs > 0L &&
        nowMs - lastAttemptAtMs in 0 until SEARCH_BACKOFF_MS

    /** v4.09: no persisted AI entry, no download queue. */
    fun canQueueAfterEntrySave(saveOk: Boolean): Boolean =
        saveOk

    /** v4.28: settings truth re-read before every queue. */
    fun freshBatchBlock(
        enabled: Boolean,
        wifiOnly: Boolean,
        metered: Boolean,
    ): String? = when {
        !enabled -> "off"
        wifiOnly && metered -> "waiting_wifi"
        else -> null
    }

    /** v4.28: reset during a batch stops all queueing. */
    fun generationIntact(
        baselineGeneration: Long,
        currentGeneration: Long,
    ): Boolean = baselineGeneration == currentGeneration

    /** v4.28: entry must survive the merge to queue. */
    fun entryPresentAfterSave(
        entries: List<AiSongEntry>,
        entry: AiSongEntry,
    ): Boolean = entries.any {
        it.videoId == entry.videoId &&
            it.category == entry.category &&
            it.day == entry.day &&
            it.origin == entry.origin
    }

    /** v4.28: monotonic reset token, same-ms safe. */
    fun nextLearningGeneration(
        current: Long,
        nowMs: Long,
    ): Long = maxOf(nowMs, current + 1L)

    /**
     * Remove exactly the appended [entry] (last equal
     * occurrence), never older entries for the same song
     * (v4.14 save-failure rollback identity).
     */
    fun removeAppendedEntry(
        entries: List<AiSongEntry>,
        entry: AiSongEntry,
    ): List<AiSongEntry> {
        val index = entries.lastIndexOf(entry)
        if (index < 0) return entries
        return entries.filterIndexed { i, _ -> i != index }
    }

    /** Mark only the appended [entry] FAILED (v4.14). */
    fun failAppendedEntry(
        entries: List<AiSongEntry>,
        entry: AiSongEntry,
        failedReason: String =
            AiSongEntry.FAILED_QUEUE_REJECTED,
    ): List<AiSongEntry> {
        val index = entries.lastIndexOf(entry)
        if (index < 0) return entries
        return entries.mapIndexed { i, existing ->
            if (i == index) {
                existing.copy(
                    status = AiSongStatus.FAILED,
                    failedReason = AiSongEntry
                        .sanitizeFailedReason(
                            failedReason,
                            AiSongStatus.FAILED,
                        ),
                )
            } else {
                existing
            }
        }
    }

    /**
     * Failure-cause code a FAILED row may show (v4.37):
     * the saved code, or unknown for a legacy row. The
     * chosen-reason ([AiSongEntry.reason]) is never a
     * failure cause and is never returned here.
     */
    fun failedReasonCode(entry: AiSongEntry): String =
        AiSongEntry.sanitizeFailedReason(
            entry.failedReason, entry.status,
        ).ifBlank { AiSongEntry.FAILED_UNKNOWN }

    fun batchClockMayMark(
        saveOk: Boolean,
        markBatch: Boolean,
    ): Boolean = saveOk && markBatch

    /**
     * v4.25: a partial auto batch tops up only what is
     * still owed (partial_4_of_5 -> next run brings 1, not
     * a fresh 5 inside the same 2-3 hour window). Manual
     * Try More (extra > 0) never reads this.
     */
    /** Owed top-up encoded in a partial status, else 0. */
    fun owedFromStatus(
        lastStatus: String,
        batchSize: Int = BATCH_SIZE,
    ): Int {
        val match = Regex("partial_(\\d+)_of_(\\d+)")
            .matchEntire(lastStatus.trim()) ?: return 0
        val landed = match.groupValues[1].toIntOrNull()
            ?: return 0
        val of = match.groupValues[2].toIntOrNull()
            ?: return 0
        if (of <= 0 || of > batchSize || landed <= 0 ||
            landed >= of
        ) {
            return 0
        }
        return (of - landed).coerceIn(1, batchSize)
    }

    fun partialTopUpRemaining(
        lastStatus: String,
        batchSize: Int = BATCH_SIZE,
    ): Int = owedFromStatus(lastStatus, batchSize)
        .takeIf { it > 0 } ?: batchSize

    /** v4.06: partial batch keeps the 5-song duty alive. */
    fun batchComplete(
        landed: Int,
        already: Int,
        remaining: Int,
    ): Boolean = remaining <= 0 ||
        landed + already >= remaining

    fun batchStatus(
        queued: Int,
        waiting: Int,
        checking: Int,
        already: Int,
        forcedCategory: ContentCategory?,
        searchFailed: Boolean = false,
        // v4.49 Enh 3: tries the queue refused
        // (NOT_ADDED — paused/full/not started).
        notAdded: Int = 0,
    ): String {
        val suffix = forcedCategory?.let { "_${it.name}" }
            .orEmpty()
        val kinds = listOf(queued, waiting, checking)
            .count { it > 0 }
        return when {
            // v4.49 Enh 3: candidates WERE found and
            // the queue refused them — queue_refused
            // with the exact count, never the
            // no_candidates lie, and never dressed as
            // already_queued when some tries were
            // refused outright. With no refusals the
            // old order stands exactly as before.
            kinds == 0 && notAdded > 0 ->
                "queue_refused_$notAdded$suffix"
            kinds == 0 && already > 0 ->
                "already_queued$suffix"
            // Search failure is its own truth (v3.75),
            // never dressed as an empty result.
            kinds == 0 && searchFailed ->
                "search_failed$suffix"
            kinds == 0 -> "no_candidates$suffix"
            kinds > 1 ->
                "mixed_q${queued}_w${waiting}_c$checking$suffix"
            queued > 0 -> "added_$queued$suffix"
            waiting > 0 -> "waiting_$waiting$suffix"
            else -> "checking_$checking$suffix"
        }
    }

    /** Daily trigger/status snapshot for Settings/Home. */
    data class DailyStatus(
        val enabled: Boolean,
        val todayCount: Int,
        val remaining: Int,
        val lastRunDay: String,
        val lastStatus: String,
        /** A run now could still bring songs today. */
        val due: Boolean,
    )

    fun dailyStatus(
        enabled: Boolean,
        entries: List<AiSongEntry>,
        today: String,
        lastRunDay: String,
        lastStatus: String,
    ): DailyStatus {
        return DailyStatus(
            enabled = enabled,
            todayCount = dailyCountToday(entries, today),
            // No daily ceiling (v3.82): a batch is always
            // five more when due.
            remaining = BATCH_SIZE,
            lastRunDay = lastRunDay,
            lastStatus = lastStatus,
            due = enabled,
        )
    }

    /** AI songs queued/downloaded today, every origin. */
    fun dailyCountToday(entries: List<AiSongEntry>, day: String): Int =
        entries.filter {
            productionDay(it.day) == day &&
                (it.status == AiSongStatus.QUEUED ||
                    it.status == AiSongStatus.DOWNLOADED)
        }.distinctBy { it.videoId to it.category }.size
}

/**
 * Category-move migration for AI entries (v3.71): the
 * entry follows its song to the new section, so the AI
 * tag, hisaab and source score move with it and the old
 * section never reads the moved song as deleted.
 */
object AiEntryMovePolicy {

    private fun statusRank(status: AiSongStatus): Int =
        when (status) {
            AiSongStatus.DOWNLOADED -> 3
            AiSongStatus.QUEUED -> 2
            AiSongStatus.REMOVED -> 1
            AiSongStatus.FAILED -> 0
        }

    /**
     * Merge the moving entry with any entry already in
     * the target section: strongest status wins (a song
     * present in the new section is downloaded there,
     * never removed/failed), attempts take the max,
     * earliest day/addedAt and any real reason/source
     * are kept. One song, one entry, no double hisaab.
     */
    fun merge(
        moving: AiSongEntry,
        existing: AiSongEntry?,
        to: ContentCategory,
    ): AiSongEntry {
        if (existing == null) return moving.copy(category = to)
        val winner = if (
            statusRank(moving.status) >=
            statusRank(existing.status)
        ) {
            moving
        } else {
            existing
        }
        return winner.copy(
            category = to,
            attempts = maxOf(moving.attempts, existing.attempts),
            addedAtMs = minOf(
                moving.addedAtMs.takeIf { it > 0 }
                    ?: existing.addedAtMs,
                existing.addedAtMs.takeIf { it > 0 }
                    ?: moving.addedAtMs,
            ),
            day = listOf(moving.day, existing.day)
                .mapNotNull { AiSongsPolicy.productionDay(it) }
                .minOrNull() ?: winner.day,
            sourceQuery = winner.sourceQuery.ifBlank {
                listOf(moving, existing)
                    .firstOrNull { it.sourceQuery.isNotBlank() }
                    ?.sourceQuery.orEmpty()
            },
            durationSec = maxOf(
                moving.durationSec, existing.durationSec,
            ),
            reason = winner.reason.ifBlank {
                listOf(moving, existing)
                    .firstOrNull { it.reason.isNotBlank() }
                    ?.reason.orEmpty()
            },
            removedReason = if (
                winner.status == AiSongStatus.REMOVED
            ) {
                winner.removedReason
            } else {
                ""
            },
            failedReason = AiSongEntry.sanitizeFailedReason(
                winner.failedReason, winner.status,
            ),
        )
    }

    fun migrateCategory(
        entries: List<AiSongEntry>,
        videoId: String,
        from: ContentCategory,
        to: ContentCategory,
    ): List<AiSongEntry> {
        if (from == to || videoId.isBlank()) return entries
        val moving = entries.filter {
            it.videoId == videoId && it.category == from
        }
        if (moving.isEmpty()) return entries
        val existing = entries.firstOrNull {
            it.videoId == videoId && it.category == to
        }
        val rest = entries.filter {
            !(it.videoId == videoId &&
                (it.category == from || it.category == to))
        }
        val merged = moving.fold(existing) { acc, entry ->
            merge(entry, acc, to)
        }
        return rest + listOfNotNull(merged)
    }
}

/** AI entries + last-run status, phone-only (noBackupFilesDir). */
class AiSongsStore(private val context: Context) {

    private val dir = File(context.noBackupFilesDir, "ai")
    private val file: File get() = File(dir, "ai-songs.json")

    data class State(
        val entries: List<AiSongEntry> = emptyList(),
        val lastRunDay: String = "",
        val lastStatus: String = "",
        /** Last run attempt, epoch ms (v3.71 status). */
        val lastAttemptAtMs: Long = 0L,
        /** Last completed batch + its app version (v3.82). */
        val lastBatchAtMs: Long = 0L,
        val lastVersionCode: Long = 0L,
        /**
         * v4.26: songs still owed from a partial daily
         * batch, persisted separately so a Try More or
         * gate finish overwriting lastStatus can never
         * erase the top-up duty. Phone-only, no backup.
         */
        val owedTopUpCount: Int = 0,
        /**
         * v4.29: the owed duty by category, so a partial
         * 4 Songs + 1 Naat batch that landed the Songs
         * still owes the Naat — never a reallocated Song.
         * Empty with a positive [owedTopUpCount] is the
         * legacy count-only form, allocated by profile
         * once on the next daily run.
         */
        val owedAllocation: Map<ContentCategory, Int> =
            emptyMap(),
        /** Completed daily batches, for allocation carry. */
        val allocationEpoch: Long = 0L,
        /** Learning-reset generation (v4.27). */
        val learningGeneration: Long = 0L,
        /**
         * v4.55 B weekly duty, phone-only like the
         * rest of this store (noBackupFilesDir, never
         * in backup, never sent to Gemini): Monday
         * epochDay of the week whose weekly batch last
         * landed (complete or partial), the exact
         * category top-up still owed inside that week
         * (cap ten, sanitized separately), the weekly
         * run's own truthful status, and its own
         * attempt time for its own backoff. Reset
         * clears all four with the rest of the state.
         */
        val lastWeeklyWeekStart: Long = 0L,
        val weeklyOwedAllocation: Map<ContentCategory, Int> =
            emptyMap(),
        val weeklyStatus: String = "",
        val weeklyAttemptAtMs: Long = 0L,
    )

    fun load(): State = loadChecked() ?: State()

    /**
     * Like [load], but null when the store exists and
     * cannot be read (v4.42) — distinct from a
     * genuinely absent/empty store. Fail-closed
     * callers (the backup missing-download offer) must
     * use this: user-removed entries that cannot be
     * read are not "nothing removed".
     */
    fun loadChecked(): State? {
        val text = when (
            val outcome = AiVault.readOutcome(
                file, ::isValidSchema,
            )
        ) {
            is AiVault.ReadOutcome.Absent -> return State()
            is AiVault.ReadOutcome.Unreadable -> return null
            is AiVault.ReadOutcome.Text -> outcome.text
        }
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
                lastAttemptAtMs = root.optLong("lastAttemptAtMs")
                    .coerceAtLeast(0L),
                lastBatchAtMs = root.optLong("lastBatchAtMs")
                    .coerceAtLeast(0L),
                lastVersionCode = root.optLong("lastVersionCode")
                    .coerceAtLeast(0L),
                // Old state has no owed field: derive it
                // once from a partial status (v4.25 form).
                owedTopUpCount = if (
                    root.has("owedTopUpCount")
                ) {
                    root.optInt("owedTopUpCount")
                        .coerceIn(0, AiSongsPolicy.BATCH_SIZE)
                } else {
                    AiSongsPolicy.owedFromStatus(
                        root.optString("lastStatus"),
                    )
                },
                owedAllocation = AiSongsPolicy
                    .sanitizeOwedAllocation(
                        root.optJSONObject("owedAllocation")
                            ?.let { obj ->
                                ContentCategory.entries
                                    .mapNotNull { category ->
                                        if (obj.has(category.name)) {
                                            category to obj.optInt(
                                                category.name,
                                            )
                                        } else {
                                            null
                                        }
                                    }.toMap()
                            } ?: emptyMap(),
                    ),
                allocationEpoch = root.optLong("allocationEpoch")
                    .coerceIn(0L, 10_000L),
                learningGeneration = root.optLong(
                    "learningGeneration",
                ).coerceAtLeast(0L),
                // Old state has no weekly fields: the
                // duty simply has not run yet, and the
                // first weekly decision reads real
                // ledger history or waits honestly.
                lastWeeklyWeekStart = root.optLong(
                    "lastWeeklyWeekStart",
                ).coerceAtLeast(0L),
                weeklyOwedAllocation = AiSongsPolicy
                    .sanitizeWeeklyOwedAllocation(
                        root.optJSONObject(
                            "weeklyOwedAllocation",
                        )?.let { obj ->
                            ContentCategory.entries
                                .mapNotNull { category ->
                                    if (obj.has(category.name)) {
                                        category to obj.optInt(
                                            category.name,
                                        )
                                    } else {
                                        null
                                    }
                                }.toMap()
                        } ?: emptyMap(),
                    ),
                weeklyStatus = root.optString("weeklyStatus"),
                weeklyAttemptAtMs = root.optLong(
                    "weeklyAttemptAtMs",
                ).coerceAtLeast(0L),
            )
        }.getOrNull()
    }

    /**
     * Fail-closed save (v4.43): when the on-disk record
     * exists but cannot be read, a snapshot derived
     * from the empty fallback must never overwrite it —
     * removed entries in the unknown record would be
     * forgotten and could return. Only the explicit
     * Reset ([explicitReset], resetLearning) may write
     * over an unreadable store; the quarantined bytes
     * stay preserved either way.
     */
    fun save(
        state: State,
        explicitReset: Boolean = false,
    ): AiVault.WriteResult = AiVault.locked {
        if (!explicitReset && loadChecked() == null) {
            return@locked AiVault.storeUnreadable()
        }
        val root = JSONObject()
                .put(
                    "entries",
                    JSONArray().apply {
                        AiSongsPolicy.retainEntries(state.entries).forEach {
                            put(it.toJson())
                        }
                    },
                )
                .put("lastRunDay", state.lastRunDay)
                .put("lastStatus", state.lastStatus)
                .put("lastAttemptAtMs", state.lastAttemptAtMs)
                .put("lastBatchAtMs", state.lastBatchAtMs)
                .put("lastVersionCode", state.lastVersionCode)
                .put(
                    "owedTopUpCount",
                    AiSongsPolicy.sanitizeOwedAllocation(
                        state.owedAllocation,
                    ).values.sum().takeIf { it > 0 }
                        ?: state.owedTopUpCount.coerceIn(
                            0, AiSongsPolicy.BATCH_SIZE,
                        ),
                )
                .put(
                    "owedAllocation",
                    JSONObject().apply {
                        AiSongsPolicy.sanitizeOwedAllocation(
                            state.owedAllocation,
                        ).forEach { (category, count) ->
                            put(category.name, count)
                        }
                    },
                )
                .put(
                    "allocationEpoch",
                    state.allocationEpoch.coerceIn(0L, 10_000L),
                )
                .put(
                    "learningGeneration",
                    state.learningGeneration.coerceAtLeast(0L),
                )
                .put(
                    "lastWeeklyWeekStart",
                    state.lastWeeklyWeekStart.coerceAtLeast(0L),
                )
                .put(
                    "weeklyOwedAllocation",
                    JSONObject().apply {
                        AiSongsPolicy
                            .sanitizeWeeklyOwedAllocation(
                                state.weeklyOwedAllocation,
                            ).forEach { (category, count) ->
                                put(category.name, count)
                            }
                    },
                )
                .put("weeklyStatus", state.weeklyStatus)
                .put(
                    "weeklyAttemptAtMs",
                    state.weeklyAttemptAtMs.coerceAtLeast(0L),
                )
        AiVault.writeResult(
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
    fun upsert(entry: AiSongEntry): AiVault.WriteResult =
        AiVault.locked {
            // v4.43 fail-closed: unreadable record is
            // not an empty record to upsert into.
            val state = loadChecked()
                ?: return@locked AiVault.storeUnreadable()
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

    /**
     * Mark one entry's status (outcome-aware picks).
     * v4.37: a FAILED mark carries its cause code; any
     * other status clears it, so a re-queued or landed
     * row never keeps a stale failure cause.
     */
    fun setStatus(
        videoId: String,
        status: AiSongStatus,
        category: ContentCategory? = null,
        failedReason: String? = null,
    ) {
        AiVault.locked {
            val state = loadChecked() ?: return@locked
            save(
                state.copy(
                    entries = state.entries.map {
                        if (it.videoId == videoId &&
                            (category == null ||
                                it.category == category)
                        ) {
                            it.copy(
                                status = status,
                                failedReason = AiSongEntry
                                    .sanitizeFailedReason(
                                        failedReason
                                            ?: it.failedReason,
                                        status,
                                    ),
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
     * User cancelled these AI jobs in the download
     * queue (v4.45, Core 7): fail their QUEUED
     * entries terminally (attempts exhausted,
     * cause cancelled) so AI never re-queues them.
     * Deliberately NO tombstone and NO taste
     * penalty — that verdict belongs to AI Remove
     * alone. Fail-closed on an unreadable record;
     * returns entries really changed.
     */
    fun markUserCancelled(
        origins: Set<AiJobOrigin>,
    ): Int = AiVault.locked {
        if (origins.isEmpty()) return@locked 0
        val state = loadChecked() ?: return@locked 0
        val next = AiSongsPolicy.markUserCancelled(
            state.entries, origins,
        )
        if (next == state.entries) return@locked 0
        val changed = next.zip(state.entries)
            .count { (after, before) -> after != before }
        if (save(state.copy(entries = next)).ok) {
            changed
        } else {
            0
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
    ): Boolean {
        return AiVault.locked {
            // v4.43: removing from an unreadable record
            // cannot claim success — the tombstone write
            // below would land, but the REMOVED verdict
            // could not, and the unknown entries would
            // be overwritten by the empty fallback.
            val state = loadChecked()
                ?: return@locked false
            val entry = state.entries.firstOrNull {
                it.videoId == videoId &&
                    (category == null || it.category == category)
            }
            // v4.19: tombstone must persist before the row
            // claims REMOVED, or deleted style can return.
            if (entry != null && !AiGeminiIdeasStore(context)
                    .addTombstone(
                        AiGeminiIdeasPolicy.tombstoneFor(
                            entry.title, entry.artist,
                            entry.durationSec, entry.category,
                        ),
                    ).ok
            ) {
                return@locked false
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
                                removedAtMs =
                                System.currentTimeMillis(),
                            )
                        } else {
                            it
                        }
                    },
                ),
            ).ok
        }
    }

    /**
     * 14-day cleanup removal (v3.69): its own reason — no
     * tombstone, no source-delete, no taste penalty. The
     * library file is untouched, exactly as before.
     */
    /**
     * Returns false when nothing was cleaned (v4.29):
     * the fresh deduped verdict is a user removal, the
     * pair is unknown, or the save failed. Cleanup must
     * never overwrite Chief's own removal verdict with
     * a cleanup reason, whatever a stale row claimed.
     */
    fun removeCleanup(
        videoId: String,
        category: ContentCategory? = null,
    ): Boolean = AiVault.locked {
        val state = loadChecked() ?: return@locked false
        val verdicts = AiSongsPolicy.dedupeEntries(
            state.entries,
        ).filter {
            it.videoId == videoId &&
                (category == null || it.category == category)
        }
        if (verdicts.isEmpty()) return@locked false
        val protectedPairs = verdicts.filter {
            it.status == AiSongStatus.REMOVED &&
                it.removedReason == AiSongEntry.REASON_USER
        }.map { it.videoId to it.category }.toSet()
        val cleanable = verdicts.filter {
            (it.videoId to it.category) !in protectedPairs
        }
        if (cleanable.isEmpty()) return@locked false
        val cleanablePairs = cleanable
            .map { it.videoId to it.category }.toSet()
        save(
            state.copy(
                entries = state.entries.map {
                    if ((it.videoId to it.category) in
                        cleanablePairs
                    ) {
                        it.copy(
                            status = AiSongStatus.REMOVED,
                            removedReason =
                            AiSongEntry.REASON_CLEANUP,
                            removedAtMs =
                            System.currentTimeMillis(),
                        )
                    } else {
                        it
                    }
                },
            ),
        ).ok
    }

    /** Category move hook (v3.71); see policy above. */
    fun migrateCategory(
        videoId: String,
        from: ContentCategory,
        to: ContentCategory,
    ) {
        if (from == to || videoId.isBlank()) return
        AiVault.locked {
            val state = loadChecked() ?: return@locked
            val moved = AiEntryMovePolicy.migrateCategory(
                state.entries, videoId, from, to,
            )
            if (moved != state.entries) {
                save(state.copy(entries = moved))
            }
        }
    }

    fun resetLearning(): Boolean {
        val ideasOk = AiGeminiIdeasStore(context).reset()
        // v4.27: a generation marker lets a batch that
        // started before the reset see it and refuse to
        // resurrect the old entries on its next save.
        // v4.28: monotonic token + honest result.
        val saved = AiVault.locked {
            // Explicit Reset is the one door past an
            // unreadable store (v4.43): the user asked
            // to forget, quarantine bytes stay preserved.
            save(
                State(
                    learningGeneration =
                        AiSongsPolicy.nextLearningGeneration(
                            loadChecked()
                                ?.learningGeneration ?: 0L,
                            System.currentTimeMillis(),
                        ),
                ),
                explicitReset = true,
            )
        }
        return ideasOk && saved.ok
    }

    /**
     * Save a batch snapshot without overwriting verdicts
     * the user made while it ran (v4.27). Fresh state is
     * reloaded under the vault lock and merged entry by
     * entry; see [AiSongsPolicy.mergeBatchState].
     */
    fun saveBatch(
        baseline: State,
        batch: State,
    ): AiVault.WriteResult = AiVault.locked {
        // v4.43: merging a batch into an unreadable
        // record would resurrect removed songs the
        // unknown record still holds. Refuse whole.
        val fresh = loadChecked()
            ?: return@locked AiVault.storeUnreadable()
        save(
            AiSongsPolicy.mergeBatchState(
                baseline, fresh, batch,
            ),
        )
    }

    companion object {
        /** Schema check (v3.70): entries array, string meta. */
        internal fun isValidSchema(text: String): Boolean {
            val root = runCatching { JSONObject(text) }
                .getOrNull() ?: return false
            if (root.optJSONArray("entries") == null) {
                return false
            }
            if (listOf(
                    "lastAttemptAtMs", "lastBatchAtMs",
                    "lastVersionCode", "owedTopUpCount",
                    "allocationEpoch", "learningGeneration",
                    "lastWeeklyWeekStart", "weeklyAttemptAtMs",
                ).any {
                    root.has(it) && !root.isNull(it) &&
                        root.opt(it) !is Number
                }
            ) {
                return false
            }
            for (field in listOf(
                "owedAllocation", "weeklyOwedAllocation",
            )) {
                if (root.has(field) && !root.isNull(field)) {
                    val obj = root.optJSONObject(field)
                        ?: return false
                    val keys = obj.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        if (ContentCategory.parseStrict(key) ==
                            null || obj.opt(key) !is Number
                        ) {
                            return false
                        }
                    }
                }
            }
            return listOf(
                "lastRunDay", "lastStatus", "weeklyStatus",
            ).all {
                !root.has(it) || root.isNull(it) ||
                    root.opt(it) is String
            }
        }

    }
}

/**
 * Where one AI batch request stands (v4.41): queued
 * behind a batch already running, or running itself.
 * The Try More button used to say "Finding 5 more…"
 * for both, which was a lie while it waited its turn
 * behind the daily batch.
 */
enum class AiBatchPhase { QUEUED, RUNNING }

/**
 * One batch at a time, truthfully labelled (v4.41).
 * A request that arrives while a batch runs reports
 * [AiBatchPhase.QUEUED] and waits its turn — the
 * running job is never preempted or cancelled for a
 * newer tap. Cancelling while queued throws
 * [CancellationException] and the block never runs.
 */
class AiBatchGate {
    private val mutex = Mutex()

    suspend fun <T> run(
        onPhase: (AiBatchPhase) -> Unit = {},
        block: suspend () -> T,
    ): T {
        if (!mutex.tryLock()) {
            onPhase(AiBatchPhase.QUEUED)
            mutex.lock()
        }
        try {
            onPhase(AiBatchPhase.RUNNING)
            return block()
        } finally {
            mutex.unlock()
        }
    }
}

object AiDailySongsManager {

    private val gate = AiBatchGate()

    /**
     * One bounded run: retry yesterday's queued picks (max
     * attempts), then fill today up to five. Safe to call on
     * app open and from WorkManager; the mutex + daily count
     * make double runs harmless.
     */
    suspend fun runIfDue(
        app: MusicApp,
        force: Boolean = false,
        onPhase: (AiBatchPhase) -> Unit = {},
    ): String = runBatch(
        app, extra = 0, forcedCategory = null, force = force,
        // Auto kind (v4.55 B): the 2-hour worker and
        // app-open check serve whichever duty is due —
        // weekly first when both are due, because the
        // weekly duty expires at week rollover while
        // the daily duty only waits for the next
        // trigger. One trigger, one batch, always.
        // A forced retry stays the daily batch the
        // user asked for.
        kind = null,
        onPhase = onPhase,
    )

    private fun currentVersionCode(app: MusicApp): Long =
        runCatching {
            val info = app.packageManager.getPackageInfo(
                app.packageName, 0,
            )
            if (android.os.Build.VERSION.SDK_INT >=
                android.os.Build.VERSION_CODES.P
            ) {
                info.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                info.versionCode.toLong()
            }
        }.getOrDefault(0L)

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
        onPhase: (AiBatchPhase) -> Unit = {},
    ): String = runBatch(
        app, extra = DAILY_LIMIT, forcedCategory = category,
        kind = AiBatchKind.MORE,
        onPhase = onPhase,
    )

    private suspend fun runBatch(
        app: MusicApp,
        extra: Int,
        forcedCategory: ContentCategory?,
        force: Boolean = false,
        kind: AiBatchKind? = null,
        onPhase: (AiBatchPhase) -> Unit = {},
    ): String = gate.run(onPhase) {
        runBatchLocked(app, extra, forcedCategory, force, kind)
    }

    private suspend fun runBatchLocked(
        app: MusicApp,
        extra: Int,
        forcedCategory: ContentCategory?,
        force: Boolean = false,
        requestedKind: AiBatchKind? = null,
    ): String {
            val settings = app.settings
            val store = AiSongsStore(app)
            // Fail-closed (v4.43): an unreadable AI
            // record (entries, tombstones or play
            // record) is not an empty one. Running on
            // the empty fallback could re-download a
            // song Chief removed, so the batch stops
            // before any side effect and says why;
            // only explicit Reset clears the store.
            var state = store.loadChecked()
                ?: return "store_unreadable"
            if (AiGeminiIdeasStore(app).loadChecked() ==
                null ||
                AiRecordStore(app).loadChecked() == null
            ) {
                return "store_unreadable"
            }
            var baseline = state
            // Fresh generation, fail-closed: unreadable
            // mid-batch reads as a changed generation,
            // never as the baseline's own value.
            fun generationIntactNow(): Boolean =
                AiSongsPolicy.generationIntact(
                    baseline.learningGeneration,
                    store.loadChecked()
                        ?.learningGeneration ?: -1L,
                )
            fun saveBatch(): Boolean {
                val result = store.saveBatch(baseline, state)
                if (result.ok) {
                    state = store.load()
                    baseline = state
                }
                return result.ok
            }
            val today = PodcastAiPolicy.today()
            val todayEpochDay = runCatching {
                java.time.LocalDate.parse(today).toEpochDay()
            }.getOrDefault(0L)
            // Side-effect boundary (v3.70): only a daily
            // run that actually ran marks lastRunDay. A
            // forced Try More, or a gate failure (off /
            // Wi-Fi / storage / engine), never makes the
            // daily batch look done for today.
            val versionCode = currentVersionCode(app)
            // Duty decision (v4.55 B): one trigger, one
            // batch. Weekly first when both duties are
            // due (its duty expires at week rollover,
            // the daily duty only waits); a weekly duty
            // resting in its own backoff lets the daily
            // batch run, and a daily backoff never rests
            // the weekly duty. A forced retry is the
            // daily batch the user asked for.
            val dailyDue = AiSongsPolicy.batchDue(
                state.lastBatchAtMs,
                state.lastVersionCode,
                versionCode,
                System.currentTimeMillis(),
                force = force,
            )
            var ledgerRecords: List<ListeningDailyRecord> =
                emptyList()
            var weeklyDecision: AiSongsPolicy.WeeklyDecision? =
                null
            fun readWeeklyDecision():
                AiSongsPolicy.WeeklyDecision {
                // Phone-only ledger; unreadable/empty
                // reads as no history, never a guess.
                ledgerRecords = runCatching {
                    ListeningLedgerStore(app).records()
                }.getOrDefault(emptyList())
                return AiSongsPolicy.weeklyDecision(
                    state.lastWeeklyWeekStart,
                    state.weeklyOwedAllocation,
                    ledgerRecords,
                    todayEpochDay,
                ).also { weeklyDecision = it }
            }
            val kind: AiBatchKind = when {
                requestedKind != null -> requestedKind
                force -> AiBatchKind.DAILY
                else -> {
                    val decision = readWeeklyDecision()
                    // Truth on record (v4.55 B): no real
                    // last-7-days history is
                    // waiting_history, and an expired
                    // owed duty from an old week is
                    // cleared, never carried into a
                    // fresh week — recorded even when
                    // the daily batch runs this trigger.
                    if (decision.waitingHistory &&
                        (state.weeklyStatus !=
                            "waiting_history" ||
                            state.weeklyOwedAllocation
                                .isNotEmpty())
                    ) {
                        state = state.copy(
                            weeklyStatus = "waiting_history",
                            weeklyOwedAllocation = emptyMap(),
                        )
                        saveBatch()
                    }
                    val weeklyResting =
                        AiSongsPolicy.weeklyBackoffActive(
                            state.weeklyStatus,
                            state.weeklyAttemptAtMs,
                            System.currentTimeMillis(),
                        )
                    when {
                        decision.due && !weeklyResting ->
                            AiBatchKind.WEEKLY
                        dailyDue -> AiBatchKind.DAILY
                        decision.due -> AiBatchKind.WEEKLY
                        else -> return "waiting_next_batch"
                    }
                }
            }
            if (kind == AiBatchKind.WEEKLY &&
                weeklyDecision == null
            ) {
                readWeeklyDecision()
            }
            fun finish(
                status: String,
                markDay: Boolean = false,
                markBatch: Boolean = false,
                owedTopUpCount: Int? = null,
                owedAllocation: Map<ContentCategory, Int>? =
                    null,
                advanceAllocationEpoch: Boolean = false,
                weeklyOwedAllocation:
                    Map<ContentCategory, Int>? = null,
                weeklyWeekStart: Long? = null,
            ): Boolean {
                val nowMs = System.currentTimeMillis()
                state = state.copy(
                    lastRunDay = if (markDay &&
                        kind == AiBatchKind.DAILY
                    ) {
                        today
                    } else {
                        state.lastRunDay
                    },
                    // v4.55 B: a weekly finish writes its
                    // own weeklyStatus only — the daily
                    // status, attempt/backoff, 2-hour
                    // clock, owed duty and allocation
                    // epoch are preserved byte for byte.
                    lastStatus = if (
                        kind == AiBatchKind.WEEKLY
                    ) {
                        state.lastStatus
                    } else {
                        status
                    },
                    // v4.07: a forced Try More never eats the
                    // daily/update 5-song duty clock, and its
                    // failure never starts the daily backoff.
                    lastAttemptAtMs = if (
                        kind == AiBatchKind.DAILY
                    ) {
                        nowMs
                    } else {
                        state.lastAttemptAtMs
                    },
                    lastBatchAtMs = if (markBatch &&
                        kind == AiBatchKind.DAILY
                    ) {
                        nowMs
                    } else {
                        state.lastBatchAtMs
                    },
                    lastVersionCode = if (markBatch &&
                        kind == AiBatchKind.DAILY
                    ) {
                        versionCode
                    } else {
                        state.lastVersionCode
                    },
                    // v4.26: gate/Try More finishes preserve
                    // the owed top-up and allocation epoch;
                    // only a daily result may change them.
                    owedTopUpCount = if (
                        kind == AiBatchKind.DAILY &&
                        owedAllocation != null
                    ) {
                        AiSongsPolicy.sanitizeOwedAllocation(
                            owedAllocation,
                        ).values.sum()
                    } else if (
                        kind == AiBatchKind.DAILY &&
                        owedTopUpCount != null
                    ) {
                        owedTopUpCount.coerceIn(
                            0, AiSongsPolicy.BATCH_SIZE,
                        )
                    } else {
                        state.owedTopUpCount
                    },
                    // v4.29: Try More never consumes or
                    // erases the owed duty; gate finishes
                    // (null) preserve it exactly.
                    owedAllocation = if (
                        kind == AiBatchKind.DAILY &&
                        owedAllocation != null
                    ) {
                        AiSongsPolicy.sanitizeOwedAllocation(
                            owedAllocation,
                        )
                    } else {
                        state.owedAllocation
                    },
                    allocationEpoch = if (
                        kind == AiBatchKind.DAILY &&
                        advanceAllocationEpoch
                    ) {
                        (state.allocationEpoch + 1L)
                            .coerceAtMost(10_000L)
                    } else {
                        state.allocationEpoch
                    },
                    // Weekly fields move only on the
                    // weekly path (v4.55 B); gate
                    // finishes pass null and preserve a
                    // top-up duty exactly.
                    lastWeeklyWeekStart = if (
                        kind == AiBatchKind.WEEKLY &&
                        weeklyWeekStart != null
                    ) {
                        weeklyWeekStart
                    } else {
                        state.lastWeeklyWeekStart
                    },
                    weeklyOwedAllocation = if (
                        kind == AiBatchKind.WEEKLY &&
                        weeklyOwedAllocation != null
                    ) {
                        AiSongsPolicy
                            .sanitizeWeeklyOwedAllocation(
                                weeklyOwedAllocation,
                            )
                    } else {
                        state.weeklyOwedAllocation
                    },
                    weeklyStatus = if (
                        kind == AiBatchKind.WEEKLY
                    ) {
                        status
                    } else {
                        state.weeklyStatus
                    },
                    weeklyAttemptAtMs = if (
                        kind == AiBatchKind.WEEKLY
                    ) {
                        nowMs
                    } else {
                        state.weeklyAttemptAtMs
                    },
                )
                return saveBatch()
            }
            // Gate finishes on a fresh weekly duty clear
            // any expired owed allocation from an old
            // week; a same-week top-up duty is preserved
            // exactly until it can run (v4.55 B).
            val gateWeeklyOwed:
                Map<ContentCategory, Int>? =
                if (kind == AiBatchKind.WEEKLY &&
                    weeklyDecision?.topUp == false
                ) {
                    emptyMap()
                } else {
                    null
                }
            // Batch due (v3.82): update install ke baad 5
            // lazmi, phir har 2 ghantay; daily hard cap nahi.
            if (kind == AiBatchKind.DAILY && !dailyDue) {
                return "waiting_next_batch"
            }
            if (!settings.aiDailySongsEnabled) {
                finish("off", weeklyOwedAllocation = gateWeeklyOwed)
                return "off"
            }
            if (settings.aiDailyWifiOnly && app.downloadEngine.isMetered()) {
                finish(
                    "waiting_wifi",
                    weeklyOwedAllocation = gateWeeklyOwed,
                )
                return "waiting_wifi"
            }
            val free = runCatching {
                StatFs(app.filesDir.absolutePath).availableBytes
            }.getOrDefault(-1L)
            if (free in 0 until AiSongsPolicy.MIN_FREE_BYTES) {
                finish(
                    "low_storage",
                    weeklyOwedAllocation = gateWeeklyOwed,
                )
                return "low_storage"
            }
            if (!app.downloadEngine.engineReady.value) {
                finish(
                    "engine_not_ready",
                    weeklyOwedAllocation = gateWeeklyOwed,
                )
                return "engine_not_ready"
            }
            if (kind == AiBatchKind.DAILY && !force &&
                AiSongsPolicy.searchBackoffActive(
                    state.lastStatus,
                    state.lastAttemptAtMs,
                    System.currentTimeMillis(),
                )
            ) {
                // Resting after search failure; attempt time
                // is NOT refreshed, so the window really ends.
                return "search_backoff"
            }
            if (kind == AiBatchKind.WEEKLY &&
                AiSongsPolicy.weeklyBackoffActive(
                    state.weeklyStatus,
                    state.weeklyAttemptAtMs,
                    System.currentTimeMillis(),
                )
            ) {
                // Weekly rest is its own (v4.55 B): the
                // daily attempt/status are untouched and
                // the weekly attempt is not refreshed.
                return "search_backoff"
            }
            val songs = app.repository.getAllSongsOnce()
            // v4.17: owned ids category-scoped; Naat copy
            // must not block same videoId Songs AI pick.
            val libraryIdsByCategory = songs.groupBy(
                { it.category }, { it.videoId },
            ).mapValues { it.value.toSet() }
            val libraryKeys = songs
                .filter { it.trashedAt == null }
                .map { it.videoId to it.category }
                .toSet()
            val trashedAtByKey = songs
                .filter { it.trashedAt != null }
                .associate {
                    (it.videoId to it.category) to
                        (it.trashedAt ?: 0L)
                }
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
                            entry.copy(
                                status = AiSongStatus.DOWNLOADED,
                                failedReason = "",
                            )
                        AiSongsPolicy.isExhausted(entry, today) ->
                            entry.copy(
                                status = AiSongStatus.FAILED,
                                failedReason = AiSongEntry
                                    .FAILED_EXHAUSTED,
                            )
                        else -> entry
                    }
                },
            )
            // v4.32: landed AI rows get the durable tag
            // column at once (set-true only, exact
            // videoId+category), so badge + tombstone
            // survive entry eviction.
            runCatching {
                app.repository.markAiDownloads(
                    AiTagPolicy.taggedKeys(state.entries)
                        .intersect(libraryKeys),
                )
            }
            // Source Audit before retry (v3.70): the retry
            // gate must see today's mutes/tombstones. A
            // forced Try More only mutes sources in its
            // own category — no cross-section side effect.
            val records = AiRecordStore(app).loadChecked()
                ?: return "store_unreadable"
            val ideasStore = AiGeminiIdeasStore(app)
            var ideas = ideasStore.loadChecked()
                ?: return "store_unreadable"
            val newlyMuted = AiGeminiIdeasPolicy.newlyMuted(
                AiRecordPolicy.rows(state.entries, songs, records),
                ideas.muted,
            ).filter {
                forcedCategory == null ||
                    it.category == forcedCategory
            }
            if (newlyMuted.isNotEmpty()) {
                ideasStore.addMuted(newlyMuted)
                ideas = ideasStore.loadChecked()
                    ?: return "store_unreadable"
            }
            val mutedKeys =
                AiGeminiIdeasPolicy.activeMutedKeys(ideas.muted)
            // Bounded, gated retry (v3.70, production day
            // and queue truth v3.71): past production day
            // only (yesterday's Try More extra included),
            // Try More only its own extras, and every retry
            // passes the common gate — a tombstoned, muted
            // or explicitly wrong-category queued pick fails
            // instead of returning. Unknown category is
            // allowed here only because the entry's section
            // was already chosen when it was created.
            // ALREADY_QUEUED burns no attempt (the job is
            // already in flight); NOT_ADDED burns one and
            // exhausts honestly at the bound.
            for (entry in AiSongsPolicy.retryable(
                state.entries, today, forcedCategory,
                // Weekly run retries only weekly picks
                // (v4.55 B); daily keeps every origin.
                originFilter = if (
                    kind == AiBatchKind.WEEKLY
                ) {
                    AiSongEntry.ORIGIN_WEEKLY
                } else {
                    null
                },
            )) {
                // v4.28: fresh settings/tombstones/mutes —
                // a delete, mute or AI-off during the long
                // search must stop the very next queue.
                if (AiSongsPolicy.freshBatchBlock(
                        app.settings.aiDailySongsEnabled,
                        app.settings.aiDailyWifiOnly,
                        app.downloadEngine.isMetered(),
                    ) != null ||
                    !generationIntactNow()
                ) break
                ideas = ideasStore.loadChecked()
                    ?: break
                val freshMuted =
                    AiGeminiIdeasPolicy.activeMutedKeys(
                        ideas.muted,
                    )
                val block = AiGeminiIdeasPolicy.gateBlock(
                    entry.title, entry.artist,
                    entry.durationSec, entry.category,
                    ideas.tombstones, freshMuted,
                    userChoseCategory =
                    entry.origin == AiSongEntry.ORIGIN_REVIEW ||
                        entry.origin == AiSongEntry.ORIGIN_INDEX,
                    unknownAllowed = true,
                )
                val outcome = if (block == null) {
                    app.downloadEngine.download(
                        "https://www.youtube.com/watch?v=${entry.videoId}",
                        category = entry.category,
                        // Automatic AI work: no manual
                        // low-storage toast (v4.35).
                        manual = false,
                        // v4.40: the AI Wi-Fi rule rides
                        // the job itself, so a later
                        // Wi-Fi drop parks it instead of
                        // spending mobile data.
                        wifiOnly =
                            app.settings.aiDailyWifiOnly,
                        // v4.43: exact AI origin, so
                        // removing this entry cancels
                        // exactly this queued job.
                        aiOrigin = AiJobOrigin.of(
                            entry.videoId, entry.category,
                        ),
                    )
                } else {
                    null
                }
                val truth = outcome?.let {
                    AiSongsPolicy.queueTruth(it)
                }
                state = state.copy(
                    entries = state.entries.map {
                        if (it.videoId == entry.videoId &&
                            it.category == entry.category
                        ) {
                            val burnsAttempt =
                                truth !=
                                AiSongsPolicy.QueueTruth.ALREADY
                            val attempts = it.attempts +
                                if (burnsAttempt) 1 else 0
                            val newStatus = when {
                                block != null ->
                                    AiSongStatus.FAILED
                                truth ==
                                    AiSongsPolicy
                                        .QueueTruth
                                        .NOT_ADDED &&
                                    attempts >=
                                    AiSongsPolicy
                                        .MAX_ATTEMPTS ->
                                    AiSongStatus.FAILED
                                else -> AiSongStatus.QUEUED
                            }
                            it.copy(
                                attempts = attempts,
                                status = newStatus,
                                // v4.37 failure truth:
                                // gate block = queue-
                                // rejected, attempts out
                                // = exhausted, re-queued
                                // clears the old cause.
                                failedReason = when {
                                    newStatus !=
                                        AiSongStatus.FAILED -> ""
                                    block != null -> AiSongEntry
                                        .FAILED_QUEUE_REJECTED
                                    else -> AiSongEntry
                                        .FAILED_EXHAUSTED
                                },
                            )
                        } else {
                            it
                        }
                    },
                )
                saveBatch()
            }
            // No daily ceiling (v3.82): every due batch
            // brings five more taste-matched songs.
            // v4.29: an update earns a fresh five even
            // with an owed top-up pending; otherwise the
            // exact owed categories (or legacy count, or
            // partial-status migration) size the batch.
            // A failed package lookup (0) is not an update.
            val versionChanged = versionCode > 0L &&
                versionCode != state.lastVersionCode
            val owedAllocation = AiSongsPolicy
                .sanitizeOwedAllocation(state.owedAllocation)
            val remaining = if (kind == AiBatchKind.WEEKLY) {
                // Exact weekly duty (v4.55 B): fresh ten
                // by last-7-days share, or the same-week
                // owed top-up — never daily owed, never
                // a catch-up stack.
                weeklyDecision?.allocation?.values?.sum()
                    ?: AiSongsPolicy.WEEKLY_SIZE
            } else if (extra > 0) {
                extra
            } else if (forcedCategory == null) {
                if (versionChanged) {
                    AiSongsPolicy.BATCH_SIZE
                } else {
                    owedAllocation.values.sum()
                        .takeIf { it > 0 }
                        ?: state.owedTopUpCount
                            .takeIf { it > 0 }
                        ?: AiSongsPolicy
                            .partialTopUpRemaining(
                                state.lastStatus,
                            )
                }
            } else {
                AiSongsPolicy.BATCH_SIZE
            }
            // Playlist mood (v3.66): the user's own playlists
            // are the strongest style evidence. Names and
            // membership stay on the phone; only aggregate
            // mood/artist counts ever reach Gemini.
            val playlistNamesBySongId =
                mutableMapOf<Long, MutableList<String>>()
            runCatching {
                // v4.27: every playlist speaks; the old
                // first-50 cut silently dropped taste.
                app.libraryRepository.getLibrariesOnce()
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
            // Full library input on every path (v4.55
            // B): the weekly batch only adds the
            // most-listened boost, it never narrows
            // the library profiles() reads, so
            // deleted detection and gallery/playlist/
            // favourite taste stay exactly as they are.
            val profiles = AiSongsPolicy.profiles(
                songs, state.entries, records,
                playlistNamesBySongId,
                weeklyBoost = if (
                    kind == AiBatchKind.WEEKLY
                ) {
                    AiSongsPolicy.weeklyBoostBySong(
                        ledgerRecords, todayEpochDay,
                    )
                } else {
                    emptyMap()
                },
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
            val allocation = if (kind == AiBatchKind.WEEKLY) {
                weeklyDecision?.allocation ?: emptyMap()
            } else if (forcedCategory != null) {
                mapOf(forcedCategory to remaining)
            } else {
                AiSongsPolicy.batchAllocation(
                    profiles = profiles,
                    owedAllocation = owedAllocation,
                    owedCount = state.owedTopUpCount,
                    partialRemaining = remaining,
                    versionChanged = versionChanged,
                    epoch = state.allocationEpoch,
                )
            }
            if (kind == AiBatchKind.WEEKLY &&
                allocation.isEmpty()
            ) {
                // No real history, no invented batch:
                // the week stays unmarked and the duty
                // waits honestly (v4.55 B).
                finish(
                    "waiting_history",
                    weeklyOwedAllocation = emptyMap(),
                )
                return "waiting_history"
            }
            // v4.27: totals follow the same allocated-only
            // rule as profiles — a zero-allocation section
            // sends no counts to Gemini either.
            val totals = AiRecordPolicy.totals(
                AiRecordPolicy.rows(
                    state.entries.filter {
                        it.category in allocation.keys
                    },
                    songs, records,
                ),
            )
            // Gemini writes queries only; local style is
            // the fallback. v4.26: aggregate taste only
            // for categories allocated songs this batch.
            val geminiQueries = GeminiKeyStore(app).read()?.let { key ->
                GeminiPodcastClient.songQueries(
                    key, geminiProfiles, totals,
                    allocatedCategories = allocation.keys,
                )
            }.orEmpty()
            // v4.10: excluded is per-category (below), not
            // every entry of any status/section forever.
            // Queue truth counts (v3.71): added is claimed
            // only for queue-accepted songs; waiting and
            // checking are reported as themselves.
            var searchFailed = false
            var queuedCount = 0
            var waitingCount = 0
            // Weekly status truth (v4.55 B): waiting is
            // split by its real gate so waiting_budget /
            // waiting_wifi are never reported as added.
            var waitingWifiCount = 0
            var waitingBudgetCount = 0
            var waitingOtherCount = 0
            var checkingCount = 0
            var alreadyCount = 0
            // v4.49 Enh 3: queue-refused tries count
            // toward the batch status truth.
            var notAddedCount = 0
            // v4.29: per-category truth for the owed
            // shortfall — totals alone lose which
            // section is still owed its song.
            val filledByCategory =
                mutableMapOf<ContentCategory, Int>()
            val alreadyByCategory =
                mutableMapOf<ContentCategory, Int>()
            // v4.13: batch-wide claim, across categories.
            val batchClaimedIds = mutableSetOf<String>()
            val batchClaimedFingerprints =
                mutableListOf<AiSongsPolicy.OwnedFingerprint>()
            for ((category, count) in allocation) {
                val excluded = ((libraryIdsByCategory[
                    category.name,
                ] ?: emptySet()) +
                    batchClaimedIds +
                    AiSongsPolicy.excludedIdsForCategory(
                        state.entries, category,
                        System.currentTimeMillis(),
                    )).toMutableSet()
                val profile = profiles.first { it.category == category }
                val query = AiSongsPolicy.ensureMoodQuery(
                    geminiQueries[category], profile,
                )
                // Owned fingerprints in THIS section only
                // (v3.71): a re-upload of a song already in
                // the section never re-downloads; the same
                // recording in another section is untouched.
                val owned = songs
                    .filter { it.category == category.name }
                    .map {
                        AiSongsPolicy.OwnedFingerprint(
                            it.title, it.uploader,
                            it.durationSec,
                        )
                    } + state.entries
                    // v4.10: same scope as excluded — a
                    // cleanup/failed-old entry's fingerprint
                    // does not ban the recording either.
                    .filter {
                        it.category == category &&
                            it.videoId in excluded
                    }
                    .map {
                        AiSongsPolicy.OwnedFingerprint(
                            it.title, it.artist,
                            it.durationSec,
                        )
                    } + batchClaimedFingerprints
                val firstSearch = app.searchEngine
                    .search(query, maxResults = 30)
                if (firstSearch.isFailure) searchFailed = true
                var candidates = firstSearch
                    .getOrDefault(emptyList())
                var ranked = AiSongsPolicy.rankCandidates(
                    candidates, profile, excluded,
                    ideas.tombstones, mutedKeys,
                    batchLimit = count, owned = owned,
                )
                // Gate sakht zero nahi (v3.82): try more
                // taste queries, then a relaxed pass —
                // tombstone/muted/disliked/explicit other
                // category still block, deleted never
                // returns, categories never mix.
                val variantQueries = listOf(
                    AiSongsPolicy.localQuery(profile),
                    listOfNotNull(
                        profile.artists.firstOrNull()?.first,
                        when (category) {
                            ContentCategory.SONGS -> "song"
                            ContentCategory.NAAT -> "naat"
                            ContentCategory.QAWWALI -> "qawwali"
                        },
                    ).joinToString(" "),
                    listOfNotNull(
                        profile.moods.firstOrNull()?.first,
                        profile.genres.firstOrNull()?.first,
                        when (category) {
                            ContentCategory.SONGS -> "song"
                            ContentCategory.NAAT -> "naat"
                            ContentCategory.QAWWALI -> "qawwali"
                        },
                    ).joinToString(" "),
                ).filter { it.isNotBlank() && it != query }
                    .distinct()
                for (variant in variantQueries) {
                    if (ranked.size >= count) break
                    val variantSearch = app.searchEngine
                        .search(variant, maxResults = 30)
                    if (variantSearch.isFailure) {
                        searchFailed = true
                    }
                    candidates = candidates + variantSearch
                        .getOrDefault(emptyList())
                    ranked = AiSongsPolicy.rankCandidates(
                        candidates, profile, excluded,
                        ideas.tombstones, mutedKeys,
                        batchLimit = count, owned = owned,
                    )
                }
                if (ranked.size < count) {
                    val relaxedRanked =
                        AiSongsPolicy.rankCandidates(
                            candidates, profile, excluded,
                            ideas.tombstones, mutedKeys,
                            batchLimit = count, owned = owned,
                            relaxed = true,
                        )
                    ranked = (ranked + relaxedRanked)
                        .distinctBy { it.videoId }
                }
                // Anti-Mix Firewall (v3.68, unknown v3.71):
                // doubtful/unknown category candidates are
                // held for Review, never auto-downloaded.
                // v4.28: reset during search must not
                // resurrect Review taste; fresh tombstones.
                if (generationIntactNow()) {
                    // Unreadable ideas mid-batch: no
                    // Review rows are added on a guess.
                    val freshIdeas =
                        ideasStore.loadChecked()
                    if (freshIdeas != null) {
                    ideasStore.addReview(
                        AiGeminiIdeasPolicy.reviewCandidates(
                            candidates, profile, excluded,
                            freshIdeas.tombstones,
                            AiGeminiIdeasPolicy
                                .activeMutedKeys(
                                    freshIdeas.muted,
                                ),
                            freshIdeas.dismissedReviewIds
                                .toSet(),
                        ).map {
                            it.copy(sourceQuery = query)
                        },
                    )
                    }
                }
                // Bounded fill (v3.70): backfill past a
                // failed/already-queued start from the
                // ranked list, at most maxFillAttempts
                // tries for [count].
                var filled = 0
                var fillAttempts = 0
                for (result in ranked) {
                    if (filled >= count ||
                        fillAttempts >=
                        AiSongsPolicy.maxFillAttempts(count)
                    ) {
                        break
                    }
                    // v4.28: fresh gate per candidate.
                    if (AiSongsPolicy.freshBatchBlock(
                            app.settings.aiDailySongsEnabled,
                            app.settings.aiDailyWifiOnly,
                            app.downloadEngine.isMetered(),
                        ) != null ||
                        !generationIntactNow()
                    ) break
                    // Unreadable tombstones mid-batch:
                    // stop queueing, never guess.
                    val freshIdeas =
                        ideasStore.loadChecked() ?: break
                    if (AiGeminiIdeasPolicy.gateBlock(
                            result.title, result.artist,
                            result.durationSec, category,
                            freshIdeas.tombstones,
                            AiGeminiIdeasPolicy
                                .activeMutedKeys(
                                    freshIdeas.muted,
                                ),
                            unknownAllowed = true,
                        ) != null
                    ) {
                        excluded += result.videoId
                        continue
                    }
                    fillAttempts++
                    excluded += result.videoId
                    val entry = AiSongEntry(
                        videoId = result.videoId,
                        title = result.title,
                        artist = result.artist,
                        category = category,
                        // Real production day (v3.71); the
                        // origin, not a "+more" suffix, keeps
                        // Try More out of the daily five.
                        day = today,
                        attempts = 1,
                        sourceQuery = query,
                        durationSec = result.durationSec,
                        origin = when (kind) {
                            AiBatchKind.WEEKLY ->
                                AiSongEntry.ORIGIN_WEEKLY
                            AiBatchKind.MORE ->
                                AiSongEntry.ORIGIN_MORE
                            AiBatchKind.DAILY ->
                                AiSongEntry.ORIGIN_DAILY
                        },
                        reason = AiGeminiIdeasPolicy.reasonFor(
                            result, profile,
                        ),
                    )
                    state = state.copy(entries = state.entries + entry)
                    val savedOk = saveBatch()
                    if (!AiSongsPolicy.canQueueAfterEntrySave(
                            savedOk,
                        ) ||
                        !AiSongsPolicy.entryPresentAfterSave(
                            state.entries, entry,
                        )
                    ) {
                        // v4.14: roll back only the entry just
                        // appended; an older cleanup/failed
                        // entry for the same song is history
                        // and must survive the save failure.
                        state = state.copy(
                            entries = AiSongsPolicy
                                .removeAppendedEntry(
                                    state.entries, entry,
                                ),
                        )
                        searchFailed = true
                        continue
                    }
                    val outcome = app.downloadEngine.download(
                        result.watchUrl,
                        category = category,
                        manual = false,
                        wifiOnly =
                            app.settings.aiDailyWifiOnly,
                        aiOrigin = AiJobOrigin.of(
                            result.videoId, category,
                        ),
                    )
                    val truth = AiSongsPolicy.queueTruth(outcome)
                    when (truth) {
                        AiSongsPolicy.QueueTruth.QUEUED ->
                            queuedCount++
                        AiSongsPolicy.QueueTruth.WAITING -> {
                            waitingCount++
                            when (outcome) {
                                ShareDownloadOutcome
                                    .WAITING_WIFI ->
                                    waitingWifiCount++
                                ShareDownloadOutcome
                                    .WAITING_BUDGET ->
                                    waitingBudgetCount++
                                else -> waitingOtherCount++
                            }
                        }
                        AiSongsPolicy.QueueTruth.CHECKING ->
                            checkingCount++
                        AiSongsPolicy.QueueTruth.ALREADY -> {
                            alreadyCount++
                            alreadyByCategory[category] =
                                (alreadyByCategory[category]
                                    ?: 0) + 1
                        }
                        AiSongsPolicy.QueueTruth.NOT_ADDED ->
                            notAddedCount++
                    }
                    if (AiSongsPolicy.claimInBatch(truth)) {
                        batchClaimedIds += result.videoId
                        batchClaimedFingerprints +=
                            AiSongsPolicy.OwnedFingerprint(
                                result.title, result.artist,
                                result.durationSec,
                            )
                    }
                    if (AiSongsPolicy.fillsBatch(truth)) {
                        filled++
                        filledByCategory[category] =
                            (filledByCategory[category]
                                ?: 0) + 1
                    } else {
                        // Nothing was added by AI: the entry
                        // fails honestly (no AI tag, no daily
                        // count) and the batch backfills.
                        // v4.14: only the new attempt fails;
                        // older entries for the same song keep
                        // their status/history.
                        state = state.copy(
                            entries = AiSongsPolicy
                                .failAppendedEntry(
                                    state.entries, entry,
                                ),
                        )
                        saveBatch()
                    }
                }
            }
            val status = if (kind == AiBatchKind.WEEKLY) {
                AiSongsPolicy.weeklyBatchStatus(
                    queued = queuedCount,
                    waitingWifi = waitingWifiCount,
                    waitingBudget = waitingBudgetCount,
                    waitingOther = waitingOtherCount,
                    checking = checkingCount,
                    already = alreadyCount,
                    notAdded = notAddedCount,
                    searchFailed = searchFailed,
                    remaining = remaining,
                )
            } else {
                AiSongsPolicy.batchStatus(
                    queued = queuedCount,
                    waiting = waitingCount,
                    checking = checkingCount,
                    already = alreadyCount,
                    forcedCategory = forcedCategory,
                    searchFailed = searchFailed,
                    notAdded = notAddedCount,
                )
            }
            // Zero-song batch is never "done" (v3.94):
            // search_failed / no_candidates / already_queued
            // keep the update-batch duty alive and retry
            // after the 30-minute backoff, not 2 hours.
            // Only a batch that actually queued/waiting/
            // checking a song marks the 2-hour clock.
            val landed = queuedCount + waitingCount +
                checkingCount
            val complete = AiSongsPolicy.batchComplete(
                landed, alreadyCount, remaining,
            )
            val finalStatus = if (
                kind != AiBatchKind.WEEKLY &&
                !complete && landed > 0 &&
                forcedCategory == null
            ) {
                "partial_${landed}_of_$remaining"
            } else {
                status
            }
            // v4.29: exact category shortfall. Zero
            // landed and nothing already-queued preserves
            // the prior duty; a fresh batch stays a fresh
            // five after backoff, as before. A partial
            // fresh-after-update batch replaces the old
            // duty with its own exact shortfall.
            val owedAfterAllocation:
                Map<ContentCategory, Int>? = when {
                // Weekly/Try More never touch daily owed.
                kind != AiBatchKind.DAILY -> null
                complete -> emptyMap()
                landed > 0 || alreadyCount > 0 ->
                    AiSongsPolicy.owedShortfall(
                        allocation,
                        filledByCategory,
                        alreadyByCategory,
                    )
                else -> owedAllocation
            }
            // Weekly duty after this run (v4.55 B):
            // complete clears the owed top-up and marks
            // the week; partial keeps the exact
            // shortfall for a same-week top-up and
            // marks the week so rollover replaces it;
            // zero landed on a fresh duty leaves the
            // week unmarked (retry after weekly
            // backoff, fresh allocation from the then
            // last seven days), while a zero-landed
            // top-up preserves its owed duty exactly.
            val weeklyOwedAfter:
                Map<ContentCategory, Int>? = when {
                kind != AiBatchKind.WEEKLY -> null
                complete -> emptyMap()
                landed > 0 || alreadyCount > 0 ->
                    AiSongsPolicy.weeklyOwedShortfall(
                        allocation,
                        filledByCategory,
                        alreadyByCategory,
                    )
                weeklyDecision?.topUp == true ->
                    weeklyDecision?.allocation
                else -> emptyMap()
            }
            val weeklyWeekStartAfter: Long? =
                if (kind == AiBatchKind.WEEKLY &&
                    (complete || landed > 0 ||
                        alreadyCount > 0)
                ) {
                    weeklyDecision?.weekStart
                } else {
                    null
                }
            val saved = finish(
                finalStatus,
                markDay = complete && landed > 0,
                markBatch = complete && landed > 0,
                owedAllocation = owedAfterAllocation,
                advanceAllocationEpoch =
                complete && landed > 0,
                weeklyOwedAllocation = weeklyOwedAfter,
                weeklyWeekStart = weeklyWeekStartAfter,
            )
            return if (AiSongsPolicy.batchClockMayMark(
                    saved, complete && landed > 0,
                ) || saved
            ) {
                finalStatus
            } else {
                "save_failed"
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
        // Bounded retry (v3.71): only engine-not-ready
        // retries, and only a few times — a gated status
        // (off / Wi-Fi / storage / done) is a real result
        // the next period or app open re-checks, never a
        // retry storm.
        if (!app.downloadEngine.engineReady.value) {
            return if (runAttemptCount < MAX_WORKER_RETRIES) {
                Result.retry()
            } else {
                Result.success()
            }
        }
        // Cancellation is not a failed batch (v4.41):
        // it rethrows so WorkManager sees the stop,
        // instead of a fake success hiding it.
        val status = try {
            AiDailySongsManager.runIfDue(app)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        return if (status == "engine_not_ready" &&
            runAttemptCount < MAX_WORKER_RETRIES
        ) {
            Result.retry()
        } else {
            Result.success()
        }
    }

    private companion object {
        const val MAX_WORKER_RETRIES = 3
    }
}

object AiDailySongsWork {

    private const val UNIQUE_WORK = "ai-songs-2h"

    /**
     * Keep the daily period anchored (v3.71): sync runs
     * on every app open, and UPDATE restarted the 24h
     * period each time, so the worker could be pushed
     * forever by daily opens. Default KEEP preserves the
     * period; Settings toggles pass [updateExisting] to
     * apply new constraints at once. The run itself
     * re-checks every gate, so a stale constraint can
     * never spend mobile data against the switches.
     */
    fun sync(context: Context, updateExisting: Boolean = false) {
        val app = context.applicationContext as? MusicApp ?: return
        val workManager = WorkManager.getInstance(context)
        if (!app.settings.aiDailySongsEnabled) {
            workManager.cancelUniqueWork(UNIQUE_WORK)
            return
        }
        workManager.cancelUniqueWork("ai-daily-songs")
        val request = PeriodicWorkRequestBuilder<AiDailySongsWorker>(
            2, TimeUnit.HOURS,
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
            if (updateExisting) {
                ExistingPeriodicWorkPolicy.UPDATE
            } else {
                ExistingPeriodicWorkPolicy.KEEP
            },
            request,
        )
    }
}
