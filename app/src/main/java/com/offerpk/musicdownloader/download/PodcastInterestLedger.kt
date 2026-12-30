package com.offerpk.musicdownloader.download

import android.content.Context
import android.content.SharedPreferences
import com.offerpk.musicdownloader.ai.AiVault
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.math.pow

/**
 * Podcast category interest ledger (v4.47 Core 1-3).
 *
 * Interest is taste, so this record is phone-only:
 * it lives in `noBackupFilesDir`, never enters the
 * app backup, a transfer or a Gemini prompt, and
 * holds no title, show, URL or key — only an episode
 * id, its podcast-internal category, really-played
 * milliseconds and timestamps.
 *
 * Why a ledger: the v4.46 interest was derived from
 * resume position / played flag, so seeking to the
 * end or tapping mark-played minted a full episode
 * of fake interest, and replaying a finished
 * episode added nothing. Here only small playing
 * deltas accrue (see [PodcastInterestAccrualSession]):
 * a seek jump, a mark-played tap and a paused scrub
 * count nothing, a rewind never erases what was
 * heard, and a replay accrues again up to a
 * per-episode cap. Old listening is seeded once
 * from the v4.46 hisaab (raw weight minus the old
 * reset baseline), so the bars the user already
 * sees survive the upgrade; after that seed, only
 * real playing moves them.
 *
 * Reset is a baseline, not a deletion of episodes:
 * effective interest restarts at zero and listening
 * again after the reset counts again. Recency
 * decay is light (60-day half-life, 25% floor) so
 * old heavy listening stops ruling forever but a
 * category never vanishes; a quick skip is a small
 * capped negative, floored so a heard category
 * always keeps a positive weight.
 *
 * Integrator wiring (ViewModel / download manager,
 * deliberately not done in this slice):
 * 1. Once, with the loaded episode list:
 *    `PodcastInterestLedgerStore(context)
 *    .migrateLegacyBaseline(episodes, nowMs)` —
 *    seeds once, folds the old
 *    `podcast-category-interest/baseline_v1`
 *    SharedPreferences baseline in, and clears that
 *    old key with commit() only after the no-backup
 *    write lands. Expose [PodcastInterestLedgerPolicy
 *    .weights] / `lastListenedAtMs` to the UI and
 *    route the reset tap to `store.reset(nowMs)`.
 * 2. Hold one [PodcastInterestAccrualSession] where
 *    playback position is observed; call `observe`
 *    with the true `isPlaying` on every position
 *    tick / pause save and persist each returned
 *    accrual with `store.recordAccrual`. Call
 *    `finish` (not on pause — on episode switch /
 *    stop / next) and persist a returned quick skip
 *    with `store.recordQuickSkip`. Mark-played and
 *    seek handlers must not record anything; a seek
 *    may call `resetAnchor`.
 */

/** One episode's accrued interest record. */
data class PodcastInterestEntry(
    val episodeId: String,
    /** Category at last accrual; UI weights prefer
     *  the episode's current category when known. */
    val category: PodcastCategory,
    /** Really-played ms ever accrued (seed included). */
    val accruedMs: Long = 0L,
    /** Accrued ms at last reset; effective is above it. */
    val baselineMs: Long = 0L,
    /** Quick-skip penalty ms ever recorded. */
    val penaltyMs: Long = 0L,
    /** Penalty ms at last reset. */
    val baselinePenaltyMs: Long = 0L,
    val lastListenedAtMs: Long = 0L,
    val lastSkipAtMs: Long = 0L,
    val quickSkipCount: Int = 0,
) {
    /** Interest-bearing ms since the last reset. */
    val effectiveMs: Long
        get() = (accruedMs - baselineMs).coerceAtLeast(0L)

    /** Penalty ms since the last reset. */
    val effectivePenaltyMs: Long
        get() = (penaltyMs - baselinePenaltyMs)
            .coerceAtLeast(0L)
}

/** Whole ledger snapshot; immutable, replaced whole. */
data class PodcastInterestLedgerState(
    val entries: Map<String, PodcastInterestEntry> =
        emptyMap(),
    /** When old listening was seeded; 0 = not yet. */
    val seededAtMs: Long = 0L,
    /** Last explicit reset; 0 = never. */
    val resetAtMs: Long = 0L,
    /** Old SharedPreferences baseline folded in. */
    val legacyBaselineMigrated: Boolean = false,
) {
    fun entry(episodeId: String): PodcastInterestEntry? =
        entries[episodeId]
}

/** One counted small playing step. */
data class PodcastInterestAccrual(
    val episodeId: String,
    val category: PodcastCategory,
    val deltaMs: Long,
    val atMs: Long,
    val durationMs: Long = 0L,

    /**
     * Flush the buffered accrual to disk with this
     * step (v4.48 Enh1): set on the pause observation,
     * so pausing never leaves listened time sitting
     * in memory. Ordinary playing ticks buffer.
     */
    val flushNow: Boolean = false,
)

/** A played-then-quickly-left episode. */
data class PodcastInterestQuickSkip(
    val episodeId: String,
    val category: PodcastCategory,
    val sessionListenedMs: Long,
    val atMs: Long,
)

/**
 * Pure ledger rules: seed, accrue, skip, reset,
 * prune, decay weights and the text codec. No
 * Android, no file system — unit-testable as-is.
 */
object PodcastInterestLedgerPolicy {

    /** Largest position step one tick may count. */
    const val MAX_STEP_MS = 30_000L

    /** Podcast speed chips top out at 2x; margin above. */
    const val MAX_SPEED_FACTOR = 2.5

    /** Tick jitter allowed on top of the speed bound. */
    const val STEP_SLACK_MS = 1_500L

    /** Session listening at/below this is a quick skip. */
    const val QUICK_SKIP_MAX_SESSION_MS = 30_000L

    /** One quick skip costs this much interest. */
    const val QUICK_SKIP_PENALTY_MS = 120_000L

    /** Per-episode penalty ceiling since reset. */
    const val MAX_PENALTY_EFFECTIVE_MS = 600_000L

    /** Per-episode effective interest ceiling (10h). */
    const val MAX_EFFECTIVE_PER_EPISODE_MS =
        36_000_000L

    /** A replay may count up to this many durations. */
    const val REPLAY_CAP_MULTIPLIER = 3L

    /** Light recency decay: half weight after this. */
    const val DECAY_HALF_LIFE_DAYS = 60.0

    /** Decay never drops a heard category below this. */
    const val DECAY_FLOOR = 0.25

    /** Ledger entry ceiling; oldest unknown prune first. */
    const val MAX_ENTRIES = 5_000

    /** Unknown-episode entries kept at most this long. */
    const val UNKNOWN_ENTRY_KEEP_MS =
        180L * 86_400_000L

    /** A heard category's weight floor, in minutes. */
    const val MIN_CATEGORY_MINUTES = 0.05

    /**
     * Skip-only negative bound, in minutes (v4.53
     * Enh 2): a category Chief only ever quick-skips
     * carries a signed internal weight down to this
     * floor — one episode's penalty ceiling — however
     * many episodes were skipped. Display clamps it
     * to zero; ranking sinks it below unknown.
     */
    const val MAX_NEGATIVE_CATEGORY_MINUTES = 10.0

    private const val MAX_ACCRUED_MS =
        7L * 24L * 3_600_000L
    private const val MAX_FILE_CHARS = 1_000_000
    private val EPISODE_ID = Regex("[A-Za-z0-9_-]{1,64}")

    /** Effective-interest cap for one episode. */
    fun capEffectiveMs(durationMs: Long): Long {
        val duration = durationMs.coerceAtLeast(0L)
        if (duration <= 0L ||
            duration >= MAX_EFFECTIVE_PER_EPISODE_MS
        ) {
            return MAX_EFFECTIVE_PER_EPISODE_MS
        }
        return minOf(
            MAX_EFFECTIVE_PER_EPISODE_MS,
            duration * REPLAY_CAP_MULTIPLIER,
        )
    }

    /**
     * One-time seed from the v4.46 hisaab: each
     * episode's raw weight minus the old reset
     * [legacyBaseline], so displayed interest is
     * preserved exactly at upgrade. A second call
     * (already seeded) returns [existing] untouched —
     * later position/played changes can never
     * re-seed fake interest. Real accrual that landed
     * before the seed is kept (`max`, never summed,
     * so nothing double-counts).
     */
    fun seed(
        existing: PodcastInterestLedgerState,
        episodes: List<PodcastEpisode>,
        legacyBaseline: Map<String, Long>,
        nowMs: Long,
    ): PodcastInterestLedgerState {
        if (existing.seededAtMs > 0L) return existing
        val entries = existing.entries.toMutableMap()
        for (episode in episodes) {
            if (!EPISODE_ID.matches(episode.id)) continue
            val raw = PodcastCategoryInterest
                .rawWeightMs(episode)
            val legacy = (legacyBaseline[episode.id] ?: 0L)
                .coerceAtLeast(0L)
            val seedEffective = (raw - legacy)
                .coerceAtLeast(0L)
                .coerceAtMost(capEffectiveMs(episode.durationMs))
            val prior = entries[episode.id]
            if (seedEffective <= 0L && prior == null) continue
            val category = PodcastCategoryPlanner
                .displayCategory(episode)
            entries[episode.id] = if (prior == null) {
                PodcastInterestEntry(
                    episodeId = episode.id,
                    category = category,
                    accruedMs = seedEffective,
                    lastListenedAtMs =
                    if (seedEffective > 0L) {
                        nowMs.coerceAtLeast(0L)
                    } else {
                        0L
                    },
                )
            } else {
                prior.copy(
                    category = category,
                    accruedMs = prior.baselineMs + maxOf(
                        prior.effectiveMs, seedEffective,
                    ),
                    lastListenedAtMs = maxOf(
                        prior.lastListenedAtMs,
                        if (seedEffective > 0L) {
                            nowMs.coerceAtLeast(0L)
                        } else {
                            0L
                        },
                    ),
                )
            }
        }
        return existing.copy(
            entries = entries,
            seededAtMs = nowMs.coerceAtLeast(1L),
            legacyBaselineMigrated = true,
        )
    }

    /**
     * Accrue one counted playing step. The step is
     * re-clamped here (a caller bug cannot mint an
     * episode of interest), the per-episode effective
     * cap bounds replays, and last-listened moves
     * even at the cap — the listening still happened.
     */
    fun recordDelta(
        state: PodcastInterestLedgerState,
        accrual: PodcastInterestAccrual,
    ): PodcastInterestLedgerState {
        if (!EPISODE_ID.matches(accrual.episodeId)) {
            return state
        }
        // v4.51 Enh 4 reset sach: accrual from at/before
        // the reset (a queued tick landing late) is
        // pre-reset listening — dropped, never
        // resurrecting the bars the user just cleared.
        if (state.resetAtMs > 0L &&
            accrual.atMs <= state.resetAtMs
        ) {
            return state
        }
        val delta = accrual.deltaMs
            .coerceIn(0L, MAX_STEP_MS)
        if (delta <= 0L) return state
        val prior = state.entries[accrual.episodeId]
            ?: PodcastInterestEntry(
                episodeId = accrual.episodeId,
                category = accrual.category,
            )
        val room = (capEffectiveMs(accrual.durationMs) -
            prior.effectiveMs).coerceAtLeast(0L)
        val added = minOf(delta, room)
        val updated = prior.copy(
            category = accrual.category,
            accruedMs = prior.accruedMs + added,
            lastListenedAtMs = maxOf(
                prior.lastListenedAtMs,
                accrual.atMs.coerceAtLeast(0L),
            ),
        )
        return state.copy(
            entries = state.entries +
                (accrual.episodeId to updated),
        )
    }

    /**
     * Small capped negative for a quick skip. A
     * session that actually listened past the quick
     * window is never penalised here, whatever the
     * caller claims.
     */
    fun recordQuickSkip(
        state: PodcastInterestLedgerState,
        skip: PodcastInterestQuickSkip,
    ): PodcastInterestLedgerState {
        if (!EPISODE_ID.matches(skip.episodeId) ||
            skip.sessionListenedMs >
            QUICK_SKIP_MAX_SESSION_MS
        ) {
            return state
        }
        // v4.51 Enh 4: a quick-skip from at/before the
        // reset is pre-reset history, dropped the same
        // way as pre-reset accrual.
        if (state.resetAtMs > 0L &&
            skip.atMs <= state.resetAtMs
        ) {
            return state
        }
        val prior = state.entries[skip.episodeId]
            ?: PodcastInterestEntry(
                episodeId = skip.episodeId,
                category = skip.category,
            )
        val room = (MAX_PENALTY_EFFECTIVE_MS -
            prior.effectivePenaltyMs).coerceAtLeast(0L)
        val updated = prior.copy(
            category = skip.category,
            penaltyMs = prior.penaltyMs +
                minOf(QUICK_SKIP_PENALTY_MS, room),
            lastSkipAtMs = maxOf(
                prior.lastSkipAtMs,
                skip.atMs.coerceAtLeast(0L),
            ),
            quickSkipCount =
            (prior.quickSkipCount + 1).coerceAtMost(999),
        )
        return state.copy(
            entries = state.entries +
                (skip.episodeId to updated),
        )
    }

    /**
     * Explicit reset: baseline snapshots make every
     * effective weight zero, listening again counts
     * again, and the seed can never resurrect the
     * old hisaab afterwards. No episode is touched.
     */
    fun reset(
        state: PodcastInterestLedgerState,
        nowMs: Long,
    ): PodcastInterestLedgerState = state.copy(
        entries = state.entries.mapValues { (_, entry) ->
            entry.copy(
                baselineMs = entry.accruedMs,
                baselinePenaltyMs = entry.penaltyMs,
            )
        },
        seededAtMs = if (state.seededAtMs > 0L) {
            state.seededAtMs
        } else {
            nowMs.coerceAtLeast(1L)
        },
        resetAtMs = nowMs.coerceAtLeast(0L),
        legacyBaselineMigrated = true,
    )

    /**
     * Bound the record: sanitise numbers, compact a
     * baseline that outgrew the effective cap (the
     * effective weight is preserved exactly), drop
     * stale entries for episodes no longer known,
     * and cap the entry count keeping known and
     * most-recent rows. Known episodes with interest
     * are never pruned by age.
     */
    fun prune(
        state: PodcastInterestLedgerState,
        knownEpisodeIds: Set<String>?,
        nowMs: Long,
    ): PodcastInterestLedgerState {
        val cleaned = state.entries.values
            .filter { EPISODE_ID.matches(it.episodeId) }
            .map { entry ->
                var accrued = entry.accruedMs
                    .coerceIn(0L, MAX_ACCRUED_MS)
                var baseline = entry.baselineMs
                    .coerceIn(0L, accrued)
                if (baseline >
                    MAX_EFFECTIVE_PER_EPISODE_MS
                ) {
                    accrued -= baseline
                    baseline = 0L
                }
                var penalty = entry.penaltyMs.coerceIn(
                    0L, MAX_PENALTY_EFFECTIVE_MS * 4L,
                )
                var baselinePenalty = entry.baselinePenaltyMs
                    .coerceIn(0L, penalty)
                if (baselinePenalty >
                    MAX_PENALTY_EFFECTIVE_MS
                ) {
                    penalty -= baselinePenalty
                    baselinePenalty = 0L
                }
                entry.copy(
                    accruedMs = accrued,
                    baselineMs = baseline,
                    penaltyMs = penalty,
                    baselinePenaltyMs = baselinePenalty,
                    lastListenedAtMs = entry
                        .lastListenedAtMs.coerceAtLeast(0L),
                    lastSkipAtMs = entry.lastSkipAtMs
                        .coerceAtLeast(0L),
                    quickSkipCount = entry.quickSkipCount
                        .coerceIn(0, 999),
                )
            }
            .filter { entry ->
                if (knownEpisodeIds == null ||
                    entry.episodeId in knownEpisodeIds
                ) {
                    true
                } else {
                    val lastActivity = maxOf(
                        entry.lastListenedAtMs,
                        entry.lastSkipAtMs,
                    )
                    val hasWeight =
                        entry.effectiveMs > 0L ||
                            entry.effectivePenaltyMs > 0L
                    hasWeight && lastActivity > 0L &&
                        nowMs - lastActivity <=
                        UNKNOWN_ENTRY_KEEP_MS
                }
            }
        val kept = if (cleaned.size <= MAX_ENTRIES) {
            cleaned
        } else {
            cleaned.sortedWith(
                compareByDescending<PodcastInterestEntry> {
                    knownEpisodeIds != null &&
                        it.episodeId in knownEpisodeIds
                }.thenByDescending {
                    maxOf(it.lastListenedAtMs, it.lastSkipAtMs)
                }.thenByDescending { it.effectiveMs }
                    .thenBy { it.episodeId },
            ).take(MAX_ENTRIES)
        }
        return state.copy(
            entries = kept.associateBy { it.episodeId },
        )
    }

    /** Light recency factor for a last-listened time. */
    fun decayFactor(lastListenedAtMs: Long, nowMs: Long): Double {
        if (lastListenedAtMs <= 0L || nowMs <= lastListenedAtMs) {
            return 1.0
        }
        val ageDays = (nowMs - lastListenedAtMs) /
            86_400_000.0
        return maxOf(
            DECAY_FLOOR,
            0.5.pow(ageDays / DECAY_HALF_LIFE_DAYS),
        )
    }

    /**
     * Decayed interest minutes per category, all six
     * keys always present. An entry votes for its
     * episode's CURRENT category when [episodes] is
     * given (a manual reclassify moves its listening
     * with it), else for the category stored at
     * accrual. Quick-skip penalty subtracts, floored
     * so a heard category keeps a positive weight —
     * it sinks, it never disappears. A SKIP-ONLY
     * category (no heard minutes, v4.53 Enh 2) reads
     * signed negative, bounded by
     * [MAX_NEGATIVE_CATEGORY_MINUTES], instead of
     * the penalty being ignored at zero: display
     * percent/bar clamp it to 0 (percents still sum
     * to 100 over the positive fields), ranking
     * sinks it below an unknown field, and reset
     * clears it with every other weight. Phone-only,
     * like the whole ledger.
     */
    fun weights(
        state: PodcastInterestLedgerState,
        episodes: List<PodcastEpisode>?,
        nowMs: Long,
    ): Map<PodcastCategory, Double> {
        val currentCategory = episodes?.associate {
            it.id to PodcastCategoryPlanner
                .displayCategory(it)
        }.orEmpty()
        val heard = PodcastCategory.entries
            .associateWith { 0.0 }.toMutableMap()
        val penalty = PodcastCategory.entries
            .associateWith { 0.0 }.toMutableMap()
        for (entry in state.entries.values) {
            val category = currentCategory[entry.episodeId]
                ?: entry.category
            if (entry.effectiveMs > 0L) {
                heard[category] = (heard[category] ?: 0.0) +
                    entry.effectiveMs / 60_000.0 *
                    decayFactor(entry.lastListenedAtMs, nowMs)
            }
            if (entry.effectivePenaltyMs > 0L) {
                val skipAt = entry.lastSkipAtMs
                    .takeIf { it > 0L }
                    ?: entry.lastListenedAtMs
                penalty[category] =
                    (penalty[category] ?: 0.0) +
                    entry.effectivePenaltyMs / 60_000.0 *
                    decayFactor(skipAt, nowMs)
            }
        }
        return PodcastCategory.entries.associateWith { category ->
            val gross = heard[category] ?: 0.0
            if (gross <= 0.0) {
                // Skip-only signed (v4.53 Enh 2).
                -minOf(
                    penalty[category] ?: 0.0,
                    MAX_NEGATIVE_CATEGORY_MINUTES,
                )
            } else {
                maxOf(
                    gross - (penalty[category] ?: 0.0),
                    minOf(gross, MIN_CATEGORY_MINUTES),
                )
            }
        }
    }

    /**
     * Most recent real listening per category (all
     * six keys, 0 = never / only reset-away listening).
     */
    fun lastListenedAtMs(
        state: PodcastInterestLedgerState,
        episodes: List<PodcastEpisode>?,
    ): Map<PodcastCategory, Long> {
        val currentCategory = episodes?.associate {
            it.id to PodcastCategoryPlanner
                .displayCategory(it)
        }.orEmpty()
        val result = PodcastCategory.entries
            .associateWith { 0L }.toMutableMap()
        for (entry in state.entries.values) {
            if (entry.effectiveMs <= 0L) continue
            val category = currentCategory[entry.episodeId]
                ?: entry.category
            if (entry.lastListenedAtMs >
                (result[category] ?: 0L)
            ) {
                result[category] = entry.lastListenedAtMs
            }
        }
        return result
    }

    // ---- Codec: header + one tab row per episode ----

    fun encode(state: PodcastInterestLedgerState): String {
        val header = listOf(
            "v1",
            state.seededAtMs.coerceAtLeast(0L).toString(),
            state.resetAtMs.coerceAtLeast(0L).toString(),
            if (state.legacyBaselineMigrated) "1" else "0",
        ).joinToString("\t")
        val rows = state.entries.values
            .sortedBy { it.episodeId }
            .map { entry ->
                listOf(
                    entry.episodeId,
                    entry.category.name,
                    entry.accruedMs.toString(),
                    entry.baselineMs.toString(),
                    entry.penaltyMs.toString(),
                    entry.baselinePenaltyMs.toString(),
                    entry.lastListenedAtMs.toString(),
                    entry.lastSkipAtMs.toString(),
                    entry.quickSkipCount.toString(),
                ).joinToString("\t")
            }
        return (listOf(header) + rows).joinToString("\n")
    }

    /** Tolerant decode: bad rows drop, never a crash. */
    fun decode(raw: String?): PodcastInterestLedgerState {
        if (raw.isNullOrBlank()) {
            return PodcastInterestLedgerState()
        }
        val lines = raw.lineSequence()
            .filter { it.isNotBlank() }.toList()
        val header = lines.firstOrNull()?.split("\t")
            ?: return PodcastInterestLedgerState()
        if (header.size != 4 || header[0] != "v1") {
            return PodcastInterestLedgerState()
        }
        val entries = LinkedHashMap<String, PodcastInterestEntry>()
        for (line in lines.drop(1)) {
            val entry = parseEntry(line) ?: continue
            if (entry.episodeId !in entries) {
                entries[entry.episodeId] = entry
            }
        }
        return PodcastInterestLedgerState(
            entries = entries,
            seededAtMs = header[1].toLongOrNull()
                ?.coerceAtLeast(0L) ?: 0L,
            resetAtMs = header[2].toLongOrNull()
                ?.coerceAtLeast(0L) ?: 0L,
            legacyBaselineMigrated = header[3] == "1",
        )
    }

    /**
     * Strict whole-file validity for the vault: a
     * corrupt or hand-edited file quarantines whole
     * (bytes preserved) instead of being silently
     * overwritten as if the smaller set were truth.
     */
    fun isValidEncoded(raw: String): Boolean {
        if (raw.length > MAX_FILE_CHARS || raw.isBlank()) {
            return false
        }
        val lines = raw.lineSequence()
            .filter { it.isNotBlank() }.toList()
        if (lines.isEmpty() ||
            lines.size - 1 > MAX_ENTRIES
        ) {
            return false
        }
        val header = lines.first().split("\t")
        if (header.size != 4 || header[0] != "v1" ||
            header[1].toLongOrNull()
                ?.let { it >= 0L } != true ||
            header[2].toLongOrNull()
                ?.let { it >= 0L } != true ||
            header[3] !in setOf("0", "1")
        ) {
            return false
        }
        val seen = HashSet<String>()
        return lines.drop(1).all { line ->
            val entry = parseEntry(line)
            entry != null && seen.add(entry.episodeId)
        }
    }

    private fun parseEntry(
        line: String,
    ): PodcastInterestEntry? {
        val parts = line.split("\t")
        if (parts.size != 9 ||
            !EPISODE_ID.matches(parts[0])
        ) {
            return null
        }
        val category = PodcastCategory.fromStored(parts[1])
            ?: return null
        val numbers = parts.drop(2).map {
            it.toLongOrNull() ?: return null
        }
        val accrued = numbers[0]
        val baseline = numbers[1]
        val penalty = numbers[2]
        val baselinePenalty = numbers[3]
        if (accrued !in 0L..MAX_ACCRUED_MS ||
            baseline !in 0L..accrued ||
            penalty !in 0L..MAX_PENALTY_EFFECTIVE_MS * 4L ||
            baselinePenalty !in 0L..penalty ||
            numbers[4] < 0L || numbers[5] < 0L ||
            numbers[6] !in 0L..999L
        ) {
            return null
        }
        return PodcastInterestEntry(
            episodeId = parts[0],
            category = category,
            accruedMs = accrued,
            baselineMs = baseline,
            penaltyMs = penalty,
            baselinePenaltyMs = baselinePenalty,
            lastListenedAtMs = numbers[4],
            lastSkipAtMs = numbers[5],
            quickSkipCount = numbers[6].toInt(),
        )
    }
}

/**
 * Turns live position observations into counted
 * playing steps — the only door interest accrues
 * through. The first observation of an episode only
 * anchors (a resume point is not listening), a step
 * counts only while the previous observation was
 * playing, the position moved forward by a small
 * step, and the step is plausible for the wall
 * time at podcast speeds. A seek jump, a paused
 * scrub and a clock jump re-anchor and count
 * nothing; a rewind re-anchors and erases nothing,
 * so replaying the rewound stretch counts again.
 * Mark-played never reaches this class at all.
 */
class PodcastInterestAccrualSession {

    private var anchorId: String? = null
    private var anchorPositionMs: Long = 0L
    private var anchorAtMs: Long = 0L
    private var anchorPlaying: Boolean = false
    private var sessionPlayed: Boolean = false
    private var sessionAccruedMs: Long = 0L

    /** Counted ms for the anchored episode this session. */
    val currentSessionAccruedMs: Long
        get() = sessionAccruedMs

    /**
     * Observe the player. Returns the accrual to
     * persist, or null when this observation counted
     * nothing (anchor, seek, rewind, pause, switch).
     * A pause observation still counts the small
     * step played since the last tick.
     */
    fun observe(
        episode: PodcastEpisode,
        positionMs: Long,
        durationMs: Long,
        isPlaying: Boolean,
        nowMs: Long,
    ): PodcastInterestAccrual? {
        val duration = when {
            durationMs > 0L -> durationMs
            episode.durationMs > 0L -> episode.durationMs
            else -> 0L
        }
        val position = positionMs.coerceAtLeast(0L).let {
            if (duration > 0L) it.coerceAtMost(duration) else it
        }
        if (anchorId != episode.id) {
            anchor(episode.id, position, nowMs, isPlaying)
            return null
        }
        val delta = position - anchorPositionMs
        val wallMs = nowMs - anchorAtMs
        val countable = anchorPlaying &&
            delta in 1L..PodcastInterestLedgerPolicy.MAX_STEP_MS &&
            wallMs >= 0L &&
            delta <= wallMs *
            PodcastInterestLedgerPolicy.MAX_SPEED_FACTOR +
            PodcastInterestLedgerPolicy.STEP_SLACK_MS
        anchor(episode.id, position, nowMs, isPlaying)
        if (!countable) return null
        sessionAccruedMs += delta
        return PodcastInterestAccrual(
            episodeId = episode.id,
            category = PodcastCategoryPlanner
                .displayCategory(episode),
            deltaMs = delta,
            atMs = nowMs.coerceAtLeast(0L),
            durationMs = duration,
            // Pause observation (v4.48 Enh1): the step
            // just played flushes at once instead of
            // waiting out the buffer window.
            flushNow = !isPlaying,
        )
    }

    /**
     * The user left this episode (switch / stop /
     * next — never a plain pause). Returns a quick
     * skip when it was played but barely heard and
     * not finished; clears the anchor either way.
     */
    fun finish(
        episode: PodcastEpisode,
        positionMs: Long,
        durationMs: Long,
        nowMs: Long,
    ): PodcastInterestQuickSkip? {
        if (anchorId != episode.id) return null
        val duration = when {
            durationMs > 0L -> durationMs
            episode.durationMs > 0L -> episode.durationMs
            else -> 0L
        }
        val finished = duration > 0L &&
            positionMs >= duration -
            PodcastEpisodePlanner.FINISHED_MARGIN_MS
        val skip = if (sessionPlayed && !finished &&
            sessionAccruedMs <=
            PodcastInterestLedgerPolicy
                .QUICK_SKIP_MAX_SESSION_MS
        ) {
            PodcastInterestQuickSkip(
                episodeId = episode.id,
                category = PodcastCategoryPlanner
                    .displayCategory(episode),
                sessionListenedMs = sessionAccruedMs,
                atMs = nowMs.coerceAtLeast(0L),
            )
        } else {
            null
        }
        resetAnchor()
        return skip
    }

    /** Forget the anchor (explicit seek, stop, switch). */
    fun resetAnchor() {
        anchorId = null
        anchorPositionMs = 0L
        anchorAtMs = 0L
        anchorPlaying = false
        sessionPlayed = false
        sessionAccruedMs = 0L
    }

    private fun anchor(
        episodeId: String,
        positionMs: Long,
        nowMs: Long,
        isPlaying: Boolean,
    ) {
        if (anchorId != episodeId) {
            sessionPlayed = false
            sessionAccruedMs = 0L
        }
        anchorId = episodeId
        anchorPositionMs = positionMs
        anchorAtMs = nowMs
        anchorPlaying = isPlaying
        if (isPlaying) sessionPlayed = true
    }
}

/**
 * Phone-only file store for the ledger, in
 * `noBackupFilesDir` through the vault's atomic
 * fsynced write (the commit): Android auto-backup,
 * device transfer and the app's own backup never
 * see it. Mutators fail closed on an unreadable
 * record — corrupt bytes quarantine aside and are
 * never overwritten as if empty; only the user's
 * explicit [reset] may rebuild it.
 *
 * Flush throttle (v4.48 Enh1): playing ticks accrue
 * in memory and reach disk at most once a minute
 * ([FLUSH_INTERVAL_MS]), plus at once on pause
 * ([PodcastInterestAccrual.flushNow]), on episode
 * switch, on a quick-skip finish and before
 * seed/reset. A scheduled flush bounds the crash
 * window: a process death loses at most the last
 * minute of accrual, never the ledger, and the
 * buffered total is applied in full (chunked under
 * the per-step clamp), so throttling drops nothing.
 */
class PodcastInterestLedgerStore internal constructor(
    private val file: File,
    private val legacyPrefs: SharedPreferences? = null,
) {

    constructor(context: Context) : this(
        File(context.noBackupFilesDir, FILE_NAME),
        context.getSharedPreferences(
            LEGACY_PREFS, Context.MODE_PRIVATE,
        ),
    )

    enum class LoadOutcome { ABSENT, PRESENT, UNREADABLE }

    data class Loaded(
        val state: PodcastInterestLedgerState,
        val outcome: LoadOutcome,
    )

    data class SeedResult(
        val state: PodcastInterestLedgerState,
        val writeOk: Boolean,
        val seededNow: Boolean,
        val legacyCleared: Boolean,
    )

    fun loaded(): Loaded =
        when (val outcome = AiVault.readOutcome(file) {
            PodcastInterestLedgerPolicy.isValidEncoded(it)
        }) {
            is AiVault.ReadOutcome.Text -> Loaded(
                PodcastInterestLedgerPolicy.decode(outcome.text),
                LoadOutcome.PRESENT,
            )
            AiVault.ReadOutcome.Absent -> Loaded(
                PodcastInterestLedgerState(),
                LoadOutcome.ABSENT,
            )
            AiVault.ReadOutcome.Unreadable -> Loaded(
                PodcastInterestLedgerState(),
                LoadOutcome.UNREADABLE,
            )
        }

    fun load(): PodcastInterestLedgerState = loaded().state

    /**
     * Weights only when a ledger really exists, so
     * ordering callers keep their legacy order until
     * the seed/accrual wiring has run.
     */
    fun weightsIfPresent(
        episodes: List<PodcastEpisode>,
        nowMs: Long,
    ): Map<PodcastCategory, Double>? {
        val loaded = loaded()
        return if (loaded.outcome == LoadOutcome.PRESENT) {
            PodcastInterestLedgerPolicy.weights(
                loaded.state, episodes, nowMs,
            )
        } else {
            null
        }
    }

    /**
     * Seed once + fold the old baseline in. The old
     * place is cleared (via [clearLegacy]) only
     * after the no-backup write lands; a failed
     * write leaves the legacy baseline exactly where
     * it was. Already-seeded is a no-op that still
     * cleans a leftover legacy key.
     */
    fun ensureSeeded(
        episodes: List<PodcastEpisode>,
        legacyBaseline: Map<String, Long>,
        nowMs: Long,
        clearLegacy: () -> Boolean = { true },
    ): SeedResult = synchronized(LOCK) {
        // Buffered accrual lands before the seed's
        // max() so seeded + pending can never
        // double-count the same listening (Enh1).
        flushPendingLocked()
        val loaded = loaded()
        if (loaded.outcome == LoadOutcome.UNREADABLE) {
            return SeedResult(
                loaded.state,
                writeOk = false,
                seededNow = false,
                legacyCleared = false,
            )
        }
        if (loaded.state.seededAtMs > 0L) {
            return SeedResult(
                loaded.state,
                writeOk = true,
                seededNow = false,
                legacyCleared =
                if (legacyBaseline.isEmpty()) {
                    true
                } else {
                    runCatching { clearLegacy() }
                        .getOrDefault(false)
                },
            )
        }
        val seeded = PodcastInterestLedgerPolicy.seed(
            loaded.state, episodes, legacyBaseline, nowMs,
        )
        val writeOk = saveLocked(
            seeded,
            episodes.map { it.id }.toSet(),
            nowMs,
        )
        SeedResult(
            state = if (writeOk) seeded else loaded.state,
            writeOk = writeOk,
            seededNow = writeOk,
            legacyCleared = writeOk &&
                runCatching { clearLegacy() }
                    .getOrDefault(false),
        )
    }

    /**
     * Migrate the v4.46 baseline from its old
     * SharedPreferences home: read it, seed/fold it
     * into the no-backup ledger, then remove the old
     * key with commit(). Safe to call on every start;
     * after the first success it is a no-op.
     */
    fun migrateLegacyBaseline(
        episodes: List<PodcastEpisode>,
        nowMs: Long,
    ): SeedResult = ensureSeeded(
        episodes = episodes,
        legacyBaseline = readLegacyBaseline(),
        nowMs = nowMs,
        clearLegacy = { clearLegacyBaseline() },
    )

    /** Old baseline map, exactly as v4.46 stored it. */
    fun readLegacyBaseline(): Map<String, Long> {
        val raw = legacyPrefs
            ?.getString(LEGACY_KEY, null) ?: return emptyMap()
        return raw.lineSequence().mapNotNull { line ->
            val parts = line.split("\t")
            val ms = parts.getOrNull(1)?.toLongOrNull()
            if (parts[0].isBlank() || ms == null) {
                null
            } else {
                parts[0] to ms.coerceAtLeast(0L)
            }
        }.toMap()
    }

    /** Remove the old baseline key; commit, not apply. */
    fun clearLegacyBaseline(): Boolean {
        val prefs = legacyPrefs ?: return false
        if (!prefs.contains(LEGACY_KEY)) return true
        return prefs.edit().remove(LEGACY_KEY).commit()
    }

    /**
     * Accept one counted playing step (v4.48 Enh1
     * flush throttle). Steps buffer in memory —
     * merged per episode, nothing dropped — and
     * reach disk when any of these is true: the
     * pause step ([PodcastInterestAccrual.flushNow]),
     * an episode switch (a different episode's step
     * arrives), [FLUSH_INTERVAL_MS] since the last
     * flush, or the scheduled flush a minute after
     * buffering began (the bounded crash window: a
     * process death loses at most that minute of
     * accrual). True = accepted (buffered or
     * flushed); false only when a flush was due and
     * the disk write failed — the buffer is kept
     * and retried at the next flush, never dropped.
     */
    fun recordAccrual(
        accrual: PodcastInterestAccrual,
        knownEpisodeIds: Set<String>? = null,
    ): Boolean = synchronized(LOCK) {
        if (accrual.deltaMs <= 0L) return true
        val path = pendingPath()
        val pending = pendingByPath.getOrPut(path) {
            mutableMapOf()
        }
        val switchFlush = pending.keys.any {
            it != accrual.episodeId
        }
        val prior = pending[accrual.episodeId]
        pending[accrual.episodeId] = PendingAccrual(
            episodeId = accrual.episodeId,
            category = accrual.category,
            // v4.51 Enh 4: each step keeps its own
            // atMs. Merging into one total stamped with
            // the LAST step's time would let pre-reset
            // listening ride in under a post-reset
            // stamp and resurrect cleared bars.
            chunks = (prior?.chunks ?: emptyList()) +
                (accrual.atMs.coerceAtLeast(0L) to
                    accrual.deltaMs),
            totalDeltaMs = (prior?.totalDeltaMs ?: 0L) +
                accrual.deltaMs,
            lastAtMs = maxOf(
                prior?.lastAtMs ?: 0L,
                accrual.atMs.coerceAtLeast(0L),
            ),
            durationMs = if (accrual.durationMs > 0L) {
                accrual.durationMs
            } else {
                prior?.durationMs ?: 0L
            },
            knownEpisodeIds = knownEpisodeIds
                ?: prior?.knownEpisodeIds,
        )
        val lastFlushAtMs = lastFlushAtByPath[path] ?: 0L
        val due = accrual.flushNow || switchFlush ||
            lastFlushAtMs == 0L ||
            accrual.atMs - lastFlushAtMs >=
            FLUSH_INTERVAL_MS
        if (due) {
            flushPendingLocked()
        } else {
            scheduleFlushLocked(path)
            true
        }
    }

    /**
     * Flush buffered accrual to disk now (pause /
     * stop / switch doors and readers that need the
     * disk truth). True when nothing is buffered or
     * the write landed; a failed write keeps the
     * buffer for the next attempt.
     */
    fun flushPending(): Boolean = synchronized(LOCK) {
        flushPendingLocked()
    }

    /** Buffered ms not yet on disk (diagnostics/tests). */
    fun pendingAccruedMs(): Long = synchronized(LOCK) {
        pendingByPath[pendingPath()]?.values
            ?.sumOf { it.totalDeltaMs } ?: 0L
    }

    /** Caller holds LOCK. */
    private fun flushPendingLocked(): Boolean {
        val path = pendingPath()
        val pending = pendingByPath[path]
        if (pending.isNullOrEmpty()) return true
        val loaded = loaded()
        if (loaded.outcome == LoadOutcome.UNREADABLE) {
            // Fail closed, buffer kept: never overwrite
            // a record we cannot read.
            return false
        }
        var state = loaded.state
        var latestAtMs = 0L
        val knownIds = mutableSetOf<String>()
        var anyKnown = false
        for (entry in pending.values) {
            latestAtMs = maxOf(latestAtMs, entry.lastAtMs)
            entry.knownEpisodeIds?.let {
                anyKnown = true
                knownIds += it
            }
            // Apply every buffered step in full, in
            // order, chunked under the per-step clamp
            // so throttling can never shrink listened
            // time. Each step carries its own atMs
            // (v4.51 Enh 4), so the policy drops the
            // pre-reset steps and keeps the post-reset
            // ones exactly.
            for ((chunkAtMs, chunkDeltaMs) in
                entry.chunks) {
                var remaining = chunkDeltaMs
                while (remaining > 0L) {
                    val chunk = minOf(
                        remaining,
                        PodcastInterestLedgerPolicy
                            .MAX_STEP_MS,
                    )
                    state = PodcastInterestLedgerPolicy
                        .recordDelta(
                            state,
                            PodcastInterestAccrual(
                                episodeId = entry.episodeId,
                                category = entry.category,
                                deltaMs = chunk,
                                atMs = chunkAtMs,
                                durationMs =
                                entry.durationMs,
                            ),
                        )
                    remaining -= chunk
                }
            }
        }
        val writeOk = saveLocked(
            state,
            if (anyKnown) knownIds else null,
            latestAtMs,
        )
        if (!writeOk) return false
        pendingByPath.remove(path)
        scheduledFlushByPath.remove(path)?.cancel(false)
        lastFlushAtByPath[path] = maxOf(
            lastFlushAtByPath[path] ?: 0L, latestAtMs,
        )
        return true
    }

    /** Caller holds LOCK; one timer per ledger file. */
    private fun scheduleFlushLocked(path: String) {
        if (scheduledFlushByPath[path]?.isDone == false) {
            return
        }
        val store = PodcastInterestLedgerStore(file)
        scheduledFlushByPath[path] = flushScheduler
            .schedule(
                {
                    runCatching { store.flushPending() }
                },
                FLUSH_INTERVAL_MS,
                TimeUnit.MILLISECONDS,
            )
    }

    private fun pendingPath(): String =
        runCatching { file.canonicalPath }
            .getOrDefault(file.absolutePath)

    /**
     * Really-played effective ms per episode, only
     * when a ledger really exists (v4.48 Core 3):
     * null = no ledger yet, so profile callers keep
     * the legacy weight; a present ledger with no
     * row for an episode means zero accrued — seek
     * and mark-played weigh nothing.
     */
    fun accruedEffectiveMsIfPresent():
        Map<String, Long>? {
        val loaded = loaded()
        return if (loaded.outcome == LoadOutcome.PRESENT) {
            loaded.state.entries.mapValues {
                it.value.effectiveMs
            }
        } else {
            null
        }
    }

    /** Persist one quick-skip penalty. */
    fun recordQuickSkip(
        skip: PodcastInterestQuickSkip,
        knownEpisodeIds: Set<String>? = null,
    ): Boolean = synchronized(LOCK) {
        // Switch/stop door (Enh1): buffered listening
        // lands before the skip penalty, in order.
        flushPendingLocked()
        mutateLocked(knownEpisodeIds, skip.atMs) {
            PodcastInterestLedgerPolicy
                .recordQuickSkip(it, skip)
        }
    }

    /**
     * Explicit user reset: baseline snapshot lands
     * (commit), then any leftover legacy key clears.
     * The one mutator allowed to rebuild an
     * unreadable record — quarantined bytes stay.
     */
    fun reset(nowMs: Long): Boolean = synchronized(LOCK) {
        // Buffered pre-reset listening flushes first
        // so the baseline covers it; if that flush
        // cannot land (unreadable record), the buffer
        // is cleared by this explicit reset instead of
        // resurrecting pre-reset interest afterwards.
        flushPendingLocked()
        pendingByPath.remove(pendingPath())
        scheduledFlushByPath.remove(pendingPath())
            ?.cancel(false)
        val loaded = loaded()
        val reset = PodcastInterestLedgerPolicy.reset(
            loaded.state, nowMs,
        )
        val writeOk = saveLocked(reset, null, nowMs)
        if (writeOk) {
            runCatching { clearLegacyBaseline() }
        }
        writeOk
    }

    /**
     * Commit a whole state (prune + cap first) by
     * atomic fsynced rename. Explicit caller state
     * only; day-to-day accrual uses the mutators.
     */
    fun save(
        state: PodcastInterestLedgerState,
        knownEpisodeIds: Set<String>?,
        nowMs: Long,
    ): Boolean = synchronized(LOCK) {
        saveLocked(state, knownEpisodeIds, nowMs)
    }

    /** Caller holds LOCK. */
    private fun mutateLocked(
        knownEpisodeIds: Set<String>?,
        nowMs: Long,
        transform: (PodcastInterestLedgerState) ->
        PodcastInterestLedgerState,
    ): Boolean {
        val loaded = loaded()
        if (loaded.outcome == LoadOutcome.UNREADABLE) {
            // Fail closed: never overwrite a record we
            // cannot read with an empty-derived one.
            return false
        }
        return saveLocked(
            transform(loaded.state),
            knownEpisodeIds,
            nowMs,
        )
    }

    private fun saveLocked(
        state: PodcastInterestLedgerState,
        knownEpisodeIds: Set<String>?,
        nowMs: Long,
    ): Boolean {
        val pruned = PodcastInterestLedgerPolicy.prune(
            state, knownEpisodeIds, nowMs,
        )
        return AiVault.writeResult(
            file,
            PodcastInterestLedgerPolicy.encode(pruned),
        ) {
            PodcastInterestLedgerPolicy.isValidEncoded(it)
        }.ok
    }

    /** One episode's buffered, not-yet-flushed steps. */
    private data class PendingAccrual(
        val episodeId: String,
        val category: PodcastCategory,
        /** (atMs, deltaMs) per buffered step, in order. */
        val chunks: List<Pair<Long, Long>>,
        val totalDeltaMs: Long,
        val lastAtMs: Long,
        val durationMs: Long,
        val knownEpisodeIds: Set<String>?,
    )

    companion object {
        const val FILE_NAME = "podcast-interest-ledger.v1"

        /**
         * Accrual flush throttle (v4.48 Enh1): disk at
         * most once a minute while playing, and the
         * crash window is bounded to that minute.
         */
        const val FLUSH_INTERVAL_MS = 60_000L

        // Buffer shared across store instances (the
        // playback service and the ViewModel each hold
        // their own store for the same file), keyed by
        // canonical path. Memory only: taste in the
        // buffer never enters backup or a prompt.
        private val pendingByPath =
            mutableMapOf<String, MutableMap<String, PendingAccrual>>()
        private val lastFlushAtByPath =
            mutableMapOf<String, Long>()
        private val scheduledFlushByPath =
            mutableMapOf<String, ScheduledFuture<*>>()

        /** One daemon timer for the bounded window. */
        private val flushScheduler =
            Executors.newSingleThreadScheduledExecutor { task ->
                Thread(task, "podcast-interest-flush")
                    .apply { isDaemon = true }
            }

        /** v4.46 baseline home, migrated then cleared. */
        const val LEGACY_PREFS = "podcast-category-interest"
        const val LEGACY_KEY = "baseline_v1"

        private val LOCK = Any()
    }
}
