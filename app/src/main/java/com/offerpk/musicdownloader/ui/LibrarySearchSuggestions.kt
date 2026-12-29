package com.offerpk.musicdownloader.ui

import com.offerpk.musicdownloader.data.Song

/**
 * Search-box suggestions for the library (v4.34), derived
 * live from the songs already on the phone — no new
 * storage, and the online search's recent-searches list is
 * never reused here.
 *
 * The caller passes [base]: the current section's songs
 * only (Songs / Naat / Qawwali already separated, exactly
 * like every other library list). As a second lock, a base
 * that somehow contains more than one category is narrowed
 * to its first song's category, so a suggestion can never
 * leak across sections even if a caller passes the whole
 * library by mistake.
 *
 * Candidates are artist names and the first words of song
 * titles. Spelling variants that normalise alike (case,
 * airaab, Arabic/Urdu letter forms) collapse into one
 * suggestion, shown in the spelling of its strongest song.
 * Ranking is by real listening: total play count first,
 * then most recently played, then most recently added.
 */
internal object LibrarySearchSuggestions {

    /** Words of a title a suggestion chip carries. */
    private const val TITLE_WORDS = 3

    internal class Candidate(
        var display: String,
        var playCount: Int,
        var lastPlayedAt: Long,
        var dateAdded: Long,
        var bestSongRank: Triple<Int, Long, Long>,
    )

    /**
     * Up to [limit] suggestions for [query].
     *
     * A blank query returns the section's strongest artists
     * and title openings (the focused, still-empty search
     * box). While typing, only prefix completions return:
     * the typed words must prefix-match consecutive words of
     * the candidate (Roman-Urdu alias forms included, so
     * "dil" completes a دل title), and a candidate already
     * typed in full is not offered back. Completions that
     * start with the whole typed text rank above ones that
     * only match a later word; listening rank decides
     * inside each tier.
     */
    /**
     * Candidates folded once per base change (v4.41):
     * the screen remembers this index and only the
     * (debounced) query changes per keystroke, instead
     * of re-normalizing every artist/title each time.
     * Ranking and the one-section lock are unchanged.
     */
    class Index internal constructor(
        internal val candidates: List<Pair<String, Candidate>>,
    )

    fun index(base: List<Song>): Index {
        if (base.isEmpty()) return Index(emptyList())
        val section = base.first().category
        val scoped = base.filter { it.category == section }

        val byKey = LinkedHashMap<String, Candidate>()
        for (song in scoped) {
            val opening = titleOpening(song.title)
            addCandidate(byKey, song.uploader, song)
            // A title opening that is the artist's name is
            // one candidate, not two plays of evidence.
            if (LibrarySearchText.normalize(opening) !=
                LibrarySearchText.normalize(song.uploader)
            ) {
                addCandidate(byKey, opening, song)
            }
        }
        return Index(
            byKey.entries.map { (key, candidate) ->
                key to candidate
            },
        )
    }

    fun suggest(
        base: List<Song>,
        query: String,
        limit: Int = 8,
    ): List<String> = suggest(index(base), query, limit)

    fun suggest(
        index: Index,
        query: String,
        limit: Int = 8,
    ): List<String> {
        if (limit <= 0 || index.candidates.isEmpty()) {
            return emptyList()
        }
        val queryTokens = LibrarySearchText.tokens(query)
        val ranked = index.candidates
        val listening = compareByDescending<Pair<String, Candidate>> {
            it.second.playCount
        }.thenByDescending { it.second.lastPlayedAt }
            .thenByDescending { it.second.dateAdded }
            .thenBy { it.first }

        if (queryTokens.isEmpty()) {
            return ranked.sortedWith(listening)
                .take(limit)
                .map { it.second.display }
        }

        val normalizedQuery = queryTokens.joinToString(" ")
        return ranked
            .mapNotNull { (key, candidate) ->
                val tier = completionTier(key, normalizedQuery, queryTokens)
                    ?: return@mapNotNull null
                Triple(tier, key, candidate)
            }
            .sortedWith(
                compareBy<Triple<Int, String, Candidate>> { it.first }
                    .then(
                        compareByDescending<Triple<Int, String, Candidate>> {
                            it.third.playCount
                        }.thenByDescending { it.third.lastPlayedAt }
                            .thenByDescending { it.third.dateAdded }
                            .thenBy { it.second },
                    ),
            )
            .take(limit)
            .map { it.third.display }
    }

    private fun addCandidate(
        byKey: MutableMap<String, Candidate>,
        raw: String,
        song: Song,
    ) {
        val display = raw.trim().replace(WHITESPACE, " ")
        if (display.isEmpty()) return
        val key = LibrarySearchText.normalize(display)
        // One-letter / punctuation-only chips help nobody.
        if (key.length < 2) return
        val songRank = Triple(
            song.playCount,
            song.lastPlayedAt ?: 0L,
            song.dateAdded,
        )
        val existing = byKey[key]
        if (existing == null) {
            byKey[key] = Candidate(
                display = display,
                playCount = song.playCount,
                lastPlayedAt = song.lastPlayedAt ?: 0L,
                dateAdded = song.dateAdded,
                bestSongRank = songRank,
            )
        } else {
            existing.playCount += song.playCount
            existing.lastPlayedAt = maxOf(
                existing.lastPlayedAt, song.lastPlayedAt ?: 0L,
            )
            existing.dateAdded = maxOf(existing.dateAdded, song.dateAdded)
            // The spelling the strongest song uses is the
            // one shown ("Atif Aslam", not a stray lowercase
            // variant from a never-played row).
            if (compareRank(songRank, existing.bestSongRank) > 0) {
                existing.display = display
                existing.bestSongRank = songRank
            }
        }
    }

    private fun compareRank(
        a: Triple<Int, Long, Long>,
        b: Triple<Int, Long, Long>,
    ): Int = compareValuesBy(
        a, b, { it.first }, { it.second }, { it.third },
    )

    /**
     * First words of a title, cut before the usual upload
     * tail ("| Official Video", "(Lyrics)", "[HD]") so the
     * chip reads like the song, not the upload. The stored
     * title is never rewritten — this is display only, and
     * tapping the chip searches these words, which the
     * title itself always matches.
     */
    private fun titleOpening(title: String): String {
        var head = title.trim()
        for (separator in TITLE_SEPARATORS) {
            val cut = head.indexOf(separator)
            if (cut > 0) head = head.substring(0, cut).trim()
        }
        return head.split(WHITESPACE)
            .filter { it.isNotEmpty() }
            .take(TITLE_WORDS)
            .joinToString(" ")
            .trim { it in " ,.;:!?-–—" }
    }

    private val TITLE_SEPARATORS = listOf(" | ", " (", " [", "【")

    private val WHITESPACE = Regex("\\s+")

    /**
     * 0 when the candidate starts with the typed text,
     * 1 when the typed words prefix-match a later run of
     * candidate words, null when it is not a completion
     * (including already typed in full).
     */
    private fun completionTier(
        candidateKey: String,
        normalizedQuery: String,
        queryTokens: List<String>,
    ): Int? {
        if (candidateKey == normalizedQuery) return null
        val words = candidateKey.split(' ')
        if (queryTokens.size > words.size) return null
        val tokenForms = queryTokens.map {
            LibrarySearchText.expandToken(it)
        }
        fun matchesAt(start: Int): Boolean =
            tokenForms.indices.all { offset ->
                val word = words[start + offset]
                tokenForms[offset].any { form ->
                    word.startsWith(form)
                }
            }
        if (matchesAt(0)) {
            // A completion must add something: the last
            // typed word is still being completed, or more
            // candidate words follow it.
            val adds = words.size > queryTokens.size ||
                words.last().length > queryTokens.last().length ||
                tokenForms.last().any { form ->
                    words.last().length > form.length &&
                        words.last().startsWith(form)
                }
            return if (adds) 0 else null
        }
        for (start in 1..words.size - queryTokens.size) {
            if (matchesAt(start)) return 1
        }
        return null
    }
}
