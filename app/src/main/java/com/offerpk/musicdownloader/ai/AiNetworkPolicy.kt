package com.offerpk.musicdownloader.ai

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.offerpk.musicdownloader.data.SettingsStore

/**
 * Auto-network truth (v3.71): the Podcast AI card and the
 * GitHub AI index used to reach the network by themselves
 * whenever their screen opened, with no switch and no
 * Wi-Fi gate. Now each has its own auto-network switch
 * in Settings, and one shared Wi-Fi-only gate for
 * automatic traffic. A manual tap (force) is the user's
 * own choice and is never blocked by the auto switches;
 * automatic traffic that is gated serves the cached /
 * offline result instead of spending mobile data.
 */
enum class AiAutoNetworkKind { PODCAST, INDEX }

enum class AiAutoNetworkDecision {
    /** Automatic network use may proceed. */
    ALLOWED,

    /** The user switched this auto-network off. */
    OFF,

    /** Wi-Fi-only gate: waiting for unmetered Wi-Fi. */
    WAITING_WIFI,

    /** Manual tap: switches never block the user. */
    MANUAL,
}

object AiNetworkPolicy {

    fun decide(
        kind: AiAutoNetworkKind,
        podcastAutoEnabled: Boolean,
        indexAutoEnabled: Boolean,
        wifiOnly: Boolean,
        metered: Boolean,
        manual: Boolean = false,
    ): AiAutoNetworkDecision = when {
        manual -> AiAutoNetworkDecision.MANUAL
        kind == AiAutoNetworkKind.PODCAST &&
            !podcastAutoEnabled -> AiAutoNetworkDecision.OFF
        kind == AiAutoNetworkKind.INDEX &&
            !indexAutoEnabled -> AiAutoNetworkDecision.OFF
        wifiOnly && metered ->
            AiAutoNetworkDecision.WAITING_WIFI
        else -> AiAutoNetworkDecision.ALLOWED
    }

    /** Pure gate truth, unit-tested without Android. */
    fun meteredOrUnknown(
        validatedInternet: Boolean,
        metered: Boolean,
    ): Boolean = !validatedInternet || metered

    /**
     * Validated-unmetered truth (v4.39): the only network
     * automatic AI / Urdu-model traffic may spend on when
     * its Wi-Fi gate is on. Captive Wi-Fi is NOT_METERED
     * but unvalidated, so it never counts as Wi-Fi here.
     */
    fun validatedUnmetered(
        validatedInternet: Boolean,
        metered: Boolean,
    ): Boolean = validatedInternet && !metered

    fun mayUseNetwork(decision: AiAutoNetworkDecision): Boolean =
        decision == AiAutoNetworkDecision.ALLOWED ||
            decision == AiAutoNetworkDecision.MANUAL

    /** Decision from the live Settings switches. */
    fun decide(
        context: Context,
        kind: AiAutoNetworkKind,
        manual: Boolean = false,
    ): AiAutoNetworkDecision {
        val settings = SettingsStore(context)
        return decide(
            kind = kind,
            podcastAutoEnabled =
            settings.aiPodcastAutoNetworkEnabled,
            indexAutoEnabled =
            settings.aiIndexAutoNetworkEnabled,
            wifiOnly = settings.aiAutoNetworkWifiOnly,
            metered = isMetered(context),
            manual = manual,
        )
    }

    /**
     * Metered = the active network charges by volume (or
     * there is no usable network, which automatic traffic
     * must also not chase). Unknown reads as metered, so
     * the Wi-Fi gate fails closed, never open.
     */
    fun isMetered(context: Context): Boolean {
        val manager = context.getSystemService(
            ConnectivityManager::class.java,
        ) ?: return true
        val network = manager.activeNetwork ?: return true
        val caps = manager.getNetworkCapabilities(network)
            ?: return true
        // v4.21: captive Wi-Fi is NOT_METERED but has no
        // validated internet; auto traffic must wait, exactly
        // like downloads/updater (v4.20), not fail and poison
        // cache/backoff. Manual taps stay exempt in decide().
        return meteredOrUnknown(
            validatedInternet = caps.hasCapability(
                NetworkCapabilities.NET_CAPABILITY_INTERNET,
            ) && caps.hasCapability(
                NetworkCapabilities.NET_CAPABILITY_VALIDATED,
            ),
            metered = !caps.hasCapability(
                NetworkCapabilities.NET_CAPABILITY_NOT_METERED,
            ),
        )
    }

    /**
     * True only on a validated, unmetered connection
     * (v4.39): the single Wi-Fi truth for automatic AI
     * traffic and the Urdu model download. Every caller
     * that used to read NOT_METERED alone (captive Wi-Fi
     * passed) goes through here instead.
     */
    fun isValidatedUnmetered(context: Context): Boolean =
        !isMetered(context)
}

/**
 * Aggregate-only sanitising (v3.71): artist/channel/mood
 * names come from remote metadata and are the only taste
 * words that may reach Gemini, as aggregate counts/names.
 * Strip links, ids-looking tokens, control characters
 * and instruction-shaped punctuation, and cap length, so
 * a crafted channel name cannot smuggle a prompt, a URL
 * or a library list into the summary.
 */
object AiAggregatePolicy {

    private const val MAX_TOKEN_CHARS = 48

    fun cleanToken(raw: String): String = raw
        .replace(Regex("""https?://\S+"""), " ")
        .replace(Regex("""www\.\S+"""), " ")
        .replace(Regex("""[^\p{L}\p{N} '&.-]"""), " ")
        .replace(Regex("""\s+"""), " ")
        .trim()
        .take(MAX_TOKEN_CHARS)
        .trim()

    /** Clean a list of aggregate names, dropping empties. */
    fun cleanNames(names: List<String>, limit: Int): List<String> =
        names.map { cleanToken(it) }
            .filter { it.isNotBlank() }
            .distinctBy { it.lowercase() }
            .take(limit)

    /**
     * Generic genre vocabulary (v4.15): genre metadata is
     * free text, so a singer/channel name stored in the
     * genre field used to ride the summary to Gemini even
     * after artist names were removed (v4.14). Only these
     * generic words may leave the phone; anything else
     * contributes a count locally and no word at all.
     * Local ranking keeps the real genre untouched.
     */
    private val GENERIC_GENRES = listOf(
        "punjabi", "urdu", "hindi", "sufi", "qawwali",
        "naat", "hamd", "nasheed", "devotional", "islamic",
        "classical", "folk", "ghazal", "thumri", "bhangra",
        "pop", "rock", "jazz", "blues", "hip hop", "rap",
        "electronic", "dance", "romantic", "sad", "filmi",
        "soundtrack", "instrumental", "acoustic", "lofi",
        "lo-fi", "chill", "party", "wedding", "mehndi",
        "dhol", "tabla", "saraiki", "pashto", "sindhi",
        "balochi", "arabic", "turkish", "persian",
    )

    /**
     * Urdu-script generic genres (v4.27) mapped to the
     * same Latin canonical word, so Urdu metadata counts
     * without any name leaving the phone.
     */
    private val URDU_GENERIC_GENRES = listOf(
        "پنجابی" to "punjabi", "اردو" to "urdu",
        "ہندی" to "hindi", "صوفی" to "sufi",
        "قوالی" to "qawwali", "نعت" to "naat",
        "حمد" to "hamd", "نشید" to "nasheed",
        "اسلامی" to "islamic", "کلاسک" to "classical",
        "لوک" to "folk", "غزل" to "ghazal",
        "ٹھمری" to "thumri", "بھنگڑا" to "bhangra",
        "پاپ" to "pop", "رومانوی" to "romantic",
        "اداس" to "sad", "فلمی" to "filmi",
        "شادی" to "wedding", "مہندی" to "mehndi",
        "ڈھول" to "dhol", "طبلہ" to "tabla",
        "سرائیکی" to "saraiki", "پشتو" to "pashto",
        "سندھی" to "sindhi", "بلوچی" to "balochi",
        "عربی" to "arabic", "ترکی" to "turkish",
        "فارسی" to "persian",
    )

    /** Allowlisted generic genres found in [names]. */
    fun cleanGenres(names: List<String>, limit: Int): List<String> {
        val found = mutableListOf<String>()
        for (raw in names) {
            val folded = " " + cleanToken(raw).lowercase()
                .replace('-', ' ') + " "
            for (genre in GENERIC_GENRES) {
                val needle = " " + genre.replace('-', ' ') + " "
                if (needle in folded && genre !in found) {
                    found += genre
                }
            }
            for ((urdu, genre) in URDU_GENERIC_GENRES) {
                if (" $urdu " in folded && genre !in found) {
                    found += genre
                }
            }
            if (found.size >= limit) break
        }
        return found.take(limit.coerceAtLeast(0))
    }
}
