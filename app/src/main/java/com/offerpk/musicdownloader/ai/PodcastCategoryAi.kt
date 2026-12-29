package com.offerpk.musicdownloader.ai

import com.offerpk.musicdownloader.download.PodcastCategory
import com.offerpk.musicdownloader.download.PodcastCategoryClassifier
import com.offerpk.musicdownloader.download.PodcastCategoryInherit
import com.offerpk.musicdownloader.download.PodcastCategorySource
import com.offerpk.musicdownloader.download.PodcastEpisode
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Gemini podcast-category classify (v4.46, Core 5/6;
 * v4.47 slice B asal gaps Core 4/5/6/7/10b).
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
 *   the payload, and links / emails / phone numbers /
 *   bare domains / token-shaped strings pasted inside
 *   a title/show are scrubbed before the prompt is
 *   built (v4.47 Core 10b).
 * - The key is read through [GeminiKeyStore] only, at
 *   call time, and is never logged, printed, stored
 *   anywhere else, or put in a status/error.
 * - Categories are podcast-internal: a MUSIC episode
 *   stays a podcast and never mixes into Songs / Naat /
 *   Qawwali playback.
 * - The attempted/cooldown ledger (v4.47 Core 4) is
 *   phone-only in noBackupFilesDir and stores only a
 *   one-way title+show fingerprint, the attempt time
 *   and a failure count — never the title itself, the
 *   key, interest or listening history. It is outside
 *   Android cloud backup, device transfer and the
 *   app's own JSON backup by construction.
 *
 * Truth boundary: no key, a network failure, a 429, or
 * a malformed Gemini answer keeps the local category
 * exactly as it was and reports a plain status — never
 * a silent failure, never a guessed category. A MANUAL
 * category is the user's own choice and is never
 * overwritten, even if it was set while the network
 * call was in flight; a GEMINI category is likewise
 * never overwritten, and a Gemini answer is applied
 * only when the episode's title+show fingerprint
 * still matches the fingerprint that was sent, so an
 * in-flight title change can never receive the old
 * title's answer (v4.47 Core 5).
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

/**
 * Why a classify run did not finish (status only).
 * Every cause keeps its own value (v4.47 Core 6) so
 * the UI can show its own salees line for each —
 * causes are never collapsed into one another.
 */
enum class PodcastCategoryClassifyFailure {
    NETWORK,
    INVALID_KEY,
    RATE_LIMITED,
    MODEL_NOT_FOUND,
    INVALID_RESPONSE,
    WAITING_WIFI,
    AUTO_OFF,
    UNKNOWN,
}

/**
 * Classify status for the UI (Core 6): idle, no key,
 * running with the real done/total of this run, done
 * with the applied count and how many eligible
 * episodes remain, nothing-left as its own state
 * (a manual tap that found nothing to classify is
 * not a fake "done 0"), or failed with a reason code
 * the UI turns into a salees line plus a retry
 * button. Never carries the key or episode data.
 */
sealed interface PodcastCategoryClassifyStatus {
    data object Idle : PodcastCategoryClassifyStatus
    data object NoKey : PodcastCategoryClassifyStatus
    data class Running(
        val done: Int,
        val total: Int,
    ) : PodcastCategoryClassifyStatus
    data class Done(
        val count: Int,
        val remaining: Int,
    ) : PodcastCategoryClassifyStatus
    data object NothingLeft : PodcastCategoryClassifyStatus
    data class Failed(
        val reason: PodcastCategoryClassifyFailure,
        val remaining: Int = 0,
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

/**
 * One batch row as sent to Gemini: the episode id and
 * the title+show fingerprint at send time. The answer
 * is applied only if the fingerprint still matches
 * when it comes back.
 */
data class PodcastClassifyBatchItem(
    val episodeId: String,
    val fingerprint: String,
)

/**
 * One attempted-classify ledger row (v4.47 Core 4):
 * fingerprint + when Gemini was last asked about it +
 * how many automatic attempts failed + whether a
 * batch containing it was ever answered. No title,
 * no show, no key, no interest, no history — the
 * fingerprint is a one-way hash.
 */
data class PodcastClassifyAttempt(
    val fingerprint: String,
    val attemptedAtMs: Long,
    val autoFailures: Int = 0,
    val answered: Boolean = false,
) {
    /**
     * Automatic classify will not ask about this
     * fingerprint again: either a batch containing it
     * was answered, or the automatic-retry cap is
     * reached. A manual retry is always allowed and
     * ignores this entirely.
     */
    val autoExhausted: Boolean
        get() = answered ||
            autoFailures >=
            PodcastCategoryAiPolicy.MAX_AUTO_ATTEMPTS
}

/**
 * The whole persisted ledger: attempts by fingerprint
 * plus the last failure time that drives the auto
 * cooldown across a cold start, so restarting the app
 * can never re-spend the user's key quota on rows
 * Gemini was already asked about.
 */
data class PodcastClassifyLedger(
    val attempts: Map<String, PodcastClassifyAttempt> =
        emptyMap(),
    val lastFailureAtMs: Long = 0L,
)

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
     * Automatic attempts per title+show fingerprint
     * before auto classify gives up on it (v4.47
     * Core 4). The manual retry tap is never capped.
     */
    const val MAX_AUTO_ATTEMPTS = 3

    /** Ledger bound: oldest attempts prune past this. */
    const val MAX_LEDGER_ENTRIES = 500

    // ---- Sensitive scrub (v4.47 Core 10b) ----
    // A title/show is user-visible text that can carry
    // pasted secrets. Each shape below is removed
    // before anything leaves the phone; an ordinary
    // title (years, episode numbers, "100 Mbps",
    // prices, Urdu words) passes through unchanged.

    /** JWT: three base64url segments, header first. */
    private val JWT_SHAPE = Regex(
        """eyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}""" +
            """\.[A-Za-z0-9_-]{8,}""",
    )

    private val EMAIL_SHAPE = Regex(
        """[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}""",
    )

    /**
     * Bare domain with a known TLD, optional path:
     * "example.com", "shahdara.pk/offer". A dotted
     * word without a known TLD ("v4.46", "Mr. Khan",
     * "3.5") is ordinary title text and stays.
     */
    private val BARE_DOMAIN = Regex(
        """(?i)\b(?:[a-z0-9-]+\.)+(?:com|net|org|io|pk|""" +
            """co|info|xyz|online|site|app|dev|me|tv|gg|""" +
            """link|click|top|biz|edu|gov|uk|us|in|ae|sa|""" +
            """fm|live|store|shop|tech|pro|vip|fun|one|""" +
            """club|world|today|news|media|digital|host|""" +
            """cloud|systems|network|services|solutions)""" +
            """(?:/\S*)?""",
    )

    /** Multi-dot host with any TLD: "a.b.examplezz". */
    private val MULTI_DOT_DOMAIN = Regex(
        """(?i)\b[a-z0-9-]+(?:\.[a-z0-9-]+)+\.[a-z]{2,}""" +
            """(?:/\S*)?""",
    )

    /**
     * Phone shapes: international "+92 3xx xxxxxxx",
     * Pakistani mobile "03xx-xxxxxxx" / "03xxxxxxxxx",
     * CNIC "35202-1234567-1", and any bare digit run
     * of 11+ (a phone/CNIC without separators). Short
     * numbers — years, episode numbers, Mbps, prices —
     * never match.
     */
    private val PHONE_SHAPES = listOf(
        Regex(
            """\+\d{1,3}[\s\-]?\(?\d{2,4}\)?[\s\-]?""" +
                """\d{3,4}[\s\-]?\d{3,4}\b""",
        ),
        Regex("""\b\d{5}-\d{7}-\d\b"""),
        Regex("""\b0\d{3}[\s\-]?\d{7}\b"""),
        Regex("""\b\d{11,}\b"""),
    )

    /**
     * Token shapes: known key prefixes and any long
     * unbroken key/hash-shaped run. Ordinary words
     * (well under 32 chars) are untouched.
     */
    private val TOKEN_SHAPES = listOf(
        Regex("""AIza[0-9A-Za-z_\-]{20,}"""),
        Regex("""sk-[A-Za-z0-9_\-]{16,}"""),
        Regex("""gh[pousr]_[A-Za-z0-9]{20,}"""),
        Regex("""xox[baprs]-[A-Za-z0-9\-]{10,}"""),
        Regex("""[A-Za-z0-9_\-]{32,}"""),
    )

    /**
     * One title/show field made safe to send: links,
     * emails, phone numbers, bare domains and
     * token-shaped strings scrubbed (Core 10b),
     * control and bidi characters stripped, whitespace
     * collapsed, length capped. A crafted title cannot
     * smuggle a URL, a contact detail or a secret into
     * the prompt; an ordinary title is unchanged.
     */
    fun cleanField(raw: String, maxChars: Int): String {
        var text = raw
            .replace(JWT_SHAPE, " ")
            .replace(EMAIL_SHAPE, " ")
            .replace(Regex("""https?://\S+"""), " ")
            .replace(Regex("""www\.\S+"""), " ")
            .replace(BARE_DOMAIN, " ")
            .replace(MULTI_DOT_DOMAIN, " ")
        for (shape in PHONE_SHAPES) {
            text = text.replace(shape, " ")
        }
        for (shape in TOKEN_SHAPES) {
            text = text.replace(shape, " ")
        }
        return text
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
    }

    /** Title + show only — the episode's other fields stay. */
    fun itemFor(episode: PodcastEpisode): PodcastCategoryAiItem =
        PodcastCategoryAiItem(
            title = cleanField(episode.title, MAX_TITLE_CHARS),
            show = cleanField(episode.show, MAX_SHOW_CHARS),
        )

    /**
     * One-way fingerprint of the scrubbed title+show
     * exactly as Gemini would see them (v4.47 Core
     * 4/5): SHA-256, first 128 bits as hex. Case and
     * spacing changes keep the fingerprint; a real
     * title/show change changes it, which is what
     * re-opens auto classify and blocks a stale
     * in-flight answer. The title itself is never
     * stored in the ledger.
     */
    fun fingerprint(title: String, show: String): String {
        val material = cleanField(title, MAX_TITLE_CHARS)
            .lowercase(Locale.ROOT) + "\n" +
            cleanField(show, MAX_SHOW_CHARS)
                .lowercase(Locale.ROOT)
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(material.toByteArray(Charsets.UTF_8))
        return digest.take(16).joinToString("") {
            "%02x".format(it)
        }
    }

    /** [fingerprint] of an episode's current title+show. */
    fun fingerprintOf(episode: PodcastEpisode): String =
        fingerprint(episode.title, episode.show)

    /** Batch rows with send-time fingerprints, in order. */
    fun batchItems(
        batch: List<PodcastEpisode>,
    ): List<PodcastClassifyBatchItem> = batch.map {
        PodcastClassifyBatchItem(it.id, fingerprintOf(it))
    }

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
     * list (v4.47 Core 5 fingerprint guard). [batch]
     * is the batch order the indices refer to, with
     * the send-time fingerprint of each row. An answer
     * lands only when the episode is still
     * NONE/LOCAL (MANUAL and GEMINI are never
     * overwritten, even if set while the call was in
     * flight) AND its current title+show fingerprint
     * still equals the sent one — a title changed
     * in flight keeps its local category and becomes
     * eligible again under the new fingerprint.
     * Unknown ids are ignored. Returns the new list
     * and how many episodes actually changed to
     * source=GEMINI. Nothing is ever deleted.
     */
    fun applyResultsGuarded(
        episodes: List<PodcastEpisode>,
        batch: List<PodcastClassifyBatchItem>,
        results: Map<Int, PodcastCategory>,
    ): Pair<List<PodcastEpisode>, Int> {
        if (results.isEmpty() || batch.isEmpty()) {
            return episodes to 0
        }
        val byId = mutableMapOf<String, PodcastCategory>()
        val sentFingerprint = mutableMapOf<String, String>()
        results.forEach { (index, category) ->
            batch.getOrNull(index)?.let { item ->
                byId[item.episodeId] = category
                sentFingerprint[item.episodeId] =
                    item.fingerprint
            }
        }
        var applied = 0
        val next = episodes.map { episode ->
            val category = byId[episode.id]
            if (category == null ||
                episode.categorySource ==
                PodcastCategorySource.MANUAL ||
                episode.categorySource ==
                PodcastCategorySource.GEMINI ||
                fingerprintOf(episode) !=
                sentFingerprint[episode.id]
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

    /**
     * Legacy id-only apply (v4.46 signature, kept for
     * compatibility): same MANUAL/GEMINI protection,
     * but without send-time fingerprints there is no
     * in-flight title guard — new callers use the
     * [applyResultsGuarded].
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
                PodcastCategorySource.MANUAL ||
                episode.categorySource ==
                PodcastCategorySource.GEMINI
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

    /**
     * Category refresh on an episode upsert (v4.47
     * Core 5): [before] is the row before the refresh
     * (null for a brand-new episode), [after] the
     * merged row, [allAfter] the whole list after the
     * upsert (for the show-inherit suggestion).
     *
     * - MANUAL/GEMINI rows are returned untouched,
     *   whatever the title did.
     * - A LOCAL row whose title+show fingerprint
     *   changed is reclassified locally from the new
     *   title+show at once (and its new fingerprint
     *   is auto-eligible again); a title/show blanked
     *   out returns to unclassified rather than
     *   keeping a guess about text that is gone.
     * - The show-inherit suggestion (strict majority
     *   of the show's categorized episodes) is wired
     *   as a suggestion only: it may set a NONE/LOCAL
     *   row when the episode is new, its fingerprint
     *   changed, or it has no category yet — never
     *   over MANUAL/GEMINI, and Gemini can still
     *   refine it later because the source stays
     *   LOCAL.
     */
    fun refreshCategoryOnUpsert(
        before: PodcastEpisode?,
        after: PodcastEpisode,
        allAfter: List<PodcastEpisode>,
    ): PodcastEpisode {
        if (after.categorySource ==
            PodcastCategorySource.MANUAL ||
            after.categorySource ==
            PodcastCategorySource.GEMINI
        ) {
            return after
        }
        val fingerprintChanged = before != null &&
            fingerprintOf(before) != fingerprintOf(after)
        var result = after
        if (fingerprintChanged &&
            after.categorySource ==
            PodcastCategorySource.LOCAL
        ) {
            result = if (after.title.isBlank() &&
                after.show.isBlank()
            ) {
                after.copy(
                    category = null,
                    categorySource =
                    PodcastCategorySource.NONE,
                )
            } else {
                after.copy(
                    category = PodcastCategoryClassifier
                        .classify(after.title, after.show),
                    categorySource =
                    PodcastCategorySource.LOCAL,
                )
            }
        }
        val inheritApplies = before == null ||
            fingerprintChanged || result.category == null
        if (inheritApplies) {
            val suggested = PodcastCategoryInherit
                .suggestedFor(result, allAfter)
            if (suggested != null &&
                suggested != result.category
            ) {
                result = result.copy(
                    category = suggested,
                    categorySource =
                    PodcastCategorySource.LOCAL,
                )
            }
        }
        return result
    }

    /**
     * Back to Auto (v4.47 Core 7 engine): the user's
     * MANUAL pick is released and the episode returns
     * to the automatic path — local keyword classify,
     * then the show-inherit suggestion, source LOCAL
     * (or NONE when there is no title/show yet), so
     * Gemini classify is eligible again. Only the
     * category fields move; nothing is deleted, and
     * calling this after a same-category tap works
     * exactly the same — a tap never locks the row.
     */
    fun autoCategoryFor(
        episode: PodcastEpisode,
        episodes: List<PodcastEpisode>,
    ): PodcastEpisode {
        val base = if (episode.title.isBlank() &&
            episode.show.isBlank()
        ) {
            episode.copy(
                category = null,
                categorySource = PodcastCategorySource.NONE,
            )
        } else {
            episode.copy(
                category = PodcastCategoryClassifier
                    .classify(episode.title, episode.show),
                categorySource = PodcastCategorySource.LOCAL,
            )
        }
        val suggested = PodcastCategoryInherit
            .suggestedFor(base, episodes)
        return if (suggested != null &&
            suggested != base.category
        ) {
            base.copy(
                category = suggested,
                categorySource = PodcastCategorySource.LOCAL,
            )
        } else {
            base
        }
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
     * Bounded auto trigger (pure, v4.46 id-based form
     * kept for compatibility): run only when a key is
     * present, the network policy allows automatic
     * traffic, the shared 429 backoff is over, the
     * failure cooldown has passed, and there is an
     * eligible episode Gemini has not already been
     * asked about. Partial answers and failures mark
     * their batch attempted, so the same rows can never
     * loop; genuinely new episodes (or a manual retry)
     * are what ask again. New callers use
     * [autoDecisionForFingerprints] with the persisted
     * ledger.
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

    /**
     * Bounded auto trigger over the persisted ledger
     * (v4.47 Core 4): same gates as [autoDecision],
     * but "already attempted" is per title+show
     * fingerprint and survives a cold start — a
     * fingerprint whose batch was answered, or whose
     * automatic failures reached [MAX_AUTO_ATTEMPTS],
     * is never auto-asked again; a failed fingerprint
     * under the cap retries only after the persisted
     * cooldown. A changed title is a new fingerprint
     * and asks again. Manual retry ignores all of it.
     */
    fun autoDecisionForFingerprints(
        eligibleFingerprints: List<String>,
        ledger: PodcastClassifyLedger,
        hasKey: Boolean,
        running: Boolean,
        networkAllowed: Boolean,
        backoffUntilMs: Long,
        nowMs: Long,
    ): PodcastCategoryAutoDecision = when {
        running ->
            PodcastCategoryAutoDecision.ALREADY_RUNNING
        eligibleFingerprints.isEmpty() ->
            PodcastCategoryAutoDecision.NOTHING_TO_DO
        !hasKey -> PodcastCategoryAutoDecision.NO_KEY
        GeminiGeneratePolicy.inBackoff(backoffUntilMs, nowMs) ->
            PodcastCategoryAutoDecision.BACKOFF
        !networkAllowed ->
            PodcastCategoryAutoDecision.NETWORK_GATED
        ledger.lastFailureAtMs > 0L &&
            nowMs - ledger.lastFailureAtMs <
            FAILURE_COOLDOWN_MS ->
            PodcastCategoryAutoDecision.COOLDOWN
        eligibleFingerprints.all { fingerprint ->
            ledger.attempts[fingerprint]?.autoExhausted ==
                true
        } ->
            PodcastCategoryAutoDecision.ALREADY_ATTEMPTED
        else -> PodcastCategoryAutoDecision.RUN
    }

    /**
     * Record an answered batch in the ledger: every
     * sent fingerprint was asked and the batch was
     * answered, so auto classify never re-asks those
     * fingerprints (rows Gemini omitted keep their
     * local category; a manual tap can still ask).
     * Failure counts reset — the key/network path
     * demonstrably works. Bounded + pruned.
     */
    fun ledgerAfterAnswered(
        ledger: PodcastClassifyLedger,
        fingerprints: Collection<String>,
        nowMs: Long,
    ): PodcastClassifyLedger {
        if (fingerprints.isEmpty()) return ledger
        val attempts = ledger.attempts.toMutableMap()
        for (fingerprint in fingerprints) {
            attempts[fingerprint] = PodcastClassifyAttempt(
                fingerprint = fingerprint,
                attemptedAtMs = nowMs,
                autoFailures = 0,
                answered = true,
            )
        }
        return PodcastClassifyLedger(
            attempts = pruneAttempts(attempts),
            lastFailureAtMs = 0L,
        )
    }

    /**
     * Record a failed batch in the ledger: each sent
     * fingerprint gains one automatic failure (the
     * retry cap is [MAX_AUTO_ATTEMPTS]) and the
     * failure time persists, so the cooldown holds
     * across a cold start. An already-answered
     * fingerprint stays answered — a later manual
     * failure must not un-answer it for auto.
     */
    fun ledgerAfterFailed(
        ledger: PodcastClassifyLedger,
        fingerprints: Collection<String>,
        nowMs: Long,
    ): PodcastClassifyLedger {
        if (fingerprints.isEmpty()) return ledger
        val attempts = ledger.attempts.toMutableMap()
        for (fingerprint in fingerprints) {
            val old = attempts[fingerprint]
            attempts[fingerprint] = PodcastClassifyAttempt(
                fingerprint = fingerprint,
                attemptedAtMs = nowMs,
                autoFailures = ((old?.autoFailures ?: 0) + 1)
                    .coerceAtMost(MAX_AUTO_ATTEMPTS),
                answered = old?.answered == true,
            )
        }
        return PodcastClassifyLedger(
            attempts = pruneAttempts(attempts),
            lastFailureAtMs = nowMs,
        )
    }

    /**
     * Forget one fingerprint (the user returned the
     * episode to Auto, v4.47 Core 7): auto classify
     * may ask about it again. Nothing else moves.
     */
    fun ledgerAfterForget(
        ledger: PodcastClassifyLedger,
        fingerprint: String,
    ): PodcastClassifyLedger =
        if (fingerprint !in ledger.attempts) {
            ledger
        } else {
            ledger.copy(
                attempts = ledger.attempts - fingerprint,
            )
        }

    /** Keep the newest [MAX_LEDGER_ENTRIES] attempts. */
    fun pruneAttempts(
        attempts: Map<String, PodcastClassifyAttempt>,
    ): Map<String, PodcastClassifyAttempt> {
        if (attempts.size <= MAX_LEDGER_ENTRIES) {
            return attempts
        }
        return attempts.values
            .sortedWith(
                compareByDescending<PodcastClassifyAttempt> {
                    it.attemptedAtMs
                }.thenBy { it.fingerprint },
            )
            .take(MAX_LEDGER_ENTRIES)
            .associateBy { it.fingerprint }
    }

    private val FINGERPRINT_SHAPE = Regex("[0-9a-f]{32}")

    /**
     * Ledger to its phone-only text form: a header
     * line with the last failure time, then one
     * tab-separated row per attempt. Fingerprints,
     * times and counts only — no title, show, key,
     * interest or history can appear here.
     */
    fun encodeLedger(ledger: PodcastClassifyLedger): String {
        val lines = mutableListOf(
            "#lastFailure\t${ledger.lastFailureAtMs}",
        )
        pruneAttempts(ledger.attempts).values
            .sortedBy { it.fingerprint }
            .forEach { attempt ->
                lines += listOf(
                    attempt.fingerprint,
                    attempt.attemptedAtMs.toString(),
                    attempt.autoFailures.toString(),
                    if (attempt.answered) "1" else "0",
                ).joinToString("\t")
            }
        return lines.joinToString("\n")
    }

    /**
     * Parse the ledger text back. Corrupt lines are
     * dropped, counts clamped, the entry cap enforced
     * — a damaged file degrades to "ask again", never
     * to a crash or a guessed category.
     */
    fun decodeLedger(raw: String?): PodcastClassifyLedger {
        if (raw.isNullOrBlank()) return PodcastClassifyLedger()
        var lastFailureAtMs = 0L
        val attempts = mutableMapOf<String, PodcastClassifyAttempt>()
        for (line in raw.lineSequence()) {
            val parts = line.split("\t")
            if (parts.firstOrNull() == "#lastFailure") {
                lastFailureAtMs = parts.getOrNull(1)
                    ?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                continue
            }
            if (parts.size != 4) continue
            val fingerprint = parts[0]
            if (!FINGERPRINT_SHAPE.matches(fingerprint)) {
                continue
            }
            val attemptedAtMs = parts[1].toLongOrNull()
                ?.coerceAtLeast(0L) ?: continue
            val autoFailures = parts[2].toIntOrNull()
                ?.coerceIn(0, MAX_AUTO_ATTEMPTS) ?: continue
            val answered = when (parts[3]) {
                "1" -> true
                "0" -> false
                else -> continue
            }
            val old = attempts[fingerprint]
            if (old == null ||
                attemptedAtMs >= old.attemptedAtMs
            ) {
                attempts[fingerprint] = PodcastClassifyAttempt(
                    fingerprint = fingerprint,
                    attemptedAtMs = attemptedAtMs,
                    autoFailures = autoFailures,
                    answered = answered,
                )
            }
        }
        return PodcastClassifyLedger(
            attempts = pruneAttempts(attempts),
            lastFailureAtMs = lastFailureAtMs,
        )
    }
}

/**
 * Phone-only attempted/cooldown ledger store (v4.47
 * Core 4). The file lives in the app's
 * noBackupFilesDir (the caller passes that directory,
 * like [GeminiKeyStore]), so it is outside Android
 * cloud backup and device-to-device transfer, and
 * the app's own JSON backup never includes it. Only
 * fingerprints, attempt times and failure counts are
 * stored — never a title, the key, interest or
 * listening history.
 */
class PodcastClassifyAttemptStore(private val dir: File) {

    private val file: File
        get() = File(dir, FILE_NAME)

    /** Read the ledger; any damage reads as empty. */
    @Synchronized
    fun read(): PodcastClassifyLedger = runCatching {
        if (!file.isFile) {
            PodcastClassifyLedger()
        } else {
            PodcastCategoryAiPolicy.decodeLedger(
                file.readText(Charsets.UTF_8),
            )
        }
    }.getOrDefault(PodcastClassifyLedger())

    /**
     * Persist the ledger (temp file + rename, so a
     * kill mid-write keeps the old ledger). False on
     * any IO failure; the in-memory ledger still
     * governs this process.
     */
    @Synchronized
    fun write(ledger: PodcastClassifyLedger): Boolean =
        runCatching {
            if (!dir.exists()) dir.mkdirs()
            val tmp = File(dir, "$FILE_NAME.tmp")
            tmp.writeText(
                PodcastCategoryAiPolicy.encodeLedger(ledger),
                Charsets.UTF_8,
            )
            if (!tmp.renameTo(file)) {
                file.writeText(
                    PodcastCategoryAiPolicy
                        .encodeLedger(ledger),
                    Charsets.UTF_8,
                )
                tmp.delete()
            }
            true
        }.getOrDefault(false)

    companion object {
        const val FILE_NAME = "podcast-classify-attempts.txt"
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
        } catch (e: Exception) {
            // An unexpected engine error is its own
            // truthful reason (UNKNOWN), never a crash
            // and never dressed up as a network fault.
            // The exception text is not surfaced: it
            // could carry request detail.
            return Result.Failed(
                PodcastCategoryClassifyFailure.UNKNOWN,
            )
        } finally {
            gate.unlock()
        }
    }
}
