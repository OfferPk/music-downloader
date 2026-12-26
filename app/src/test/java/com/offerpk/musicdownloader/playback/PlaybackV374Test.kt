package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.ai.AiCategoryProfile
import com.offerpk.musicdownloader.ai.AiSongsPolicy
import com.offerpk.musicdownloader.data.ContentCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v3.74 playback slice: audio-focus duck across a running
 * crossfade (both players, tick never overwrites), speed
 * mirrored to the overlap player, Car Mode repeat button
 * state/size, queue drop duplicate-tick window, and
 * allocation at the 1e308 weight scale.
 */
class PlaybackV374Test {

    private val eps = 0.0001f

    // ---- Crossfade duck: gains ----

    @Test fun duckFactorScalesBothCrossfadePlayers() {
        val full = CrossfadePolicy.gains(
            progress = 0.5f, baseVolume = 1f,
        )
        val ducked = CrossfadePolicy.gains(
            progress = 0.5f, baseVolume = 1f,
            duckFactor = AudioFocusPolicy.DUCK_FACTOR,
        )
        // Both sides duck, ratio/shape untouched: the tick
        // rewriting gains can never un-duck either player.
        assertEquals(
            full.outgoing * 0.2f, ducked.outgoing, eps,
        )
        assertEquals(
            full.incoming * 0.2f, ducked.incoming, eps,
        )
        assertEquals(ducked.outgoing, ducked.incoming, eps)
        // Every step of the fade stays ducked, ends included.
        for (step in 0..20) {
            val gains = CrossfadePolicy.gains(
                progress = step / 20f, baseVolume = 0.9f,
                duckFactor = 0.2f,
            )
            assertTrue(gains.outgoing <= 0.9f * 0.2f + eps)
            assertTrue(gains.incoming <= 0.9f * 0.2f + eps)
        }
        // Restore is the same curve at factor 1.
        val restored = CrossfadePolicy.gains(
            progress = 0.5f, baseVolume = 1f, duckFactor = 1f,
        )
        assertEquals(full.outgoing, restored.outgoing, eps)
        assertEquals(full.incoming, restored.incoming, eps)
        // Bogus factors never boost or go negative.
        val bogus = CrossfadePolicy.gains(
            progress = 0f, baseVolume = 0.8f, duckFactor = 4f,
        )
        assertEquals(0.8f, bogus.outgoing, eps)
        val nan = CrossfadePolicy.gains(
            progress = 0f, baseVolume = 0.8f,
            duckFactor = Float.NaN,
        )
        assertEquals(0f, nan.outgoing, eps)
    }

    // ---- Crossfade duck: focus state ----

    @Test fun duckTakenMidFadeRemembersBaseNotFadeGain() {
        // Fade base 0.9, outgoing gain mid-fade ~0.64: the
        // service hands the policy the conceptual level
        // (base), so the duck remembers 0.9 / 0.18 — never
        // the momentary fade gain.
        val base = 0.9f
        val effective = AudioFocusPolicy
            .crossfadeEffectiveVolume(
                AudioFocusPolicy.State(), base,
            )
        assertEquals(base, effective, eps)
        val ducked = AudioFocusPolicy.onChange(
            AudioFocusPolicy.State(),
            AudioFocusPolicy.Change.LOSS_TRANSIENT_CAN_DUCK,
            FocusDuckMode.DUCK,
            isPlaying = true,
            currentVolume = effective,
        )
        assertEquals(0.18f, ducked.setVolume!!, eps)
        assertEquals(base, ducked.state.volumeBeforeDuck!!, eps)
        assertEquals(
            AudioFocusPolicy.DUCK_FACTOR,
            AudioFocusPolicy.duckFactor(ducked.state), eps,
        )
        // While ducked the conceptual level is the ducked
        // level, so a mid-fade gain matches and restores.
        val duckedEffective = AudioFocusPolicy
            .crossfadeEffectiveVolume(ducked.state, base)
        assertEquals(0.18f, duckedEffective, eps)
        val gained = AudioFocusPolicy.onChange(
            ducked.state,
            AudioFocusPolicy.Change.GAIN,
            FocusDuckMode.DUCK,
            isPlaying = true,
            currentVolume = duckedEffective,
        )
        assertEquals(base, gained.setVolume!!, eps)
        assertEquals(
            1f, AudioFocusPolicy.duckFactor(gained.state), eps,
        )
    }

    @Test fun duckBeforeFadeCapturesUnduckedBase() {
        // Duck first: player sits at 0.18, remembered base
        // 0.9. A fade starting now captures 0.9 and the
        // tick factor reproduces 0.18 — no double duck.
        val ducked = AudioFocusPolicy.onChange(
            AudioFocusPolicy.State(),
            AudioFocusPolicy.Change.LOSS_TRANSIENT_CAN_DUCK,
            FocusDuckMode.DUCK,
            isPlaying = true,
            currentVolume = 0.9f,
        )
        val base = AudioFocusPolicy.crossfadeBaseVolume(
            ducked.state, playerVolume = 0.18f,
        )
        assertEquals(0.9f, base, eps)
        val start = CrossfadePolicy.gains(
            progress = 0f, baseVolume = base,
            duckFactor = AudioFocusPolicy.duckFactor(
                ducked.state,
            ),
        )
        assertEquals(0.18f, start.outgoing, eps)
        // No duck: base is the player volume, clamped.
        assertEquals(
            0.7f,
            AudioFocusPolicy.crossfadeBaseVolume(
                AudioFocusPolicy.State(), 0.7f,
            ),
            eps,
        )
        assertEquals(
            1f,
            AudioFocusPolicy.crossfadeBaseVolume(
                AudioFocusPolicy.State(), 2f,
            ),
            eps,
        )
    }

    @Test fun crossfadeHandBackStaysDuckedThenRestores() {
        val ducked = AudioFocusPolicy.onChange(
            AudioFocusPolicy.State(),
            AudioFocusPolicy.Change.LOSS_TRANSIENT_CAN_DUCK,
            FocusDuckMode.DUCK,
            isPlaying = true,
            currentVolume = 0.9f,
        )
        // Completion/cancel while ducked hands back the
        // ducked level (no blast under the prompt)...
        val handedBack = AudioFocusPolicy.volumeAfterCrossfade(
            ducked.state, baseVolume = 0.9f,
        )
        assertEquals(0.18f, handedBack, eps)
        assertEquals(
            ducked.state.duckedVolume!!, handedBack, eps,
        )
        // ...which the later gain matches to restore 0.9.
        val gained = AudioFocusPolicy.onChange(
            ducked.state,
            AudioFocusPolicy.Change.GAIN,
            FocusDuckMode.DUCK,
            isPlaying = true,
            currentVolume = handedBack,
        )
        assertEquals(0.9f, gained.setVolume!!, eps)
        // No duck in force: hand back the base exactly.
        assertEquals(
            0.9f,
            AudioFocusPolicy.volumeAfterCrossfade(
                AudioFocusPolicy.State(), 0.9f,
            ),
            eps,
        )
    }

    // ---- Speed mirror to the secondary player ----

    @Test fun secondarySpeedMirrorsMainExactly() {
        assertEquals(
            1f, CrossfadePolicy.secondarySpeed(1f)!!, eps,
        )
        assertEquals(
            1.5f, CrossfadePolicy.secondarySpeed(1.5f)!!, eps,
        )
        assertEquals(
            0.5f, CrossfadePolicy.secondarySpeed(0.5f)!!, eps,
        )
        // Controller range ends mirror too (no clamp drift).
        assertEquals(
            4f, CrossfadePolicy.secondarySpeed(4f)!!, eps,
        )
        assertEquals(
            0.25f, CrossfadePolicy.secondarySpeed(0.25f)!!, eps,
        )
        // Unusable speeds leave the overlap untouched.
        assertNull(CrossfadePolicy.secondarySpeed(Float.NaN))
        assertNull(
            CrossfadePolicy.secondarySpeed(
                Float.POSITIVE_INFINITY,
            ),
        )
        assertNull(CrossfadePolicy.secondarySpeed(0f))
        assertNull(CrossfadePolicy.secondarySpeed(-1f))
    }

    // ---- Car Mode repeat ----

    @Test fun carRepeatButtonIs72dpAndLabelsState() {
        assertEquals(
            72, CarControlSizes.REPEAT_BUTTON_HEIGHT_DP,
        )
        assertEquals(
            CarControlSizes.MIN_TOUCH_DP,
            CarControlSizes.REPEAT_BUTTON_HEIGHT_DP,
        )
        assertEquals(
            "Repeat off",
            CarLabels.repeat(RepeatCounter.MODE_OFF).english,
        )
        assertEquals(
            "Repeat all",
            CarLabels.repeat(RepeatCounter.MODE_ALL).english,
        )
        assertEquals(
            "Repeat one",
            CarLabels.repeat(RepeatCounter.MODE_ONE).english,
        )
        // Unknown values read as off, like Now Playing.
        assertEquals(
            "Repeat off", CarLabels.repeat(99).english,
        )
        // Every state has a distinct Roman Urdu line too.
        val roman = listOf(
            RepeatCounter.MODE_OFF,
            RepeatCounter.MODE_ALL,
            RepeatCounter.MODE_ONE,
        ).map { CarLabels.repeat(it).romanUrdu }
        assertEquals(roman.size, roman.toSet().size)
        assertTrue(roman.all { it.isNotBlank() })
    }

    // ---- Queue drop duplicate tick ----

    @Test fun dropTickSuppressedInside120msWindow() {
        // Final swap ticked at 1000, drop at 1100: one
        // doubled buzz — suppressed.
        assertFalse(
            QueueDropTickPolicy.shouldTickOnDrop(
                startIndex = 3, endIndex = 5,
                lastTickAtMs = 1_000L, nowMs = 1_100L,
            ),
        )
        assertFalse(
            QueueDropTickPolicy.shouldTickOnDrop(
                startIndex = 3, endIndex = 5,
                lastTickAtMs = 1_000L, nowMs = 1_119L,
            ),
        )
        // At/past the window the drop confirms as before.
        assertTrue(
            QueueDropTickPolicy.shouldTickOnDrop(
                startIndex = 3, endIndex = 5,
                lastTickAtMs = 1_000L, nowMs = 1_120L,
            ),
        )
        assertTrue(
            QueueDropTickPolicy.shouldTickOnDrop(
                startIndex = 3, endIndex = 5,
                lastTickAtMs = 1_000L, nowMs = 2_000L,
            ),
        )
        assertEquals(
            120L, QueueDropTickPolicy.DUPLICATE_TICK_WINDOW_MS,
        )
    }

    @Test fun dropTickOnlyForRealMove() {
        // Back where it started: never ticks.
        assertFalse(
            QueueDropTickPolicy.shouldTickOnDrop(
                startIndex = 4, endIndex = 4,
                lastTickAtMs = null, nowMs = 5_000L,
            ),
        )
        // No tick yet this drag + real move: ticks.
        assertTrue(
            QueueDropTickPolicy.shouldTickOnDrop(
                startIndex = 4, endIndex = 6,
                lastTickAtMs = null, nowMs = 5_000L,
            ),
        )
        // Missing indices never tick; a backwards clock
        // reading is inside the window, not a long gap.
        assertFalse(
            QueueDropTickPolicy.shouldTickOnDrop(
                startIndex = null, endIndex = 6,
                lastTickAtMs = null, nowMs = 5_000L,
            ),
        )
        assertFalse(
            QueueDropTickPolicy.shouldTickOnDrop(
                startIndex = 4, endIndex = null,
                lastTickAtMs = null, nowMs = 5_000L,
            ),
        )
        assertFalse(
            QueueDropTickPolicy.shouldTickOnDrop(
                startIndex = 4, endIndex = 6,
                lastTickAtMs = 5_000L, nowMs = 4_900L,
            ),
        )
    }

    // ---- Allocation at 1e308 scale ----

    private fun profile(
        category: ContentCategory,
        weight: Double,
    ) = AiCategoryProfile(
        category, weight, emptyList(), emptyList(),
    )

    @Test fun allocationHugeWeightsSplitThreeTwo() {
        // 1.2e308 : 0.8e308 is a true 3:2 split of 5.
        // The raw sum (2e308) overflowed to Infinity and
        // this used to fall back to Songs-only 5.
        val result = AiSongsPolicy.allocation(
            listOf(
                profile(ContentCategory.SONGS, 1.2e308),
                profile(ContentCategory.NAAT, 0.8e308),
            ),
            total = 5,
        )
        assertEquals(3, result[ContentCategory.SONGS])
        assertEquals(2, result[ContentCategory.NAAT])
        assertEquals(5, result.values.sum())
    }

    @Test fun allocationHugeDuplicatesMergeWithoutOverflow() {
        // Two 1e308 Songs entries merge (scaled: 1 + 1)
        // against 1e308 Naat: a 2:1 split of 6, not a
        // vanished Infinity entry.
        val result = AiSongsPolicy.allocation(
            listOf(
                profile(ContentCategory.SONGS, 1e308),
                profile(ContentCategory.SONGS, 1e308),
                profile(ContentCategory.NAAT, 1e308),
            ),
            total = 6,
        )
        assertEquals(4, result[ContentCategory.SONGS])
        assertEquals(2, result[ContentCategory.NAAT])
        assertEquals(6, result.values.sum())
    }

    @Test fun allocationScaleInvariantAndTinyWeights() {
        // Same ratios at ordinary scale split identically.
        val ordinary = AiSongsPolicy.allocation(
            listOf(
                profile(ContentCategory.SONGS, 3.0),
                profile(ContentCategory.NAAT, 2.0),
            ),
            total = 5,
        )
        assertEquals(3, ordinary[ContentCategory.SONGS])
        assertEquals(2, ordinary[ContentCategory.NAAT])
        // Tiny weights scale up instead of underflowing.
        val tiny = AiSongsPolicy.allocation(
            listOf(
                profile(ContentCategory.SONGS, 1.2e-308),
                profile(ContentCategory.QAWWALI, 0.8e-308),
            ),
            total = 5,
        )
        assertEquals(3, tiny[ContentCategory.SONGS])
        assertEquals(2, tiny[ContentCategory.QAWWALI])
        // A huge weight beside an ordinary one still sums
        // to the total and never invents a category.
        val mixed = AiSongsPolicy.allocation(
            listOf(
                profile(ContentCategory.NAAT, 1.7e308),
                profile(ContentCategory.SONGS, 1.0),
            ),
            total = 5,
        )
        assertEquals(5, mixed.values.sum())
        assertEquals(5, mixed[ContentCategory.NAAT])
    }
}
