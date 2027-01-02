package com.offerpk.musicdownloader.download

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Base64

/**
 * Known title for a gate-held / held-overflow job
 * (v4.57 slice B).
 *
 * The label is display state only: it is the exact
 * title the caller already knew at submit time
 * (a Search result's title), never guessed from a
 * URL, a category or another job, and it is never
 * part of a job's identity — pair keys, card keys,
 * dialog keys and cancel/start matching all stay
 * owner + URL + category + options (+ gate/flags),
 * so two copies of one pair with different labels
 * are still the one job.
 *
 * Every boundary cleans through [clean]: whitespace
 * collapses to single spaces, control and bidi-
 * override characters drop (zero-width joiner /
 * non-joiner stay — Urdu and emoji need them), and
 * the result is capped at [MAX_CHARS] Unicode code
 * points, never splitting a surrogate pair. A blank
 * or control-only title is no label at all: the
 * card falls back to the URL instead of inventing
 * a name.
 */
object HeldJobLabel {

    /** Strict cap, in Unicode code points. */
    const val MAX_CHARS = 120

    /**
     * Longest encoded field [decodeField] accepts:
     * [MAX_CHARS] code points are at most 480 UTF-8
     * bytes, 640 Base64 characters. A longer field
     * is corrupt display metadata — the label drops,
     * the job itself is always kept.
     */
    const val MAX_ENCODED_CHARS = 640

    /** Clean known title, or null when none is known. */
    fun clean(raw: String?): String? {
        if (raw.isNullOrEmpty()) return null
        val out = StringBuilder()
        var codePoints = 0
        var pendingSpace = false
        var index = 0
        while (index < raw.length &&
            codePoints < MAX_CHARS
        ) {
            val cp = raw.codePointAt(index)
            index += Character.charCount(cp)
            when {
                Character.isWhitespace(cp) ||
                    Character.isSpaceChar(cp) ->
                    pendingSpace = out.isNotEmpty()
                isDropped(cp) -> Unit
                else -> {
                    if (pendingSpace &&
                        codePoints < MAX_CHARS
                    ) {
                        out.append(' ')
                        codePoints++
                        pendingSpace = false
                    }
                    if (codePoints >= MAX_CHARS) break
                    out.appendCodePoint(cp)
                    codePoints++
                }
            }
        }
        return out.toString().takeIf { it.isNotBlank() }
    }

    /**
     * Control / format characters that must never
     * ride a saved label: C0/C1 controls, bidi
     * embeddings, overrides and isolates, and the
     * directional marks. ZWJ (U+200D) and ZWNJ
     * (U+200C) are kept — removing them would
     * break Urdu words and joined emoji.
     */
    private fun isDropped(cp: Int): Boolean =
        cp < 0x20 || cp in 0x7F..0x9F ||
            cp == 0x200E || cp == 0x200F ||
            cp in 0x202A..0x202E ||
            cp in 0x2066..0x2069 ||
            cp == 0xFEFF

    /**
     * Card title: the known label, else the URL —
     * the pre-label card's truth, never a guessed
     * song name.
     */
    fun displayTitle(label: String?, url: String): String =
        clean(label) ?: url

    /**
     * Persisted field for one held/pending line:
     * URL-safe Base64 of the cleaned label's UTF-8,
     * so a title containing '|' or a newline round-
     * trips exactly in the one-job-per-line format.
     * Null when there is no known label — the job
     * then keeps its exact older line.
     */
    fun encodeField(label: String?): String? =
        clean(label)?.let {
            Base64.getUrlEncoder().withoutPadding()
                .encodeToString(it.toByteArray(Charsets.UTF_8))
        }

    /**
     * Label from a persisted field, or null when the
     * field is blank, oversized, not Base64, or not
     * valid UTF-8. Display metadata only: a bad
     * field loses the label, never the job.
     */
    fun decodeField(field: String): String? {
        if (field.isEmpty() ||
            field.length > MAX_ENCODED_CHARS
        ) {
            return null
        }
        val bytes = try {
            Base64.getUrlDecoder().decode(field)
        } catch (_: IllegalArgumentException) {
            return null
        }
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(
                    CodingErrorAction.REPORT,
                )
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: Exception) {
            return null
        }
        return clean(text)
    }
}
