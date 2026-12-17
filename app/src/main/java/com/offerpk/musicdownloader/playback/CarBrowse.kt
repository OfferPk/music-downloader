package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import java.text.Normalizer

/**
 * Pure Android Auto browse/search helpers (v2.48 car polish).
 *
 * Everything here is section-scoped: Recent and Favourites are
 * built per category (Songs / Naat / Qawwali never mix in a car
 * list), and a spoken section hint in voice search restricts the
 * results to that section. Picking any result still goes through
 * the service's external-queue scoping, so Next/Previous can
 * never cross sections.
 */

const val CAR_RECENT_LIMIT = 25
const val CAR_SEARCH_LIMIT = 50

/** Newest tracks of one section only, newest first. */
fun recentSectionSongs(
    songs: List<Song>,
    category: String,
    limit: Int = CAR_RECENT_LIMIT,
): List<Song> =
    sectionSongs(songs, category)
        .sortedWith(
            compareByDescending<Song> { it.dateAdded }
                .thenByDescending { it.id },
        )
        .take(limit.coerceAtLeast(0))

/**
 * Favourites of one section only, most recently favourited
 * first (rows favourited before favoritedAt existed fall back
 * to newest-added, after the dated ones).
 */
fun favouriteSectionSongs(
    songs: List<Song>,
    category: String,
): List<Song> =
    sectionSongs(songs, category)
        .filter { it.isFavourite }
        .sortedWith(
            compareByDescending<Song> { it.favoritedAt ?: Long.MIN_VALUE }
                .thenByDescending { it.dateAdded }
                .thenByDescending { it.id },
        )

/** A voice/text query after filler and section-hint removal. */
data class CarSearchQuery(
    val tokens: List<String>,
    /** Spoken section ("play naat …"), or null when none spoken. */
    val category: ContentCategory?,
) {
    val phrase: String get() = tokens.joinToString(" ")
}

/**
 * Words a voice assistant wraps around the actual title:
 * "play …", "chalao …", Urdu-script equivalents. They carry no
 * title information, so they are dropped wherever they appear.
 */
private val VOICE_FILLER = setOf(
    "play", "playing", "song", "songs", "track", "music",
    "please", "the", "a", "an", "me", "for",
    "chalao", "chala", "chalado", "sunao", "suna", "lagao", "laga",
    "gaana", "gana", "geet",
    "چلاؤ", "چلا", "سناؤ", "سنا", "لگاؤ", "لگا", "گانا", "براہ", "مہربانی",
).map(::normalizeCarText).toSet() // compare in normalised form (ؤ -> و)

/** Spoken section names (English, Roman Urdu, Urdu script). */
private val SECTION_HINTS: Map<String, ContentCategory> = mapOf(
    "naat" to ContentCategory.NAAT,
    "naath" to ContentCategory.NAAT,
    "nasheed" to ContentCategory.NAAT,
    "hamd" to ContentCategory.NAAT,
    "نعت" to ContentCategory.NAAT,
    "حمد" to ContentCategory.NAAT,
    "qawwali" to ContentCategory.QAWWALI,
    "qawali" to ContentCategory.QAWWALI,
    "qawaali" to ContentCategory.QAWWALI,
    "قوالی" to ContentCategory.QAWWALI,
).mapKeys { normalizeCarText(it.key) }

/**
 * Normalise for matching: lowercase, strip Latin diacritics and
 * Arabic vowel marks, fold Arabic-script letter variants
 * (ي/ك/ه to Urdu ی/ک/ہ), and turn punctuation into spaces so
 * "Nusrat-Fateh, Ali!" and "nusrat fateh ali" compare equal.
 */
fun normalizeCarText(text: String): String {
    val decomposed = Normalizer.normalize(text, Normalizer.Form.NFD)
    val folded = StringBuilder(decomposed.length)
    for (ch in decomposed) {
        when {
            ch.code in 0x0300..0x036F -> Unit // Latin combining marks
            // Arabic vowel marks + hamza/maddah above, so a
            // decomposed ؤ (و + U+0654) rejoins as plain و and
            // Urdu filler like چلاؤ still matches.
            ch.code in 0x064B..0x065F || ch.code == 0x0670 -> Unit
            ch.code == 0x0640 -> Unit // tatweel
            ch == 'ي' -> folded.append('ی')
            ch == 'ك' -> folded.append('ک')
            ch == 'ه' -> folded.append('ہ')
            ch.isLetterOrDigit() -> folded.append(ch.lowercaseChar())
            else -> folded.append(' ')
        }
    }
    return folded.toString().replace(Regex("\\s+"), " ").trim()
}

/**
 * Parse a raw car query: drop voice filler, lift out a spoken
 * section hint (the first one wins; later hint words stay as
 * title tokens so a title containing "naat" still matches).
 */
fun parseCarQuery(query: String): CarSearchQuery {
    val words = normalizeCarText(query)
        .split(' ')
        .filter { it.isNotEmpty() }
    var category: ContentCategory? = null
    val tokens = mutableListOf<String>()
    for (word in words) {
        val hint = SECTION_HINTS[word]
        when {
            word in VOICE_FILLER -> Unit
            hint != null && category == null -> category = hint
            else -> tokens += word
        }
    }
    return CarSearchQuery(tokens, category)
}

/**
 * Voice-robust local search. Every remaining token must appear
 * in the title or artist (any order, so a misheard word order
 * still matches); a spoken section restricts to that section.
 * Ranking: exact phrase in title, then title-prefix, then
 * all-tokens-in-title, then artist matches; favourites and
 * newer tracks break ties. A filler-only query ("play music")
 * returns nothing instead of dumping the whole library on the
 * car screen — unless a section was spoken ("play naat"),
 * which lists that section's recent tracks.
 */
fun searchCarSongs(
    songs: List<Song>,
    query: String,
    limit: Int = CAR_SEARCH_LIMIT,
): List<Song> {
    val parsed = parseCarQuery(query)
    val scoped = parsed.category?.let {
        sectionSongs(songs, it.name)
    } ?: songs
    if (parsed.tokens.isEmpty()) {
        return if (parsed.category != null) {
            recentSectionSongs(scoped, parsed.category.name, limit)
        } else {
            emptyList()
        }
    }
    val phrase = parsed.phrase
    fun score(song: Song): Int? {
        val title = normalizeCarText(song.title)
        val artist = normalizeCarText(song.uploader)
        if (!parsed.tokens.all { it in title || it in artist }) {
            return null
        }
        var points = when {
            title == phrase -> 100
            title.startsWith(phrase) -> 80
            phrase in title -> 60
            parsed.tokens.all { it in title } -> 40
            else -> 20
        }
        if (song.isFavourite) points += 5
        return points
    }
    return scoped
        .mapNotNull { song -> score(song)?.let { song to it } }
        .sortedWith(
            compareByDescending<Pair<Song, Int>> { it.second }
                .thenByDescending { it.first.dateAdded }
                .thenByDescending { it.first.id },
        )
        .take(limit.coerceAtLeast(0))
        .map { it.first }
}
