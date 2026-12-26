package com.offerpk.musicdownloader.ai

import com.offerpk.musicdownloader.search.SearchResult
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.ln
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
                "${it.first} (${"%.1f".format(it.second)})"
            }.ifBlank { "unknown yet" },
        )
        append(". Favourite channels: ")
        append(
            channels.take(4).joinToString(", ") { it.first }
                .ifBlank { "unknown yet" },
        )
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

    private val TOPIC_KEYWORDS: Map<String, List<String>> = mapOf(
        "business" to listOf(
            "business", "entrepreneur", "startup", "marketing",
            "karobar", "tijarat", "sales", "brand", "ceo",
            "founder", "company",
        ),
        "money" to listOf(
            "money", "finance", "invest", "stock", "crypto",
            "paisa", "investment", "economy", "trading",
        ),
        "technology" to listOf(
            "technology", "tech", "ai", "artificial intelligence",
            "software", "computer", "internet", "mobile",
        ),
        "history" to listOf(
            "history", "tareekh", "historical", "empire",
            "war", "ancient", "mughal",
        ),
        "health" to listOf(
            "health", "fitness", "doctor", "sehat", "diet",
            "exercise", "mental health", "psychology",
        ),
        "sports" to listOf(
            "cricket", "football", "sports", "khel", "match",
            "player", "olympic",
        ),
        "science" to listOf(
            "science", "space", "physics", "universe",
            "discovery", "research",
        ),
        "education" to listOf(
            "education", "learn", "study", "taleem", "school",
            "university", "exam", "language",
        ),
        "motivation" to listOf(
            "motivation", "success", "habits", "self improvement",
            "kamyabi", "mindset", "discipline",
        ),
        "news" to listOf(
            "news", "khabar", "politics", "siyasat", "current affairs",
        ),
        "comedy" to listOf(
            "comedy", "funny", "mazah", "standup", "humour", "humor",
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
            "guftagu", "baat cheet",
        ),
    )

    fun topicsIn(text: String): List<String> {
        val lower = " ${text.lowercase()} "
        return TOPIC_KEYWORDS.filterValues { words ->
            words.any { word ->
                if (word.contains(' ')) {
                    word in lower
                } else {
                    Regex("""(?<![a-z])${Regex.escape(word)}(?![a-z])""")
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
     * Rank real search results. Already-heard, skipped and
     * already-recommended ids never come back; very short
     * clips sink below real podcast-length episodes.
     */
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
            val minutes = result.durationSec / 60.0
            value += when {
                result.durationSec <= 0L -> 0.0
                minutes < 8 -> -8.0
                minutes < 15 -> -2.0
                minutes in 15.0..180.0 -> 4.0
                else -> 1.0
            }
            if (result.durationSec > 0) {
                value -= abs(minutes - profile.preferredMinutes) / 60.0
            }
            result.viewCount?.takeIf { it > 0 }?.let {
                value += ln(it.toDouble()) / 10.0
            }
            if ("podcast" in result.title.lowercase() ||
                "podcast" in result.artist.lowercase()
            ) {
                value += 2.0
            }
            return value
        }
        return candidates
            .filter { it.videoId.isNotBlank() && it.videoId !in excludedIds }
            .distinctBy { it.videoId }
            .sortedByDescending { score(it) }
    }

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
        val reason = obj.optString("reason").trim()
            .replace(Regex("""https?://\S+"""), "")
            .take(180)
            .trim()
        return GeminiPodcastPlan(query, reason)
    }

    fun geminiPrompt(profile: PodcastProfile, urdu: Boolean): String =
        """
        You help choose ONE podcast episode for a listener.
        Listener profile (aggregate only): ${profile.summaryForGemini()}
        Reply with JSON only, no markdown:
        {"query":"<YouTube search query, max 8 words, must include the word podcast>","reason":"<one short sentence in ${if (urdu) "Urdu script" else "English"} saying why this fits the listener>"}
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
                    // Header only — a key in the URL would land in logs.
                    setRequestProperty("x-goog-api-key", key)
                }
                statusForHttpCode(connection.responseCode)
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
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }
}
