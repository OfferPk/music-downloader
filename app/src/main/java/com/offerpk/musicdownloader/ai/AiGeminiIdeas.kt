package com.offerpk.musicdownloader.ai

import android.content.Context
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.ContentCategoryClassifier
import com.offerpk.musicdownloader.data.RomanUrduAliases
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.search.SearchResult
import java.io.File
import java.text.Normalizer
import org.json.JSONArray
import org.json.JSONObject

/**
 * Gemini-ideas batch (v3.68): Anti-Mix Review, Hard
 * Tombstone, Kyun Chuna reason, play-percent signals,
 * 5-Song Mini Radio Arc and Source Audit.
 *
 * Everything here is phone-only (noBackupFilesDir): taste,
 * tombstones, review rows and source mutes never leave the
 * phone, never enter backup, and never reach GitHub or
 * Gemini. Gemini still only sees aggregate counts.
 */

/** A deleted/removed AI song that must never return. */
data class AiTombstone(
    val titleKey: String,
    val artistKey: String,
    val durationSec: Long = 0L,
    val atMs: Long = System.currentTimeMillis(),
    /**
     * Category this tombstone guards (v3.69). Null = legacy
     * tombstone from before scoping; it keeps guarding every
     * category (migration-safe: never silently unblocks).
     */
    val category: ContentCategory? = null,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("titleKey", titleKey)
        .put("artistKey", artistKey)
        .put("durationSec", durationSec)
        .put("atMs", atMs)
        .put("category", category?.name ?: "")

    companion object {
        fun fromJson(obj: JSONObject): AiTombstone? {
            val title = obj.optString("titleKey").trim()
            if (title.isBlank()) return null
            return AiTombstone(
                titleKey = title,
                artistKey = obj.optString("artistKey").trim(),
                durationSec = obj.optLong("durationSec")
                    .coerceAtLeast(0L),
                atMs = obj.optLong("atMs"),
                category = ContentCategory.entries.firstOrNull {
                    it.name == obj.optString("category")
                },
            )
        }
    }
}

/** A candidate held back because its category is in doubt. */
data class AiReviewItem(
    val videoId: String,
    val title: String,
    val artist: String,
    val durationSec: Long = 0L,
    /** Category the search was for. */
    val wantedCategory: ContentCategory,
    /** Category the classifier saw instead. */
    val detectedCategory: ContentCategory,
    val sourceQuery: String = "",
    val atMs: Long = System.currentTimeMillis(),
    /**
     * True when the AI classifier found NO explicit
     * category evidence (v3.71): [detectedCategory] then
     * only mirrors [wantedCategory] for old UI, and the
     * row must read as "unknown", never as Songs.
     */
    val unknownCategory: Boolean = false,
    /**
     * Deferred by the user (v3.84): row stays in Review,
     * sorted last, never auto-downloaded or dismissed.
     * 0 = not deferred.
     */
    val deferredAtMs: Long = 0L,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("videoId", videoId)
        .put("title", title)
        .put("artist", artist)
        .put("durationSec", durationSec)
        .put("wantedCategory", wantedCategory.name)
        .put("detectedCategory", detectedCategory.name)
        .put("sourceQuery", sourceQuery)
        .put("atMs", atMs)
        .put("unknownCategory", unknownCategory)
        .put("deferredAtMs", deferredAtMs)

    companion object {
        fun fromJson(obj: JSONObject): AiReviewItem? {
            val id = obj.optString("videoId").trim()
            if (id.isBlank()) return null
            // Strict (v3.70 Boundary): an unknown category
            // drops the row instead of reading as Songs.
            val wanted = ContentCategory.parseStrict(
                obj.optString("wantedCategory"),
            ) ?: return null
            val detected = ContentCategory.parseStrict(
                obj.optString("detectedCategory"),
            ) ?: return null
            return AiReviewItem(
                videoId = id,
                title = obj.optString("title"),
                artist = obj.optString("artist"),
                durationSec = obj.optLong("durationSec")
                    .coerceAtLeast(0L),
                wantedCategory = wanted,
                detectedCategory = detected,
                sourceQuery = obj.optString("sourceQuery"),
                atMs = obj.optLong("atMs"),
                unknownCategory =
                obj.optBoolean("unknownCategory", false),
                deferredAtMs = obj.optLong("deferredAtMs", 0L)
                    .coerceAtLeast(0L),
            )
        }
    }
}

/** Review order (v3.84): fresh rows first, deferred last. */
fun aiReviewSorted(
    items: List<AiReviewItem>,
): List<AiReviewItem> = items.sortedWith(
    compareBy<AiReviewItem> { it.deferredAtMs > 0L }
        .thenByDescending { it.atMs },
)

data class AiMutedSource(
    val sourceKey: String,
    val deletes: Int,
    val atMs: Long = System.currentTimeMillis(),
    /** Category scope (v3.69); null = legacy, every category. */
    val category: ContentCategory? = null,
    /**
     * Delete count already forgiven by an unmute (v3.69).
     * Unmuting used to do nothing: the score still showed
     * 3+ deletes, so the source stayed muted and was
     * re-muted on the next run. Now an unmute records the
     * baseline, and only 3 NEW deletes past it re-mute.
     */
    val baselineDeletes: Int = 0,
    /** False = user unmuted; kept only for its baseline. */
    val active: Boolean = true,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("sourceKey", sourceKey)
        .put("deletes", deletes)
        .put("atMs", atMs)
        .put("category", category?.name ?: "")
        .put("baselineDeletes", baselineDeletes)
        .put("active", active)

    companion object {
        fun fromJson(obj: JSONObject): AiMutedSource? {
            val key = obj.optString("sourceKey").trim()
            if (key.isBlank()) return null
            return AiMutedSource(
                sourceKey = key,
                deletes = obj.optInt("deletes").coerceAtLeast(0),
                atMs = obj.optLong("atMs"),
                category = ContentCategory.entries.firstOrNull {
                    it.name == obj.optString("category")
                },
                baselineDeletes = obj.optInt("baselineDeletes")
                    .coerceAtLeast(0),
                active = obj.optBoolean("active", true),
            )
        }
    }
}

object AiGeminiIdeasPolicy {

    const val EARLY_SKIP_PERCENT = 20
    const val LIKED_PERCENT = 80
    const val SOURCE_MUTE_DELETES = 3
    const val STALE_DAYS = 14L
    const val MAX_REVIEW = 12

    /**
     * v4.05: review cap is per wanted category. A global
     * takeLast(12) let one Songs batch evict every Naat /
     * Qawwali review row.
     */
    fun retainReview(
        items: List<AiReviewItem>,
        maxPerCategory: Int = MAX_REVIEW,
    ): List<AiReviewItem> {
        if (maxPerCategory <= 0) return emptyList()
        val keep = items.withIndex()
            .groupBy { it.value.wantedCategory }
            .values
            .flatMap { rows ->
                // v4.06: deferred rows Chief chose to keep
                // survive newer rows in same category.
                rows.sortedWith(
                    compareByDescending<
                        IndexedValue<AiReviewItem>> {
                        it.value.deferredAtMs > 0L
                    }.thenByDescending { it.index },
                ).take(maxPerCategory)
            }
            .map { it.index }
            .toSet()
        return items.filterIndexed { i, _ -> i in keep }
    }

    /**
     * Active mutes survive inactive baselines (v4.06);
     * cap is PER CATEGORY (v4.15) so a Songs mute flood
     * cannot evict Naat/Qawwali mutes. Legacy unscoped
     * rows keep their own group.
     */
    fun retainMuted(
        items: List<AiMutedSource>,
        max: Int = 200,
    ): List<AiMutedSource> {
        if (max <= 0) return emptyList()
        // v4.24: "X", "X - Topic" and "X VEVO" are one
        // source. Merge canonical duplicates first:
        // latest verdict decides active/inactive, while
        // deletes/baseline keep the max so an old active
        // row cannot override a newer unmute.
        val merged = items.withIndex()
            .groupBy {
                canonicalSourceKey(it.value.sourceKey)
                    .ifBlank { it.value.sourceKey } to
                    it.value.category
            }
            .values.map { rows ->
                val latest = rows.maxWithOrNull(
                    compareBy<IndexedValue<AiMutedSource>> {
                        it.value.atMs
                    }.thenBy { it.index },
                )!!.value
                latest.copy(
                    sourceKey = canonicalSourceKey(
                        latest.sourceKey,
                    ).ifBlank { latest.sourceKey },
                    deletes = rows.maxOf { it.value.deletes },
                    baselineDeletes = rows.maxOf {
                        it.value.baselineDeletes
                    },
                )
            }
        val keep = merged.withIndex()
            .groupBy { it.value.category }
            .values
            .flatMap { rows ->
                rows.sortedWith(
                    compareByDescending<
                        IndexedValue<AiMutedSource>> {
                        it.value.active
                    }.thenByDescending { it.value.atMs },
                ).take(max)
            }
            .map { it.index }
            .toSet()
        return merged.filterIndexed { i, _ -> i in keep }
    }

    private val NOISE_WORDS = setOf(
        "official", "video", "audio", "lyrics", "lyric",
        "full", "song", "songs", "hd", "4k", "mp3",
        "youtube", "feat", "featuring", "ft", "remix",
        "version", "new", "latest",
        // v4.53 Core 6: Urdu-script upload dressing,
        // token-exact like the Latin words above —
        // آفیشل/ویڈیو/آڈیو/ریمکس are the same noise as
        // official/video/audio/remix. Folded forms
        // (افیشل، اڈیو) are what normalizeKey sees;
        // raw forms keep legacyNormalizeKey honest.
        // گانا is deliberately NOT here: mid-title it
        // is a real word, only a trailing one strips
        // (see stripTombstoneNoise).
        "آفیشل", "افیشل", "ویڈیو", "آڈیو", "اڈیو",
        "ریمکس",
    )

    /**
     * Fingerprint key: lower-cased, punctuation and upload
     * noise ("official video", "lyrics"...) removed, so a
     * re-upload of the same song under a new videoId still
     * matches the tombstone.
     */
    /**
     * Urdu/Arabic script folding (v4.14): a deleted Naat
     * re-uploaded with Arabic letter forms (ي/ك/ه), airaab,
     * tatweel or ZWNJ must fold to the same key as the Urdu
     * spelling, or the tombstone is bypassed by spelling.
     * Same folding as library search; stored titles are
     * never rewritten, only keys compare folded.
     */
    fun foldScript(text: String): String {
        // v4.21: NFKC first folds Arabic presentation forms
        // (U+FB50..FEFF) to ordinary letters, then NFD for the
        // script folding below; a presentation-form re-upload
        // of a deleted Naat must not bypass the tombstone.
        val decomposed = Normalizer.normalize(
            Normalizer.normalize(text, Normalizer.Form.NFKC),
            Normalizer.Form.NFD,
        )
        val out = StringBuilder(decomposed.length)
        for (ch in decomposed) {
            when {
                ch.code in 0x0300..0x036F -> Unit
                ch.code in 0x064B..0x065F -> Unit
                ch.code == 0x0670 -> Unit
                ch.code in 0x06D6..0x06DC -> Unit
                ch.code in 0x06DF..0x06E4 -> Unit
                ch.code == 0x06E7 || ch.code == 0x06E8 -> Unit
                ch.code in 0x06EA..0x06ED -> Unit
                ch.code == 0x0640 -> Unit
                ch.code == 0x200C || ch.code == 0x200D ->
                    out.append(' ')
                ch == 'ي' || ch == 'ى' || ch == 'ئ' ||
                    ch == 'ے' -> out.append('ی')
                ch == 'ك' -> out.append('ک')
                ch == 'ه' || ch == 'ة' || ch == 'ھ' ->
                    out.append('ہ')
                ch == 'أ' || ch == 'إ' || ch == 'آ' ||
                    ch == 'ٱ' -> out.append('ا')
                ch == 'ؤ' -> out.append('و')
                ch == 'ء' -> Unit
                ch.code in 0x0660..0x0669 ->
                    out.append('0' + (ch.code - 0x0660))
                ch.code in 0x06F0..0x06F9 ->
                    out.append('0' + (ch.code - 0x06F0))
                else -> out.append(ch)
            }
        }
        return out.toString()
    }

    fun normalizeKey(text: String): String =
        foldScript(text).lowercase()
            // v4.21: "don't" == "dont" and "&" == "and", or a
            // spelling-variant re-upload bypasses tombstone,
            // mute and fingerprint keys alike.
            .replace(Regex("(?<=\\p{L})['’](?=\\p{L})"), "")
            .replace("&", " and ")
            .replace(Regex("[^\\p{L}\\p{M}\\p{N} ]"), " ") // v4.20 marks kept: कि != का
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() && it !in NOISE_WORDS }
            // v4.29: بے وفا is one word (bewafa); joining
            // the pair before alias canonicalisation keeps
            // Roman and Urdu spellings on one tombstone key.
            .let { tokens ->
                val joined = mutableListOf<String>()
                var i = 0
                while (i < tokens.size) {
                    if (i + 1 < tokens.size &&
                        tokens[i] == "بی" &&
                        tokens[i + 1] == "وفا"
                    ) {
                        joined += "بیوفا"
                        i += 2
                    } else {
                        joined += tokens[i]
                        i++
                    }
                }
                joined
            }
            // v4.26: Roman-Urdu and Urdu-script spellings
            // are one key (dil == دل, mohabbat == محبت),
            // token-exact, so a deleted song cannot return
            // by changing script. Stored old keys pass
            // through here too and canonicalise the same.
            .map { RomanUrduAliases.canonicalToken(it) }
            .joinToString(" ")

    // Tombstone-only extra noise (v4.10): a slowed/reverb/
    // live/cover re-upload of a deleted song is the same
    // song for the tombstone, but these words stay meaningful
    // for ordinary fingerprint/mute keys, so they are NOT
    // added to NOISE_WORDS.
    private val TOMBSTONE_NOISE_WORDS = setOf(
        "slowed", "reverb", "sped", "live", "cover",
        "karaoke", "instrumental",
        // v4.11: "(Official Music Video)" / "(Visualizer)"
        // re-uploads of a deleted song must not slip past
        // the tombstone. Tombstone-only: an ordinary title
        // containing "Music" keeps its fingerprint.
        "music", "visualizer", "officialmusicvideo",
        "officialvideo",
        // v4.21 variant re-uploads of a deleted song.
        "nightcore", "daycore", "spedup", "8d", "acoustic",
        "unplugged", "mashup", "bassboosted",
        // v4.22: qualifier variants of a deleted song.
        "piano", "guitar", "female", "male", "duet",
        "remastered", "remaster", "extended",
        // v4.50 Core 7: "(Extended Mix)" must
        // canonicalise to the deleted plain title.
        "mix",
        // v4.53 Core 6: Urdu-script variant dressing,
        // token-exact, folded forms (لائیو folds to
        // لاییو) — a deleted song returning as
        // "دل لائیو" / "دل کور" / "دل سلو ریورب" is
        // the same song for the tombstone, exactly
        // like live/cover/slowed/reverb. Substring
        // never counts: کورس keeps its identity.
        "لاییو", "کور", "سلو", "ریورب",
    )

    // Tempo-shifting variant marks only (v4.11): these earn
    // the wider duration window; music/visualizer suffixes
    // do not change length, so they keep the tight rule.
    private val TOMBSTONE_VARIANT_WORDS = setOf(
        "slowed", "reverb", "sped", "live", "cover",
        "karaoke", "instrumental", "remix",
        "nightcore", "daycore", "spedup", "8d", "acoustic",
        "unplugged", "mashup", "bassboosted",
        "piano", "guitar", "female", "male", "duet",
        "remastered", "remaster", "extended",
        // v4.53 Core 6: Urdu variant marks earn the
        // same wider duration window (folded forms).
        // آفیشل/ویڈیو/آڈیو/گانا do not — dressing
        // does not change length.
        "لاییو", "ریمکس", "کور", "سلو", "ریورب",
    )

    private fun stripTombstoneNoise(key: String): String =
        // v4.21: "Bass Boosted" two-token variant.
        // v4.22: "Sped Up"/"Slowed Down"/"Radio Edit"/
        // "Original Mix" two-token variants, and a
        // feat./ft. tail ("Song feat X" == "Song").
        key.replace(Regex("\\bbass boosted\\b"), " ")
            .replace(Regex("\\bsped up\\b"), " ")
            .replace(Regex("\\bslowed down\\b"), " ")
            .replace(Regex("\\bradio edit\\b"), " ")
            .replace(Regex("\\boriginal mix\\b"), " ")
            .replace(Regex("\\b(feat|ft|featuring)\\b.*$"), " ")
            .split(' ')
            .filter {
                it.isNotBlank() && it !in TOMBSTONE_NOISE_WORDS
            }
            // v4.53 Core 6: one TRAILING گانا is upload
            // dressing ("دل گانا" == "دل"), stripped
            // after the noise above so "دل گانا لائیو"
            // canonicalises too. A leading/mid-title
            // گانا is a real word and stays; a lone
            // گانا stays for the noise-only bucket.
            .let { tokens ->
                if (tokens.size > 1 &&
                    tokens.last() == "گانا"
                ) {
                    tokens.dropLast(1)
                } else {
                    tokens
                }
            }
            .joinToString(" ")

    /**
     * Canonical tombstone title key (v4.10): normalized,
     * tombstone noise stripped, and a leading artist
     * prefix ("Artist - Song") removed so the same
     * deleted song matches with or without the prefix.
     */
    fun tombstoneTitleKey(title: String, artist: String): String {
        // v4.22: feat./ft. tail stripped before normalize
        // eats the marker word itself.
        val noFeat = title.replace(
            Regex(
                "(?i)\\b(feat\\.?|ft\\.?|featuring)\\b.*$",
            ),
            " ",
        )
        var tokens = stripTombstoneNoise(normalizeKey(noFeat))
            .split(' ').filter { it.isNotBlank() }
        val artistTokens = stripTombstoneNoise(
            normalizeKey(artist),
        ).split(' ').filter { it.isNotBlank() }
        tokens = stripArtistAffix(tokens, artistTokens)
        return tokens.joinToString(" ")
    }

    /**
     * Noise-only title (v4.24): "Live", "Cover", "Music"
     * and their kin carry no song identity once variant
     * noise strips. They share one bucket per artist, so
     * deleting "Live" also blocks the "Cover" re-upload
     * instead of each noise word slipping past alone.
     */
    fun isNoiseOnlyTitle(title: String): Boolean {
        val tokens = foldScript(title).lowercase()
            .replace(Regex("[^\\p{L}\\p{M}\\p{N}]"), " ")
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }
        return tokens.isNotEmpty() && tokens.all {
            it in NOISE_WORDS ||
                it in TOMBSTONE_NOISE_WORDS ||
                // v4.53 Core 6: a title that is only
                // گانا (plus dressing) carries no song
                // identity, like a lone "Song". With a
                // real word beside it, it is not
                // noise-only and keeps that identity.
                it == "گانا"
        }
    }

    /** Bucket key for a noise-only title, else null. */
    fun noiseOnlyTitleKey(title: String): String? =
        if (isNoiseOnlyTitle(title)) "__noise__" else null

    /**
     * Symbol/emoji-only title bucket (v4.27): such a title
     * normalises blank, so its tombstone used to vanish
     * while addTombstone still reported success. Artist +
     * duration + category scope the bucket.
     */
    fun symbolOnlyTitleKey(title: String): String? =
        if (title.isNotBlank() &&
            normalizeKey(title).isBlank() &&
            !isNoiseOnlyTitle(title)
        ) {
            "__symbol__"
        } else {
            null
        }

    /**
     * Artist prefix ("Artist - Song") and suffix
     * ("Song - Artist", v4.14) both strip, so the same
     * deleted song matches either upload naming.
     */
    private fun stripArtistAffix(
        tokens: List<String>,
        artistTokens: List<String>,
    ): List<String> {
        if (artistTokens.isEmpty() ||
            tokens.size <= artistTokens.size
        ) {
            return tokens
        }
        var result = tokens
        if (result.subList(0, artistTokens.size) ==
            artistTokens
        ) {
            result = result.drop(artistTokens.size)
        }
        if (result.size > artistTokens.size &&
            result.subList(
                result.size - artistTokens.size, result.size,
            ) == artistTokens
        ) {
            result = result.dropLast(artistTokens.size)
        }
        return result
    }

    /** Canonical form of a stored tombstone title key. */
    private fun canonicalStoredTitleKey(
        titleKey: String,
        artistKey: String,
    ): String {
        // Stored keys predate script folding (v4.14): fold
        // them too so an old Urdu-spelling tombstone still
        // guards an Arabic-spelling re-upload.
        val tokens = stripTombstoneNoise(
            normalizeKey(titleKey),
        ).split(' ').filter { it.isNotBlank() }
        val artistTokens = stripTombstoneNoise(
            normalizeKey(artistKey),
        ).split(' ').filter { it.isNotBlank() }
        return stripArtistAffix(tokens, artistTokens)
            .joinToString(" ")
    }

    /**
     * Duration tolerance (v4.10): exact title+artist earns
     * a wider window (slowed/sped re-uploads shift length);
     * anything less exact keeps the tight 3s rule.
     */
    fun durationWithinTolerance(
        durationA: Long,
        durationB: Long,
        exactTitleArtist: Boolean,
        variantNoise: Boolean = false,
    ): Boolean {
        if (durationA <= 0L || durationB <= 0L) return true
        val diff = kotlin.math.abs(durationA - durationB)
        // Plain exact title keeps the tight rule: a plain
        // 270s upload is a different recording from the
        // deleted 240s one (v4.09). Only a variant-marked
        // title (slowed/sped/live...) earns the wider
        // window its tempo shift explains.
        if (!exactTitleArtist || !variantNoise) return diff <= 3L
        val longer = maxOf(durationA, durationB)
        val shorter = minOf(durationA, durationB)
        val wider = maxOf(
            15L,
            (longer * 0.25).toLong(),
        )
        // v4.50 Core 7: a real tempo shift outruns the
        // 25% window — a deleted 240s song returns as a
        // 369s slowed or 480s extended cut and slipped
        // past. Exact canonical title + artist + variant
        // mark may stretch to twice the length (half
        // speed / extended mix, plus a small tail); past
        // that it is a different recording (compilation,
        // loop) and stays allowed.
        return diff <= wider || longer <= shorter * 2L + 15L
    }

    /** Title carries a slowed/sped/live-style variant mark. */
    fun hasTombstoneNoise(title: String): Boolean =
        // v4.20: raw folded tokens — normalizeKey strips
        // "remix" as noise, so a Remix re-upload of a
        // deleted song never earned the variant window
        // and slipped past on duration.
        foldScript(title).lowercase()
            .replace(Regex("[^\\p{L}\\p{M}\\p{N}]"), " ")
            .split(Regex("\\s+"))
            .let { tokens ->
                tokens.any { it in TOMBSTONE_VARIANT_WORDS } ||
                    tokens.zipWithNext().any {
                        (it.first == "bass" && it.second == "boosted") ||
                            (it.first == "sped" && it.second == "up") ||
                            (it.first == "slowed" &&
                                it.second == "down") ||
                            (it.first == "radio" &&
                                it.second == "edit") ||
                            (it.first == "original" &&
                                it.second == "mix")
                    }
            }

    /** Pre-v4.20 key form (combining marks stripped). */
    fun stripCombiningMarks(key: String): String =
        key.replace(Regex("\\p{M}"), "")

    /** Pre-v4.08 key, kept only to match old tombstones/mutes. */
    fun legacyNormalizeKey(text: String): String =
        text.lowercase()
            .replace(Regex("[^a-z0-9\\u0600-\\u06FF ]"), " ")
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() && it !in NOISE_WORDS }
            .joinToString(" ")

    fun tombstoneFor(
        title: String,
        artist: String,
        durationSec: Long,
        category: ContentCategory? = null,
    ): AiTombstone = AiTombstone(
        // v4.24: noise-only title stores its bucket, so
        // addTombstone/fromJson keep it instead of
        // silently dropping a blank title key.
        titleKey = noiseOnlyTitleKey(title)
            ?: symbolOnlyTitleKey(title)
            ?: tombstoneTitleKey(title, artist),
        artistKey = canonicalSourceKey(artist)
            .ifBlank { normalizeKey(artist) },
        durationSec = durationSec.coerceAtLeast(0L),
        category = category,
    )

    /**
     * Candidate fingerprint (v3.71): normalized title +
     * artist, so the same recording re-uploaded under a
     * new videoId is recognised before it can be picked
     * twice in one batch or against the library.
     */
    fun fingerprintKey(title: String, artist: String): String =
        normalizeKey(title) + "|" +
            canonicalSourceKey(artist)

    /**
     * Same fingerprint AND durations within 3 seconds
     * when both are known (unknown duration never proves
     * a different recording on its own).
     */
    fun sameFingerprint(
        titleA: String, artistA: String, durationA: Long,
        titleB: String, artistB: String, durationB: Long,
    ): Boolean {
        val keyA = fingerprintKey(titleA, artistA)
        if (keyA == "|" || keyA != fingerprintKey(titleB, artistB)) {
            return false
        }
        return durationWithinTolerance(
            durationA, durationB, exactTitleArtist = true,
            variantNoise = hasTombstoneNoise(titleA) ||
                hasTombstoneNoise(titleB),
        )
    }

    /**
     * Owned variant duplicate (v4.24): the library's
     * "Dil" already covers "Dil (Slowed)", "Dil Live"
     * and "Dil Piano Version" from the same source, so
     * AI must not download the variant again. A plain
     * same-title recording at a genuinely different
     * duration stays allowed (tight rule), and a variant
     * far outside its tempo window does too.
     */
    fun sameOwnedVariant(
        titleA: String, artistA: String, durationA: Long,
        titleB: String, artistB: String, durationB: Long,
    ): Boolean {
        if (sameFingerprint(
                titleA, artistA, durationA,
                titleB, artistB, durationB,
            )
        ) {
            return true
        }
        val keyA = noiseOnlyTitleKey(titleA)
            ?: tombstoneTitleKey(titleA, artistA)
        val keyB = noiseOnlyTitleKey(titleB)
            ?: tombstoneTitleKey(titleB, artistB)
        if (keyA.isBlank() || keyA != keyB) return false
        if (!artistKeysMatch(
                canonicalSourceKey(artistA),
                canonicalSourceKey(artistB),
            )
        ) {
            return false
        }
        return durationWithinTolerance(
            durationA, durationB, exactTitleArtist = true,
            variantNoise = hasTombstoneNoise(titleA) ||
                hasTombstoneNoise(titleB),
        )
    }

    /** Whole-token sequence match, never substring (v4.09). */
    fun tokenBoundaryContains(
        haystackKey: String,
        needleKey: String,
    ): Boolean {
        val haystack = haystackKey.split(' ')
            .filter { it.isNotBlank() }
        val needle = needleKey.split(' ')
            .filter { it.isNotBlank() }
        if (needle.isEmpty() || needle.size > haystack.size) {
            return false
        }
        return (0..haystack.size - needle.size).any { start ->
            haystack.subList(start, start + needle.size) == needle
        }
    }

    fun artistKeysMatch(a: String, b: String): Boolean =
        a.isBlank() || b.isBlank() || a == b ||
            tokenBoundaryContains(a, b) ||
            tokenBoundaryContains(b, a)

    /**
     * Taste evidence match (v4.11): unlike the tombstone
     * rule above, a blank artist proves NOTHING here. An
     * unknown-category candidate must never enter a section
     * because its uploader was missing, and "Ali" must not
     * match inside "Khalid" — token boundaries both ways.
     */
    fun artistEvidenceMatch(a: String, b: String): Boolean =
        a.isNotBlank() && b.isNotBlank() &&
            (a == b || tokenBoundaryContains(a, b) ||
                tokenBoundaryContains(b, a))

    /** One tombstone identity incl. duration (v4.09). */
    fun tombstoneIdentity(stone: AiTombstone): String =
        listOf(
            // v4.26: Roman/Urdu spellings of one deleted
            // song are one tombstone row, not two.
            if (stone.titleKey == "__noise__") {
                stone.titleKey
            } else {
                canonicalStoredTitleKey(
                    stone.titleKey, stone.artistKey,
                ).ifBlank { stone.titleKey }
            },
            canonicalSourceKey(stone.artistKey)
                .ifBlank { stone.artistKey },
            stone.category?.name ?: "",
            stone.durationSec.toString(),
        ).joinToString("|")

    /**
     * Retention never silently evicts a deleted song at the
     * old 5,000 cap; exact duplicates collapse, different
     * durations stay. The vault byte cap remains the guard.
     */
    fun retainTombstones(
        stones: List<AiTombstone>,
        max: Int = 50_000,
    ): List<AiTombstone> =
        stones.distinctBy { tombstoneIdentity(it) }
            .takeLast(max.coerceAtLeast(0))

    fun tombstoneMatches(
        stone: AiTombstone,
        title: String,
        artist: String,
        durationSec: Long = 0L,
        category: ContentCategory? = null,
    ): Boolean {
        val titleKey = normalizeKey(title)
        if (titleKey.isBlank() && !isNoiseOnlyTitle(title) &&
            symbolOnlyTitleKey(title) == null
        ) {
            return false
        }
        val legacyTitleKey = legacyNormalizeKey(title)
        val artistKey = canonicalSourceKey(artist)
        val legacyArtistKey = legacyNormalizeKey(artist)
        // v4.10 canonical: noise/prefix variants of the
        // same deleted song match; stored old keys are
        // canonicalised too, legacy comparison kept.
        val canonicalTitle = tombstoneTitleKey(title, artist)
        val canonicalStone = canonicalStoredTitleKey(
            stone.titleKey, stone.artistKey,
        )
        val titleMatches = stone.titleKey == titleKey ||
            (canonicalTitle.isNotBlank() &&
                canonicalStone == canonicalTitle) ||
            (legacyTitleKey.isNotBlank() &&
                stone.titleKey == legacyTitleKey) ||
            // v4.20: old stored keys lost combining marks;
            // they still guard the marked spelling.
            (canonicalTitle.isNotBlank() &&
                canonicalStone ==
                stripCombiningMarks(canonicalTitle)) ||
            // v4.24: noise-only bucket — deleted "Live"
            // blocks "Cover"/"Music" by the same artist.
            (isNoiseOnlyTitle(title) &&
                (stone.titleKey == "__noise__" ||
                    isNoiseOnlyTitle(stone.titleKey))) ||
            // v4.27 symbol-only bucket.
            (symbolOnlyTitleKey(title) != null &&
                stone.titleKey == "__symbol__")
        val foldedStoneArtist =
            canonicalSourceKey(stone.artistKey)
        val artistMatches =
            artistKeysMatch(stone.artistKey, artistKey) ||
                artistKeysMatch(foldedStoneArtist, artistKey) ||
                artistKeysMatch(stone.artistKey, legacyArtistKey)
        val exactTitleArtist = canonicalTitle.isNotBlank() &&
            (canonicalStone == canonicalTitle ||
                canonicalStone ==
                stripCombiningMarks(canonicalTitle)) &&
            foldedStoneArtist.isNotBlank() &&
            foldedStoneArtist == artistKey
        return (stone.category == null || category == null ||
            stone.category == category) &&
            titleMatches &&
            artistMatches &&
            durationWithinTolerance(
                stone.durationSec, durationSec,
                exactTitleArtist,
                variantNoise = hasTombstoneNoise(title),
            )
    }

    /**
     * Same song again? Title key must match, artist key must
     * match or be unknown on one side, and durations must be
     * within 3 seconds when both are known.
     */
    fun isTombstoned(
        title: String,
        artist: String,
        durationSec: Long,
        tombstones: List<AiTombstone>,
        category: ContentCategory? = null,
    ): Boolean = tombstones.any { stone ->
        tombstoneMatches(
            stone, title, artist, durationSec, category,
        )
    }

    /**
     * Anti-Mix Firewall (v3.71 unknown-aware): a candidate
     * the AI classifier puts in another category — or in
     * NO category (unknown, never Songs by default) — is
     * never auto-downloaded. When it still matches the
     * taste (liked artist or mood) it goes to Review
     * instead of being silently dropped, so the user
     * decides. An unknown candidate by a liked artist of
     * this exact category carries category-scoped taste
     * evidence and ranks normally, so it is not held here.
     */
    fun reviewCandidates(
        candidates: List<SearchResult>,
        profile: AiCategoryProfile,
        excludedIds: Set<String>,
        tombstones: List<AiTombstone>,
        mutedSources: Set<String>,
        dismissedIds: Set<String> = emptySet(),
    ): List<AiReviewItem> {
        // v4.11: token-boundary evidence, never substring —
        // liked "Ali" must not claim "Khalid", and a blank
        // uploader is not evidence at all.
        val likedArtistKeys = profile.artists.map {
            canonicalSourceKey(it.first)
        }.filter { it.isNotBlank() }
        fun likedArtist(result: SearchResult): Boolean =
            likedArtistKeys.any { artistKey ->
                artistEvidenceMatch(
                    artistKey, canonicalSourceKey(result.artist),
                ) || tokenBoundaryContains(
                    normalizeKey(result.title), artistKey,
                )
            }
        return candidates
            .mapNotNull { result ->
                if (result.videoId.isBlank() ||
                    result.videoId in excludedIds ||
                    // Category-scoped dismiss (v3.81); a
                    // legacy bare id still honours everywhere.
                    result.videoId in dismissedIds ||
                    (result.videoId + "|" +
                        profile.category.name) in dismissedIds ||
                    isTombstoned(
                        result.title, result.artist,
                        result.durationSec, tombstones,
                        profile.category,
                    ) ||
                    isMutedSource(
                        result.artist, profile.category,
                        mutedSources,
                    ) ||
                    // v4.19: Review must not show a row the
                    // common gate will always refuse, nor a
                    // short/live upload.
                    isMutedInTitle(
                        result.title, profile.category,
                        mutedSources,
                    ) ||
                    !AiSongsPolicy.passesDurationLiveGate(
                        result, profile.category,
                    )
                ) {
                    return@mapNotNull null
                }
                // v4.53 Core 5: conflicting Naat +
                // Qawwali evidence is unknown here,
                // never Qawwali first-wins — and unlike
                // a plain unknown, a liked artist does
                // NOT clear it: it is doubtful, so a
                // taste match holds it for Review and
                // the user picks the section.
                val conflict = ContentCategoryClassifier
                    .hasConflictingStrongEvidence(
                        result.title, result.artist,
                    )
                val detected = ContentCategoryClassifier
                    .classifyForAiUnambiguous(
                        result.title, result.artist,
                    )
                val doubtful = when {
                    conflict -> true
                    detected == profile.category -> false
                    detected == null && likedArtist(result) ->
                        false
                    else -> true
                }
                if (!doubtful) return@mapNotNull null
                val tasteMatch = likedArtist(result) ||
                    AiSongsPolicy.moodsIn(
                        "${result.title} ${result.artist}",
                    ).any { mood ->
                        profile.moods.any { it.first == mood }
                    }
                if (!tasteMatch) return@mapNotNull null
                AiReviewItem(
                    videoId = result.videoId,
                    title = result.title,
                    artist = result.artist,
                    durationSec = result.durationSec,
                    wantedCategory = profile.category,
                    detectedCategory = detected
                        ?: profile.category,
                    sourceQuery = "",
                    unknownCategory = detected == null,
                )
            }
            .distinctBy { it.videoId }
            .take(3)
    }

    /**
     * Kyun Chuna: one Roman Urdu line from the real signal
     * that picked this song — never an invented reason.
     */
    fun reasonFor(
        result: SearchResult,
        profile: AiCategoryProfile,
    ): String {
        val artist = profile.artists.firstOrNull {
            it.first.equals(result.artist.trim(), true) ||
                result.title.contains(it.first, true)
        }?.first
        if (artist != null) {
            return "Kyun chuna: aap $artist sunte hain, " +
                "yeh unhi ke andaaz ka hai."
        }
        val mood = AiSongsPolicy.moodsIn(
            "${result.title} ${result.artist}",
        ).firstOrNull { candidate ->
            profile.moods.any { it.first == candidate }
        }
        if (mood != null) {
            return "Kyun chuna: aap ka $mood mood " +
                "library mein zyada hai."
        }
        val genre = profile.genres.firstOrNull {
            result.title.contains(it.first, true)
        }?.first
        if (genre != null) {
            return "Kyun chuna: aap ki pasand wala " +
                "$genre andaaz hai."
        }
        return "Kyun chuna: aap ki library ke andaaz " +
            "se qareeb hai."
    }

    /** Play-percent verdict: -1 dislike, 0 mild, +1 like. */
    fun playPercentVerdict(percent: Int): Int = when {
        percent in 0 until EARLY_SKIP_PERCENT -> -1
        percent >= LIKED_PERCENT -> 1
        else -> 0
    }

    // v4.23: canonical source — "X", "X - Topic",
    // "X VEVO" and "X feat. Y" are one muted source, or
    // three deletes split across spellings and the mute
    // never triggers / the deleted style returns.
    fun canonicalSourceKey(rawKey: String): String {
        var tokens = normalizeKey(
            rawKey.replace(
                Regex("(?i)\\b(feat\\.?|ft\\.?|featuring)\\b.*$"),
                " ",
            ),
        ).split(' ').filter { it.isNotBlank() }
        while (tokens.size > 1 &&
            tokens.last() in setOf(
                "topic", "vevo", "official", "music",
            )
        ) {
            tokens = tokens.dropLast(1)
        }
        // v4.29: merged channel dressing — SingerMusic,
        // SingerVEVO, SingerOfficial, SingerTopic are the
        // same source as Singer. Strip only when a real
        // artist prefix remains, so an artist literally
        // named "Music"/"VEVO" is never overblocked.
        if (tokens.size == 1) {
            val only = tokens.single()
            for (suffix in listOf(
                "official", "music", "vevo", "topic",
            )) {
                if (only.length > suffix.length + 2 &&
                    only.endsWith(suffix)
                ) {
                    return only.dropLast(suffix.length)
                }
            }
        }
        return tokens.joinToString(" ")
    }

    fun sourceKey(artist: String): String =
        canonicalSourceKey(artist)

    /** Scoped mute key: "SONGS|artist" (v3.69). */
    fun scopedSourceKey(
        artist: String,
        category: ContentCategory,
    ): String = category.name + "|" + sourceKey(artist)

    /**
     * Is this source muted in [category]? [mutedKeys] holds
     * scoped keys plus legacy plain keys (which mute every
     * category, migration-safe).
     */
    fun isMutedSource(
        artist: String,
        category: ContentCategory,
        mutedKeys: Set<String>,
    ): Boolean {
        val key = sourceKey(artist)
        if (key.isBlank()) return false
        val legacy = legacyNormalizeKey(artist)
        // Stored keys may predate canonicalisation (v4.23):
        // compare canonical forms, scoped and legacy alike.
        return mutedKeys.any { stored ->
            val scoped = stored.startsWith(category.name + "|")
            val storedKey = when {
                scoped -> stored.removePrefix(category.name + "|")
                "|" in stored -> return@any false
                else -> stored
            }
            canonicalSourceKey(storedKey) == key ||
                storedKey == legacy
        }
    }

    /**
     * Muted artist named in the TITLE (v4.12): a muted
     * source re-uploaded by an unknown channel must not
     * slip the gate. Scoped keys only count in their own
     * category; legacy plain keys count everywhere.
     */
    fun isMutedInTitle(
        title: String,
        category: ContentCategory,
        mutedKeys: Set<String>,
    ): Boolean {
        val titleKey = normalizeKey(title)
        if (titleKey.isBlank()) return false
        return mutedKeys.any { key ->
            val scoped = key.startsWith(category.name + "|")
            val artistKey = canonicalSourceKey(when {
                scoped -> key.removePrefix(category.name + "|")
                "|" in key -> return@any false
                else -> key
            })
            artistKey.isNotBlank() &&
                tokenBoundaryContains(titleKey, artistKey)
        }
    }

    /** Active muted keys (scoped + legacy) for gate checks. */
    fun activeMutedKeys(muted: List<AiMutedSource>): Set<String> =
        muted.filter { it.active }.map { entry ->
            if (entry.category == null) {
                entry.sourceKey
            } else {
                entry.category.name + "|" + entry.sourceKey
            }
        }.toSet()

    enum class GateBlock {
        TOMBSTONE, MUTED_SOURCE, WRONG_CATEGORY,
        UNKNOWN_CATEGORY,
    }

    /**
     * The one common gate (v3.69, unknown-aware v3.71)
     * every AI download path passes — daily, Try More,
     * Review pick and Index pick: hard tombstone
     * (category-scoped), muted source (category-scoped),
     * and category truth. An explicit other category
     * blocks as [GateBlock.WRONG_CATEGORY]; NO explicit
     * evidence blocks as [GateBlock.UNKNOWN_CATEGORY]
     * (unknown is never Songs). For a Review pick the
     * user themselves chose the destination category, so
     * [userChoseCategory] skips only the classifier
     * check; tombstone/mute still block. [unknownAllowed]
     * is only for rows whose category was already chosen
     * when the row was created (a queued entry retry, or
     * an index entry whose stated category the caller
     * verified against this section): explicit mismatch
     * still blocks there. Returns the block reason, or
     * null = allowed.
     */
    fun gateBlock(
        title: String,
        artist: String,
        durationSec: Long,
        category: ContentCategory,
        tombstones: List<AiTombstone>,
        mutedKeys: Set<String>,
        userChoseCategory: Boolean = false,
        unknownAllowed: Boolean = false,
    ): GateBlock? {
        if (isTombstoned(
                title, artist, durationSec, tombstones, category,
            )
        ) {
            return GateBlock.TOMBSTONE
        }
        if (isMutedSource(artist, category, mutedKeys) ||
            isMutedInTitle(title, category, mutedKeys)
        ) {
            return GateBlock.MUTED_SOURCE
        }
        // Manual Review pick: the user chose the
        // section, so even conflicting evidence may
        // land there — tombstone/mute above still
        // blocked first (v4.53 Core 5).
        if (userChoseCategory) return null
        // v4.53 Core 5: conflicting Naat + Qawwali
        // evidence is unknown, and unknownAllowed
        // (a queued/index retry) never admits it —
        // only the user's own pick above does.
        if (ContentCategoryClassifier
                .hasConflictingStrongEvidence(title, artist)
        ) {
            return GateBlock.UNKNOWN_CATEGORY
        }
        val detected = ContentCategoryClassifier
            .classifyForAiUnambiguous(title, artist)
        return when {
            detected == category -> null
            detected == null && unknownAllowed -> null
            detected == null -> GateBlock.UNKNOWN_CATEGORY
            else -> GateBlock.WRONG_CATEGORY
        }
    }

    data class SourceScore(
        val sourceKey: String,
        val category: ContentCategory? = null,
        val brought: Int,
        val liked: Int,
        val deleted: Int,
        val score: Int,
        val muted: Boolean,
    )

    /**
     * Source Audit: per channel/artist score from the AI
     * record, per category (v3.69 — a Songs source's deletes
     * never mute it in Naat). Liked/kept/full-played raise
     * it, deleted and user-removed lower it; 14-day cleanup
     * removals never count against a source. Three deletes
     * past the unmute baseline mute the source.
     */
    fun sourceScores(
        rows: List<AiRecordRow>,
        muted: List<AiMutedSource>,
    ): List<SourceScore> =
        rows.groupBy {
            sourceKey(it.entry.artist) to it.entry.category
        }.filterKeys { it.first.isNotBlank() }
            .map { (keyCat, group) ->
                val (key, category) = keyCat
                val liked = group.count {
                    it.liked || it.kept || it.fullPlays > 0
                }
                val deleted = group.count {
                    it.deleted ||
                        (it.removed && !it.cleanupRemoved)
                }
                val entries = muted.filter {
                    canonicalSourceKey(it.sourceKey) == key &&
                        (it.category == null ||
                            it.category == category)
                }
                val baseline = entries
                    .maxOfOrNull { it.baselineDeletes } ?: 0
                val activelyMuted = entries.any { it.active } ||
                    deleted - baseline >= SOURCE_MUTE_DELETES
                SourceScore(
                    sourceKey = key,
                    category = category,
                    brought = group.size,
                    liked = liked,
                    deleted = deleted,
                    score = liked * 3 +
                        group.sumOf { it.fullPlays } * 2 -
                        group.sumOf { it.skips } -
                        deleted * 4,
                    muted = activelyMuted,
                )
            }
            .sortedByDescending { it.score }
            .let { scored ->
                // Orphan mutes stay reachable (v3.70): a
                // muted source whose AI entries aged out of
                // the record still shows, so it can always
                // be unmuted. Counts read 0 — nothing is
                // invented for a source with no rows left.
                val seen = scored.map {
                    it.sourceKey to it.category
                }.toSet()
                val orphans = muted
                    .filter { it.active }
                    .distinctBy { it.sourceKey to it.category }
                    .filter {
                        (it.sourceKey to it.category) !in seen &&
                            // A legacy mute already shown under
                            // a scoped row is not shown twice.
                            scored.none { row ->
                                row.sourceKey == canonicalSourceKey(it.sourceKey) &&
                                    it.category == null
                            }
                    }
                    .map { entry ->
                        SourceScore(
                            sourceKey = entry.sourceKey,
                            category = entry.category,
                            brought = 0,
                            liked = 0,
                            deleted = entry.deletes,
                            score = 0,
                            muted = true,
                        )
                    }
                scored + orphans
            }

    /**
     * Scores the UI must show (v3.70 Boundary): every muted
     * source stays reachable for unmute, however low its
     * score, plus the best of the rest up to [limit]. The
     * old plain top-5 could bury a muted source below the
     * fold with no way to unmute it.
     */
    fun visibleSourceScores(
        scores: List<SourceScore>,
        limit: Int = 5,
    ): List<SourceScore> {
        val muted = scores.filter { it.muted }
        val rest = scores.filter { !it.muted }
            .take((limit - muted.size).coerceAtLeast(0))
        return muted + rest
    }

    /** Scoped vs legacy tombstones for one category. */
    data class TombstoneCounts(
        /** Tombstones scoped to exactly this category. */
        val scoped: Int,
        /** Legacy unscoped: guard every category. */
        val legacy: Int,
    ) {
        /** All tombstones blocking this category. */
        val blocking: Int get() = scoped + legacy
    }

    fun tombstoneCounts(
        tombstones: List<AiTombstone>,
        category: ContentCategory,
    ): TombstoneCounts = TombstoneCounts(
        scoped = tombstones.count { it.category == category },
        legacy = tombstones.count { it.category == null },
    )

    /**
     * Clear ONLY this category's scoped tombstones (v3.70
     * Boundary). Legacy unscoped tombstones guard every
     * category, so clearing them from one section would
     * silently unblock deleted songs in the other
     * sections too; they stay until explicitly restored
     * or learning is reset. Muted sources are untouched:
     * tombstone and mute block independently.
     */
    fun clearScopedTombstones(
        tombstones: List<AiTombstone>,
        category: ContentCategory,
    ): List<AiTombstone> =
        tombstones.filter { it.category != category }

    /** Rows shown for single unblock in one section. */
    const val TOMBSTONE_LIST_LIMIT = 50

    /**
     * Single-unblock list (v4.34): this category's scoped
     * tombstones plus legacy unscoped ones (they block
     * this section too, so hiding them would leave no
     * honest way to allow one back). Other categories'
     * scoped rows never appear here. Newest first by
     * [AiTombstone.atMs], capped so a huge store cannot
     * flood the section; the counts above the list still
     * tell the whole truth.
     */
    fun visibleTombstones(
        tombstones: List<AiTombstone>,
        category: ContentCategory,
        limit: Int = TOMBSTONE_LIST_LIMIT,
    ): List<AiTombstone> = tombstones
        .filter { it.category == category || it.category == null }
        .sortedByDescending { it.atMs }
        .take(limit.coerceAtLeast(0))

    /**
     * Remove exactly the row(s) with this identity
     * (v4.34 single unblock). Identity includes title,
     * artist, category scope and duration, so a same-title
     * row at another duration or in another section stays
     * blocked. Duplicate rows sharing the identity all go:
     * leaving one behind would keep blocking while the UI
     * claimed the song was allowed again.
     */
    fun withoutTombstoneIdentity(
        tombstones: List<AiTombstone>,
        identity: String,
    ): List<AiTombstone> = tombstones.filterNot {
        tombstoneIdentity(it) == identity
    }

    /** How a tombstone row's title may be shown (v4.34). */
    enum class TombstoneLabelKind {
        /** Stored title key, shown exactly as stored. */
        KEY,

        /** "__noise__" bucket: label it, never show raw. */
        NOISE_ONLY,

        /** "__symbol__" bucket: label it, never show raw. */
        SYMBOL_ONLY,
    }

    fun tombstoneLabelKind(
        stone: AiTombstone,
    ): TombstoneLabelKind = when (stone.titleKey) {
        "__noise__" -> TombstoneLabelKind.NOISE_ONLY
        "__symbol__" -> TombstoneLabelKind.SYMBOL_ONLY
        else -> TombstoneLabelKind.KEY
    }

    /**
     * Sources that crossed the mute line (3 deletes past
     * their unmute baseline) and are not actively muted yet.
     * An unmuted source with only its old deletes never
     * re-mutes (v3.69 baseline fix).
     */
    fun newlyMuted(
        rows: List<AiRecordRow>,
        muted: List<AiMutedSource>,
    ): List<AiMutedSource> =
        sourceScores(rows, muted)
            .filter { score ->
                val baseline = muted.filter {
                    canonicalSourceKey(it.sourceKey) == score.sourceKey &&
                        (it.category == null ||
                            it.category == score.category)
                }.maxOfOrNull { it.baselineDeletes } ?: 0
                score.deleted - baseline >= SOURCE_MUTE_DELETES &&
                    muted.none {
                        it.active &&
                            canonicalSourceKey(it.sourceKey) == score.sourceKey &&
                            (it.category == null ||
                                it.category == score.category)
                    }
            }
            .map { score ->
                val baseline = muted.filter {
                    canonicalSourceKey(it.sourceKey) == score.sourceKey &&
                        (it.category == null ||
                            it.category == score.category)
                }.maxOfOrNull { it.baselineDeletes } ?: 0
                AiMutedSource(
                    sourceKey = score.sourceKey,
                    deletes = score.deleted,
                    category = score.category,
                    baselineDeletes = baseline,
                    active = true,
                )
            }

    /**
     * 14-day cleanup candidates: AI songs still in the
     * library, never played, brought at least 14 days ago.
     * Only ever shown for a user-confirmed cleanup, and a
     * cleanup removal is its own reason (v3.69): no
     * tombstone, no source penalty, no taste penalty.
     */
    fun staleAiSongs(
        rows: List<AiRecordRow>,
        nowMs: Long = System.currentTimeMillis(),
    ): List<AiRecordRow> = rows.filter { row ->
        row.song != null && !row.deleted && !row.removed &&
            row.plays == 0 && row.fullPlays == 0 &&
            !row.liked && !row.kept &&
            row.entry.addedAtMs > 0 &&
            nowMs - row.entry.addedAtMs >=
            STALE_DAYS * 24 * 60 * 60 * 1000
    }

    enum class ArcSlot { WARM_UP, HIGH_ENERGY, CLASSIC, COOL_DOWN }

    const val ARC_MAX = 5

    /**
     * Measured energy 0..1, or null when unknown (v3.69):
     * non-finite values are unknown, finite ones are
     * clamped, BPM is finite-checked and clamped, and mood
     * words only speak when they really say party/chill.
     * Unknown is never dressed up as high energy.
     */
    fun arcEnergy(
        song: Song,
        nowMs: Long = System.currentTimeMillis(),
    ): Double? {
        // Fingerprint (v3.79): a replaced file's old
        // measurement must not label the new file; mood
        // words below may still speak honestly.
        val fingerprintOk = com.offerpk.musicdownloader
            .playback.DjFingerprint.matches(song)
        if (fingerprintOk) {
        // Freshness/range truth (v3.75): a timestamped
        // measurement reads through AutoDJ freshness —
        // stale or out-of-range (60..180) is unknown here
        // too, never a false high/cool label. Legacy rows
        // with no timestamp keep their old trusted reading
        // (zero regression for pre-v3.72 libraries).
        if (song.djAnalyzedAt == null) {
            song.djEnergy?.takeIf { it.isFinite() }?.let {
                return it.toDouble().coerceIn(0.0, 1.0)
            }
            song.djBpm?.takeIf {
                it.isFinite() && it in 60f..180f
            }?.let {
                return ((it - 60f) / 120f)
                    .coerceIn(0f, 1f).toDouble()
            }
        }
        com.offerpk.musicdownloader.playback.AutoDjFreshness
            .effectiveEnergy(
                song.djBpm, song.djEnergy, song.djAnalyzedAt, nowMs,
            )?.let {
                return it.toDouble().coerceIn(0.0, 1.0)
            }
        com.offerpk.musicdownloader.playback.AutoDjFreshness
            .effectiveBpm(song.djBpm, song.djAnalyzedAt, nowMs)
            ?.let {
                return ((it - 60f) / 120f)
                    .coerceIn(0f, 1f).toDouble()
            }
        }
        val moods = AiSongsPolicy.moodsIn(song.title)
        return when {
            "party" in moods || "workout" in moods -> 0.85
            "chill" in moods || "sad" in moods -> 0.2
            "classic" in moods -> 0.45
            else -> null
        }
    }

    /**
     * Mini Radio Arc (v3.69 Pure Flow, v3.70 Boundary): at
     * most [ARC_MAX] songs, ONE named category only — the
     * category is required, never null, so an arc can never
     * be built across sections by a caller forgetting it.
     * Playable-first dedupe: category, trash and the file
     * check run BEFORE an id/videoId is claimed, so a
     * missing-file first copy can no longer shadow the
     * playable duplicate behind it. Ordered warm-up ->
     * high-energy -> classic -> cool-down; a slot label is
     * only used when the energy really earns it: unknown
     * energy sits in Classic, never false HIGH. Input order
     * (newest AI first) decides which five make the arc,
     * and the caller feeds the whole section pool, not
     * only the newest display page.
     */
    fun arcOrder(
        songs: List<Song>,
        category: ContentCategory,
        fileExists: (Song) -> Boolean = { true },
    ): List<Pair<Song, ArcSlot>> {
        val seenIds = mutableSetOf<Long>()
        val seenVideoIds = mutableSetOf<String>()
        val pool = songs.filter { song ->
            song.category == category.name &&
                song.trashedAt == null &&
                fileExists(song) &&
                seenIds.add(song.id) &&
                (song.videoId.isBlank() ||
                    seenVideoIds.add(song.videoId))
        }.take(ARC_MAX)
        if (pool.size <= 1) {
            return pool.map { it to ArcSlot.CLASSIC }
        }
        val energy = pool.associateWith { arcEnergy(it) }
        val known = pool.filter { energy[it] != null }
            .sortedBy { energy[it] }
        val remaining = pool.toMutableList()
        var warmUp: Song? = null
        var coolDown: Song? = null
        var high: Song? = null
        // Warm-up + cool-down: the two gentlest, only when
        // they really are gentle.
        val gentle = known.filter { (energy[it] ?: 1.0) <= 0.55 }
        if (gentle.isNotEmpty()) {
            warmUp = gentle.first()
            remaining.remove(warmUp)
        }
        if (gentle.size >= 2) {
            coolDown = gentle[1].takeIf { it in remaining }
            coolDown?.let { remaining.remove(it) }
        }
        // High-energy: strongest remaining, only when it
        // really is high.
        val strongest = remaining
            .filter { energy[it] != null }
            .maxByOrNull { energy[it] ?: 0.0 }
        if (strongest != null &&
            (energy[strongest] ?: 0.0) >= 0.65
        ) {
            high = strongest
            remaining.remove(high)
        }
        // Classic middle: known gentlest first, unknown last
        // in input order — honest, never invented.
        val classic = remaining.sortedWith(
            compareBy<Song> { energy[it] == null }
                .thenBy { energy[it] ?: 0.0 },
        )
        return buildList {
            warmUp?.let { add(it to ArcSlot.WARM_UP) }
            high?.let { add(it to ArcSlot.HIGH_ENERGY) }
            classic.forEach { add(it to ArcSlot.CLASSIC) }
            coolDown?.let { add(it to ArcSlot.COOL_DOWN) }
        }
    }

    /**
     * Tap-to-play inside the arc (v3.70 Boundary): the arc
     * rotated to start at [start], validated first — every
     * song must still be in [category], untrashed, playable
     * and deduped by id and videoId, so a stale arc (song
     * moved section, file deleted, duplicate crept in)
     * never queues a wrong-section or dead track. When
     * [start] is not in the validated arc, the queue is
     * just [start] itself when it is valid in [category],
     * else empty: nothing plays rather than something
     * wrong.
     */
    fun rotatedArc(
        arcSongs: List<Song>,
        start: Song,
        category: ContentCategory,
        fileExists: (Song) -> Boolean = { true },
    ): List<Song> {
        fun valid(song: Song): Boolean =
            song.category == category.name &&
                song.trashedAt == null && fileExists(song)
        val seenIds = mutableSetOf<Long>()
        val seenVideoIds = mutableSetOf<String>()
        val clean = arcSongs.filter { song ->
            valid(song) && seenIds.add(song.id) &&
                (song.videoId.isBlank() ||
                    seenVideoIds.add(song.videoId))
        }
        val index = clean.indexOfFirst { it.id == start.id }
        return when {
            index >= 0 -> clean.drop(index) + clean.take(index)
            valid(start) -> listOf(start)
            else -> emptyList()
        }
    }
}

/**
 * Phone-only store for review/tombstone/mute state.
 * Writes go through the AI vault (v3.69): shared lock,
 * atomic unique-temp + fsync, last-good bak, corrupt
 * quarantine. Taste/tombstones never leave the phone.
 */
class AiGeminiIdeasStore(context: Context) {

    private val dir = File(context.noBackupFilesDir, "ai")
    private val file: File
        get() = File(dir, "ai-gemini-ideas.json")

    data class State(
        val review: List<AiReviewItem> = emptyList(),
        val tombstones: List<AiTombstone> = emptyList(),
        val muted: List<AiMutedSource> = emptyList(),
        /** Review rows the user dismissed: never re-offered. */
        val dismissedReviewIds: List<String> = emptyList(),
    )

    fun load(): State = loadChecked() ?: State()

    /**
     * Like [load], but null when the store exists and
     * cannot be read (v4.42) — distinct from a
     * genuinely absent/empty store, which reads as an
     * empty [State]. Fail-closed callers (the backup
     * missing-download offer) must use this: tombstones
     * that cannot be read are not "no tombstones".
     */
    fun loadChecked(): State? {
        val text = when (
            val outcome = AiVault.readOutcome(
                file, ::isValidSchema,
            )
        ) {
            is AiVault.ReadOutcome.Absent -> return State()
            is AiVault.ReadOutcome.Unreadable -> return null
            is AiVault.ReadOutcome.Text -> outcome.text
        }
        return runCatching {
            val root = JSONObject(text)
            fun <T> list(
                key: String,
                parse: (JSONObject) -> T?,
            ): List<T> {
                val array = root.optJSONArray(key) ?: JSONArray()
                return buildList {
                    for (i in 0 until array.length()) {
                        array.optJSONObject(i)?.let(parse)
                            ?.let { add(it) }
                    }
                }
            }
            State(
                review = list("review", AiReviewItem::fromJson),
                tombstones = list(
                    "tombstones", AiTombstone::fromJson,
                ),
                muted = list("muted", AiMutedSource::fromJson),
                dismissedReviewIds = buildList {
                    val array = root.optJSONArray("dismissedReview")
                        ?: JSONArray()
                    for (i in 0 until array.length()) {
                        array.optString(i).takeIf { it.isNotBlank() }
                            ?.let { add(it) }
                    }
                },
            )
        }.getOrNull()
    }

    /**
     * Fail-closed save (v4.43): an unreadable ideas
     * record holds tombstones/mutes we cannot see;
     * overwriting it from the empty fallback would
     * let removed songs return. Only explicit Reset
     * (delete) clears it; quarantine stays preserved.
     */
    fun save(state: State): AiVault.WriteResult =
        AiVault.locked {
            if (loadChecked() == null) {
                return@locked AiVault.storeUnreadable()
            }
            val root = JSONObject()
            .put(
                "review",
                JSONArray().apply {
                    AiGeminiIdeasPolicy
                        .retainReview(state.review)
                        .forEach { put(it.toJson()) }
                },
            )
            .put(
                "tombstones",
                JSONArray().apply {
                    AiGeminiIdeasPolicy.retainTombstones(state.tombstones, MAX_TOMBSTONES)
                        .forEach { put(it.toJson()) }
                },
            )
            .put(
                "muted",
                JSONArray().apply {
                    AiGeminiIdeasPolicy.retainMuted(state.muted, MAX_MUTED)
                        .forEach { put(it.toJson()) }
                },
            )
            .put(
                "dismissedReview",
                JSONArray().apply {
                    state.dismissedReviewIds
                        .takeLast(MAX_DISMISSED)
                        .forEach { put(it) }
                },
            )
            AiVault.writeResult(
                file, root.toString(), ::isValidSchema,
            )
        }

    fun addReview(items: List<AiReviewItem>) {
        if (items.isEmpty()) return
        AiVault.locked {
            val state = loadChecked() ?: return@locked
            val known = state.review.map {
                it.videoId + "|" + it.wantedCategory.name
            }.toSet()
            val dismissed = state.dismissedReviewIds.toSet()
            save(
                state.copy(
                    review = state.review + items.filter {
                        val key = it.videoId + "|" +
                            it.wantedCategory.name
                        key !in known && key !in dismissed &&
                            it.videoId !in dismissed
                    },
                ),
            )
        }
    }

    fun removeReview(
        videoId: String,
        category: ContentCategory? = null,
    ) {
        AiVault.locked {
            val state = loadChecked() ?: return@locked
            save(
                state.copy(
                    review = state.review.filter {
                        it.videoId != videoId ||
                            (category != null &&
                                it.wantedCategory != category)
                    },
                ),
            )
        }
    }

    /**
     * Dismiss = remembered exclusion for that category
     * only (v3.81); other sections may still offer it.
     */
    fun dismissReview(
        videoId: String,
        category: ContentCategory? = null,
    ) {
        AiVault.locked {
            val state = loadChecked() ?: return@locked
            val key = if (category == null) {
                videoId
            } else {
                videoId + "|" + category.name
            }
            save(
                state.copy(
                    review = state.review.filter {
                        it.videoId != videoId ||
                            (category != null &&
                                it.wantedCategory != category)
                    },
                    dismissedReviewIds =
                    (state.dismissedReviewIds + key).distinct(),
                ),
            )
        }
    }

    /**
     * Defer (v3.84): keep the row, mark it deferred so it
     * sorts last. Not a dismiss — no exclusion is learned
     * and the user can still pick a section any time.
     */
    fun deferReview(
        videoId: String,
        category: ContentCategory,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        AiVault.locked {
            val state = loadChecked() ?: return@locked
            save(
                state.copy(
                    review = state.review.map { item ->
                        if (item.videoId == videoId &&
                            item.wantedCategory == category
                        ) {
                            item.copy(deferredAtMs = nowMs)
                        } else {
                            item
                        }
                    },
                ),
            )
        }
    }

    fun addTombstone(stone: AiTombstone): AiVault.WriteResult {
        // v4.27: a blank key is not a tombstone; claiming
        // success let permanent delete proceed unguarded.
        if (stone.titleKey.isBlank()) {
            return AiVault.WriteResult.Failed(
                AiVault.FailReason.IO_ERROR,
            )
        }
        return AiVault.locked {
            // v4.43: a tombstone added over an
            // unreadable record would erase every
            // tombstone already in it. Refuse whole.
            val state = loadChecked()
                ?: return@locked AiVault.storeUnreadable()
            if (state.tombstones.any {
                    AiGeminiIdeasPolicy.tombstoneIdentity(it) ==
                        AiGeminiIdeasPolicy
                            .tombstoneIdentity(stone)
                }
            ) {
                return@locked AiVault.WriteResult.Ok
            }
            save(state.copy(tombstones = state.tombstones + stone))
        }
    }

    /**
     * Remove the tombstone matching this song in this
     * category (trash restore, v3.69): the song is back by
     * the user's own hand, so it may return. A legacy
     * unscoped tombstone for the same song is removed too —
     * restoring is the user's explicit undo.
     */
    fun removeTombstoneFor(
        title: String,
        artist: String,
        category: ContentCategory?,
        durationSec: Long = 0L,
    ) {
        if (AiGeminiIdeasPolicy.normalizeKey(title)
                .isBlank() &&
            AiGeminiIdeasPolicy.noiseOnlyTitleKey(title) == null &&
            AiGeminiIdeasPolicy.symbolOnlyTitleKey(title) == null
        ) return
        AiVault.locked {
            val state = loadChecked() ?: return@locked
            save(
                state.copy(
                    tombstones = state.tombstones.filterNot { stone ->
                        AiGeminiIdeasPolicy.tombstoneMatches(
                            stone, title, artist,
                            durationSec, category,
                        )
                    },
                ),
            )
        }
    }

    /**
     * Category move (v3.71): a tombstone scoped to the
     * song's old section follows the song to its new
     * section, so the same recording cannot auto-return
     * there as a re-upload. Legacy unscoped tombstones
     * already guard every section and stay as they are.
     * Nothing is deleted; muted sources are taste about
     * a source in a section and do not move with one song.
     */
    fun migrateTombstoneCategory(
        title: String,
        artist: String,
        from: ContentCategory,
        to: ContentCategory,
        durationSec: Long = 0L,
    ) {
        if (from == to) return
        if (AiGeminiIdeasPolicy.normalizeKey(title)
                .isBlank() &&
            AiGeminiIdeasPolicy.noiseOnlyTitleKey(title) == null &&
            AiGeminiIdeasPolicy.symbolOnlyTitleKey(title) == null
        ) return
        AiVault.locked {
            val state = loadChecked() ?: return@locked
            // v4.13: keep the old-section tombstone AND
            // add the target-section copy. Replacing it
            // let the deleted recording return in the
            // section it was moved from.
            val moved = state.tombstones.flatMap { stone ->
                if (stone.category == from &&
                    AiGeminiIdeasPolicy.tombstoneMatches(
                        stone, title, artist,
                        durationSec, from,
                    )
                ) {
                    listOf(stone, stone.copy(category = to))
                } else {
                    listOf(stone)
                }
            }.distinctBy {
                AiGeminiIdeasPolicy.tombstoneIdentity(it)
            }
            if (moved != state.tombstones) {
                save(state.copy(tombstones = moved))
            }
        }
    }

    fun addMuted(sources: List<AiMutedSource>) {
        if (sources.isEmpty()) return
        AiVault.locked {
            val state = loadChecked() ?: return@locked
            // Replace any same source+category entry (an
            // unmuted baseline becomes the active mute).
            fun canon(key: String): String =
                AiGeminiIdeasPolicy.canonicalSourceKey(key)
                    .ifBlank { key }
            val freshKeys = sources.map {
                canon(it.sourceKey) to it.category
            }.toSet()
            save(
                state.copy(
                    muted = state.muted.filter {
                        (canon(it.sourceKey) to it.category) !in
                            freshKeys
                    } + sources.map {
                        it.copy(sourceKey = canon(it.sourceKey))
                    },
                ),
            )
        }
    }

    /**
     * Unmute that actually works (v3.69): keep an inactive
     * entry whose baseline is the current delete count, so
     * only 3 new deletes past it can re-mute the source.
     */
    fun unmute(
        sourceKey: String,
        category: ContentCategory? = null,
        currentDeletes: Int = 0,
    ) {
        AiVault.locked {
            val state = loadChecked() ?: return@locked
            // Section-scoped unmute (v3.70 Boundary):
            // unmuting in one section never unmutes the
            // others. A legacy unscoped mute is re-scoped
            // to the OTHER categories (still active there)
            // instead of being deleted outright.
            fun canon(key: String): String =
                AiGeminiIdeasPolicy.canonicalSourceKey(key)
                    .ifBlank { key }
            val wanted = canon(sourceKey)
            val legacy = state.muted.firstOrNull {
                canon(it.sourceKey) == wanted &&
                    it.category == null
            }
            val kept = state.muted.filterNot {
                canon(it.sourceKey) == wanted &&
                    (it.category == null || category == null ||
                        it.category == category)
            }
            val rescoped = if (legacy != null &&
                legacy.active && category != null
            ) {
                ContentCategory.entries
                    .filter { it != category }
                    .map { other ->
                        legacy.copy(
                            sourceKey = wanted,
                            category = other,
                        )
                    }
            } else {
                emptyList()
            }
            save(
                state.copy(
                    muted = kept + rescoped + AiMutedSource(
                        sourceKey = wanted,
                        deletes = currentDeletes,
                        category = category,
                        baselineDeletes = currentDeletes,
                        active = false,
                    ),
                ),
            )
        }
    }

    fun reset(): Boolean = AiVault.delete(file)

    companion object {
        /**
         * Schema check (v3.70): a JSON object whose known
         * lists, when present, really are arrays, with at
         * least one known list present. Parseable-but-wrong
         * shapes are quarantined by the vault instead of
         * silently loading as empty taste/tombstones.
         */
        internal fun isValidSchema(text: String): Boolean {
            val root = runCatching { JSONObject(text) }
                .getOrNull() ?: return false
            val keys = listOf(
                "review", "tombstones", "muted",
                "dismissedReview",
            )
            if (keys.none { root.has(it) }) return false
            return keys.all { key ->
                !root.has(key) ||
                    root.optJSONArray(key) != null
            }
        }

        private const val MAX_TOMBSTONES = 50_000
        const val MAX_MUTED = 200
        const val MAX_DISMISSED = 2_000
    }
}
