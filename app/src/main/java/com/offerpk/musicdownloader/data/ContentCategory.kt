package com.offerpk.musicdownloader.data

import androidx.annotation.StringRes
import com.offerpk.musicdownloader.R

enum class ContentCategory(
    val folder: String,
    val label: String,
    @StringRes val labelRes: Int,
) {
    SONGS("Songs", "Songs", R.string.category_songs),
    NAAT("Naat", "Naat", R.string.category_naat),
    QAWWALI("Qawwali", "Qawwali", R.string.category_qawwali),
    ;

    companion object {
        fun fromName(name: String?): ContentCategory =
            entries.firstOrNull { it.name == name } ?: SONGS

        /**
         * Strict parse (v3.70 Boundary): unknown / blank reads
         * as null, never as Songs. Boundary paths (Auto-DJ,
         * AI queue, AI record) drop an unknown-category track
         * instead of silently filing it under Songs, where it
         * could mix into the wrong section.
         */
        fun parseStrict(name: String?): ContentCategory? =
            entries.firstOrNull { it.name == name }

        /**
         * UI label truth (v4.42): a known section names
         * itself; an unknown stored value reads as the
         * unknown-section wording, never as Songs.
         */
        fun labelResOrUnknown(name: String?): Int =
            parseStrict(name)?.labelRes
                ?: R.string.song_info_category_unknown

        /**
         * Section-pool truth (v4.42): only an exact known
         * section belongs to that section's pool/count;
         * unknown belongs to none of them.
         */
        fun isInSection(
            name: String?,
            section: ContentCategory,
        ): Boolean = parseStrict(name) == section
    }
}

/**
 * Classifies a track as Naat / Qawwali / Songs from title, artist
 * and tags. English, Roman Urdu, Urdu script and Arabic keywords,
 * case-insensitive, word-boundary safe for Latin text so normal
 * songs do not false-positive (e.g. "Salam" inside another word).
 */
object ContentCategoryClassifier {

    private val NAAT_KEYWORDS = listOf(
        "naat", "naat sharif", "naat-e-rasool", "hamd", "manqabat",
        "nasheed", "tilawat", "qirat", "durood", "darood",
        "ya nabi", "owais raza qadri",
        "hafiz tahir qadri", "junaid jamshed", "fasihuddin soharwardi",
        "qari waheed zafar",
        "نعت", "نعتوں", "حمد", "منقبت", "درود", "تلاوت", "نعت شریف",
    )

    /**
     * Weak Naat words (v3.78): salam / madina / mustafa also
     * appear in ordinary songs ("Salam-e-Ishq" film song,
     * "Mustafa Mustafa" Hindi song) and as a singer's name
     * (Mustafa Zahid), so alone they are not proof of Naat.
     * They count only in the title, and only when no explicit
     * Songs evidence is present — "Madina Madina" and
     * "Mustafa Jane Rehmat" still read as Naat, an ordinary
     * song carrying one of these words stays Songs.
     */
    private val WEAK_NAAT_KEYWORDS = listOf(
        "salam", "madina", "mustafa",
    )

    private val QAWWALI_KEYWORDS = listOf(
        "qawwali", "qawali", "qawaali", "qawwal", "qawal",
        "nusrat fateh ali", "nfak", "rahat fateh ali qawwali",
        "sabri brothers", "amjad sabri", "aziz mian", "fareed ayaz",
        "abu muhammad", "sher miandad",
        "قوالی", "قوالیاں", "قوال",
    )

    /**
     * Explicit Songs evidence for the AI boundary (v3.71):
     * a generic title with none of these words is UNKNOWN
     * to the AI, never Songs by default. Naat/Qawwali
     * keywords are checked first, so "Punjabi Naat" stays
     * Naat and "Qawwali remix" stays Qawwali.
     */
    private val SONGS_KEYWORDS = listOf(
        "song", "songs", "music", "remix", "dj", "bhangra",
        "punjabi", "hindi", "bollywood", "ghazal", "anthem",
        "track", "album", "lyrics", "lofi", "lo-fi",
        "acoustic", "unplugged", "rap", "hip hop", "pop",
        "rock", "party", "dance", "گیت", "گانا", "گانے", "موسیقی",
    )

    /**
     * AI classifier (v3.71 Truth & Boundary): returns the
     * category only on explicit evidence, null when the
     * title/artist/tags say nothing clear. AI paths must
     * treat null as unknown — hold for Review or require
     * category-scoped taste evidence — never as Songs.
     */
    // v4.23: Arabic-script spelling folds to Urdu forms,
    // or قوالي (Arabic ي) slips past the Qawwali gate and
    // mixes sections. Keys only; stored text untouched.
    fun foldScript(text: String): String {
        val decomposed = java.text.Normalizer.normalize(
            java.text.Normalizer.normalize(
                text, java.text.Normalizer.Form.NFKC,
            ),
            java.text.Normalizer.Form.NFD,
        )
        val out = StringBuilder(decomposed.length)
        for (ch in decomposed) {
            when {
                ch.code in 0x064B..0x065F -> Unit
                ch.code == 0x0670 || ch.code == 0x0640 -> Unit
                ch.code in 0x06D6..0x06ED -> Unit
                ch == 'ي' || ch == 'ى' || ch == 'ئ' ||
                    ch == 'ے' -> out.append('ی')
                ch == 'ك' -> out.append('ک')
                ch == 'ه' || ch == 'ة' || ch == 'ھ' ->
                    out.append('ہ')
                ch == 'أ' || ch == 'إ' || ch == 'آ' ||
                    ch == 'ٱ' -> out.append('ا')
                ch == 'ؤ' -> out.append('و')
                ch == 'ء' -> Unit
                else -> out.append(ch)
            }
        }
        return out.toString()
    }

    /**
     * Strong-evidence categories present in the text
     * (v4.44, artist/tags v4.53 Core 5): Naat and/or
     * Qawwali, both when both kinds of evidence
     * appear. Batch hint routing uses this to refuse
     * a guess on conflicting evidence (category null,
     * real title classifies later) instead of
     * classifyForAi's first-wins. Weak Naat words are
     * not strong evidence here.
     */
    fun evidenceCategories(
        title: String,
        artist: String = "",
        tags: String = "",
    ): Set<ContentCategory> {
        val haystack = foldScript(
            " $title $artist $tags ",
        ).lowercase()
        val out = mutableSetOf<ContentCategory>()
        if (NAAT_KEYWORDS.any { matches(haystack, it) }) {
            out += ContentCategory.NAAT
        }
        if (QAWWALI_KEYWORDS.any { matches(haystack, it) }) {
            out += ContentCategory.QAWWALI
        }
        return out
    }

    /**
     * Conflicting strong evidence (v4.53 Core 5):
     * Naat AND Qawwali keywords both present, in any
     * of title/artist/tags. Neither section may claim
     * such a candidate automatically.
     */
    fun hasConflictingStrongEvidence(
        title: String,
        artist: String = "",
        tags: String = "",
    ): Boolean {
        val evidence = evidenceCategories(title, artist, tags)
        return ContentCategory.NAAT in evidence &&
            ContentCategory.QAWWALI in evidence
    }

    /**
     * Unambiguous AI classifier (v4.53 Core 5): like
     * [classifyForAi], except conflicting Naat +
     * Qawwali strong evidence reads as UNKNOWN (null)
     * instead of Qawwali first-wins. AI download /
     * ranking / Review paths use this, so a conflict
     * is held for the user's own Review pick (when it
     * matches taste) and never auto-files into either
     * section. A single strong kind, explicit Songs
     * evidence and weak Naat words behave exactly as
     * [classifyForAi]; the legacy [classify] fallback
     * is untouched.
     */
    fun classifyForAiUnambiguous(
        title: String,
        artist: String = "",
        tags: String = "",
    ): ContentCategory? =
        if (hasConflictingStrongEvidence(title, artist, tags)) {
            null
        } else {
            classifyForAi(title, artist, tags)
        }

    fun classifyForAi(
        title: String,
        artist: String = "",
        tags: String = "",
    ): ContentCategory? {
        val haystack = foldScript(
            " $title $artist $tags ",
        ).lowercase()
        // Qawwali first: "Rahat Fateh Ali qawwali" must not fall to Naat.
        if (QAWWALI_KEYWORDS.any { matches(haystack, it) }) {
            return ContentCategory.QAWWALI
        }
        if (NAAT_KEYWORDS.any { matches(haystack, it) }) {
            return ContentCategory.NAAT
        }
        if (SONGS_KEYWORDS.any { matches(haystack, it) }) {
            return ContentCategory.SONGS
        }
        // Weak Naat words last, title only (v3.78): a name or
        // place in the artist/tags is not evidence, and explicit
        // Songs evidence above already won over them.
        val titleOnly = foldScript(" $title ").lowercase()
        if (WEAK_NAAT_KEYWORDS.any { matches(titleOnly, it) }) {
            return ContentCategory.NAAT
        }
        return null
    }

    /**
     * Legacy classifier for downloads/auto-sort, where a
     * stored category is required: unknown still files as
     * Songs there. AI paths use [classifyForAi] instead.
     */
    fun classify(
        title: String,
        artist: String = "",
        tags: String = "",
    ): ContentCategory = classifyForAi(title, artist, tags)
        ?: ContentCategory.SONGS

    private val regexCache =
        java.util.concurrent.ConcurrentHashMap<String, Regex>()

    private fun matches(haystack: String, keyword: String): Boolean {
        val needle = foldScript(keyword).lowercase()
        // v4.26: Urdu keywords need the same word boundary
        // as Latin ones. Substring matching read حمد inside
        // محمد / احمد and filed an ordinary song (or a
        // podcast candidate) as Naat. Common inflections
        // (نعتوں، قوالیاں، گانے) are explicit keywords.
        return regexCache.getOrPut(needle) {
            Regex(
                "(?<![\\p{L}\\p{M}\\p{N}])" +
                    Regex.escape(needle) +
                    "(?![\\p{L}\\p{M}\\p{N}])",
            )
        }.containsMatchIn(haystack)
    }
}

/** One track whose detected category differs from its stored one. */
data class AutoSortMove(
    val song: Song,
    val from: ContentCategory,
    val to: ContentCategory,
)

/**
 * Read-only preview of auto-sorting the existing library. Building
 * this changes nothing: no category is updated and no file is moved
 * until the user confirms and the ViewModel applies [moves].
 */
data class AutoSortPreview(
    val total: Int,
    val unchanged: Int,
    val moves: List<AutoSortMove>,
) {
    val moveCount: Int get() = moves.size
    fun countTo(category: ContentCategory): Int =
        moves.count { it.to == category }
}

/**
 * Plans an auto-sort of tracks already in the library, using the
 * same classifier that categorises new downloads. Pure and
 * side-effect free so the UI can show exact preview counts first.
 */
object LibraryAutoSortPlanner {
    fun preview(songs: List<Song>): AutoSortPreview {
        val moves = songs.mapNotNull { song ->
            // v4.04: explicit evidence only. A generic title
            // is unknown, never Songs by absence, and a
            // corrupt stored section is skipped — auto-sort
            // must not move a Naat/Qawwali into Songs.
            val from = ContentCategory.parseStrict(song.category)
                ?: return@mapNotNull null
            val detected = ContentCategoryClassifier
                .classifyForAi(song.title, song.uploader)
                ?: return@mapNotNull null
            if (detected == from) {
                null
            } else {
                AutoSortMove(song = song, from = from, to = detected)
            }
        }
        return AutoSortPreview(
            total = songs.size,
            unchanged = songs.size - moves.size,
            moves = moves,
        )
    }
}
