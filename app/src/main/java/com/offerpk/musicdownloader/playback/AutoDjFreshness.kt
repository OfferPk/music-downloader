package com.offerpk.musicdownloader.playback

/**
 * Auto-DJ analysis freshness + read-only cache health (v3.72
 * slice C, Gemini items 3/8 + enhancement 1).
 *
 * Audit finding this fixes: `djAnalyzedAt` was stored on every
 * measurement but never read, so a tempo measured once was
 * trusted forever — even after the analysis definition moved
 * on, and a legacy row with no timestamp at all read as fully
 * known. The fix is ignore-and-re-measure, never delete: a
 * stale measurement simply stops speaking (the track reads as
 * unknown tempo, exactly like an unmeasured one) and the scan
 * marks it for re-measurement. The audio file and the stored
 * row are never deleted, renamed or rewritten by this policy;
 * a fresh measurement overwrites the row in place.
 *
 * Cache health is diagnostic only: sizes, percent of the
 * existing limit and headroom, computed from numbers the
 * caller already measured. This file deletes nothing and
 * plans no eviction — the existing cache trim (user-visible,
 * cache roots only) stays exactly as it was.
 */
object AutoDjFreshness {

    /** A measurement older than this is stale (30 days). */
    const val STALE_AFTER_MS: Long = 30L * 24 * 60 * 60 * 1000

    /**
     * Clock-skew allowance: a timestamp slightly in the future
     * (phone clock moved) still reads fresh; one far in the
     * future is untrusted and reads stale, so it re-measures
     * instead of being believed forever.
     */
    const val FUTURE_SKEW_MS: Long = 24L * 60 * 60 * 1000

    enum class State { UNKNOWN, FRESH, STALE }

    /**
     * Freshness of one stored measurement. No BPM (or a
     * non-finite / out-of-range one) is UNKNOWN; a measured
     * BPM with no timestamp is a legacy row of unknown age
     * and reads STALE, never fresh-by-default.
     */
    fun classify(
        bpm: Float?,
        analyzedAtMs: Long?,
        nowMs: Long,
    ): State {
        if (bpm == null || !bpm.isFinite() ||
            bpm !in AutoDjPolicy.MIN_BPM..AutoDjPolicy.MAX_BPM
        ) {
            return State.UNKNOWN
        }
        val analyzedAt = analyzedAtMs ?: return State.STALE
        if (analyzedAt <= 0L) return State.STALE
        if (analyzedAt > nowMs + FUTURE_SKEW_MS) return State.STALE
        return if (nowMs - analyzedAt > STALE_AFTER_MS) {
            State.STALE
        } else {
            State.FRESH
        }
    }

    fun isFresh(bpm: Float?, analyzedAtMs: Long?, nowMs: Long): Boolean =
        classify(bpm, analyzedAtMs, nowMs) == State.FRESH

    /** BPM that may speak: the stored one only while fresh. */
    fun effectiveBpm(
        bpm: Float?,
        analyzedAtMs: Long?,
        nowMs: Long,
    ): Float? = if (isFresh(bpm, analyzedAtMs, nowMs)) bpm else null

    /** Energy speaks only alongside a fresh measurement. */
    fun effectiveEnergy(
        bpm: Float?,
        energy: Float?,
        analyzedAtMs: Long?,
        nowMs: Long,
    ): Float? = if (isFresh(bpm, analyzedAtMs, nowMs)) {
        energy?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
    } else {
        null
    }

    /** Confidence speaks only alongside a fresh measurement. */
    fun effectiveConfidence(
        bpm: Float?,
        confidence: Float?,
        analyzedAtMs: Long?,
        nowMs: Long,
    ): Float? = if (isFresh(bpm, analyzedAtMs, nowMs)) {
        confidence?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
    } else {
        null
    }

    /** Honest pool counts for the diagnostic line. */
    data class Counts(
        val fresh: Int = 0,
        val stale: Int = 0,
        val unknown: Int = 0,
    ) {
        val total: Int get() = fresh + stale + unknown
    }

    fun counts(
        measurements: List<Pair<Float?, Long?>>,
        nowMs: Long,
    ): Counts {
        var fresh = 0
        var stale = 0
        var unknown = 0
        for ((bpm, analyzedAt) in measurements) {
            when (classify(bpm, analyzedAt, nowMs)) {
                State.FRESH -> fresh++
                State.STALE -> stale++
                State.UNKNOWN -> unknown++
            }
        }
        return Counts(fresh, stale, unknown)
    }
}

/**
 * Read-only cache health readout (v3.72 enhancement 1): how
 * full the cache is against its existing limit. Pure numbers
 * in, pure numbers out — no file is touched, no eviction is
 * planned, and a non-positive limit reads as unknown percent
 * instead of dividing by zero or inventing a limit.
 */
object CacheHealthPolicy {

    data class Health(
        val cacheBytes: Long,
        val limitBytes: Long,
        /** 0..100+ percent of limit, or null = limit unknown. */
        val percentOfLimit: Int?,
        val overLimit: Boolean,
        /** Bytes left before the limit; 0 when over/unknown. */
        val headroomBytes: Long,
    )

    fun health(cacheBytes: Long, limitBytes: Long): Health {
        val cache = cacheBytes.coerceAtLeast(0L)
        val limit = limitBytes.coerceAtLeast(0L)
        if (limit <= 0L) {
            return Health(cache, limit, null, false, 0L)
        }
        // Integer percent, capped so a corrupt huge cache
        // cannot overflow the readout.
        val percent = (cache.toDouble() * 100.0 / limit)
            .coerceIn(0.0, 999.0).toInt()
        return Health(
            cacheBytes = cache,
            limitBytes = limit,
            percentOfLimit = percent,
            overLimit = cache > limit,
            headroomBytes = (limit - cache).coerceAtLeast(0L),
        )
    }
}
