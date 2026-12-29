package com.offerpk.musicdownloader.download

/**
 * Pure Wi-Fi Only gate decisions (v2.97). The gate used to
 * apply only to YouTube downloads: Facebook, TikTok, Instagram
 * and generic web links spent mobile data even with Wi-Fi Only
 * on. Every engine now asks here, so the rule is one place and
 * unit-tested without Android.
 */
object WifiOnlyGate {

    /**
     * Hold the job instead of starting it: Wi-Fi Only is on,
     * the connection is metered, and the user has not tapped
     * Download Now Anyway for this job.
     */
    /** v4.20: offline/captive (no validated internet) counts
     *  metered — Wi-Fi Only must hold, not start and fail. */
    fun meteredOrUnknown(
        validatedInternet: Boolean,
        metered: Boolean,
    ): Boolean = !validatedInternet || metered

    fun shouldHold(
        wifiOnlyEnabled: Boolean,
        metered: Boolean,
        ignoreGate: Boolean,
    ): Boolean = wifiOnlyEnabled && metered && !ignoreGate

    /**
     * Active-download park (v4.39): Wi-Fi Only used to
     * gate only the START. A song/Facebook/TikTok/shared
     * download already running when Wi-Fi dropped kept
     * going on metered mobile data — exactly what the
     * setting promises never to spend. The running job
     * parks as QueuedForWifi (its .part and history are
     * kept; the queue treats a gate-held state as an
     * eject, never a cancel) and auto-resumes on
     * unmetered through the existing waiting release.
     * Only the Wi-Fi gate parks mid-download: schedule
     * and budget closings mid-download are unchanged.
     * A live explicit Download Now Anyway grant is
     * exempt — the user already said spend it; an
     * expired grant is not live and parks like any job.
     */
    fun shouldParkActive(
        wifiOnlyEnabled: Boolean,
        metered: Boolean,
        liveExplicitGrant: Boolean,
    ): Boolean =
        wifiOnlyEnabled && metered && !liveExplicitGrant

    /**
     * Flap guard (v4.39): a Wi-Fi roam/handover reports
     * metered (or no validated network) for a moment.
     * Parking on the first blip would churn every roam
     * into a stop/resume; the metered reading must
     * still hold after this confirm delay. Bounded and
     * short: at most this much metered traffic can flow
     * before the park lands.
     */
    const val PARK_CONFIRM_DELAY_MS: Long = 3_000L

    /**
     * Confirm decision at the end of the flap window:
     * park only if the job is still parkable NOW (the
     * network may have come back unmetered, Wi-Fi Only
     * may have been turned off, or a live grant may
     * have been tapped during the window).
     */
    fun parkConfirmed(
        wifiOnlyEnabled: Boolean,
        metered: Boolean,
        liveExplicitGrant: Boolean,
    ): Boolean = shouldParkActive(
        wifiOnlyEnabled, metered, liveExplicitGrant,
    )

    /** True for a link the shared-audio path (not YouTube) owns. */
    fun isSharedAudioUrl(url: String): Boolean =
        !hostMatches(url, "youtube.com", "youtu.be")

    /**
     * Source label for a shared-audio link restored from a
     * Wi-Fi-waiting/held record, where only the URL survived.
     * Keeps the library-id prefix (ig-… vs web-…) the same as
     * the original share.
     */
    fun sharedSourceLabel(url: String): String =
        if (hostMatches(url, "instagram.com")) {
            "Instagram"
        } else {
            "Web link"
        }
}
