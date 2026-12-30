package com.offerpk.musicdownloader.ui

/**
 * Pure seek-bar maths for Now Playing (v3.51).
 *
 * Chief's screenshot: at 0:10 the slider thumb sat at the very
 * end of the track. Cause: while the player has not reported a
 * duration yet (durationMs == 0) the old range was 0..1 and the
 * position value coerced into it became 1 — the end. An unknown
 * duration must show the thumb at the start, never the end.
 *
 * No Compose/Android types here so every rule is unit-tested.
 * Layout only: seeking itself still goes through the player.
 */
object SeekBarPolicy {

    /** Slider range end; 1f placeholder only when unknown. */
    fun rangeEnd(durationMs: Long): Float =
        if (durationMs > 0L) durationMs.toFloat() else 1f

    /**
     * Thumb value: the drag position while dragging, else the
     * playback position — always clamped inside the track, and
     * pinned to the start while the duration is unknown.
     */
    fun thumbValue(
        dragPositionMs: Float?,
        positionMs: Long,
        durationMs: Long,
    ): Float {
        if (durationMs <= 0L) return 0f
        val raw = dragPositionMs ?: positionMs.toFloat()
        return raw.coerceIn(0f, durationMs.toFloat())
    }

    /** Seek is only offered once a real duration is known. */
    fun seekEnabled(durationMs: Long): Boolean = durationMs > 0L

    /**
     * Remaining time for the right-hand label ("-2:34"), or null
     * while the duration is unknown so the label can show the
     * plain duration instead of a made-up number.
     */
    fun remainingMs(positionMs: Long, durationMs: Long): Long? {
        if (durationMs <= 0L) return null
        return (durationMs - positionMs.coerceAtLeast(0L))
            .coerceAtLeast(0L)
    }

    /** Right-hand label while the length is unknown. */
    const val UNKNOWN_DURATION_LABEL = "--:--"

    /**
     * Right-hand time label (v4.52 Enh5): the
     * remaining time ("-2:34") once the duration
     * is known, "--:--" while it is not — never a
     * made-up "0:00" that reads as a real length.
     * Shared by Now Playing and the Car card.
     */
    fun endTimeLabel(
        positionMs: Long,
        durationMs: Long,
        format: (Long) -> String,
    ): String = remainingMs(positionMs, durationMs)
        ?.let { "-" + format(it) }
        ?: UNKNOWN_DURATION_LABEL

    /** Drag target clamped to the track, for the drag label. */
    fun dragTargetMs(dragPositionMs: Float, durationMs: Long): Long {
        if (durationMs <= 0L) return 0L
        return dragPositionMs.toLong().coerceIn(0L, durationMs)
    }

    /**
     * v4.28: TalkBack setProgress quantised to a 10s
     * step from the current position, so the default
     * accessibility jump is never a huge slice.
     */
    fun accessibilityTargetMs(
        requestedMs: Float,
        positionMs: Long,
        durationMs: Long,
        stepMs: Long = 10_000L,
    ): Long {
        if (durationMs <= 0L) return 0L
        val wanted = requestedMs.toLong()
            .coerceIn(0L, durationMs)
        val delta = wanted - positionMs
        val stepped = when {
            delta > 0L -> positionMs + stepMs
            delta < 0L -> positionMs - stepMs
            else -> positionMs
        }
        // Near the ends, honour the exact request.
        return if (wanted == 0L || wanted == durationMs) {
            wanted
        } else {
            stepped.coerceIn(0L, durationMs)
        }
    }
}
