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
    if (bytes < 1024) return "$bytes $b"
    val kb = bytes / 1024.0
    if (kb < 1024) {
        return "%.1f $kbUnit".format(java.util.Locale.US, kb)
    }
    val mb = kb / 1024.0
    if (mb < 1024) {
        return "%.1f $mbUnit".format(java.util.Locale.US, mb)
    }
    return "%.2f $gbUnit".format(java.util.Locale.US, mb / 1024.0)
}

private fun formatCompact(value: Double, suffix: String): String {
    if (value >= 100) return "${value.toInt()}$suffix"
    val oneDecimal = "%.1f".format(java.util.Locale.US, value)
    return if (oneDecimal.endsWith(".0")) "${value.toInt()}$suffix" else "$oneDecimal$suffix"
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
    if (urdu) {
        return when {
            v >= 10_000_000 ->
                formatCompact(v / 10_000_000.0, " کروڑ")
            v >= 100_000 ->
                formatCompact(v / 100_000.0, " لاکھ")
            v >= 1_000 ->
                formatCompact(v / 1_000.0, " ہزار")
            else -> "$v"
        }
    }
    return when {
        v >= 1_000_000 -> formatCompact(v / 1_000_000.0, "M")
        v >= 1_000 -> formatCompact(v / 1_000.0, "K")
        else -> "$v"
    }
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
