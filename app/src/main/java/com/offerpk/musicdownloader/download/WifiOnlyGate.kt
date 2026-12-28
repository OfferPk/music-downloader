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
