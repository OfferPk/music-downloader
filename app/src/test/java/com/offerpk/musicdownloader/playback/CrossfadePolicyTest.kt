package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.data.ContentCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Crossfade / gapless planning is pure: off by default, 2-12 s
 * crossfade inside one section, Naat/Qawwali only when the user
 * allows it, and repeat-one / sleep timer / category change /
 * pause / seek always win over the fade. Gains only ever scale
 * the listening volume down, so normalisation can never clip.
 */
class CrossfadePolicyTest {

    private val eps = 0.0001f

    private fun input(
        mode: TransitionMode = TransitionMode.CROSSFADE,
        seconds: Int = 5,
        current: ContentCategory? = ContentCategory.SONGS,
        next: ContentCategory? = ContentCategory.SONGS,
        allowNaatQawwali: Boolean = false,
        hasNext: Boolean = true,
        sameTrack: Boolean = false,
        repeatOne: Boolean = false,
        sleepArmed: Boolean = false,
        playing: Boolean = true,
        seeking: Boolean = false,
        currentDurationMs: Long = 240_000L,
        nextDurationMs: Long = 200_000L,
        speed: Float = 1f,
    ) = TransitionInput(
        mode = mode,
        crossfadeSeconds = seconds,
        currentCategory = current,
        nextCategory = next,
        allowNaatQawwaliCrossfade = allowNaatQawwali,
        hasNextTrack = hasNext,
        sameTrack = sameTrack,
        repeatOne = repeatOne,
        sleepTimerArmed = sleepArmed,
        isPlaying = playing,
        isSeeking = seeking,
        currentDurationMs = currentDurationMs,
        nextDurationMs = nextDurationMs,
        playbackSpeed = speed,
    )

    @Test fun offIsDefaultAndAlwaysNormal() {
        assertEquals(TransitionMode.OFF, TransitionMode.fromName(null))
        assertEquals(TransitionMode.OFF, TransitionMode.fromName("bogus"))
        assertEquals(
            TransitionMode.CROSSFADE, TransitionMode.fromName("CROSSFADE"),
        )
        val plan = CrossfadePolicy.plan(input(mode = TransitionMode.OFF))
        assertEquals(TransitionAction.NONE, plan.action)
        assertEquals(TransitionReason.MODE_OFF, plan.reason)
        assertEquals(0L, plan.durationMs)
    }

    @Test fun gaplessNeedsNoOverlapRules() {
        // Gapless: no overlap, no dip — repeat-one looping and
        // Naat/Qawwali are fine exactly as chosen.
        val songs = CrossfadePolicy.plan(
            input(mode = TransitionMode.GAPLESS, repeatOne = true),
        )
        assertEquals(TransitionAction.GAPLESS, songs.action)
        val naat = CrossfadePolicy.plan(
            input(
                mode = TransitionMode.GAPLESS,
                current = ContentCategory.NAAT,
                next = ContentCategory.NAAT,
            ),
        )
        assertEquals(TransitionAction.GAPLESS, naat.action)
        assertEquals(0L, naat.durationMs)
    }

    @Test fun crossfadeSecondsClampToTwoThroughTwelve() {
        assertEquals(2, CrossfadePolicy.sanitizeSeconds(0))
        assertEquals(2, CrossfadePolicy.sanitizeSeconds(1))
        assertEquals(5, CrossfadePolicy.sanitizeSeconds(5))
        assertEquals(12, CrossfadePolicy.sanitizeSeconds(12))
        assertEquals(12, CrossfadePolicy.sanitizeSeconds(60))
        assertEquals(
            2_000L, CrossfadePolicy.plan(input(seconds = 1)).durationMs,
        )
        assertEquals(
            12_000L, CrossfadePolicy.plan(input(seconds = 99)).durationMs,
        )
    }

    @Test fun crossfadeInsideSongsPlansRequestedDuration() {
        val plan = CrossfadePolicy.plan(input(seconds = 6))
        assertEquals(TransitionAction.CROSSFADE, plan.action)
        assertEquals(TransitionReason.CROSSFADE_OK, plan.reason)
        assertEquals(6_000L, plan.durationMs)
        assertTrue(plan.isCrossfade)
    }

    @Test fun naatQawwaliCrossfadeOffUnlessUserAllows() {
        for (category in listOf(
            ContentCategory.NAAT, ContentCategory.QAWWALI,
        )) {
            val blocked = CrossfadePolicy.plan(
                input(current = category, next = category),
            )
            assertEquals(TransitionAction.NONE, blocked.action)
            assertEquals(
                TransitionReason.NAAT_QAWWALI_NOT_ALLOWED, blocked.reason,
            )
            val allowed = CrossfadePolicy.plan(
                input(
                    current = category, next = category,
                    allowNaatQawwali = true,
                ),
            )
            assertEquals(TransitionAction.CROSSFADE, allowed.action)
        }
    }

    @Test fun categoryChangeNeverOverlapsOrGapless() {
        // A custom library may queue sections together; the
        // hand-over between them still never overlaps, and
        // gapless must not erase the pause between sections.
        for (mode in listOf(
            TransitionMode.CROSSFADE, TransitionMode.GAPLESS,
        )) {
            val plan = CrossfadePolicy.plan(
                input(
                    mode = mode,
                    current = ContentCategory.SONGS,
                    next = ContentCategory.NAAT,
                    allowNaatQawwali = true,
                ),
            )
            assertEquals(TransitionAction.NONE, plan.action)
            assertEquals(TransitionReason.CATEGORY_CHANGE, plan.reason)
        }
    }

    @Test fun unknownCategoryNeverCrossfades() {
        // Preview/podcast stream: no category, no overlap, no guess.
        val plan = CrossfadePolicy.plan(input(next = null))
        assertEquals(TransitionAction.NONE, plan.action)
        assertEquals(TransitionReason.UNKNOWN_CATEGORY, plan.reason)
    }

    @Test fun repeatOneAndCountedRepeatBlockCrossfade() {
        val plan = CrossfadePolicy.plan(input(repeatOne = true))
        assertEquals(TransitionAction.NONE, plan.action)
        assertEquals(TransitionReason.REPEAT_ONE, plan.reason)
    }

    @Test fun sleepTimerWinsOverCrossfadeAndGapless() {
        for (mode in listOf(
            TransitionMode.CROSSFADE, TransitionMode.GAPLESS,
        )) {
            val plan = CrossfadePolicy.plan(
                input(mode = mode, sleepArmed = true),
            )
            assertEquals(TransitionAction.NONE, plan.action)
            assertEquals(TransitionReason.SLEEP_TIMER_ARMED, plan.reason)
        }
    }

    @Test fun pauseSeekNoNextAndSameTrackBlock() {
        assertEquals(
            TransitionReason.NOT_PLAYING,
            CrossfadePolicy.plan(input(playing = false)).reason,
        )
        assertEquals(
            TransitionReason.SEEKING,
            CrossfadePolicy.plan(input(seeking = true)).reason,
        )
        assertEquals(
            TransitionReason.NO_NEXT_TRACK,
            CrossfadePolicy.plan(input(hasNext = false)).reason,
        )
        assertEquals(
            TransitionReason.SAME_TRACK,
            CrossfadePolicy.plan(input(sameTrack = true)).reason,
        )
    }

    @Test fun fadeCappedByHalfOfEitherTrack() {
        // 12 s asked, 10 s next track: fade over half of it.
        assertEquals(
            5_000L,
            CrossfadePolicy.plan(
                input(seconds = 12, nextDurationMs = 10_000L),
            ).durationMs,
        )
        assertEquals(
            4_000L,
            CrossfadePolicy.plan(
                input(seconds = 12, currentDurationMs = 8_000L),
            ).durationMs,
        )
        // Too short to fade at all, and unknown lengths: normal.
        assertEquals(
            TransitionReason.TRACK_TOO_SHORT,
            CrossfadePolicy.plan(
                input(nextDurationMs = 1_500L),
            ).reason,
        )
        assertEquals(
            TransitionReason.UNKNOWN_DURATION,
            CrossfadePolicy.plan(input(currentDurationMs = 0L)).reason,
        )
        assertEquals(
            TransitionReason.UNKNOWN_DURATION,
            CrossfadePolicy.plan(input(nextDurationMs = -1L)).reason,
        )
    }

    @Test fun speedScalesMediaDurationNotListeningTime() {
        // At 2x, a 5-second listening fade spans 10 s of media;
        // at 0.5x it spans 2.5 s. Bad speeds read as 1x.
        assertEquals(
            10_000L,
            CrossfadePolicy.plan(input(seconds = 5, speed = 2f)).durationMs,
        )
        assertEquals(
            2_500L,
            CrossfadePolicy.plan(input(seconds = 5, speed = 0.5f)).durationMs,
        )
        assertEquals(
            5_000L,
            CrossfadePolicy.plan(
                input(seconds = 5, speed = Float.NaN),
            ).durationMs,
        )
    }

    @Test fun gainsAreEqualPowerAndRestoreBase() {
        val start = CrossfadePolicy.gains(0f, baseVolume = 0.8f)
        assertEquals(0.8f, start.outgoing, eps)
        assertEquals(0f, start.incoming, eps)
        val end = CrossfadePolicy.gains(1f, baseVolume = 0.8f)
        assertEquals(0f, end.outgoing, eps)
        assertEquals(0.8f, end.incoming, eps)
        // Middle: equal power, neither dip nor boom.
        val mid = CrossfadePolicy.gains(0.5f, baseVolume = 1f)
        assertEquals(mid.outgoing, mid.incoming, eps)
        val power = mid.outgoing * mid.outgoing +
            mid.incoming * mid.incoming
        assertEquals(1f, power, 0.001f)
        // Monotonic, and never above the listening volume.
        var previousOut = 1f
        var previousIn = 0f
        for (step in 0..20) {
            val gains = CrossfadePolicy.gains(step / 20f, baseVolume = 0.9f)
            assertTrue(gains.outgoing <= previousOut + eps)
            assertTrue(gains.incoming >= previousIn - eps)
            assertTrue(gains.outgoing <= 0.9f + eps)
            assertTrue(gains.incoming <= 0.9f + eps)
            previousOut = gains.outgoing
            previousIn = gains.incoming
        }
    }

    @Test fun normalizationOnlyAttenuatesAndMultiplies() {
        // Off / unknown loudness / quiet track: untouched.
        assertEquals(1f, CrossfadePolicy.normalizationGain(false, -6f), eps)
        assertEquals(1f, CrossfadePolicy.normalizationGain(true, 0f), eps)
        assertEquals(1f, CrossfadePolicy.normalizationGain(true, 6f), eps)
        assertEquals(
            1f, CrossfadePolicy.normalizationGain(true, Float.NaN), eps,
        )
        // Loud track pulled down; -6 dB is about half volume.
        val gain = CrossfadePolicy.normalizationGain(true, -6f)
        assertTrue(abs(gain - 0.5012f) < 0.001f)
        // Extreme values stop at the floor, never silence.
        assertEquals(
            CrossfadePolicy.MIN_NORMALIZATION_GAIN,
            CrossfadePolicy.normalizationGain(true, -60f),
            eps,
        )
        // Interaction: normalisation scales each side of the fade
        // and can never push either player above base volume,
        // even if a bogus boost gain is handed in.
        val gains = CrossfadePolicy.gains(
            progress = 1f, baseVolume = 0.8f,
            nextNormalizationGain = gain,
        )
        assertEquals(0.8f * gain, gains.incoming, eps)
        val bogus = CrossfadePolicy.gains(
            progress = 1f, baseVolume = 0.8f,
            nextNormalizationGain = 4f,
        )
        assertEquals(0.8f, bogus.incoming, eps)
    }

    @Test fun sleepFactorScalesBothSidesToSilence() {
        // Defence in depth: even if a fade were running when the
        // sleep fade takes over, both sides scale to silence.
        val gains = CrossfadePolicy.gains(
            progress = 0.5f, baseVolume = 1f, sleepFactor = 0f,
        )
        assertEquals(0f, gains.outgoing, eps)
        assertEquals(0f, gains.incoming, eps)
        val half = CrossfadePolicy.gains(
            progress = 0f, baseVolume = 1f, sleepFactor = 0.5f,
        )
        assertEquals(0.5f, half.outgoing, eps)
    }
}
