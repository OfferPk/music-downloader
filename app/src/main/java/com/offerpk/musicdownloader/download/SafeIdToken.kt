package com.offerpk.musicdownloader.download

/**
 * Remote extractor ids are server-controlled (generic web /
 * podcast feeds). They must never become a path: only
 * [A-Za-z0-9_-] survives, everything else becomes '_', and
 * the token is length-capped (v4.07 path-traversal guard).
 * Ordinary YouTube-style ids pass through byte-identical.
 */
object SafeIdToken {
    const val MAX_LEN = 80
    fun of(raw: String): String {
        val cleaned = raw.map { c ->
            if (c.isLetterOrDigit() && c.code < 128 || c == '_' || c == '-') c else '_'
        }.joinToString("").take(MAX_LEN).trim('_', '-')
        return cleaned.ifBlank { "item" }
    }
}
