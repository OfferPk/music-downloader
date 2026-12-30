package com.offerpk.musicdownloader.ui

import com.offerpk.musicdownloader.data.EffectiveAppLanguage

/** "3:45" for a song length in seconds (or milliseconds when [millis] is true). */
fun formatDuration(totalSeconds: Long): String {
    val seconds = totalSeconds.coerceAtLeast(0L)
    if (seconds >= 3600) {
        return "%d:%02d:%02d".format(
            seconds / 3600, (seconds % 3600) / 60, seconds % 60,
        )
    }
    val minutes = seconds / 60
    val remaining = seconds % 60
    return "%d:%02d".format(minutes, remaining)
}

fun formatDurationMillis(millis: Long): String = formatDuration(millis / 1000)

/**
 * v4.22: spoken form for TalkBack state — "1 minute
 * 23 seconds" / "1 منٹ 23 سیکنڈ", never colon time
 * read as two bare numbers.
 */
fun formatSpokenDurationMillis(
    millis: Long,
    urdu: Boolean = EffectiveAppLanguage.isUrdu(),
): String {
    val seconds = (millis / 1000).coerceAtLeast(0L)
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    val s = seconds % 60
    val parts = mutableListOf<String>()
    if (urdu) {
        if (h > 0) parts += if (h == 1L) "1 گھنٹہ" else "$h گھنٹے"
        if (m > 0) parts += "$m منٹ"
        if (s > 0 || parts.isEmpty()) parts += "$s سیکنڈ"
    } else {
        if (h > 0) parts += if (h == 1L) "1 hour" else "$h hours"
        if (m > 0) parts += if (m == 1L) "1 minute" else "$m minutes"
        if (s > 0 || parts.isEmpty()) {
            parts += if (s == 1L) "1 second" else "$s seconds"
        }
    }
    return parts.joinToString(" ")
}

/**
 * "2h 5m" / "45m" / "30s" for a collection or library total, where
 * "125:30" would be hard to read. Language-neutral units, like the
 * file-size format below.
 */
fun formatTotalDuration(
    totalSeconds: Long,
    urdu: Boolean = EffectiveAppLanguage.isUrdu(),
): String {
    val seconds = totalSeconds.coerceAtLeast(0L)
    val hours = seconds / 3600
    val minutes = (seconds % 3600) / 60
    // v4.20: Urdu units inside Urdu sentences, so
    // TalkBack does not read Latin h/m/s letters.
    return when {
        // v4.21 singular grammar + no useless zero minutes.
        hours > 0 && urdu -> buildString {
            append(if (hours == 1L) "1 گھنٹہ" else "$hours گھنٹے")
            if (minutes > 0) append(" $minutes منٹ")
        }
        minutes > 0 && urdu -> "$minutes منٹ"
        urdu -> "$seconds سیکنڈ"
        hours > 0 && minutes == 0L -> "${hours}h"
        hours > 0 -> "${hours}h ${minutes}m"
        minutes > 0 -> "${minutes}m"
        else -> "${seconds}s"
    }
}

/**
 * "12.4 MB" / "856 KB" for a file size in bytes. v4.21:
 * Urdu mode keeps Latin digits (clearest for Chief) with
 * Urdu units for TalkBack; digits never mix locales.
 */
fun formatFileSize(
    bytes: Long,
    urdu: Boolean = EffectiveAppLanguage.isUrdu(),
): String {
    val b = if (urdu) "بائٹ" else "B"
    val kbUnit = if (urdu) "کے بی" else "KB"
    val mbUnit = if (urdu) "ایم بی" else "MB"
    val gbUnit = if (urdu) "جی بی" else "GB"
    // Negative sizes are unknown, never "-5 B"
    // (v4.53 Enh5), exactly as views clamp.
    val size = bytes.coerceAtLeast(0L)
    if (size < 1024) return "$size $b"
    // Promotion at the rounding boundary (v4.53
    // Enh5): 1,048,575 bytes is 1023.999… KB,
    // which "%.1f" prints as the impossible
    // "1024.0 KB" — that is 1.0 MB. A value that
    // rounds up to 1024.0 of its unit is shown
    // in the next unit instead; GB is the top
    // unit and keeps its two decimals.
    val kb = size / 1024.0
    if (kb < 1023.95) {
        return "%.1f $kbUnit".format(java.util.Locale.US, kb)
    }
    val mb = kb / 1024.0
    if (mb < 1023.95) {
        return "%.1f $mbUnit".format(java.util.Locale.US, mb)
    }
    return "%.2f $gbUnit".format(java.util.Locale.US, mb / 1024.0)
}

/**
 * One scaled view count (v4.53 Enh5): one decimal
 * under 100 (trimmed when whole), whole numbers
 * at 100 and over. Returns the shown number so
 * the caller can promote to the next unit when
 * rounding reaches it — 999.999K rounds to
 * 1000K, which is 1M, and 99.999 ہزار rounds to
 * 100 ہزار, which is 1 لاکھ. The old form printed
 * the truncated integer after a ".0" rounding
 * (9.999 لاکھ became "9 لاکھ", 999999 views
 * "999K"); the rounded number is the truth.
 */
private fun formatCompact(
    value: Double,
    suffix: String,
): Pair<Double, String> {
    if (value >= 100) {
        val rounded = kotlin.math.round(value)
        // Whole-number display truncates as before
        // (350.9M is 350M), except at the promotion
        // boundary where rounding reaches the
        // next unit (999.5K and over is 1M).
        val shown = if (rounded >= 1000) {
            rounded
        } else {
            value.toInt().toDouble()
        }
        return shown to "${shown.toInt()}$suffix"
    }
    val oneDecimal = "%.1f".format(java.util.Locale.US, value)
    val shown = oneDecimal.toDouble()
    val text = if (oneDecimal.endsWith(".0")) {
        "${shown.toInt()}$suffix"
    } else {
        "$oneDecimal$suffix"
    }
    return shown to text
}

/**
 * "350M" / "1.4M" / "850K" / "999" for a view count.
 * Urdu (v4.32) uses ہزار / لاکھ / کروڑ with Latin
 * digits, like the file-size formatter.
 */
fun formatViews(
    views: Long,
    urdu: Boolean = EffectiveAppLanguage.isUrdu(),
): String {
    val v = views.coerceAtLeast(0L)
    // Unit ladder with its promotion ratio (v4.53
    // Enh5): English steps by 1000 (999999 views
    // is 1M, never 999K or 1000K), Urdu by 100
    // (99999 is 1 لاکھ, 999999 is 10 لاکھ, 9999999
    // is 1 کروڑ). The top unit never promotes.
    val ladder: List<Pair<Long, String>> = if (urdu) {
        listOf(
            10_000_000L to " کروڑ",
            100_000L to " لاکھ",
            1_000L to " ہزار",
        )
    } else {
        listOf(
            1_000_000_000L to "B",
            1_000_000L to "M",
            1_000L to "K",
        )
    }
    val ratio = if (urdu) 100.0 else 1000.0
    for ((index, unit) in ladder.withIndex()) {
        val (divisor, suffix) = unit
        if (v < divisor) continue
        val (shown, text) =
            formatCompact(v / divisor.toDouble(), suffix)
        if (shown >= ratio && index > 0) {
            val (nextDivisor, nextSuffix) = ladder[index - 1]
            return formatCompact(
                v / nextDivisor.toDouble(), nextSuffix,
            ).second
        }
        return text
    }
    return "$v"
}

/**
 * Stored artist for display (v4.39): a blank or stored
 * "Unknown artist" shows the localized unknown-artist
 * label; a real name shows exactly as stored. Display
 * only — the stored value is never rewritten, so
 * search, grouping and backup keep the original.
 */
fun displayArtist(stored: String, unknownLabel: String): String {
    val clean = stored.trim()
    return if (
        clean.isEmpty() ||
        clean.equals("Unknown artist", ignoreCase = true)
    ) {
        unknownLabel
    } else {
        stored
    }
}
