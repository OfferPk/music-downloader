package com.offerpk.musicdownloader.download

import android.content.Context
import android.content.SharedPreferences

/**
 * Podcast storage detail (v4.63 slice A).
 *
 * Duplicate audit first: the storage card already
 * showed downloaded bytes per show
 * ([PodcastEpisodePlanner.storageByShow]), the
 * played-cleanup review already listed every played
 * downloaded file for a ticked, confirmed delete
 * (v4.58 slice C), and the mobile-data budget
 * (DownloadDataSaver) counts network bytes, not
 * files on the phone. None of those is rebuilt.
 * What was missing, and only that, lives here:
 *
 * 1. Per show: MB plus downloaded episode count,
 *    split suni (played) / unplayed, counts and
 *    bytes each — so Chief can see which show is
 *    holding space he has already heard.
 * 2. A phone-local storage budget (MB) with an
 *    honest used / remaining / over line. It is a
 *    warning only: it never deletes, never blocks
 *    a download and never touches the library.
 * 3. A "purani suni" review list: played
 *    downloaded episodes added 30+ days ago,
 *    oldest first. Listing deletes nothing; the
 *    delete itself still runs through the existing
 *    confirmed cleanup path, only for ids Chief
 *    ticked and only after his explicit confirm
 *    tap, revalidated at confirm time.
 *
 * Everything here is local: the budget lives in its
 * own SharedPreferences file, deliberately unknown
 * to backup export and to Gemini/AI, and the
 * summaries are computed on the phone from the
 * episode rows already there. Nothing leaves the
 * phone, no episode row is wiped, and Songs / Naat
 * / Qawwali are never read or mixed in — only
 * podcast episodes are counted.
 */
data class PodcastShowStorage(
    /** Trimmed show name; blank = unknown show. */
    val show: String,
    val downloadedEpisodes: Int,
    val totalBytes: Long,
    val playedEpisodes: Int,
    val playedBytes: Long,
    val unplayedEpisodes: Int,
    val unplayedBytes: Long,
    /** Downloaded rows whose size is not known yet. */
    val unknownSizeEpisodes: Int,
)

enum class PodcastStorageBudgetLevel {
    OFF,
    OK,
    NEAR,
    OVER,
}

data class PodcastStorageBudgetStatus(
    val budgetMb: Int,
    val usedBytes: Long,
    val budgetBytes: Long,
    val remainingBytes: Long,
    val overBytes: Long,
    /** 0..100+, capped at 999 for display sanity. */
    val percentUsed: Int,
    val level: PodcastStorageBudgetLevel,
)

/** One row of the purani-suni review list. */
data class PodcastOldPlayedItem(
    val id: String,
    val title: String,
    val show: String,
    val sizeBytes: Long,
    /** Whole days since the episode was added. */
    val ageDays: Long,
)

object PodcastStoragePlanner {

    /** Budget choices offered on the storage card. */
    val BUDGET_MB_CHOICES =
        listOf(0, 500, 1_000, 2_000, 5_000, 10_000)

    /** Hard cap whatever a stored/corrupt value claims. */
    const val MAX_BUDGET_MB = 100_000

    /** At/above this share of the budget: "near" warning. */
    const val NEAR_PERCENT = 80

    /** Purani suni = played and added at least this long ago. */
    const val OLD_PLAYED_MIN_AGE_DAYS = 30L

    private const val DAY_MS = 24L * 60L * 60L * 1_000L
    private const val MB_BYTES = 1_000_000L

    /**
     * Downloaded episodes grouped by show, biggest
     * first (ties by show name so the order is
     * stable). Only DOWNLOADED rows count — a queued
     * or streamed episode holds no file space — and
     * a negative/corrupt size counts as unknown,
     * never as negative space. Duplicate ids count
     * once: the first row wins, so a repeated row
     * can never double the MB Chief sees.
     */
    fun byShow(
        episodes: List<PodcastEpisode>,
    ): List<PodcastShowStorage> =
        episodes
            .filter {
                it.status ==
                    PodcastDownloadStatus.DOWNLOADED
            }
            .distinctBy { it.id }
            .groupBy { it.show.trim() }
            .map { (show, list) ->
                val played = list.filter { it.played }
                val unplayed = list.filter { !it.played }
                PodcastShowStorage(
                    show = show,
                    downloadedEpisodes = list.size,
                    totalBytes = list.sumOf {
                        it.sizeBytes.coerceAtLeast(0L)
                    },
                    playedEpisodes = played.size,
                    playedBytes = played.sumOf {
                        it.sizeBytes.coerceAtLeast(0L)
                    },
                    unplayedEpisodes = unplayed.size,
                    unplayedBytes = unplayed.sumOf {
                        it.sizeBytes.coerceAtLeast(0L)
                    },
                    unknownSizeEpisodes = list.count {
                        it.sizeBytes <= 0L
                    },
                )
            }
            .sortedWith(
                compareByDescending<PodcastShowStorage> {
                    it.totalBytes
                }.thenBy { it.show.lowercase() },
            )

    /** Whole-podcast totals across every show. */
    fun total(
        episodes: List<PodcastEpisode>,
    ): PodcastShowStorage {
        val shows = byShow(episodes)
        return PodcastShowStorage(
            show = "",
            downloadedEpisodes =
                shows.sumOf { it.downloadedEpisodes },
            totalBytes = shows.sumOf { it.totalBytes },
            playedEpisodes =
                shows.sumOf { it.playedEpisodes },
            playedBytes = shows.sumOf { it.playedBytes },
            unplayedEpisodes =
                shows.sumOf { it.unplayedEpisodes },
            unplayedBytes =
                shows.sumOf { it.unplayedBytes },
            unknownSizeEpisodes =
                shows.sumOf { it.unknownSizeEpisodes },
        )
    }

    /** A stored budget back inside safe bounds; 0 = off. */
    fun sanitizeBudgetMb(raw: Int): Int =
        raw.coerceIn(0, MAX_BUDGET_MB)

    /**
     * Budget standing for [usedBytes]. Off (0 MB)
     * never warns. Over is strictly past the budget;
     * exactly at the budget is NEAR, not OVER, and
     * remaining/over are never both positive.
     */
    fun budgetStatus(
        usedBytes: Long,
        budgetMb: Int,
    ): PodcastStorageBudgetStatus {
        val cleanMb = sanitizeBudgetMb(budgetMb)
        val used = usedBytes.coerceAtLeast(0L)
        if (cleanMb == 0) {
            return PodcastStorageBudgetStatus(
                budgetMb = 0,
                usedBytes = used,
                budgetBytes = 0L,
                remainingBytes = 0L,
                overBytes = 0L,
                percentUsed = 0,
                level = PodcastStorageBudgetLevel.OFF,
            )
        }
        val budgetBytes = cleanMb * MB_BYTES
        val percent = ((used * 100L) / budgetBytes)
            .coerceIn(0L, 999L).toInt()
        val level = when {
            used > budgetBytes ->
                PodcastStorageBudgetLevel.OVER
            percent >= NEAR_PERCENT ->
                PodcastStorageBudgetLevel.NEAR
            else -> PodcastStorageBudgetLevel.OK
        }
        return PodcastStorageBudgetStatus(
            budgetMb = cleanMb,
            usedBytes = used,
            budgetBytes = budgetBytes,
            remainingBytes =
                (budgetBytes - used).coerceAtLeast(0L),
            overBytes =
                (used - budgetBytes).coerceAtLeast(0L),
            percentUsed = percent,
            level = level,
        )
    }

    /**
     * Purani suni review rows: played, downloaded,
     * safely deletable (the same gate the cleanup
     * path uses) and added at least
     * [OLD_PLAYED_MIN_AGE_DAYS] days before [nowMs],
     * oldest first, then biggest first. A row with
     * no/unknown added date, or a date in the future
     * (clock moved), is never called "purani" on a
     * guess. This list deletes nothing by itself.
     */
    fun oldPlayedReview(
        episodes: List<PodcastEpisode>,
        nowMs: Long,
        minAgeDays: Long = OLD_PLAYED_MIN_AGE_DAYS,
    ): List<PodcastOldPlayedItem> {
        if (nowMs <= 0L) return emptyList()
        val minAgeMs = minAgeDays.coerceAtLeast(0L) * DAY_MS
        return episodes
            .distinctBy { it.id }
            .filter { episode ->
                episode.played &&
                    episode.addedAtMs > 0L &&
                    episode.addedAtMs <= nowMs &&
                    nowMs - episode.addedAtMs >= minAgeMs &&
                    PodcastEpisodePlanner
                        .deletableFileName(
                            episode, confirmed = true,
                        ) != null
            }
            .map { episode ->
                PodcastOldPlayedItem(
                    id = episode.id,
                    title = episode.title,
                    show = episode.show,
                    sizeBytes = episode.sizeBytes
                        .coerceAtLeast(0L),
                    ageDays =
                        (nowMs - episode.addedAtMs) / DAY_MS,
                )
            }
            .sortedWith(
                compareByDescending<PodcastOldPlayedItem> {
                    it.ageDays
                }.thenByDescending { it.sizeBytes }
                    .thenBy { it.id },
            )
    }

    /**
     * Revalidate Chief's ticked purani-suni ids at
     * confirm time: only ids still in the review
     * list right now survive. An episode unplayed,
     * deleted or re-queued while the dialog was
     * open drops out, and an unticked row is never
     * included — the caller passes exactly these
     * ids to the existing confirmed cleanup, which
     * revalidates once more before any file goes.
     */
    fun oldPlayedSelection(
        episodes: List<PodcastEpisode>,
        selectedIds: Set<String>,
        nowMs: Long,
    ): List<PodcastOldPlayedItem> =
        oldPlayedReview(episodes, nowMs)
            .filter { it.id in selectedIds }

    /** Bytes the ticked, still-valid selection frees. */
    fun oldPlayedSelectedBytes(
        episodes: List<PodcastEpisode>,
        selectedIds: Set<String>,
        nowMs: Long,
    ): Long = oldPlayedSelection(
        episodes, selectedIds, nowMs,
    ).sumOf { it.sizeBytes }
}

/**
 * Phone-only podcast storage budget store. Its own
 * SharedPreferences file, deliberately unknown to
 * backup export and Gemini/AI: the budget is a
 * local warning line for this phone's storage, so
 * it never leaves the phone and a restore never
 * invents one. 0 (off) removes the entry — no husk.
 */
class PodcastStorageBudgetStore(
    private val prefs: SharedPreferences,
) {

    fun readMb(): Int = synchronized(LOCK) {
        PodcastStoragePlanner.sanitizeBudgetMb(
            prefs.getInt(KEY_BUDGET_MB, 0),
        )
    }

    fun writeMb(budgetMb: Int) {
        val clean =
            PodcastStoragePlanner.sanitizeBudgetMb(budgetMb)
        synchronized(LOCK) {
            val editor = prefs.edit()
            if (clean == 0) {
                editor.remove(KEY_BUDGET_MB)
            } else {
                editor.putInt(KEY_BUDGET_MB, clean)
            }
            editor.apply()
        }
    }

    companion object {
        /** Own prefs file: never a backup/AI source. */
        const val PREFS = "podcast_storage_budget"
        private const val KEY_BUDGET_MB = "budget_mb_v1"
        private val LOCK = Any()

        fun fromContext(
            context: Context,
        ): PodcastStorageBudgetStore =
            PodcastStorageBudgetStore(
                context.getSharedPreferences(
                    PREFS, Context.MODE_PRIVATE,
                ),
            )
    }
}
