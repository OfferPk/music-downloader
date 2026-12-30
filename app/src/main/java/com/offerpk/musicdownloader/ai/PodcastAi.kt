package com.offerpk.musicdownloader.ai

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.ContentCategoryClassifier
import com.offerpk.musicdownloader.download.PodcastCategory
import com.offerpk.musicdownloader.download.PodcastCategoryClassifier
import com.offerpk.musicdownloader.download.PodcastInterestLedgerPolicy
import com.offerpk.musicdownloader.search.SearchResult
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.ln
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * AI podcast recommendation (v3.63).
 *
 * The learning is local first: episode title/show/duration,
 * how much was actually listened to, subscriptions and the
 * user's own Skip/Listen taps build a small profile on the
 * phone. Gemini (only when the user adds their own key) sees
 * a short summary of that profile — topics, channels,
 * preferred length, completion — never URLs, video ids,
 * account data or anything from the Songs/Naat/Qawwali
 * library, and only writes a search query + one-line reason.
 * The actual podcast always comes from real YouTube search
 * results ranked locally, so a link can never be invented.
 * With no key, no network or a Gemini failure the same local
 * profile makes the query itself; nothing else in the app
 * changes.
 */

data class PodcastHistoryItem(
    val id: String,
    val title: String,
    val channel: String,
    val durationMs: Long,
    val positionMs: Long,
    val played: Boolean,

    /**
     * Really-played ms from the phone-only interest
     * ledger (v4.48 Core 3), when a ledger exists.
     * Non-null is the profile's listening truth: a
     * seek to the end or a mark-played tap accrues
     * nothing there, so it weighs nothing here.
     * Null = no ledger yet (legacy position weight).
     */
    val accruedMs: Long? = null,

    /** Podcast-internal category, when known. */
    val category: PodcastCategory? = null,
)

enum class PodcastFeedbackAction { SKIP, LISTEN }

data class PodcastFeedback(
    val id: String,
    val title: String,
    val channel: String,
    val action: PodcastFeedbackAction,
    val atMs: Long,
    /**
     * v4.29: fingerprint computed from the FULL title and
     * channel before the store truncates them for display
     * memory. Phone-only; blank on legacy rows, where it
     * is derived from the stored title/channel instead.
     */
    val fingerprint: String = "",
)

data class PodcastProfile(
    /** Topic -> weight, strongest first. */
    val topics: List<Pair<String, Double>>,
    val channels: List<Pair<String, Double>>,
    /** Median length of podcasts actually listened to, minutes. */
    val preferredMinutes: Int,
    val listenedCount: Int,
    val completedCount: Int,
    val skippedCount: Int,
    /** Skipped channels/topics, negative weight (v4.12). */
    val dislikedChannels: List<Pair<String, Double>> = emptyList(),
    val dislikedTopics: List<Pair<String, Double>> = emptyList(),
    /** Skipped (title, channel) fingerprints (v4.12). */
    val skippedEpisodes: List<Pair<String, String>> = emptyList(),
    /** v4.29: full-title skipped fingerprint keys. */
    val skippedFingerprints: List<String> = emptyList(),

    /**
     * Category interest weights (v4.48 Core 3),
     * decayed minutes from really-played listening.
     * LOCAL ONLY: they steer the on-phone query
     * variants and candidate ranking, and are never
     * put in [summaryForGemini] or any prompt — the
     * weights themselves never leave the phone.
     */
    val categoryInterest: Map<PodcastCategory, Double> =
        emptyMap(),
) {
    val hasHistory: Boolean get() = listenedCount > 0 || topics.isNotEmpty()
    val topTopic: String? get() = topics.firstOrNull()?.first
    val topChannel: String? get() = channels.firstOrNull()?.first

    /**
     * The only thing ever sent to Gemini: an aggregate summary.
     * No titles of individual episodes, no URLs or ids,
     * and never the category interest weights (v4.48
     * Core 3) — those rank locally only.
     */
    fun summaryForGemini(): String = buildString {
        append("Topics by interest: ")
        append(
            topics.take(5).joinToString(", ") {
                "${AiAggregatePolicy.cleanToken(it.first)} " +
                    "(${"%.1f".format(it.second)})"
            }.ifBlank { "unknown yet" },
        )
        // v4.14: channel/show names are taste and stay on
        // the phone; Gemini sees only how many there are.
        append(". Favourite channels: ${channels.size}.")
        append(". Preferred length about $preferredMinutes minutes. ")
        append(
            "Listened to $listenedCount podcasts, finished " +
                "$completedCount, skipped $skippedCount recommendations.",
        )
    }
}

data class PodcastRecommendation(
    val videoId: String,
    val title: String,
    val channel: String,
    val durationSec: Long,
    val thumbnailUrl: String?,
    /** One-line reason, from Gemini or built locally. */
    val reason: String,
    /** True when Gemini wrote the query/reason. */
    val fromGemini: Boolean,
    /** Local calendar day this was picked for, yyyy-MM-dd. */
    val day: String,

    /**
     * True only when this pick came from the offline
     * fallback over a really downloaded episode
     * (v4.49 Core 4): Listen then plays the downloaded
     * file through the episode path, never a stream
     * dressed as offline. Legacy rows decode false.
     */
    val offlineDownloaded: Boolean = false,
) {
    val watchUrl: String
        get() = "https://www.youtube.com/watch?v=$videoId"

    fun toJson(): JSONObject = JSONObject()
        .put("videoId", videoId)
        .put("title", title)
        .put("channel", channel)
        .put("durationSec", durationSec)
        .put("thumbnailUrl", thumbnailUrl ?: JSONObject.NULL)
        .put("reason", reason)
        .put("fromGemini", fromGemini)
        .put("day", day)
        .put("offlineDownloaded", offlineDownloaded)

    companion object {
        fun fromJson(obj: JSONObject): PodcastRecommendation? {
            val id = obj.optString("videoId").trim()
            val title = obj.optString("title").trim()
            if (id.isBlank() || title.isBlank()) return null
            return PodcastRecommendation(
                videoId = id,
                title = title,
                channel = obj.optString("channel").trim(),
                durationSec = obj.optLong("durationSec").coerceAtLeast(0L),
                thumbnailUrl = obj.optString("thumbnailUrl")
                    .takeIf { it.isNotBlank() && it != "null" },
                reason = obj.optString("reason").trim(),
                fromGemini = obj.optBoolean("fromGemini"),
                day = obj.optString("day").trim(),
                offlineDownloaded =
                obj.optBoolean("offlineDownloaded"),
            )
        }
    }
}

data class GeminiPodcastPlan(
    val query: String,
    val reason: String,
)

object PodcastAiPolicy {

    /** Skip replacements allowed per day before resting. */
    const val MAX_SKIPS_PER_DAY = 3

    private val LIVE_MARKERS = listOf(
        "24/7", "24x7", "live stream", "livestream",
        "nonstop", "non-stop", "jukebox", "radio live",
    )

    // v4.24: every text match below folds Arabic/Urdu
    // script variants (and Latin diacritics) on BOTH the
    // haystack and the keyword, so an Arabic-spelling
    // upload (انٹرويو, پوڈكاسٹ, كاروبار) matches the same
    // Urdu keyword a correctly-spelled one does.
    private fun folded(text: String): String =
        AiGeminiIdeasPolicy.foldScript(text).lowercase()

    private fun foldedHaystack(
        title: String,
        channel: String,
    ): String = " ${folded(title)} ${folded(channel)} "

    private val FOLDED_LIVE_MARKERS =
        LIVE_MARKERS.map { folded(it) }

    /**
     * Hard podcast gate (v3.71): a pick must be at least
     * this long, carry podcast evidence, and never be a
     * song/naat/qawwali or a short clip — however strong
     * its topic match. Unknown duration cannot verify
     * length, so it never picks either.
     */
    const val MIN_PODCAST_SEC = 10L * 60L

    /** Upper bound (v3.75): compilations past this never pick. */
    const val MAX_PODCAST_SEC = 6L * 60L * 60L

    /** Downloaded-episode fallback floor (already a podcast). */
    const val MIN_OFFLINE_SEC = 5L * 60L

    private val PODCAST_EVIDENCE = listOf(
        "podcast", "episode", "interview", "talk show",
        "conversation", "guftagu", "baat cheet", "bayan",
        "lecture", "discussion", "debate", "storytelling",
        "documentary", "dars", "khutba",
        "پوڈکاسٹ", "گفتگو", "انٹرویو",
        "قسط", "مکالمہ", "بیان", "درس", "خطبہ",
    )

    private val FOLDED_PODCAST_EVIDENCE =
        PODCAST_EVIDENCE.map { folded(it) }.distinct()

    private val TOPIC_KEYWORDS: Map<String, List<String>> = mapOf(
        "business" to listOf(
            "business", "entrepreneur", "startup", "marketing",
            "karobar", "tijarat", "sales", "brand", "ceo",
            "founder", "company", "کاروبار", "تجارت",
        ),
        "money" to listOf(
            "money", "finance", "invest", "stock", "crypto",
            "paisa", "investment", "economy", "trading", "پیسہ", "معیشت",
        ),
        "technology" to listOf(
            "technology", "tech", "ai", "artificial intelligence",
            "software", "computer", "internet", "mobile", "ٹیکنالوجی",
        ),
        "history" to listOf(
            "history", "tareekh", "historical", "empire",
            "war", "ancient", "mughal", "تاریخ",
        ),
        "health" to listOf(
            "health", "fitness", "doctor", "sehat", "diet",
            "exercise", "mental health", "psychology", "صحت",
        ),
        "sports" to listOf(
            "cricket", "football", "sports", "khel", "match",
            "player", "olympic", "کرکٹ", "کھیل",
        ),
        "science" to listOf(
            "science", "space", "physics", "universe",
            "discovery", "research", "سائنس",
        ),
        "education" to listOf(
            "education", "learn", "study", "taleem", "school",
            "university", "exam", "language", "تعلیم",
        ),
        "motivation" to listOf(
            "motivation", "success", "habits", "self improvement",
            "kamyabi", "mindset", "discipline", "کامیابی",
        ),
        "news" to listOf(
            "news", "khabar", "politics", "siyasat", "current affairs", "خبریں", "سیاست",
        ),
        "comedy" to listOf(
            "comedy", "funny", "mazah", "standup", "humour", "humor", "مزاح",
        ),
        "islamic talk" to listOf(
            "islamic", "bayan", "lecture", "seerat", "quran",
            "deen", "mufti", "scholar", "dars", "khutba",
            "aalim", "بیان", "درس", "خطبہ", "سیرت",
            "قرآن", "دین", "مفتی", "عالم",
        ),
        "true crime" to listOf(
            "crime", "murder", "mystery", "case", "investigation",
            "jurm", "qatal", "جرم", "قتل",
        ),
        "interview" to listOf(
            "interview", "conversation", "talk show", "guest",
            "guftagu", "baat cheet", "انٹرویو", "گفتگو",
        ),
    )

    private val FOLDED_TOPIC_KEYWORDS: Map<String, List<String>> =
        TOPIC_KEYWORDS.mapValues { (_, words) ->
            words.map { folded(it) }.distinct()
        }

    /**
     * Canonical channel identity (v4.24): "Business Talk",
     * "Business Talk Podcast", "Business Talk Show",
     * "Business Talk - Topic", "Business Talk Official"
     * and "Business Talk VEVO" are ONE channel, so its
     * like/dislike weight never splits across spellings.
     * [AiGeminiIdeasPolicy.canonicalSourceKey] already
     * folds Arabic/Urdu script through normalizeKey and
     * drops trailing topic/vevo/official; this drops the
     * podcast dressing too, in any trailing order. A
     * one-token name is never stripped to nothing: a
     * channel literally called "Podcast" stays "podcast".
     */
    fun canonicalChannelKey(raw: String): String {
        var tokens = AiGeminiIdeasPolicy
            .canonicalSourceKey(raw)
            .split(' ').filter { it.isNotBlank() }
        while (tokens.size > 1 && tokens.last() in setOf(
                "podcast", "show", "official", "topic", "vevo",
            )
        ) {
            tokens = tokens.dropLast(1)
        }
        return tokens.joinToString(" ")
    }

    fun topicsIn(text: String): List<String> {
        val lower = " ${folded(text)} "
        return FOLDED_TOPIC_KEYWORDS.filterValues { words ->
            words.any { word ->
                if (word.contains(' ')) {
                    word in lower
                } else {
                    // v4.20: Urdu words need a non-letter
                    // boundary, a-z lookaround never matched.
                    Regex(
                        """(?<![\p{L}\p{M}])""" +
                            Regex.escape(word) +
                            """(?![\p{L}\p{M}])""",
                    )
                        .containsMatchIn(lower)
                }
            }
        }.keys.toList()
    }

    /** How much one history item says "this is my style". */
    fun listenWeight(item: PodcastHistoryItem): Double {
        val accrued = item.accruedMs
        if (accrued != null) {
            // v4.48 Core 3: accrued really-played time
            // is the truth. Position and the played
            // flag say nothing here — seeking to the
            // end or tapping mark-played accrues zero,
            // so it weighs zero, never a full like.
            if (accrued <= 0L) return 0.0
            if (item.durationMs > 0) {
                val ratio = accrued.toDouble() /
                    item.durationMs
                return when {
                    ratio >= 0.8 -> 5.0
                    ratio >= 0.5 -> 3.0
                    ratio >= 0.2 -> 1.5
                    accrued >= 60_000L -> 0.5
                    // Heard a little and left: a mild
                    // dislike (an interruption is also
                    // possible; the ledger's quick-skip
                    // penalty already spoke at category
                    // level, so this never doubles it
                    // at full strength).
                    else -> -1.0
                }
            }
            val minutes = accrued / 60_000.0
            return when {
                minutes >= 30.0 -> 5.0
                minutes >= 15.0 -> 3.0
                minutes >= 5.0 -> 1.5
                minutes >= 1.0 -> 0.5
                else -> -1.0
            }
        }
        val ratio = if (item.durationMs > 0) {
            item.positionMs.toDouble() / item.durationMs
        } else {
            0.0
        }
        // Play % signals (v3.68): stopped before 20% is a
        // clear dislike, 80%+ a clear like. Legacy path
        // only, until an interest ledger exists.
        return when {
            item.played || ratio >= 0.8 -> 5.0
            ratio >= 0.5 -> 3.0
            ratio >= 0.2 -> 1.5
            item.positionMs > 0 -> -2.0
            else -> 0.0
        }
    }

    /**
     * Finished, truthfully (v4.48 Core 3): with a
     * ledger, only really-played time near the full
     * duration counts — mark-played alone never
     * completes an episode in the profile.
     */
    fun isCompleted(item: PodcastHistoryItem): Boolean {
        val accrued = item.accruedMs
        if (accrued != null) {
            return item.durationMs > 0 &&
                accrued >= item.durationMs * 0.85
        }
        return item.played ||
            (item.durationMs > 0 &&
                item.positionMs >= item.durationMs * 0.85)
    }

    fun buildProfile(
        history: List<PodcastHistoryItem>,
        subscriptionTitles: List<String>,
        feedback: List<PodcastFeedback>,
        categoryInterestWeights:
        Map<PodcastCategory, Double> = emptyMap(),
    ): PodcastProfile {
        val topics = mutableMapOf<String, Double>()
        // v4.24: channels aggregate on the canonical key
        // ("X Podcast" + "X - Topic" + "X" = one channel);
        // the profile still carries a display label — the
        // cleanest/shortest original spelling seen — because
        // the local search query is built from it on-phone.
        val channelWeights = linkedMapOf<String, Double>()
        val channelLabels = mutableMapOf<String, String>()
        fun add(map: MutableMap<String, Double>, key: String, weight: Double) {
            if (key.isBlank() || weight == 0.0) return
            map[key] = (map[key] ?: 0.0) + weight
        }
        fun addChannel(raw: String, weight: Double) {
            if (weight == 0.0) return
            val key = canonicalChannelKey(raw)
            // A name that is only dressing/noise ("Official
            // Video") has no channel identity to aggregate
            // or to search for; it never enters the profile.
            if (key.isBlank()) return
            val label = raw.trim().replace(Regex("\\s+"), " ")
            if (label.isBlank()) return
            channelWeights[key] =
                (channelWeights[key] ?: 0.0) + weight
            val current = channelLabels[key]
            if (current == null || label.length < current.length) {
                channelLabels[key] = label
            }
        }
        var listened = 0
        var completed = 0
        val listenedMinutes = mutableListOf<Int>()
        history.forEach { item ->
            val weight = listenWeight(item)
            if (weight > 0) {
                listened++
                if (item.durationMs > 0) {
                    listenedMinutes +=
                        (item.durationMs / 60_000L).toInt().coerceAtLeast(1)
                }
            }
            if (isCompleted(item)) {
                completed++
            }
            topicsIn("${item.title} ${item.channel}").forEach {
                add(topics, it, weight)
            }
            addChannel(item.channel, weight)
        }
        // Following a show is a real signal, weaker than listening.
        subscriptionTitles.forEach { title ->
            topicsIn(title).forEach { add(topics, it, 1.5) }
            addChannel(title, 1.5)
        }
        // v4.24: only the latest verdict per episode counts
        // — a SKIP later overturned by a LISTEN (same id or
        // same episode fingerprint under a re-upload id)
        // must not keep dragging topic/channel weight, the
        // skipped count, or the skipped-episode block.
        val latest = latestFeedback(feedback)
        var skipped = 0
        latest.forEach { event ->
            val weight = when (event.action) {
                PodcastFeedbackAction.SKIP -> {
                    skipped++
                    -4.0
                }
                PodcastFeedbackAction.LISTEN -> 2.0
            }
            topicsIn("${event.title} ${event.channel}").forEach {
                add(topics, it, weight)
            }
            addChannel(event.channel, weight)
        }
        val preferred = if (listenedMinutes.isEmpty()) {
            45
        } else {
            listenedMinutes.sorted()[listenedMinutes.size / 2]
                .coerceIn(10, 240)
        }
        return PodcastProfile(
            topics = topics.entries
                .filter { it.value > 0 }
                .sortedByDescending { it.value }
                .map { it.key to it.value },
            channels = channelWeights.entries
                .filter { it.value > 0 }
                .sortedByDescending { it.value }
                .map {
                    (channelLabels[it.key] ?: it.key) to it.value
                },
            preferredMinutes = preferred,
            listenedCount = listened,
            completedCount = completed,
            skippedCount = skipped,
            dislikedChannels = channelWeights.entries
                .filter { it.value < 0 }
                .sortedBy { it.value }
                .map {
                    (channelLabels[it.key] ?: it.key) to it.value
                },
            dislikedTopics = topics.entries
                .filter { it.value < 0 }
                .sortedBy { it.value }
                .map { it.key to it.value },
            skippedEpisodes = latest
                .filter {
                    it.action == PodcastFeedbackAction.SKIP
                }
                .map { it.title to it.channel },
            skippedFingerprints = latest
                .filter {
                    it.action == PodcastFeedbackAction.SKIP
                }
                .map { feedbackFingerprint(it) }
                .filter { it != "|" }
                .distinct(),
            // Local-only interest (v4.48 Core 3):
            // sanitised copy, never sent to Gemini.
            // Skip-only negative weights survive the
            // copy (v4.53 Enh 2) so local ranking can
            // sink that field below unknown; query
            // steering still reads positives only.
            categoryInterest = categoryInterestWeights
                .filterValues { it != 0.0 && it.isFinite() },
        )
    }

    // ---- Category interest, local only (v4.48 Core 3) ----
    // The daily pick evolves with what Chief really
    // listens to: interest weights steer the on-phone
    // query wording and candidate ranking. The
    // weights, their order and their size never enter
    // a Gemini prompt (summaryForGemini has no field
    // for them) and never leave the phone.

    /** Interest share a category needs to steer a query. */
    const val INTEREST_QUERY_MIN_SHARE = 0.35

    /** Ranking bonus at a 100% interest share. */
    const val INTEREST_RANK_BONUS = 8.0

    /** Local search words per podcast-internal field. */
    private val CATEGORY_QUERY_WORDS =
        mapOf(
            PodcastCategory.ISP to
                "internet fiber router",
            PodcastCategory.BUSINESS to "business",
            PodcastCategory.NEWS to
                "news current affairs",
            PodcastCategory.MUSIC to "music",
            PodcastCategory.PODCAST to "podcast",
            // OTHERS says nothing searchable.
        )

    /**
     * The field Chief's real listening favours, when
     * it holds at least [INTEREST_QUERY_MIN_SHARE] of
     * all interest. Null when listening is spread out
     * or absent — the pick then evolves by topic and
     * channel exactly as before.
     */
    fun topInterestCategory(
        weights: Map<PodcastCategory, Double>,
    ): PodcastCategory? {
        val clean = weights.filterValues {
            it > 0.0 && it.isFinite()
        }
        val total = clean.values.sum()
        if (total <= 0.0) return null
        val top = clean.maxByOrNull { it.value }
            ?: return null
        return top.key.takeIf {
            top.value / total >= INTEREST_QUERY_MIN_SHARE &&
                it in CATEGORY_QUERY_WORDS
        }
    }

    /** Ranking sink bound for a skip-only field. */
    const val INTEREST_RANK_SINK = 2.0

    /**
     * Local ranking bonus for one candidate in
     * [category]: its interest share scaled to
     * [INTEREST_RANK_BONUS]. No interest recorded =
     * no bonus and no penalty — unknown fields are
     * never punished for being new. A skip-only
     * negative weight (v4.53 Enh 2) sinks below
     * unknown, bounded by [INTEREST_RANK_SINK] at
     * the ledger's negative minute bound, even when
     * no field has positive interest; topic/channel
     * evidence can still outrank the sink.
     */
    fun interestBonus(
        category: PodcastCategory,
        weights: Map<PodcastCategory, Double>,
    ): Double {
        val raw = weights[category] ?: 0.0
        if (raw < 0.0 && raw.isFinite()) {
            return -INTEREST_RANK_SINK * minOf(
                1.0,
                -raw / PodcastInterestLedgerPolicy
                    .MAX_NEGATIVE_CATEGORY_MINUTES,
            )
        }
        val total = weights.values
            .filter { it > 0.0 && it.isFinite() }.sum()
        if (total <= 0.0) return 0.0
        val share = raw
            .takeIf { it > 0.0 && it.isFinite() }
            ?.div(total) ?: 0.0
        return share * INTEREST_RANK_BONUS
    }

    /**
     * Interest-steered local query (v4.48 Core 3):
     * the favoured field's words lead, podcast
     * evidence stays in the wording, and the topic
     * still rides along. Null when no field favours
     * strongly enough to steer.
     */
    fun interestQuery(profile: PodcastProfile): String? {
        val category = topInterestCategory(
            profile.categoryInterest,
        ) ?: return null
        val words = CATEGORY_QUERY_WORDS[category]
            ?: return null
        val topic = profile.topTopic
        return if (topic != null &&
            topic !in words
        ) {
            "$words $topic podcast"
        } else {
            "$words podcast Urdu English"
        }
    }

    /** Local query when Gemini is absent/offline/fails. */
    fun localQuery(profile: PodcastProfile): String {
        val topic = profile.topTopic
        val channel = profile.topChannel
        // v4.48 Core 3: a strongly favoured field
        // (real listening) steers the local query;
        // topic+channel wording stays the fallback
        // and a variant, so nothing that worked is
        // lost when interest is spread out.
        interestQuery(profile)?.let { return it }
        return when {
            topic != null && channel != null ->
                "$topic podcast $channel"
            topic != null -> "$topic podcast Urdu English"
            channel != null -> "$channel podcast"
            else -> "popular podcast Urdu English"
        }
    }

    /**
     * Bounded variant queries (v4.27): the planned query
     * first, then at most two local fallbacks built only
     * from the on-phone profile. A search that returns
     * no usable candidate tries the next wording instead
     * of giving up; seen/skipped/gate rules are unchanged
     * because every variant goes through rankCandidates.
     */
    fun variantQueries(
        primary: String,
        profile: PodcastProfile,
    ): List<String> {
        val topic = profile.topTopic
        val channel = profile.topChannel
        val candidates = listOfNotNull(
            primary.trim().takeIf { it.isNotBlank() },
            localQuery(profile),
            // Interest wording as its own variant too
            // (v4.48 Core 3), in case a Gemini query
            // led and returned nothing usable.
            interestQuery(profile),
            topic?.let { "$it podcast Urdu English" },
            channel?.let { "$it podcast" },
            "popular podcast Urdu English",
        )
        val seen = mutableSetOf<String>()
        return candidates.filter {
            seen.add(it.lowercase())
        }.take(3)
    }

    fun localReason(
        profile: PodcastProfile,
        urdu: Boolean = false,
    ): String {
        val topic = profile.topTopic
        return if (urdu) {
            if (topic != null) {
                "آپ $topic پوڈکاسٹ سنتے ہیں، اس لیے یہ انتخاب آپ کے لیے ہے۔"
            } else {
                "شروع کرنے کے لیے ایک مقبول پوڈکاسٹ۔"
            }
        } else if (topic != null) {
            "Because you listen to $topic podcasts"
        } else {
            "A popular podcast to start with"
        }
    }

    /**
     * Podcast evidence in title/channel (v3.71): the word
     * podcast/episode/interview/... — a bare topic match
     * is not evidence that a video is a podcast.
     */
    fun hasPodcastEvidence(title: String, channel: String): Boolean {
        val haystack = foldedHaystack(title, channel)
        return FOLDED_PODCAST_EVIDENCE.any { word ->
            // v4.26: word boundaries in every script —
            // درس inside مدرسہ is not podcast evidence,
            // and بیان/خطبہ count only as whole words.
            // Latin plurals still count (v4.18).
            val plural = if (word.all { it.code < 128 }) {
                "s?"
            } else {
                ""
            }
            Regex(
                "(?<![\\p{L}\\p{M}\\p{N}])" +
                    Regex.escape(word) + plural +
                    "(?![\\p{L}\\p{M}\\p{N}])",
            ).containsMatchIn(haystack)
        }
    }

    /**
     * The hard gate every podcast pick passes (v3.71),
     * Gemini-planned and local alike: podcast evidence,
     * at least [MIN_PODCAST_SEC] with a known duration,
     * and never an explicit song/naat/qawwali. A music
     * TOPIC podcast ("music podcast episode") still
     * passes: the podcast evidence outranks the word
     * song, but naat/qawwali never mix in, podcast or not.
     */
    fun passesPodcastGate(
        title: String,
        channel: String,
        durationSec: Long,
    ): Boolean {
        if (durationSec < MIN_PODCAST_SEC) return false
        if (durationSec > MAX_PODCAST_SEC) return false
        // Live/nonstop streams are not episodes (v3.75).
        val haystack = foldedHaystack(title, channel)
        if (FOLDED_LIVE_MARKERS.any { it in haystack }) return false
        if (!hasPodcastEvidence(title, channel)) return false
        val detected = ContentCategoryClassifier
            .classifyForAi(title, channel)
        return detected != ContentCategory.NAAT &&
            detected != ContentCategory.QAWWALI &&
            !(detected == ContentCategory.SONGS &&
                !hasStrongPodcastWord(title, channel))
    }

    private val FOLDED_STRONG_WORDS =
        listOf("podcast", "episode", "پوڈکاسٹ")
            .map { folded(it) }

    private fun hasStrongPodcastWord(
        title: String,
        channel: String,
    ): Boolean {
        val haystack = foldedHaystack(title, channel)
        return FOLDED_STRONG_WORDS.any { word ->
            word in haystack
        }
    }

    /**
     * Rank real search results. Already-heard, skipped,
     * seen and already-recommended ids never come back;
     * the hard gate drops song/naat/short/unknown-length
     * candidates outright (v3.71 — they used to only sink
     * in score and could still be picked); duplicate
     * fingerprints (same episode re-uploaded) keep only
     * the best-ranked copy.
     */
    // v4.23: skipped-episode identity ignores trailing
    // podcast/show/official/topic dressing on title and
    // channel ("Business Talk" == "Business Talk Podcast"
    // / "X Podcast"), but episode numbers stay — Episode 6
    // is never blocked by a skipped Episode 5.
    fun podcastFingerprintKey(
        title: String,
        channel: String,
    ): String {
        fun strip(raw: String): String {
            var tokens = AiGeminiIdeasPolicy.normalizeKey(raw)
                .split(' ').filter { it.isNotBlank() }
            while (tokens.size > 1 && tokens.last() in setOf(
                    "podcast", "show", "official", "topic",
                )
            ) {
                tokens = tokens.dropLast(1)
            }
            return tokens.joinToString(" ")
        }
        return strip(title) + "|" + strip(channel)
    }

    fun isSkippedEpisode(
        title: String,
        channel: String,
        skipped: List<Pair<String, String>>,
        skippedFingerprints: List<String> = emptyList(),
    ): Boolean {
        val key = podcastFingerprintKey(title, channel)
        if (key == "|") return false
        // v4.29: the stored full-title fingerprint wins;
        // the pair form stays for legacy/hand-built rows.
        return key in skippedFingerprints || skipped.any {
            podcastFingerprintKey(it.first, it.second) == key
        }
    }

    /** Stored fingerprint, or derived for legacy rows. */
    fun feedbackFingerprint(
        event: PodcastFeedback,
    ): String = event.fingerprint.takeIf {
        it.isNotBlank() && it != "|"
    } ?: podcastFingerprintKey(event.title, event.channel)

    /** Feedback row with its full-title fingerprint set. */
    fun withFingerprint(
        event: PodcastFeedback,
    ): PodcastFeedback = if (event.fingerprint.isNotBlank()) {
        event
    } else {
        event.copy(
            fingerprint = podcastFingerprintKey(
                event.title, event.channel,
            ),
        )
    }

    /**
     * Profile channel weights by canonical key (v4.24):
     * a profile built before canonical aggregation (or
     * built by hand) may still carry raw spellings like
     * "X Podcast" and "X - Topic" as separate rows —
     * ranking sums them under one identity instead of
     * matching only an exact spelling.
     */
    private fun channelWeightsByCanonical(
        entries: List<Pair<String, Double>>,
    ): Map<String, Double> {
        val byKey = mutableMapOf<String, Double>()
        entries.forEach { (name, weight) ->
            val key = canonicalChannelKey(name)
            if (key.isNotBlank()) {
                byKey[key] = (byKey[key] ?: 0.0) + weight
            }
        }
        return byKey
    }

    fun rankCandidates(
        candidates: List<SearchResult>,
        profile: PodcastProfile,
        excludedIds: Set<String>,
    ): List<SearchResult> {
        val topicWeights = profile.topics.toMap()
        val channelWeights =
            channelWeightsByCanonical(profile.channels)
        val dislikedWeights =
            channelWeightsByCanonical(profile.dislikedChannels)
        fun score(result: SearchResult): Double {
            var value = 0.0
            topicsIn("${result.title} ${result.artist}").forEach {
                value += (topicWeights[it] ?: 0.0) * 2.0
            }
            val channelKey = canonicalChannelKey(result.artist)
            if (channelKey.isNotBlank()) {
                channelWeights[channelKey]
                    ?.let { value += it * 2.0 }
                // v4.12: skipped channel/topic sinks below an
                // unknown one instead of scoring the same.
                dislikedWeights[channelKey]
                    ?.let { value += it * 2.0 }
            }
            topicsIn("${result.title} ${result.artist}")
                .forEach { topic ->
                    profile.dislikedTopics.firstOrNull {
                        it.first == topic
                    }?.let { value += it.second * 2.0 }
                }
            val minutes = result.durationSec / 60.0
            value += when {
                minutes < 15 -> -2.0
                minutes in 15.0..180.0 -> 4.0
                else -> 1.0
            }
            value -= abs(minutes - profile.preferredMinutes) / 60.0
            result.viewCount?.takeIf { it > 0 }?.let {
                value += ln(it.toDouble()) / 10.0
            }
            if (hasStrongPodcastWord(result.title, result.artist)) {
                value += 2.0
            }
            // v4.48 Core 3: real-listening interest
            // ranks locally; the weights never left
            // the phone to earn this bonus.
            value += interestBonus(
                PodcastCategoryClassifier.classify(
                    result.title, result.artist,
                ),
                profile.categoryInterest,
            )
            return value
        }
        val ranked = candidates
            .filter { result ->
                result.videoId.isNotBlank() &&
                    result.videoId !in excludedIds &&
                    // v4.12: a skipped episode re-uploaded
                    // under a new id never returns.
                    !isSkippedEpisode(
                        result.title, result.artist,
                        profile.skippedEpisodes,
                        profile.skippedFingerprints,
                    ) &&
                    passesPodcastGate(
                        result.title, result.artist,
                        result.durationSec,
                    )
            }
            .distinctBy { it.videoId }
            .sortedByDescending { score(it) }
        // Fingerprint dedupe (v3.71): keep the first
        // (best-ranked) copy of each episode.
        val kept = mutableListOf<SearchResult>()
        for (result in ranked) {
            val duplicate = kept.any { other ->
                AiGeminiIdeasPolicy.sameFingerprint(
                    result.title, result.artist,
                    result.durationSec,
                    other.title, other.artist,
                    other.durationSec,
                )
            }
            if (!duplicate) kept += result
        }
        return kept
    }

    /**
     * Offline fallback (v3.71): an already-downloaded,
     * not-yet-heard episode from the phone itself. The
     * old inline fallback excluded every episode id as
     * "history", so it could never pick anything. Here
     * history is the candidate pool; only seen/feedback
     * ids are excluded. Played or mostly-heard episodes,
     * explicit song/naat/qawwali titles and very short
     * clips never pick; topic/channel/length rank the rest.
     *
     * The candidate pool is the caller's truth duty
     * (v4.49 Core 4): only episodes really downloaded
     * on the phone (status DOWNLOADED, safe file name,
     * file present — see PodcastEpisodePlanner
     * .isOfflinePlayable) may be passed in. A streamed
     * or merely listed episode is not an offline pick,
     * and with none downloaded the pick is null rather
     * than a false offline claim.
     */
    fun offlineFallback(
        episodes: List<PodcastHistoryItem>,
        profile: PodcastProfile,
        seenIds: Set<String>,
    ): PodcastHistoryItem? {
        val topicWeights = profile.topics.toMap()
        val channelWeights =
            channelWeightsByCanonical(profile.channels)
        val dislikedWeights =
            channelWeightsByCanonical(profile.dislikedChannels)
        fun score(item: PodcastHistoryItem): Double {
            var value = 0.0
            topicsIn("${item.title} ${item.channel}").forEach {
                value += (topicWeights[it] ?: 0.0) * 2.0
            }
            val channelKey = canonicalChannelKey(item.channel)
            if (channelKey.isNotBlank()) {
                channelWeights[channelKey]
                    ?.let { value += it * 2.0 }
                // v4.13: offline uses the same dislike truth
                // as online ranking.
                dislikedWeights[channelKey]
                    ?.let { value += it * 2.0 }
            }
            topicsIn("${item.title} ${item.channel}")
                .forEach { topic ->
                    profile.dislikedTopics.firstOrNull {
                        it.first == topic
                    }?.let { value += it.second * 2.0 }
                }
            val minutes = item.durationMs / 60_000.0
            value -= abs(minutes - profile.preferredMinutes) / 60.0
            // v4.48 Core 3: same local interest bonus
            // offline; the episode's own category wins
            // over a title guess when it is known.
            value += interestBonus(
                item.category
                    ?: PodcastCategoryClassifier.classify(
                        item.title, item.channel,
                    ),
                profile.categoryInterest,
            )
            return value
        }
        return episodes
            .filter { item ->
                // v4.48 Core 3: heard-ness from accrued
                // listening when a ledger exists — an
                // episode seeked through or marked
                // played is still unheard and may pick;
                // one really heard past 20% may not.
                val ratio = if (item.durationMs > 0) {
                    (item.accruedMs ?: item.positionMs)
                        .toDouble() / item.durationMs
                } else {
                    0.0
                }
                item.id.isNotBlank() && item.id !in seenIds &&
                    !isSkippedEpisode(
                        item.title, item.channel,
                        profile.skippedEpisodes,
                        profile.skippedFingerprints,
                    ) &&
                    (item.accruedMs != null || !item.played) &&
                    ratio < 0.2 &&
                    item.durationMs >= MIN_OFFLINE_SEC * 1000L &&
                    // v4.23: offline gate = online gate — a
                    // live stream or >6h compilation the
                    // online gate rejects never picks offline.
                    item.durationMs <= MAX_PODCAST_SEC * 1000L &&
                    FOLDED_LIVE_MARKERS.none { marker ->
                        marker in foldedHaystack(
                            item.title, item.channel,
                        )
                    } &&
                    ContentCategoryClassifier.classifyForAi(
                        item.title, item.channel,
                    ).let { detected ->
                        detected != ContentCategory.NAAT &&
                            detected != ContentCategory.QAWWALI &&
                            !(detected == ContentCategory.SONGS &&
                                !hasStrongPodcastWord(
                                    item.title, item.channel,
                                ))
                    }
            }
            .distinctBy { it.id }
            .sortedWith(
                compareByDescending<PodcastHistoryItem> { score(it) }
                    .thenBy { it.title.lowercase() }
                    .thenBy { it.id },
            )
            .firstOrNull()
    }

    /**
     * Seen policy (v3.71): every pick shown, skipped or
     * listened to is seen forever (bounded store), so it
     * never comes back as a fresh recommendation.
     */
    /**
     * Latest verdict per episode (v4.24): two feedback
     * rows are the same episode when the id matches OR
     * the episode fingerprint matches (a re-upload under
     * a new id is still the episode Chief judged). Of
     * those, the latest [PodcastFeedback.atMs] wins; a
     * tie goes to the later entry. Survivors keep their
     * original order. Blank ids and blank fingerprints
     * ("|") are no identity at all, so corrupt rows can
     * never supersede unrelated episodes. Episode
     * numbers stay in the fingerprint: a skipped
     * Episode 5 never supersedes or blocks Episode 6.
     */
    fun latestFeedback(
        feedback: List<PodcastFeedback>,
    ): List<PodcastFeedback> {
        val keep = latestFeedbackIndices(feedback)
        return feedback.filterIndexed { i, _ -> i in keep }
    }

    private fun latestFeedbackIndices(
        feedback: List<PodcastFeedback>,
    ): Set<Int> {
        val fingerprints = feedback.map {
            feedbackFingerprint(it)
        }
        // v4.29 transitive identity: A(id1,titleX),
        // B(id1,titleY), C(id2,titleY) are ONE connected
        // episode. Separate id/fingerprint maxima left A
        // and C both standing; union-find connected
        // components keep only the latest (atMs, index)
        // verdict of the whole component. Blank id and
        // blank fingerprint are no identity at all.
        val parent = IntArray(feedback.size) { it }
        fun find(x: Int): Int {
            var root = x
            while (parent[root] != root) root = parent[root]
            var cur = x
            while (parent[cur] != root) {
                val next = parent[cur]
                parent[cur] = root
                cur = next
            }
            return root
        }
        fun union(a: Int, b: Int) {
            val ra = find(a)
            val rb = find(b)
            if (ra != rb) parent[rb] = ra
        }
        val firstById = HashMap<String, Int>()
        val firstByFingerprint = HashMap<String, Int>()
        feedback.forEachIndexed { i, event ->
            if (event.id.isNotBlank()) {
                val first = firstById[event.id]
                if (first == null) {
                    firstById[event.id] = i
                } else {
                    union(first, i)
                }
            }
            val fingerprint = fingerprints[i]
            if (fingerprint != "|") {
                val first = firstByFingerprint[fingerprint]
                if (first == null) {
                    firstByFingerprint[fingerprint] = i
                } else {
                    union(first, i)
                }
            }
        }
        val bestByComponent = HashMap<Int, Int>()
        feedback.indices.forEach { i ->
            val component = find(i)
            val current = bestByComponent[component]
            if (current == null ||
                feedback[i].atMs > feedback[current].atMs ||
                (feedback[i].atMs == feedback[current].atMs &&
                    i > current)
            ) {
                bestByComponent[component] = i
            }
        }
        return bestByComponent.values.toSet()
    }

    /**
     * Negative-memory retention (v4.15, v4.24): when the
     * store must shrink, superseded verdicts evict first
     * — they no longer decide anything — then latest
     * LISTENs, so a latest SKIP ("never again") is the
     * last thing lost; a plain takeLast let listens
     * erase every skip and the skipped episode returned.
     * Within a tier the oldest evicts first. Superseded
     * rows only ever fill leftover space under the cap,
     * never displace a latest verdict, and chronology
     * of the survivors is preserved.
     */
    fun retainFeedback(
        items: List<PodcastFeedback>,
        max: Int,
    ): List<PodcastFeedback> {
        if (max <= 0) return emptyList()
        if (items.size <= max) return items
        val latest = latestFeedbackIndices(items)
        fun keepTier(index: Int): Int {
            val skip =
                items[index].action == PodcastFeedbackAction.SKIP
            return when {
                index in latest && skip -> 3
                index in latest -> 2
                skip -> 1
                else -> 0
            }
        }
        val keep = items.indices.sortedWith(
            compareByDescending<Int> { keepTier(it) }
                .thenByDescending { it },
        ).take(max).toSet()
        return items.filterIndexed { i, _ -> i in keep }
    }

    /** Shown-pick memory cap (v4.16): one place only. */
    const val MAX_SEEN = 5_000

    /**
     * Seen retention (v4.24): blanks drop, a repeated id
     * keeps its LAST position (a pick seen again is the
     * newest memory, not the oldest), and the bounded
     * store keeps the newest [MAX_SEEN]. The old
     * distinct() kept the first position, so a re-shown
     * pick could be evicted as "old" while still fresh.
     */
    fun retainSeenIds(ids: List<String>): List<String> {
        val lastIndex = HashMap<String, Int>()
        ids.forEachIndexed { i, id ->
            if (id.isNotBlank()) lastIndex[id] = i
        }
        return ids.filterIndexed { i, id ->
            id.isNotBlank() && lastIndex[id] == i
        }.takeLast(MAX_SEEN)
    }

    /**
     * Append a shown pick to seen memory (v4.16). The UI
     * used to cap at 500 while the store kept 5,000, so a
     * merely-shown pick returned after 500 picks.
     */
    fun appendSeen(
        seenIds: List<String>,
        videoId: String,
    ): List<String> = retainSeenIds(seenIds + videoId)

    /**
     * Every seen id in retention order (v4.24): stored
     * seen first, then feedback in its own order, then
     * today's pick last — a repeat anywhere becomes the
     * newest entry instead of keeping its old slot.
     */
    fun seenIds(
        feedback: List<PodcastFeedback>,
        storedSeenIds: Collection<String>,
        todayPickId: String? = null,
    ): Set<String> = retainSeenIds(
        storedSeenIds.toList() +
            feedback.map { it.id } +
            listOfNotNull(todayPickId),
    ).toSet()

    /** Skip-cap verdict for one more Skip tap today. */
    data class SkipDecision(
        val skipsToday: Int,
        val mayReplace: Boolean,
        val replacementsLeft: Int,
    )

    /**
     * Skip cap (v3.71): at most [MAX_SKIPS_PER_DAY]
     * replacements a day. The cap is a policy, not a UI
     * accident — a refresh tap after the cap must not
     * mint a fresh pick either ([generationAllowed]).
     */
    /**
     * v4.19: one feedback event per episode+action.
     * v4.22: the latest explicit verdict wins — SKIP then
     * LISTEN makes the episode eligible again, LISTEN then
     * SKIP blocks it; both events never net against each
     * other forever.
     * v4.24: the same holds across a re-upload — an old
     * verdict with the same id OR the same episode
     * fingerprint is replaced, so SKIP on the old upload
     * and LISTEN on the new one cannot both stand (and
     * Episode 6 never replaces Episode 5's verdict).
     */
    fun feedbackWith(
        existing: List<PodcastFeedback>,
        event: PodcastFeedback,
    ): List<PodcastFeedback> {
        val stamped = withFingerprint(event)
        // v4.29: remove the whole connected component the
        // new verdict joins (id OR fingerprint, transitively),
        // so no stale linked verdict survives beside it.
        val combined = existing + stamped
        val keep = latestFeedbackIndices(combined)
        return combined.filterIndexed { i, _ -> i in keep }
            .let { survivors ->
                // The new event is the latest tap; if an
                // older row somehow carries a future atMs,
                // the explicit new verdict still stands.
                if (stamped in survivors) {
                    survivors
                } else {
                    survivors.filterNot {
                        feedbackFingerprint(it) ==
                            feedbackFingerprint(stamped) ||
                            (stamped.id.isNotBlank() &&
                                it.id == stamped.id)
                    } + stamped
                }
            }
    }

    fun skipDecision(
        skipsDay: String,
        skipsToday: Int,
        today: String,
    ): SkipDecision {
        val next = if (skipsDay == today) {
            skipsToday.coerceAtLeast(0) + 1
        } else {
            1
        }
        return SkipDecision(
            skipsToday = next,
            mayReplace = next <= MAX_SKIPS_PER_DAY,
            replacementsLeft =
            (MAX_SKIPS_PER_DAY - next).coerceAtLeast(0),
        )
    }

    /**
     * May a new pick be generated now? An existing pick
     * for today is shown as-is; past the skip cap the
     * card rests until tomorrow, refresh included.
     */
    fun generationAllowed(
        skipsDay: String,
        skipsToday: Int,
        today: String,
        hasTodayPick: Boolean,
    ): Boolean = hasTodayPick ||
        skipsDay != today ||
        skipsToday <= MAX_SKIPS_PER_DAY

    /**
     * Automatic daily-pick recheck rest after a
     * failure (v4.49 Core 3): network callbacks and
     * the settings bell can ring every few seconds,
     * and each ring used to re-run the whole pick
     * (Gemini plan + variant searches on the user's
     * own key/data) right behind a failure. An
     * automatic recheck now waits this long after
     * the last failed attempt; the user's own tap
     * (manual) always bypasses it.
     */
    const val DAILY_PICK_AUTO_RECHECK_COOLDOWN_MS =
        20L * 60L * 1000L

    /**
     * May an automatic daily-pick recheck run now?
     * Manual taps always may. Automatic rechecks
     * rest [DAILY_PICK_AUTO_RECHECK_COOLDOWN_MS]
     * after the last failure; no failure recorded
     * (0) means no rest. A clock reading before the
     * failure time is not proof the rest is over.
     */
    fun dailyPickAutoRecheckAllowed(
        lastFailureAtMs: Long,
        nowMs: Long,
        manual: Boolean,
    ): Boolean = manual ||
        lastFailureAtMs <= 0L ||
        nowMs - lastFailureAtMs >=
        DAILY_PICK_AUTO_RECHECK_COOLDOWN_MS

    fun today(): String = LocalDate.now().toString()

    fun isForToday(recommendation: PodcastRecommendation?, day: String): Boolean =
        recommendation != null && recommendation.day == day

    /** Parse Gemini's JSON-only answer; anything else is rejected. */
    fun parseGeminiPlan(text: String): GeminiPodcastPlan? {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val obj = runCatching {
            JSONObject(text.substring(start, end + 1))
        }.getOrNull() ?: return null
        val query = obj.optString("query").trim()
            .replace(Regex("""https?://\S+"""), "")
            .replace(Regex("""\s+"""), " ")
            .take(120)
            .trim()
        if (query.length < 3) return null
        // Hard gate (v3.71): Gemini's query must actually
        // ask for a podcast and must not ask for a
        // song/naat/qawwali — otherwise the local query
        // wins and no song hunt ever starts from Gemini.
        val queryWords = query.lowercase()
            .split(Regex("[^a-z]+")).filter { it.isNotBlank() }
        // v4.23: Urdu-script query words are invisible to
        // the [^a-z] split — "قوالی podcast" passed. The
        // classifier (script-folded) gates them too.
        val detected = ContentCategoryClassifier
            .classifyForAi(query)
        if (detected == ContentCategory.NAAT ||
            detected == ContentCategory.QAWWALI ||
            "podcast" !in queryWords ||
            queryWords.size > 10 ||
            queryWords.any {
                it in setOf(
                    "song", "songs", "naat", "qawwali",
                    "qawali", "nasheed", "hamd",
                )
            }
        ) {
            return null
        }
        val reason = obj.optString("reason").trim()
            .replace(Regex("""https?://\S+"""), "")
            .take(180)
            .trim()
        return GeminiPodcastPlan(query, safeReason(reason))
    }

    /**
     * v4.18: Gemini reason reaches the screen verbatim, so
     * tum-form and bidi/control characters never do; caller
     * falls back to the local reason on blank.
     */
    fun safeReason(reason: String): String {
        val clean = reason.trim()
        if (clean.any {
                it.code < 32 || it.code == 127 ||
                    it.code in 0x200B..0x200F ||
                    it.code == 0xFEFF ||
                    it.code in 0x202A..0x202E ||
                    it.code in 0x2066..0x2069
            }
        ) return ""
        val lower = clean.lowercase()
        val tumForm = Regex(
            "\\b(tum|tumhara|tumhare|tumhari|karo|batao|" +
                "suno|dekho|lao|bajao|sun lo|dekh lo|" +
                "kar do|de do|le lo)\\b",
        ).containsMatchIn(lower) || Regex(
            "(تم|تمہارے|تمہارا|تمہاری|کرو|بتاؤ|سنو|دیکھو|لاؤ|بجاؤ|کر دو)" +
                "(?![\\u0600-\\u06FF])",
        ).containsMatchIn(clean)
        return if (tumForm) "" else clean
    }

    fun geminiPrompt(profile: PodcastProfile, urdu: Boolean): String =
        """
        You help choose ONE podcast episode for a listener.
        Listener profile (aggregate only): ${profile.summaryForGemini()}
        Reply with JSON only, no markdown:
        {"query":"<YouTube search query, max 8 words, must include the word podcast>","reason":"<one short sentence in ${if (urdu) "Urdu script" else "English"} saying why this fits the listener; Urdu must use respectful aap-form, never tum-form>"}
        Do not invent a video, channel name that is not in the profile, or any link.
        """.trimIndent()
}

/** Result of checking a user-entered Gemini key. */
enum class GeminiKeyStatus {
    OK, INVALID, RATE_LIMITED, NETWORK, UNKNOWN,

    /**
     * Gemini refused on permission grounds
     * (v4.50 Enh 3): the key exists but may not use
     * this model/API — not an invalid key.
     */
    PERMISSION_DENIED,

    /** Test pressed inside the 429 backoff (v4.37):
     *  no network call was made at all. */
    BACKOFF,
}

/**
 * What the last generate call actually did (v4.30).
 * Before, 429/401/404 all collapsed into a silent null
 * and the app kept hammering a rate-limited or dead
 * key on every AI cycle. Status only — never the key,
 * prompt, taste names or response body.
 */
enum class GeminiGenerateOutcome {
    OK, INVALID_KEY, RATE_LIMITED, MODEL_NOT_FOUND,
    NETWORK, DEADLINE, EMPTY, BACKOFF,

    /**
     * Answer cut off at the output-token cap
     * (finishReason MAX_TOKENS, v4.48 Core 1): any
     * text that arrived may be partial — classify
     * parses what it can and the omitted rows retry
     * bounded — but the outcome never claims a
     * clean OK or a malformed answer.
     */
    TRUNCATED,

    /**
     * Gemini refused the prompt/answer on safety
     * grounds (blockReason / SAFETY finishReason,
     * v4.48 Core 1), distinct from an empty answer.
     */
    BLOCKED,

    /**
     * Permission refused (v4.50 Enh 3): HTTP 403 /
     * PERMISSION_DENIED without an API_KEY_INVALID
     * reason — the key may not use this model/API.
     * Never reported as an invalid key.
     */
    PERMISSION_DENIED,

    /**
     * Request refused for another stated reason
     * (v4.50 Enh 3): a 400/401 whose error status
     * is not API_KEY_INVALID. Truthful unknown —
     * never dressed up as an invalid key.
     */
    REQUEST_REFUSED,
}

/**
 * One generate call's own text + outcome (v4.51
 * Core 5): both are decided inside the single-flight
 * gate and travel together, so a caller can never
 * read another call's outcome from a shared
 * last-outcome slot after the gate is released.
 * Status only — never the key or prompt.
 */
data class GeminiGenerateResult(
    val text: String?,
    val outcome: GeminiGenerateOutcome,
)

object GeminiGeneratePolicy {
    /** Overall generate deadline; slow drip cannot hang. */
    const val DEADLINE_MS = 30_000L
    const val DEFAULT_BACKOFF_MS = 15L * 60L * 1000L
    const val MAX_BACKOFF_MS = 6L * 60L * 60L * 1000L

    fun outcomeForHttpCode(code: Int): GeminiGenerateOutcome =
        outcomeForHttpError(code, null, null)

    /**
     * Error truth (v4.50 Enh 3): only an explicit
     * API_KEY_INVALID reason means the key itself
     * is invalid. Every other 400/401 is a refused
     * request with its own stated status, a 403 /
     * PERMISSION_DENIED is a permission refusal,
     * and a NOT_FOUND is the model — none of them
     * is dressed up as "key invalid" again. The
     * error body is parsed for status/reason only
     * and is never logged.
     */
    fun outcomeForHttpError(
        code: Int,
        errorStatus: String?,
        errorReason: String?,
    ): GeminiGenerateOutcome = when {
        code == 200 -> GeminiGenerateOutcome.OK
        errorReason == "API_KEY_INVALID" ->
            GeminiGenerateOutcome.INVALID_KEY
        code == 429 ||
            errorStatus == "RESOURCE_EXHAUSTED" ->
            GeminiGenerateOutcome.RATE_LIMITED
        code == 404 || errorStatus == "NOT_FOUND" ->
            GeminiGenerateOutcome.MODEL_NOT_FOUND
        code == 403 ||
            errorStatus == "PERMISSION_DENIED" ->
            GeminiGenerateOutcome.PERMISSION_DENIED
        code in 400..499 ->
            GeminiGenerateOutcome.REQUEST_REFUSED
        else -> GeminiGenerateOutcome.NETWORK
    }

    /** Key-test twin of [outcomeForHttpError]. */
    fun keyStatusForHttpError(
        code: Int,
        errorStatus: String?,
        errorReason: String?,
    ): GeminiKeyStatus = when {
        code == 200 -> GeminiKeyStatus.OK
        errorReason == "API_KEY_INVALID" ->
            GeminiKeyStatus.INVALID
        code == 429 ||
            errorStatus == "RESOURCE_EXHAUSTED" ->
            GeminiKeyStatus.RATE_LIMITED
        code == 403 ||
            errorStatus == "PERMISSION_DENIED" ->
            GeminiKeyStatus.PERMISSION_DENIED
        code in 400..499 -> GeminiKeyStatus.UNKNOWN
        else -> GeminiKeyStatus.UNKNOWN
    }

    /**
     * Status + reason from a Gemini error body
     * (v4.50 Enh 3): {"error":{"status":...,
     * "details":[{"reason":...}]}}. Only those two
     * short codes are read out; the body itself —
     * which can echo request details — is never
     * logged, stored or shown. Junk/absent body
     * reads as (null, null).
     */
    fun parseErrorStatusReason(
        body: String?,
    ): Pair<String?, String?> {
        if (body.isNullOrBlank()) return null to null
        val error = runCatching {
            JSONObject(body).optJSONObject("error")
        }.getOrNull() ?: return null to null
        val status = error.optString("status")
            .takeIf { it.isNotBlank() }
        var reason: String? = null
        val details = error.optJSONArray("details")
        if (details != null) {
            for (i in 0 until details.length()) {
                val candidate = details.optJSONObject(i)
                    ?.optString("reason")
                    ?.takeIf { it.isNotBlank() }
                if (candidate != null) {
                    reason = candidate
                    break
                }
            }
        }
        return status to reason
    }

    /** Retry-After seconds, capped; junk/absent = default. */
    fun backoffMs(retryAfterHeader: String?): Long {
        val seconds = retryAfterHeader?.trim()
            ?.toLongOrNull() ?: return DEFAULT_BACKOFF_MS
        if (seconds <= 0L) return DEFAULT_BACKOFF_MS
        return (seconds * 1000L).coerceIn(
            60_000L, MAX_BACKOFF_MS,
        )
    }

    /**
     * Clock clamp (v4.52 Enh 3): a 429 deadline
     * stamped while the clock sat in the future
     * clamps to one max window from now, so a
     * corrected clock can never pause Gemini for
     * days. A deadline inside the window is exact.
     */
    fun clampedBackoffUntilMs(
        untilMs: Long,
        nowMs: Long,
    ): Long = minOf(untilMs, nowMs + MAX_BACKOFF_MS)

    fun inBackoff(untilMs: Long, nowMs: Long): Boolean =
        clampedBackoffUntilMs(untilMs, nowMs) > nowMs

    /**
     * Whole minutes left in the window (v4.31), for an
     * honest "paused, about N minutes" label — never a
     * precise countdown the header cannot prove.
     */
    fun backoffMinutesLeft(untilMs: Long, nowMs: Long): Long {
        // Clamped (v4.52 Enh 3): the label can never
        // promise more than one max window.
        val clamped = clampedBackoffUntilMs(untilMs, nowMs)
        return if (clamped <= nowMs) {
            0L
        } else {
            (clamped - nowMs + 59_999L) / 60_000L
        }
    }

    /**
     * Test-key gate (v4.37): inside the 429 backoff a
     * Test tap makes NO network call — the saved key
     * just proved the quota is exhausted, and hammering
     * it again only extends the pain. Saving a fresh
     * key clears the window first (clearRateLimit).
     */
    fun testKeyAllowed(untilMs: Long, nowMs: Long): Boolean =
        !inBackoff(untilMs, nowMs)

    /**
     * Outcome truth from the candidate's finishReason
     * (v4.48 Core 1). Before, finishReason was never
     * read: a MAX_TOKENS cut-off read as a clean OK
     * (or, when nothing parsed, a malformed answer),
     * and a safety block with no candidates left the
     * PREVIOUS call's outcome standing as this call's
     * reason. Now every 200 answer names its own end:
     * truncated stays truncated even when partial text
     * arrived, safety ends are blocked, blank text is
     * empty, anything else with text is OK.
     */
    fun finishOutcome(
        finishReason: String?,
        blockReason: String?,
        hasText: Boolean,
    ): GeminiGenerateOutcome = when {
        finishReason == "MAX_TOKENS" ->
            GeminiGenerateOutcome.TRUNCATED
        finishReason in BLOCKED_FINISH_REASONS ||
            !blockReason.isNullOrBlank() ->
            GeminiGenerateOutcome.BLOCKED
        !hasText -> GeminiGenerateOutcome.EMPTY
        else -> GeminiGenerateOutcome.OK
    }

    private val BLOCKED_FINISH_REASONS = setOf(
        "SAFETY", "RECITATION", "BLOCKLIST",
        "PROHIBITED_CONTENT", "SPII",
    )

    /**
     * The exact generateContent body. [thinkingBudget]
     * null leaves the model default (plan/song calls
     * unchanged); classify passes 0 (v4.48 Core 1) —
     * on gemini-2.5-flash thinking tokens spend from
     * the same maxOutputTokens budget, so a thinking
     * classify could burn its 1024 tokens reasoning
     * and return a truncated JSON array. Category
     * judging needs no reasoning chain; the whole
     * budget belongs to the answer.
     */
    fun buildGenerateBody(
        prompt: String,
        maxOutputTokens: Int,
        temperature: Double,
        thinkingBudget: Int?,
    ): String {
        val config = JSONObject()
            .put("temperature", temperature)
            .put("maxOutputTokens", maxOutputTokens)
            .put("responseMimeType", "application/json")
        if (thinkingBudget != null) {
            config.put(
                "thinkingConfig",
                JSONObject().put(
                    "thinkingBudget",
                    thinkingBudget.coerceAtLeast(0),
                ),
            )
        }
        return JSONObject()
            .put(
                "contents",
                JSONArray().put(
                    JSONObject().put(
                        "parts",
                        JSONArray().put(
                            JSONObject().put("text", prompt),
                        ),
                    ),
                ),
            )
            .put("generationConfig", config)
            .toString()
    }
}

/**
 * Single-flight gate (v4.37): generate and Test share
 * one mutex, so concurrent Gemini calls serialise —
 * one network hit at a time, never a parallel burst
 * against the user's own key quota. Pure coroutine
 * plumbing, unit-tested for max concurrency = 1.
 */
class GeminiCallGate {
    private val mutex = Mutex()

    suspend fun <T> withLock(block: suspend () -> T): T =
        mutex.withLock { block() }
}

object GeminiPodcastClient {

    const val MODEL = "gemini-2.5-flash"
    private const val BASE =
        "https://generativelanguage.googleapis.com/v1beta/models"
    private const val TIMEOUT_MS = 15_000
    private const val MAX_RESPONSE_BYTES = 128 * 1024

    /** Last generate outcome (v4.30), status only. */
    @Volatile
    var lastGenerateOutcome: GeminiGenerateOutcome? = null
        private set

    @Volatile
    private var rateLimitedUntilMs: Long = 0L

    /** One Gemini network call at a time (v4.37). */
    private val callGate = GeminiCallGate()

    /** Persist hook (v4.31): timestamp only, set by app. */
    @Volatile
    var onRateLimitChanged: ((Long) -> Unit)? = null

    /**
     * Current backoff deadline, 0 when none (v4.31),
     * clock-clamped (v4.52 Enh 3): a deadline more
     * than one max window out is pulled back to
     * now + MAX_BACKOFF and persisted in that form,
     * so the window really ends.
     */
    fun rateLimitedUntilMs(
        nowMs: Long = System.currentTimeMillis(),
    ): Long {
        val clamped = GeminiGeneratePolicy
            .clampedBackoffUntilMs(rateLimitedUntilMs, nowMs)
        if (clamped != rateLimitedUntilMs) {
            rateLimitedUntilMs = clamped
            onRateLimitChanged?.invoke(clamped)
        }
        return rateLimitedUntilMs
    }

    /** Restore a persisted deadline at process start. */
    fun restoreRateLimit(
        untilMs: Long,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        // Clamp on the way in (v4.52 Enh 3) and
        // persist the clamped form when the hook is
        // already set, so the stored stamp heals.
        val clamped = GeminiGeneratePolicy
            .clampedBackoffUntilMs(untilMs, nowMs)
        if (clamped > rateLimitedUntilMs) {
            rateLimitedUntilMs = clamped
        }
        if (clamped != untilMs) {
            onRateLimitChanged?.invoke(
                rateLimitedUntilMs,
            )
        }
    }

    /**
     * A freshly saved (or deleted) key must not inherit
     * the old key's 429 window (v4.31).
     */
    fun clearRateLimit() {
        rateLimitedUntilMs = 0L
        onRateLimitChanged?.invoke(0L)
    }

    private fun noteRateLimited(header: String?) {
        rateLimitedUntilMs = System.currentTimeMillis() +
            GeminiGeneratePolicy.backoffMs(header)
        onRateLimitChanged?.invoke(rateLimitedUntilMs)
    }

    fun statusForHttpCode(code: Int): GeminiKeyStatus =
        GeminiGeneratePolicy.keyStatusForHttpError(
            code, null, null,
        )

    /**
     * Bounded error-body read (v4.50 Enh 3): enough
     * for the status/reason codes, never logged.
     * A missing/unreadable error stream reads as
     * (null, null) and the HTTP code alone decides.
     */
    private fun readErrorStatusReason(
        connection: HttpURLConnection,
    ): Pair<String?, String?> {
        val body = runCatching {
            connection.errorStream?.use { input ->
                val buffer = ByteArray(16 * 1024)
                var read = 0
                while (read < buffer.size) {
                    val n = input.read(
                        buffer, read, buffer.size - read,
                    )
                    if (n < 0) break
                    read += n
                }
                String(
                    buffer.copyOf(read), Charsets.UTF_8,
                )
            }
        }.getOrNull()
        return GeminiGeneratePolicy
            .parseErrorStatusReason(body)
    }

    /**
     * Validate a key without spending generation quota.
     * Single-flight with generate (v4.37), and inside
     * the 429 backoff it returns [GeminiKeyStatus.BACKOFF]
     * without touching the network at all.
     */
    suspend fun testKey(apiKey: String): GeminiKeyStatus {
        val key = apiKey.trim()
        if (key.isBlank()) return GeminiKeyStatus.INVALID
        return callGate.withLock {
            if (!GeminiGeneratePolicy.testKeyAllowed(
                    rateLimitedUntilMs,
                    System.currentTimeMillis(),
                )
            ) {
                return@withLock GeminiKeyStatus.BACKOFF
            }
            withContext(Dispatchers.IO) {
            var connection: HttpURLConnection? = null
            try {
                connection = (URL("$BASE/$MODEL").openConnection()
                    as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = TIMEOUT_MS
                    readTimeout = TIMEOUT_MS
                    // v4.04: the key header never rides a redirect.
                    instanceFollowRedirects = false
                    // Header only — a key in the URL would land in logs.
                    setRequestProperty("x-goog-api-key", key)
                }
                val code = connection.responseCode
                // v4.31: a 429 on Test also starts the
                // backoff, instead of leaving generate
                // calls to hammer the same quota.
                if (code == 429) {
                    noteRateLimited(
                        connection.getHeaderField(
                            "Retry-After",
                        ),
                    )
                }
                // v4.50 Enh 3: read the error status/
                // reason so only API_KEY_INVALID
                // reads as an invalid key.
                val (errorStatus, errorReason) =
                    if (code == 200) {
                        null to null
                    } else {
                        readErrorStatusReason(connection)
                    }
                GeminiGeneratePolicy.keyStatusForHttpError(
                    code, errorStatus, errorReason,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                GeminiKeyStatus.NETWORK
            } finally {
                connection?.disconnect()
            }
            }
        }
    }

    /**
     * Ask Gemini for a search query + reason. Null on any
     * failure — the caller falls back to the local profile.
     * The key and the response body are never logged.
     */
    suspend fun plan(
        apiKey: String,
        profile: PodcastProfile,
        urdu: Boolean,
        recordSummary: String = "",
    ): GeminiPodcastPlan? =
        generateText(
            apiKey,
            PodcastAiPolicy.geminiPrompt(profile, urdu) +
                if (recordSummary.isBlank()) {
                    ""
                } else {
                    "\n" + recordSummary
                },
        ).text?.let { PodcastAiPolicy.parseGeminiPlan(it) }

    /** Search queries per category for AI daily songs. */
    suspend fun songQueries(
        apiKey: String,
        profiles: List<AiCategoryProfile>,
        totals: AiRecordTotals? = null,
        allocatedCategories:
            Set<com.offerpk.musicdownloader.data.ContentCategory>? =
            null,
    ): Map<com.offerpk.musicdownloader.data.ContentCategory, String> =
        generateText(
            apiKey,
            AiSongsPolicy.geminiPrompt(
                profiles, totals, allocatedCategories,
            ),
        )
            .text?.let { AiSongsPolicy.parseGeminiQueries(it) }
            .orEmpty()

    /**
     * Classify podcast episodes into categories (v4.46).
     * The prompt is built by [PodcastCategoryAiPolicy]
     * from episode title + show only — never taste,
     * history, interest, URLs or ids. Shares this
     * client's single-flight gate and 429 backoff, so a
     * classify run can never burst beside another Gemini
     * call on the user's own key. The returned
     * [GeminiGenerateResult] carries this call's own
     * outcome, decided inside the gate (v4.51 Core 5)
     * — never a shared last-outcome read afterwards.
     */
    suspend fun classifyCategories(
        apiKey: String,
        prompt: String,
    ): GeminiGenerateResult = generateText(
        apiKey,
        prompt,
        // 20 strict-JSON answers need more room than a
        // one-line plan; truncation would read as a
        // malformed answer and waste the call.
        maxOutputTokens = CLASSIFY_MAX_OUTPUT_TOKENS,
        temperature = 0.1,
        // v4.48 Core 1: thinking off for classify, so
        // the output budget is spent on the answer,
        // never on a reasoning chain that truncates it.
        thinkingBudget = CLASSIFY_THINKING_BUDGET,
    )

    /** Classify output budget (20 strict-JSON rows). */
    const val CLASSIFY_MAX_OUTPUT_TOKENS = 1024

    /** Classify thinking budget: none (v4.48 Core 1). */
    const val CLASSIFY_THINKING_BUDGET = 0

    private suspend fun generateText(
        apiKey: String,
        prompt: String,
        maxOutputTokens: Int = 256,
        temperature: Double = 0.4,
        thinkingBudget: Int? = null,
    ): GeminiGenerateResult = callGate.withLock {
        withContext(Dispatchers.IO) {
        // v4.51 Core 5: this call's outcome is bound
        // to its text here, inside the gate. The
        // shared slot still updates for diagnostics,
        // but no caller decides from it any more.
        fun finish(
            text: String?,
            outcome: GeminiGenerateOutcome,
        ): GeminiGenerateResult {
            lastGenerateOutcome = outcome
            return GeminiGenerateResult(text, outcome)
        }
        val key = apiKey.trim()
        if (key.isBlank()) {
            return@withContext finish(
                null, GeminiGenerateOutcome.INVALID_KEY,
            )
        }
        // v4.30: a 429 starts a backoff window; AI cycles
        // inside it make no network call at all instead
        // of hammering the quota every few hours.
        if (GeminiGeneratePolicy.inBackoff(
                rateLimitedUntilMs, System.currentTimeMillis(),
            )
        ) {
            return@withContext finish(
                null, GeminiGenerateOutcome.BACKOFF,
            )
        }
        val deadlineMs = System.currentTimeMillis() +
            GeminiGeneratePolicy.DEADLINE_MS
        var connection: HttpURLConnection? = null
        try {
            // v4.49 Core 1: the body comes from the one
            // policy builder, so classify's
            // thinkingBudget=0 is actually sent (the
            // hand-built body here silently dropped it,
            // and thinking tokens could eat the answer
            // budget). Plan/song calls pass no budget,
            // so their body carries no thinkingConfig
            // and keeps the model default, exactly as
            // before. Key header, timeouts, deadline
            // and the response cap below are unchanged.
            val body = GeminiGeneratePolicy.buildGenerateBody(
                prompt = prompt,
                maxOutputTokens = maxOutputTokens,
                temperature = temperature,
                thinkingBudget = thinkingBudget,
            )
            connection = (URL("$BASE/$MODEL:generateContent")
                .openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                instanceFollowRedirects = false
                doOutput = true
                setRequestProperty("x-goog-api-key", key)
                setRequestProperty("Content-Type", "application/json")
            }
            connection.outputStream.use {
                it.write(body.toByteArray(Charsets.UTF_8))
            }
            val code = connection.responseCode
            if (code != 200) {
                // v4.50 Enh 3: the error status/reason
                // decides — only API_KEY_INVALID is an
                // invalid key. Body never logged.
                val (errorStatus, errorReason) =
                    readErrorStatusReason(connection)
                val outcome = GeminiGeneratePolicy
                    .outcomeForHttpError(
                        code, errorStatus, errorReason,
                    )
                if (code == 429) {
                    noteRateLimited(
                        connection.getHeaderField(
                            "Retry-After",
                        ),
                    )
                }
                return@withContext finish(null, outcome)
            }
            val bytes = connection.inputStream.use { input ->
                val buffer = ByteArray(MAX_RESPONSE_BYTES + 1)
                var read = 0
                while (read < buffer.size) {
                    // v4.30 overall deadline: a slow drip
                    // resets the per-read clock forever.
                    if (System.currentTimeMillis() > deadlineMs) {
                        return@withContext finish(
                            null,
                            GeminiGenerateOutcome.DEADLINE,
                        )
                    }
                    val n = input.read(buffer, read, buffer.size - read)
                    if (n < 0) break
                    read += n
                }
                buffer.copyOf(read)
            }
            if (bytes.size > MAX_RESPONSE_BYTES) {
                return@withContext finish(
                    null, GeminiGenerateOutcome.EMPTY,
                )
            }
            val root = JSONObject(String(bytes, Charsets.UTF_8))
            val candidate = root.optJSONArray("candidates")
                ?.optJSONObject(0)
            val parts = candidate
                ?.optJSONObject("content")
                ?.optJSONArray("parts")
            val text = buildString {
                if (parts != null) {
                    for (i in 0 until parts.length()) {
                        append(
                            parts.optJSONObject(i)
                                ?.optString("text").orEmpty(),
                        )
                    }
                }
            }
            val result = text.takeIf { it.isNotBlank() }
            // v4.48 Core 1: this call names its own end
            // (finishReason/blockReason) — a truncated
            // or blocked answer never inherits the
            // previous call's outcome, and partial text
            // still returns so classify can parse the
            // rows that did arrive.
            finish(
                result,
                GeminiGeneratePolicy.finishOutcome(
                    finishReason = candidate
                        ?.optString("finishReason")
                        ?.takeIf { it.isNotBlank() },
                    blockReason = root
                        .optJSONObject("promptFeedback")
                        ?.optString("blockReason")
                        ?.takeIf { it.isNotBlank() },
                    hasText = result != null,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            finish(null, GeminiGenerateOutcome.NETWORK)
        } finally {
            connection?.disconnect()
        }
        }
}
    }
