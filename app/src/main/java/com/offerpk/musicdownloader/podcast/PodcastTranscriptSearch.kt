package com.offerpk.musicdownloader.podcast

/**
 * Podcast transcript search (v4.61 slice A): search the
 * episode's own real captions and jump to the moment a
 * word was spoken.
 *
 * Pure logic, no Android, no network: the sentences come
 * from [PodcastCaptionFetcher] (the same real caption
 * track Podcast Urdu already uses — creator manual
 * captions first, original-language auto captions as the
 * fallback) and the search itself runs only on this
 * phone. Nothing here downloads, translates, stores or
 * sends anything: no backup, no Gemini, no key, taste or
 * listening history is touched. When an episode has no
 * captions there is no transcript to search and the UI
 * says so plainly — a transcript is never made up.
 */

/** One caption sentence that contains the searched words. */
data class PodcastTranscriptHit(
    /** Index into the searched sentence list. */
    val sentenceIndex: Int,
    /**
     * Jump target: the match's estimated moment inside
     * the sentence (by its position in the text), so a
     * long caption sentence still lands near the spoken
     * words. Always inside the real caption span
     * [sentenceStartMs]..[endMs], never outside it.
     */
    val startMs: Long,
    /** The caption sentence's own real start. */
    val sentenceStartMs: Long,
    val endMs: Long,
    /** The sentence exactly as the captions wrote it. */
    val text: String,
    /** Match span inside [text], for highlighting. */
    val matchStart: Int,
    val matchEnd: Int,
)

/** Search outcome: shown hits plus the honest total. */
data class PodcastTranscriptSearchResult(
    val hits: List<PodcastTranscriptHit>,
    /** Every matching sentence, shown or capped away. */
    val totalMatches: Int,
) {
    val truncated: Boolean get() = totalMatches > hits.size
}

object PodcastTranscriptSearch {

    /** Shorter than this is not a search, only a hint. */
    const val MIN_QUERY_CHARS = 2

    /** A pasted paragraph is capped, never a hang. */
    const val MAX_QUERY_CHARS = 80

    /** Rows shown at once; the total still prints. */
    const val MAX_RESULTS = 100

    /**
     * The query as it will actually be searched: trimmed,
     * capped, whitespace collapsed. Empty when nothing
     * searchable was typed.
     */
    fun cleanQuery(raw: String): String =
        raw.replace(Regex("\\s+"), " ")
            .trim()
            .take(MAX_QUERY_CHARS)
            .trim()

    /** True when [raw] carries enough to search with. */
    fun searchable(raw: String): Boolean =
        normalize(cleanQuery(raw)).text.length >=
            MIN_QUERY_CHARS

    /**
     * Find every sentence containing the searched words
     * as one phrase, in caption (time) order. Matching
     * ignores case, punctuation and Arabic-script letter
     * variants (ي/ی, ك/ک, ه/ہ, diacritics, tatweel) so an
     * Urdu caption and an Urdu query typed on another
     * keyboard still meet; the hit keeps the caption's
     * own text and the exact span to highlight. One hit
     * per sentence (its first match) — the jump target
     * is the sentence start either way. Blank or too
     * short queries and broken sentences (blank text,
     * negative start) match nothing.
     */
    fun search(
        sentences: List<CaptionSentence>,
        rawQuery: String,
        maxResults: Int = MAX_RESULTS,
    ): PodcastTranscriptSearchResult {
        val query = normalize(cleanQuery(rawQuery)).text
        if (query.length < MIN_QUERY_CHARS) {
            return PodcastTranscriptSearchResult(
                emptyList(), totalMatches = 0,
            )
        }
        val cap = maxResults.coerceAtLeast(0)
        val hits = mutableListOf<PodcastTranscriptHit>()
        var total = 0
        sentences.forEachIndexed { index, sentence ->
            if (sentence.text.isBlank() ||
                sentence.startMs < 0L
            ) {
                return@forEachIndexed
            }
            val normalized = normalize(sentence.text)
            val at = normalized.text.indexOf(query)
            if (at < 0) return@forEachIndexed
            total++
            if (hits.size < cap) {
                val matchStart = normalized.map[at]
                val matchEnd =
                    normalized.map[at + query.length - 1] + 1
                val endMs = sentence.endMs
                    .coerceAtLeast(sentence.startMs)
                val jumpMs = if (sentence.text.isEmpty()) {
                    sentence.startMs
                } else {
                    sentence.startMs +
                        (endMs - sentence.startMs) *
                        matchStart / sentence.text.length
                }
                hits.add(
                    PodcastTranscriptHit(
                        sentenceIndex = index,
                        startMs = jumpMs.coerceIn(
                            sentence.startMs, endMs,
                        ),
                        sentenceStartMs = sentence.startMs,
                        endMs = endMs,
                        text = sentence.text,
                        matchStart = matchStart
                            .coerceIn(0, sentence.text.length),
                        matchEnd = matchEnd.coerceIn(
                            matchStart, sentence.text.length,
                        ),
                    ),
                )
            }
        }
        return PodcastTranscriptSearchResult(hits, total)
    }

    /** Normalized text plus, per character, its source index. */
    private class Normalized(
        val text: String,
        val map: IntArray,
    )

    /**
     * Lowercase, fold Arabic-script variants, drop
     * diacritics/tatweel, turn punctuation into spaces
     * and collapse runs of spaces — while remembering
     * where every surviving character came from, so a
     * match can be highlighted in the original caption.
     */
    private fun normalize(raw: String): Normalized {
        val out = StringBuilder(raw.length)
        val map = mutableListOf<Int>()
        var pendingSpaceFrom = -1
        raw.forEachIndexed { index, ch ->
            val folded = fold(ch) ?: return@forEachIndexed
            if (folded == ' ') {
                if (out.isNotEmpty() &&
                    pendingSpaceFrom < 0
                ) {
                    pendingSpaceFrom = index
                }
                return@forEachIndexed
            }
            if (pendingSpaceFrom >= 0) {
                out.append(' ')
                map.add(pendingSpaceFrom)
                pendingSpaceFrom = -1
            }
            out.append(folded)
            map.add(index)
        }
        return Normalized(out.toString(), map.toIntArray())
    }

    /**
     * One character folded for matching, or null when it
     * carries no searchable sound (diacritic, tatweel,
     * zero-width mark). Punctuation becomes a space so
     * "hello, world" and "hello world" are one phrase.
     */
    private fun fold(ch: Char): Char? = when {
        ch in 'ً'..'ٟ' || ch == 'ٰ' ||
            ch == 'ـ' || ch.code == 0x200C ||
            ch.code == 0x200D || ch.code == 0xFEFF ->
            null
        ch == 'ي' || ch == 'ى' || ch == 'ئ' -> 'ی'
        ch == 'ك' -> 'ک'
        ch == 'ه' || ch == 'ة' -> 'ہ'
        ch == 'ؤ' -> 'و'
        ch.isLetterOrDigit() -> ch.lowercaseChar()
        else -> ' '
    }
}
