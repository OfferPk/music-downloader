package com.offerpk.musicdownloader.playback

import kotlin.math.roundToLong

/**
 * AI play outcome truth (v3.71 Truth, Boundary & Flow).
 *
 * How a track instance ended decides its hisaab:
 *  - an internal advance — crossfade hand-over, outro-skip
 *    advance, natural end, repeat wrap, queue end — is a
 *    FULL play, never a skip (the crossfade/outro seek used
 *    to look like a manual Next and punished the song);
 *  - a playback error is NEUTRAL: a corrupt/unreadable file
 *    says nothing about taste, so no full, no skip, no
 *    percent is recorded for it;
 *  - a manual move away (Next/Previous, queue jump, starting
 *    another queue/preview/podcast) is a SKIP — but only
 *    when the track actually sounded; abandoning a paused,
 *    never-played restored track is neutral;
 *  - rebuilding the same track in place (queue-edit exit
 *    from Auto-DJ/Arc, shuffle rebuild, Stop Auto-DJ) is
 *    NEUTRAL and its played segments carry over.
 *
 * The play percent comes from played *media segments* — the
 * union of the parts of the track that really sounded —
 * never from wall clock: pausing for an hour, buffering, or
 * seeking around cannot inflate or deflate it, and hearing
 * the same part twice counts it once.
 */
enum class AiOutcomeKind {
    /** Reached its (effective) end: full play. */
    FULL,

    /** The user moved away after it sounded: skip. */
    SKIP,

    /** Error, never sounded, or same-track rebuild: nothing. */
    NEUTRAL,
}

/** Why the previous track instance ended (service-mapped). */
enum class AiTransitionKind {
    /** Natural advance to the next item. */
    AUTO,

    /** The same track wrapped (repeat-one / repeat-all). */
    REPEAT,

    /** Seek to another item (Next/Previous/jump/internal). */
    SEEK,

    /** A new queue/stream replaced the previous one. */
    PLAYLIST_CHANGED,

    /** The queue ended on this track. */
    ENDED,
}

data class AiOutcome(
    val songId: Long,
    val kind: AiOutcomeKind,
    /**
     * Play percent to record, or -1 for none. A full play
     * records 100 (it reached its effective end; a resumed
     * tail must not read as an early skip). A skip records
     * the played-segment percent of the effective range.
     */
    val percent: Int,
    /** Unique media milliseconds that really sounded. */
    val playedMs: Long,
)

object AiOutcomePolicy {

    /**
     * Classify the end of [previousSongId]'s instance.
     * [internalAdvance] is the service's own crossfade/outro
     * hand-over; [errorAdvance] is its error skip. Both are
     * matched to the exact from/to pair by the service, so a
     * stale flag can never reclassify a later manual Next.
     */
    fun classify(
        kind: AiTransitionKind,
        previousSongId: Long?,
        newSongId: Long?,
        internalAdvance: Boolean = false,
        errorAdvance: Boolean = false,
        playedMs: Long = 0L,
    ): AiOutcomeKind {
        if (previousSongId == null) return AiOutcomeKind.NEUTRAL
        if (errorAdvance) return AiOutcomeKind.NEUTRAL
        if (internalAdvance) return AiOutcomeKind.FULL
        return when (kind) {
            AiTransitionKind.AUTO,
            AiTransitionKind.REPEAT,
            AiTransitionKind.ENDED,
            -> AiOutcomeKind.FULL
            AiTransitionKind.SEEK ->
                if (newSongId == previousSongId) {
                    // Seek-restart / jump to another copy of
                    // the same song: a replay, not a dislike.
                    AiOutcomeKind.NEUTRAL
                } else if (playedMs > 0L) {
                    AiOutcomeKind.SKIP
                } else {
                    AiOutcomeKind.NEUTRAL
                }
            AiTransitionKind.PLAYLIST_CHANGED ->
                if (newSongId == previousSongId) {
                    // Same track rebuilt in place (queue-edit
                    // exit, shuffle, Stop Auto-DJ) or restarted
                    // by hand: never a skip.
                    AiOutcomeKind.NEUTRAL
                } else if (playedMs > 0L) {
                    AiOutcomeKind.SKIP
                } else {
                    AiOutcomeKind.NEUTRAL
                }
        }
    }

    /**
     * Whether played segments carry into the new instance:
     * only a same-track playlist rebuild that lands where the
     * old instance left off (queue-edit exit / shuffle /
     * Stop Auto-DJ preserve position). A restart from the
     * beginning is a fresh instance with fresh segments, so
     * an earlier hearing cannot inflate its percent.
     */
    fun carrySegments(
        kind: AiTransitionKind,
        previousSongId: Long?,
        newSongId: Long?,
        previousPositionMs: Long,
        newPositionMs: Long,
    ): Boolean =
        kind == AiTransitionKind.PLAYLIST_CHANGED &&
            previousSongId != null &&
            previousSongId == newSongId &&
            kotlin.math.abs(newPositionMs - previousPositionMs) <=
            CARRY_POSITION_TOLERANCE_MS

    /** Rebuilds land within a breath of the old position. */
    const val CARRY_POSITION_TOLERANCE_MS = 2_000L

    /** Full-play weight only on a real full listen. */
    fun fullPlayCounts(percent: Int): Boolean =
        percent < 0 || percent >= 80

    /** Outcome with its percent, ready for the AI record. */
    fun outcome(
        kind: AiTransitionKind,
        previousSongId: Long?,
        newSongId: Long?,
        internalAdvance: Boolean = false,
        errorAdvance: Boolean = false,
        playedMs: Long = 0L,
        segmentPercent: Int = -1,
    ): AiOutcome? {
        val songId = previousSongId ?: return null
        val verdict = classify(
            kind, previousSongId, newSongId,
            internalAdvance, errorAdvance, playedMs,
        )
        return AiOutcome(
            songId = songId,
            kind = verdict,
            percent = when (verdict) {
                // v4.17: seek-to-end is not a full listen.
                AiOutcomeKind.FULL ->
                    if (segmentPercent >= 0) segmentPercent
                    else 100
                AiOutcomeKind.SKIP -> segmentPercent
                AiOutcomeKind.NEUTRAL -> -1
            },
            playedMs = playedMs,
        )
    }
}

/**
 * Played media segments of one track instance. The service
 * samples the player (position, playing, speed) a few times
 * a second and reports seeks; this tracker unions the media
 * ranges that really sounded, clipped to the effective
 * range (intro/outro skip bounds), so:
 *  - paused / buffering wall-clock time adds nothing;
 *  - a seek closes the segment where it left and opens a
 *    new one where it landed — jumped-over media is not
 *    "played", and re-hearing a part counts once;
 *  - playback speed changes media advance, not the maths:
 *    segments are media coordinates.
 *
 * Pure and clock-injected ([nowMs] is a monotonic sample
 * stamp used only to tell a real advance from a jump).
 */
class PlayedSegmentTracker {

    var songId: Long? = null
        private set

    private var durationMs: Long = 0L
    private var rangeStartMs: Long = 0L
    private var rangeEndMs: Long = 0L

    /** Closed [start, end) media segments, unclipped. */
    private val segments = mutableListOf<Pair<Long, Long>>()

    /** Start of the sounding segment, or null when paused. */
    private var openStartMs: Long? = null

    /** Last sampled media position of this instance. */
    var lastPositionMs: Long = 0L
        private set

    private var lastSampleAtMs: Long = 0L
    private var hasSample: Boolean = false

    /**
     * Begin a fresh instance of [songId]. [heardFromMs] seeds
     * media already heard before this instance became current
     * (the crossfade overlap: the incoming track sounded from
     * its start while the main player still showed the
     * outgoing one), so its percent is not understated.
     */
    fun start(
        songId: Long?,
        durationMs: Long,
        rangeStartMs: Long = 0L,
        rangeEndMs: Long = 0L,
        positionMs: Long = 0L,
        isPlaying: Boolean = false,
        nowMs: Long = 0L,
        heardFromMs: Long? = null,
    ) {
        this.songId = songId
        segments.clear()
        openStartMs = null
        hasSample = false
        setRange(durationMs, rangeStartMs, rangeEndMs)
        lastPositionMs = positionMs.coerceAtLeast(0L)
        if (songId != null && heardFromMs != null) {
            addSegment(
                heardFromMs.coerceAtLeast(0L), lastPositionMs,
            )
        }
        lastSampleAtMs = nowMs
        if (songId != null && isPlaying) {
            openStartMs = lastPositionMs
            hasSample = true
        }
    }

    /**
     * Same-track rebuild: keep the segments, adopt the new
     * duration/range/position and continue sounding from
     * there when playing.
     */
    fun carryOver(
        durationMs: Long,
        rangeStartMs: Long = 0L,
        rangeEndMs: Long = 0L,
        positionMs: Long = 0L,
        isPlaying: Boolean = false,
        nowMs: Long = 0L,
    ) {
        closeOpenSegment()
        setRange(durationMs, rangeStartMs, rangeEndMs)
        lastPositionMs = positionMs.coerceAtLeast(0L)
        lastSampleAtMs = nowMs
        hasSample = isPlaying
        openStartMs = if (isPlaying && songId != null) {
            lastPositionMs
        } else {
            null
        }
    }

    /** Forget the instance (error-neutral, queue end, stop). */
    fun clear() {
        songId = null
        segments.clear()
        openStartMs = null
        hasSample = false
        lastPositionMs = 0L
    }

    private fun setRange(
        durationMs: Long,
        rangeStartMs: Long,
        rangeEndMs: Long,
    ) {
        this.durationMs = durationMs.coerceAtLeast(0L)
        val end = when {
            rangeEndMs > 0L && this.durationMs > 0L ->
                minOf(rangeEndMs, this.durationMs)
            rangeEndMs > 0L -> rangeEndMs
            else -> this.durationMs
        }
        this.rangeEndMs = end.coerceAtLeast(0L)
        this.rangeStartMs = rangeStartMs.coerceIn(
            0L, maxOf(0L, this.rangeEndMs),
        )
    }

    /** Effective (skip-range) length, 0 when unknown. */
    fun effectiveDurationMs(): Long =
        (rangeEndMs - rangeStartMs).coerceAtLeast(0L)

    /**
     * One player sample for the current instance. A sample
     * for another song is ignored (the transition handler
     * owns instance switches); a sample with no instance
     * starts one, so a track that begins sounding after an
     * error-clear or a seek back from the outro is tracked
     * from where it really sounds.
     */
    fun sample(
        songId: Long?,
        durationMs: Long,
        rangeStartMs: Long = 0L,
        rangeEndMs: Long = 0L,
        positionMs: Long,
        isPlaying: Boolean,
        speed: Float = 1f,
        nowMs: Long,
    ) {
        if (songId == null) return
        if (this.songId == null) {
            if (!isPlaying) return
            start(
                songId, durationMs, rangeStartMs, rangeEndMs,
                positionMs, isPlaying = true, nowMs = nowMs,
            )
            return
        }
        if (songId != this.songId) return
        if (durationMs > 0L) {
            setRange(durationMs, rangeStartMs, rangeEndMs)
        }
        val position = positionMs.coerceAtLeast(0L)
        val open = openStartMs
        if (!isPlaying) {
            // Pause/buffer/stop: close where it stopped. A
            // position jump while paused is a seek, not
            // played media.
            if (open != null) {
                val closeAt = if (
                    kotlin.math.abs(position - lastPositionMs) <=
                    JUMP_TOLERANCE_MS
                ) {
                    position
                } else {
                    lastPositionMs
                }
                addSegment(open, closeAt)
                openStartMs = null
            }
            lastPositionMs = position
            lastSampleAtMs = nowMs
            hasSample = true
            return
        }
        if (open == null || !hasSample) {
            openStartMs = position
            lastPositionMs = position
            lastSampleAtMs = nowMs
            hasSample = true
            return
        }
        val elapsedMs = (nowMs - lastSampleAtMs).coerceAtLeast(0L)
        val expectedAdvance =
            (elapsedMs * sanitizeSpeed(speed)).roundToLong()
        val advance = position - lastPositionMs
        if (advance < -JUMP_TOLERANCE_MS ||
            advance > expectedAdvance + JUMP_TOLERANCE_MS
        ) {
            // A jump (seek, repeat wrap, intro/outro entry):
            // the media between was not heard.
            addSegment(open, lastPositionMs)
            openStartMs = position
        }
        lastPositionMs = position
        lastSampleAtMs = nowMs
        hasSample = true
    }

    /**
     * A deliberate in-track seek: close the sounding segment
     * exactly where it left, open where it landed (when
     * playing). More exact than waiting for the next sample.
     */
    fun onSeek(
        oldPositionMs: Long,
        newPositionMs: Long,
        isPlaying: Boolean,
        nowMs: Long,
    ) {
        if (songId == null) return
        val open = openStartMs
        if (open != null) {
            addSegment(open, oldPositionMs.coerceAtLeast(0L))
        }
        lastPositionMs = newPositionMs.coerceAtLeast(0L)
        lastSampleAtMs = nowMs
        hasSample = true
        openStartMs = if (isPlaying) lastPositionMs else null
    }

    /**
     * Close the sounding segment exactly at [positionMs]
     * (a seek away to another item): the transition that
     * follows then classifies with the exact played total,
     * not the last 200 ms sample.
     */
    fun closeAt(positionMs: Long, nowMs: Long) {
        if (songId == null) return
        val open = openStartMs
        if (open != null) {
            addSegment(open, positionMs.coerceAtLeast(0L))
            openStartMs = null
        }
        lastPositionMs = positionMs.coerceAtLeast(0L)
        lastSampleAtMs = nowMs
        hasSample = true
    }

    private fun closeOpenSegment() {
        val open = openStartMs ?: return
        addSegment(open, lastPositionMs)
        openStartMs = null
    }

    private fun addSegment(startMs: Long, endMs: Long) {
        if (endMs > startMs) segments += startMs to endMs
    }

    /** Unique sounded media ms inside the effective range. */
    fun playedMs(): Long {
        val all = segments.toMutableList()
        openStartMs?.let { open ->
            if (lastPositionMs > open) {
                all += open to lastPositionMs
            }
        }
        val clipped = all.mapNotNull { (start, end) ->
            val s = maxOf(start, rangeStartMs)
            val e = if (rangeEndMs > 0L) {
                minOf(end, rangeEndMs)
            } else {
                end
            }
            if (e > s) s to e else null
        }.sortedBy { it.first }
        var total = 0L
        var mergedStart = -1L
        var mergedEnd = -1L
        for ((start, end) in clipped) {
            when {
                mergedStart < 0L -> {
                    mergedStart = start
                    mergedEnd = end
                }
                start <= mergedEnd ->
                    mergedEnd = maxOf(mergedEnd, end)
                else -> {
                    total += mergedEnd - mergedStart
                    mergedStart = start
                    mergedEnd = end
                }
            }
        }
        if (mergedStart >= 0L) total += mergedEnd - mergedStart
        return total
    }

    /**
     * Played-segment percent of the effective range (floor),
     * or -1 when the duration is unknown — no invented
     * percent ever reaches the AI record.
     */
    fun percent(): Int {
        val effective = effectiveDurationMs()
        if (effective <= 0L) return -1
        return (playedMs() * 100L / effective)
            .toInt().coerceIn(0, 100)
    }

    private fun sanitizeSpeed(speed: Float): Float =
        if (speed.isNaN() || speed <= 0f) {
            1f
        } else {
            speed.coerceIn(0.25f, 4f)
        }

    companion object {
        /**
         * Sample jitter allowance: positions are reported a
         * little late/early, but a real seek jumps far more.
         */
        const val JUMP_TOLERANCE_MS = 1_000L
    }
}
