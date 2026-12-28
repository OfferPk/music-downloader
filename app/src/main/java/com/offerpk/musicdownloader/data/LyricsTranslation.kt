package com.offerpk.musicdownloader.data

import java.security.MessageDigest

/**
 * Lyrics translation / transliteration (v2.83), pure and unit-tested.
 *
 * Honesty rule first: the app never invents a translation. There is no
 * translation service, model or API key in this app, so the alternate
 * text is always words the user pasted themselves — a translation or a
 * transliteration (for example Urdu script lyrics written out in Roman
 * Urdu) in the language the user chose. It is cached offline in the
 * same track_lyrics row as the original, displayed *under* the
 * original line it belongs to, and the original lyrics are never
 * replaced, edited or hidden by it.
 *
 * Stale rule: every saved alternate carries the checksum of the
 * original lyrics it was written for. If the original later changes
 * (a refresh fetches different lyrics, or the user pastes new ones),
 * the alternate no longer belongs to what is on screen, so it is
 * stripped instead of being shown against the wrong words. The user
 * can paste it again for the new original; nothing else is touched.
 */

/** What the user's alternate text is. Stored by [name]. */
enum class LyricsAlternateKind { TRANSLATION, TRANSLITERATION }

/**
 * Language the user wants the alternate text in: English,
 * Roman Urdu, or Urdu script (v4.30 — the app's own Urdu
 * is script, so a pasted script translation must be
 * labelable as what it is). Stored by [tag]; old stored
 * "en"/"ur-Latn" values keep their exact meaning.
 */
enum class LyricsAlternateLanguage(val tag: String) {
    ENGLISH("en"),
    ROMAN_URDU("ur-Latn"),
    URDU_SCRIPT("ur-Arab"),
    ;

    companion object {
        /** Unknown / absent tags fall back to English, never crash. */
        fun fromTag(tag: String?): LyricsAlternateLanguage {
            val clean = tag?.trim().orEmpty()
            // Bare "ur" is script Urdu in BCP-47 default.
            if (clean.equals("ur", ignoreCase = true)) {
                return URDU_SCRIPT
            }
            return entries.firstOrNull {
                it.tag.equals(clean, ignoreCase = true)
            } ?: ENGLISH
        }

        /**
         * Default for a user who never chose: follow the app
         * language. An explicit Arab-script UI tag gets
         * script; plain Urdu keeps the long-standing Roman
         * default so nothing changes under existing users.
         */
        fun defaultForUiLanguage(uiLanguageTag: String?): LyricsAlternateLanguage {
            val clean = uiLanguageTag?.trim()?.lowercase().orEmpty()
            return when {
                clean.contains("arab") -> URDU_SCRIPT
                clean.startsWith("ur") -> ROMAN_URDU
                else -> ENGLISH
            }
        }
    }
}

/** One user-pasted alternate text, tied to one original by checksum. */
data class LyricsAlternate(
    val text: String,
    val kind: LyricsAlternateKind,
    val language: LyricsAlternateLanguage,
    /** [LyricsTranslation.checksum] of the original it belongs to. */
    val originalChecksum: String,
)

/** Why a pasted alternate was refused; null means it was accepted. */
enum class LyricsAlternateRejection { BLANK, TOO_LONG, SAME_AS_ORIGINAL }

/** One original line with its alternate line (either may be blank). */
data class LyricsLinePair(val original: String, val alternate: String)

object LyricsTranslation {

    /** Generous cap: a long qawwali translation still fits easily. */
    const val MAX_CHARS = 20_000

    private val LRC_TIMESTAMP = Regex("""\[\d+:\d{1,2}(?:[.:]\d{1,3})?]""")
    private val LRC_TAG = Regex(
        """\[(?:ti|ar|al|by|offset|length|re|ve):[^\]]*]""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * The original text an alternate belongs to: the synced half when
     * it really has timed lines, else the plain half, else blank.
     * Mirrors [LyricsDisplayPolicy] so the checksum always covers the
     * words actually shown.
     */
    fun originalText(syncedLrc: String?, plainLyrics: String?): String =
        when (LyricsDisplayPolicy.decide(syncedLrc, plainLyrics)) {
            LyricsDisplay.SYNCED -> LrcParser.parse(syncedLrc.orEmpty())
                .joinToString("\n") { it.text }
            LyricsDisplay.PLAIN -> plainLyrics.orEmpty()
            LyricsDisplay.NONE -> ""
        }

    /**
     * Stable checksum of the shown original. Whitespace-only edits
     * (trailing spaces, blank-line padding, CRLF) do not orphan a
     * good alternate; any real word change does.
     */
    fun checksum(originalText: String): String {
        val normalised = originalText
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .lines()
            .map { it.trim() }
            .dropWhile { it.isEmpty() }
            .dropLastWhile { it.isEmpty() }
            .joinToString("\n")
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(normalised.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    /**
     * Cleans pasted alternate text: LRC timestamps/tags are stripped
     * (users often paste a synced translation; the timing already
     * lives on the original), CRLF is normalised, and outer blank
     * lines go. Inner lines — including blank ones, which keep the
     * line-by-line pairing aligned — are preserved exactly.
     */
    fun cleanAlternate(raw: String): String =
        raw.replace("\r\n", "\n").replace('\r', '\n')
            .lines()
            .map { line ->
                LRC_TAG.replace(LRC_TIMESTAMP.replace(line, ""), "").trimEnd()
            }
            .dropWhile { it.isBlank() }
            .dropLastWhile { it.isBlank() }
            .joinToString("\n")

    /**
     * Validates a paste before saving. [LyricsAlternateRejection
     * .SAME_AS_ORIGINAL] is the no-fake-translation guard: pasting the
     * original words back must never be labelled a translation.
     */
    fun rejectionFor(
        rawAlternate: String,
        originalText: String,
    ): LyricsAlternateRejection? {
        val cleaned = cleanAlternate(rawAlternate)
        if (cleaned.isBlank()) return LyricsAlternateRejection.BLANK
        if (cleaned.length > MAX_CHARS) return LyricsAlternateRejection.TOO_LONG
        if (sameWords(cleaned, originalText)) {
            return LyricsAlternateRejection.SAME_AS_ORIGINAL
        }
        return null
    }

    /** Word-for-word equality ignoring case, spacing and punctuation. */
    fun sameWords(a: String, b: String): Boolean {
        fun words(value: String): List<String> = value.lowercase()
            .replace(Regex("""[^\p{L}\p{N}]+"""), " ")
            .split(' ')
            .filter { it.isNotEmpty() }
        val wordsA = words(a)
        return wordsA.isNotEmpty() && wordsA == words(b)
    }

    /**
     * Builds the alternate to store for [originalText], or null when
     * the paste is refused (see [rejectionFor]). The stored text is
     * the cleaned paste; the checksum binds it to this original.
     */
    fun build(
        rawAlternate: String,
        kind: LyricsAlternateKind,
        language: LyricsAlternateLanguage,
        originalText: String,
    ): LyricsAlternate? {
        if (rejectionFor(rawAlternate, originalText) != null) return null
        return LyricsAlternate(
            text = cleanAlternate(rawAlternate),
            kind = kind,
            language = language,
            originalChecksum = checksum(originalText),
        )
    }

    /** True only while the alternate still belongs to this original. */
    fun isCurrent(alternate: LyricsAlternate?, originalText: String): Boolean =
        alternate != null &&
            alternate.text.isNotBlank() &&
            originalText.isNotBlank() &&
            alternate.originalChecksum == checksum(originalText)

    /**
     * The alternate safe to show/store against [originalText]: itself
     * when current, null when absent, blank or stale. Callers strip a
     * stale alternate rather than display it against new words.
     */
    fun currentOrNull(
        alternate: LyricsAlternate?,
        originalText: String,
    ): LyricsAlternate? = alternate?.takeIf { isCurrent(it, originalText) }

    /** Reads the stored columns back into an alternate, or null. */
    fun fromStored(
        text: String?,
        kindName: String?,
        languageTag: String?,
        originalChecksum: String?,
    ): LyricsAlternate? {
        val cleaned = text?.takeIf { it.isNotBlank() } ?: return null
        val checksum = originalChecksum?.takeIf { it.isNotBlank() } ?: return null
        return LyricsAlternate(
            text = cleaned,
            kind = LyricsAlternateKind.entries
                .firstOrNull { it.name == kindName }
                ?: LyricsAlternateKind.TRANSLATION,
            language = LyricsAlternateLanguage.fromTag(languageTag),
            originalChecksum = checksum,
        )
    }

    /**
     * Pairs original lines with alternate lines by position. Neither
     * side is ever dropped: extra alternate lines trail with a blank
     * original, extra original lines keep a blank alternate, so the
     * user's words and the song's words both survive a line-count
     * mismatch.
     */
    fun pairLines(
        originalLines: List<String>,
        alternateText: String?,
    ): List<LyricsLinePair> {
        val alternateLines = alternateText
            ?.takeIf { it.isNotBlank() }
            ?.lines()
            .orEmpty()
        val count = maxOf(originalLines.size, alternateLines.size)
        return (0 until count).map { index ->
            LyricsLinePair(
                original = originalLines.getOrElse(index) { "" },
                alternate = alternateLines.getOrElse(index) { "" },
            )
        }
    }
}
