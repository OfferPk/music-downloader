package com.offerpk.musicdownloader.playback

import androidx.media3.common.PlaybackException
import com.offerpk.musicdownloader.LocalizedMessage
import com.offerpk.musicdownloader.R
import kotlin.math.abs

/** Which streamed (never downloaded) playback a recovery is for. */
enum class StreamKind { PREVIEW, PODCAST, RADIO }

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
                -> when (kind) {
                    StreamKind.PODCAST ->
                        R.string.err_stream_expired_podcast
                    StreamKind.RADIO -> R.string.err_radio_stopped
                    StreamKind.PREVIEW ->
                        R.string.err_stream_expired_preview
                }
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ->
                    if (kind == StreamKind.RADIO) {
                        R.string.err_radio_no_internet
                    } else {
                        R.string.err_no_internet_press_play
                    }
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
                    if (kind == StreamKind.RADIO) {
                        R.string.err_radio_timed_out
                    } else {
                        R.string.err_timed_out_press_play
                    }
                PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE ->
                    when (kind) {
                        StreamKind.PODCAST ->
                            R.string.err_stream_part_podcast
                        StreamKind.RADIO -> R.string.err_radio_stopped
                        StreamKind.PREVIEW ->
                            R.string.err_stream_part_preview
                    }
                else -> when (kind) {
                    StreamKind.PODCAST ->
                        R.string.err_stream_stopped_podcast
                    StreamKind.RADIO -> R.string.err_radio_stopped
                    StreamKind.PREVIEW ->
                        R.string.err_stream_stopped_preview
                }
            },
        )

    /** True when the network itself failed (down or timed out). */
    fun isNetworkError(errorCode: Int): Boolean = when (errorCode) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        -> true
        else -> false
    }

    /** True for a live-radio media id ("radio:<uuid>"). */
    fun isRadioMediaId(mediaId: String?): Boolean =
        mediaId != null && mediaId.startsWith(RADIO_PREFIX)

    /**
     * Live radio fell behind the live window (v3.78): the player
     * paused/buffered so long that the position it holds no
     * longer exists in the stream. The fix is a seek to the live
     * edge, never the library skip logic and never silence.
     * Bounded: at most one live-edge recovery per
     * [LIVE_EDGE_MIN_INTERVAL_MS], so a station whose window is
     * broken cannot spin a seek/prepare/error loop burning data;
     * a repeat inside the window stops paused with the plain
     * radio message instead. Only radio recovers this way — a
     * library song or podcast reporting the code is not a live
     * stream and keeps its existing handling.
     */
    fun shouldRecoverLiveEdge(
        errorCode: Int,
        mediaId: String?,
        nowMs: Long,
        lastRecoveryAtMs: Long,
    ): Boolean =
        errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW &&
            isRadioMediaId(mediaId) &&
            (lastRecoveryAtMs <= 0L ||
                nowMs - lastRecoveryAtMs >= LIVE_EDGE_MIN_INTERVAL_MS)

    /** Minimum gap between two live-edge recoveries. */
    const val LIVE_EDGE_MIN_INTERVAL_MS = 15_000L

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
    const val RADIO_PREFIX = "radio:"

    /** True for any streamed kind (preview/podcast/radio). */
    fun isAnyStreamMediaId(mediaId: String?): Boolean =
        isStreamMediaId(mediaId) || isRadioMediaId(mediaId)

    /**
     * Connectivity hold (v4.32, backoff v4.33): the
     * network itself dropped (2001 failed / 2002
     * timeout ONLY — dead-stream codes 2003/2004/2005
     * are never held, a new connection cannot revive a
     * dead station) while a stream was meant to be
     * playing. The old single 15s wait gambled on one
     * moment: a two-second blip still sat silent for
     * fifteen, and a twenty-second outage got exactly
     * one try at the wrong time. Now the SAME media
     * resumes on bounded backoff ticks
     * ([CONNECTIVITY_HOLD_TICKS_MS]: 2s/4s/8s/16s,
     * [CONNECTIVITY_HOLD_TOTAL_CAP_MS] in total), then
     * the plain error path takes over. Library songs
     * never hold: they have no network to wait for. A
     * paused stream never auto-plays from a hold, and
     * pause/track-change cancels the pending tick
     * (wired in the service).
     *
     * [attemptIndex] is how many hold ticks this
     * incident has already spent (0 = first error).
     */
    fun shouldHoldForConnectivity(
        errorCode: Int,
        mediaId: String?,
        playWhenReady: Boolean,
        attemptIndex: Int,
    ): Boolean =
        isNetworkError(errorCode) &&
            isAnyStreamMediaId(mediaId) &&
            playWhenReady &&
            connectivityHoldDelayMs(attemptIndex) != null

    /**
     * Wait before resume try number [attemptIndex]
     * (0-based), or null when the bounded budget is
     * spent and the incident must surface as an error.
     */
    fun connectivityHoldDelayMs(attemptIndex: Int): Long? =
        CONNECTIVITY_HOLD_TICKS_MS.getOrNull(attemptIndex)

    /** Bounded backoff ticks between resume tries. */
    val CONNECTIVITY_HOLD_TICKS_MS: List<Long> =
        listOf(2_000L, 4_000L, 8_000L, 16_000L)

    /** Total hold budget across every tick. */
    const val CONNECTIVITY_HOLD_TOTAL_CAP_MS = 30_000L
}

/**
 * Hold budget per incident (v4.32, ticks v4.33): each
 * tick is spent when its wait starts, and only a
 * genuinely READY stream (or a pause / track change,
 * which the service reports through [reset]) arms a
 * fresh budget, so a dead network can never spin
 * hold/resume loops past the bounded ticks. A tick
 * for a different media starts that media's budget
 * from zero — the service cancels on track change,
 * so this only matters if a transition slips past.
 */
class StreamConnectivityHoldTracker {
    private var attemptedMediaId: String? = null
    private var attempts = 0

    /** True while a hold incident is open for [mediaId]. */
    fun alreadyAttempted(mediaId: String?): Boolean =
        mediaId != null && attemptedMediaId == mediaId &&
            attempts > 0

    /** Ticks already spent on [mediaId]'s incident. */
    fun attemptCount(mediaId: String?): Int =
        if (mediaId != null && attemptedMediaId == mediaId) {
            attempts
        } else {
            0
        }

    /** Spend one tick of [mediaId]'s budget. */
    fun markAttempted(mediaId: String?) {
        if (attemptedMediaId != mediaId) {
            attemptedMediaId = mediaId
            attempts = 0
        }
        attempts++
    }

    fun reset() {
        attemptedMediaId = null
        attempts = 0
    }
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
