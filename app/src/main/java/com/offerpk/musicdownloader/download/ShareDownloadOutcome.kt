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
 * One share tap = one hand-off (v3.16). The sheet stayed up
 * while the engine warmed up and the Download button stayed
 * enabled, so a double tap enqueued the same link twice.
 */
class ShareStartGate {
    private val started = AtomicBoolean(false)

    /** True only for the first caller. */
    fun tryBegin(): Boolean = started.compareAndSet(false, true)
}

/** Same owner + same non-blank URL already in the queue? */
object QueueDedupe {
    fun isAlreadyQueued(
        existing: List<Pair<String, String>>,
        owner: String,
        url: String,
    ): Boolean = url.isNotBlank() &&
        existing.any { it.first == owner && it.second == url }
}
