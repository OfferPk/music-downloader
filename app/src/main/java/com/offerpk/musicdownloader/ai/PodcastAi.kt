package com.offerpk.musicdownloader.ai

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.ContentCategoryClassifier
import com.offerpk.musicdownloader.search.SearchResult
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.ln
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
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
)

enum class PodcastFeedbackAction { SKIP, LISTEN }

data class PodcastFeedback(
    val id: String,
    val title: String,
    val channel: String,
    val action: PodcastFeedbackAction,
    val atMs: Long,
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
) {
    val hasHistory: Boolean get() = listenedCount > 0 || topics.isNotEmpty()
    val topTopic: String? get() = topics.firstOrNull()?.first
    val topChannel: String? get() = channels.firstOrNull()?.first

    /**
     * The only thing ever sent to Gemini: an aggregate summary.
     * No titles of individual episodes, no URLs or ids.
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
        "documentary", "پوڈکاسٹ", "گفتگو", "انٹرویو",
        "قسط", "مکالمہ",
    )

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
            "deen", "mufti", "scholar",
        ),
        "true crime" to listOf(
            "crime", "murder", "mystery", "case", "investigation",
        ),
        "interview" to listOf(
            "interview", "conversation", "talk show", "guest",
            "guftagu", "baat cheet", "انٹرویو", "گفتگو",
        ),
    )

    fun topicsIn(text: String): List<String> {
        val lower = " ${text.lowercase()} "
        return TOPIC_KEYWORDS.filterValues { words ->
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
        val ratio = if (item.durationMs > 0) {
            item.positionMs.toDouble() / item.durationMs
        } else {
            0.0
        }
        // Play % signals (v3.68): stopped before 20% is a
        // clear dislike, 80%+ a clear like.
        return when {
            item.played || ratio >= 0.8 -> 5.0
            ratio >= 0.5 -> 3.0
            ratio >= 0.2 -> 1.5
            item.positionMs > 0 -> -2.0
            else -> 0.0
        }
    }

    fun buildProfile(
        history: List<PodcastHistoryItem>,
        subscriptionTitles: List<String>,
        feedback: List<PodcastFeedback>,
    ): PodcastProfile {
        val topics = mutableMapOf<String, Double>()
        val channels = mutableMapOf<String, Double>()
        fun add(map: MutableMap<String, Double>, key: String, weight: Double) {
            if (key.isBlank() || weight == 0.0) return
            map[key] = (map[key] ?: 0.0) + weight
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
            if (item.played ||
                (item.durationMs > 0 &&
                    item.positionMs >= item.durationMs * 0.85)
            ) {
                completed++
            }
            topicsIn("${item.title} ${item.channel}").forEach {
                add(topics, it, weight)
            }
            add(channels, item.channel.trim(), weight)
        }
        // Following a show is a real signal, weaker than listening.
        subscriptionTitles.forEach { title ->
            topicsIn(title).forEach { add(topics, it, 1.5) }
            add(channels, title.trim(), 1.5)
        }
        var skipped = 0
        feedback.forEach { event ->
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
            add(channels, event.channel.trim(), weight)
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
            channels = channels.entries
                .filter { it.value > 0 }
                .sortedByDescending { it.value }
                .map { it.key to it.value },
            preferredMinutes = preferred,
            listenedCount = listened,
            completedCount = completed,
            skippedCount = skipped,
            dislikedChannels = channels.entries
                .filter { it.value < 0 }
                .sortedBy { it.value }
                .map { it.key to it.value },
            dislikedTopics = topics.entries
                .filter { it.value < 0 }
                .sortedBy { it.value }
                .map { it.key to it.value },
            skippedEpisodes = feedback
                .filter {
                    it.action == PodcastFeedbackAction.SKIP
                }
                .map { it.title to it.channel },
        )
    }

    /** Local query when Gemini is absent/offline/fails. */
    fun localQuery(profile: PodcastProfile): String {
        val topic = profile.topTopic
        val channel = profile.topChannel
        return when {
            topic != null && channel != null ->
                "$topic podcast $channel"
            topic != null -> "$topic podcast Urdu English"
            channel != null -> "$channel podcast"
            else -> "popular podcast Urdu English"
        }
    }

    fun localReason(profile: PodcastProfile): String {
        val topic = profile.topTopic
        return if (topic != null) {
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
        val haystack = " ${title.lowercase()} ${channel.lowercase()} "
        return PODCAST_EVIDENCE.any { word ->
            if (word.contains(' ') || word.any { it.code >= 128 }) {
                word in haystack
            } else {
                Regex(
                    // v4.18: "Best Podcasts" / "New Episodes"
                    // are podcast evidence too.
                    "(?<![a-z])" + Regex.escape(word) +
                        "s?(?![a-z])",
                ).containsMatchIn(haystack)
            }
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
        val haystack = " ${title.lowercase()} ${channel.lowercase()} "
        if (LIVE_MARKERS.any { it in haystack }) return false
        if (!hasPodcastEvidence(title, channel)) return false
        val detected = ContentCategoryClassifier
            .classifyForAi(title, channel)
        return detected != ContentCategory.NAAT &&
            detected != ContentCategory.QAWWALI &&
            !(detected == ContentCategory.SONGS &&
                !hasStrongPodcastWord(title, channel))
    }

    private fun hasStrongPodcastWord(
        title: String,
        channel: String,
    ): Boolean {
        val haystack = " ${title.lowercase()} ${channel.lowercase()} "
        return listOf("podcast", "episode", "پوڈکاسٹ").any { word ->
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
    ): Boolean {
        val key = podcastFingerprintKey(title, channel)
        if (key == "|") return false
        return skipped.any {
            podcastFingerprintKey(it.first, it.second) == key
        }
    }

    fun rankCandidates(
        candidates: List<SearchResult>,
        profile: PodcastProfile,
        excludedIds: Set<String>,
    ): List<SearchResult> {
        val topicWeights = profile.topics.toMap()
        val channelWeights = profile.channels.toMap()
        fun score(result: SearchResult): Double {
            var value = 0.0
            topicsIn("${result.title} ${result.artist}").forEach {
                value += (topicWeights[it] ?: 0.0) * 2.0
            }
            channelWeights.entries.firstOrNull {
                it.key.equals(result.artist.trim(), ignoreCase = true)
            }?.let { value += it.value * 2.0 }
            // v4.12: skipped channel/topic sinks below an
            // unknown one instead of scoring the same.
            profile.dislikedChannels.firstOrNull {
                it.first.equals(
                    result.artist.trim(), ignoreCase = true,
                )
            }?.let { value += it.second * 2.0 }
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
     */
    fun offlineFallback(
        episodes: List<PodcastHistoryItem>,
        profile: PodcastProfile,
        seenIds: Set<String>,
    ): PodcastHistoryItem? {
        val topicWeights = profile.topics.toMap()
        val channelWeights = profile.channels.toMap()
        fun score(item: PodcastHistoryItem): Double {
            var value = 0.0
            topicsIn("${item.title} ${item.channel}").forEach {
                value += (topicWeights[it] ?: 0.0) * 2.0
            }
            channelWeights.entries.firstOrNull {
                it.key.equals(item.channel.trim(), ignoreCase = true)
            }?.let { value += it.value * 2.0 }
            // v4.13: offline uses the same dislike truth
            // as online ranking.
            profile.dislikedChannels.firstOrNull {
                it.first.equals(
                    item.channel.trim(), ignoreCase = true,
                )
            }?.let { value += it.second * 2.0 }
            topicsIn("${item.title} ${item.channel}")
                .forEach { topic ->
                    profile.dislikedTopics.firstOrNull {
                        it.first == topic
                    }?.let { value += it.second * 2.0 }
                }
            val minutes = item.durationMs / 60_000.0
            value -= abs(minutes - profile.preferredMinutes) / 60.0
            return value
        }
        return episodes
            .filter { item ->
                val ratio = if (item.durationMs > 0) {
                    item.positionMs.toDouble() / item.durationMs
                } else {
                    0.0
                }
                item.id.isNotBlank() && item.id !in seenIds &&
                    !isSkippedEpisode(
                        item.title, item.channel,
                        profile.skippedEpisodes,
                    ) &&
                    !item.played && ratio < 0.2 &&
                    item.durationMs >= MIN_OFFLINE_SEC * 1000L &&
                    // v4.23: offline gate = online gate — a
                    // live stream or >6h compilation the
                    // online gate rejects never picks offline.
                    item.durationMs <= MAX_PODCAST_SEC * 1000L &&
                    LIVE_MARKERS.none { marker ->
                        marker in " ${item.title.lowercase()} " +
                            "${item.channel.lowercase()} "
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
     * Negative-memory retention (v4.15): SKIP signals are
     * the "never again" record, so LISTEN signals evict
     * first; a plain takeLast let 200 listens erase every
     * skip and the skipped episode returned. Chronology
     * of the survivors is preserved.
     */
    fun retainFeedback(
        items: List<PodcastFeedback>,
        max: Int,
    ): List<PodcastFeedback> {
        if (max <= 0) return emptyList()
        if (items.size <= max) return items
        val keep = items.withIndex().sortedWith(
            compareByDescending<IndexedValue<PodcastFeedback>> {
                it.value.action == PodcastFeedbackAction.SKIP
            }.thenByDescending { it.index },
        ).take(max).map { it.index }.toSet()
        return items.filterIndexed { i, _ -> i in keep }
    }

    /** Shown-pick memory cap (v4.16): one place only. */
    const val MAX_SEEN = 5_000

    /**
     * Append a shown pick to seen memory (v4.16). The UI
     * used to cap at 500 while the store kept 5,000, so a
     * merely-shown pick returned after 500 picks.
     */
    fun appendSeen(
        seenIds: List<String>,
        videoId: String,
    ): List<String> =
        (seenIds + videoId).filter { it.isNotBlank() }
            .distinct().takeLast(MAX_SEEN)

    fun seenIds(
        feedback: List<PodcastFeedback>,
        storedSeenIds: Collection<String>,
        todayPickId: String? = null,
    ): Set<String> = buildSet {
        addAll(storedSeenIds.filter { it.isNotBlank() })
        feedback.forEach { add(it.id) }
        todayPickId?.takeIf { it.isNotBlank() }?.let { add(it) }
    }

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
     */
    fun feedbackWith(
        existing: List<PodcastFeedback>,
        event: PodcastFeedback,
    ): List<PodcastFeedback> =
        existing.filterNot { it.id == event.id } + event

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
enum class GeminiKeyStatus { OK, INVALID, RATE_LIMITED, NETWORK, UNKNOWN }

object GeminiPodcastClient {

    const val MODEL = "gemini-2.5-flash"
    private const val BASE =
        "https://generativelanguage.googleapis.com/v1beta/models"
    private const val TIMEOUT_MS = 15_000
    private const val MAX_RESPONSE_BYTES = 128 * 1024

    fun statusForHttpCode(code: Int): GeminiKeyStatus = when (code) {
        200 -> GeminiKeyStatus.OK
        400, 401, 403 -> GeminiKeyStatus.INVALID
        429 -> GeminiKeyStatus.RATE_LIMITED
        else -> GeminiKeyStatus.UNKNOWN
    }

    /** Validate a key without spending generation quota. */
    suspend fun testKey(apiKey: String): GeminiKeyStatus =
        withContext(Dispatchers.IO) {
            val key = apiKey.trim()
            if (key.isBlank()) return@withContext GeminiKeyStatus.INVALID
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
                statusForHttpCode(connection.responseCode)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                GeminiKeyStatus.NETWORK
            } finally {
                connection?.disconnect()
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
        )?.let { PodcastAiPolicy.parseGeminiPlan(it) }

    /** Search queries per category for AI daily songs. */
    suspend fun songQueries(
        apiKey: String,
        profiles: List<AiCategoryProfile>,
        totals: AiRecordTotals? = null,
    ): Map<com.offerpk.musicdownloader.data.ContentCategory, String> =
        generateText(
            apiKey,
            AiSongsPolicy.geminiPrompt(profiles, totals),
        )
            ?.let { AiSongsPolicy.parseGeminiQueries(it) }
            .orEmpty()

    private suspend fun generateText(
        apiKey: String,
        prompt: String,
    ): String? = withContext(Dispatchers.IO) {
        val key = apiKey.trim()
        if (key.isBlank()) return@withContext null
        var connection: HttpURLConnection? = null
        try {
            val body = JSONObject()
                .put(
                    "contents",
                    JSONArray().put(
                        JSONObject().put(
                            "parts",
                            JSONArray().put(
                                JSONObject().put(
                                    "text",
                                    prompt,
                                ),
                            ),
                        ),
                    ),
                )
                .put(
                    "generationConfig",
                    JSONObject()
                        .put("temperature", 0.4)
                        .put("maxOutputTokens", 256)
                        .put("responseMimeType", "application/json"),
                )
                .toString()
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
            if (connection.responseCode != 200) {
                return@withContext null
            }
            val bytes = connection.inputStream.use { input ->
                val buffer = ByteArray(MAX_RESPONSE_BYTES + 1)
                var read = 0
                while (read < buffer.size) {
                    val n = input.read(buffer, read, buffer.size - read)
                    if (n < 0) break
                    read += n
                }
                buffer.copyOf(read)
            }
            if (bytes.size > MAX_RESPONSE_BYTES) return@withContext null
            val root = JSONObject(String(bytes, Charsets.UTF_8))
            val parts = root.optJSONArray("candidates")
                ?.optJSONObject(0)
                ?.optJSONObject("content")
                ?.optJSONArray("parts")
                ?: return@withContext null
            val text = buildString {
                for (i in 0 until parts.length()) {
                    append(parts.optJSONObject(i)?.optString("text").orEmpty())
                }
            }
            text.takeIf { it.isNotBlank() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }
}
