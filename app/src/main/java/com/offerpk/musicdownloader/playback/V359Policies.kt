package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.data.ContentCategory
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.tanh

/** Per-song intro/outro range. Null means that side is untouched. */
data class SkipRange(val startMs: Long? = null, val endMs: Long? = null) {
    val isSet: Boolean get() = startMs != null || endMs != null
}

object SkipRangePolicy {
    const val MIN_PLAY_MS = 1_000L

    fun sanitize(startMs: Long?, endMs: Long?, durationMs: Long): SkipRange {
        val duration = durationMs.coerceAtLeast(0L)
        var start = startMs?.coerceIn(0L, duration)
        var end = endMs?.takeIf { it > 0L }?.coerceIn(0L, duration)
        if (duration > 0L && start != null && start >= duration) start = null
        if (end != null && end <= MIN_PLAY_MS) end = null
        if (start != null && end != null && end - start < MIN_PLAY_MS) {
            // Keep the user's start; an end too close to it would make
            // the track unplayable, so that side is ignored.
            end = null
        }
        if (start == 0L) start = null
        if (duration > 0L && end == duration) end = null
        return SkipRange(start, end)
    }

    fun entryPosition(range: SkipRange, requestedMs: Long, durationMs: Long): Long {
        val clean = sanitize(range.startMs, range.endMs, durationMs)
        val start = clean.startMs ?: 0L
        // A deliberate seek/resume inside the song wins; only an entry
        // at/before the intro is moved to the chosen start.
        return if (requestedMs <= start) start else requestedMs.coerceAtLeast(0L)
    }

    fun shouldAdvance(range: SkipRange, positionMs: Long, durationMs: Long): Boolean {
        val end = sanitize(range.startMs, range.endMs, durationMs).endMs ?: return false
        return positionMs >= end
    }

    fun effectiveEnd(range: SkipRange, durationMs: Long): Long =
        sanitize(range.startMs, range.endMs, durationMs).endMs
            ?: durationMs.coerceAtLeast(0L)

    /**
     * Usable length of the next track inside its skip range
     * (v3.75): effective end minus intro start. The crossfade
     * planner caps the fade by this, not by the raw end, so a
     * long intro-skip cannot promise a longer fade than the
     * part that will actually play.
     */
    fun usableDurationMs(range: SkipRange, durationMs: Long): Long {
        val clean = sanitize(range.startMs, range.endMs, durationMs)
        val end = clean.endMs ?: durationMs.coerceAtLeast(0L)
        return (end - (clean.startMs ?: 0L)).coerceAtLeast(0L)
    }

    /**
     * Overlap-player elapsed guard (v3.75): the overlap starts
     * at the next track's intro-skip start, so safety is
     * measured from that start, not from zero. A position
     * before the start (not yet seeked) is safe; elapsed past
     * the fade plus slack means the overlap ran away.
     */
    fun overlapElapsedSafe(
        positionMs: Long,
        nextStartMs: Long,
        fadeDurationMs: Long,
        slackMs: Long = 2_000L,
    ): Boolean {
        val elapsed = positionMs - nextStartMs.coerceAtLeast(0L)
        return elapsed <= fadeDurationMs.coerceAtLeast(0L) +
            slackMs.coerceAtLeast(0L)
    }
}

object SilenceTrimPolicy {
    const val THRESHOLD_DBFS = -50.0
    const val WINDOW_MS = 20L
    const val PADDING_MS = 250L
    const val MIN_TRIM_MS = 350L

    /** Peak amplitude (0..1) for one analysis window. */
    fun isSilentPeak(peak: Double): Boolean {
        if (!peak.isFinite() || peak <= 0.0) return true
        return 20.0 * log10(peak.coerceAtMost(1.0)) <= THRESHOLD_DBFS
    }

    /**
     * [silentWindows] is one boolean per [WINDOW_MS]. Returns a range
     * worth cutting, with musical padding kept, or null when there is
     * no meaningful silence / the whole file is silent.
     */
    fun range(silentWindows: List<Boolean>, durationMs: Long): SkipRange? {
        if (silentWindows.isEmpty() || durationMs <= 0L) return null
        val firstSound = silentWindows.indexOfFirst { !it }
        val lastSound = silentWindows.indexOfLast { !it }
        if (firstSound < 0 || lastSound < firstSound) return null
        val rawStart = firstSound * WINDOW_MS
        val rawEnd = ((lastSound + 1) * WINDOW_MS).coerceAtMost(durationMs)
        val start = (rawStart - PADDING_MS).coerceAtLeast(0L)
        val end = (rawEnd + PADDING_MS).coerceAtMost(durationMs)
        val trimmedStart = if (start >= MIN_TRIM_MS) start else null
        val trimmedEnd = if (durationMs - end >= MIN_TRIM_MS) end else null
        if (trimmedStart == null && trimmedEnd == null) return null
        val clean = SkipRangePolicy.sanitize(trimmedStart, trimmedEnd, durationMs)
        return clean.takeIf { it.isSet }
    }
}

object VolumeBoostPolicy {
    const val MAX_DB = 10f
    const val SPEAKER_MAX_DB = 6f
    const val WARNING_DB = 6f
    val PRESETS = listOf(0f, 3f, 6f, 9f)

    fun sanitize(db: Float?): Float =
        if (db == null || !db.isFinite()) 0f else db.coerceIn(0f, MAX_DB)

    fun routeCap(route: EqOutputRoute): Float =
        if (route == EqOutputRoute.SPEAKER) SPEAKER_MAX_DB else MAX_DB

    /** Per-song value wins; otherwise the route default. Speaker is capped. */
    fun effectiveDb(perSongDb: Float?, routeDefaultDb: Float, route: EqOutputRoute): Float =
        sanitize(perSongDb ?: routeDefaultDb).coerceAtMost(routeCap(route))

    fun needsWarning(db: Float): Boolean = sanitize(db) > WARNING_DB

    /**
     * Combined loudness-normalisation + user boost. When the track peak
     * is measured, the boost is capped so peak stays below -1 dBFS.
     * Unmeasured tracks are capped at +6 dB; the soft limiter below is
     * the final guard either way.
     */
    fun combinedGainDb(
        loudnessGainDb: Double,
        boostDb: Float,
        measuredPeakDbfs: Double?,
    ): Double {
        val boost = sanitize(boostDb).toDouble()
        val peakCap = if (measuredPeakDbfs != null && measuredPeakDbfs.isFinite()) {
            (-1.0 - measuredPeakDbfs).coerceAtLeast(0.0)
        } else {
            6.0
        }
        val safeBoost = minOf(boost, peakCap)
        return (loudnessGainDb + safeBoost).coerceIn(-24.0, MAX_DB.toDouble())
    }

    fun linear(db: Double): Float = 10.0.pow(db / 20.0).toFloat()

    /** Soft-knee limiter: linear below 0.75, smoothly bounded below 1. */
    fun limit(sample: Float): Float {
        if (!sample.isFinite()) return 0f
        val magnitude = abs(sample)
        if (magnitude <= 0.75f) return sample
        val excess = (magnitude - 0.75f) / 0.25f
        val shaped = 0.75f + 0.24f * tanh(excess.toDouble()).toFloat()
        return if (sample < 0f) -shaped else shaped
    }
}

enum class CarAutoSource { LAST, FAVOURITES, SONGS, NAAT, QAWWALI, PLAYLIST }

object CarAutoStartPolicy {
    fun parseSource(raw: String?): CarAutoSource =
        CarAutoSource.entries.firstOrNull { it.name == raw } ?: CarAutoSource.LAST

    fun inWindow(enabled: Boolean, startMinute: Int, endMinute: Int, nowMinute: Int): Boolean {
        if (!enabled) return true
        val start = startMinute.coerceIn(0, 1439)
        val end = endMinute.coerceIn(0, 1439)
        val now = nowMinute.coerceIn(0, 1439)
        if (start == end) return true
        return if (start < end) now in start until end else now >= start || now < end
    }

    fun mayStart(
        masterEnabled: Boolean,
        chosenDeviceMatches: Boolean,
        anyDeviceChosen: Boolean,
        isRecognisedCar: Boolean,
        idleOnly: Boolean,
        playerIdle: Boolean,
        inWindow: Boolean,
    ): Boolean {
        if (!masterEnabled || !inWindow) return false
        if (anyDeviceChosen && !chosenDeviceMatches) return false
        if (!anyDeviceChosen && !isRecognisedCar) return false
        if (idleOnly && !playerIdle) return false
        return true
    }

    fun categoryFor(source: CarAutoSource): ContentCategory? = when (source) {
        CarAutoSource.SONGS -> ContentCategory.SONGS
        CarAutoSource.NAAT -> ContentCategory.NAAT
        CarAutoSource.QAWWALI -> ContentCategory.QAWWALI
        else -> null
    }
}
