package com.offerpk.musicdownloader.playback

/**
 * v3.97: network streams (radio, podcast, preview) need
 * the Wi-Fi radio kept awake with the screen off;
 * library files do not, and holding a network wake lock
 * for them only drains battery. Pure policy so the
 * choice is unit-tested without a player.
 */
object WakeModePolicy {

    /** True only for http/https stream URIs. */
    fun isNetworkStream(uri: String?): Boolean {
        if (uri.isNullOrBlank()) return false
        val scheme = uri.substringBefore("://", "")
            .lowercase()
        return scheme == "http" || scheme == "https"
    }
}
