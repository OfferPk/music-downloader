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

/**
 * Only tracks whose audio is really on the phone (v3.02). A row
 * whose file was deleted outside the app, zeroed, or left behind
 * by cleared storage used to appear in every car list, search
 * result and track count, and tapping it in the car only produced
 * a playback error. The phone UI marks such rows instead of
 * hiding them (the user may re-download or remove the entry), but
 * a car screen has no such repair path, so browse/search/queue
 * building filters them out BEFORE section, recent-limit, ranking
 * and count logic — a missing newest track must not eat a Recent
 * slot or inflate a count. Rows are never deleted here: the file
 * may only be temporarily unavailable (card unmounted, sync), and
 * the entry returns by itself when the file does. Reference
 * (content://) imports count as present through the caller's
 * [isPlayable] check, exactly as on the phone.
 */
fun playableCarSongs(
    songs: List<Song>,
    isPlayable: (Song) -> Boolean,
): List<Song> = songs.filter(isPlayable)

/**
 * Start index in a playable-filtered car queue for the item the
 * head unit asked to start at. [requestedIds] is the list as sent
 * (null for a non-song item), [queueIds] the queue after missing
 * files and other sections were dropped. The exact requested
 * occurrence wins (duplicate entries in a custom library keep
 * their own place); when the requested track itself is gone, the
 * next surviving track after it starts — the same skip-forward a
 * playback error would do — wrapping to the first survivor when
 * nothing after it survives. An empty queue starts at 0.
 */
fun carQueueStartIndex(
    requestedIds: List<Long?>,
    startIndex: Int,
    queueIds: List<Long>,
): Int {
    if (queueIds.isEmpty() || requestedIds.isEmpty()) return 0
    val start = startIndex.coerceIn(0, requestedIds.lastIndex)
    // Occurrence-aware lookup: the n-th requested copy of an id
    // maps to the n-th surviving copy, never the first copy.
    fun nthIndexOf(id: Long, occurrence: Int): Int {
        var seen = 0
        for ((index, queueId) in queueIds.withIndex()) {
            if (queueId == id) {
                if (seen == occurrence) return index
                seen++
            }
        }
        return -1
    }
    for (i in start..requestedIds.lastIndex) {
        val id = requestedIds[i] ?: continue
        val occurrence = (0 until i).count { requestedIds[it] == id }
        val index = nthIndexOf(id, occurrence)
        if (index >= 0) return index
    }
    return 0
}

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
    "play", "playing", "track", "music",
    "please", "the", "a", "an", "me", "for",
    "chalao", "chalayein", "chala", "chalado", "sunao",
    "sunayein", "suna", "lagao", "lagayein", "laga",
    "چلاؤ", "چلا", "سناؤ", "سنا", "لگاؤ", "لگا", "براہ", "مہربانی",
).map(::normalizeCarText).toSet() // compare in normalised form (ؤ -> و)

/**
 * Generic words for a track that double as the Songs section's
 * name: "play songs", "gaane chalao", "گانے چلاؤ". They only
 * mean the Songs section when nothing else was spoken — with a
 * title after them ("play gaana Ya Nabi") the word is generic
 * filler and must not hide a Naat/Qawwali title from search.
 */
private val GENERIC_SONG_WORDS = setOf(
    "song", "songs", "gaana", "gana", "gaane", "gane", "geet",
    "گانا", "گانے",
).map(::normalizeCarText).toSet()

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
            // v4.21: Indic vowel marks kept (कि != का).
            ch.category == CharCategory.NON_SPACING_MARK ||
                ch.category == CharCategory.COMBINING_SPACING_MARK ||
                ch.category == CharCategory.ENCLOSING_MARK ->
                folded.append(ch)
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
 * A generic song word ("songs", "gaane", "گانے") becomes the
 * Songs hint only when no title tokens and no explicit section
 * hint remain, so "play songs" lists recent Songs exactly like
 * "play naat" lists recent Naat, while "play gaana Ya Nabi"
 * still searches every section for that title.
 */
fun parseCarQuery(query: String): CarSearchQuery {
    val words = normalizeCarText(query)
        .split(' ')
        .filter { it.isNotEmpty() }
    var category: ContentCategory? = null
    var genericSongWord = false
    val tokens = mutableListOf<String>()
    for (word in words) {
        val hint = SECTION_HINTS[word]
        when {
            word in VOICE_FILLER -> Unit
            word in GENERIC_SONG_WORDS -> genericSongWord = true
            hint != null && category == null -> category = hint
            else -> tokens += word
        }
    }
    if (category == null && tokens.isEmpty() && genericSongWord) {
        category = ContentCategory.SONGS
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
 * car screen — unless a section was spoken ("play naat",
 * "play songs", "gaane chalao"), which lists that section's
 * recent tracks.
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
