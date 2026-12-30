package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.ui.LibrarySearchText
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
 * One section's slice of a car search (v4.43): results are
 * grouped under their own section label, never interleaved
 * Songs/Naat/Qawwali in one mixed ranking.
 */
data class CarSearchSectionGroup(
    val category: ContentCategory,
    val songs: List<Song>,
)

/**
 * Scored car-search group (v4.53 Core 9), internal:
 * the browse group plus the facts the auto-play
 * queue needs — the group's top score and its
 * distinct exact-title candidates (before the
 * result cap trims the list). Browse order is
 * exactly [CarSearchSectionGroup]'s; only the
 * queue builder reads the extra facts, so a list
 * the driver can see and pick from never changes
 * order because auto-play refused to guess.
 */
internal data class CarSearchScoredGroup(
    val category: ContentCategory,
    val songs: List<Song>,
    val topScore: Int,
    val exactTitleSongs: List<Song>,
)

/** One scored car-search row (v4.53 Core 9). */
private data class CarSearchScoredRow(
    val section: ContentCategory,
    val song: Song,
    val points: Int,
    val exactTitle: Boolean,
)

/**
 * Voice-robust local search, section-grouped (v4.43).
 *
 * Matching is the library search's own ([LibrarySearchText]):
 * Roman-Urdu aliases cross scripts ("dil" finds دل, "دل"
 * finds Dilbar), Urdu/Arabic digits and letter folds match,
 * and every token must match title or artist in any order
 * (a misheard word order still lands). A spoken section
 * restricts to that section; with no hint the matches come
 * back as one group per section — the group holding the
 * best match first (so a voice "play X" top hit is still
 * the global best), sections never interleaved, and an
 * unknown-category row is excluded entirely, never read
 * as Songs. Within a group: relevance, then favourites,
 * then newer tracks. A filler-only query ("play music")
 * returns nothing instead of dumping the whole library on
 * the car screen — unless a section was spoken ("play
 * naat", "play songs", "gaane chalao"), which lists that
 * section's recent tracks as its single group.
 */
fun searchCarSongGroups(
    songs: List<Song>,
    query: String,
    limit: Int = CAR_SEARCH_LIMIT,
): List<CarSearchSectionGroup> =
    searchCarSongGroupsScored(songs, query, limit).map {
        CarSearchSectionGroup(it.category, it.songs)
    }

/** [searchCarSongGroups] with scores (v4.53 Core 9). */
internal fun searchCarSongGroupsScored(
    songs: List<Song>,
    query: String,
    limit: Int = CAR_SEARCH_LIMIT,
): List<CarSearchScoredGroup> {
    val parsed = parseCarQuery(query)
    // Re-fold the surviving tokens with the library
    // search's normaliser (Urdu digits, script variants)
    // so matching below is exactly its matching.
    val tokens = parsed.tokens
        .map { LibrarySearchText.normalize(it) }
        .filter { it.isNotEmpty() }
    val scoped = songs.filter { song ->
        val section = ContentCategory.parseStrict(song.category)
        section != null &&
            (parsed.category == null || section == parsed.category)
    }
    if (tokens.isEmpty()) {
        val category = parsed.category ?: return emptyList()
        val recent = recentSectionSongs(
            scoped, category.name, limit,
        )
        return if (recent.isEmpty()) {
            emptyList()
        } else {
            listOf(
                CarSearchScoredGroup(
                    category, recent,
                    topScore = 0, exactTitleSongs = emptyList(),
                ),
            )
        }
    }
    // Score plus exact-title truth (v4.53 Core 9):
    // relevance 5 is the exact title (cross-script
    // alias equality included, "dil" for دل), and
    // a whole exact title carried in the query
    // with only artist words around it ("Ya Nabi
    // Artist" from structured extras) is exact
    // too. The favourite +5 still orders the
    // browse list, but it never breaks an
    // exact-title tie for auto-play — see
    // MediaSearchPolicy.
    fun exactTitleWithArtist(
        indexed: LibrarySearchText.IndexedSong,
    ): Boolean {
        val titleWords = indexed.titleWords
        if (titleWords.isEmpty() ||
            tokens.size <= titleWords.size
        ) {
            return false
        }
        val artistWords = indexed.normalizedArtist
            .split(' ').filter { it.isNotEmpty() }
        if (artistWords.isEmpty()) return false
        for (start in 0..tokens.size - titleWords.size) {
            val span = tokens.subList(
                start, start + titleWords.size,
            )
            val titleExact = titleWords.indices.all { i ->
                titleWords[i] == span[i] ||
                    titleWords[i] in
                    LibrarySearchText.expandToken(span[i])
            }
            if (!titleExact) continue
            val rest = tokens.filterIndexed { i, _ ->
                i !in start until start + titleWords.size
            }
            if (rest.isNotEmpty() && rest.all { token ->
                    LibrarySearchText.matchesToken(
                        token, artistWords,
                    )
                }
            ) {
                return true
            }
        }
        return false
    }
    fun score(song: Song): Pair<Int, Boolean>? {
        val indexed = LibrarySearchText.indexSong(song)
        val words = indexed.titleWords +
            indexed.normalizedArtist.split(' ')
                .filter { it.isNotEmpty() }
        val matched = tokens.all { token ->
            LibrarySearchText.matchesToken(token, words)
        } || LibrarySearchText.compactMatches(tokens, words)
        if (!matched) return null
        val relevance =
            LibrarySearchText.relevance(indexed, tokens)
        var points = relevance * 20
        if (song.isFavourite) points += 5
        return points to (
            relevance == 5 || exactTitleWithArtist(indexed)
            )
    }
    val scored = scoped.mapNotNull { song ->
        val section = ContentCategory.parseStrict(song.category)
            ?: return@mapNotNull null
        score(song)?.let { (points, exact) ->
            CarSearchScoredRow(section, song, points, exact)
        }
    }
    val groups = scored
        .groupBy { it.section }
        .map { (category, rows) ->
            val ordered = rows.sortedWith(
                compareByDescending<CarSearchScoredRow> { it.points }
                    .thenByDescending { it.song.dateAdded }
                    .thenByDescending { it.song.id },
            )
            CarSearchScoredGroup(
                category = category,
                songs = ordered.map { it.song },
                topScore = ordered.first().points,
                // Distinct rows only: the same row
                // listed twice is one candidate,
                // never an ambiguity of itself.
                exactTitleSongs = ordered
                    .filter { it.exactTitle }
                    .map { it.song }
                    .distinctBy { it.id },
            )
        }
        .sortedWith(
            compareByDescending<CarSearchScoredGroup> {
                it.topScore
            }.thenBy { it.category.ordinal },
        )
    // The limit caps the whole result; later groups are
    // trimmed first so the best section stays complete.
    // exactTitleSongs stays the pre-cap list, so a
    // trimmed-away exact rival still blocks a guess.
    var remaining = limit.coerceAtLeast(0)
    val capped = mutableListOf<CarSearchScoredGroup>()
    for (group in groups) {
        if (remaining <= 0) break
        val kept = group.songs.take(remaining)
        remaining -= kept.size
        if (kept.isNotEmpty()) {
            capped += group.copy(songs = kept)
        }
    }
    return capped
}

/**
 * Flat car search results: the section groups of
 * [searchCarSongGroups] in group order. Contiguous per
 * section, unknown excluded; the first item is the global
 * best match for voice "play X".
 */
fun searchCarSongs(
    songs: List<Song>,
    query: String,
    limit: Int = CAR_SEARCH_LIMIT,
): List<Song> = searchCarSongGroups(songs, query, limit)
    .flatMap { it.songs }

/**
 * Android Auto browse freshness (v4.44): which browse
 * nodes to tell the head unit about when the library
 * changes under it, and what counts as a change.
 *
 * Only fields a car list, count or cover can show are in
 * the fingerprint — play counts, loudness, boost and
 * other playback bookkeeping changing must not make the
 * head unit refetch every node mid-drive. The service
 * debounces, so a download burst or a restore lands as
 * one notification round, not dozens.
 */
object CarBrowseNotifyPolicy {

    /** Quiet period before one notification round fires. */
    const val DEBOUNCE_MS = 750L

    /** Browse-visible identity of one library row. */
    data class SongFingerprint(
        val id: Long,
        val category: String,
        val title: String,
        val uploader: String,
        val isFavourite: Boolean,
        val favoritedAt: Long?,
        val dateAdded: Long,
        val filePath: String,
        val durationSec: Long,
        val thumbnailPath: String?,
        val customArtworkPath: String?,
    )

    fun songFingerprints(
        songs: List<Song>,
    ): List<SongFingerprint> = songs.map { song ->
        SongFingerprint(
            id = song.id,
            category = song.category,
            title = song.title,
            uploader = song.uploader,
            isFavourite = song.isFavourite,
            favoritedAt = song.favoritedAt,
            dateAdded = song.dateAdded,
            filePath = song.filePath,
            durationSec = song.durationSec,
            thumbnailPath = song.thumbnailPath,
            customArtworkPath = song.customArtworkPath,
        )
    }

    /** Browse-visible identity of one custom library. */
    data class LibraryFingerprint(
        val id: Long,
        val name: String,
        val songCount: Int,
        val customArtworkPath: String?,
        val coverPaths: String?,
    )

    /**
     * Every node whose children or counts a library change
     * can move: the root (section counts + library list),
     * each section node and its All / Recent / Favourites
     * children, and each custom-library node. Distinct, in
     * a stable order.
     */
    fun nodesToNotify(
        rootId: String,
        sectionNodeIds: List<String>,
        sectionChildNodeIds: List<String>,
        libraryNodeIds: List<String>,
    ): List<String> = (
        listOf(rootId) + sectionNodeIds +
            sectionChildNodeIds + libraryNodeIds
        ).distinct()
}
