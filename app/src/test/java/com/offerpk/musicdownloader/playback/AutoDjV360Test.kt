package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.data.ContentCategory
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pro Auto-DJ (v3.60): planner isolation + tempo math. */
class AutoDjV360Test {

    private fun track(
        id: Long,
        category: ContentCategory = ContentCategory.SONGS,
        bpm: Float? = 100f,
        energy: Float? = 0.5f,
    ) = AutoDjTrack(id, category, bpm, energy, 0.9f)

    @Test
    fun categorySourceNeverMixesSections() {
        val pool = listOf(
            track(1, ContentCategory.SONGS, 90f, 0.3f),
            track(2, ContentCategory.NAAT, 90f, 0.3f),
            track(3, ContentCategory.QAWWALI, 90f, 0.3f),
            track(4, ContentCategory.SONGS, 100f, 0.5f),
        )
        val plan = AutoDjPolicy.plan(
            pool, AutoDjSource.SONGS, AutoDjMode.LONG_DRIVE,
        )
        assertEquals(ContentCategory.SONGS, plan.category)
        assertEquals(listOf(1L, 4L), plan.tracks.map { it.id }.sorted())
        assertEquals(2, plan.excludedOtherCategory)
        assertTrue(
            plan.tracks.all { it.category == ContentCategory.SONGS },
        )
    }

    @Test
    fun mixedPlaylistKeepsDominantCategoryOnly() {
        val pool = listOf(
            track(1, ContentCategory.NAAT),
            track(2, ContentCategory.SONGS),
            track(3, ContentCategory.NAAT),
            track(4, ContentCategory.QAWWALI),
        )
        val plan = AutoDjPolicy.plan(
            pool, AutoDjSource.PLAYLIST, AutoDjMode.LATE_NIGHT,
        )
        assertEquals(ContentCategory.NAAT, plan.category)
        assertEquals(2, plan.tracks.size)
        assertEquals(2, plan.excludedOtherCategory)
    }

    @Test
    fun favouritesPoolAlsoIsolated() {
        val pool = listOf(
            track(1, ContentCategory.QAWWALI),
            track(2, ContentCategory.QAWWALI),
            track(3, ContentCategory.SONGS),
        )
        val plan = AutoDjPolicy.plan(
            pool, AutoDjSource.FAVOURITES, AutoDjMode.HIGH_ENERGY,
        )
        assertTrue(
            plan.tracks.all {
                it.category == ContentCategory.QAWWALI
            },
        )
        assertEquals(1, plan.excludedOtherCategory)
    }

    @Test
    fun longDriveRampsEnergyUpAndChillDown() {
        val pool = (1L..8L).map { id ->
            track(id, bpm = 80f + id * 5, energy = id / 10f)
        }
        val drive = AutoDjPolicy.plan(
            pool, AutoDjSource.SONGS, AutoDjMode.LONG_DRIVE,
        )
        val chill = AutoDjPolicy.plan(
            pool, AutoDjSource.SONGS, AutoDjMode.LATE_NIGHT,
        )
        assertTrue(
            (drive.tracks.first().energy ?: 0f) <
                (drive.tracks.last().energy ?: 0f),
        )
        assertTrue(
            (chill.tracks.first().energy ?: 0f) >
                (chill.tracks.last().energy ?: 0f),
        )
    }

    @Test
    fun partyStartsHot() {
        val pool = listOf(
            track(1, bpm = 80f, energy = 0.2f),
            track(2, bpm = 140f, energy = 0.95f),
            track(3, bpm = 120f, energy = 0.7f),
        )
        val plan = AutoDjPolicy.plan(
            pool, AutoDjSource.SONGS, AutoDjMode.HIGH_ENERGY,
        )
        assertEquals(2L, plan.tracks.first().id)
    }

    @Test
    fun matchCurrentStartsAtSeedAndStaysClose() {
        val pool = listOf(
            track(1, bpm = 70f, energy = 0.3f),
            track(2, bpm = 100f, energy = 0.5f),
            track(3, bpm = 104f, energy = 0.55f),
            track(4, bpm = 160f, energy = 0.9f),
        )
        val plan = AutoDjPolicy.plan(
            pool, AutoDjSource.SONGS, AutoDjMode.MATCH_CURRENT,
            seedId = 2L,
        )
        assertEquals(2L, plan.tracks.first().id)
        assertEquals(3L, plan.tracks[1].id)
    }

    @Test
    fun unknownTempoPlaysLastNeverGuessed() {
        val pool = listOf(
            track(1, bpm = null, energy = null),
            track(2, bpm = 100f, energy = 0.5f),
            track(3, bpm = 999f, energy = 0.5f),
        )
        val plan = AutoDjPolicy.plan(
            pool, AutoDjSource.SONGS, AutoDjMode.LONG_DRIVE,
        )
        assertEquals(2L, plan.tracks.first().id)
        assertEquals(2, plan.unknownTempo)
    }

    @Test
    fun mixCappedAtFiftyAndDeterministic() {
        val pool = (1L..80L).map { id ->
            track(id, bpm = 60f + id, energy = (id % 10) / 10f)
        }
        val first = AutoDjPolicy.plan(
            pool, AutoDjSource.SONGS, AutoDjMode.LONG_DRIVE,
        )
        val second = AutoDjPolicy.plan(
            pool.reversed(), AutoDjSource.SONGS,
            AutoDjMode.LONG_DRIVE,
        )
        assertEquals(50, first.tracks.size)
        assertEquals(
            first.tracks.map { it.id },
            second.tracks.map { it.id },
        )
    }

    @Test
    fun crossfadeOnlyThreeFiveEightDefaultFive() {
        assertEquals(3, AutoDjPolicy.sanitizeCrossfadeSeconds(3))
        assertEquals(5, AutoDjPolicy.sanitizeCrossfadeSeconds(5))
        assertEquals(8, AutoDjPolicy.sanitizeCrossfadeSeconds(8))
        assertEquals(5, AutoDjPolicy.sanitizeCrossfadeSeconds(4))
        assertEquals(5, AutoDjPolicy.sanitizeCrossfadeSeconds(0))
        assertEquals(
            8,
            AutoDjPolicy.crossfadeSecondsFromTag(
                AutoDjPolicy.queueTag(8),
            ),
        )
        assertNull(AutoDjPolicy.crossfadeSecondsFromTag(null))
        assertNull(AutoDjPolicy.crossfadeSecondsFromTag("library:3"))
        assertNull(AutoDjPolicy.crossfadeSecondsFromTag("autodj:4"))
    }

    @Test
    fun energyBuckets() {
        assertEquals(-1, AutoDjPolicy.energyBucket(null))
        assertEquals(0, AutoDjPolicy.energyBucket(0.2f))
        assertEquals(1, AutoDjPolicy.energyBucket(0.5f))
        assertEquals(2, AutoDjPolicy.energyBucket(0.9f))
    }

    /** Click track: decaying burst on every beat. */
    private fun clickTrack(bpm: Double, seconds: Int = 40): FloatArray {
        val sampleRate = 44_100
        val out = FloatArray(sampleRate * seconds)
        val beatSamples = (60.0 / bpm * sampleRate).toInt()
        var beat = 0
        while (beat < out.size) {
            for (i in 0 until 4_410) {
                val index = beat + i
                if (index >= out.size) break
                val t = i.toDouble() / sampleRate
                out[index] += (sin(2 * PI * 180 * t) *
                    exp(-t * 30) * 0.9).toFloat()
            }
            beat += beatSamples
        }
        return out
    }

    @Test
    fun measuresClickTrackTempo() {
        val at120 = AutoDjAnalysisMath.measure(clickTrack(120.0), 44_100)
        assertTrue("120 BPM measured", at120 != null)
        assertTrue(
            "bpm ${at120?.bpm} near 120",
            kotlin.math.abs((at120?.bpm ?: 0f) - 120f) < 6f,
        )
        val at90 = AutoDjAnalysisMath.measure(clickTrack(90.0), 44_100)
        assertTrue("90 BPM measured", at90 != null)
        assertTrue(
            "bpm ${at90?.bpm} near 90",
            kotlin.math.abs((at90?.bpm ?: 0f) - 90f) < 6f,
        )
        assertTrue((at120?.energy ?: -1f) in 0f..1f)
        assertTrue((at120?.confidence ?: -1f) in 0f..1f)
    }

    @Test
    fun silenceAndShortAudioStayUnknown() {
        assertNull(
            AutoDjAnalysisMath.measure(FloatArray(44_100 * 40), 44_100),
        )
        assertNull(
            AutoDjAnalysisMath.measure(clickTrack(120.0, 5), 44_100),
        )
    }
}
