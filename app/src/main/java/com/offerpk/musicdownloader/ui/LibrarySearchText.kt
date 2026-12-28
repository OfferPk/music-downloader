package com.offerpk.musicdownloader.ui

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
    fun normalize(text: String): String {
        val decomposed = Normalizer.normalize(text, Normalizer.Form.NFD)
        val folded = StringBuilder(decomposed.length)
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
                ch.code == 0x200C || ch.code == 0x200D -> folded.append(' ')
                // Arabic-script variants -> Urdu forms.
                ch == 'ي' || ch == 'ى' || ch == 'ئ' -> folded.append('ی')
                ch == 'ے' -> folded.append('ی') // bari ye typed as choti ye
                ch == 'ك' -> folded.append('ک')
                ch == 'ه' || ch == 'ة' || ch == 'ھ' -> folded.append('ہ')
                ch == 'أ' || ch == 'إ' || ch == 'آ' || ch == 'ٱ' ->
                    folded.append('ا')
                ch == 'ؤ' -> folded.append('و')
                ch == 'ء' -> Unit // standalone hamza carries no sound alone
                // Arabic-Indic and Extended Arabic-Indic (Urdu) digits.
                ch.code in 0x0660..0x0669 ->
                    folded.append('0' + (ch.code - 0x0660))
                ch.code in 0x06F0..0x06F9 ->
                    folded.append('0' + (ch.code - 0x06F0))
                // v4.21: Indic vowel marks are letters' sound,
                // not decoration: कि != का, ਦਿਲ != ਦਾਲ. Latin/
                // Arabic airaab folds above stay explicit.
                ch.category == CharCategory.NON_SPACING_MARK ||
                    ch.category == CharCategory.COMBINING_SPACING_MARK ||
                    ch.category == CharCategory.ENCLOSING_MARK ->
                    folded.append(ch)
                ch.isLetterOrDigit() -> folded.append(ch.lowercaseChar())
                else -> folded.append(' ')
            }
        }
        return folded.toString().replace(WHITESPACE, " ").trim()
    }

    private val WHITESPACE = Regex("\\s+")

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
    // v4.06: common Roman-Urdu <-> Urdu-script words, so
    // "dil" finds دل and دل finds "Dil". Matching only;
    // stored titles never change.
    private val ALIASES = mapOf(
        "dil" to "دل", "mohabbat" to "محبت", "ishq" to "عشق",
        "naat" to "نعت", "qawwali" to "قوالی", "gaana" to "گانا",
        "gana" to "گانا", "sad" to "اداس", "udaas" to "اداس",
        "punjabi" to "پنجابی", "sufi" to "صوفی", "allah" to "اللہ",
        "muhammad" to "محمد", "madina" to "مدینہ",
        "makkah" to "مکہ", "ramzan" to "رمضان",
        "eid" to "عید", "dua" to "دعا", "hamd" to "حمد",
        // v4.23 high-frequency words.
        "pyaar" to "پیار", "pyar" to "پیار",
        "zindagi" to "زندگی", "nabi" to "نبی",
        "rasool" to "رسول", "sarkar" to "سرکار",
        "mehfil" to "محفل", "kalaam" to "کلام",
        "kalam" to "کلام", "manqabat" to "منقبت",
        "yaad" to "یاد", "dard" to "درد",
        // v4.24 common Roman-Urdu spellings.
        "muhabbat" to "محبت", "qawali" to "قوالی",
        "udas" to "اداس", "yad" to "یاد",
    )
    // v4.23: multi-map — گانا expands to gaana AND gana,
    // اداس to sad AND udaas; associate() dropped variants.
    private val ALIASES_REVERSE: Map<String, Set<String>> =
        ALIASES.entries.groupBy({ it.value }, { it.key })
            .mapValues { it.value.toSet() }

    /**
     * Alias closure (v4.24): token -> Urdu canonical ->
     * every Roman variant, so "muhabbat" also finds a
     * Roman "Mohabbat" title and "gaana"/"gana" agree.
     */
    fun expandToken(token: String): Set<String> {
        val canonical = ALIASES[token] ?: token
        return setOf(token, canonical) +
            ALIASES_REVERSE[canonical].orEmpty() +
            ALIASES_REVERSE[token].orEmpty()
    }

    private fun isAliasToken(token: String): Boolean =
        token in ALIASES || token in ALIASES_REVERSE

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
        var queries = setOf("")
        for (token in queryTokens.take(6)) {
            queries = queries.flatMap { prefix ->
                expandToken(token).map { prefix + it }
            }.toSet()
            if (queries.size > 256) break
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
        }
    }

    /** Bidi-isolate user text inside RTL sentences (v4.23). */
    fun bidiIsolate(text: String): String =
        "\u2066" + text + "\u2069"

    /**
     * Relevance rank (v4.21) for a matched song: exact title,
     * title prefix, title word prefix, exact artist, then any
     * substring. Stable within a rank, category scope is the
     * caller's already-scoped list.
     */
    fun relevance(song: Song, queryTokens: List<String>): Int {
        if (queryTokens.isEmpty()) return 0
        val query = queryTokens.joinToString(" ")
        val title = normalize(song.title)
        val artist = normalize(song.uploader)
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

    fun matches(song: Song, queryTokens: List<String>): Boolean {
        if (queryTokens.isEmpty()) return true
        val haystack = normalize(
            listOfNotNull(
                song.title,
                song.uploader,
                song.album,
                song.genre,
                song.releaseYear?.toString(),
            ).joinToString(" "),
        )
        val words = haystack.split(' ')
            .filter { it.isNotEmpty() }
        if (queryTokens.all { tok ->
                matchesToken(tok, words)
            }
        ) {
            return true
        }
        return compactMatches(queryTokens, words)
    }
}
