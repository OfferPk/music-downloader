package com.offerpk.musicdownloader.ui

import android.content.Context
import com.offerpk.musicdownloader.ai.AiNetworkPolicy
import com.offerpk.musicdownloader.data.SettingsStore

/**
 * AI privacy / auto-network switches (v3.71 UI slice, core 10).
 *
 * The daily-songs switches already live in [SettingsStore]
 * (aiDailySongsEnabled / aiDailyWifiOnly). The Podcast AI pick
 * and the GitHub AI index used to reach the network by
 * themselves whenever their screen opened, with no switch and
 * no Wi-Fi gate. These three keys close that gap from the UI:
 *
 *  - [KEY_PODCAST_AI_AUTO_NETWORK]: the Podcast AI card may
 *    fetch today's pick by itself when the Podcast tab opens.
 *  - [KEY_AI_INDEX_AUTO_NETWORK]: the AI Downloads section may
 *    refresh the GitHub AI index by itself when Library opens.
 *  - [KEY_AI_AUTO_NETWORK_WIFI_ONLY]: both of the above wait
 *    for an unmetered (Wi-Fi) connection.
 *
 * Defaults preserve the old behaviour for the two auto
 * switches (on) and match the daily-songs Wi-Fi guard for the
 * gate (on). A manual tap (Try again / refresh index) is the
 * user's own explicit request and is never blocked by these
 * switches — only automatic network use is.
 *
 * INTEGRATOR NOTE: these keys are stored in the same
 * SharedPreferences file as [SettingsStore] under the exact
 * names below. If a later slice adds SettingsStore properties
 * (and backup/restore) for them, it must read/write these
 * same key strings so a choice made here is never lost.
 * Background (non-UI) Podcast AI / index fetches, if any are
 * added, must honour the same keys.
 */
object AiPrivacySettings {

    const val KEY_PODCAST_AI_AUTO_NETWORK =
        "ai_podcast_auto_network_enabled"
    const val KEY_AI_INDEX_AUTO_NETWORK =
        "ai_index_auto_network_enabled"
    const val KEY_AI_AUTO_NETWORK_WIFI_ONLY =
        "ai_auto_network_wifi_only"

    const val DEFAULT_PODCAST_AI_AUTO_NETWORK = true
    const val DEFAULT_AI_INDEX_AUTO_NETWORK = true
    const val DEFAULT_AI_AUTO_NETWORK_WIFI_ONLY = true

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(
            SettingsStore.PREFS_NAME, Context.MODE_PRIVATE,
        )

    fun podcastAiAutoNetwork(context: Context): Boolean =
        prefs(context).getBoolean(
            KEY_PODCAST_AI_AUTO_NETWORK,
            DEFAULT_PODCAST_AI_AUTO_NETWORK,
        )

    fun setPodcastAiAutoNetwork(context: Context, value: Boolean) {
        prefs(context).edit()
            .putBoolean(KEY_PODCAST_AI_AUTO_NETWORK, value)
            .apply()
    }

    fun aiIndexAutoNetwork(context: Context): Boolean =
        prefs(context).getBoolean(
            KEY_AI_INDEX_AUTO_NETWORK,
            DEFAULT_AI_INDEX_AUTO_NETWORK,
        )

    fun setAiIndexAutoNetwork(context: Context, value: Boolean) {
        prefs(context).edit()
            .putBoolean(KEY_AI_INDEX_AUTO_NETWORK, value)
            .apply()
    }

    fun autoNetworkWifiOnly(context: Context): Boolean =
        prefs(context).getBoolean(
            KEY_AI_AUTO_NETWORK_WIFI_ONLY,
            DEFAULT_AI_AUTO_NETWORK_WIFI_ONLY,
        )

    fun setAutoNetworkWifiOnly(context: Context, value: Boolean) {
        prefs(context).edit()
            .putBoolean(KEY_AI_AUTO_NETWORK_WIFI_ONLY, value)
            .apply()
    }

    /**
     * True only on validated unmetered Wi-Fi (v4.39).
     * This used to read NOT_METERED alone, so captive
     * Wi-Fi (hotel/cafe sign-in page, no real internet)
     * counted as Wi-Fi and automatic Podcast AI / index
     * traffic fired into a dead network. The shared
     * [AiNetworkPolicy] truth now decides; manual taps
     * never come through here and stay exempt.
     */
    fun isUnmetered(context: Context): Boolean =
        AiNetworkPolicy.isValidatedUnmetered(context)

    /** May the Podcast AI card fetch by itself right now? */
    fun mayAutoFetchPodcastAi(context: Context): Boolean =
        AiAutoNetworkPolicy.mayAutoNetwork(
            enabled = podcastAiAutoNetwork(context),
            wifiOnly = autoNetworkWifiOnly(context),
            unmetered = isUnmetered(context),
        )

    /** May the AI index refresh by itself right now? */
    fun mayAutoFetchAiIndex(context: Context): Boolean =
        AiAutoNetworkPolicy.mayAutoNetwork(
            enabled = aiIndexAutoNetwork(context),
            wifiOnly = autoNetworkWifiOnly(context),
            unmetered = isUnmetered(context),
        )
}

/** Pure auto-network decision, unit-tested without Android. */
object AiAutoNetworkPolicy {

    /**
     * Automatic network use is allowed only when the feature's
     * own switch is on and, if the Wi-Fi gate is on, the
     * connection is validated unmetered (v4.39: captive
     * Wi-Fi does not count). Manual taps never come here.
     */
    fun mayAutoNetwork(
        enabled: Boolean,
        wifiOnly: Boolean,
        unmetered: Boolean,
    ): Boolean = enabled && (!wifiOnly || unmetered)
}

/**
 * AI Downloads collapsed / show-more paging (v3.71 core 9).
 * Pure counts only: the section starts collapsed to a summary
 * so the Library songs stay first; expanding shows one page,
 * and Show more reveals every remaining entry — nothing is
 * capped away (the old newest-20 / index-10 caps are gone).
 */
object AiDownloadsListPolicy {

    /** Rows shown when the section is first expanded. */
    const val PAGE_SIZE = 5

    /** Rows to render for [total] entries in this state. */
    fun visibleCount(
        total: Int,
        expanded: Boolean,
        showAll: Boolean,
    ): Int = when {
        total <= 0 || !expanded -> 0
        showAll -> total
        else -> minOf(PAGE_SIZE, total)
    }

    /** True when Show more would reveal further rows. */
    fun hasMore(total: Int, expanded: Boolean, showAll: Boolean): Boolean =
        expanded && !showAll && total > PAGE_SIZE

    /** Rows still hidden behind Show more. */
    fun hiddenCount(
        total: Int,
        expanded: Boolean,
        showAll: Boolean,
    ): Int = (total - visibleCount(total, expanded, showAll))
        .coerceAtLeast(0)
}
