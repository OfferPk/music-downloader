package com.offerpk.musicdownloader.download

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Truthful network badge (v4.34): what connection the
 * phone is really on right now, shown on the Downloads
 * queue summary card so a Wi-Fi Only / budget wait is
 * never a mystery. Pure decision; the engine feeds it
 * NetworkCapabilities facts from an always-registered
 * default-network callback (see DownloadEngine).
 *
 * Offline is NEVER labelled mobile: no network at all
 * is [NetworkBadge.OFFLINE], and a network without
 * validated internet (captive portal, still checking)
 * is [NetworkBadge.LIMITED] — the old metered-or-unknown
 * shortcut read both as "mobile data" in places.
 */
enum class NetworkBadge {
    OFFLINE,
    LIMITED,
    WIFI_UNMETERED,
    WIFI_METERED,
    MOBILE_METERED,
    MOBILE_UNMETERED,
    ETHERNET,
    UNKNOWN,
}

object NetworkBadgePolicy {

    /** Plain facts about the active network. */
    data class Facts(
        val hasNetwork: Boolean,
        val validatedInternet: Boolean,
        val captivePortal: Boolean,
        val metered: Boolean,
        val wifi: Boolean,
        val cellular: Boolean,
        val ethernet: Boolean,
    )

    fun badge(facts: Facts): NetworkBadge = when {
        !facts.hasNetwork -> NetworkBadge.OFFLINE
        facts.captivePortal || !facts.validatedInternet ->
            NetworkBadge.LIMITED
        facts.ethernet -> NetworkBadge.ETHERNET
        facts.wifi -> if (facts.metered) {
            NetworkBadge.WIFI_METERED
        } else {
            NetworkBadge.WIFI_UNMETERED
        }
        facts.cellular -> if (facts.metered) {
            NetworkBadge.MOBILE_METERED
        } else {
            NetworkBadge.MOBILE_UNMETERED
        }
        // Validated internet on a transport we do not
        // name (VPN-only view, Bluetooth tether, …):
        // say unknown, never guess mobile.
        else -> NetworkBadge.UNKNOWN
    }
}

/**
 * Process-wide badge truth (v4.34). DownloadEngine
 * registers the always-on default-network callback at
 * construction and writes here; the queue screen reads
 * without needing an engine reference. UNKNOWN until
 * the first real reading lands — never a guessed
 * "mobile" or "offline".
 */
object NetworkBadgeStore {

    private val _badge =
        MutableStateFlow(NetworkBadge.UNKNOWN)
    val badge: StateFlow<NetworkBadge> = _badge.asStateFlow()

    fun update(badge: NetworkBadge) {
        _badge.value = badge
    }
}
