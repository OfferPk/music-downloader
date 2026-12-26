package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.data.ContentCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AudioFxPolicyTest {

    @Test fun unknownPresetNormalizesToNormal() {
        assertEquals("Normal", AudioFxPolicy.normalizePreset(null))
        assertEquals("Normal", AudioFxPolicy.normalizePreset("Bass"))
        assertEquals("Custom", AudioFxPolicy.normalizePreset("Custom"))
        assertEquals(
            "Club / Desi Beat",
            AudioFxPolicy.normalizePreset("Club / Desi Beat"),
        )
    }

    @Test fun damagedCustomCurveIsRepairedNotZeroed() {
        // Short, long, non-numeric and out-of-range values repair
        // band by band; the good bands survive.
        assertEquals(
            listOf(100, 200, 0, 0, 0),
            AudioFxPolicy.parseCustomBands("100,200"),
        )
        assertEquals(
            listOf(1, 2, 3, 4, 5),
            AudioFxPolicy.parseCustomBands("1,2,3,4,5,6,7"),
        )
        assertEquals(
            listOf(100, 0, 300, 0, 500),
            AudioFxPolicy.parseCustomBands("100,loud,300,,500"),
        )
        assertEquals(
            listOf(1500, -1500, 0, 0, 0),
            AudioFxPolicy.parseCustomBands("9999,-9999"),
        )
        assertEquals(
            listOf(0, 0, 0, 0, 0),
            AudioFxPolicy.parseCustomBands(null),
        )
        assertEquals(
            "100,-200,0,0,0",
            AudioFxPolicy.encodeBands(listOf(100, -200)),
        )
    }

    @Test fun bassStrengthClampsToHardwareRange() {
        // Direct clamp (v3.76): a saved/restored strength
        // outside 0..1000 must never reach BassBoost as-is.
        assertEquals(0, AudioFxPolicy.sanitizeBassStrength(-1))
        assertEquals(0, AudioFxPolicy.sanitizeBassStrength(Int.MIN_VALUE))
        assertEquals(0, AudioFxPolicy.sanitizeBassStrength(0))
        assertEquals(500, AudioFxPolicy.sanitizeBassStrength(500))
        assertEquals(
            AudioFxPolicy.MAX_BASS_STRENGTH,
            AudioFxPolicy.sanitizeBassStrength(1000),
        )
        assertEquals(
            AudioFxPolicy.MAX_BASS_STRENGTH,
            AudioFxPolicy.sanitizeBassStrength(1001),
        )
        assertEquals(
            AudioFxPolicy.MAX_BASS_STRENGTH,
            AudioFxPolicy.sanitizeBassStrength(Int.MAX_VALUE),
        )
    }

    @Test fun secondaryPlayerSharesOnlyARealMainSession() {
        // The crossfade overlap shares the main session so
        // EQ/Bass shape it too (v3.76); no session (0) or a
        // corrupt negative id shares nothing.
        assertNull(AudioFxPolicy.secondaryEqSessionId(0))
        assertNull(AudioFxPolicy.secondaryEqSessionId(-1))
        assertNull(AudioFxPolicy.secondaryEqSessionId(Int.MIN_VALUE))
        assertEquals(1, AudioFxPolicy.secondaryEqSessionId(1))
        assertEquals(12345, AudioFxPolicy.secondaryEqSessionId(12345))
    }

    @Test fun deviceBandMappingSpreadsAcrossAllBands() {
        val levels = listOf(1000, 500, 0, -500, -1000)
        // Same band count: identity (clamped to device range).
        assertEquals(
            levels,
            AudioFxPolicy.mapLevelsToDeviceBands(levels, 5, -1500, 1500),
        )
        assertEquals(
            listOf(600, 500, 0, -500, -600),
            AudioFxPolicy.mapLevelsToDeviceBands(levels, 5, -600, 600),
        )
        // More device bands: interpolated, endpoints exact, no band
        // left holding a previous preset's level.
        val ten = AudioFxPolicy.mapLevelsToDeviceBands(levels, 10, -1500, 1500)
        assertEquals(10, ten.size)
        assertEquals(1000, ten.first())
        assertEquals(-1000, ten.last())
        assertEquals(ten.sortedDescending(), ten)
        // Fewer device bands still cover bass, middle and treble.
        assertEquals(
            listOf(1000, 0, -1000),
            AudioFxPolicy.mapLevelsToDeviceBands(levels, 3, -1500, 1500),
        )
        assertEquals(
            listOf(0),
            AudioFxPolicy.mapLevelsToDeviceBands(levels, 1, -1500, 1500),
        )
        assertEquals(
            emptyList<Int>(),
            AudioFxPolicy.mapLevelsToDeviceBands(levels, 0, -1500, 1500),
        )
    }

    @Test fun bindActionRetriesBoundedAndExplicitAlways() {
        val a = AudioFxPolicy.BindAction.BIND
        // No session: release whatever was bound.
        assertEquals(
            AudioFxPolicy.BindAction.RELEASE,
            AudioFxPolicy.bindAction(7, 0, 0, 0, explicitRetry = false),
        )
        // Already bound to this session: just reconfigure.
        assertEquals(
            AudioFxPolicy.BindAction.KEEP,
            AudioFxPolicy.bindAction(7, 0, 0, 7, explicitRetry = false),
        )
        // New session: bind (the old effect is released first).
        assertEquals(a, AudioFxPolicy.bindAction(7, 0, 0, 8, false))
        // Failed once on this session: one automatic retry remains.
        assertEquals(a, AudioFxPolicy.bindAction(0, 8, 1, 8, false))
        // Failed the bounded number of times: stop hammering
        // unsupported hardware on every track...
        assertEquals(
            AudioFxPolicy.BindAction.SKIP_FAILED,
            AudioFxPolicy.bindAction(
                0, 8, AudioFxPolicy.MAX_AUTO_BIND_ATTEMPTS, 8, false,
            ),
        )
        // ...but a user settings change always retries, and a new
        // session is never blocked by an old session's failures.
        assertEquals(
            a,
            AudioFxPolicy.bindAction(
                0, 8, AudioFxPolicy.MAX_AUTO_BIND_ATTEMPTS, 8, true,
            ),
        )
        assertEquals(
            a,
            AudioFxPolicy.bindAction(
                0, 8, AudioFxPolicy.MAX_AUTO_BIND_ATTEMPTS, 9, false,
            ),
        )
    }

    @Test fun musicSpeedSnapsToOfferedChips() {
        assertEquals(1f, AudioFxPolicy.sanitizeMusicSpeed(null))
        assertEquals(1f, AudioFxPolicy.sanitizeMusicSpeed(Float.NaN))
        assertEquals(1f, AudioFxPolicy.sanitizeMusicSpeed(0f))
        assertEquals(1.25f, AudioFxPolicy.sanitizeMusicSpeed(1.2f))
        assertEquals(2f, AudioFxPolicy.sanitizeMusicSpeed(3f))
        assertEquals(0.5f, AudioFxPolicy.sanitizeMusicSpeed(0.4f))
    }

    @Test fun legacySpeedSeedsSongsOnlyNeverNaatOrQawwali() {
        // A fast legacy Songs speed must not speed up a Naat.
        assertEquals(
            1.5f,
            AudioFxPolicy.storedSpeedFor(ContentCategory.SONGS, null, 1.5f),
        )
        assertEquals(
            1f,
            AudioFxPolicy.storedSpeedFor(ContentCategory.NAAT, null, 1.5f),
        )
        assertEquals(
            1f,
            AudioFxPolicy.storedSpeedFor(
                ContentCategory.QAWWALI, null, 1.5f,
            ),
        )
        // A category's own saved speed wins over the legacy value.
        assertEquals(
            0.75f,
            AudioFxPolicy.storedSpeedFor(
                ContentCategory.NAAT, 0.75f, 1.5f,
            ),
        )
        assertEquals(
            1.25f,
            AudioFxPolicy.storedSpeedFor(
                ContentCategory.SONGS, 1.25f, 1.5f,
            ),
        )
    }
}
