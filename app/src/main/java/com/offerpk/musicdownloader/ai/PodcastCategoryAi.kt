package com.offerpk.musicdownloader.ai

import com.offerpk.musicdownloader.download.PodcastCategory
import com.offerpk.musicdownloader.download.PodcastCategorySource
import com.offerpk.musicdownloader.download.PodcastEpisode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Gemini podcast-category classify (v4.46, Core 5/6).
 *
 * Chief's order: episodes are classified into Music /
 * Podcast / ISP / Business / News / Others on the phone
 * with the user's OWN Gemini key ([GeminiKeyStore]).
 *
 * Privacy boundary, enforced by construction:
 * - The only thing that can leave the phone is an
 *   episode's title + show name, carried in
 *   [PodcastCategoryAiItem], which has no other field.
 *   Taste, listening history, category interest, URLs,
 *   video ids and playback position have no way into
 *   the payload, and links pasted inside a title/show
 *   are stripped before the prompt is built.
 * - The key is read through [GeminiKeyStore] only, at
 *   call time, and is never logged, printed, stored
 *   anywhere else, or put in a status/error.
 * - Categories are podcast-internal: a MUSIC episode
 *   stays a podcast and never mixes into Songs / Naat /
 *   Qawwali playback.
 *
 * Truth boundary: no key, a network failure, a 429, or
 * a malformed Gemini answer keeps the local category
 * exactly as it was and reports a plain status — never
 * a silent failure, never a guessed category. A MANUAL
 * category is the user's own choice and is never
 * overwritten, even if it was set while the network
 * call was in flight.
 */

/**
 * The whole Gemini payload per episode: title + show.
 * Nothing else exists on this type, so nothing else
 * can be sent.
 */
data class PodcastCategoryAiItem(
    val title: String,
    val show: String,
)

/** Why a classify run did not finish (status only). */
enum class PodcastCategoryClassifyFailure {
    NETWORK,
    INVALID_KEY,
    RATE_LIMITED,
    MODEL_NOT_FOUND,
    INVALID_RESPONSE,
    WAITING_WIFI,
    AUTO_OFF,
}

/**
 * Classify status for the UI (Core 6): idle, no key,
 * running, done with the applied count, or failed with
 * a reason code the UI turns into a salees line plus a
 * retry button. Never carries the key or episode data.
 */
sealed interface PodcastCategoryClassifyStatus {
    data object Idle : PodcastCategoryClassifyStatus
    data object NoKey : PodcastCategoryClassifyStatus
    data object Running : PodcastCategoryClassifyStatus
    data class Done(val count: Int) :
        PodcastCategoryClassifyStatus
    data class Failed(
        val reason: PodcastCategoryClassifyFailure,
    ) : PodcastCategoryClassifyStatus
}

/** Auto-classify verdict for one episodes emission. */
enum class PodcastCategoryAutoDecision {
    RUN,
    NO_KEY,
    NOTHING_TO_DO,
    ALREADY_RUNNING,
    BACKOFF,
    COOLDOWN,
    ALREADY_ATTEMPTED,
    NETWORK_GATED,
}

object PodcastCategoryAiPolicy {

    /** Episodes per Gemini call; backlog drains in batches. */
    const val MAX_BATCH = 20

    const val MAX_TITLE_CHARS = 160
    const val MAX_SHOW_CHARS = 120

    /**
     * After a failed auto attempt, automatic retries
     * rest this long (manual retry is always allowed).
     * New episodes arriving inside the window wait with
     * it, so a dead network can never retry-storm the
     * user's own key quota.
     */
    const val FAILURE_COOLDOWN_MS = 30L * 60L * 1000L

    /**
     * One title/show field made safe to send: links,
     * control and bidi characters stripped, whitespace
     * collapsed, length capped. A crafted title cannot
     * smuggle a URL or instruction-shaped control text
     * into the prompt.
     */
    fun cleanField(raw: String, maxChars: Int): String =
        raw.replace(Regex("""https?://\S+"""), " ")
            .replace(Regex("""www\.\S+"""), " ")
            .map { ch ->
                if (ch.code < 32 || ch.code == 127 ||
                    ch.code in 0x200B..0x200F ||
                    ch.code == 0xFEFF ||
                    ch.code in 0x202A..0x202E ||
                    ch.code in 0x2066..0x2069
                ) {
                    ' '
                } else {
                    ch
                }
            }
            .joinToString("")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .take(maxChars.coerceAtLeast(0))
            .trim()

    /** Title + show only — the episode's other fields stay. */
    fun itemFor(episode: PodcastEpisode): PodcastCategoryAiItem =
        PodcastCategoryAiItem(
            title = cleanField(episode.title, MAX_TITLE_CHARS),
            show = cleanField(episode.show, MAX_SHOW_CHARS),
        )

    /**
     * The exact prompt sent to Gemini. Built only from
     * [PodcastCategoryAiItem]s (title + show), so the
     * payload test can prove no URL/id/interest/history
     * string is present.
     */
    fun buildPrompt(items: List<PodcastCategoryAiItem>): String {
        val array = JSONArray()
        items.forEachIndexed { index, item ->
            array.put(
                JSONObject()
                    .put("index", index)
                    .put(
                        "title",
                        cleanField(item.title, MAX_TITLE_CHARS),
                    )
                    .put(
                        "show",
                        cleanField(item.show, MAX_SHOW_CHARS),
                    ),
            )
        }
        return """
            Classify each podcast episode below into exactly one category, judging only by its title and show name.
            Categories:
            MUSIC - music, songs, singers, albums or instruments are the main topic.
            PODCAST - a general talk, interview or story podcast that fits no other category here.
            ISP - internet service provider work: fiber, router, OLT, MikroTik, bandwidth, internet billing or network installation.
            BUSINESS - business, startup, marketing, trade, money or company topics.
            NEWS - news, politics or current affairs.
            OTHERS - none of the above.
            Reply with a JSON array only, no markdown and no explanation, one object per episode:
            [{"index":0,"category":"ISP"}]
            Copy each index exactly. Category must be exactly one of MUSIC, PODCAST, ISP, BUSINESS, NEWS, OTHERS.
            Episodes: $array
            """.trimIndent()
    }

    /**
     * Strict parse of Gemini's answer. Anything that is
     * not a JSON array of {"index":Int,"category":EXACT}
     * objects is dropped per-episode: an invalid,
     * missing, duplicated or out-of-range entry simply
     * keeps that episode's local category. Never throws,
     * never guesses, never invents a category.
     */
    fun parseResults(
        text: String,
        batchSize: Int,
    ): Map<Int, PodcastCategory> {
        if (batchSize <= 0) return emptyMap()
        val start = text.indexOf('[')
        val end = text.lastIndexOf(']')
        if (start < 0 || end <= start) return emptyMap()
        val array = runCatching {
            JSONArray(text.substring(start, end + 1))
        }.getOrNull() ?: return emptyMap()
        val found = mutableMapOf<Int, PodcastCategory>()
        val ambiguous = mutableSetOf<Int>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            // Exactly the two contract keys; extra or
            // missing keys make the entry untrusted.
            val keys = obj.keys().asSequence().toSet()
            if (keys != setOf("index", "category")) continue
            val rawIndex = obj.opt("index") as? Number
                ?: continue
            val indexDouble = rawIndex.toDouble()
            if (indexDouble % 1.0 != 0.0) continue
            val index = indexDouble.toInt()
            if (index !in 0 until batchSize) continue
            val rawCategory = obj.opt("category") as? String
                ?: continue
            val category = PodcastCategory.entries
                .firstOrNull { it.name == rawCategory.trim() }
                ?: continue
            if (index in found) {
                // Two answers for one episode: neither
                // is trusted, local category stands.
                ambiguous += index
                found.remove(index)
            } else if (index !in ambiguous) {
                found[index] = category
            }
        }
        return found.toSortedMap()
    }

    /**
     * May Gemini classify this episode? Only unclassified
     * or local-only rows. MANUAL (the user's choice) and
     * GEMINI (already answered) are never re-asked, which
     * is also what stops the auto trigger looping.
     */
    fun isEligible(episode: PodcastEpisode): Boolean =
        (episode.categorySource == PodcastCategorySource.NONE ||
            episode.categorySource == PodcastCategorySource.LOCAL) &&
            (episode.title.isNotBlank() ||
                episode.show.isNotBlank())

    /**
     * Next batch, newest first, at most [MAX_BATCH].
     * A larger backlog drains batch by batch as each
     * applied batch makes room for the next trigger.
     */
    fun selectBatch(
        episodes: List<PodcastEpisode>,
        limit: Int = MAX_BATCH,
    ): List<PodcastEpisode> =
        episodes.filter { isEligible(it) }
            .sortedWith(
                compareByDescending<PodcastEpisode> {
                    it.addedAtMs
                }.thenBy { it.id },
            )
            .take(limit.coerceIn(1, MAX_BATCH))

    /**
     * Apply parsed results onto the CURRENT episode
     * list. [batchIds] is the batch order the indices
     * refer to. An episode whose source became MANUAL
     * while the call was in flight keeps the user's
     * category; unknown ids are ignored. Returns the
     * new list and how many episodes actually changed
     * to source=GEMINI. Nothing is ever deleted.
     */
    fun applyResults(
        episodes: List<PodcastEpisode>,
        batchIds: List<String>,
        results: Map<Int, PodcastCategory>,
    ): Pair<List<PodcastEpisode>, Int> {
        if (results.isEmpty() || batchIds.isEmpty()) {
            return episodes to 0
        }
        val byId = mutableMapOf<String, PodcastCategory>()
        results.forEach { (index, category) ->
            batchIds.getOrNull(index)?.let { id ->
                byId[id] = category
            }
        }
        var applied = 0
        val next = episodes.map { episode ->
            val category = byId[episode.id]
            if (category == null ||
                episode.categorySource ==
                PodcastCategorySource.MANUAL
            ) {
                episode
            } else {
                applied++
                episode.copy(
                    category = category,
                    categorySource = PodcastCategorySource.GEMINI,
                )
            }
        }
        return next to applied
    }

    /** Map the shared Gemini outcome to a status reason. */
    fun failureForOutcome(
        outcome: GeminiGenerateOutcome?,
    ): PodcastCategoryClassifyFailure = when (outcome) {
        GeminiGenerateOutcome.INVALID_KEY ->
            PodcastCategoryClassifyFailure.INVALID_KEY
        GeminiGenerateOutcome.RATE_LIMITED,
        GeminiGenerateOutcome.BACKOFF,
        -> PodcastCategoryClassifyFailure.RATE_LIMITED
        GeminiGenerateOutcome.MODEL_NOT_FOUND ->
            PodcastCategoryClassifyFailure.MODEL_NOT_FOUND
        GeminiGenerateOutcome.EMPTY,
        GeminiGenerateOutcome.OK,
        null,
        -> PodcastCategoryClassifyFailure.INVALID_RESPONSE
        GeminiGenerateOutcome.NETWORK,
        GeminiGenerateOutcome.DEADLINE,
        -> PodcastCategoryClassifyFailure.NETWORK
    }

    /**
     * Bounded auto trigger (pure): run only when a key
     * is present, the network policy allows automatic
     * traffic, the shared 429 backoff is over, the
     * failure cooldown has passed, and there is an
     * eligible episode Gemini has not already been
     * asked about. Partial answers and failures mark
     * their batch attempted, so the same rows can never
     * loop; genuinely new episodes (or a manual retry)
     * are what ask again.
     */
    fun autoDecision(
        eligibleIds: List<String>,
        attemptedIds: Set<String>,
        hasKey: Boolean,
        running: Boolean,
        networkAllowed: Boolean,
        backoffUntilMs: Long,
        lastFailureAtMs: Long,
        nowMs: Long,
    ): PodcastCategoryAutoDecision = when {
        running ->
            PodcastCategoryAutoDecision.ALREADY_RUNNING
        eligibleIds.isEmpty() ->
            PodcastCategoryAutoDecision.NOTHING_TO_DO
        !hasKey -> PodcastCategoryAutoDecision.NO_KEY
        GeminiGeneratePolicy.inBackoff(backoffUntilMs, nowMs) ->
            PodcastCategoryAutoDecision.BACKOFF
        !networkAllowed ->
            PodcastCategoryAutoDecision.NETWORK_GATED
        lastFailureAtMs > 0L &&
            nowMs - lastFailureAtMs < FAILURE_COOLDOWN_MS ->
            PodcastCategoryAutoDecision.COOLDOWN
        eligibleIds.all { it in attemptedIds } &&
            lastFailureAtMs == 0L ->
            PodcastCategoryAutoDecision.ALREADY_ATTEMPTED
        else -> PodcastCategoryAutoDecision.RUN
    }
}

/**
 * One classify run. [readKey] is [GeminiKeyStore.read]
 * in the app — the key exists only for the call and is
 * never logged or stored by this service. [generate]
 * is [GeminiPodcastClient.classifyCategories], which
 * shares the single-flight gate and 429 backoff with
 * every other Gemini call on the user's key.
 */
class PodcastCategoryAiService(
    private val readKey: () -> String?,
    private val generate: suspend (String, String) -> String?,
    private val lastOutcome: () -> GeminiGenerateOutcome?,
) {

    /** Single-flight: one classify run at a time. */
    private val gate = Mutex()

    val isRunning: Boolean get() = gate.isLocked

    sealed interface Result {
        /** No usable key saved; local category stands. */
        data object NoKey : Result

        /** A run is already in flight; nothing queued. */
        data object AlreadyRunning : Result

        /** Parsed answers by batch index (never empty). */
        data class Answered(
            val results: Map<Int, PodcastCategory>,
        ) : Result

        /** Failed with a reason; local category stands. */
        data class Failed(
            val reason: PodcastCategoryClassifyFailure,
        ) : Result
    }

    suspend fun classify(
        batch: List<PodcastEpisode>,
    ): Result {
        if (batch.isEmpty()) {
            return Result.Failed(
                PodcastCategoryClassifyFailure.INVALID_RESPONSE,
            )
        }
        if (!gate.tryLock()) return Result.AlreadyRunning
        try {
            val key = withContext(Dispatchers.IO) {
                readKey()
            }?.trim()
            if (key.isNullOrBlank()) return Result.NoKey
            val prompt = PodcastCategoryAiPolicy.buildPrompt(
                batch.map {
                    PodcastCategoryAiPolicy.itemFor(it)
                },
            )
            val text = generate(key, prompt)
                ?: return Result.Failed(
                    PodcastCategoryAiPolicy.failureForOutcome(
                        lastOutcome(),
                    ),
                )
            val results = PodcastCategoryAiPolicy
                .parseResults(text, batch.size)
            return if (results.isEmpty()) {
                Result.Failed(
                    PodcastCategoryClassifyFailure
                        .INVALID_RESPONSE,
                )
            } else {
                Result.Answered(results)
            }
        } catch (e: CancellationException) {
            // Cancellation is the caller's decision, not
            // a classify failure; it always propagates.
            throw e
        } finally {
            gate.unlock()
        }
    }
}
