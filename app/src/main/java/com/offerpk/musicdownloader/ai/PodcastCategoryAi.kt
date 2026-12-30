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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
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
 * Partial answers (v4.48 Core 1): only fingerprints
 * Gemini actually answered are marked answered; rows
 * it omitted stay eligible for a bounded automatic
 * retry (never an endless re-ask), and a manual
 * failure never eats the automatic retry cap.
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

    /** Answer cut off (finishReason MAX_TOKENS, v4.48). */
    TRUNCATED,

    /**
     * Permission refused (v4.50 Enh 3): Gemini said
     * PERMISSION_DENIED — the key may not use this
     * model/API. Its own reason, never invalid-key.
     */
    PERMISSION_DENIED,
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

        /**
         * This run is the user's own tap (v4.52
         * Enh 4). An automatic run leaves the button
         * usable so a manual tap can queue behind it;
         * a manual run is already serving that tap.
         */
        val manualRun: Boolean = false,

        /**
         * A manual tap arrived during this automatic
         * run and will run by itself when this run
         * ends — gate-fail included (v4.52 Enh 4).
         * Status sach: the tap is saved, not lost.
         */
        val pendingManual: Boolean = false,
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

    /**
     * Automatic batches that were answered without
     * this fingerprint in the answer (v4.48 Core 1).
     * Omitted rows retry automatically, bounded by
     * [PodcastCategoryAiPolicy.MAX_OMITTED_AUTO_ATTEMPTS]
     * total automatic asks — a row Gemini keeps
     * skipping can never loop the user's key quota.
     */
    val omittedAttempts: Int = 0,
) {
    /**
     * Automatic classify will not ask about this
     * fingerprint again: either Gemini answered it,
     * the automatic-failure cap is reached, or it was
     * omitted from answered batches up to the omitted
     * cap. A manual retry is always allowed and
     * ignores this entirely.
     */
    val autoExhausted: Boolean
        get() = answered ||
            autoFailures >=
            PodcastCategoryAiPolicy.MAX_AUTO_ATTEMPTS ||
            omittedAttempts >=
            PodcastCategoryAiPolicy
                .MAX_OMITTED_AUTO_ATTEMPTS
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

    /**
     * Automatic asks about one fingerprint that may
     * end omitted from an answered batch (v4.48
     * Core 1): the first ask plus bounded retries,
     * the same total bound as [MAX_AUTO_ATTEMPTS].
     * Only automatic omissions count; a manual tap
     * that Gemini omits from eats none of this cap.
     */
    const val MAX_OMITTED_AUTO_ATTEMPTS = 3

    /** Ledger bound: oldest attempts prune past this. */
    const val MAX_LEDGER_ENTRIES = 500

    /**
     * Gemini calls one classify run may make (v4.51
     * Core 4): a restore/subscribe backlog of hundreds
     * must not burn the whole key quota on one
     * trigger. The run stops after this many batches,
     * reports the remaining backlog truthfully, and
     * the next recheck (auto) or tap (manual) picks
     * the rest up. Manual runs are bounded the same
     * way; the retry tap is always available.
     */
    const val MAX_BATCHES_PER_RUN = 5

    /** May this run ask Gemini for one more batch? */
    fun runMayAskAnotherBatch(batchesAsked: Int): Boolean =
        batchesAsked < MAX_BATCHES_PER_RUN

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
     * Labelled secret value (v4.52 Core 3): a short
     * value after "password:", "api key =", "token is",
     * "secret …" is not token-shaped, so the shapes
     * above never caught it and it rode to Gemini in
     * the title. An explicit separator (colon, equals,
     * "is", a quoted value) always scrubs the value;
     * a bare space scrubs only a secret-looking value
     * (letters+digits, a long key-shaped run, or a
     * digit code after otp/pin), so ordinary titles —
     * "Secret recipe", "Token economy", "Password
     * safety", "API key safety talk" — stay whole.
     * The label word itself is harmless and stays.
     */
    private val LABELLED_SECRET = Regex(
        """(?i)(?<![\p{L}])(password|passwd|pwd|""" +
            """api[\s\-_]?key|access[\s\-_]?token|""" +
            """auth[\s\-_]?token|bearer|token|""" +
            """client[\s\-_]?secret|""" +
            """secret(?:[\s\-_]?key)?|otp|pin|""" +
            """پاس\s?ورڈ|پاسورڈ|خفیہ\s?کوڈ)""" +
            """(\s*(?::|=|-|–)\s*|\s+is\s+|\s+)""" +
            """("[^"]*"|'[^']*'|[^\s,;|]+)""",
    )

    internal fun scrubLabelledSecrets(text: String): String =
        LABELLED_SECRET.replace(text) { match ->
            val label = match.groupValues[1]
            val separator = match.groupValues[2]
            val value = match.groupValues[3]
            // A dash alone is ordinary title
            // punctuation ("Secret - recipe talk"),
            // so it is not explicit: a dash value
            // scrubs only when it looks secret.
            val explicit = separator.any {
                it == ':' || it == '='
            } || separator.trim().equals(
                "is", ignoreCase = true,
            ) || value.firstOrNull() in listOf('"', '\'')
            val bare = value.trim('"', '\'', ')', ']')
            val secretLooking =
                (bare.any { it.isLetter() } &&
                    bare.any { it.isDigit() }) ||
                    (bare.length >= 10 &&
                        bare.all {
                            it.isLetterOrDigit() ||
                                it == '_' || it == '-'
                        }) ||
                    (label.lowercase(Locale.ROOT) in
                        setOf("otp", "pin") &&
                        bare.length >= 4 &&
                        bare.all { it.isDigit() })
            if (explicit || secretLooking) {
                "$label "
            } else {
                match.value
            }
        }

    /**
     * Coordinate pair (v4.52 Core 3): "33.7294,
     * 73.0931", "-33.729, 73.093", "33.7294° N /
     * 73.0931° E" and the space-joined form are a
     * place, and a place never rides to Gemini in a
     * title. Three-plus decimal places on both
     * numbers plus a real latitude/longitude range
     * check, so an ordinary decimal ("3.5 hours",
     * "v4.46", a price) is never a coordinate.
     */
    private val COORDINATE_PAIR = Regex(
        // Hemisphere letters are uppercase-only and
        // never part of a word: a lowercase "e" is
        // the start of "end", not east (v4.52).
        """(?<![\d.+\-])([+-]?\d{1,3}\.\d{3,})""" +
            """\s*°?\s*(?:[NSEW](?![A-Za-z]))?""" +
            """(?:\s*[,;/]\s*|\s+)""" +
            """([+-]?\d{1,3}\.\d{3,})""" +
            """\s*°?\s*(?:[NSEW](?![A-Za-z]))?""" +
            """(?![\d.])""",
    )

    internal fun scrubCoordinatePairs(text: String): String =
        COORDINATE_PAIR.replace(text) { match ->
            val first = match.groupValues[1]
                .toDoubleOrNull()
            val second = match.groupValues[2]
                .toDoubleOrNull()
            val isPair = first != null && second != null &&
                ((kotlin.math.abs(first) <= 90.0 &&
                    kotlin.math.abs(second) <= 180.0) ||
                    (kotlin.math.abs(first) <= 180.0 &&
                        kotlin.math.abs(second) <= 90.0))
            if (isPair) " " else match.value
        }

    /**
     * Separator-joined digit sequences (v4.50 Core 6,
     * v4.52 Core 3): "0300 123 4567", "35202 1234567
     * 1", "+92 300 1234567" and the same shapes in
     * Arabic-Indic (٠١٢٣) or Extended Arabic-Indic /
     * Urdu digits (۰۱۲۳) slipped past the ASCII phone
     * shapes. v4.52 closes the kinare the audit found
     * still leaking: "(0300)1234567", "0300/1234567",
     * a double (or wider) space "0300  1234567" and
     * "+92 (300) 1234567" — digit groups joined by a
     * separator RUN of spaces, hyphens, dots, commas,
     * slashes, brackets or underscores. Any joined
     * run whose digit count reaches ten is a
     * phone/CNIC/card shape and goes whole. Short
     * numbers stay: a year, an episode number,
     * "100 Mbps" and a price never reach ten joined
     * digits, and words between numbers break the
     * run, so an ordinary title is unchanged.
     */
    internal fun scrubDigitSequences(text: String): String {
        fun isDigit(ch: Char): Boolean =
            ch in '0'..'9' ||
                ch.code in 0x0660..0x0669 ||
                ch.code in 0x06F0..0x06F9
        fun isSeparator(ch: Char): Boolean =
            ch == ' ' || ch == '\t' || ch == '\n' ||
                ch in "-.,/()_"
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val start = i
            var j = i
            var openedParen = false
            if (text[j] == '+' && j + 1 < text.length &&
                isDigit(text[j + 1])
            ) {
                j++
            } else if (text[j] == '(' &&
                j + 1 < text.length &&
                isDigit(text[j + 1])
            ) {
                openedParen = true
                j++
            }
            if (j >= text.length || !isDigit(text[j])) {
                out.append(text[i])
                i++
                continue
            }
            var digits = 0
            var end = j
            var closedParen = false
            while (end < text.length) {
                if (isDigit(text[end])) {
                    digits++
                    end++
                } else if (isSeparator(text[end])) {
                    // A separator run joins the next
                    // digit group only when a digit
                    // really follows it; trailing
                    // punctuation stays outside.
                    var k = end
                    while (k < text.length &&
                        isSeparator(text[k])
                    ) {
                        k++
                    }
                    if (k < text.length &&
                        isDigit(text[k])
                    ) {
                        if (')' in text.substring(end, k)) {
                            closedParen = true
                        }
                        end = k
                    } else {
                        break
                    }
                } else {
                    break
                }
            }
            var sliceEnd = end
            if (openedParen && !closedParen &&
                end < text.length && text[end] == ')'
            ) {
                // "(0300 1234567)": the closing bracket
                // belongs to the scrubbed number, it
                // does not stay behind as litter.
                sliceEnd = end + 1
            }
            if (digits >= 10) {
                out.append(' ')
            } else {
                out.append(text, start, sliceEnd)
            }
            i = sliceEnd
        }
        return out.toString()
    }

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
        // Token/JWT/email/domain shapes first: the digit
        // scrub must never break a long token into a
        // shorter remainder that then slips past the
        // token shapes (v4.50 CI root-fix).
        // Labelled secrets and coordinate pairs first
        // (v4.52 Core 3): their values are short and
        // ordinary-shaped, so no later shape would
        // catch what is left of them.
        var text = scrubCoordinatePairs(
            scrubLabelledSecrets(raw),
        )
            .replace(JWT_SHAPE, " ")
            .replace(EMAIL_SHAPE, " ")
            .replace(Regex("""https?://\S+"""), " ")
            .replace(Regex("""www\.\S+"""), " ")
            .replace(BARE_DOMAIN, " ")
            .replace(MULTI_DOT_DOMAIN, " ")
        for (shape in TOKEN_SHAPES) {
            text = text.replace(shape, " ")
        }
        text = scrubDigitSequences(text)
        for (shape in PHONE_SHAPES) {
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
     * Anything left to classify after scrubbing
     * (v4.53 Core 7)? A title/show that is only a
     * link, email, phone number or token scrubs to
     * blank on BOTH fields — Gemini would be asked
     * about nothing, and every such row shares one
     * blank fingerprint, so one answer would spread
     * over unrelated rows. Such an episode is never
     * eligible, never batched, never ledgered; one
     * surviving field classifies normally.
     */
    fun hasClassifiableText(episode: PodcastEpisode): Boolean =
        cleanField(episode.title, MAX_TITLE_CHARS)
            .isNotBlank() ||
            cleanField(episode.show, MAX_SHOW_CHARS)
                .isNotBlank()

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
            // v4.53 Core 7: scrubbed truth, not raw
            // truth — a link/phone-only title+show is
            // not blank raw, but Gemini would see two
            // empty fields. No call, no ledger row,
            // and a manual tap over only such rows
            // truthfully reads NothingLeft.
            hasClassifiableText(episode)

    /**
     * Next batch, newest first, at most [MAX_BATCH]
     * title+show fingerprints. A larger backlog drains
     * batch by batch as each applied batch makes room
     * for the next trigger.
     *
     * Fingerprint dedupe (v4.49 Core 2): episodes with
     * the same title+show are one question, so only
     * the newest representative of each fingerprint is
     * sent — the answer then applies to every eligible
     * duplicate (see [applyResultsGuarded]) instead of
     * spending the user's key quota asking Gemini the
     * same title+show again and again.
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
            .distinctBy { fingerprintOf(it) }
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
     *
     * Duplicate spread (v4.49 Core 2): the batch holds
     * one representative per fingerprint, so the
     * answer is keyed by fingerprint and lands on
     * EVERY eligible NONE/LOCAL episode carrying that
     * exact title+show — duplicates are classified by
     * the one answer, never re-asked. A duplicate the
     * user already set MANUAL, or one already GEMINI,
     * keeps its own category untouched.
     */
    fun applyResultsGuarded(
        episodes: List<PodcastEpisode>,
        batch: List<PodcastClassifyBatchItem>,
        results: Map<Int, PodcastCategory>,
    ): Pair<List<PodcastEpisode>, Int> {
        if (results.isEmpty() || batch.isEmpty()) {
            return episodes to 0
        }
        val byFingerprint =
            mutableMapOf<String, PodcastCategory>()
        // v4.53 Core 7: the blank-material fingerprint
        // is shared by every scrub-blank row; an
        // answer keyed to it (a stale/forged batch)
        // must never spread over them.
        val blankFingerprint = fingerprint("", "")
        results.forEach { (index, category) ->
            batch.getOrNull(index)?.let { item ->
                if (item.fingerprint != blankFingerprint) {
                    byFingerprint[item.fingerprint] = category
                }
            }
        }
        var applied = 0
        val next = episodes.map { episode ->
            val category =
                byFingerprint[fingerprintOf(episode)]
            if (category == null ||
                !hasClassifiableText(episode) ||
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
     * - A later duplicate (v4.49 Core 2): when another
     *   episode with the exact same title+show
     *   fingerprint already carries a GEMINI answer,
     *   this NONE/LOCAL row takes that same category
     *   as GEMINI at once — no new Gemini call, no
     *   quota spent re-asking an answered question
     *   (the ledger already holds the fingerprint as
     *   answered, so auto classify would not ask
     *   again anyway; without this the duplicate
     *   would sit LOCAL forever). MANUAL/GEMINI rows
     *   returned above are never touched, and a
     *   MANUAL twin never spreads — only a real
     *   Gemini answer for this exact title+show does.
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
        // v4.49 Core 2 later duplicate: an answered
        // Gemini twin with this exact fingerprint
        // classifies this row without a new call, on
        // the same occasions inherit may apply (new
        // row, fingerprint changed, or unclassified)
        // — a plain refresh of an unchanged row the
        // user returned to Auto is not flipped back.
        // Blank title+show has no fingerprint worth
        // matching — it stays unclassified. Scrub-blank
        // counts as blank (v4.53 Core 7): a Gemini twin
        // whose title+show scrub away must not spread
        // its category over every other scrub-blank row
        // sharing the blank fingerprint.
        val twinApplies = before == null ||
            fingerprintChanged || result.category == null
        if (twinApplies && hasClassifiableText(result)) {
            val fingerprint = fingerprintOf(result)
            val twinCategory = allAfter.firstOrNull {
                twin ->
                twin.id != result.id &&
                    twin.categorySource ==
                    PodcastCategorySource.GEMINI &&
                    twin.category != null &&
                    fingerprintOf(twin) == fingerprint
            }?.category
            if (twinCategory != null) {
                return result.copy(
                    category = twinCategory,
                    categorySource =
                    PodcastCategorySource.GEMINI,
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

    /**
     * Automatic-traffic gate truth (v4.49 Core 3):
     * the failure reason an automatic classify run
     * must report when the AiNetworkPolicy gate is
     * closed, or null when the gate allows the call.
     * OFF and WAITING_WIFI keep their own reasons —
     * auto switched off is not waiting for Wi-Fi —
     * and a closed gate is never a ledger failure:
     * Gemini was not asked, so no attempt, failure
     * count or cooldown may be recorded for it.
     */
    fun autoGateFailure(
        decision: AiAutoNetworkDecision,
    ): PodcastCategoryClassifyFailure? = when (decision) {
        AiAutoNetworkDecision.OFF ->
            PodcastCategoryClassifyFailure.AUTO_OFF
        AiAutoNetworkDecision.WAITING_WIFI ->
            PodcastCategoryClassifyFailure.WAITING_WIFI
        AiAutoNetworkDecision.ALLOWED,
        AiAutoNetworkDecision.MANUAL,
        -> null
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
        GeminiGenerateOutcome.TRUNCATED ->
            PodcastCategoryClassifyFailure.TRUNCATED
        GeminiGenerateOutcome.PERMISSION_DENIED ->
            PodcastCategoryClassifyFailure.PERMISSION_DENIED
        GeminiGenerateOutcome.REQUEST_REFUSED ->
            PodcastCategoryClassifyFailure.UNKNOWN
        GeminiGenerateOutcome.EMPTY,
        GeminiGenerateOutcome.BLOCKED,
        GeminiGenerateOutcome.OK,
        null,
        -> PodcastCategoryClassifyFailure.INVALID_RESPONSE
        GeminiGenerateOutcome.NETWORK,
        GeminiGenerateOutcome.DEADLINE,
        -> PodcastCategoryClassifyFailure.NETWORK
    }

    /**
     * Config failure sach (v4.52 Core 4): an invalid
     * key, a permission refusal, a missing model or
     * a 429 says something about the KEY / quota /
     * model — nothing about this episode. Such a
     * failure must never burn the per-fingerprint
     * automatic cap, or fixing the key would still
     * leave every row auto-exhausted forever. It
     * records the cooldown only. Network and
     * invalid-response failures stay bounded by the
     * cap exactly as before.
     */
    fun isConfigFailure(
        reason: PodcastCategoryClassifyFailure?,
    ): Boolean = reason in setOf(
        PodcastCategoryClassifyFailure.INVALID_KEY,
        PodcastCategoryClassifyFailure.PERMISSION_DENIED,
        PodcastCategoryClassifyFailure.MODEL_NOT_FOUND,
        PodcastCategoryClassifyFailure.RATE_LIMITED,
    )

    // ---- Clock clamp (v4.52 Enh 3) ----
    // A failure stamped while the phone clock sat in
    // the future (clock corrected backwards, corrupt
    // persisted value) must not hold classify for
    // days or years: the cooldown start clamps to
    // now, the 429 backoff end clamps to
    // now + MAX_BACKOFF, and the recheck delay is
    // bounded by the same window. The clamped value
    // is what gets persisted on the next write
    // (decode / restore / ViewModel normalise), so
    // the window really ends instead of re-clamping
    // forever.

    /** Cooldown start, never in the future. */
    fun clampedCooldownStartMs(
        lastFailureAtMs: Long,
        nowMs: Long,
    ): Long = if (lastFailureAtMs <= 0L) {
        0L
    } else {
        minOf(lastFailureAtMs, nowMs)
    }

    /** 429 backoff end, at most one max window out. */
    fun clampedBackoffUntilMs(
        backoffUntilMs: Long,
        nowMs: Long,
    ): Long = GeminiGeneratePolicy
        .clampedBackoffUntilMs(backoffUntilMs, nowMs)

    /** Is the failure cooldown holding at [nowMs]? */
    fun cooldownActive(
        lastFailureAtMs: Long,
        nowMs: Long,
    ): Boolean {
        val start = clampedCooldownStartMs(
            lastFailureAtMs, nowMs,
        )
        return start > 0L &&
            nowMs - start < FAILURE_COOLDOWN_MS
    }

    /**
     * The ledger with every future stamp clamped to
     * [nowMs] (v4.52 Enh 3): persist this form and
     * the cooldown ends one window after the clamp,
     * whatever the clock did before.
     */
    fun clampedLedger(
        ledger: PodcastClassifyLedger,
        nowMs: Long,
    ): PodcastClassifyLedger {
        if (nowMs <= 0L) return ledger
        val lastFailure = clampedCooldownStartMs(
            ledger.lastFailureAtMs, nowMs,
        )
        val attempts = ledger.attempts.mapValues {
            (_, attempt) ->
            if (attempt.attemptedAtMs > nowMs) {
                attempt.copy(attemptedAtMs = nowMs)
            } else {
                attempt
            }
        }
        return if (lastFailure == ledger.lastFailureAtMs &&
            attempts == ledger.attempts
        ) {
            ledger
        } else {
            PodcastClassifyLedger(attempts, lastFailure)
        }
    }

    // ---- Pending manual tap (v4.52 Enh 4) ----

    /** What a manual tap does right now. */
    enum class PendingManualTap {
        /** Nothing running: run the manual classify. */
        RUN_NOW,

        /**
         * An automatic run is in flight: save the tap
         * and run it by itself when that run ends,
         * gate-fail included.
         */
        QUEUE,

        /**
         * A manual run is already serving the tap;
         * queueing another would only re-spend quota.
         */
        ALREADY_MANUAL,
    }

    fun pendingManualTap(
        running: Boolean,
        runningManual: Boolean,
    ): PendingManualTap = when {
        !running -> PendingManualTap.RUN_NOW
        runningManual -> PendingManualTap.ALREADY_MANUAL
        else -> PendingManualTap.QUEUE
    }

    /**
     * May the saved manual tap run now that a run
     * finished? Only after an AUTOMATIC run (a
     * manual run already served it) and never after
     * cancellation (the screen/scope is gone).
     */
    fun shouldRunPendingManual(
        pendingManual: Boolean,
        finishedManual: Boolean,
        cancelled: Boolean,
    ): Boolean = pendingManual && !finishedManual &&
        !cancelled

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
        cooldownActive(lastFailureAtMs, nowMs) ->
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
        cooldownActive(ledger.lastFailureAtMs, nowMs) ->
            PodcastCategoryAutoDecision.COOLDOWN
        eligibleFingerprints.all { fingerprint ->
            ledger.attempts[fingerprint]?.autoExhausted ==
                true
        } ->
            PodcastCategoryAutoDecision.ALREADY_ATTEMPTED
        else -> PodcastCategoryAutoDecision.RUN
    }

    /**
     * Record an answered batch in the ledger (v4.48
     * Core 1 partial-answer sach): only the
     * fingerprints Gemini actually answered in
     * [answeredFingerprints] are marked answered —
     * rows it omitted are NOT answered and stay
     * eligible. An automatic omission counts toward
     * the bounded omitted-retry cap
     * ([MAX_OMITTED_AUTO_ATTEMPTS]); a manual tap's
     * omission eats none of that cap, so the bounded
     * automatic retry still gets its full chance. An
     * already-answered fingerprint stays answered
     * even if a later manual re-ask omits it. The
     * failure cooldown clears only when something
     * was really answered (the key/network path
     * demonstrably works).
     */
    fun ledgerAfterAnswered(
        ledger: PodcastClassifyLedger,
        answeredFingerprints: Collection<String>,
        omittedFingerprints: Collection<String>,
        nowMs: Long,
        manual: Boolean,
    ): PodcastClassifyLedger {
        if (answeredFingerprints.isEmpty() &&
            omittedFingerprints.isEmpty()
        ) {
            return ledger
        }
        val attempts = ledger.attempts.toMutableMap()
        for (fingerprint in answeredFingerprints) {
            attempts[fingerprint] = PodcastClassifyAttempt(
                fingerprint = fingerprint,
                attemptedAtMs = nowMs,
                autoFailures = 0,
                answered = true,
                omittedAttempts = 0,
            )
        }
        for (fingerprint in omittedFingerprints) {
            if (fingerprint in answeredFingerprints) {
                continue
            }
            val old = attempts[fingerprint]
            if (old?.answered == true) {
                // Answered before; a manual re-ask that
                // omitted it un-answers nothing.
                attempts[fingerprint] = old.copy(
                    attemptedAtMs = nowMs,
                )
            } else if (!manual) {
                attempts[fingerprint] =
                    PodcastClassifyAttempt(
                        fingerprint = fingerprint,
                        attemptedAtMs = nowMs,
                        autoFailures =
                        old?.autoFailures ?: 0,
                        answered = false,
                        omittedAttempts =
                        ((old?.omittedAttempts ?: 0) + 1)
                            .coerceAtMost(
                                MAX_OMITTED_AUTO_ATTEMPTS,
                            ),
                    )
            }
            // Manual omission: ledger untouched, the
            // bounded automatic retry keeps its cap.
        }
        return PodcastClassifyLedger(
            attempts = pruneAttempts(attempts),
            lastFailureAtMs =
            if (answeredFingerprints.isNotEmpty()) {
                0L
            } else {
                ledger.lastFailureAtMs
            },
        )
    }

    /**
     * Legacy form (v4.47 signature, kept for
     * compatibility): every fingerprint in the batch
     * counts as answered. New callers pass the real
     * answered/omitted split above.
     */
    fun ledgerAfterAnswered(
        ledger: PodcastClassifyLedger,
        fingerprints: Collection<String>,
        nowMs: Long,
    ): PodcastClassifyLedger = ledgerAfterAnswered(
        ledger = ledger,
        answeredFingerprints = fingerprints,
        omittedFingerprints = emptyList(),
        nowMs = nowMs,
        manual = false,
    )

    /**
     * Record a failed batch in the ledger. An
     * automatic failure gains one automatic failure
     * (the retry cap is [MAX_AUTO_ATTEMPTS]) and the
     * failure time persists, so the cooldown holds
     * across a cold start. A MANUAL failure (v4.48
     * Core 1) never eats the automatic cap: counts
     * stay exactly as they were, no new attempt row
     * is minted, and an already-answered fingerprint
     * stays answered. The failure time still records
     * either way — the cooldown protects the user's
     * key quota from an automatic retry storm right
     * behind a manual tap that just failed, and the
     * cooldown-end recheck (Core 2) retries after it.
     *
     * A CONFIG failure (v4.52 Core 4 — invalid key /
     * permission / model / 429, see [isConfigFailure])
     * burns no automatic cap either, manual or auto:
     * counts stay, no row is minted, only the
     * cooldown records. The key being fixed is what
     * lets the same rows classify automatically
     * again. Network / invalid-response failures
     * keep the bounded cap exactly as before.
     */
    fun ledgerAfterFailed(
        ledger: PodcastClassifyLedger,
        fingerprints: Collection<String>,
        nowMs: Long,
        manual: Boolean = false,
        reason: PodcastCategoryClassifyFailure? = null,
    ): PodcastClassifyLedger {
        if (fingerprints.isEmpty()) return ledger
        val noBurn = manual || isConfigFailure(reason)
        val attempts = ledger.attempts.toMutableMap()
        for (fingerprint in fingerprints) {
            val old = attempts[fingerprint]
            if (noBurn) {
                if (old != null) {
                    attempts[fingerprint] = old.copy(
                        attemptedAtMs = nowMs,
                    )
                }
                continue
            }
            attempts[fingerprint] = PodcastClassifyAttempt(
                fingerprint = fingerprint,
                attemptedAtMs = nowMs,
                autoFailures = ((old?.autoFailures ?: 0) + 1)
                    .coerceAtMost(MAX_AUTO_ATTEMPTS),
                answered = old?.answered == true,
                omittedAttempts = old?.omittedAttempts ?: 0,
            )
        }
        return PodcastClassifyLedger(
            attempts = pruneAttempts(attempts),
            lastFailureAtMs = nowMs,
        )
    }

    /**
     * How long until an automatic recheck is worth
     * making (v4.48 Core 2): the later of the failure
     * cooldown end and the shared 429 backoff end,
     * plus a small buffer so the recheck lands after
     * the gate opens, never on its edge. Null when
     * neither gate is holding — a recheck may run
     * now. Pure, so the ViewModel only schedules it.
     */
    fun nextAutoRecheckDelayMs(
        ledger: PodcastClassifyLedger,
        backoffUntilMs: Long,
        nowMs: Long,
    ): Long? {
        // Clock clamp (v4.52 Enh 3): a future
        // cooldown stamp or 429 deadline can never
        // push the recheck past one max window.
        val cooldownStartMs = clampedCooldownStartMs(
            ledger.lastFailureAtMs, nowMs,
        )
        val cooldownEndMs = if (cooldownStartMs > 0L) {
            cooldownStartMs + FAILURE_COOLDOWN_MS
        } else {
            0L
        }
        val gateEndMs = maxOf(
            cooldownEndMs,
            clampedBackoffUntilMs(backoffUntilMs, nowMs),
        )
        if (gateEndMs <= nowMs) return null
        return gateEndMs - nowMs + RECHECK_BUFFER_MS
    }

    /** Recheck lands this long after a gate opens. */
    const val RECHECK_BUFFER_MS = 1_000L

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

    /**
     * Bound the ledger (v4.51 Enh 3): answered /
     * auto-exhausted rows are PROTECTED — pruning one
     * would make auto classify re-ask (and re-spend
     * key quota on) a fingerprint Gemini already
     * settled. Protected rows always survive; the
     * newest unprotected rows fill the remaining
     * room up to [MAX_LEDGER_ENTRIES]. Only when
     * protected rows alone pass the bound does the
     * ledger hold more than the bound (each row is
     * one short fingerprint line, phone-only).
     */
    fun pruneAttempts(
        attempts: Map<String, PodcastClassifyAttempt>,
    ): Map<String, PodcastClassifyAttempt> {
        if (attempts.size <= MAX_LEDGER_ENTRIES) {
            return attempts
        }
        val newestFirst =
            compareByDescending<PodcastClassifyAttempt> {
                it.attemptedAtMs
            }
            .thenBy { it.fingerprint }
        val protectedRows = attempts.values
            .filter { it.autoExhausted }
        val room = (MAX_LEDGER_ENTRIES -
            protectedRows.size).coerceAtLeast(0)
        val keptUnprotected = attempts.values
            .filter { !it.autoExhausted }
            .sortedWith(newestFirst)
            .take(room)
        return (protectedRows + keptUnprotected)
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
                    attempt.omittedAttempts.toString(),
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
    fun decodeLedger(
        raw: String?,
        nowMs: Long = System.currentTimeMillis(),
    ): PodcastClassifyLedger {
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
            // 4 columns = v4.47 file (no omitted count
            // yet, reads as 0); 5 = v4.48.
            if (parts.size !in 4..5) continue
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
            val omittedAttempts = if (parts.size == 5) {
                parts[4].toIntOrNull()?.coerceIn(
                    0, MAX_OMITTED_AUTO_ATTEMPTS,
                ) ?: continue
            } else {
                0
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
                    omittedAttempts = omittedAttempts,
                )
            }
        }
        // Clock clamp on the way in (v4.52 Enh 3):
        // a future-stamped file loads clamped, and
        // the next persist writes the clamped form.
        return clampedLedger(
            PodcastClassifyLedger(
                attempts = pruneAttempts(attempts),
                lastFailureAtMs = lastFailureAtMs,
            ),
            nowMs,
        )
    }

    /**
     * Strict ledger-text check for the atomic store
     * (v4.51 Enh 3): header present and EVERY row
     * well-formed. A torn write (truncated last row,
     * half a header) fails here, so the store falls
     * back to the last-good copy instead of decoding
     * a silently emptied ledger. [decodeLedger]
     * itself stays lenient for old files.
     */
    fun isValidLedgerText(raw: String): Boolean {
        val lines = raw.lineSequence()
            .filter { it.isNotBlank() }.toList()
        if (lines.isEmpty()) return false
        val header = lines.first().split("\t")
        if (header.size != 2 ||
            header[0] != "#lastFailure" ||
            header[1].toLongOrNull() == null
        ) {
            return false
        }
        return lines.drop(1).all { line ->
            val parts = line.split("\t")
            parts.size in 4..5 &&
                FINGERPRINT_SHAPE.matches(parts[0]) &&
                parts[1].toLongOrNull() != null &&
                parts[2].toIntOrNull() != null &&
                parts[3] in setOf("0", "1") &&
                (parts.size == 4 ||
                    parts[4].toIntOrNull() != null)
        }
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

    /**
     * Read the ledger through [AiVault] (v4.51
     * Enh 3): a torn/corrupt main falls back to the
     * last-good `.bak`; corrupt bytes quarantine
     * aside with a recovery note — the ledger never
     * silently empties. Absent (never written) and
     * unreadable (both copies corrupt, quarantined)
     * read as empty here; the quarantine + note are
     * the visible record, and the next write rebuilds.
     */
    @Synchronized
    fun read(
        nowMs: Long = System.currentTimeMillis(),
    ): PodcastClassifyLedger =
        when (val outcome = AiVault.readOutcome(file) {
            PodcastCategoryAiPolicy.isValidLedgerText(it)
        }) {
            is AiVault.ReadOutcome.Text ->
                PodcastCategoryAiPolicy
                    .decodeLedger(outcome.text, nowMs)
            AiVault.ReadOutcome.Absent,
            AiVault.ReadOutcome.Unreadable,
            -> PodcastClassifyLedger()
        }

    /**
     * Persist the ledger atomically with fsync via
     * [AiVault] (v4.51 Enh 3): last-good rotation,
     * fsynced temp rename, never a truncating
     * fallback write over the live file. False on
     * any IO failure; the in-memory ledger still
     * governs this process.
     */
    @Synchronized
    fun write(ledger: PodcastClassifyLedger): Boolean =
        AiVault.write(
            file,
            PodcastCategoryAiPolicy.encodeLedger(ledger),
        ) { PodcastCategoryAiPolicy.isValidLedgerText(it) }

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
    // v4.51 Core 5: text + this call's own outcome
    // travel together from inside the Gemini gate;
    // there is no shared last-outcome to race with.
    private val generate:
    suspend (String, String) -> GeminiGenerateResult,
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
            val generated = generate(key, prompt)
            val text = generated.text
                ?: return Result.Failed(
                    PodcastCategoryAiPolicy.failureForOutcome(
                        generated.outcome,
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


/**
 * Automatic-recheck doorbell (v4.48 Core 2). The
 * moments that can unblock automatic classify and
 * the daily podcast pick — a Gemini key saved, the
 * podcast auto-network switch turned on, the
 * Wi-Fi-only gate loosened — happen on the settings
 * screen, while the classify engine lives in
 * PodcastViewModel and the daily pick in its card.
 * Settings rings this bell; both listeners re-run
 * their existing gate checks exactly as they are
 * (no gate is bypassed, loosened or skipped — a
 * ring only means "look again"). A counter, not an
 * event queue: a listener created after the ring
 * runs its own first check anyway, so nothing is
 * lost and nothing replays stale.
 */
object PodcastAutoRecheckBus {

    private val _requests = MutableStateFlow(0L)

    /** Ring count; listeners react to changes. */
    val requests: StateFlow<Long> = _requests.asStateFlow()

    /** Key saved / switch on / gate loosened: look again. */
    fun request() {
        _requests.update { it + 1L }
    }
}
