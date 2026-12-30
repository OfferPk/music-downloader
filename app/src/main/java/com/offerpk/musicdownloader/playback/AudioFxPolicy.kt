package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.data.ContentCategory
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure decisions behind the equalizer / bass / per-category speed
 * hardening, kept Android-free so unit tests can pin them down.
 *
 * The rules that matter:
 *  - a saved Custom curve is never silently replaced by a preset,
 *    and a damaged saved curve is repaired band by band instead of
 *    being zeroed;
 *  - equalizer and bass bind to the player's audio session
 *    independently, a failure in one never kills the other, and a
 *    failed bind is retried a bounded number of times (plus on any
 *    explicit user change) instead of being stuck for the session;
 *  - playback speed is remembered per content category, and the
 *    old single music speed only ever seeds Songs — it must not
 *    leak into Naat/Qawwali.
 */
object AudioFxPolicy {

    const val BAND_COUNT = 5
    const val MIN_BAND_LEVEL = -1500
    const val MAX_BAND_LEVEL = 1500
    const val MAX_BASS_STRENGTH = 1000

    /** Speeds the equalizer screen offers for library playback. */
    val MUSIC_SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)

    /** Automatic rebind attempts per session before giving up. */
    const val MAX_AUTO_BIND_ATTEMPTS = 2

    /** A preset name the UI can actually show; anything else is Normal. */
    fun normalizePreset(name: String?): String =
        if (name != null && EqualizerPresets.PRESETS.containsKey(name)) {
            name
        } else {
            "Normal"
        }

    /**
     * Repair a saved Custom curve: missing bands pad with 0, extra
     * bands are dropped, a non-numeric band becomes 0 (only that
     * band), and every level is clamped to the slider range. The
     * old parser zeroed the whole curve unless it held exactly five
     * numbers, so one damaged value erased the user's settings.
     */
    fun parseCustomBands(csv: String?): List<Int> {
        val parts = csv?.split(",").orEmpty()
        return List(BAND_COUNT) { index ->
            (parts.getOrNull(index)?.trim()?.toIntOrNull() ?: 0)
                .coerceIn(MIN_BAND_LEVEL, MAX_BAND_LEVEL)
        }
    }

    /** Pad/truncate/clamp an in-memory curve to exactly five bands. */
    fun sanitizeBands(bands: List<Int>): List<Int> =
        List(BAND_COUNT) { index ->
            (bands.getOrNull(index) ?: 0)
                .coerceIn(MIN_BAND_LEVEL, MAX_BAND_LEVEL)
        }

    fun encodeBands(bands: List<Int>): String =
        sanitizeBands(bands).joinToString(",")

    fun sanitizeBassStrength(value: Int): Int =
        value.coerceIn(0, MAX_BASS_STRENGTH)

    /**
     * Audio session the crossfade overlap (secondary) player
     * should share so the Equalizer/BassBoost already bound to
     * the main player's session shape the incoming track too —
     * without it the overlap plays flat and the tone jumps at
     * hand-over. Only a real session id is shared: 0 means the
     * main player has no session yet and a negative id is
     * corrupt, so both give null and the secondary keeps its
     * own session instead of being pointed at a dead one.
     */
    fun secondaryEqSessionId(mainSessionId: Int): Int? =
        mainSessionId.takeIf { it > 0 }

    /**
     * Spread our five band levels across however many bands the
     * phone's hardware equalizer really has, interpolating between
     * neighbouring levels and clamping to the device range. The old
     * code wrote the five levels into the first five device bands,
     * so on a 10-band equalizer the top half kept whatever a
     * previous preset had left there.
     */
    fun mapLevelsToDeviceBands(
        levels: List<Int>,
        deviceBandCount: Int,
        rangeMin: Int,
        rangeMax: Int,
    ): List<Int> {
        if (deviceBandCount <= 0) return emptyList()
        val source = sanitizeBands(levels)
        if (deviceBandCount == 1) {
            return listOf(
                source.average().roundToInt().coerceIn(rangeMin, rangeMax),
            )
        }
        return List(deviceBandCount) { band ->
            val position = band.toFloat() * (source.size - 1) /
                (deviceBandCount - 1)
            val lower = position.toInt().coerceAtMost(source.size - 1)
            val upper = (lower + 1).coerceAtMost(source.size - 1)
            val fraction = position - lower
            val value = source[lower] +
                (source[upper] - source[lower]) * fraction
            value.roundToInt().coerceIn(rangeMin, rangeMax)
        }
    }

    /** What to do with one effect (equalizer or bass) right now. */
    enum class BindAction { RELEASE, KEEP, BIND, SKIP_FAILED }

    /**
     * Decide one effect's bind state for [sessionId].
     * [boundSessionId] is the session the effect is bound to (0 =
     * not bound), [failedSessionId]/[failedAttempts] remember
     * automatic failures on a session so unsupported hardware is
     * not retried on every track, while [explicitRetry] (the user
     * just changed a setting) always tries again.
     */
    fun bindAction(
        boundSessionId: Int,
        failedSessionId: Int,
        failedAttempts: Int,
        sessionId: Int,
        explicitRetry: Boolean,
    ): BindAction = when {
        sessionId == 0 -> BindAction.RELEASE
        boundSessionId == sessionId -> BindAction.KEEP
        explicitRetry -> BindAction.BIND
        failedSessionId == sessionId &&
            failedAttempts >= MAX_AUTO_BIND_ATTEMPTS ->
            BindAction.SKIP_FAILED
        else -> BindAction.BIND
    }

    /** Snap a saved speed to an offered chip; corrupt values are 1x. */
    /**
     * Next speed for the Now Playing chip (v4.54 hotfix).
     * The chip cycles 1 -> 1.25 -> 1.5 -> 2 -> 1 and NEVER
     * wraps into a slow speed: the old wrap (2x -> 0.5x)
     * meant one extra tap beside the 8D chip silently saved
     * half speed for the whole category (Chief bug
     * 2026-12-31: gana khud slow). A saved slow speed escapes
     * to 1x on the next tap. Deliberate 0.5/0.75 stay on
     * the Equalizer screen's own chips.
     */
    fun nextMusicSpeed(current: Float): Float =
        when (sanitizeMusicSpeed(current)) {
            1f -> 1.25f
            1.25f -> 1.5f
            1.5f -> 2f
            else -> 1f
        }

    fun sanitizeMusicSpeed(speed: Float?): Float {
        if (speed == null || speed.isNaN() || speed.isInfinite() ||
            speed <= 0f
        ) {
            return 1f
        }
        return MUSIC_SPEEDS.minByOrNull { abs(it - speed) } ?: 1f
    }

    /**
     * The speed for one category from what is stored. The legacy
     * single music speed seeds Songs only; Naat/Qawwali start at 1x
     * until the user sets their own, so a fast Songs setting can
     * never speed up a Naat.
     */
    fun storedSpeedFor(
        category: ContentCategory,
        perCategorySpeed: Float?,
        legacyMusicSpeed: Float?,
    ): Float = sanitizeMusicSpeed(
        perCategorySpeed
            ?: if (category == ContentCategory.SONGS) {
                legacyMusicSpeed
            } else {
                null
            },
    )
}
