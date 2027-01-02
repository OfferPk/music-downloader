package com.offerpk.musicdownloader.download

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Podcast episode manager state (v2.61).
 *
 * This is deliberately separate from the Songs / Naat / Qawwali
 * library: an episode is never a [com.offerpk.musicdownloader.data.Song],
 * never enters a category queue, and its downloaded file lives in a
 * podcast-only folder. The planner below is pure (no Android, no
 * file system) so queue order, Wi-Fi gating, resume points,
 * played/unplayed, per-show storage and delete safety can all be
 * unit-tested without a device.
 */
enum class PodcastDownloadStatus {
    NOT_DOWNLOADED,
    QUEUED,
    WAITING_WIFI,

    /** Mobile-data budget used up (v2.67); waits like WAITING_WIFI. */
    WAITING_BUDGET,

    /**
     * Download scheduler (v2.74): outside the window, in quiet
     * hours, or waiting for Wi-Fi/charging. Waits like
     * WAITING_WIFI, in the podcast queue only — never a song.
     */
    WAITING_SCHEDULE,
    DOWNLOADING,
    DOWNLOADED,
    FAILED,
}

data class PodcastEpisode(
    /** YouTube video id — the stable identity of the episode. */
    val id: String,
    val url: String,
    val title: String,
    /** Channel / show name; blank until resolved. */
    val show: String = "",
    val durationMs: Long = 0L,
    /** Per-episode resume point. */
    val positionMs: Long = 0L,
    val played: Boolean = false,
    val status: PodcastDownloadStatus = PodcastDownloadStatus.NOT_DOWNLOADED,
    /** File name inside the podcast-only folder, never a path. */
    val fileName: String? = null,
    val sizeBytes: Long = 0L,
    /** 0..100 while downloading, -1 when unknown. */
    val progressPercent: Int = -1,
    val addedAtMs: Long = 0L,
    /**
     * Subscription auto-download Wi-Fi rule (v2.84): this episode
     * may only start on unmetered Wi-Fi, even when the global
     * Download-only-on-Wi-Fi setting is off. A manual Download
     * tap clears it — the user's explicit choice wins.
     */
    val autoWifiOnly: Boolean = false,
    /** Subscription that brought this episode (v3.76); blank = manual. */
    val sourceSubscriptionUrl: String = "",
    /** Persisted Download Now Anyway (v3.81): beats scheduler only. */
    val scheduleOverride: Boolean = false,
    /** Queued by subscription auto-download, not a manual tap (v3.81). */
    val autoQueued: Boolean = false,
    /**
     * Held only by the auto-queue flood cap (v3.84): the
     * subscription wanted it auto-downloaded, but the
     * 3-per-check / 10-global cap was full. When a slot
     * opens it promotes itself; a manual tap, unsubscribe
     * or auto-download off clears it. Never a delete.
     */
    val capHeld: Boolean = false,
    /**
     * Forced Wi-Fi-only promise (v4.45, Core 5): set
     * when an enqueue forces Wi-Fi-only (backlog
     * prefetch always does), separate from the
     * per-show [autoWifiOnly] rule. Turning the
     * show's Wi-Fi rule off clears only the show
     * rule — this forced promise still gates the
     * episode on metered data. Only the user's own
     * explicit manual Download tap clears both.
     * Legacy rows (saved before this field) decode
     * with false and keep their old behaviour
     * exactly: their [autoWifiOnly] alone gates
     * them, and the show toggle releases them as
     * before.
     */
    val forcedWifiOnly: Boolean = false,
    /**
     * Podcast-internal category (v4.46): Music /
     * Podcast / ISP / Business / News / Others.
     * Null = not classified yet (every legacy row).
     * This label never changes playback, which
     * stays PODCAST, and never mixes the episode
     * into Songs / Naat / Qawwali.
     */
    val category: PodcastCategory? = null,
    /** Where [category] came from; NONE when null. */
    val categorySource: PodcastCategorySource =
        PodcastCategorySource.NONE,
    /**
     * The user deleted this episode's download
     * (v4.50 Core 5): backlog prefetch and cap-held
     * promotion must never bring it back by
     * themselves. Only the user's own manual
     * Download tap clears it. Played-cleanup is a
     * separate path and never sets it. Legacy rows
     * decode false and keep their old behaviour.
     */
    val userDeleted: Boolean = false,
    /**
     * Per-show charging-only auto rule (v4.58 slice
     * C): this auto-queued episode may only START
     * while the phone is charging. Set when an auto
     * queue/promotion/prefetch carries the show's
     * rule, or retroactively by the toggle on
     * already-queued auto work. A manual Download
     * tap clears it (manual is exempt); a running
     * episode is never stopped by it. Legacy rows
     * decode false, old behaviour exactly.
     */
    val autoChargingOnly: Boolean = false,
    /**
     * Feed description, cleaned and capped (v4.61
     * slice C): topic/guest words for the local
     * title+show+description search. Phone only —
     * never sent to any AI/Gemini, never in a
     * backup, links/e-mails stripped before it is
     * stored. Blank for legacy rows and whenever
     * the feed reported none; search then matches
     * title/show exactly as before.
     */
    val description: String = "",
    /**
     * Podcast Up Next slot (v4.62 slice A): -1 =
     * not in Up Next, else the 0-based listening
     * order. Local only, on this row, so a restart
     * restores the exact queue from the existing
     * episode store. Legacy rows decode -1: an old
     * save never invents a queue.
     */
    val upNextOrder: Int = -1,
    /**
     * Pinned in Up Next (v4.62 slice A): pinned
     * rows form the top segment. Only meaningful
     * while [upNextOrder] >= 0 and unplayed;
     * finishing clears both, the row stays.
     */
    val upNextPinned: Boolean = false,
)

/**
 * Canonical episode URL (v4.43, Core 2). A pasted link
 * can carry token/code/signature parameters; the raw
 * URL used to persist verbatim in the episode store,
 * outliving the paste. The episode id IS the identity,
 * so the only URL ever stored or downloaded is the
 * plain canonical watch URL for that id. Old rows
 * canonicalise in place — status, file and resume
 * point are untouched — and a row whose id cannot
 * canonicalise never downloads a sensitive raw URL.
 */
object PodcastEpisodeUrlPolicy {

    private val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")

    /** Canonical watch URL for a valid id, else null. */
    fun canonicalUrl(id: String): String? =
        id.takeIf { VIDEO_ID.matches(it) }
            ?.let { "https://www.youtube.com/watch?v=$it" }

    /**
     * The URL safe to persist for [episode]: canonical
     * when the id is valid; a clean non-canonical URL
     * only when it carries nothing sensitive; blank
     * otherwise (the row, status and file stay).
     */
    fun persistableUrl(episode: PodcastEpisode): String =
        canonicalUrl(episode.id)
            ?: episode.url.takeUnless {
                SensitiveLinkPolicy
                    .hasCredentialsOrSensitiveParams(it)
            }.orEmpty()

    /** [episode] with its URL canonicalised, nothing else moved. */
    fun canonicalised(episode: PodcastEpisode): PodcastEpisode {
        val url = persistableUrl(episode)
        return if (url == episode.url) {
            episode
        } else {
            episode.copy(url = url)
        }
    }

    /**
     * The URL a download may use, or null: canonical
     * only. A sensitive non-canonical URL never
     * reaches the extractor, whatever an old row holds.
     */
    fun downloadUrl(episode: PodcastEpisode): String? =
        canonicalUrl(episode.id)
}

object PodcastEpisodePlanner {

    /** Below this a resume offer is pointless — start over. */
    const val RESUME_MIN_POSITION_MS = 10_000L

    /** This close to the end counts as finished / played. */
    const val FINISHED_MARGIN_MS = 10_000L

    /**
     * Add or refresh an episode. Refreshing (e.g. the title/show
     * becomes known when streaming starts) must never lose the
     * resume point, played flag or a finished download.
     */
    fun upsert(
        episodes: List<PodcastEpisode>,
        incoming: PodcastEpisode,
    ): List<PodcastEpisode> {
        // v4.43: only the canonical URL ever joins the
        // store; a pasted token-bearing link is reduced
        // to watch?v=id before it can persist.
        val safe = PodcastEpisodeUrlPolicy.canonicalised(incoming)
        val existing = episodes.firstOrNull { it.id == safe.id }
            // v4.46: a brand-new episode (manual add,
            // subscription entry, resolved stream) is
            // classified locally at once, offline too.
            // An incoming category is kept as given; a
            // blank title/show stays unclassified until
            // the real title arrives on refresh.
            ?: return episodes +
                PodcastCategoryClassifier
                    .withLocalCategory(
                        // v4.61 C: only the cleaned,
                        // capped description ever joins
                        // the store (links/e-mails out).
                        safe.copy(
                            description =
                            PodcastTopicGuestFilter
                                .cleanDescription(
                                    safe.description,
                                ),
                        ),
                    )
        return episodes.map { episode ->
            if (episode.id != safe.id) {
                episode
            } else {
                val merged = episode.copy(
                    url = safe.url.ifBlank {
                        PodcastEpisodeUrlPolicy
                            .persistableUrl(episode)
                    },
                    title = incoming.title.ifBlank { episode.title },
                    show = incoming.show.ifBlank { episode.show },
                    // v4.61 C: a refresh carrying a
                    // description fills/replaces it
                    // (cleaned); a refresh without one
                    // never erases the stored text.
                    description = PodcastTopicGuestFilter
                        .cleanDescription(incoming.description)
                        .ifBlank { episode.description },
                    durationMs = if (incoming.durationMs > 0) {
                        incoming.durationMs
                    } else {
                        episode.durationMs
                    },
                    sourceSubscriptionUrl =
                        incoming.sourceSubscriptionUrl.ifBlank {
                            episode.sourceSubscriptionUrl
                        },
                    // v4.46: an existing category is
                    // never overwritten by a refresh —
                    // MANUAL/GEMINI above all. Only an
                    // unclassified row adopts an incoming
                    // category, else it classifies from
                    // the merged title/show below.
                    category = episode.category
                        ?: incoming.category,
                    categorySource = when {
                        episode.category != null ->
                            episode.categorySource
                        incoming.category != null ->
                            incoming.categorySource
                        else -> PodcastCategorySource.NONE
                    },
                )
                PodcastCategoryClassifier
                    .withLocalCategory(merged)
            }
        }
    }

    /**
     * Queue an episode for download. Download-only-on-Wi-Fi is
     * respected here, in one place: with the setting on and a
     * metered connection the episode waits ([WAITING_WIFI]) and is
     * never started. Already downloaded / queued / downloading
     * episodes are left exactly as they are (no double queueing).
     */
    fun enqueue(
        episodes: List<PodcastEpisode>,
        id: String,
        wifiOnly: Boolean,
        metered: Boolean,
        budgetPaused: Boolean = false,
        scheduleBlocked: Boolean = false,
        forceWifiOnly: Boolean = false,
        keepAutoWifiOnly: Boolean = false,
        scheduleOverride: Boolean = false,
        autoQueued: Boolean = false,
        forceChargingOnly: Boolean = false,
    ): List<PodcastEpisode> = episodes.map { episode ->
        if (episode.id != id) {
            episode
        } else if (autoQueued && episode.userDeleted &&
            episode.status ==
            PodcastDownloadStatus.NOT_DOWNLOADED
        ) {
            // v4.50 Core 5: the user deleted this
            // download; no automatic path (prefetch,
            // cap promotion, subscription auto-queue)
            // may bring it back. Only a manual tap
            // (autoQueued = false) queues it again and
            // clears the marker below.
            episode
        } else {
            when (episode.status) {
                PodcastDownloadStatus.DOWNLOADED,
                PodcastDownloadStatus.DOWNLOADING,
                -> episode
                // Already queued (v3.76): a later Wi-Fi-only
                // rule still upgrades the flag in place; the
                // status and partial file stay untouched.
                // v4.45: forcing sets BOTH flags; the
                // user's own explicit manual tap (not
                // auto, not a schedule override) clears
                // BOTH — Chief's will wins. An auto
                // re-queue or a Download Now Anyway
                // override preserves both exactly.
                PodcastDownloadStatus.QUEUED,
                -> episode.copy(
                    capHeld = false,
                    autoWifiOnly = when {
                        forceWifiOnly -> true
                        !autoQueued && !keepAutoWifiOnly ->
                            false
                        else -> episode.autoWifiOnly
                    },
                    forcedWifiOnly = when {
                        forceWifiOnly -> true
                        !autoQueued && !keepAutoWifiOnly ->
                            false
                        else -> episode.forcedWifiOnly
                    },
                    // v4.58 slice C: an auto re-queue
                    // carrying the show's charging rule
                    // sets it; the user's own manual
                    // tap clears it (manual exempt);
                    // a schedule override preserves it.
                    autoChargingOnly = when {
                        forceChargingOnly -> true
                        !autoQueued && !keepAutoWifiOnly ->
                            false
                        else -> episode.autoChargingOnly
                    },
                    scheduleOverride = episode.scheduleOverride ||
                        scheduleOverride,
                    // v4.34: a manual tap (autoQueued =
                    // false) on an auto-queued episode
                    // makes it the user's own job — the
                    // storage halt and auto cap no longer
                    // hold it. An auto re-queue keeps it.
                    autoQueued = autoQueued &&
                        episode.autoQueued,
                    // v4.50 Core 5: a manual tap is the
                    // one door back for a user-deleted
                    // episode; it clears the marker.
                    userDeleted = autoQueued &&
                        episode.userDeleted,
                )
                else -> episode.copy(
                    status = when {
                        scheduleBlocked ->
                            PodcastDownloadStatus.WAITING_SCHEDULE
                        (wifiOnly || forceWifiOnly ||
                            (keepAutoWifiOnly &&
                                (episode.autoWifiOnly ||
                                    episode.forcedWifiOnly)) ||
                            // v4.45: an auto re-queue keeps
                            // the forced promise, so it
                            // still waits on metered data
                            // even when the show rule is
                            // off. A manual tap clears it
                            // below and never waits for it.
                            (autoQueued &&
                                episode.forcedWifiOnly)) &&
                            metered ->
                            PodcastDownloadStatus.WAITING_WIFI
                        budgetPaused ->
                            PodcastDownloadStatus.WAITING_BUDGET
                        else -> PodcastDownloadStatus.QUEUED
                    },
                    progressPercent = -1,
                    // A schedule override (keepAutoWifiOnly,
                    // v3.45) beats the scheduler only: it must
                    // never silently clear a subscription's
                    // Wi-Fi-only rule and start the episode on
                    // metered data. A plain manual Download tap
                    // still clears it — that choice is explicit.
                    autoWifiOnly = forceWifiOnly ||
                        (keepAutoWifiOnly && episode.autoWifiOnly),
                    // v4.45: forcing sets the forced
                    // promise too; a schedule override
                    // or an auto re-queue preserves it;
                    // only the user's explicit manual
                    // tap clears it (with the show
                    // rule above).
                    forcedWifiOnly = forceWifiOnly ||
                        ((keepAutoWifiOnly || autoQueued) &&
                            episode.forcedWifiOnly),
                    // v4.58 slice C: same shape as the
                    // Wi-Fi flags — forced by an auto
                    // queue, preserved by override/auto
                    // re-queue, cleared only by the
                    // user's explicit manual tap.
                    autoChargingOnly = forceChargingOnly ||
                        ((keepAutoWifiOnly || autoQueued) &&
                            episode.autoChargingOnly),
                    scheduleOverride = scheduleOverride,
                    autoQueued = autoQueued,
                    capHeld = false,
                    // v4.50 Core 5: only the manual
                    // Download tap clears the
                    // user-deleted marker.
                    userDeleted = autoQueued &&
                        episode.userDeleted,
                )
            }
        }
    }

    /**
     * The next episode the podcast download queue may start.
     * Null while Wi-Fi-only blocks metered data, or when
     * another episode is already downloading (the podcast
     * queue runs one at a time and never touches the
     * Songs/Naat/Qawwali queues).
     *
     * Order among the gate-eligible (v4.63 slice C,
     * [PodcastWifiPriorityQueue]): pinned episodes first
     * in exact pin order, then auto Wi-Fi work by
     * zyada-suna show inside its own slots, everything
     * else in saved order exactly as before. [showScores]
     * is phone-only listening history already reduced to
     * per-show minutes by the caller; empty (no history /
     * unreadable ledger) keeps the legacy order. The
     * user's own [onlyId] pick always wins over both.
     */
    fun nextToDownload(
        episodes: List<PodcastEpisode>,
        wifiOnly: Boolean,
        metered: Boolean,
        budgetPaused: Boolean = false,
        scheduleBlocked: Boolean = false,
        onlyId: String? = null,
        storageHaltAuto: Boolean = false,
        charging: Boolean = true,
        showScores: Map<String, Double> = emptyMap(),
        nowMs: Long = 0L,
    ): PodcastEpisode? {
        if (episodes.any {
                it.status == PodcastDownloadStatus.DOWNLOADING
            }
        ) {
            return null
        }
        if (wifiOnly && metered) return null
        if (budgetPaused) return null
        // A manual override names one episode: it must never
        // start a different episode that is still waiting for
        // its window.
        val eligible = episodes.filter {
            (onlyId == null || it.id == onlyId) &&
                // Persisted override beats scheduler only (v3.81);
                // Wi-Fi/budget gates above still hold for everyone.
                (!scheduleBlocked || it.scheduleOverride ||
                    it.id == onlyId) &&
                // A subscription Wi-Fi-only episode never starts
                // on metered data; later episodes still may.
                // v4.45: the forced promise gates exactly
                // like the show rule (auto || forced).
                !((it.autoWifiOnly || it.forcedWifiOnly) &&
                    metered) &&
                // v4.34 storage halt: only auto-queued
                // episodes stop; a manual episode behind
                // them still starts.
                !(storageHaltAuto && it.autoQueued) &&
                // v4.58 slice C charging start gate:
                // a charging-only auto episode does
                // not start unplugged; later episodes
                // still may. Manual work (not
                // autoQueued) and the user's own
                // Download Now Anyway pick (onlyId)
                // are exempt.
                !(it.autoChargingOnly && it.autoQueued &&
                    !charging && it.id != onlyId) &&
                (it.status == PodcastDownloadStatus.QUEUED ||
                it.status == PodcastDownloadStatus.WAITING_WIFI ||
                it.status == PodcastDownloadStatus.WAITING_BUDGET ||
                it.status == PodcastDownloadStatus.WAITING_SCHEDULE)
        }
        // The user's own named pick beats pin and
        // history alike; otherwise pin tartib first,
        // then zyada-suna show inside the Wi-Fi
        // cohort's own slots (v4.63 slice C).
        if (onlyId != null) {
            return eligible.firstOrNull { it.id == onlyId }
        }
        return PodcastWifiPriorityQueue.nextEligible(
            eligible,
            showScores = showScores,
            globalWifiOnly = wifiOnly,
            nowMs = nowMs,
        )
    }

    /**
     * Scheduler window closed while episodes were queued
     * (v4.29): every non-override queued/waiting episode
     * becomes WAITING_SCHEDULE, so the schedule wake work
     * has a truthful held row to release when the window
     * opens. A persisted Download Now Anyway override and
     * its Wi-Fi-only rule are preserved exactly; a running
     * or finished episode is never touched.
     */
    fun markScheduleWaiting(
        episodes: List<PodcastEpisode>,
        scheduleBlocked: Boolean = true,
    ): List<PodcastEpisode> {
        if (!scheduleBlocked) return episodes
        return episodes.map { episode ->
            if (!episode.scheduleOverride &&
                episode.status in setOf(
                    PodcastDownloadStatus.QUEUED,
                    PodcastDownloadStatus.WAITING_WIFI,
                    PodcastDownloadStatus.WAITING_BUDGET,
                    PodcastDownloadStatus.WAITING_SCHEDULE,
                )
            ) {
                episode.copy(
                    status =
                    PodcastDownloadStatus.WAITING_SCHEDULE,
                )
            } else {
                episode
            }
        }
    }

    /**
     * Unsubscribe (v3.76): only that subscription's queued /
     * waiting auto episodes leave the queue. Rows, partial
     * files, downloaded and manual episodes stay untouched;
     * a download already running is never interrupted here.
     *
     * Cap-held stale marker (v3.85): a cap-held episode was
     * never queued (NOT_DOWNLOADED, autoQueued = false), so
     * the queued-only rule above used to leave its marker
     * behind forever after unsubscribe / auto-download off.
     * That subscription's cap-held marker now clears in the
     * same pass — the row itself stays listed exactly as
     * before, only the stale auto promise goes. Other
     * subscriptions' held episodes are untouched, so the
     * caller can promote them into the freed slots.
     */
    fun dequeueSubscription(
        episodes: List<PodcastEpisode>,
        sourceSubscriptionUrl: String,
    ): List<PodcastEpisode> {
        if (sourceSubscriptionUrl.isBlank()) return episodes
        return episodes.map { episode ->
            if (episode.sourceSubscriptionUrl !=
                sourceSubscriptionUrl
            ) {
                episode
            } else if (episode.autoQueued &&
                episode.status in setOf(
                    PodcastDownloadStatus.QUEUED,
                    PodcastDownloadStatus.WAITING_WIFI,
                    PodcastDownloadStatus.WAITING_BUDGET,
                    PodcastDownloadStatus.WAITING_SCHEDULE,
                )
            ) {
                episode.copy(
                    status = PodcastDownloadStatus.NOT_DOWNLOADED,
                    progressPercent = -1,
                    autoQueued = false,
                    scheduleOverride = false,
                    capHeld = false,
                )
            } else if (episode.capHeld) {
                episode.copy(capHeld = false)
            } else {
                episode
            }
        }
    }

    /**
     * Cap-held label (v3.85): shown only while the episode
     * really is held by the auto cap — marker set and still
     * not downloaded. A stale marker on a queued /
     * downloaded / failed row never shows the label.
     */
    fun showCapHeldLabel(episode: PodcastEpisode): Boolean =
        episode.capHeld &&
            episode.status ==
            PodcastDownloadStatus.NOT_DOWNLOADED

    /**
     * Auto-queued cue (v3.85): shown only while auto work
     * is actually in flight — queued, waiting (Wi-Fi /
     * budget / schedule) or downloading. The autoQueued
     * flag alone is not enough: it survives a failure, and
     * a failed / downloaded / not-downloaded row must not
     * claim it is auto-queued.
     */
    fun showAutoQueuedCue(episode: PodcastEpisode): Boolean =
        episode.autoQueued &&
            episode.status in setOf(
                PodcastDownloadStatus.QUEUED,
                PodcastDownloadStatus.WAITING_WIFI,
                PodcastDownloadStatus.WAITING_BUDGET,
                PodcastDownloadStatus.WAITING_SCHEDULE,
                PodcastDownloadStatus.DOWNLOADING,
            )

    /** Auto-download off (v3.81): only auto-queued work leaves. */
    fun dequeueAutoQueued(
        episodes: List<PodcastEpisode>,
        sourceSubscriptionUrl: String,
    ): List<PodcastEpisode> = dequeueSubscription(
        episodes, sourceSubscriptionUrl,
    )

    /**
     * Wi-Fi rule off (v3.81): clear flag, waiting becomes
     * queued. v4.45: only the show rule clears — a
     * forced (prefetch) promise survives the toggle,
     * and its WAITING_WIFI row stays waiting until
     * unmetered Wi-Fi or the user's own manual tap.
     * Legacy rows carry no forced flag, so they
     * release exactly as before.
     */
    fun clearAutoWifiOnly(
        episodes: List<PodcastEpisode>,
        sourceSubscriptionUrl: String,
    ): List<PodcastEpisode> {
        if (sourceSubscriptionUrl.isBlank()) return episodes
        return episodes.map { episode ->
            if (episode.sourceSubscriptionUrl != sourceSubscriptionUrl) {
                episode
            } else {
                episode.copy(
                    autoWifiOnly = false,
                    status = if (episode.status ==
                        PodcastDownloadStatus.WAITING_WIFI &&
                        !episode.forcedWifiOnly
                    ) {
                        PodcastDownloadStatus.QUEUED
                    } else {
                        episode.status
                    },
                )
            }
        }
    }

    /**
     * Charging-only toggle on (v4.58 slice C):
     * already-queued AUTO episodes of this show
     * take the rule at once. Manual queued work is
     * exempt and a running episode is never
     * stopped — the gate is on starting, only.
     */
    fun applyAutoChargingOnly(
        episodes: List<PodcastEpisode>,
        sourceSubscriptionUrl: String,
    ): List<PodcastEpisode> {
        if (sourceSubscriptionUrl.isBlank()) return episodes
        return episodes.map { episode ->
            if (episode.sourceSubscriptionUrl !=
                sourceSubscriptionUrl ||
                !episode.autoQueued ||
                episode.status !in setOf(
                    PodcastDownloadStatus.QUEUED,
                    PodcastDownloadStatus.WAITING_WIFI,
                    PodcastDownloadStatus.WAITING_BUDGET,
                    PodcastDownloadStatus.WAITING_SCHEDULE,
                )
            ) {
                episode
            } else {
                episode.copy(autoChargingOnly = true)
            }
        }
    }

    /** Charging rule off: clear the flag for the show. */
    fun clearAutoChargingOnly(
        episodes: List<PodcastEpisode>,
        sourceSubscriptionUrl: String,
    ): List<PodcastEpisode> {
        if (sourceSubscriptionUrl.isBlank()) return episodes
        return episodes.map { episode ->
            if (episode.sourceSubscriptionUrl !=
                sourceSubscriptionUrl ||
                !episode.autoChargingOnly
            ) {
                episode
            } else {
                episode.copy(autoChargingOnly = false)
            }
        }
    }

    /**
     * Charging-only cue (v4.58 slice C): shown only
     * while auto work carrying the rule is queued /
     * waiting — never on a manual, running,
     * downloaded or failed row.
     */
    fun showChargingOnlyCue(episode: PodcastEpisode): Boolean =
        episode.autoChargingOnly && episode.autoQueued &&
            episode.status in setOf(
                PodcastDownloadStatus.QUEUED,
                PodcastDownloadStatus.WAITING_WIFI,
                PodcastDownloadStatus.WAITING_BUDGET,
                PodcastDownloadStatus.WAITING_SCHEDULE,
            )

    /** Toggle-on retroactive Wi-Fi rule for one subscription. */
    fun applyAutoWifiOnly(
        episodes: List<PodcastEpisode>,
        sourceSubscriptionUrl: String,
        metered: Boolean,
    ): List<PodcastEpisode> {
        if (sourceSubscriptionUrl.isBlank()) return episodes
        return episodes.map { episode ->
            if (episode.sourceSubscriptionUrl !=
                sourceSubscriptionUrl
            ) {
                episode
            } else {
                when (episode.status) {
                    PodcastDownloadStatus.QUEUED,
                    PodcastDownloadStatus.WAITING_BUDGET,
                    PodcastDownloadStatus.WAITING_SCHEDULE,
                    -> episode.copy(
                        autoWifiOnly = true,
                        status = if (metered &&
                            episode.status ==
                            PodcastDownloadStatus.QUEUED
                        ) {
                            PodcastDownloadStatus.WAITING_WIFI
                        } else {
                            episode.status
                        },
                    )
                    PodcastDownloadStatus.WAITING_WIFI,
                    PodcastDownloadStatus.DOWNLOADING,
                    -> episode.copy(autoWifiOnly = true)
                    else -> episode
                }
            }
        }
    }

    /**
     * Mid-download Wi-Fi loss (v3.76): pause only a gated
     * episode on metered data. A manual ungated download
     * (global off, no auto rule) is never stopped.
     */
    fun shouldPauseForMetered(
        episode: PodcastEpisode?,
        globalWifiOnly: Boolean,
        metered: Boolean,
    ): Boolean = episode != null && metered &&
        episode.status == PodcastDownloadStatus.DOWNLOADING &&
        (globalWifiOnly || episode.autoWifiOnly ||
            episode.forcedWifiOnly)

    /** Park a paused episode as WAITING_WIFI, partial kept. */
    fun pauseForWifi(
        episodes: List<PodcastEpisode>,
        id: String,
    ): List<PodcastEpisode> = update(episodes, id) {
        if (it.status == PodcastDownloadStatus.DOWNLOADING) {
            it.copy(
                status = PodcastDownloadStatus.WAITING_WIFI,
                progressPercent = -1,
            )
        } else {
            it
        }
    }

    fun markDownloading(
        episodes: List<PodcastEpisode>,
        id: String,
    ): List<PodcastEpisode> = update(episodes, id) {
        // Only queued/waiting work may start (v3.15): a stale
        // start must never resurrect a downloaded, failed or
        // cancelled episode into DOWNLOADING.
        when (it.status) {
            PodcastDownloadStatus.QUEUED,
            PodcastDownloadStatus.WAITING_WIFI,
            PodcastDownloadStatus.WAITING_BUDGET,
            PodcastDownloadStatus.WAITING_SCHEDULE,
            -> it.copy(
                status = PodcastDownloadStatus.DOWNLOADING,
                progressPercent = -1,
                scheduleOverride = false,
            )
            else -> it
        }
    }

    fun markProgress(
        episodes: List<PodcastEpisode>,
        id: String,
        percent: Int,
    ): List<PodcastEpisode> = update(episodes, id) {
        if (it.status != PodcastDownloadStatus.DOWNLOADING) {
            it
        } else {
            it.copy(progressPercent = percent.coerceIn(-1, 100))
        }
    }

    fun markDownloaded(
        episodes: List<PodcastEpisode>,
        id: String,
        fileName: String,
        sizeBytes: Long,
        title: String = "",
        show: String = "",
        durationMs: Long = 0L,
    ): List<PodcastEpisode> = update(episodes, id) {
        // Only the episode actually downloading may land as
        // downloaded (v3.15): a late callback from a cancelled
        // attempt must not resurrect it.
        if (it.status != PodcastDownloadStatus.DOWNLOADING) {
            return@update it
        }
        // v4.46: title/show landing here classify a
        // still-unclassified episode locally; an
        // existing MANUAL/GEMINI/LOCAL category is
        // never overwritten.
        PodcastCategoryClassifier.withLocalCategory(
            it.copy(
                status = PodcastDownloadStatus.DOWNLOADED,
                fileName = fileName,
                sizeBytes = sizeBytes.coerceAtLeast(0L),
                progressPercent = 100,
                title = title.ifBlank { it.title },
                show = show.ifBlank { it.show },
                durationMs = if (durationMs > 0) {
                    durationMs
                } else {
                    it.durationMs
                },
            ),
        )
    }

    fun markFailed(
        episodes: List<PodcastEpisode>,
        id: String,
    ): List<PodcastEpisode> = update(episodes, id) {
        // Same guard as markDownloaded (v3.15): a cancelled
        // attempt's late error must not fail a re-queued or
        // already downloaded episode.
        if (it.status != PodcastDownloadStatus.DOWNLOADING) {
            it
        } else {
            it.copy(
                status = PodcastDownloadStatus.FAILED,
                progressPercent = -1,
            )
        }
    }

    /**
     * Cancel the whole podcast queue (the notification's Cancel
     * podcast button): the active episode and every queued /
     * Wi-Fi-waiting one leave the queue. Nothing is deleted — a
     * kept .part file lets a later retry resume with --continue —
     * and downloaded / failed episodes are untouched. This only
     * ever names podcast episodes, so the Songs / Naat / Qawwali
     * download queue is never affected.
     */
    fun cancelAllQueued(
        episodes: List<PodcastEpisode>,
    ): List<PodcastEpisode> = episodes.map { episode ->
        when (episode.status) {
            PodcastDownloadStatus.QUEUED,
            PodcastDownloadStatus.WAITING_WIFI,
            PodcastDownloadStatus.WAITING_BUDGET,
            PodcastDownloadStatus.WAITING_SCHEDULE,
            PodcastDownloadStatus.DOWNLOADING,
            -> episode.copy(
                status = PodcastDownloadStatus.NOT_DOWNLOADED,
                progressPercent = -1,
                scheduleOverride = false,
                autoQueued = false,
            )
            else -> episode
        }
    }

    /**
     * True while an episode is waiting its turn in the
     * download queue (v4.38): queued, or held by the
     * Wi-Fi / budget / schedule gates. A downloading,
     * downloaded, failed or never-queued episode is
     * not waiting and cannot be moved.
     */
    fun isQueuedForDownload(
        status: PodcastDownloadStatus,
    ): Boolean = status in setOf(
        PodcastDownloadStatus.QUEUED,
        PodcastDownloadStatus.WAITING_WIFI,
        PodcastDownloadStatus.WAITING_BUDGET,
        PodcastDownloadStatus.WAITING_SCHEDULE,
    )

    /**
     * Move a waiting episode to the front of the
     * download queue (v4.38): it becomes the first
     * waiting episode, so [nextToDownload] reaches it
     * before the others — subject to exactly the same
     * gates as before. Status, Wi-Fi-only rule,
     * schedule override, auto-queued and cap-held
     * flags are all preserved byte for byte: moving
     * never bypasses a gate, never starts anything by
     * itself, and never touches the downloading
     * episode or any downloaded/failed row's place
     * relative to the others. Already first waiting,
     * not waiting, or unknown id returns the list
     * unchanged (same instance, so callers can tell).
     */
    fun moveQueuedToFront(
        episodes: List<PodcastEpisode>,
        id: String,
    ): List<PodcastEpisode> {
        val index = episodes.indexOfFirst { it.id == id }
        if (index < 0) return episodes
        val episode = episodes[index]
        if (!isQueuedForDownload(episode.status)) {
            return episodes
        }
        val firstWaiting = episodes.indexOfFirst {
            isQueuedForDownload(it.status)
        }
        if (firstWaiting < 0 || firstWaiting >= index) {
            return episodes
        }
        val reordered = episodes.toMutableList()
        reordered.removeAt(index)
        reordered.add(firstWaiting, episode)
        return reordered
    }

    /** Remove from the download queue without deleting anything. */
    fun dequeue(
        episodes: List<PodcastEpisode>,
        id: String,
    ): List<PodcastEpisode> = update(episodes, id) {
        when (it.status) {
            PodcastDownloadStatus.QUEUED,
            PodcastDownloadStatus.WAITING_WIFI,
            PodcastDownloadStatus.WAITING_BUDGET,
            PodcastDownloadStatus.WAITING_SCHEDULE,
            PodcastDownloadStatus.DOWNLOADING,
            PodcastDownloadStatus.FAILED,
            -> it.copy(
                status = PodcastDownloadStatus.NOT_DOWNLOADED,
                progressPercent = -1,
                scheduleOverride = false,
                autoQueued = false,
            )
            else -> it
        }
    }

    /**
     * Save where listening stopped. Reaching (nearly) the end marks
     * the episode played and clears the resume point; seeking back
     * into a played episode makes it unplayed again.
     */
    /**
     * Finished margin for a duration (v4.57): the full
     * 10s on a long podcast, proportionally less on a
     * short clip, so a 9-second video is never counted
     * played at its very first tick. Long episodes keep
     * exactly the old behaviour.
     */
    fun finishedMarginMs(durationMs: Long): Long =
        if (durationMs <= 0L) {
            FINISHED_MARGIN_MS
        } else {
            minOf(
                FINISHED_MARGIN_MS,
                maxOf(1_000L, durationMs / 10L),
            )
        }

    /** Near the end counts as played / finished. */
    fun isFinished(positionMs: Long, durationMs: Long): Boolean =
        durationMs > 0L && positionMs > 0L &&
            positionMs >=
            durationMs - finishedMarginMs(durationMs)

    fun updatePosition(
        episodes: List<PodcastEpisode>,
        id: String,
        positionMs: Long,
        durationMs: Long,
    ): List<PodcastEpisode> = update(episodes, id) { episode ->
        val duration = if (durationMs > 0) durationMs else episode.durationMs
        val position = positionMs.coerceAtLeast(0L).let {
            if (duration > 0) it.coerceAtMost(duration) else it
        }
        val finished = isFinished(position, duration)
        episode.copy(
            durationMs = duration,
            positionMs = if (finished) 0L else position,
            played = finished,
            // v4.62 slice A: a finished (suni hui)
            // episode leaves Up Next by itself and
            // never re-enters on its own. Only the
            // slot clears — row/download stay.
            upNextOrder = if (finished) {
                -1
            } else {
                episode.upNextOrder
            },
            upNextPinned = !finished &&
                episode.upNextPinned,
        )
    }

    /** Where Play should start: 0 for played / barely started. */
    fun resumePositionMs(episode: PodcastEpisode): Long = when {
        episode.played -> 0L
        episode.positionMs < RESUME_MIN_POSITION_MS -> 0L
        isFinished(episode.positionMs, episode.durationMs) ->
            0L
        else -> episode.positionMs
    }

    /**
     * Watched fraction for the episode card bar (v4.57),
     * display only: null while the duration is unknown
     * (never a made-up bar), full for a played episode
     * whose resume point was cleared on finishing.
     */
    fun progressFraction(episode: PodcastEpisode): Float? {
        if (episode.durationMs <= 0L) return null
        if (episode.played) return 1f
        return episode.positionMs
            .coerceIn(0L, episode.durationMs)
            .toFloat() / episode.durationMs.toFloat()
    }

    /** Whole percent watched, or null when unknown. */
    fun progressPercent(episode: PodcastEpisode): Int? =
        progressFraction(episode)?.let {
            kotlin.math.round(it * 100f).toInt()
                .coerceIn(0, 100)
        }

    /**
     * Time left for the episode card (v4.57), display
     * only: null while the duration is unknown, 0 for
     * a played episode, else duration minus the real
     * saved position — never an invented number.
     */
    fun remainingMs(episode: PodcastEpisode): Long? {
        if (episode.durationMs <= 0L) return null
        if (episode.played) return 0L
        return episode.durationMs - episode.positionMs
            .coerceIn(0L, episode.durationMs)
    }

    fun setPlayed(
        episodes: List<PodcastEpisode>,
        id: String,
        played: Boolean,
    ): List<PodcastEpisode> = update(episodes, id) {
        it.copy(
            played = played,
            // Marking unplayed starts again from the beginning;
            // marking played drops the resume point too.
            positionMs = 0L,
            // v4.62 slice A: marking played clears
            // the Up Next slot; marking unplayed
            // never puts it back by itself — only
            // the user's own Add tap does.
            upNextOrder = if (played) -1 else it.upNextOrder,
            upNextPinned = !played && it.upNextPinned,
        )
    }

    /** Downloaded bytes per show (blank show grouped as-is). */
    fun storageByShow(
        episodes: List<PodcastEpisode>,
    ): List<Pair<String, Long>> =
        episodes
            .filter {
                it.status == PodcastDownloadStatus.DOWNLOADED &&
                    it.sizeBytes > 0
            }
            .groupBy { it.show.trim() }
            .map { (show, list) -> show to list.sumOf { it.sizeBytes } }
            .sortedByDescending { it.second }

    fun totalDownloadedBytes(episodes: List<PodcastEpisode>): Long =
        episodes
            .filter { it.status == PodcastDownloadStatus.DOWNLOADED }
            .sumOf { it.sizeBytes.coerceAtLeast(0L) }

    /**
     * Delete safety: only a downloaded episode, only with explicit
     * confirmation, and only a plain file name inside the podcast
     * folder — never a path, so a library song can never be named
     * here. Returns the file name that may be deleted, or null.
     */
    fun deletableFileName(
        episode: PodcastEpisode,
        confirmed: Boolean,
    ): String? {
        if (!confirmed) return null
        if (episode.status != PodcastDownloadStatus.DOWNLOADED) return null
        val name = episode.fileName ?: return null
        return name.takeIf { isSafePodcastFileName(it) }
    }

    fun isSafePodcastFileName(name: String): Boolean =
        name.isNotBlank() &&
            !name.contains('/') &&
            !name.contains('\\') &&
            !name.contains("..") &&
            name.startsWith(PODCAST_FILE_PREFIX)

    /**
     * Really playable offline (v4.49 Core 4): status
     * DOWNLOADED, a safe podcast file name, and the
     * file actually present ([fileExists] receives
     * the plain file name; the caller checks inside
     * the podcast folder). A listed, queued, failed
     * or file-missing episode is not an offline pick
     * and must never be claimed as one.
     */
    fun isOfflinePlayable(
        episode: PodcastEpisode,
        fileExists: (String) -> Boolean,
    ): Boolean {
        if (episode.status !=
            PodcastDownloadStatus.DOWNLOADED
        ) {
            return false
        }
        val name = episode.fileName ?: return false
        return isSafePodcastFileName(name) &&
            fileExists(name)
    }

    /** Only the really downloaded episodes, in order. */
    fun offlinePlayableEpisodes(
        episodes: List<PodcastEpisode>,
        fileExists: (String) -> Boolean,
    ): List<PodcastEpisode> = episodes.filter {
        isOfflinePlayable(it, fileExists)
    }

    /**
     * After a confirmed delete: episode stays,
     * download is gone. A user delete (the default)
     * sets the v4.50 Core 5 marker so prefetch and
     * cap-held promotion never bring the episode
     * back by themselves; played-cleanup passes
     * [userDeleted] = false and sets nothing — that
     * path is storage housekeeping on a played
     * episode, not a verdict on an unplayed one.
     * Any cap-held promise ends either way.
     */
    fun markDownloadDeleted(
        episodes: List<PodcastEpisode>,
        id: String,
        userDeleted: Boolean = true,
    ): List<PodcastEpisode> = update(episodes, id) {
        it.copy(
            status = PodcastDownloadStatus.NOT_DOWNLOADED,
            fileName = null,
            sizeBytes = 0L,
            progressPercent = -1,
            capHeld = false,
            userDeleted = userDeleted || it.userDeleted,
        )
    }

    /**
     * On process restart a DOWNLOADING episode is not really
     * downloading any more: put it back in the queue (the partial
     * file is kept, so yt-dlp --continue resumes it) instead of
     * showing a stuck status forever.
     */
    fun restoreAfterRestart(
        episodes: List<PodcastEpisode>,
    ): List<PodcastEpisode> = episodes.map { episode ->
        if (episode.status == PodcastDownloadStatus.DOWNLOADING) {
            episode.copy(
                status = PodcastDownloadStatus.QUEUED,
                progressPercent = -1,
            )
        } else {
            episode
        }
    }

    const val PODCAST_FILE_PREFIX = "podcast-"

    private fun update(
        episodes: List<PodcastEpisode>,
        id: String,
        change: (PodcastEpisode) -> PodcastEpisode,
    ): List<PodcastEpisode> =
        episodes.map { if (it.id == id) change(it) else it }
}

/**
 * Podcast Wi-Fi park flap-confirm (v4.41), the
 * songs' v4.39 rule for episodes: the first
 * metered reading only arms a confirm window
 * ([WifiOnlyGate.PARK_CONFIRM_DELAY_MS]); at the
 * end the truth is re-read and the episode parks
 * only if it is still the active gated episode
 * on a still-metered connection. A roam that
 * heals, Wi-Fi Only turned off, a finished /
 * cancelled episode, or a manual ungated episode
 * (global off, no auto rule) never parks.
 */
object PodcastWifiParkPolicy {

    /** First reading: arm the confirm window? */
    fun shouldArm(
        episode: PodcastEpisode?,
        globalWifiOnly: Boolean,
        metered: Boolean,
    ): Boolean = PodcastEpisodePlanner
        .shouldPauseForMetered(
            episode, globalWifiOnly, metered,
        )

    /**
     * Confirm at window end: same episode still
     * active, still gated, still metered NOW.
     */
    fun parkConfirmed(
        armedEpisodeId: String,
        activeEpisodeId: String?,
        episodeNow: PodcastEpisode?,
        globalWifiOnlyNow: Boolean,
        meteredNow: Boolean,
    ): Boolean =
        activeEpisodeId == armedEpisodeId &&
            episodeNow?.id == armedEpisodeId &&
            WifiOnlyGate.parkConfirmed(
                wifiOnlyEnabled = globalWifiOnlyNow ||
                    (episodeNow?.autoWifiOnly == true) ||
                    (episodeNow?.forcedWifiOnly == true),
                metered = meteredNow,
                liveExplicitGrant = false,
            ) &&
            PodcastEpisodePlanner.shouldPauseForMetered(
                episodeNow, globalWifiOnlyNow, meteredNow,
            )
}

/**
 * What the foreground download notification should say about the
 * podcast queue (v2.62), derived purely from the episode list so
 * it can be unit-tested without Android.
 *
 * [PodcastForegroundPolicy.from] returns null when no foreground
 * service is needed for podcasts: nothing downloading, and nothing
 * queued that may start now. In particular an episode that is only
 * WAITING_WIFI does not keep a foreground service (and its Android
 * 15 dataSync budget) alive for hours waiting for Wi-Fi — it starts
 * when Wi-Fi returns / the tab is opened, and only then does the
 * service come up. A queued episode blocked by Download-only-on-
 * Wi-Fi on a metered connection is treated the same way.
 */
data class PodcastForegroundStatus(
    /** Active episode id, or null while the next one is starting. */
    val activeId: String?,
    /** Active (or next) episode title; blank until resolved. */
    val title: String,
    /** 0..100 while downloading, -1 when unknown / starting. */
    val progressPercent: Int,
    /** Episodes still to download after the active one. */
    val queuedCount: Int,
    /** Of those, how many are waiting for Wi-Fi. */
    val waitingWifiCount: Int,
) {
    /** v4.40: an episode is really downloading. */
    val isActive: Boolean get() = activeId != null
}

object PodcastForegroundPolicy {

    fun from(
        episodes: List<PodcastEpisode>,
        wifiBlocked: Boolean,
        budgetPaused: Boolean = false,
        scheduleBlocked: Boolean = false,
        metered: Boolean = false,
        storageHaltAuto: Boolean = false,
        charging: Boolean = true,
    ): PodcastForegroundStatus? {
        val active = episodes.firstOrNull {
            it.status == PodcastDownloadStatus.DOWNLOADING
        }
        // Only Wi-Fi-held rows may be labelled waiting for
        // Wi-Fi (v3.83); budget/schedule waits are not.
        // Startable work: an active download always keeps the
        // service (the Wi-Fi gate applies before an episode
        // starts, never mid-episode); queued work keeps it only
        // when it may actually start now. An episode held only
        // by its subscription Wi-Fi rule on metered data cannot
        // start (v3.45): counting it kept the foreground
        // service and its notification alive forever while
        // nothing could download.
        val candidates = episodes.filter {
            it.status == PodcastDownloadStatus.QUEUED ||
                it.status == PodcastDownloadStatus.WAITING_WIFI ||
                it.status == PodcastDownloadStatus.WAITING_BUDGET ||
                it.status == PodcastDownloadStatus.WAITING_SCHEDULE
        }
        val startableCandidates = if (
            wifiBlocked || budgetPaused || scheduleBlocked
        ) {
            emptyList()
        } else {
            candidates.filter {
                // v4.45: forced gates like the show rule.
                !((it.autoWifiOnly || it.forcedWifiOnly) &&
                    metered) &&
                    // v4.34: storage-held auto work must
                    // not keep the foreground service
                    // alive; manual work still does. A
                    // running episode always keeps it
                    // (active check below).
                    !(storageHaltAuto && it.autoQueued) &&
                    // v4.58 slice C: charging-held
                    // auto work alone keeps no
                    // foreground service; manual work
                    // and a running episode still do.
                    !(it.autoChargingOnly &&
                        it.autoQueued && !charging)
            }
        }
        if (active == null && startableCandidates.isEmpty()) {
            return null
        }
        // The next episode is the first startable one in saved
        // order — the same one nextToDownload would pick.
        val next = active ?: startableCandidates.firstOrNull()
        // v4.41 count truth: the shown next episode is
        // in neither count, and a Wi-Fi-waiting episode
        // is counted once (waiting), never also as
        // queued — the notification adds both numbers.
        val remaining = candidates.filter {
            active != null || it.id != next?.id
        }
        val waitingRemaining = remaining.count {
            it.status == PodcastDownloadStatus.WAITING_WIFI
        }
        return PodcastForegroundStatus(
            activeId = active?.id,
            title = next?.title.orEmpty(),
            progressPercent = active?.progressPercent
                ?.coerceIn(-1, 100) ?: -1,
            queuedCount = (remaining.size -
                waitingRemaining).coerceAtLeast(0),
            waitingWifiCount = waitingRemaining,
        )
    }

    /**
     * Stable key for "what the user can see changed", so progress
     * callbacks do not re-post the notification on every tick.
     */
    fun notificationKey(status: PodcastForegroundStatus?): String =
        if (status == null) {
            "podcast:idle"
        } else {
            "podcast:${status.activeId}|${status.title}|" +
                "${status.progressPercent}|${status.queuedCount}|" +
                status.waitingWifiCount
        }
}

/**
 * Podcast auto-download storage banner (v4.34): shown
 * only when auto work is ACTUALLY halted by low
 * storage — free space below
 * [LowStoragePolicy.AUTO_HALT_BYTES] AND at least one
 * auto episode is waiting behind the halt (queued /
 * gate-waiting auto work, or cap-held auto work whose
 * promotion the halt stopped). Low storage alone, an
 * unknown measurement, a running episode, or manual
 * work never raises it. [freeMb] is the measured free
 * space for the banner text.
 */
data class PodcastStorageBanner(
    val freeMb: Long,
    val haltedAutoCount: Int,
)

object PodcastStorageBannerPolicy {

    fun banner(
        episodes: List<PodcastEpisode>,
        freeBytes: Long,
    ): PodcastStorageBanner? {
        if (!LowStoragePolicy.haltAuto(freeBytes)) {
            return null
        }
        val halted = episodes.count { episode ->
            (episode.autoQueued &&
                episode.status in setOf(
                    PodcastDownloadStatus.QUEUED,
                    PodcastDownloadStatus.WAITING_WIFI,
                    PodcastDownloadStatus.WAITING_BUDGET,
                    PodcastDownloadStatus.WAITING_SCHEDULE,
                )) ||
                (episode.capHeld &&
                    episode.status ==
                    PodcastDownloadStatus.NOT_DOWNLOADED)
        }
        if (halted == 0) return null
        return PodcastStorageBanner(
            freeMb = LowStoragePolicy.freeMb(freeBytes),
            haltedAutoCount = halted,
        )
    }
}

/**
 * Plain-text persistence for episodes (SharedPreferences string).
 * URL-encoded tab-separated fields, one episode per line — no JSON
 * library, no database, and therefore no migration at all. Unknown
 * or corrupt lines are skipped, never a crash.
 */
object PodcastEpisodeStoreCodec {

    fun encode(episodes: List<PodcastEpisode>): String =
        episodes.joinToString("\n") { episode ->
            listOf(
                episode.id,
                // v4.43: a token/code/signature raw URL
                // never persists; canonical watch?v=id
                // (or blank) is the only stored form.
                PodcastEpisodeUrlPolicy.persistableUrl(episode),
                episode.title,
                episode.show,
                episode.durationMs.toString(),
                episode.positionMs.toString(),
                episode.played.toString(),
                episode.status.name,
                episode.fileName ?: "",
                episode.sizeBytes.toString(),
                episode.addedAtMs.toString(),
                episode.autoWifiOnly.toString(),
                episode.sourceSubscriptionUrl,
                episode.scheduleOverride.toString(),
                episode.autoQueued.toString(),
                episode.capHeld.toString(),
                // Field 17 (v4.45): forced Wi-Fi promise,
                // appended at the codec end only.
                episode.forcedWifiOnly.toString(),
                // Fields 18/19 (v4.46): podcast-internal
                // category + source, appended at the
                // codec end only. Blank = unclassified.
                episode.category?.name.orEmpty(),
                episode.categorySource.name,
                // Field 20 (v4.50 Core 5): user-deleted
                // marker, appended at the codec end
                // only. Legacy rows have no field:
                // false, old behaviour exactly.
                episode.userDeleted.toString(),
                // Field 21 (v4.58 slice C): charging-
                // only auto flag, appended at the
                // codec end only.
                episode.autoChargingOnly.toString(),
                // Field 22 (v4.61 slice C): cleaned
                // feed description for local topic/
                // guest search, appended at the codec
                // end only. Cleaned again here so a
                // hand-edited row can never persist
                // links/e-mails or an uncapped text.
                PodcastTopicGuestFilter
                    .cleanDescription(episode.description),
                // Fields 23/24 (v4.62 slice A): Up
                // Next order + pin, appended at the
                // codec end only. A played row never
                // persists a slot, whatever a stale
                // in-memory copy still holds.
                if (episode.played) {
                    "-1"
                } else {
                    episode.upNextOrder.toString()
                },
                (!episode.played &&
                    episode.upNextOrder >= 0 &&
                    episode.upNextPinned).toString(),
            ).joinToString("\t") { field ->
                URLEncoder.encode(field, "UTF-8")
            }
        }

    fun decode(raw: String?): List<PodcastEpisode> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.lineSequence().mapNotNull { line ->
            runCatching {
                val fields = line.split("\t").map {
                    URLDecoder.decode(it, "UTF-8")
                }
                if (fields.size < 11 || fields[0].isBlank()) {
                    return@mapNotNull null
                }
                PodcastEpisode(
                    id = fields[0],
                    url = fields[1],
                    title = fields[2],
                    show = fields[3],
                    durationMs = fields[4].toLongOrNull() ?: 0L,
                    positionMs = fields[5].toLongOrNull() ?: 0L,
                    played = fields[6].toBoolean(),
                    status = runCatching {
                        PodcastDownloadStatus.valueOf(fields[7])
                    }.getOrDefault(
                        PodcastDownloadStatus.NOT_DOWNLOADED,
                    ),
                    fileName = fields[8].takeIf { it.isNotBlank() },
                    sizeBytes = fields[9].toLongOrNull() ?: 0L,
                    addedAtMs = fields[10].toLongOrNull() ?: 0L,
                    // Field 12 arrived in v2.84; older saves
                    // simply have no Wi-Fi-only auto rule.
                    autoWifiOnly = fields.getOrNull(11)?.toBoolean()
                        ?: false,
                    // Field 13 arrived in v3.76; older saves
                    // have no provenance (manual).
                    sourceSubscriptionUrl =
                        fields.getOrNull(12).orEmpty(),
                    // Fields 14-15 arrived in v3.81.
                    scheduleOverride =
                        fields.getOrNull(13)?.toBoolean() ?: false,
                    autoQueued =
                        fields.getOrNull(14)?.toBoolean() ?: false,
                    // Field 16 arrived in v3.84 (cap-held).
                    capHeld =
                        fields.getOrNull(15)?.toBoolean() ?: false,
                    // Field 17 arrived in v4.45 (forced
                    // Wi-Fi). Legacy rows have no field:
                    // false, old behaviour exactly.
                    forcedWifiOnly =
                        fields.getOrNull(16)?.toBoolean() ?: false,
                    // Fields 18/19 arrived in v4.46
                    // (category + source). Legacy rows
                    // have neither: null/NONE. An
                    // unknown stored category decodes
                    // null/NONE — never a crash, never
                    // a deleted row.
                    category = PodcastCategory
                        .fromStored(fields.getOrNull(17)),
                    categorySource = if (
                        PodcastCategory.fromStored(
                            fields.getOrNull(17),
                        ) == null
                    ) {
                        PodcastCategorySource.NONE
                    } else {
                        PodcastCategorySource.fromStored(
                            fields.getOrNull(18),
                        )
                    },
                    // Field 20 arrived in v4.50 Core 5
                    // (user-deleted). Legacy rows have
                    // no field: false.
                    userDeleted =
                        fields.getOrNull(19)?.toBoolean()
                            ?: false,
                    // Field 21 arrived in v4.58 slice
                    // C (charging-only). Legacy rows
                    // have no field: false.
                    autoChargingOnly =
                        fields.getOrNull(20)?.toBoolean()
                            ?: false,
                    // Field 22 arrived in v4.61 slice
                    // C (cleaned description). Legacy
                    // rows have no field: blank, and
                    // search matches title/show as
                    // before. Cleaned on decode too.
                    description = PodcastTopicGuestFilter
                        .cleanDescription(
                            fields.getOrNull(21),
                        ),
                    // Fields 23/24 arrived in v4.62
                    // slice A (Up Next order + pin).
                    // Legacy rows have neither: -1 /
                    // false, no invented queue. A
                    // played row decodes slotless.
                    upNextOrder = if (
                        fields[6].toBoolean()
                    ) {
                        -1
                    } else {
                        fields.getOrNull(22)
                            ?.toIntOrNull()
                            ?.coerceAtLeast(-1) ?: -1
                    },
                    upNextPinned = !fields[6].toBoolean() &&
                        (fields.getOrNull(22)
                            ?.toIntOrNull() ?: -1) >= 0 &&
                        fields.getOrNull(23)
                            ?.toBoolean() == true,
                )
            }.getOrNull()
        }
            // One row per episode id (v3.15): duplicate saved
            // lines used to show, queue and download twice.
            .distinctBy { it.id }
            .map { sanitizeDecodedEpisode(it) }
            .toList()
    }
}


/**
 * Clean one decoded episode (v3.15). A hand-edited or half-written
 * save could otherwise resurrect impossible state: negative
 * times/sizes, a resume point past the end, or DOWNLOADED with no
 * safe podcast file name — which showed as downloaded, could not
 * play, and could not even be deleted (the delete guard needs a
 * safe name), so it was stuck forever. Such a row goes back to
 * NOT_DOWNLOADED and can simply be downloaded again; nothing is
 * deleted here.
 */
internal fun sanitizeDecodedEpisode(
    episode: PodcastEpisode,
): PodcastEpisode {
    val duration = episode.durationMs.coerceAtLeast(0L)
    val safeName = episode.fileName?.takeIf {
        PodcastEpisodePlanner.isSafePodcastFileName(it)
    }
    val downloaded = episode.status ==
        PodcastDownloadStatus.DOWNLOADED && safeName != null
    return episode.copy(
        // v4.43: old rows canonicalise on decode —
        // status, file and resume below are untouched,
        // only a sensitive raw URL stops persisting.
        url = PodcastEpisodeUrlPolicy.persistableUrl(episode),
        durationMs = duration,
        positionMs = episode.positionMs.coerceAtLeast(0L).let {
            if (duration > 0) it.coerceAtMost(duration) else it
        },
        status = if (
            episode.status == PodcastDownloadStatus.DOWNLOADED &&
            !downloaded
        ) {
            PodcastDownloadStatus.NOT_DOWNLOADED
        } else {
            episode.status
        },
        fileName = safeName,
        sizeBytes = if (downloaded) {
            episode.sizeBytes.coerceAtLeast(0L)
        } else {
            0L
        },
        progressPercent = -1,
        // v4.50 Core 5: a user-deleted episode holds
        // no cap promise — promotion must skip it,
        // and its label must not claim otherwise.
        capHeld = episode.capHeld &&
            !episode.userDeleted &&
            episode.status ==
            PodcastDownloadStatus.NOT_DOWNLOADED,
        addedAtMs = episode.addedAtMs.coerceAtLeast(0L),
        // v4.46: no category means no source, whatever
        // a hand-edited row claims.
        categorySource = if (episode.category == null) {
            PodcastCategorySource.NONE
        } else {
            episode.categorySource
        },
        // v4.62 slice A: a played or slotless row
        // holds no pin, whatever a hand-edited
        // save claims; order itself is normalised
        // by PodcastUpNextPlanner on first use.
        upNextOrder = if (episode.played) {
            -1
        } else {
            episode.upNextOrder.coerceAtLeast(-1)
        },
        upNextPinned = !episode.played &&
            episode.upNextOrder >= 0 &&
            episode.upNextPinned,
    )
}

/**
 * When a listening position is worth writing to prefs (v3.15).
 * The throttle used to remember only the last saved position
 * number, shared across episodes: switching from episode A at
 * 600s to episode B at 598s saved nothing (within 5s), so B's
 * resume point stayed stale. Now the throttle is per episode.
 *
 * v3.78: [force] is the service-side exact save — pause (screen
 * off, background, notification), player error and service
 * destroy. It bypasses the movement throttle so the resume
 * point is the exact pause point, not up to 5s stale. One
 * guard stays even under force: a player that has not started
 * (position 0) must never erase a stored resume point — an
 * error before the seek lands reports 0, and that 0 is not
 * where the user stopped listening.
 */
object PodcastPositionSavePolicy {

    const val MIN_MOVEMENT_MS = 5_000L

    fun shouldSave(
        episodeId: String,
        lastSavedEpisodeId: String?,
        lastSavedPositionMs: Long,
        positionMs: Long,
        finished: Boolean,
        storedPositionMs: Long,
        force: Boolean = false,
    ): Boolean = when {
        finished -> true
        force && positionMs <= 0L && storedPositionMs > 0L -> false
        force -> true
        episodeId != lastSavedEpisodeId -> true
        storedPositionMs == 0L -> true
        else -> kotlin.math.abs(
            positionMs - lastSavedPositionMs,
        ) >= MIN_MOVEMENT_MS
    }
}

/**
 * Service-side periodic podcast position save (v4.41).
 * The screen's throttled save only runs while the
 * podcast tab is open, and the service's exact save
 * only fires on pause/error/destroy — a long
 * background listen killed by the system lost
 * everything since the tab closed. The service now
 * also saves on its existing periodic tick, but only
 * while actually playing: a paused podcast's point is
 * already exact from the pause save, and re-writing
 * it forever would only churn prefs.
 *
 * Guards: position zero never overwrites a stored
 * point (a player that has not started reports 0);
 * inside the end margin counts as finished — the
 * known episode is marked through its owner and the
 * single saved-podcast slot clears instead of
 * offering a resume at the credits; the ad-hoc slot
 * is not written for a point too close to the start
 * to be worth resuming (the known episode's own
 * resume point still saves, its owner throttles).
 */
object PodcastPeriodicSavePolicy {

    /** Below this, the ad-hoc resume offer is pointless. */
    const val MIN_SAVED_POSITION_MS = 5_000L

    /** This close to the end counts as finished. */
    const val END_MARGIN_MS = 10_000L

    enum class Action {
        /** Nothing to write this tick. */
        NONE,

        /** Save the known episode's resume point. */
        SAVE_EPISODE,

        /** Save the single ad-hoc saved-podcast slot. */
        SAVE_SAVED_PODCAST,

        /** Both: known episode + saved-podcast slot. */
        SAVE_BOTH,

        /** Finished: mark episode, clear saved slot. */
        FINISHED,
    }

    fun decide(
        isPlaying: Boolean,
        positionMs: Long,
        durationMs: Long,
        knownEpisode: Boolean,
    ): Action {
        if (!isPlaying || positionMs <= 0L) return Action.NONE
        if (durationMs > 0L &&
            positionMs >= durationMs - END_MARGIN_MS
        ) {
            return Action.FINISHED
        }
        val saveSaved = positionMs >= MIN_SAVED_POSITION_MS
        return when {
            knownEpisode && saveSaved -> Action.SAVE_BOTH
            knownEpisode -> Action.SAVE_EPISODE
            saveSaved -> Action.SAVE_SAVED_PODCAST
            else -> Action.NONE
        }
    }
}

/**
 * Generation gate for podcast download callbacks (v3.15). The
 * manager used to accept a callback whenever the episode id
 * still matched the active one — so cancelling an episode and
 * quickly re-queueing the same episode let the OLD attempt's
 * late done/error land on the NEW attempt. Every start and
 * every cancel moves the generation on; only the current
 * generation's callbacks may change state.
 */
class PodcastDownloadGate {
    private var generation = 0L
    private var activeId: String? = null

    /** Begin an attempt; returns its generation token. */
    @Synchronized
    fun begin(id: String): Long {
        generation++
        activeId = id
        return generation
    }

    /** True only for the current attempt of [id]. */
    @Synchronized
    fun isCurrent(id: String, token: Long): Boolean =
        activeId == id && generation == token

    /** End the current attempt (done, error or cancel). */
    @Synchronized
    fun invalidate() {
        generation++
        activeId = null
    }

    @Synchronized
    fun active(): String? = activeId
}

/**
 * Podcast download stall watchdog (v4.30): the song queue
 * has had a stall watcher since v4.24, but a podcast
 * episode whose yt-dlp/ffmpeg hung without progress
 * blocked the single podcast gate forever. Progress is
 * the reported percent; any change re-arms the full
 * window, so a slow-but-moving episode is never cut.
 * Fifteen minutes without one percent of movement is a
 * hang, not a slow network.
 */
object PodcastStallPolicy {
    const val STALL_TIMEOUT_MS: Long = 15L * 60L * 1000L

    /**
     * Progress moved (v4.31): percent OR bytes. An
     * unknown-total or very large episode can flow
     * bytes for a long time at one integer percent;
     * percent-only watching falsely failed it.
     */
    fun moved(
        lastPercent: Int,
        lastBytes: Long,
        percent: Int,
        bytes: Long,
    ): Boolean = percent != lastPercent || bytes != lastBytes

    fun isStalled(
        lastProgressAtMs: Long,
        nowMs: Long,
        timeoutMs: Long = STALL_TIMEOUT_MS,
    ): Boolean = timeoutMs > 0L &&
        lastProgressAtMs > 0L &&
        nowMs - lastProgressAtMs >= timeoutMs
}

/**
 * Episode list filter (v4.38): display-only. Storage,
 * played cleanup and delete confirmation always use the
 * whole episode list, never the filtered view, so a chip
 * can never hide bytes or shrink a delete. Podcast-only;
 * no library category is reachable from here.
 */
enum class PodcastEpisodeFilter { ALL, UNPLAYED, DOWNLOADED }

object PodcastEpisodeFilterPlanner {

    data class Counts(
        val all: Int,
        val unplayed: Int,
        val downloaded: Int,
    ) {
        fun forFilter(filter: PodcastEpisodeFilter): Int =
            when (filter) {
                PodcastEpisodeFilter.ALL -> all
                PodcastEpisodeFilter.UNPLAYED -> unplayed
                PodcastEpisodeFilter.DOWNLOADED -> downloaded
            }
    }

    fun counts(episodes: List<PodcastEpisode>): Counts = Counts(
        all = episodes.size,
        unplayed = episodes.count { !it.played },
        downloaded = episodes.count {
            it.status == PodcastDownloadStatus.DOWNLOADED
        },
    )

    /** Filtered view in the list's own order; never re-sorted. */
    fun filter(
        episodes: List<PodcastEpisode>,
        filter: PodcastEpisodeFilter,
    ): List<PodcastEpisode> = when (filter) {
        PodcastEpisodeFilter.ALL -> episodes
        PodcastEpisodeFilter.UNPLAYED ->
            episodes.filter { !it.played }
        PodcastEpisodeFilter.DOWNLOADED -> episodes.filter {
            it.status == PodcastDownloadStatus.DOWNLOADED
        }
    }
}

/**
 * Battery-saver prefetch queue-gate (v4.38): while battery
 * saver is on and the phone is not charging, no NEW
 * backlog-prefetch episode is queued. Manual downloads and
 * subscription auto-download are untouched, and nothing
 * already queued or downloading is cancelled or deleted —
 * the gate only stops the prefetch promise from spending
 * a saver-mode battery. Charging (or saver off) opens it.
 */
object PodcastPrefetchBatteryPolicy {

    fun mayQueuePrefetch(
        batterySaverOn: Boolean,
        charging: Boolean,
    ): Boolean = !batterySaverOn || charging
}
