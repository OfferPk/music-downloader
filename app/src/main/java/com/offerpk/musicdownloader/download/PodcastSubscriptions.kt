package com.offerpk.musicdownloader.download

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Podcast subscriptions (v2.84): follow a YouTube channel or
 * playlist and notice new episodes.
 *
 * Honest by design: there is no server and no push. A check runs
 * when the user taps "Check now", or in the background roughly
 * every [PodcastSubscriptionPlanner.BACKGROUND_INTERVAL_HOURS]
 * hours when Android allows it (WorkManager periodic work — the
 * phone decides the exact moment, battery saver may defer it).
 * The UI says exactly that and shows the last checked time; it
 * never claims live alerts.
 *
 * Everything here is pure (no Android, no network) so URL
 * normalising, new-episode detection, auto-download Wi-Fi rules
 * and played-cleanup safety are unit-tested without a device.
 * Episodes stay podcast-only: a subscription can add episodes to
 * the podcast list/queue, never a library Song, and cleanup only
 * ever names played downloaded episode files, after explicit
 * confirmation — Songs / Naat / Qawwali are never touched.
 */
data class PodcastSubscription(
    /** Normalised channel/playlist URL — the stable identity. */
    val url: String,
    /** Show name once a check resolves it; blank until then. */
    val title: String = "",
    /** Queue new episodes for download without being asked. */
    val autoDownload: Boolean = false,
    /**
     * Auto-download only on unmetered Wi-Fi: on mobile data the
     * episode waits as WAITING_WIFI instead of downloading.
     * (The global Download-only-on-Wi-Fi setting also applies.)
     */
    val autoWifiOnly: Boolean = true,
    /** Last successful check; 0 = never checked yet. */
    val lastCheckedMs: Long = 0L,
    /** New episodes found by the most recent check. */
    val lastNewCount: Int = 0,
    /** Plain-language failure of the last check, if it failed. */
    val lastError: String? = null,
    /**
     * Episode ids already seen on this channel/playlist, newest
     * first, capped — so "new" means genuinely new, and the
     * first check can seed a baseline instead of flooding the
     * list (and the auto-download queue) with old episodes.
     */
    val seenIds: List<String> = emptyList(),
    val addedAtMs: Long = 0L,
    /** Last check attempt, success or failure; 0 = never tried. */
    val lastAttemptMs: Long = 0L,
    /** Last failed attempt; 0 = no failure recorded. */
    val lastFailureMs: Long = 0L,
    /**
     * Failed checks in a row (v3.72); reset by any success.
     * Drives the exponential retry backoff so a dead feed on an
     * offline phone stops waking the radio every hour.
     */
    val consecutiveFailures: Int = 0,
    /**
     * Auto-download only while charging (v4.58 slice C):
     * an auto-queued episode of this show does not START
     * until the phone is charging (ChargingPolicy truth).
     * Default false; appended codec field, so an old save
     * reads exactly as before. A manual Download tap is
     * exempt and clears the episode's flag.
     */
    val autoChargingOnly: Boolean = false,
    /**
     * Most auto episodes of this show queued / waiting /
     * downloading at once (v4.58 slice C): the user's
     * choice of 1, 3 or 5, default 3 (the shipped
     * per-check cap). Appended codec field; old saves
     * read 3. Lowering it never cancels queued work —
     * it only stops new auto queueing past the choice.
     */
    val autoMaxQueue: Int = 3,
)

/**
 * Honest subscribe outcome (v4.36): the UI must be able to
 * say "the 500 limit is reached" instead of silently
 * clearing the field as if the show was added. Existing
 * subscriptions are never deleted to make room.
 */
enum class PodcastSubscribeOutcome {
    ADDED,
    ALREADY_SUBSCRIBED,
    CAP_REACHED,
    INVALID_LINK,
}

/** Result of one subscribe attempt; list unchanged unless added. */
data class PodcastSubscribeResult(
    val subscriptions: List<PodcastSubscription>,
    val outcome: PodcastSubscribeOutcome,
)

/** One entry a subscription check found on the channel/playlist. */
data class PodcastFeedEntry(
    val id: String,
    val title: String,
    val show: String = "",
    val durationMs: Long = 0L,
    /**
     * Cleaned, capped feed description (v4.61 slice
     * C) for local topic/guest search; blank when
     * the listing reported none. Phone only.
     */
    val description: String = "",
)

enum class PodcastAutoDownload {
    /** Auto-download is off: the episode is only listed. */
    OFF,

    /** Queue it; existing Wi-Fi/budget/schedule gates apply. */
    QUEUE,

    /**
     * Queue it as Wi-Fi-waiting: this subscription's Wi-Fi-only
     * auto rule holds it on metered data even when the global
     * Download-only-on-Wi-Fi setting is off.
     */
    QUEUE_WIFI_ONLY,
}

object PodcastSubscriptionPlanner {

    /** Background check cadence asked of WorkManager. */
    const val BACKGROUND_INTERVAL_HOURS = 12L

    /** Entries fetched per check (newest first). */
    const val FETCH_LIMIT = 20

    /** Seen-id memory cap per subscription. */
    const val SEEN_CAP = 100

    /**
     * Subscription cap (v4.36): the same 500 a backup may
     * carry, so a list the app accepts can always be backed
     * up whole. Reaching it refuses only the NEW show —
     * existing subscriptions are never deleted, trimmed or
     * reordered to make room, including a legacy list that
     * is already over the cap.
     */
    const val MAX_SUBSCRIPTIONS = 500

    /** A failed check may retry in the background after this. */
    const val FAILURE_RETRY_HOURS = 1L

    /** Backoff ceiling: never rarer than the normal cadence. */
    const val FAILURE_BACKOFF_MAX_HOURS = BACKGROUND_INTERVAL_HOURS

    /** Stored failure streak cap; beyond it the delay is flat. */
    const val FAILURE_STREAK_CAP = 10

    /**
     * Exponential retry delay after [consecutiveFailures]
     * failures in a row (v3.72): 1h, 2h, 4h, 8h, then capped at
     * the normal 12h cadence. An old save with an error but no
     * streak recorded counts as one failure, so its retry time
     * is exactly what it was before backoff existed.
     */
    /**
     * Background feed-check gate (v4.52 Enh 2): the
     * unattended listing defers while the data budget
     * pauses or the schedule waits. Deferring records
     * nothing — no stamp, no streak — so the same due
     * shows check at the next in-gate run. Manual
     * taps never ask this.
     */
    fun backgroundFeedCheckDeferred(
        budgetPaused: Boolean,
        scheduleBlocked: Boolean,
    ): Boolean = budgetPaused || scheduleBlocked

    /**
     * Background-check Wi-Fi rule (v3.83): a subscription's
     * autoWifiOnly only defers the check when auto-download
     * is actually on. With auto-download off the check only
     * lists new episodes, so the default-true flag must not
     * silence it on metered data forever.
     */
    fun backgroundCheckAllowed(
        autoDownload: Boolean,
        autoWifiOnly: Boolean,
        metered: Boolean,
        globalWifiOnly: Boolean,
    ): Boolean = !metered ||
        !(globalWifiOnly || (autoDownload && autoWifiOnly))

    fun failureBackoffHours(consecutiveFailures: Int): Long {
        val streak = consecutiveFailures.coerceIn(1, FAILURE_STREAK_CAP)
        var hours = FAILURE_RETRY_HOURS
        repeat(streak - 1) { hours *= 2L }
        return hours.coerceAtMost(FAILURE_BACKOFF_MAX_HOURS)
    }

    private val HANDLE = Regex("^@[A-Za-z0-9._-]{3,30}$")
    private val CHANNEL_ID = Regex("^UC[A-Za-z0-9_-]{22}$")
    private val PLAYLIST_ID = Regex("^[A-Za-z0-9_-]{10,}$")
    private val CUSTOM_NAME = Regex("^[A-Za-z0-9._-]{1,60}$")

    /**
     * Normalise what the user pasted into a subscription URL, or
     * null when it is not a channel/playlist: a bare @handle, a
     * channel URL (@handle, /channel/UC…, /c/name, /user/name,
     * with or without /videos), or a playlist link (including a
     * watch link carrying list=). A plain video link is refused —
     * that is an episode, not a subscription.
     */
    fun normalizeSubscriptionUrl(raw: String): String? {
        // v3.80 canonical: scheme/host/handle/custom-name
        // case never creates a second subscription for the
        // same show; playlist id case is never touched;
        // fragments drop; RD radio-mix (ever-changing) and
        // non-videos tabs refuse instead of silently
        // becoming /videos.
        val text = raw.trim().substringBefore('#')
        if (text.isEmpty()) return null
        if (HANDLE.matches(text)) {
            return "https://www.youtube.com/" +
                "${text.lowercase()}/videos"
        }
        val lower = text.lowercase()
        val schemeLen = when {
            lower.startsWith("https://") -> 8
            lower.startsWith("http://") -> 7
            else -> 0
        }
        var noScheme = text.drop(schemeLen)
        val lowerRest = noScheme.lowercase()
        noScheme = when {
            lowerRest.startsWith("www.") -> noScheme.drop(4)
            lowerRest.startsWith("m.") -> noScheme.drop(2)
            else -> noScheme
        }
        val hostLower = noScheme.lowercase()
        if (!hostLower.startsWith("youtube.com/") &&
            !hostLower.startsWith("music.youtube.com/")
        ) {
            return null
        }
        val rest = noScheme.substringAfter('/')
        val path = rest.substringBefore('?').trim('/')
        val query = rest.substringAfter('?', "")
        val listId = query.split('&')
            .firstOrNull { it.startsWith("list=") }
            ?.removePrefix("list=")
            ?.takeIf {
                PLAYLIST_ID.matches(it) &&
                    !it.startsWith("RD")
            }
        val segments = path.split('/').filter { it.isNotBlank() }
        // Tab position: @handle/<tab>, channel|id/<tab>,
        // c|name/<tab>; playlist/watch carry no tab.
        val first = segments.getOrNull(0)?.lowercase()
        val tab = when {
            first == null -> null
            first.startsWith("@") ->
                segments.getOrNull(1)?.lowercase()
            first in setOf("channel", "c", "user") ->
                segments.getOrNull(2)?.lowercase()
            else -> null
        }
        if (tab != null && tab != "videos" &&
            segments[0].lowercase() != "playlist"
        ) {
            // /podcasts, /shorts, /streams etc: refuse
            // plainly rather than subscribing to /videos.
            return listId?.let {
                "https://www.youtube.com/playlist?list=$it"
            }
        }
        return when {
            segments.size >= 1 && HANDLE.matches(segments[0]) ->
                "https://www.youtube.com/" +
                    "${segments[0].lowercase()}/videos"
            segments.size >= 2 &&
                segments[0].equals("channel", true) &&
                CHANNEL_ID.matches(segments[1]) ->
                "https://www.youtube.com/channel/" +
                    "${segments[1]}/videos"
            segments.size >= 2 &&
                (segments[0].equals("c", true) ||
                    segments[0].equals("user", true)) &&
                CUSTOM_NAME.matches(segments[1]) &&
                segments[1] != "." && segments[1] != ".." ->
                "https://www.youtube.com/" +
                    "${segments[0].lowercase()}/" +
                    "${segments[1].lowercase()}/videos"
            listId != null ->
                "https://www.youtube.com/playlist?list=$listId"
            else -> null
        }
    }

    /**
     * Subscribe with an honest outcome (v4.36). A duplicate
     * is reported as already-subscribed (never a cap
     * refusal, even at the cap), an invalid link changes
     * nothing, and at [MAX_SUBSCRIPTIONS] distinct shows a
     * new one is refused with the list returned exactly as
     * it was — nothing existing is ever deleted.
     */
    fun subscribeOutcome(
        subscriptions: List<PodcastSubscription>,
        url: String,
        nowMs: Long,
    ): PodcastSubscribeResult {
        val canonical = normalizeSubscriptionUrl(url)
            ?: return PodcastSubscribeResult(
                subscriptions,
                PodcastSubscribeOutcome.INVALID_LINK,
            )
        val existing = subscriptions.map {
            normalizeSubscriptionUrl(it.url) ?: it.url
        }.toSet()
        return when {
            canonical in existing -> PodcastSubscribeResult(
                subscriptions,
                PodcastSubscribeOutcome.ALREADY_SUBSCRIBED,
            )
            existing.size >= MAX_SUBSCRIPTIONS ->
                PodcastSubscribeResult(
                    subscriptions,
                    PodcastSubscribeOutcome.CAP_REACHED,
                )
            else -> PodcastSubscribeResult(
                subscriptions + PodcastSubscription(
                    url = canonical, addedAtMs = nowMs,
                ),
                PodcastSubscribeOutcome.ADDED,
            )
        }
    }

    /** Add a subscription; subscribing twice keeps the first. */
    fun subscribe(
        subscriptions: List<PodcastSubscription>,
        url: String,
        nowMs: Long,
    ): List<PodcastSubscription> =
        subscribeOutcome(subscriptions, url, nowMs).subscriptions

    fun unsubscribe(
        subscriptions: List<PodcastSubscription>,
        url: String,
    ): List<PodcastSubscription> =
        subscriptions.filterNot { it.url == url }

    /**
     * Fold one check's fetched entries into a subscription.
     * Returns the updated subscription and the genuinely new
     * entries (newest first). The first successful check only
     * seeds the baseline: everything fetched counts as seen and
     * nothing is "new", so subscribing never floods the episode
     * list or auto-downloads a back catalogue. An episode the
     * user already added by hand is never re-added as new.
     */
    fun applyCheck(
        subscription: PodcastSubscription,
        fetched: List<PodcastFeedEntry>,
        existingEpisodeIds: Set<String>,
        nowMs: Long,
    ): Pair<PodcastSubscription, List<PodcastFeedEntry>> {
        val clean = fetched
            .filter { it.id.isNotBlank() }
            .distinctBy { it.id }
        // Baseline seed (v3.15): also when a previous check
        // found nothing at all (empty channel), so lastCheckedMs
        // was set with an empty seen list — the next check must
        // seed, not flood the list/auto-download with the whole
        // back catalogue as "new".
        val firstCheck = subscription.lastCheckedMs == 0L ||
            subscription.seenIds.isEmpty()
        val newEntries = if (firstCheck) {
            emptyList()
        } else {
            clean.filter {
                it.id !in subscription.seenIds &&
                    it.id !in existingEpisodeIds
            }
        }
        val seen = (clean.map { it.id } + subscription.seenIds)
            .distinct()
            .take(SEEN_CAP)
        val title = clean.firstOrNull { it.show.isNotBlank() }
            ?.show ?: subscription.title
        return subscription.copy(
            title = title,
            lastCheckedMs = nowMs,
            lastNewCount = newEntries.size,
            lastError = null,
            lastAttemptMs = nowMs,
            lastFailureMs = 0L,
            consecutiveFailures = 0,
            seenIds = seen,
        ) to newEntries
    }

    /** A failed check keeps the baseline and says so plainly. */
    fun applyCheckFailure(
        subscription: PodcastSubscription,
        message: String,
        nowMs: Long = System.currentTimeMillis(),
    ): PodcastSubscription = subscription.copy(
        lastError = message,
        lastAttemptMs = nowMs.coerceAtLeast(0L),
        lastFailureMs = nowMs.coerceAtLeast(0L),
        consecutiveFailures = (subscription.consecutiveFailures + 1)
            .coerceIn(1, FAILURE_STREAK_CAP),
    )

    enum class CheckStatus { NEVER, FAILED, DUE, SCHEDULED }

    /**
     * Backoff badge state (v3.73): backing off only while a
     * failed feed's retry is still in the future. Streak and
     * delay are the exact numbers the UI shows; a due retry
     * or a healthy feed never wears the badge.
     */
    data class BackoffState(
        val backingOff: Boolean,
        val streak: Int,
        val delayHours: Long,
        val retryAtMs: Long,
    )

    fun backoffState(
        subscription: PodcastSubscription,
        nowMs: Long,
    ): BackoffState {
        val streak = subscription.consecutiveFailures
            .coerceIn(0, FAILURE_STREAK_CAP)
        val retryAt = nextCheckMs(subscription, nowMs)
        return BackoffState(
            backingOff = !subscription.lastError.isNullOrBlank() &&
                retryAt > nowMs,
            streak = maxOf(streak, 1),
            delayHours = failureBackoffHours(streak),
            retryAtMs = retryAt,
        )
    }

    data class CheckSummary(
        val total: Int = 0,
        val never: Int = 0,
        val failed: Int = 0,
        val due: Int = 0,
        val scheduled: Int = 0,
        /** Sum of last-check new counts (v3.76). */
        val newTotal: Int = 0,
        /** Earliest future check; 0 when one is due now/none. */
        val nextCheckMs: Long = 0L,
    )

    /**
     * When the next background check is honestly due. Manual
     * Check now is always allowed; this is only the background
     * cadence: success +12h, failure +1h, never = now. A clock
     * moved backwards never parks a check in the far future.
     */
    fun nextCheckMs(
        subscription: PodcastSubscription,
        nowMs: Long,
    ): Long {
        val hour = 60L * 60L * 1000L
        if (!subscription.lastError.isNullOrBlank()) {
            // Old saves have an error but no failure time:
            // due now, never guessed from the success time.
            val base = listOf(
                subscription.lastFailureMs,
                subscription.lastAttemptMs,
            ).firstOrNull { it > 0L } ?: return 0L
            if (base > nowMs) return nowMs
            return base + failureBackoffHours(
                subscription.consecutiveFailures,
            ) * hour
        }
        if (subscription.lastCheckedMs <= 0L) return 0L
        if (subscription.lastCheckedMs > nowMs) return nowMs
        return subscription.lastCheckedMs +
            BACKGROUND_INTERVAL_HOURS * hour
    }

    fun checkStatus(
        subscription: PodcastSubscription,
        nowMs: Long,
    ): CheckStatus = when {
        !subscription.lastError.isNullOrBlank() ->
            CheckStatus.FAILED
        subscription.lastCheckedMs <= 0L &&
            subscription.lastAttemptMs <= 0L -> CheckStatus.NEVER
        nextCheckMs(subscription, nowMs) <= nowMs ->
            CheckStatus.DUE
        else -> CheckStatus.SCHEDULED
    }

    fun checkSummary(
        subscriptions: List<PodcastSubscription>,
        nowMs: Long,
    ): CheckSummary {
        val clean = subscriptions
            .filter { it.url.isNotBlank() }
            .distinctBy { it.url }
        val next = clean.map { nextCheckMs(it, nowMs) }
        return CheckSummary(
            total = clean.size,
            never = clean.count {
                checkStatus(it, nowMs) == CheckStatus.NEVER
            },
            failed = clean.count {
                checkStatus(it, nowMs) == CheckStatus.FAILED
            },
            due = next.count { it <= nowMs },
            scheduled = next.count { it > nowMs },
            newTotal = clean.sumOf { it.lastNewCount.coerceAtLeast(0) },
            nextCheckMs = next.filter { it > nowMs }
                .minOrNull() ?: 0L,
        )
    }

    /**
     * What auto-download may do with a new episode. The Wi-Fi
     * rule is per subscription; the global gates (Download-only-
     * on-Wi-Fi, data budget, scheduler) still apply on top when
     * the episode is queued.
     */
    fun autoDownloadDecision(
        subscription: PodcastSubscription,
        metered: Boolean,
    ): PodcastAutoDownload = when {
        !subscription.autoDownload -> PodcastAutoDownload.OFF
        subscription.autoWifiOnly && metered ->
            PodcastAutoDownload.QUEUE_WIFI_ONLY
        else -> PodcastAutoDownload.QUEUE
    }

    /** Auto-queue caps (v3.80 flood guard). */
    const val AUTO_QUEUE_PER_CHECK = 3
    const val AUTO_QUEUE_GLOBAL = 10

    /**
     * Per-show auto queue choices (v4.58 slice C).
     * The default is the shipped per-check cap, so a
     * show the user never touched behaves exactly as
     * before; the global cap never moves.
     */
    val AUTO_MAX_QUEUE_CHOICES = listOf(1, 3, 5)
    const val AUTO_MAX_QUEUE_DEFAULT = 3

    /** A stored/backup choice, or the default. */
    fun normalizedAutoMaxQueue(value: Int): Int =
        if (value in AUTO_MAX_QUEUE_CHOICES) {
            value
        } else {
            AUTO_MAX_QUEUE_DEFAULT
        }

    /**
     * Charging start gate (v4.58 slice C), pure: an
     * auto episode of a charging-only show may start
     * only while charging. Manual work never asks
     * this — the caller exempts it, and a manual tap
     * clears the episode flag besides.
     */
    fun autoChargingAllowsStart(
        autoChargingOnly: Boolean,
        charging: Boolean,
    ): Boolean = !autoChargingOnly || charging

    /**
     * Which of this check's new episodes may auto-queue:
     * newest first, at most [AUTO_QUEUE_PER_CHECK] per check
     * and [AUTO_QUEUE_GLOBAL] auto episodes queued/waiting/
     * downloading in total. The rest stay listed as
     * NOT_DOWNLOADED — nothing is deleted or hidden, and a
     * manual Download tap is never capped by this.
     */
    fun autoQueueIds(
        newIdsNewestFirst: List<String>,
        existingAutoActive: Int,
        perShowAutoActive: Int = 0,
        autoMaxQueue: Int = AUTO_MAX_QUEUE_DEFAULT,
    ): Set<String> {
        val room = (AUTO_QUEUE_GLOBAL - existingAutoActive)
            .coerceAtLeast(0)
        // v4.58 slice C: the show's own choice bounds
        // its active auto episodes (already-queued
        // work counts, so lowering the choice never
        // cancels anything — it only leaves no room).
        val showRoom = (normalizedAutoMaxQueue(autoMaxQueue) -
            perShowAutoActive.coerceAtLeast(0))
            .coerceAtLeast(0)
        return newIdsNewestFirst
            .take(minOf(showRoom, room))
            .toSet()
    }

    /**
     * Cap-held promotion (v3.84): when an auto slot opens,
     * cap-held episodes promote up to each show's own
     * autoMaxQueue choice (v4.58 slice C; shipped
     * default 3) and never past [AUTO_QUEUE_GLOBAL]
     * active auto episodes. Only
     * episodes the cap itself held (marker + subscription
     * provenance + still not downloaded) can promote — a
     * manual not-downloaded episode never auto-queues.
     *
     * Order (v4.47 Core 9): with a clock supplied, a
     * bounded interest boost plus bounded age
     * anti-starve ([PodcastInterestQueueRanking]) —
     * a much-heard field's fresh episode may pass a
     * moderately old one, a long-held episode of any
     * field eventually passes both. Without a clock
     * and weights the legacy newest-first order is
     * kept exactly. Eligibility and caps never move;
     * only the order among the held does.
     */
    fun capHeldPromotionIds(
        episodes: List<PodcastEpisode>,
        existingAutoActive: Int,
        interestWeights: Map<PodcastCategory, Double> =
            emptyMap(),
        nowMs: Long = 0L,
        subscriptions: List<PodcastSubscription> =
            emptyList(),
    ): List<String> {
        val room = (AUTO_QUEUE_GLOBAL - existingAutoActive)
            .coerceAtLeast(0)
        if (room == 0) return emptyList()
        val held = episodes.withIndex().filter { (_, episode) ->
            episode.capHeld &&
                // v4.50 Core 5: a user-deleted episode
                // never promotes back by itself.
                !episode.userDeleted &&
                episode.status ==
                PodcastDownloadStatus.NOT_DOWNLOADED &&
                episode.sourceSubscriptionUrl.isNotBlank()
        }
        val ordered = if (nowMs <= 0L &&
            interestWeights.isEmpty()
        ) {
            held.sortedWith(
                compareByDescending<IndexedValue<PodcastEpisode>> {
                    it.value.addedAtMs
                }.thenBy { it.index },
            )
        } else {
            held.sortedWith(
                compareByDescending<IndexedValue<PodcastEpisode>> {
                    PodcastInterestQueueRanking.score(
                        it.value, interestWeights, nowMs,
                    )
                }.thenByDescending { it.value.addedAtMs }
                    .thenBy { it.index },
            )
        }
        // v4.58 slice C: each show promotes only up
        // to its own autoMaxQueue active auto
        // episodes (already-queued work counts, so a
        // lowered choice promotes nothing until the
        // queue drains — and never cancels queued
        // work). The global cap still bounds the
        // batch. No subscriptions supplied (legacy
        // callers) keeps the shipped default of 3
        // per show; a supplied list with no row for
        // the show promotes nothing for it.
        val maxByShow = subscriptions.associate {
            it.url to normalizedAutoMaxQueue(it.autoMaxQueue)
        }
        val activeByShow = autoActiveCountByShow(episodes)
            .toMutableMap()
        val promoted = mutableListOf<String>()
        for (row in ordered) {
            if (promoted.size >= room) break
            val show = row.value.sourceSubscriptionUrl
            val max = if (subscriptions.isEmpty()) {
                AUTO_MAX_QUEUE_DEFAULT
            } else {
                maxByShow[show] ?: continue
            }
            val active = activeByShow[show] ?: 0
            if (active >= max) continue
            activeByShow[show] = active + 1
            promoted += row.value.id
        }
        return promoted
    }

    /**
     * Backlog prefetch (v4.37), pure: which episodes may
     * queue by themselves when the opt-in setting is on.
     * Per followed show at most ONE per trigger — its
     * oldest unplayed, not-yet-downloaded episode
     * (oldest by added time, list order breaking ties)
     * — and only while that show's active auto count
     * is below its autoMaxQueue choice (v4.58 slice C;
     * shipped default 3), so a show never runs past
     * the queue depth its user chose.
     * Played, downloaded, queued, failed and cap-held
     * episodes are all skipped (cap-held already has its
     * own promotion promise), as is any episode with no
     * subscription provenance — a manual episode never
     * prefetches, and no other category is reachable
     * here at all. The same flood caps as auto-download
     * bound the batch: at most [AUTO_QUEUE_PER_CHECK]
     * per trigger and [AUTO_QUEUE_GLOBAL] auto episodes
     * active in total. Toggle off = nothing, always.
     * The caller queues Wi-Fi-only forced + autoQueued,
     * so budget / scheduler / storage gates all apply.
     *
     * Order across shows (v4.47 Core 9): with a clock
     * supplied, bounded interest boost plus bounded
     * age anti-starve ([PodcastInterestQueueRanking]);
     * within a show its oldest unplayed still goes
     * first, and without a clock/weights the legacy
     * oldest-first order is kept exactly. Interest
     * never makes an ineligible episode eligible and
     * never lifts a cap or a gate.
     */
    fun backlogPrefetchIds(
        episodes: List<PodcastEpisode>,
        subscriptions: List<PodcastSubscription>,
        enabled: Boolean,
        existingAutoActive: Int,
        interestWeights: Map<PodcastCategory, Double> =
            emptyMap(),
        nowMs: Long = 0L,
    ): List<String> {
        if (!enabled) return emptyList()
        val room = (AUTO_QUEUE_GLOBAL - existingAutoActive)
            .coerceAtLeast(0)
        if (room == 0) return emptyList()
        val followed = subscriptions
            .map { it.url }
            .filter { it.isNotBlank() }
            .toSet()
        if (followed.isEmpty()) return emptyList()
        val activeStatuses = setOf(
            PodcastDownloadStatus.QUEUED,
            PodcastDownloadStatus.WAITING_WIFI,
            PodcastDownloadStatus.WAITING_BUDGET,
            PodcastDownloadStatus.WAITING_SCHEDULE,
            PodcastDownloadStatus.DOWNLOADING,
        )
        // v4.58 slice C: a show may prefetch while
        // its active auto count is below its own
        // autoMaxQueue choice (default 3). One
        // candidate per show per trigger and the
        // gentle per-trigger batch stay as shipped;
        // lowering the choice never cancels queued
        // work, it only stops new prefetch queueing.
        val maxByShow = subscriptions.associate {
            it.url to normalizedAutoMaxQueue(it.autoMaxQueue)
        }
        val activeByShow = episodes
            .filter {
                it.autoQueued &&
                    it.status in activeStatuses &&
                    it.sourceSubscriptionUrl in followed
            }
            .groupingBy { it.sourceSubscriptionUrl }
            .eachCount()
        return episodes.withIndex()
            .filter { (_, episode) ->
                episode.sourceSubscriptionUrl in followed &&
                    (activeByShow[
                        episode.sourceSubscriptionUrl
                    ] ?: 0) < (maxByShow[
                        episode.sourceSubscriptionUrl
                    ] ?: AUTO_MAX_QUEUE_DEFAULT) &&
                    !episode.played &&
                    // v4.50 Core 5: the oldest unplayed
                    // episode the user deleted is
                    // skipped, never prefetched back;
                    // the next oldest may go instead.
                    !episode.userDeleted &&
                    !episode.capHeld &&
                    episode.status ==
                    PodcastDownloadStatus.NOT_DOWNLOADED
            }
            .groupBy { it.value.sourceSubscriptionUrl }
            .values
            .map { rows ->
                rows.minWithOrNull(
                    compareBy<IndexedValue<PodcastEpisode>> {
                        it.value.addedAtMs
                    }.thenBy { it.index },
                )!!
            }
            .let { candidates ->
                if (nowMs <= 0L && interestWeights.isEmpty()) {
                    candidates.sortedWith(
                        compareBy<IndexedValue<PodcastEpisode>> {
                            it.value.addedAtMs
                        }.thenBy { it.index },
                    )
                } else {
                    candidates.sortedWith(
                        compareByDescending<
                            IndexedValue<PodcastEpisode>
                            > {
                            PodcastInterestQueueRanking.score(
                                it.value,
                                interestWeights,
                                nowMs,
                            )
                        }.thenBy { it.value.addedAtMs }
                            .thenBy { it.index },
                    )
                }
            }
            .take(minOf(AUTO_QUEUE_PER_CHECK, room))
            .map { it.value.id }
    }

    /**
     * Cap-held stale rule (v4.37): a held marker is stale
     * only when its show is gone, or auto-download is off
     * AND backlog prefetch is off. A prefetch-only show
     * (auto off, prefetch on) keeps its held promise and
     * promotes Wi-Fi-only instead of being cleared.
     */
    fun capHeldStale(
        subscription: PodcastSubscription?,
        backlogPrefetchEnabled: Boolean,
    ): Boolean = subscription == null ||
        (!subscription.autoDownload &&
            !backlogPrefetchEnabled)

    /** Count of auto episodes occupying cap slots. */
    fun autoActiveCount(episodes: List<PodcastEpisode>): Int =
        episodes.count {
            it.autoQueued &&
                it.status in setOf(
                    PodcastDownloadStatus.QUEUED,
                    PodcastDownloadStatus.WAITING_WIFI,
                    PodcastDownloadStatus.WAITING_BUDGET,
                    PodcastDownloadStatus.WAITING_SCHEDULE,
                    PodcastDownloadStatus.DOWNLOADING,
                )
        }

    /**
     * Active auto episodes per show (v4.58 slice C):
     * the per-show count the autoMaxQueue choice
     * bounds. Charging-held and gate-waiting auto
     * episodes count — they occupy the queue.
     */
    fun autoActiveCountByShow(
        episodes: List<PodcastEpisode>,
    ): Map<String, Int> = episodes
        .filter {
            it.autoQueued &&
                it.sourceSubscriptionUrl.isNotBlank() &&
                it.status in setOf(
                    PodcastDownloadStatus.QUEUED,
                    PodcastDownloadStatus.WAITING_WIFI,
                    PodcastDownloadStatus.WAITING_BUDGET,
                    PodcastDownloadStatus.WAITING_SCHEDULE,
                    PodcastDownloadStatus.DOWNLOADING,
                )
        }
        .groupingBy { it.sourceSubscriptionUrl }
        .eachCount()

    /** Active auto episodes of one show (v4.58). */
    fun autoActiveCountForShow(
        episodes: List<PodcastEpisode>,
        sourceSubscriptionUrl: String,
    ): Int = autoActiveCountByShow(episodes)[
        sourceSubscriptionUrl
    ] ?: 0

    /**
     * Played-cleanup candidates: downloaded episodes already
     * played, with a safe podcast-folder file name. Nothing else
     * is ever a candidate — unplayed, queued, streaming-only and
     * library audio are all out of reach here.
     */
    fun playedCleanupCandidates(
        episodes: List<PodcastEpisode>,
    ): List<PodcastEpisode> = episodes.filter { episode ->
        episode.played &&
            PodcastEpisodePlanner.deletableFileName(
                episode, confirmed = true,
            ) != null
    }

    fun playedCleanupBytes(episodes: List<PodcastEpisode>): Long =
        playedCleanupCandidates(episodes)
            .sumOf { it.sizeBytes.coerceAtLeast(0L) }

    /**
     * One row of the played-cleanup review list
     * (v4.58 slice C): exactly what the dialog
     * shows — title, show and size — for a played
     * downloaded episode file. Nothing else can
     * become a row.
     */
    data class PlayedCleanupReviewItem(
        val id: String,
        val title: String,
        val show: String,
        val sizeBytes: Long,
    )

    /** Review rows for the current candidates. */
    fun playedCleanupReview(
        episodes: List<PodcastEpisode>,
    ): List<PlayedCleanupReviewItem> =
        playedCleanupCandidates(episodes).map { episode ->
            PlayedCleanupReviewItem(
                id = episode.id,
                title = episode.title,
                show = episode.show,
                sizeBytes = episode.sizeBytes
                    .coerceAtLeast(0L),
            )
        }

    /**
     * Revalidate a confirmed selection at confirm
     * time (v4.58 slice C): only ids the user
     * ticked AND that are still played downloaded
     * candidates right now may be deleted. An
     * episode unplayed, deleted or re-queued while
     * the dialog was open drops out; an unticked
     * candidate is never included.
     */
    fun playedCleanupSelection(
        episodes: List<PodcastEpisode>,
        selectedIds: Set<String>,
    ): List<PodcastEpisode> =
        playedCleanupCandidates(episodes)
            .filter { it.id in selectedIds }

    /** Bytes the ticked, still-valid selection frees. */
    fun playedCleanupSelectedBytes(
        episodes: List<PodcastEpisode>,
        selectedIds: Set<String>,
    ): Long = playedCleanupSelection(episodes, selectedIds)
        .sumOf { it.sizeBytes.coerceAtLeast(0L) }

    /**
     * Background due-ness (v3.74): the worker may check a
     * subscription only when its honest next-check time has
     * arrived — a healthy feed inside its 12h cadence and a
     * failed feed inside its 1h/2h/4h/8h/12h backoff are
     * both left alone. Manual Check now is the user's own
     * tap and stays allowed any time; this gate is only
     * for background work, so backoff is enforced, not
     * just displayed.
     */
    fun isDueForBackground(
        subscription: PodcastSubscription,
        nowMs: Long,
    ): Boolean = nextCheckMs(subscription, nowMs) <= nowMs

    /** Subscriptions a background run may check, in order. */
    fun dueForBackground(
        subscriptions: List<PodcastSubscription>,
        nowMs: Long,
    ): List<PodcastSubscription> = subscriptions
        .filter { it.url.isNotBlank() }
        .distinctBy { it.url }
        .filter { isDueForBackground(it, nowMs) }

    /**
     * Delay until the earliest failed feed's backed-off
     * retry (v3.74), or null when nothing has failed.
     * Bounded 1 minute..12 hours: a retry already due
     * (e.g. the wake was kept by KEEP while a manual check
     * pushed the failure later, then it came due during
     * another check) still gets a near wake instead of
     * dropping the chain until the periodic run, and a
     * far-future clock never parks it past the cadence.
     */
    fun failedRetryDelayMs(
        subscriptions: List<PodcastSubscription>,
        nowMs: Long,
    ): Long? {
        val earliest = subscriptions
            .filter { !it.lastError.isNullOrBlank() }
            .minOfOrNull { nextCheckMs(it, nowMs) }
            ?: return null
        return (earliest - nowMs).coerceIn(
            60L * 1000L,
            FAILURE_BACKOFF_MAX_HOURS * 60L * 60L * 1000L,
        )
    }

    /** True when a background check is due (honest cadence). */
    fun checkDue(lastCheckedMs: Long, nowMs: Long): Boolean =
        lastCheckedMs == 0L || lastCheckedMs > nowMs ||
            nowMs - lastCheckedMs >=
            BACKGROUND_INTERVAL_HOURS * 60L * 60L * 1000L
}

/**
 * Plain-text persistence for subscriptions (SharedPreferences
 * string), same style as [PodcastEpisodeStoreCodec]: URL-encoded
 * tab-separated fields, one subscription per line, corrupt lines
 * skipped — no database, no migration.
 */
object PodcastSubscriptionStoreCodec {

    private fun normalizedAutoMaxQueueForCodec(
        sub: PodcastSubscription,
    ): Int = PodcastSubscriptionPlanner
        .normalizedAutoMaxQueue(sub.autoMaxQueue)

    fun encode(subscriptions: List<PodcastSubscription>): String =
        subscriptions.joinToString("\n") { sub ->
            listOf(
                sub.url,
                sub.title,
                sub.autoDownload.toString(),
                sub.autoWifiOnly.toString(),
                sub.lastCheckedMs.toString(),
                sub.lastNewCount.toString(),
                sub.lastError ?: "",
                sub.seenIds.joinToString(","),
                sub.addedAtMs.toString(),
                sub.lastAttemptMs.toString(),
                sub.lastFailureMs.toString(),
                sub.consecutiveFailures.toString(),
                // Fields 13/14 (v4.58 slice C): charging-
                // only + per-show queue choice, appended
                // at the codec end only.
                sub.autoChargingOnly.toString(),
                normalizedAutoMaxQueueForCodec(sub).toString(),
            ).joinToString("\t") { field ->
                URLEncoder.encode(field, "UTF-8")
            }
        }

    fun decode(raw: String?): List<PodcastSubscription> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.lineSequence().mapNotNull { line ->
            runCatching {
                val fields = line.split("\t").map {
                    URLDecoder.decode(it, "UTF-8")
                }
                if (fields.size < 9 || fields[0].isBlank()) {
                    return@mapNotNull null
                }
                PodcastSubscription(
                    url = fields[0],
                    title = fields[1],
                    autoDownload = fields[2].toBoolean(),
                    autoWifiOnly = fields[3].toBoolean(),
                    lastCheckedMs = fields[4].toLongOrNull() ?: 0L,
                    lastNewCount = fields[5].toIntOrNull() ?: 0,
                    lastError = fields[6].takeIf { it.isNotBlank() },
                    seenIds = fields[7].split(',')
                        .filter { it.isNotBlank() },
                    addedAtMs = fields[8].toLongOrNull() ?: 0L,
                    // Appended in v3.46; old 9-field saves read
                    // as never-attempted, never as corrupt.
                    lastAttemptMs = fields.getOrNull(9)
                        ?.toLongOrNull() ?: 0L,
                    lastFailureMs = fields.getOrNull(10)
                        ?.toLongOrNull() ?: 0L,
                    // Appended in v3.72; older saves read as no
                    // streak, which backoff treats as one.
                    consecutiveFailures = fields.getOrNull(11)
                        ?.toIntOrNull() ?: 0,
                    // Appended in v4.58 slice C; old
                    // saves read charging-only off and
                    // the shipped queue choice of 3.
                    autoChargingOnly = fields.getOrNull(12)
                        ?.toBoolean() ?: false,
                    autoMaxQueue = PodcastSubscriptionPlanner
                        .normalizedAutoMaxQueue(
                            fields.getOrNull(13)
                                ?.toIntOrNull()
                                ?: PodcastSubscriptionPlanner
                                    .AUTO_MAX_QUEUE_DEFAULT,
                        ),
                )
            }.getOrNull()
        }
            // One row per subscription, sane numbers, capped
            // seen memory (v3.15): duplicate/corrupt saved lines
            // used to check (and auto-download) twice.
            .distinctBy { it.url }
            .map { sub ->
                sub.copy(
                    lastCheckedMs = sub.lastCheckedMs.coerceAtLeast(0L),
                    lastNewCount = sub.lastNewCount.coerceAtLeast(0),
                    seenIds = sub.seenIds.distinct()
                        .take(PodcastSubscriptionPlanner.SEEN_CAP),
                    addedAtMs = sub.addedAtMs.coerceAtLeast(0L),
                    lastAttemptMs = sub.lastAttemptMs
                        .coerceAtLeast(0L),
                    lastFailureMs = sub.lastFailureMs
                        .coerceAtLeast(0L),
                    consecutiveFailures = sub.consecutiveFailures
                        .coerceIn(
                            0,
                            PodcastSubscriptionPlanner
                                .FAILURE_STREAK_CAP,
                        ),
                    autoMaxQueue = PodcastSubscriptionPlanner
                        .normalizedAutoMaxQueue(
                            sub.autoMaxQueue,
                        ),
                )
            }
            .toList()
    }
}

/**
 * Restore restriction changes (v4.40): which existing
 * subscriptions a backup restore just restricted, so
 * the manager can live-apply them to already-queued
 * episodes exactly like the manual toggles do —
 * auto-off dequeues auto work (manual kept),
 * Wi-Fi-on flags queued/waiting/active episodes.
 * Loosening never appears here: restore only
 * restricts.
 */
object PodcastRestorePolicy {
    data class Changes(
        val autoTurnedOff: List<String>,
        val wifiTurnedOn: List<String>,
        /** Charging-only turned on (v4.58 slice C). */
        val chargingTurnedOn: List<String> = emptyList(),
    )

    fun changes(
        before: List<PodcastSubscription>,
        after: List<PodcastSubscription>,
    ): Changes {
        val afterByUrl = after.associateBy { it.url }
        val autoOff = mutableListOf<String>()
        val wifiOn = mutableListOf<String>()
        val chargingOn = mutableListOf<String>()
        for (old in before) {
            val new = afterByUrl[old.url] ?: continue
            if (old.autoDownload && !new.autoDownload) {
                autoOff += old.url
            }
            if (!old.autoWifiOnly && new.autoWifiOnly) {
                wifiOn += old.url
            }
            if (!old.autoChargingOnly &&
                new.autoChargingOnly
            ) {
                chargingOn += old.url
            }
            // A lowered autoMaxQueue needs no live
            // action: it never cancels queued work,
            // the planner simply queues no more.
        }
        return Changes(autoOff, wifiOn, chargingOn)
    }
}
