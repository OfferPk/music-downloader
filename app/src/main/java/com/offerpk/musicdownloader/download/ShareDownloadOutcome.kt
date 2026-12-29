package com.offerpk.musicdownloader.download

import java.util.concurrent.atomic.AtomicBoolean

/**
 * The truthful result of handing one shared link to an engine
 * (v3.16). The share sheet used to toast "Download started"
 * before the engine was even ready — and said the same when the
 * link was in fact held for Wi-Fi/budget/schedule, saved behind
 * another held link, already queued, still being checked against
 * the library, paused without being saved, or not started at
 * all. Every engine entry point now returns exactly what
 * happened, and the share UI says only that.
 */
enum class ShareDownloadOutcome(val messageKey: String) {
    /** Accepted into the download queue (running or waiting). */
    QUEUED("share_started"),

    /** The same link was already active/queued; nothing added. */
    ALREADY_QUEUED("share_already_queued"),

    /** Held by Wi-Fi Only; auto-starts on unmetered Wi-Fi. */
    WAITING_WIFI("share_waiting_wifi"),

    /** Held by the mobile-data budget pause. */
    WAITING_BUDGET("share_waiting_budget"),

    /** Held by the download schedule window/conditions. */
    WAITING_SCHEDULE("share_waiting_schedule"),

    /**
     * Saved behind another held/running job (v2.95 held links):
     * not lost, starts when its turn/release comes.
     */
    HELD_SAVED("share_held_saved"),

    /**
     * The held store is full (v4.37 cap): this link was
     * NOT saved and nothing already saved was evicted
     * for it. Saying HELD_SAVED here would lose the
     * link silently; the queue screen also carries the
     * refused count until dismissed.
     */
    HELD_REFUSED_FULL("share_held_full"),

    /**
     * YouTube single link: the library duplicate check is still
     * running. It either queues, or the app asks Play / Download
     * anyway — neither has happened yet at toast time.
     */
    CHECKING_DUPLICATE("share_checking_duplicate"),

    /**
     * Paused and deliberately NOT saved (shared-audio budget
     * pause): the user must share again later. Saying "queued"
     * here would lose the link silently.
     */
    PAUSED_NOT_SAVED("share_paused_not_saved"),

    /** Engine not ready or link rejected: nothing was started. */
    NOT_STARTED("share_not_started"),
}

/**
 * Launch-restore retention (v4.39): a saved job whose
 * restore submit ended CHECKING_DUPLICATE (the async
 * library check has not queued it yet) or NOT_STARTED
 * (engine/link refused this attempt) used to fall out
 * of the pending mirror the moment restore finished —
 * process death in that window lost the job for good.
 * Those two outcomes stay in notYetRestored, so the
 * mirror keeps their saved line, until the job is
 * actually visible queued/waiting (then the mirror's
 * own current line owns it and the retained copy is
 * pruned). HELD_REFUSED_FULL is retained the same
 * way: the held store refused it, so the mirror line
 * is its only home. Every other outcome already has
 * a live home (queue, waiting slot, held store) or
 * was deliberately not saved (PAUSED_NOT_SAVED), so
 * retaining it would resurrect a job the user may
 * cancel. A restore submit that THROWS is retained
 * by the caller exactly like NOT_STARTED.
 */
/**
 * Share held-fallback truth (v4.43, Enh 1). The
 * fallback used to ignore the HeldSaveResult (a full
 * held store still toasted "saved"), stamp every
 * save WIFI-held even when the real blocker was the
 * engine or another hand-off, and write the global
 * quality before the outcome was known. Now the
 * toast follows the result, the held reason is the
 * actual blocker, and the global quality persists
 * only on an accepted outcome.
 */
object ShareHeldFallbackPolicy {

    /** Why the share could not hand off directly. */
    enum class Blocker { OFFLINE, ENGINE_NOT_READY, HAND_OFF_IN_FLIGHT }

    /**
     * Held reason for [blocker]: WIFI only when the
     * job truly waits for network; engine/hand-off
     * saves carry no invented gate.
     */
    fun heldGate(
        blocker: Blocker,
    ): DownloadQueueUx.HeldGate? = when (blocker) {
        Blocker.OFFLINE -> DownloadQueueUx.HeldGate.WIFI
        Blocker.ENGINE_NOT_READY,
        Blocker.HAND_OFF_IN_FLIGHT -> null
    }

    /** Per-job Wi-Fi-only only for the offline save. */
    fun wifiOnly(blocker: Blocker): Boolean =
        blocker == Blocker.OFFLINE

    /**
     * Toast outcome for a fallback save: exactly what
     * the held store did (saved vs refused-full).
     */
    fun toastOutcome(
        result: DownloadQueueUx.HeldSaveResult,
    ): ShareDownloadOutcome = result.outcome

    /**
     * The sheet's format becomes the global quality
     * only when this job was accepted with it.
     * Already-queued (its own snapshot stands),
     * refused-full, paused-not-saved and not-started
     * never rewrite the global setting.
     */
    fun persistGlobalQuality(
        outcome: ShareDownloadOutcome,
    ): Boolean = when (outcome) {
        ShareDownloadOutcome.QUEUED,
        ShareDownloadOutcome.WAITING_WIFI,
        ShareDownloadOutcome.WAITING_BUDGET,
        ShareDownloadOutcome.WAITING_SCHEDULE,
        ShareDownloadOutcome.HELD_SAVED,
        ShareDownloadOutcome.CHECKING_DUPLICATE -> true
        ShareDownloadOutcome.ALREADY_QUEUED,
        ShareDownloadOutcome.HELD_REFUSED_FULL,
        ShareDownloadOutcome.PAUSED_NOT_SAVED,
        ShareDownloadOutcome.NOT_STARTED -> false
    }
}

fun restoreOutcomeRetains(
    outcome: ShareDownloadOutcome,
): Boolean = when (outcome) {
    ShareDownloadOutcome.CHECKING_DUPLICATE,
    ShareDownloadOutcome.NOT_STARTED,
    ShareDownloadOutcome.HELD_REFUSED_FULL -> true
    else -> false
}

/**
 * One share tap = one hand-off (v3.16). The sheet stayed up
 * while the engine warmed up and the Download button stayed
 * enabled, so a double tap enqueued the same link twice.
 */
class ShareStartGate {
    private val started = AtomicBoolean(false)

    /** True only for the first caller. */
    fun tryBegin(): Boolean = started.compareAndSet(false, true)
}

/**
 * Same pair already in the queue? Pair identity (v3.99):
 * owner + url + category + options — the same link queued
 * as Songs must not silently refuse the explicit Naat copy,
 * while the exact same pair still refuses. A null category
 * (auto-classify) is its own pair, as in retry/held identity.
 */
object QueueDedupe {
    /**
     * v4.25: one YouTube video in many link shapes
     * (youtu.be/X, watch?v=X&si=.., shorts/X,
     * music.youtube.com) is one job — exact-string
     * dedupe downloaded it twice. Category and options
     * stay in the pair key, so the explicit Naat copy
     * of a Songs job still queues. Playlist links are
     * never canonicalised into a single video.
     */
    fun canonicalUrlKey(url: String): String {
        val trimmed = url.trim()
        if ("list=" in trimmed) return trimmed
        val id = Regex(
            "(?:youtu\\.be/|youtube(?:-nocookie)?\\.com/" +
                "(?:watch\\?[^#]*[?&]v=|shorts/|live/|" +
                "embed/|v/))([A-Za-z0-9_-]{6,})",
        ).find(trimmed)?.groupValues?.get(1)
            ?: Regex(
                "youtube(?:-nocookie)?\\.com/watch\\?v=" +
                    "([A-Za-z0-9_-]{6,})",
            ).find(trimmed)?.groupValues?.get(1)
        return id?.let { "yt:$it" } ?: trimmed
    }

    fun isAlreadyQueued(
        existing: List<List<String?>>,
        owner: String,
        url: String,
        category: String? = null,
        options: String? = null,
    ): Boolean = url.isNotBlank() &&
        existing.any {
            it.size == 4 && it[0] == owner &&
                it[1]?.let { canonicalUrlKey(it) } ==
                canonicalUrlKey(url) &&
                it[2] == category && it[3] == options
        }
}

/**
 * Share network truth (v4.44): a captive portal or an
 * unvalidated network is NOT online. The share sheet
 * used to read only NET_CAPABILITY_INTERNET, so a
 * hotel/cafe captive page counted as online and the
 * job submitted as if data could flow (no Wi-Fi-only
 * hold, instant failure). Online requires INTERNET
 * + VALIDATED and no captive portal — anything else
 * takes the honest offline held path.
 */
object ShareNetworkPolicy {
    fun isOnline(
        hasInternet: Boolean,
        validated: Boolean,
        captivePortal: Boolean,
    ): Boolean = hasInternet && validated && !captivePortal
}
