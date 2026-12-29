package com.offerpk.musicdownloader.ui

import com.offerpk.musicdownloader.data.RomanUrduAliases
import com.offerpk.musicdownloader.data.Song
import java.text.Normalizer

/**
 * Urdu-script aware text matching for library search (v3.17).
 *
 * The old search was a plain case-insensitive substring, so a
 * title saved with Arabic-script letter forms or vowel marks
 * could not be found by typing the same words the Urdu way:
 * ي/ك/ه typed on an Arabic keyboard vs ی/ک/ہ in the title,
 * airaab (zabar/zer/pesh/shadda) present in one and absent in
 * the other, tatweel stretching, ZWNJ-joined compounds, and
 * Urdu digits (۲۰۲۴) vs Latin digits (2024) all missed. A
 * multi-word query also had to appear verbatim in one field,
 * so "artist title" word order or title+artist mixes failed.
 *
 * [normalize] folds both sides to one comparable form; it is
 * only ever used for matching — stored titles, artists and
 * metadata are never rewritten.
 */
internal object LibrarySearchText {

    /**
     * Comparable form: lowercase, Latin and Arabic vowel marks
     * stripped, Arabic-script letter variants folded to their
     * Urdu forms, Urdu/Arabic digits folded to Latin digits,
     * punctuation and ZWNJ/ZWJ turned into single spaces.
     */
    fun normalize(text: String): String = fold(text, null).first

    /**
     * Normalized text plus, for every normalized character,
     * the index of the original character it came from
     * (v4.35). Match highlighting maps a normalized match
     * back onto the stored title/artist exactly — airaab,
     * tatweel and folded letter forms included — without
     * ever rewriting the stored text.
     */
    data class NormalizedWithMap(
        val text: String,
        val indexMap: List<Int>,
    )

    fun normalizeWithMap(text: String): NormalizedWithMap {
        val map = ArrayList<Int>(text.length)
        val folded = fold(text, map).first
        return NormalizedWithMap(folded, map)
    }

    /**
     * The one folding pass behind [normalize] and
     * [normalizeWithMap], so the two can never drift.
     * Decomposition runs per original code point (not
     * over the whole string) so every folded character
     * knows its source index; both sides of a match fold
     * the same way, so matching behaviour is unchanged.
     * When [indexMap] is given it receives one original
     * index per character of the returned text.
     *
     * v4.44: compatibility decomposition (NFKC, then the
     * canonical split the mark-stripping below needs —
     * together NFKD) runs before the fold, per code
     * point, so stylized mathematical letters (𝗗𝗶𝗹,
     * a surrogate pair each), fullwidth letters and
     * Arabic presentation forms (ﻧﻌﺖ) fold to the plain
     * letters a typed query carries, and a plain title
     * is found by a stylized query too. Every character
     * a compatibility form expands into (ﬁ -> fi) maps
     * back to that one source code point, so highlight
     * spans stay exact and the stored title is never
     * rewritten.
     */
    private fun fold(
        text: String,
        indexMap: MutableList<Int>?,
    ): Pair<String, Unit> {
        val folded = StringBuilder(text.length)
        val rawMap = ArrayList<Int>(text.length)
        fun emit(ch: Char, sourceIndex: Int) {
            folded.append(ch)
            rawMap.add(sourceIndex)
        }
        var sourceIndex = 0
        while (sourceIndex < text.length) {
            val codePoint = text.codePointAt(sourceIndex)
            val decomposed = Normalizer.normalize(
                String(Character.toChars(codePoint)),
                Normalizer.Form.NFKD,
            )
            for (ch in decomposed) {
                when {
                    // Latin combining diacritics (é -> e).
                    ch.code in 0x0300..0x036F -> Unit
                    // Arabic vowel marks, hamza/maddah carriers
                    // (decomposed ؤ/ئ rejoin as و/ی below), superscript
                    // alef, and Quranic annotation marks.
                    ch.code in 0x064B..0x065F -> Unit
                    ch.code == 0x0670 -> Unit
                    ch.code in 0x06D6..0x06DC -> Unit
                    ch.code in 0x06DF..0x06E4 -> Unit
                    ch.code == 0x06E7 || ch.code == 0x06E8 -> Unit
                    ch.code in 0x06EA..0x06ED -> Unit
                    ch.code == 0x0640 -> Unit // tatweel (kashida)
                    ch.code == 0x200C || ch.code == 0x200D -> emit(' ', sourceIndex)
                    // Arabic-script variants -> Urdu forms.
                    ch == 'ي' || ch == 'ى' || ch == 'ئ' -> emit('ی', sourceIndex)
                    ch == 'ے' -> emit('ی', sourceIndex) // bari ye typed as choti ye
                    ch == 'ك' -> emit('ک', sourceIndex)
                    ch == 'ه' || ch == 'ة' || ch == 'ھ' -> emit('ہ', sourceIndex)
                    ch == 'أ' || ch == 'إ' || ch == 'آ' || ch == 'ٱ' ->
                        emit('ا', sourceIndex)
                    ch == 'ؤ' -> emit('و', sourceIndex)
                    ch == 'ء' -> Unit // standalone hamza carries no sound alone
                    // Arabic-Indic and Extended Arabic-Indic (Urdu) digits.
                    ch.code in 0x0660..0x0669 ->
                        emit('0' + (ch.code - 0x0660), sourceIndex)
                    ch.code in 0x06F0..0x06F9 ->
                        emit('0' + (ch.code - 0x06F0), sourceIndex)
                    // v4.21: Indic vowel marks are letters' sound,
                    // not decoration: कि != का, ਦਿਲ != ਦਾਲ. Latin/
                    // Arabic airaab folds above stay explicit.
                    ch.category == CharCategory.NON_SPACING_MARK ||
                        ch.category == CharCategory.COMBINING_SPACING_MARK ||
                        ch.category == CharCategory.ENCLOSING_MARK ->
                        emit(ch, sourceIndex)
                    ch.isLetterOrDigit() -> emit(ch.lowercaseChar(), sourceIndex)
                    else -> emit(' ', sourceIndex)
                }
            }
            sourceIndex += Character.charCount(codePoint)
        }
        // Collapse whitespace runs to one space and trim,
        // carrying the source index of the first space of
        // each run — the same result the old regex
        // replace + trim produced, now with its map.
        val result = StringBuilder(folded.length)
        var pendingSpaceIndex: Int? = null
        for (i in folded.indices) {
            val ch = folded[i]
            if (ch == ' ') {
                if (result.isNotEmpty() &&
                    pendingSpaceIndex == null
                ) {
                    pendingSpaceIndex = rawMap[i]
                }
            } else {
                pendingSpaceIndex?.let { spaceIndex ->
                    result.append(' ')
                    indexMap?.add(spaceIndex)
                    pendingSpaceIndex = null
                }
                result.append(ch)
                indexMap?.add(rawMap[i])
            }
        }
        return result.toString() to Unit
    }


    /** Parse a number typed with Urdu/Arabic digits (v3.98):
     *  isDigit() lets ۰-۹ through but toIntOrNull rejects
     *  them, so the field showed a number that never saved. */
    fun parseLocalizedInt(text: String): Int? {
        val folded = text.map { ch ->
            when (ch.code) {
                in 0x0660..0x0669 -> '0' + (ch.code - 0x0660)
                in 0x06F0..0x06F9 -> '0' + (ch.code - 0x06F0)
                else -> ch
            }
        }.joinToString("")
        return folded.toIntOrNull()
    }

    /** Normalized query words; empty for a blank/punctuation-only query. */
    fun tokens(query: String): List<String> =
        normalize(query).split(' ').filter { it.isNotEmpty() }

    /**
     * True when every query word appears somewhere in the
     * song's title, artist, album, genre or release year —
     * any order, across fields — or when the whole query
     * typed without spaces appears in the joined fields
     * (ZWNJ compounds and joined typing). An empty token
     * list matches everything, like a blank search box.
     */
    // v4.26: one shared alias map (data/RomanUrduAliases)
    // for search and AI keys, so the two can never drift.
    fun expandToken(token: String): Set<String> =
        RomanUrduAliases.expandToken(token)

    private fun isAliasToken(token: String): Boolean =
        RomanUrduAliases.isAliasToken(token)

    /**
     * One query token against haystack words (v4.24).
     * Alias-known words match by word-prefix only, so
     * "dil" finds Dil/Dilbar/دل but not Adil, and "sad"
     * does not claim Asad. Ordinary words keep the old
     * substring behaviour ("slam" still finds Aslam).
     */
    fun matchesToken(
        token: String,
        haystackWords: List<String>,
    ): Boolean {
        val forms = expandToken(token)
        return if (isAliasToken(token)) {
            haystackWords.any { word ->
                forms.any { word.startsWith(it) }
            }
        } else {
            haystackWords.any { word ->
                forms.any { it in word }
            }
        }
    }

    /**
     * Joined-typing fallback (v4.24), word-boundary
     * anchored: "دلنشین" finds "دل نشین" and "dil se"
     * finds "Dilse", but a mid-word substring such as
     * بنیاد no longer matches a دل query.
     */
    fun compactMatches(
        queryTokens: List<String>,
        haystackWords: List<String>,
    ): Boolean {
        if (queryTokens.isEmpty() || haystackWords.isEmpty()) {
            return false
        }
        // Alias-form combinations, bounded.
        // v4.28: every token must verify — a 7th word
        // was silently ignored (false positive). Cap
        // combinations by keeping the plain form plus
        // bounded variants, never by dropping tokens.
        var queries = setOf("")
        for (token in queryTokens) {
            val forms = expandToken(token)
            queries = queries.flatMap { prefix ->
                forms.map { prefix + it }
            }.toSet()
            if (queries.size > 256) {
                queries = queries.take(255).toSet() +
                    queryTokens.joinToString("")
            }
        }
        return haystackWords.indices.any { start ->
            val joined = haystackWords
                .drop(start).joinToString("")
            queries.any { it.isNotEmpty() && joined.startsWith(it) }
        }
    }

    /** Generic folded match for any surface (v4.23). */
    fun matchesText(haystack: String, query: String): Boolean {
        val queryTokens = tokens(query)
        if (queryTokens.isEmpty()) return true
        val words = normalize(haystack)
            .split(' ').filter { it.isNotEmpty() }
        return queryTokens.all { tok ->
            matchesToken(tok, words)
        } || compactMatches(queryTokens, words)
    }

    /** Bidi-isolate user text inside RTL sentences (v4.23). */
    fun bidiIsolate(text: String): String =
        "\u2066" + text + "\u2069"

    /**
     * One song's normalized search form, built once per
     * library change (v4.41) instead of re-folding every
     * title/artist/album on every keystroke. Matching,
     * ranking and category rules read exactly the same
     * folded words the per-call path computed — only
     * when they are computed changes.
     */
    class IndexedSong internal constructor(
        val song: Song,
        val words: List<String>,
        val normalizedTitle: String,
        val normalizedArtist: String,
    ) {
        val titleWords: List<String> =
            normalizedTitle.split(' ')
                .filter { it.isNotEmpty() }
    }

    fun indexSong(song: Song): IndexedSong =
        IndexedSong(
            song = song,
            // The exact joined-field fold the per-call
            // matcher always used, computed once.
            words = songWords(song),
            normalizedTitle = normalize(song.title),
            normalizedArtist = normalize(song.uploader),
        )

    fun indexSongs(songs: List<Song>): List<IndexedSong> =
        songs.map { indexSong(it) }

    /**
     * Relevance rank (v4.21) for a matched song: exact title,
     * title prefix, title word prefix, exact artist, then any
     * substring. Stable within a rank, category scope is the
     * caller's already-scoped list.
     */
    fun relevance(song: Song, queryTokens: List<String>): Int =
        relevance(indexSong(song), queryTokens)

    fun relevance(
        indexed: IndexedSong,
        queryTokens: List<String>,
    ): Int {
        if (queryTokens.isEmpty()) return 0
        val query = queryTokens.joinToString(" ")
        val title = indexed.normalizedTitle
        val artist = indexed.normalizedArtist
        // v4.22: alias forms rank too — "dil" must rank the
        // exact دل title above a "Dilbar" prefix, and a
        // multi-token query word-prefixes per token.
        val aliasQueries = queryTokens.map { expandToken(it) }
        fun titleEqualsAlias(): Boolean =
            aliasQueries.all { title in it } ||
                aliasQueries.map { forms ->
                    forms.firstOrNull { it in title.split(' ') }
                }.let { picked ->
                    picked.all { it != null } &&
                        title == picked.joinToString(" ")
                }
        val titleWords = title.split(' ')
        return when {
            title == query || titleEqualsAlias() -> 5
            title.startsWith(query) ||
                aliasQueries.first().any { title.startsWith(it) } -> 4
            queryTokens.all { tok ->
                expandToken(tok).any { form ->
                    titleWords.any { it.startsWith(form) }
                }
            } -> 3
            artist == query ||
                aliasQueries.all { artist in it } -> 2
            queryTokens.all { tok ->
                matchesToken(tok, titleWords)
            } -> 1
            else -> 0
        }
    }

    /**
     * Phonetic fold for the library-search fallback only
     * (v4.33): Roman-Urdu q/k and s/z spellings of the same
     * sound fold together ("qasida" ~ "kasida",
     * "zindagi" ~ "sindagi"). Latin letters only — Urdu
     * script, digits and short tokens never fold, so this
     * cannot widen a precise search. Deliberately separate
     * from [matchesToken]: queue, radio and smart-playlist
     * matching keep their exact behaviour.
     */
    fun phoneticFold(token: String): String? {
        if (token.length < 4 || !token.all { it in 'a'..'z' }) {
            return null
        }
        return token.map { ch ->
            when (ch) {
                'q' -> 'k'
                'z' -> 's'
                else -> ch
            }
        }.joinToString("")
    }

    /**
     * One token against haystack words under the phonetic
     * fold (v4.33), keeping the usual rule: alias-known
     * words match by word-prefix, ordinary words by
     * substring — both sides folded.
     */
    fun phoneticMatchesToken(
        token: String,
        haystackWords: List<String>,
    ): Boolean {
        val folded = phoneticFold(token) ?: return false
        val foldedWords = haystackWords.mapNotNull { word ->
            if (word.all { it in 'a'..'z' }) {
                word.map { ch ->
                    when (ch) {
                        'q' -> 'k'
                        'z' -> 's'
                        else -> ch
                    }
                }.joinToString("")
            } else {
                null
            }
        }
        return if (isAliasToken(token)) {
            foldedWords.any { it.startsWith(folded) }
        } else {
            foldedWords.any { folded in it }
        }
    }

    /**
     * Library/browse fallback match (v4.33): every token
     * matches exactly/alias as usual or phonetically, so a
     * mixed query ("atif qasida") still lands. Callers use
     * this only after the exact search returned nothing.
     */
    fun matchesPhonetic(
        song: Song,
        queryTokens: List<String>,
    ): Boolean = matchesPhonetic(indexSong(song), queryTokens)

    fun matchesPhonetic(
        indexed: IndexedSong,
        queryTokens: List<String>,
    ): Boolean {
        if (queryTokens.isEmpty()) return false
        val words = indexed.words
        return queryTokens.all { tok ->
            matchesToken(tok, words) ||
                phoneticMatchesToken(tok, words)
        }
    }

    /** Phonetic fallback for a browse group label (v4.33). */
    fun matchesPhoneticText(
        haystack: String,
        queryTokens: List<String>,
    ): Boolean {
        if (queryTokens.isEmpty()) return false
        val words = normalize(haystack)
            .split(' ').filter { it.isNotEmpty() }
        return queryTokens.all { tok ->
            matchesToken(tok, words) ||
                phoneticMatchesToken(tok, words)
        }
    }

    private fun songWords(song: Song): List<String> =
        normalize(
            listOfNotNull(
                song.title,
                song.uploader,
                song.album,
                song.genre,
                song.releaseYear?.toString(),
            ).joinToString(" "),
        ).split(' ').filter { it.isNotEmpty() }

    fun matches(song: Song, queryTokens: List<String>): Boolean =
        matches(indexSong(song), queryTokens)

    fun matches(
        indexed: IndexedSong,
        queryTokens: List<String>,
    ): Boolean {
        if (queryTokens.isEmpty()) return true
        val words = indexed.words
        if (queryTokens.all { tok ->
                matchesToken(tok, words)
            }
        ) {
            return true
        }
        return compactMatches(queryTokens, words)
    }

    /** One highlight span in the ORIGINAL text (v4.35). */
    data class HighlightRange(
        val start: Int,
        val endExclusive: Int,
    )

    /** Spans one row may paint; more is noise, not help. */
    const val MAX_HIGHLIGHT_RANGES = 12

    /** Query words considered for painting (search itself
     *  still verifies every word; this only bounds paint). */
    const val MAX_HIGHLIGHT_TOKENS = 8

    /**
     * Where [query] matched inside [text], as spans of the
     * original string (v4.35), for row highlighting. The
     * rules mirror the matcher, so paint never claims a
     * match the search did not make:
     *  - a direct same-spelling hit paints only the matched
     *    letters (prefix for alias-known words, substring
     *    otherwise, exactly like [matchesToken]);
     *  - a cross-script alias or alternate-spelling hit
     *    ("dil" in دلبر, "دل" in Dilbar) paints the whole
     *    word — there are no shared letters to point at;
     *  - joined typing ("dilse" over "Dil Se") paints the
     *    compact span across the space, word-boundary
     *    anchored like [compactMatches];
     *  - the phonetic fallback paints the whole word, and
     *    only when nothing direct matched in this text, so
     *    an exact hit elsewhere is never upstaged.
     * Spans are merged where they overlap or touch and
     * capped at [MAX_HIGHLIGHT_RANGES]. Blank query or no
     * match in this text (the song may have matched on
     * album/year) returns empty — the row stays plain.
     */
    fun highlightRanges(
        text: String,
        query: String,
    ): List<HighlightRange> {
        val queryTokens = tokens(query)
            .take(MAX_HIGHLIGHT_TOKENS)
        if (queryTokens.isEmpty() || text.isEmpty()) {
            return emptyList()
        }
        val mapped = normalizeWithMap(text)
        val norm = mapped.text
        if (norm.isEmpty()) return emptyList()
        // Words of the normalized text with their offsets.
        val words = mutableListOf<Triple<String, Int, Int>>()
        var i = 0
        while (i < norm.length) {
            if (norm[i] == ' ') {
                i++
            } else {
                val start = i
                while (i < norm.length && norm[i] != ' ') i++
                words += Triple(norm.substring(start, i), start, i)
            }
        }
        // Candidate spans in normalized offsets, bounded
        // while collecting so a one-letter query over a
        // long title cannot build an unbounded list.
        val normRanges = mutableListOf<Pair<Int, Int>>()
        fun addNorm(start: Int, end: Int) {
            if (normRanges.size < 64 && end > start) {
                normRanges += start to end
            }
        }
        for (token in queryTokens) {
            val forms = expandToken(token)
                .filter { it.isNotEmpty() }
            val alias = isAliasToken(token)
            for ((word, wordStart, wordEnd) in words) {
                if (alias) {
                    when {
                        word.startsWith(token) ->
                            addNorm(
                                wordStart,
                                wordStart + token.length,
                            )
                        forms.any {
                            it != token && word.startsWith(it)
                        } -> addNorm(wordStart, wordEnd)
                    }
                } else if (token in word) {
                    var at = word.indexOf(token)
                    while (at >= 0) {
                        addNorm(
                            wordStart + at,
                            wordStart + at + token.length,
                        )
                        at = word.indexOf(token, at + 1)
                    }
                } else if (forms.any { it != token && it in word }) {
                    addNorm(wordStart, wordEnd)
                }
            }
        }
        if (normRanges.isEmpty()) {
            addCompactHighlightRanges(
                norm, words, queryTokens, ::addNorm,
            )
        }
        if (normRanges.isEmpty()) {
            // Phonetic fallback, whole word only.
            for (token in queryTokens) {
                for ((word, wordStart, wordEnd) in words) {
                    if (phoneticMatchesToken(token, listOf(word))) {
                        addNorm(wordStart, wordEnd)
                    }
                }
            }
        }
        if (normRanges.isEmpty()) return emptyList()
        val original = normRanges.map { (start, end) ->
            val origStart = mapped.indexMap[start]
            var origEnd = mapped.indexMap[end - 1] + 1
            // Keep a trailing airaab/tatweel with its letter,
            // and never split a surrogate pair.
            if (origEnd in 1 until text.length &&
                text[origEnd - 1].isHighSurrogate()
            ) {
                origEnd++
            }
            while (origEnd < text.length &&
                (text[origEnd].category ==
                    CharCategory.NON_SPACING_MARK ||
                    text[origEnd].code == 0x0640)
            ) {
                origEnd++
            }
            HighlightRange(origStart, origEnd)
        }.sortedBy { it.start }
        val merged = mutableListOf<HighlightRange>()
        for (range in original) {
            val last = merged.lastOrNull()
            if (last != null && range.start <= last.endExclusive) {
                if (range.endExclusive > last.endExclusive) {
                    merged[merged.lastIndex] = HighlightRange(
                        last.start, range.endExclusive,
                    )
                }
            } else {
                merged += range
            }
        }
        return merged.take(MAX_HIGHLIGHT_RANGES)
    }

    /**
     * Joined-typing spans (v4.35): the query's alias-form
     * combinations (bounded exactly like [compactMatches])
     * searched in the space-free normalized text, anchored
     * at a word boundary, painting across the space the
     * user did not type.
     */
    private fun addCompactHighlightRanges(
        norm: String,
        words: List<Triple<String, Int, Int>>,
        queryTokens: List<String>,
        addNorm: (Int, Int) -> Unit,
    ) {
        val compact = StringBuilder(norm.length)
        val compactToNorm = ArrayList<Int>(norm.length)
        for (index in norm.indices) {
            if (norm[index] != ' ') {
                compact.append(norm[index])
                compactToNorm.add(index)
            }
        }
        if (compact.isEmpty()) return
        // Compact offset where each word begins.
        val wordStarts = HashSet<Int>()
        var compactPos = 0
        for ((word, _, _) in words) {
            wordStarts += compactPos
            compactPos += word.length
        }
        var queries = setOf("")
        for (token in queryTokens) {
            val forms = expandToken(token)
            queries = queries.flatMap { prefix ->
                forms.map { prefix + it }
            }.toSet()
            if (queries.size > 256) {
                queries = queries.take(255).toSet() +
                    queryTokens.joinToString("")
            }
        }
        val compactText = compact.toString()
        for (variant in queries) {
            if (variant.isEmpty() ||
                variant.length > compactText.length
            ) {
                continue
            }
            var at = compactText.indexOf(variant)
            while (at >= 0) {
                if (at in wordStarts) {
                    addNorm(
                        compactToNorm[at],
                        compactToNorm[at + variant.length - 1] + 1,
                    )
                }
                at = compactText.indexOf(variant, at + 1)
            }
        }
    }
}
