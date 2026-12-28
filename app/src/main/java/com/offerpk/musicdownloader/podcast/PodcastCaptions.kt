package com.offerpk.musicdownloader.podcast

/**
 * Podcast Urdu (v3.67 Hissa 5): timed captions -> clean sentences.
 *
 * Pure logic, no Android: parses the WebVTT (or SRT) file yt-dlp
 * writes for ONE caption track, removes the rolling repetition
 * YouTube auto captions are famous for (each cue repeats the tail
 * of the previous one), and joins the words into sentences that
 * keep their start/end time so the Urdu voice can follow the
 * video clock. Nothing here downloads, translates or speaks.
 */

/** One raw caption cue exactly as written in the file. */
data class CaptionCue(
    val startMs: Long,
    val endMs: Long,
    val text: String,
)

/** One speakable sentence with the video time it belongs to. */
data class CaptionSentence(
    val startMs: Long,
    val endMs: Long,
    val text: String,
)

object PodcastCaptions {

    /** A sentence longer than this is split even without a full stop. */
    const val MAX_SENTENCE_WORDS = 28

    /** A silence gap longer than this ends the current sentence. */
    const val GAP_ENDS_SENTENCE_MS = 2_500L

    /** Hard cap so a broken/huge caption file can never OOM the tab. */
    const val MAX_SENTENCES = 4_000

    // v4.23: title abbreviations that never end a sentence.
    private val ABBREVIATIONS = setOf(
        "mr.", "mrs.", "ms.", "dr.", "prof.", "etc.",
        "e.g.", "i.e.", "vs.", "st.", "sr.", "jr.",
        "approx.", "dept.", "govt.", "fig.", "no.",
    )
    const val MAX_OVERLAP_WORDS = 64

    /** v3.97: raw cue cap before sentence building. */
    const val MAX_CUES = 20_000

    /** v3.97: caption file read cap (bytes). */
    const val MAX_CAPTION_BYTES = 4L * 1024 * 1024

    private val TIME_LINE = Regex(
        """(\d{1,2}):(\d{2}):(\d{2})[.,](\d{1,3})\s*-->\s*""" +
            """(\d{1,2}):(\d{2}):(\d{2})[.,](\d{1,3})""",
    )
    private val SHORT_TIME_LINE = Regex(
        """(\d{1,2}):(\d{2})[.,](\d{1,3})\s*-->\s*""" +
            """(\d{1,2}):(\d{2})[.,](\d{1,3})""",
    )
    private val TAG = Regex("""<[^>]*>""")
    private val BRACKET_ONLY = Regex("""^[\[(][^\])]*[\])]$""")

    /**
     * Parse WebVTT or SRT text into cues. Cue settings after the
     * end time, NOTE/STYLE blocks, inline timing tags and
     * bracket-only cues like "[Music]" are dropped — they are not
     * speech and must never be translated or read aloud.
     */
    fun parseCues(raw: String): List<CaptionCue> {
        if (raw.isBlank()) return emptyList()
        val cues = mutableListOf<CaptionCue>()
        // v3.97: bounded input even if a caller read a
        // huge file; the fetcher caps bytes before this.
        val bounded = if (raw.length > MAX_CAPTION_BYTES) {
            raw.substring(0, MAX_CAPTION_BYTES.toInt())
        } else {
            raw
        }
        val lines = bounded.replace("\r\n", "\n")
            .replace('\r', '\n').lines()
        var i = 0
        while (i < lines.size) {
            val line = lines[i].trim()
            val times = parseTimeLine(line)
            if (times == null) {
                i++
                continue
            }
            val (startMs, endMs) = times
            i++
            val textLines = mutableListOf<String>()
            while (i < lines.size && lines[i].isNotBlank()) {
                if (textLines.size < 8) {
                    textLines.add(lines[i].take(1_000))
                }
                i++
            }
            val text = cleanText(textLines.joinToString(" "))
            if (text.isNotEmpty() && endMs > startMs &&
                !BRACKET_ONLY.matches(text)
            ) {
                cues.add(CaptionCue(startMs, endMs, text))
                if (cues.size >= MAX_CUES) break
            }
        }
        return cues.sortedBy { it.startMs }
    }

    private fun parseTimeLine(line: String): Pair<Long, Long>? {
        TIME_LINE.find(line)?.let { m ->
            val g = m.groupValues
            return toMs(g[1], g[2], g[3], g[4]) to
                toMs(g[5], g[6], g[7], g[8])
        }
        SHORT_TIME_LINE.find(line)?.let { m ->
            val g = m.groupValues
            return toMs("0", g[1], g[2], g[3]) to
                toMs("0", g[4], g[5], g[6])
        }
        return null
    }

    private fun toMs(h: String, m: String, s: String, ms: String): Long =
        ((h.toLong() * 60 + m.toLong()) * 60 + s.toLong()) * 1000 +
            ms.padEnd(3, '0').take(3).toLong()

    /** Strip tags/entities, collapse spaces. Speech text only. */
    fun cleanText(raw: String): String {
        var text = raw.replace(TAG, " ")
        text = Regex("""&#x([0-9a-fA-F]+);""").replace(text) {
            it.groupValues[1].toIntOrNull(16)
                ?.takeIf { code -> code in 32..0x10FFFF }
                ?.let { code -> String(Character.toChars(code)) }
                ?: " "
        }
        text = Regex("""&#(\d+);""").replace(text) {
            it.groupValues[1].toIntOrNull()
                ?.takeIf { code -> code in 32..0x10FFFF }
                ?.let { code -> String(Character.toChars(code)) }
                ?: " "
        }
        return text
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
        .replace("&rsquo;", "'")
        .replace("&lsquo;", "'")
        .replace("&ldquo;", "\"")
        .replace("&rdquo;", "\"")
        .replace("&hellip;", "…")
        .replace("&mdash;", "—")
        .replace("&ndash;", "–")
        .replace("&nbsp;", " ")
        .replace(Regex("""\s+"""), " ")
        .trim()
        .replace(Regex("""^[\[(][^\])]{1,40}[\])]\s*"""), "")
        .replace(Regex("""\s*[\[(][^\])]{1,40}[\])]$"""), "")
        .trim()
        // v4.23: speaker labels / dialogue marks are not
        // speech — Urdu TTS must not read "JOHN:" aloud.
        // Only a leading label strips; "Note: ye hai"
        // mid-sentence colon text stays.
        .replace(
            Regex(
                """^>>\s*(?:[A-Za-z][A-Za-z0-9 .'-]{0,30}:\s*)?""",
            ),
            "",
        )
        .replace(
            Regex("""^[A-Z][A-Z0-9 .'-]{1,30}:\s+"""),
            "",
        )
        .replace(Regex("""^-\s+"""), "")
        .trim()
    }

    private data class TimedWord(
        val word: String,
        val startMs: Long,
        val endMs: Long,
    )

    private fun normalize(word: String): String =
        word.lowercase().trim('.', ',', '!', '?', ';', ':', '"', '\'', '۔', '؟', '،', '؛')

    /**
     * Rolling-caption dedupe at word level: YouTube auto cues
     * repeat the previous words and add a few new ones. For each
     * cue we find the longest overlap between the tail of the
     * words collected so far and the head of this cue, and keep
     * only the genuinely new words, timed inside their cue.
     * A cue that adds nothing new (pure repeat) is dropped.
     */
    private fun dedupeWords(cues: List<CaptionCue>): List<TimedWord> {
        val words = mutableListOf<TimedWord>()
        // Normalized forms cached beside words (v4.14):
        // overlap checks never re-normalize the whole tail.
        val normalized = mutableListOf<String>()
        for (cue in cues) {
            // Sentence cap is 4,000 x 28 words; stop feeding
            // dedupe far beyond what can ever be shown.
            if (words.size >= MAX_SENTENCES * MAX_SENTENCE_WORDS) {
                break
            }
            val cueWords = cue.text.split(' ').filter { it.isNotBlank() }
            if (cueWords.isEmpty()) continue
            val gapFromPrevious = words.lastOrNull()?.let {
                cue.startMs - it.endMs
            } ?: 0L
            // Rolling captions repeat at most the previous
            // cue (tens of words); bounding the overlap
            // window keeps a huge caption file linear-ish
            // instead of quadratic (v4.14).
            val maxOverlap = if (
                gapFromPrevious > GAP_ENDS_SENTENCE_MS
            ) {
                0
            } else {
                minOf(words.size, cueWords.size, MAX_OVERLAP_WORDS)
            }
            val cueNormalized = cueWords.map { normalize(it) }
            var overlap = 0
            for (k in maxOverlap downTo 1) {
                val start = normalized.size - k
                val matches = (0 until k).all { j ->
                    normalized[start + j] == cueNormalized[j]
                }
                if (matches) {
                    overlap = k
                    break
                }
            }
            val fresh = cueWords.drop(overlap)
            if (fresh.isEmpty()) continue
            // Spread the new words across the part of the cue that
            // follows the repeated head, so sentence times stay
            // close to when the words were actually spoken.
            val spanStart = cue.startMs +
                (cue.endMs - cue.startMs) * overlap / cueWords.size
            val span = (cue.endMs - spanStart).coerceAtLeast(1L)
            fresh.forEachIndexed { index, word ->
                val wStart = spanStart + span * index / fresh.size
                val wEnd = spanStart + span * (index + 1) / fresh.size
                words.add(TimedWord(word, wStart, wEnd.coerceAtLeast(wStart + 1)))
                normalized.add(normalize(word))
            }
        }
        return words
    }

    /**
     * Cues -> sentences. A sentence ends at . ! ? … ۔ ؟ (not after a
     * known abbreviation-ish single letter), at a long silence
     * gap, or at [MAX_SENTENCE_WORDS]. Sentence end is capped at
     * the next sentence's start so times never overlap.
     */
    fun toSentences(cues: List<CaptionCue>): List<CaptionSentence> {
        val words = dedupeWords(cues)
        if (words.isEmpty()) return emptyList()
        val sentences = mutableListOf<CaptionSentence>()
        var current = mutableListOf<TimedWord>()
        fun flush() {
            if (current.isEmpty()) return
            val text = current.joinToString(" ") { it.word }
                .replace(Regex("""\s+([,.!?;:۔؟،؛])"""), "$1")
                .trim()
            if (text.isNotEmpty()) {
                sentences.add(
                    CaptionSentence(
                        startMs = current.first().startMs,
                        endMs = current.last().endMs,
                        text = text,
                    ),
                )
            }
            current = mutableListOf()
        }
        for ((index, word) in words.withIndex()) {
            val previous = words.getOrNull(index - 1)
            if (previous != null && current.isNotEmpty() &&
                word.startMs - previous.endMs > GAP_ENDS_SENTENCE_MS
            ) {
                flush()
            }
            current.add(word)
            val endsSentence = word.word.endsWith('.') ||
                word.word.endsWith('!') ||
                word.word.endsWith('?') ||
                word.word.endsWith('…') ||
                word.word.endsWith('۔') ||
                word.word.endsWith('؟')
            // "e.g." / "Mr." style stops do not end it
            // (v4.23: abbreviations + decimals too, or
            // "Dr. Ahmed" splits and translation breaks).
            val singleLetterStop = word.word.length == 2 &&
                word.word[0].isLetter() && word.word[1] == '.'
            val abbreviationStop = word.word.lowercase()
                .trim('"', '\'', ')', ']') in ABBREVIATIONS ||
                Regex("""^\d+\.\d+$""").matches(word.word)
            if ((endsSentence && !singleLetterStop &&
                    !abbreviationStop) ||
                current.size >= MAX_SENTENCE_WORDS
            ) {
                flush()
            }
            if (sentences.size >= MAX_SENTENCES) break
        }
        // v4.23: cap is exact — flush must not mint
        // sentence MAX+1 after the loop break.
        if (sentences.size < MAX_SENTENCES) flush()
        // Cap each end at the next start; keep ends after starts.
        return sentences.mapIndexed { index, sentence ->
            val nextStart = sentences.getOrNull(index + 1)?.startMs
            val cappedEnd = if (nextStart != null) {
                minOf(sentence.endMs, nextStart)
            } else {
                sentence.endMs
            }
            sentence.copy(
                endMs = cappedEnd.coerceAtLeast(sentence.startMs + 1),
            )
        }
    }

    /** Convenience: caption file text straight to sentences. */
    fun sentencesFrom(raw: String): List<CaptionSentence> =
        toSentences(parseCues(raw))
}
