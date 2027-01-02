package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategoryClassifier
import com.offerpk.musicdownloader.data.RomanUrduAliases
import java.util.Locale
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln

/**
 * Podcast categories (v4.46, Chief order 2026-12-29):
 * Music, Podcast, ISP, Business, News, Others.
 *
 * This is a podcast-INTERNAL label only. It never
 * changes the playback category (always PODCAST),
 * never moves an episode into Songs / Naat / Qawwali,
 * and an unknown episode is OTHERS here — never a
 * song. Pure Kotlin, no Android, so classification,
 * interest and ranking are unit-testable off-device.
 */
enum class PodcastCategory {
    MUSIC,
    PODCAST,
    ISP,
    BUSINESS,
    NEWS,
    OTHERS,
    ;

    companion object {
        /**
         * Stored / Gemini-returned name to category, or
         * null when unknown. Never throws: an unknown
         * value must not crash or delete a row.
         */
        fun fromStored(name: String?): PodcastCategory? {
            val key = name?.trim()?.uppercase(Locale.ROOT)
                .orEmpty()
            return entries.firstOrNull { it.name == key }
        }
    }
}

/** Where an episode's [PodcastCategory] came from. */
enum class PodcastCategorySource {
    /** Not classified yet (legacy rows decode as this). */
    NONE,

    /** On-phone keyword classifier. */
    LOCAL,

    /** The user's own Gemini key, on this phone. */
    GEMINI,

    /** The user picked it; never overwritten. */
    MANUAL,
    ;

    companion object {
        fun fromStored(
            name: String?,
        ): PodcastCategorySource {
            val key = name?.trim()?.uppercase(Locale.ROOT)
                .orEmpty()
            return entries.firstOrNull { it.name == key }
                ?: NONE
        }
    }
}

/**
 * Local keyword classifier (v4.46 Core 3, v4.47
 * Core 10a): English, Roman Urdu and Urdu script,
 * fully offline.
 *
 * Title-first, scored: the title decides whenever
 * it carries a field signal (ISP / Business / News /
 * Music), scored by distinct keyword hits so three
 * Business words beat one stray ISP word; the old
 * field precedence (ISP, then Business, News,
 * Music) only breaks ties. The show name is the
 * fallback when the title has no field signal — a
 * generic title ("Episode 12") of an ISP show is
 * ISP, while a Business title on an ISP show stays
 * Business. Generic talk words (podcast, episode,
 * guest, گفتگو) are format, not field: they only
 * label PODCAST when neither title nor show names
 * a field, else OTHERS.
 *
 * Matching is whole-token: a keyword inside a
 * longer word never fires ("bill" in "billboard",
 * "بل" in "بلدیہ", "earning" in "learnings"), so
 * titles are not mislabelled by accident. This
 * classifier only ever fills an unset category;
 * MANUAL and GEMINI rows are never overwritten
 * (see [withLocalCategory]).
 */
object PodcastCategoryClassifier {

    fun classify(title: String, show: String): PodcastCategory {
        val titleScores = scoresFor(title)
        bestField(titleScores)?.let { return it }
        val showScores = scoresFor(show)
        bestField(showScores)?.let { return it }
        val talk = (titleScores[PodcastCategory.PODCAST] ?: 0) +
            (showScores[PodcastCategory.PODCAST] ?: 0)
        return if (talk > 0) {
            PodcastCategory.PODCAST
        } else {
            PodcastCategory.OTHERS
        }
    }

    /**
     * Distinct keyword hits per category in [text]
     * (all six keys, OTHERS always 0 — it is the
     * no-signal fallback, never a keyword). Exposed
     * so the scoring is testable and explainable.
     */
    fun scoresFor(text: String): Map<PodcastCategory, Int> {
        val cleaned = clean(text)
        if (cleaned.isBlank()) {
            return PodcastCategory.entries.associateWith { 0 }
        }
        val tokens = cleaned.split(' ').toSet()
        val padded = " $cleaned "
        return PodcastCategory.entries.associateWith { category ->
            KEYWORDS[category].orEmpty().count { keyword ->
                if (' ' in keyword) {
                    " $keyword " in padded
                } else {
                    keyword in tokens
                }
            }
        }
    }

    /** Highest-scoring field category, tie by precedence. */
    private fun bestField(
        scores: Map<PodcastCategory, Int>,
    ): PodcastCategory? = FIELD_PRECEDENCE
        .filter { (scores[it] ?: 0) > 0 }
        .maxWithOrNull(
            compareBy<PodcastCategory> { scores[it] ?: 0 }
                .thenBy { -FIELD_PRECEDENCE.indexOf(it) },
        )

    /**
     * [episode] with a local category filled in, only
     * when it has none yet. An existing category —
     * MANUAL or GEMINI above all, LOCAL too — is never
     * overwritten here. A blank title+show (a pasted
     * link not resolved yet) stays unclassified rather
     * than guessing OTHERS, so the real title can
     * classify it when it arrives.
     */
    fun withLocalCategory(
        episode: PodcastEpisode,
    ): PodcastEpisode {
        if (episode.category != null) return episode
        if (episode.title.isBlank() &&
            episode.show.isBlank()
        ) {
            // No category means no source, whatever an
            // inconsistent incoming row claimed.
            return if (
                episode.categorySource ==
                PodcastCategorySource.NONE
            ) {
                episode
            } else {
                episode.copy(
                    categorySource =
                    PodcastCategorySource.NONE,
                )
            }
        }
        return episode.copy(
            category = classify(episode.title, episode.show),
            categorySource = PodcastCategorySource.LOCAL,
        )
    }

    /**
     * Lowercase, Urdu keyboard variants folded, vowel
     * marks dropped, punctuation to spaces — so token
     * equality is the word-boundary test. Hyphens stay
     * inside a token ("wi-fi", "e-commerce").
     */
    private fun clean(raw: String): String =
        raw.lowercase(Locale.ROOT)
            .replace('ي', 'ی')
            .replace('ى', 'ی')
            .replace('ك', 'ک')
            .replace('ـ', ' ')
            .replace('\u200C', ' ')
            .replace(DIACRITICS, "")
            .replace(NON_TOKEN, " ")
            .replace(WHITESPACE, " ")
            .trim()

    private val DIACRITICS = Regex("[\u064B-\u0652\u0670]")
    private val NON_TOKEN = Regex("[^\\p{L}\\p{N}-]+")
    private val WHITESPACE = Regex("\\s+")

    // Tie-break precedence only; score decides first.
    private val FIELD_PRECEDENCE = listOf(
        PodcastCategory.ISP,
        PodcastCategory.BUSINESS,
        PodcastCategory.NEWS,
        PodcastCategory.MUSIC,
    )

    private val KEYWORDS: Map<PodcastCategory, List<String>> =
        mapOf(
            PodcastCategory.ISP to listOf(
                "internet", "fiber", "fibre", "router",
                "bill", "bills", "billing", "connection",
                "connections", "package", "packages",
                "olt", "mikrotik", "broadband",
                "wifi", "wi-fi", "net package", "isp",
                "ftth", "fttx", "gpon", "epon", "onu",
                "ont", "splitter", "splitters",
                "splicing", "bandwidth", "mbps",
                "backhaul", "uplink", "ethernet",
                "cat6", "nayatel", "ptcl", "stormfiber",
                "transworld", "fiber net", "net band",
                "net slow", "wifi masla", "modem",
                "cable", "speed test", "ping", "latency",
                "data package", "monthly bill",
                "internet package", "fiber connection",
                "انٹرنیٹ", "فائبر", "راؤٹر", "بل",
                "بلنگ", "کنکشن", "پیکیج", "پیکج",
                "براڈبینڈ", "وائی فائی", "وائیفائی",
                "نیٹ پیکج", "نیٹ", "اسپلٹر", "کیبل",
                "بینڈوتھ", "مائیکروٹک", "اسپیڈ",
            ),
            PodcastCategory.BUSINESS to listOf(
                "business", "karobar", "kaarobar",
                "market", "markets", "startup",
                "startups", "paisa", "paisay", "paise",
                "entrepreneur", "entrepreneurship",
                "trade", "trading", "stock market",
                "share market", "stock", "shares",
                "investment", "investments", "invest",
                "profit", "munafa", "dukaan", "dukan",
                "company", "companies", "brand",
                "branding", "marketing", "sales",
                "ecommerce", "e-commerce", "freelancing",
                "freelancer", "rozgar", "kamai",
                "earning", "earnings", "online earning",
                "income", "revenue", "salary",
                "tankhwah", "nokri", "dollar", "crypto",
                "amdani", "economy", "economic",
                "maeeshat", "sarmaya",
                "کاروبار", "کاروباری", "بازار", "منڈی",
                "منافع", "پیسہ", "پیسے", "دکان",
                "تجارت", "تاجر", "مارکیٹ", "بزنس",
                "کمائی", "آمدنی", "تنخواہ", "ڈالر",
                "روزگار", "کمپنی", "معیشت", "سرمایہ",
                "اسٹاک", "شیئر", "اسٹارٹاپ",
                "اسٹارٹ اپ",
            ),
            PodcastCategory.NEWS to listOf(
                "news", "khabar", "khabren", "khabrein",
                "headline", "headlines", "anchor",
                "breaking news", "news anchor",
                "bulletin", "akhbar", "sahafat",
                "sahafi", "tajzia", "tajziya",
                "reporter", "reporting",
                "current affairs", "siyasat",
                "politics", "political", "election",
                "elections", "hukumat",
                "خبریں", "خبر", "سرخی", "سرخیاں",
                "اخبار", "صحافت", "صحافی", "اینکر",
                "تجزیہ", "تجزیاتی", "حکومت", "سیاست",
                "سیاسی", "انتخاب", "انتخابات", "وزیر",
                "بریکنگ نیوز", "تازہ خبریں",
            ),
            PodcastCategory.MUSIC to listOf(
                "music", "gaana", "gana", "gaanay",
                "ganay", "song", "songs", "singer",
                "singers", "singing", "album",
                "albums", "concert", "melody", "dhun",
                "naghma", "naghmay", "vocalist",
                "remix", "lyrics", "guitar", "piano",
                "raag", "saz",
                "موسیقی", "گانا", "گانے", "گلوکار",
                "گلوکارہ", "نغمہ", "نغمے", "دھن",
                "گیت", "راگ", "ساز",
            ),
            PodcastCategory.PODCAST to listOf(
                "podcast", "podcasts", "interview",
                "interviews", "guftagu", "episode",
                "episodes", "talk show", "host",
                "conversation", "conversations",
                "baat cheet", "baatcheet", "mehmaan",
                "guest",
                "گفتگو", "انٹرویو", "پوڈکاسٹ",
                "میزبان", "قسط", "اقساط", "مہمان",
                "بات چیت",
            ),
        )
}

/**
 * Category interest (v4.46 Core 9/10): which field
 * the user actually listens to, derived ONLY from
 * the episodes already on this phone. Interest is
 * taste — it never leaves the phone, is never in a
 * backup and is never sent to Gemini. Nothing here
 * is stored; it is recomputed from listening, so it
 * evolves by itself: a category listened to more
 * weighs more and ranks higher, a category listened
 * to less weighs less and ranks lower — but is
 * never hidden.
 *
 * Unclassified (null-category) episodes do not vote:
 * a legacy row must not inflate OTHERS.
 */
object PodcastCategoryInterest {

    /** Completion bonus on a finished episode. */
    const val COMPLETION_BONUS_FRACTION = 0.25

    /**
     * Milliseconds really listened: a played episode
     * counts its full length (its resume point is
     * cleared on finish), an unfinished one counts
     * where listening stopped.
     */
    fun listenedMs(episode: PodcastEpisode): Long {
        val position = episode.positionMs.coerceAtLeast(0L)
        val duration = episode.durationMs.coerceAtLeast(0L)
        return if (episode.played) {
            maxOf(duration, position)
        } else {
            position
        }
    }

    /** Listened time plus the completion bonus. */
    fun scoreMs(episode: PodcastEpisode): Double {
        val listened = listenedMs(episode).toDouble()
        return if (episode.played) {
            listened * (1.0 + COMPLETION_BONUS_FRACTION)
        } else {
            listened
        }
    }

    /** Raw score per category; all six keys present. */
    fun scoresMs(
        episodes: List<PodcastEpisode>,
    ): Map<PodcastCategory, Double> {
        val scores = PodcastCategory.entries
            .associateWith { 0.0 }.toMutableMap()
        for (episode in episodes) {
            val category = episode.category ?: continue
            scores[category] =
                (scores[category] ?: 0.0) + scoreMs(episode)
        }
        return scores
    }

    /**
     * Normalized weights, 0..1, summing to 1 when
     * anything has been listened to; all zero before
     * that (no invented interest).
     */
    fun weights(
        episodes: List<PodcastEpisode>,
    ): Map<PodcastCategory, Double> {
        val scores = scoresMs(episodes)
        val total = scores.values.sum()
        if (total <= 0.0) {
            return PodcastCategory.entries
                .associateWith { 0.0 }
        }
        return scores.mapValues { (_, score) ->
            score / total
        }
    }

    /**
     * Whole percents for display, largest-remainder
     * rounded so they sum to exactly 100 whenever
     * anything has been listened to; all zero before.
     */
    fun percents(
        episodes: List<PodcastEpisode>,
    ): Map<PodcastCategory, Int> {
        val weights = weights(episodes)
        if (weights.values.all { it <= 0.0 }) {
            return PodcastCategory.entries
                .associateWith { 0 }
        }
        val exact = weights.mapValues { (_, w) -> w * 100.0 }
        val result = exact.mapValues { (_, v) ->
            floor(v).toInt()
        }.toMutableMap()
        var remaining = 100 - result.values.sum()
        val byRemainder = PodcastCategory.entries
            .sortedWith(
                compareByDescending<PodcastCategory> {
                    (exact[it] ?: 0.0) -
                        floor(exact[it] ?: 0.0)
                }.thenBy { it.ordinal },
            )
        for (category in byRemainder) {
            if (remaining <= 0) break
            result[category] = (result[category] ?: 0) + 1
            remaining--
        }
        return result
    }

    /** Most-listened category, or null if none yet. */
    fun topCategory(
        episodes: List<PodcastEpisode>,
    ): PodcastCategory? {
        val scores = scoresMs(episodes)
        val best = scores.entries.maxByOrNull { it.value }
            ?: return null
        return if (best.value > 0.0) best.key else null
    }

    /**
     * Log-scale rank boost for a normalized [weight]:
     * 1.0 at no interest, 2.0 at full interest, with
     * diminishing returns between — more listening
     * always helps, never hides the rest.
     */
    fun rankBoost(weight: Double): Double {
        val w = weight.coerceIn(0.0, 1.0)
        return 1.0 + ln(1.0 + 9.0 * w) / ln(10.0)
    }

    /** Rank boost of [category] given [episodes]. */
    fun rankBoost(
        category: PodcastCategory?,
        episodes: List<PodcastEpisode>,
    ): Double {
        if (category == null) return 1.0
        return rankBoost(weights(episodes)[category] ?: 0.0)
    }

    /**
     * All-list order (Core 10): interest weight
     * descending, newest first as the tiebreak. The
     * sort is stable, so equal rows keep their saved
     * order. Less-listened categories sit lower but
     * stay in the list — nothing is filtered out.
     */
    fun comparator(
        episodes: List<PodcastEpisode>,
    ): Comparator<PodcastEpisode> {
        val weights = weights(episodes)
        return compareByDescending<PodcastEpisode> {
            it.category?.let { category ->
                weights[category] ?: 0.0
            } ?: 0.0
        }.thenByDescending { it.addedAtMs }
    }

    /** [episodes] in All-list interest order. */
    fun sortedForAll(
        episodes: List<PodcastEpisode>,
    ): List<PodcastEpisode> =
        episodes.sortedWith(comparator(episodes))

    /** Raw listening weight of one episode, in ms. */
    fun rawWeightMs(episode: PodcastEpisode): Long {
        val duration = episode.durationMs.coerceAtLeast(0L)
        var listened = episode.positionMs.coerceAtLeast(0L)
        if (episode.played && duration > 0L) {
            listened = maxOf(listened, duration)
        }
        if (duration > 0L) {
            listened = listened.coerceAtMost(duration)
        }
        val finished = episode.played ||
            (duration > 0L &&
                episode.positionMs >=
                duration - PodcastEpisodePlanner.FINISHED_MARGIN_MS)
        // Completion bonus: finishing counts a little
        // more than the same minutes left half-heard.
        val bonus = if (finished && duration > 0L) {
            duration / 4L
        } else {
            0L
        }
        return listened + bonus
    }

    /** Baseline snapshot for a reset: episode id -> raw ms. */
    fun baselineOf(
        episodes: List<PodcastEpisode>,
    ): Map<String, Long> = episodes.associate {
        it.id to rawWeightMs(it)
    }

    /**
     * Effective listened minutes per category (all six
     * keys always present), baseline subtracted per
     * episode so a reset never deletes anything.
     */
    fun weights(
        episodes: List<PodcastEpisode>,
        baseline: Map<String, Long>,
    ): Map<PodcastCategory, Double> {
        val totals = PodcastCategory.entries
            .associateWith { 0.0 }.toMutableMap()
        for (episode in episodes) {
            val effectiveMs = (rawWeightMs(episode) -
                (baseline[episode.id] ?: 0L)).coerceAtLeast(0L)
            if (effectiveMs <= 0L) continue
            val category =
                PodcastCategoryPlanner.displayCategory(episode)
            totals[category] = (totals[category] ?: 0.0) +
                effectiveMs / 60_000.0
        }
        return totals
    }

    /**
     * Whole percents for display: largest-remainder so
     * they sum to exactly 100 when anything was heard,
     * all zero (truthful empty) when nothing was.
     */
    fun percents(
        weights: Map<PodcastCategory, Double>,
    ): Map<PodcastCategory, Int> {
        val total = PodcastCategory.entries
            .sumOf { (weights[it] ?: 0.0).coerceAtLeast(0.0) }
        if (total <= 0.0) {
            return PodcastCategory.entries.associateWith { 0 }
        }
        val exact = PodcastCategory.entries.associateWith {
            (weights[it] ?: 0.0).coerceAtLeast(0.0) /
                total * 100.0
        }
        val result = exact.mapValues { it.value.toInt() }
            .toMutableMap()
        var remaining = 100 - result.values.sum()
        val byRemainder = PodcastCategory.entries
            .sortedByDescending {
                (exact[it] ?: 0.0) - (result[it] ?: 0)
            }
        var index = 0
        while (remaining > 0 && byRemainder.isNotEmpty()) {
            val category =
                byRemainder[index % byRemainder.size]
            result[category] = (result[category] ?: 0) + 1
            remaining--
            index++
        }
        return result
    }

    /** Most-listened category, or null when nothing heard. */
    fun topCategory(
        weights: Map<PodcastCategory, Double>,
    ): PodcastCategory? {
        val best = PodcastCategory.entries
            .maxByOrNull { weights[it] ?: 0.0 } ?: return null
        return if ((weights[best] ?: 0.0) > 0.0) best else null
    }

    /**
     * Negative rank-boost bound (v4.53 Enh 2): a
     * skip-only category sinks at most this far
     * below an unknown field (boost 0), so the
     * queue age anti-starve boost (ceiling 1.5) can
     * always lift a long-waiting episode of it past
     * a fresh top-interest one (ceiling 1.0).
     */
    const val MAX_NEGATIVE_RANK_BOOST = 0.25

    /**
     * Log-scale rank boost: a much-listened category
     * rises towards 1.0, a little-listened one only
     * sinks — it is never hidden. A skip-only
     * negative weight (v4.53 Enh 2) sinks BELOW an
     * unknown field, bounded by
     * [MAX_NEGATIVE_RANK_BOOST] at the ledger's
     * negative minute bound, even when no category
     * has positive weight at all.
     */
    fun rankBoost(
        category: PodcastCategory,
        weights: Map<PodcastCategory, Double>,
    ): Double {
        val raw = weights[category] ?: 0.0
        if (raw < 0.0 && raw.isFinite()) {
            return -MAX_NEGATIVE_RANK_BOOST * minOf(
                1.0,
                -raw /
                    PodcastInterestLedgerPolicy
                        .MAX_NEGATIVE_CATEGORY_MINUTES,
            )
        }
        val maxWeight = PodcastCategory.entries
            .maxOfOrNull { weights[it] ?: 0.0 } ?: 0.0
        if (maxWeight <= 0.0) return 0.0
        val weight = raw.coerceAtLeast(0.0)
        return ln(1.0 + weight) / ln(1.0 + maxWeight)
    }
}

/**
 * Show-level inherit suggestion (v4.46 Enhancement
 * 1): when most categorized episodes of one show
 * share a category, a new episode of that show is
 * suggested the same. Every categorized episode
 * votes, MANUAL and GEMINI included — they are the
 * strongest signal about the show. A tie, or no
 * strict majority, suggests nothing (null) rather
 * than guessing. This only suggests; applying it
 * must still never overwrite MANUAL/GEMINI.
 *
 * Evidence bar (v4.49 Core 6): at least
 * [MIN_VOTES] categorized show-mates must vote, so
 * one LOCAL keyword guess can never colour a whole
 * show. Votes are weighted — MANUAL/GEMINI are
 * heavy ([HEAVY_VOTE_WEIGHT]), LOCAL/NONE light
 * ([LIGHT_VOTE_WEIGHT]) — and the winner needs a
 * strict majority of the total weight, which is
 * also the margin: it must outweigh every other
 * category combined, not merely edge out the
 * runner-up. The show key is folded (case,
 * punctuation, Urdu/Arabic letter variants and
 * airaab), so "Fiber Adda!", "fiber-adda" and the
 * same show typed on an Arabic keyboard are one
 * show, while a genuinely different show is not.
 */
object PodcastCategoryInherit {

    /** Categorized show-mates needed before suggesting. */
    const val MIN_VOTES = 3

    /** MANUAL/GEMINI vote weight: a judged category. */
    const val HEAVY_VOTE_WEIGHT = 2

    /** LOCAL/NONE vote weight: a keyword guess. */
    const val LIGHT_VOTE_WEIGHT = 1

    /**
     * Folded show identity: shared script fold
     * (Arabic ي/ك variants, airaab, tatweel),
     * lowercase, punctuation to spaces, whitespace
     * collapsed. Matching only — the stored show
     * name is never rewritten.
     */
    fun showKey(show: String): String =
        ContentCategoryClassifier.foldScript(show)
            .lowercase(Locale.ROOT)
            .replace(Regex("[^\\p{L}\\p{M}\\p{N}]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    /** One episode's vote weight by category source. */
    fun voteWeight(source: PodcastCategorySource): Int =
        when (source) {
            PodcastCategorySource.MANUAL,
            PodcastCategorySource.GEMINI,
            -> HEAVY_VOTE_WEIGHT
            PodcastCategorySource.LOCAL,
            PodcastCategorySource.NONE,
            -> LIGHT_VOTE_WEIGHT
        }

    fun suggestedCategory(
        episodes: List<PodcastEpisode>,
        show: String,
        excludeEpisodeId: String? = null,
    ): PodcastCategory? {
        val wanted = showKey(show)
        if (wanted.isEmpty()) return null
        val votes = episodes.filter { episode ->
            episode.id != excludeEpisodeId &&
                episode.category != null &&
                showKey(episode.show) == wanted
        }
        if (votes.size < MIN_VOTES) return null
        val weights = mutableMapOf<PodcastCategory, Int>()
        for (vote in votes) {
            val category = vote.category ?: continue
            weights[category] = (weights[category] ?: 0) +
                voteWeight(vote.categorySource)
        }
        val totalWeight = weights.values.sum()
        val best = weights.entries.maxByOrNull { it.value }
            ?: return null
        // Strict weighted majority only; a tie or a
        // mere plurality can never be one.
        return if (best.value * 2 > totalWeight) {
            best.key
        } else {
            null
        }
    }

    /** Suggestion for [episode] from its show-mates. */
    fun suggestedFor(
        episode: PodcastEpisode,
        episodes: List<PodcastEpisode>,
    ): PodcastCategory? = suggestedCategory(
        episodes = episodes,
        show = episode.show,
        excludeEpisodeId = episode.id,
    )
}

/**
 * Pure display/filter/ranking rules for the category
 * UI (v4.46 slice C): exact chip filter combined with
 * the existing All/Unplayed/Downloaded filter and
 * search, and interest ranking for the All list only.
 */
object PodcastCategoryPlanner {

    /**
     * The category shown for an episode: the stored one
     * when present, otherwise a local classify of
     * title+show for display (legacy rows), else OTHERS.
     * Never a library/Songs category.
     */
    fun displayCategory(
        episode: PodcastEpisode,
    ): PodcastCategory = episode.category
        ?: PodcastCategoryClassifier.classify(
            episode.title, episode.show,
        )

    /**
     * Not classified yet and nothing to classify
     * from (v4.49 Core 5): a pasted link whose title
     * and show have not resolved. Such a row is
     * unclassified, not OTHERS — counting it in the
     * Others chip would claim a judgement nobody
     * made. It stays in the All list, and a stored
     * category (the user's own MANUAL pick above
     * all) still counts exactly as stored.
     */
    fun isBlankUnclassified(
        episode: PodcastEpisode,
    ): Boolean = episode.category == null &&
        episode.title.isBlank() && episode.show.isBlank()

    /** Count per category (all six keys) for the chips. */
    fun counts(
        episodes: List<PodcastEpisode>,
    ): Map<PodcastCategory, Int> {
        val result = PodcastCategory.entries
            .associateWith { 0 }.toMutableMap()
        for (episode in episodes) {
            if (isBlankUnclassified(episode)) continue
            val category = displayCategory(episode)
            result[category] = (result[category] ?: 0) + 1
        }
        return result
    }

    /**
     * Folded search form (v4.49 Core 5), the same
     * shared fold library/radio search use, reached
     * through the data package so no ui import cycle
     * appears: Urdu harakaat/airaab dropped, Arabic
     * ي/ك/ه variants folded to Urdu ی/ک/ہ, Latin
     * diacritics dropped, Urdu/Arabic digits folded
     * to Latin, lowercase, punctuation to spaces.
     * Matching only — stored text is never rewritten.
     */
    fun searchFold(text: String): String {
        val folded = ContentCategoryClassifier
            .foldScript(text)
        val out = StringBuilder(folded.length)
        for (ch in folded) {
            when {
                ch.code in 0x0300..0x036F -> Unit
                ch.code in 0x0660..0x0669 ->
                    out.append('0' + (ch.code - 0x0660))
                ch.code in 0x06F0..0x06F9 ->
                    out.append('0' + (ch.code - 0x06F0))
                ch.isLetterOrDigit() ->
                    out.append(ch.lowercaseChar())
                ch.category ==
                    CharCategory.NON_SPACING_MARK ||
                    ch.category ==
                    CharCategory.COMBINING_SPACING_MARK ->
                    out.append(ch)
                else -> out.append(' ')
            }
        }
        return out.toString()
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    /**
     * Episode search match (v4.49 Core 5, widened
     * v4.61 slice C): every folded query word must
     * match a folded title, show or description
     * word, in any order across the three fields —
     * so a topic or guest named only in the feed
     * description is findable, entirely on the
     * phone. Roman-Urdu alias words match by word
     * prefix in either script ("dil" finds دل,
     * "دل" finds Dilbar, never Adil), exactly like
     * library/radio search; ordinary words keep
     * substring matching. A blank or
     * punctuation-only query matches all. The
     * description (up to 2,000 chars) is folded
     * only when title/show leave a token unmatched,
     * so plain title searches stay as cheap as
     * before.
     */
    fun matchesSearch(
        episode: PodcastEpisode,
        query: String,
    ): Boolean {
        val queryTokens = searchFold(query)
            .split(' ').filter { it.isNotEmpty() }
        if (queryTokens.isEmpty()) return true
        fun tokenMatches(
            token: String,
            words: List<String>,
        ): Boolean {
            val forms = RomanUrduAliases.expandToken(token)
            return if (RomanUrduAliases.isAliasToken(token)) {
                words.any { word ->
                    forms.any { word.startsWith(it) }
                }
            } else {
                words.any { word ->
                    forms.any { it in word }
                }
            }
        }
        val titleShowWords = searchFold(
            "${episode.title} ${episode.show}",
        ).split(' ').filter { it.isNotEmpty() }
        val unmatched = queryTokens.filterNot { token ->
            tokenMatches(token, titleShowWords)
        }
        if (unmatched.isEmpty()) return true
        if (episode.description.isBlank()) return false
        val descriptionWords = searchFold(episode.description)
            .split(' ').filter { it.isNotEmpty() }
        if (descriptionWords.isEmpty()) return false
        return unmatched.all { token ->
            tokenMatches(token, descriptionWords)
        }
    }

    /**
     * Chip + existing filter + search, all combined.
     * [category] null means the All chip. Order is the
     * list's own order — filtering never re-sorts; the
     * caller ranks only the unfiltered All view.
     * A blank unclassified episode (Core 5) is in
     * All but under no category chip, Others
     * included; search folds as [matchesSearch].
     */
    fun filter(
        episodes: List<PodcastEpisode>,
        category: PodcastCategory?,
        episodeFilter: PodcastEpisodeFilter,
        query: String,
    ): List<PodcastEpisode> =
        PodcastEpisodeFilterPlanner
            .filter(episodes, episodeFilter)
            .filter { episode ->
                (category == null ||
                    (!isBlankUnclassified(episode) &&
                        displayCategory(episode) ==
                        category)) &&
                    matchesSearch(episode, query)
            }

    /**
     * All-list ranking by interest (v4.46 Core 10):
     * more-listened categories rise, less-listened sink
     * but stay visible — every episode is kept, ties
     * keep the list's own order (stable).
     */
    fun rankedByInterest(
        episodes: List<PodcastEpisode>,
        weights: Map<PodcastCategory, Double>,
    ): List<PodcastEpisode> = episodes
        .withIndex()
        .sortedWith(
            compareByDescending<IndexedValue<PodcastEpisode>> {
                PodcastCategoryInterest.rankBoost(
                    displayCategory(it.value), weights,
                )
            }.thenBy { it.index },
        )
        .map { it.value }
}

/**
 * Auto-queue ordering score (v4.47 Core 9): backlog
 * prefetch and cap-held promotion order their
 * already-eligible candidates by a BOUNDED interest
 * boost plus a BOUNDED age (anti-starve) boost.
 *
 * Interest can lift a fresh episode of a much-heard
 * field ahead of a moderately old one, but it can
 * never starve the old one forever: the age boost
 * ceiling is above the interest ceiling, so a
 * long-waiting episode of any field eventually
 * outranks a fresh top-interest one. A field with
 * no listening gets boost 0; a skip-only field
 * sinks a bounded step below that (v4.53 Enh 2) —
 * neither is ever excluded, and the age ceiling
 * still wins for a long-waiting episode of either.
 * This only orders auto work the
 * existing caps already allowed; manual downloads,
 * Wi-Fi / budget / scheduler / storage gates and
 * the flood caps are untouched by it.
 */
object PodcastInterestQueueRanking {

    /** Interest boost ceiling (log rank boost 0..1). */
    const val MAX_INTEREST_BOOST = 1.0

    /** Age boost ceiling — above interest, on purpose. */
    const val MAX_AGE_BOOST = 1.5

    /** Days of waiting for ~63% of the age ceiling. */
    const val AGE_TIME_CONSTANT_DAYS = 14.0

    private const val DAY_MS = 86_400_000.0

    /**
     * Bounded interest boost of [category]: 0..1
     * positive, down to the negative rank bound for
     * a skip-only field (v4.53 Enh 2).
     */
    fun interestBoost(
        category: PodcastCategory,
        weights: Map<PodcastCategory, Double>,
    ): Double = PodcastCategoryInterest
        .rankBoost(category, weights)
        .coerceIn(
            -PodcastCategoryInterest
                .MAX_NEGATIVE_RANK_BOOST,
            MAX_INTEREST_BOOST,
        )

    /**
     * Bounded anti-starve boost for waiting since
     * [addedAtMs]: 0 when fresh (or added in the
     * future / unknown), rising with age towards
     * [MAX_AGE_BOOST] but never past it.
     */
    fun ageBoost(addedAtMs: Long, nowMs: Long): Double {
        if (addedAtMs <= 0L || nowMs <= addedAtMs) return 0.0
        val ageDays = (nowMs - addedAtMs) / DAY_MS
        return MAX_AGE_BOOST *
            (1.0 - exp(-ageDays / AGE_TIME_CONSTANT_DAYS))
    }

    /** Combined ordering score; higher queues sooner. */
    fun score(
        episode: PodcastEpisode,
        weights: Map<PodcastCategory, Double>,
        nowMs: Long,
    ): Double = interestBoost(
        PodcastCategoryPlanner.displayCategory(episode),
        weights,
    ) + ageBoost(episode.addedAtMs, nowMs)
}
