package com.offerpk.musicdownloader.data

enum class ContentCategory(val folder: String, val label: String) {
    SONGS("Songs", "Songs"),
    NAAT("Naat", "Naat"),
    QAWWALI("Qawwali", "Qawwali"),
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
        "nasheed", "tilawat", "qirat", "durood", "darood", "salam",
        "ya nabi", "madina", "mustafa", "owais raza qadri",
        "hafiz tahir qadri", "junaid jamshed", "fasihuddin soharwardi",
        "qari waheed zafar",
        "نعت", "حمد", "منقبت", "درود", "تلاوت", "نعت شریف",
    )

    private val QAWWALI_KEYWORDS = listOf(
        "qawwali", "qawali", "qawaali", "qawwal", "qawal",
        "nusrat fateh ali", "nfak", "rahat fateh ali qawwali",
        "sabri brothers", "amjad sabri", "aziz mian", "fareed ayaz",
        "abu muhammad", "sher miandad",
        "قوالی", "قوال",
    )

    fun classify(
        title: String,
        artist: String = "",
        tags: String = "",
    ): ContentCategory {
        val haystack = " $title $artist $tags ".lowercase()
        // Qawwali first: "Rahat Fateh Ali qawwali" must not fall to Naat.
        if (QAWWALI_KEYWORDS.any { matches(haystack, it) }) {
            return ContentCategory.QAWWALI
        }
        if (NAAT_KEYWORDS.any { matches(haystack, it) }) {
            return ContentCategory.NAAT
        }
        return ContentCategory.SONGS
    }

    private fun matches(haystack: String, keyword: String): Boolean {
        val needle = keyword.lowercase()
        return if (needle.all { it.code < 128 }) {
            Regex(
                "(?<![a-z0-9])" + Regex.escape(needle) + "(?![a-z0-9])",
            ).containsMatchIn(haystack)
        } else {
            haystack.contains(needle)
        }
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
            val detected = ContentCategoryClassifier.classify(
                song.title,
                song.uploader,
            )
            if (detected.name == song.category) {
                null
            } else {
                AutoSortMove(
                    song = song,
                    from = ContentCategory.fromName(song.category),
                    to = detected,
                )
            }
        }
        return AutoSortPreview(
            total = songs.size,
            unchanged = songs.size - moves.size,
            moves = moves,
        )
    }
}
