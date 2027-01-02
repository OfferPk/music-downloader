package com.offerpk.musicdownloader.download

import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * Podcast priority Wi-Fi queue (v4.63 slice C):
 * when Wi-Fi arrives, the auto episodes waiting for
 * it start with the zyada suna (most-listened) show
 * first, instead of plain saved order.
 *
 * Duplicate audit first — what already shipped and
 * is NOT rebuilt here:
 * - [PodcastInterestQueueRanking] (v4.47) orders
 *   which auto candidates get QUEUED at all
 *   (cap-held promotion, backlog prefetch) by
 *   podcast-internal CATEGORY interest. It never
 *   ordered the actual download start: once queued,
 *   [PodcastEpisodePlanner.nextToDownload] took the
 *   first eligible row in saved order, so a show
 *   heard for hours waited behind a never-heard one
 *   whenever its episode was saved later.
 * - Podcast Up Next pin (v4.62 slice A) is the
 *   user's listening order; the download queue
 *   ignored it. Here the pin tartib is barqarar:
 *   pinned episodes keep their exact pin order at
 *   the top and no listening score can pass them.
 * - [PodcastInterestLedgerStore] is the phone-only
 *   really-played record (noBackupFilesDir, never
 *   backup / transfer / Gemini). It stores no show;
 *   the show is joined locally, at decision time,
 *   through the episode rows already on the phone.
 *   No new history file, no new storage, nothing
 *   leaves the phone, and nothing is deleted.
 * - The per-song [com.offerpk.musicdownloader.data
 *   .ListeningLedgerPolicy] is Songs / Naat /
 *   Qawwali only and is never read here; podcast
 *   categories never mix into those sections.
 *
 * Rules, all pure and local:
 * - Only AUTO-queued, Wi-Fi-gated waiting work is
 *   reordered, and only among the slots that work
 *   already occupies: a manual episode keeps its
 *   exact place (the user's own tap is never
 *   pushed back by history), and with no history
 *   the order is the legacy saved order exactly.
 * - A show's score is its decayed really-played
 *   minutes from the ledger, quick-skip penalty
 *   subtracted (floored, like the category
 *   weights), joined by subscription first and by
 *   normalised show name second. An unknown show
 *   scores 0 and blank shows never pool together.
 * - Ordering uses log(hours heard) plus the
 *   bounded age anti-starve boost
 *   ([PodcastInterestQueueRanking.ageBoost]): a
 *   show heard for hours still goes first, but a
 *   long-waiting episode is never starved forever
 *   by fresh episodes of a lightly-heard show.
 * - Gates are untouched: this only orders episodes
 *   the existing Wi-Fi / budget / schedule /
 *   storage / charging gates already allow to
 *   start. A pinned or much-heard episode held by
 *   a gate never bypasses it, and a running
 *   download is never interrupted or reordered.
 */
object PodcastWifiPriorityQueue {

    /**
     * Stable local identity of an episode's show:
     * its subscription when it has one (a renamed
     * show stays the same show), else its normalised
     * show name, else blank = unknown, never pooled.
     */
    fun showKey(episode: PodcastEpisode): String {
        val subscription =
            episode.sourceSubscriptionUrl.trim()
        if (subscription.isNotEmpty()) {
            return "sub:$subscription"
        }
        val show = episode.show.trim().lowercase()
            .replace(Regex("\\s+"), " ")
        return if (show.isEmpty()) "" else "show:$show"
    }

    /**
     * Decayed really-played minutes per show, from
     * the phone-only ledger joined through [episodes]
     * (every row counts, played included — that is
     * the history). An entry whose episode row is
     * gone cannot name its show and is ignored,
     * never guessed. Quick-skip penalty subtracts
     * but a heard show keeps a small positive floor,
     * exactly like the category weights.
     */
    fun showScores(
        episodes: List<PodcastEpisode>,
        state: PodcastInterestLedgerState,
        nowMs: Long,
    ): Map<String, Double> {
        if (state.entries.isEmpty()) return emptyMap()
        val keyByEpisodeId = HashMap<String, String>()
        for (episode in episodes) {
            if (episode.id.isNotBlank() &&
                episode.id !in keyByEpisodeId
            ) {
                keyByEpisodeId[episode.id] = showKey(episode)
            }
        }
        val heard = HashMap<String, Double>()
        val penalty = HashMap<String, Double>()
        for (entry in state.entries.values) {
            val key = keyByEpisodeId[entry.episodeId]
                ?: continue
            if (key.isEmpty()) continue
            if (entry.effectiveMs > 0L) {
                heard[key] = (heard[key] ?: 0.0) +
                    entry.effectiveMs / 60_000.0 *
                    PodcastInterestLedgerPolicy.decayFactor(
                        entry.lastListenedAtMs, nowMs,
                    )
            }
            if (entry.effectivePenaltyMs > 0L) {
                val skipAt = entry.lastSkipAtMs
                    .takeIf { it > 0L }
                    ?: entry.lastListenedAtMs
                penalty[key] = (penalty[key] ?: 0.0) +
                    entry.effectivePenaltyMs / 60_000.0 *
                    PodcastInterestLedgerPolicy.decayFactor(
                        skipAt, nowMs,
                    )
            }
        }
        return heard.mapValues { (key, gross) ->
            if (gross <= 0.0) {
                0.0
            } else {
                max(
                    gross - (penalty[key] ?: 0.0),
                    min(
                        gross,
                        PodcastInterestLedgerPolicy
                            .MIN_CATEGORY_MINUTES,
                    ),
                )
            }
        }.filterValues { it > 0.0 }
    }

    /** Pinned in Up Next and still unplayed. */
    fun isPinned(episode: PodcastEpisode): Boolean =
        episode.upNextPinned &&
            episode.upNextOrder >= 0 &&
            !episode.played

    /**
     * Auto work waiting under a Wi-Fi rule: the
     * per-show rule, a forced Wi-Fi promise, a
     * WAITING_WIFI stamp, or the global Wi-Fi-only
     * setting. Manual work is never in this cohort.
     */
    fun isWifiPriorityWork(
        episode: PodcastEpisode,
        globalWifiOnly: Boolean,
    ): Boolean =
        episode.autoQueued &&
            PodcastEpisodePlanner
                .isQueuedForDownload(episode.status) &&
            (globalWifiOnly || episode.autoWifiOnly ||
                episode.forcedWifiOnly ||
                episode.status ==
                PodcastDownloadStatus.WAITING_WIFI)

    /**
     * Ordering score inside the Wi-Fi cohort; higher
     * starts sooner. Log hours keep a much-heard
     * show clearly first (past ~3.5 hours heard, no
     * waiting age passes it) without letting a huge
     * history crush the bounded anti-starve age
     * boost. No clock (nowMs <= 0) = no age boost.
     */
    fun orderingScore(
        episode: PodcastEpisode,
        showScores: Map<String, Double>,
        nowMs: Long,
    ): Double {
        val minutes = (showScores[showKey(episode)] ?: 0.0)
            .coerceAtLeast(0.0)
        val age = if (nowMs > 0L) {
            PodcastInterestQueueRanking.ageBoost(
                episode.addedAtMs, nowMs,
            )
        } else {
            0.0
        }
        return ln(1.0 + minutes / 60.0) + age
    }

    /**
     * Waiting episodes in start order: pinned first
     * in exact pin order, then the rest with the
     * Wi-Fi cohort reordered by [orderingScore]
     * inside its own slots only — every other row
     * keeps its saved place. Duplicate or blank ids
     * show once (first row wins), like the queue
     * screen. Nothing is removed or deleted; the
     * caller still applies every gate.
     */
    fun orderedWaiting(
        episodes: List<PodcastEpisode>,
        showScores: Map<String, Double> = emptyMap(),
        globalWifiOnly: Boolean = false,
        nowMs: Long = 0L,
    ): List<PodcastEpisode> {
        val seen = HashSet<String>()
        val waiting = episodes.withIndex().filter { row ->
            row.value.id.isNotBlank() &&
                seen.add(row.value.id) &&
                PodcastEpisodePlanner
                    .isQueuedForDownload(row.value.status)
        }
        val pinned = waiting
            .filter { isPinned(it.value) }
            .sortedWith(
                compareBy<IndexedValue<PodcastEpisode>> {
                    it.value.upNextOrder
                }.thenBy { it.index },
            )
        val pinnedIds = pinned.map { it.value.id }.toSet()
        val rest = waiting.filter {
            it.value.id !in pinnedIds
        }
        // No history at all: the Wi-Fi cohort keeps
        // saved order exactly (age alone never
        // reorders a queue history knows nothing of).
        val wifiRows = rest.filter {
            isWifiPriorityWork(it.value, globalWifiOnly)
        }
        val wifiSorted = if (showScores.isEmpty()) {
            wifiRows
        } else {
            wifiRows.sortedWith(
                compareByDescending<
                    IndexedValue<PodcastEpisode>> {
                    orderingScore(it.value, showScores, nowMs)
                }.thenBy { it.index },
            )
        }
        var nextWifi = 0
        val filled = rest.map { row ->
            if (isWifiPriorityWork(row.value, globalWifiOnly)) {
                wifiSorted[nextWifi++].value
            } else {
                row.value
            }
        }
        return pinned.map { it.value } + filled
    }

    /**
     * The next episode to start among [eligible]
     * (already gate-filtered, saved order), or null.
     */
    fun nextEligible(
        eligible: List<PodcastEpisode>,
        showScores: Map<String, Double> = emptyMap(),
        globalWifiOnly: Boolean = false,
        nowMs: Long = 0L,
    ): PodcastEpisode? = orderedWaiting(
        eligible, showScores, globalWifiOnly, nowMs,
    ).firstOrNull()
}
