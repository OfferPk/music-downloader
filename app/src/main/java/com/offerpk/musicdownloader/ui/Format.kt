package com.offerpk.musicdownloader.ui

/** "3:45" for a song length in seconds (or milliseconds when [millis] is true). */
fun formatDuration(totalSeconds: Long): String {
    val seconds = totalSeconds.coerceAtLeast(0L)
    val minutes = seconds / 60
    val remaining = seconds % 60
    return "%d:%02d".format(minutes, remaining)
}

fun formatDurationMillis(millis: Long): String = formatDuration(millis / 1000)
