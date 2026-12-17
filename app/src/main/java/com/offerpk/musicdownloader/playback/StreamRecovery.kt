package com.offerpk.musicdownloader.playback

import androidx.media3.common.PlaybackException
import com.offerpk.musicdownloader.LocalizedMessage
import com.offerpk.musicdownloader.R
import kotlin.math.abs

/** Which streamed (never downloaded) playback a recovery is for. */
enum class StreamKind { PREVIEW, PODCAST }

/**
 * Shared robustness rules for streamed playback — previews and
 * podcasts. A stream is not a library song: it has no file, no
 * category, no queue and no counted repeat, and its URL expires.
 * Everything here is pure logic so it is unit-testable without a
 * player; the ViewModels/controllers only wire it up.
 */
object StreamRecoveryPolicy {

    /**
     * Errors a fresh stream URL can plausibly fix: the signed URL
     * expired or was rejected (403/410 surface as BAD_HTTP_STATUS,
     * occasionally FILE_NOT_FOUND), or the read position fell
     * outside what the (stale) stream allows. Network-down, timeout,
     * decoder and permission errors are NOT retried by re-resolving:
     * a new URL cannot fix them, and retrying would only delay the
     * plain error the user needs.
     */
    fun isRecoverable(errorCode: Int): Boolean = when (errorCode) {
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
        PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
        -> true
        else -> false
    }

    /**
     * Plain words for a stream failure — never a raw player/yt-dlp
     * log — as a string resource the ViewModel resolves in the
     * phone language (EN/UR), naming the podcast/preview.
     */
    fun errorMessage(errorCode: Int, kind: StreamKind): LocalizedMessage =
        LocalizedMessage(
            when (errorCode) {
                PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
                PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
                -> if (kind == StreamKind.PODCAST) {
                    R.string.err_stream_expired_podcast
                } else {
                    R.string.err_stream_expired_preview
                }
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ->
                    R.string.err_no_internet_press_play
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
                    R.string.err_timed_out_press_play
                PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE ->
                    if (kind == StreamKind.PODCAST) {
                        R.string.err_stream_part_podcast
                    } else {
                        R.string.err_stream_part_preview
                    }
                else -> if (kind == StreamKind.PODCAST) {
                    R.string.err_stream_stopped_podcast
                } else {
                    R.string.err_stream_stopped_preview
                }
            },
        )

    /**
     * Clamp a seek/resume target into the stream. A negative or
     * past-the-end target (a stale saved point, a slider dragged to
     * the very end, a duration that shrank on re-resolve) must never
     * reach the player as-is. Unknown duration (<= 0) only floors
     * at zero.
     */
    fun clampSeek(positionMs: Long, durationMs: Long): Long {
        val floored = positionMs.coerceAtLeast(0L)
        return if (durationMs > 0) floored.coerceAtMost(durationMs) else floored
    }

    /**
     * A saved speed, made safe: NaN/infinite/non-positive becomes
     * 1x, anything else snaps to the nearest offered speed so a
     * corrupt or hand-edited preference can never leave the player
     * at a speed no chip shows as selected.
     */
    fun sanitizeSpeed(speed: Float, allowed: List<Float>): Float {
        if (allowed.isEmpty() || speed.isNaN() || speed.isInfinite() ||
            speed <= 0f
        ) {
            return 1f
        }
        return allowed.minByOrNull { abs(it - speed) } ?: 1f
    }

    /**
     * True for preview/podcast media ids. Such items must never be
     * treated as library songs (no queue, category, history or
     * counted repeat) — every guard that checks "is this a song?"
     * can share this one test.
     */
    fun isStreamMediaId(mediaId: String?): Boolean =
        mediaId != null &&
            (mediaId.startsWith(PREVIEW_PREFIX) ||
                mediaId.startsWith(PODCAST_PREFIX))

    const val PREVIEW_PREFIX = "preview:"
    const val PODCAST_PREFIX = "podcast:"
}

/**
 * Decides whether an expired stream may be re-resolved again.
 *
 * The old rule was "once per stream, ever": a three-hour podcast
 * whose URL expired twice (hours apart, exactly what time-limited
 * URLs do) died on the second expiry with no recovery. The rule
 * now is "once per incident": a new recovery is allowed when
 * playback has genuinely moved on since the last one — at least
 * [MIN_PROGRESS_MS] further into the stream, or [MIN_INTERVAL_MS]
 * later — while an immediate re-failure at the same spot is not
 * retried, so a dead video can never spin a resolve loop.
 */
class StreamRecoveryTracker(
    private val minProgressMs: Long = MIN_PROGRESS_MS,
    private val minIntervalMs: Long = MIN_INTERVAL_MS,
) {
    private var lastAttemptPositionMs: Long? = null
    private var lastAttemptAtMs: Long = 0L

    /** A brand-new stream (new link / new preview): forget incidents. */
    fun reset() {
        lastAttemptPositionMs = null
        lastAttemptAtMs = 0L
    }

    /**
     * True (and records the attempt) when re-resolving is allowed
     * for [errorCode] at [positionMs]. Non-recoverable errors are
     * never recorded, so they cannot block a later real expiry.
     */
    fun shouldRetry(errorCode: Int, positionMs: Long, nowMs: Long): Boolean {
        if (!StreamRecoveryPolicy.isRecoverable(errorCode)) return false
        val position = positionMs.coerceAtLeast(0L)
        val lastPosition = lastAttemptPositionMs
        val allowed = lastPosition == null ||
            position - lastPosition >= minProgressMs ||
            nowMs - lastAttemptAtMs >= minIntervalMs
        if (allowed) {
            lastAttemptPositionMs = position
            lastAttemptAtMs = nowMs
        }
        return allowed
    }

    companion object {
        /** Playback must advance this far past the last recovery. */
        const val MIN_PROGRESS_MS = 60_000L

        /** …or this much wall time must pass (seek-back + expiry). */
        const val MIN_INTERVAL_MS = 10 * 60_000L
    }
}
