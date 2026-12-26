package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.ai.AiSongsPolicy
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.ui.toAutoDjTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v3.72 slice C: AutoDJ stale analysis ignored + marked for
 * re-measure (never deleted), Car Mode touch targets, legacy
 * playlist listening weight, read-only cache diagnostic.
 */
class AutoDjFreshnessV372Test {

    private val now = 1_800_000_000_000L
    private val day = 24L * 60 * 60 * 1000

    private fun song(
        id: Long,
        category: String = "SONGS",
        bpm: Float? = null,
        energy: Float? = null,
        analyzedAt: Long? = null,
        plays: Int = 0,
        favourite: Boolean = false,
    ) = Song(
        id = id,
        videoId = "v$id",
        title = "Song $id",
        uploader = "Artist",
        durationSec = 240,
        filePath = "/tmp/v$id.mp3",
        thumbnailPath = null,
        category = category,
        playCount = plays,
        isFavourite = favourite,
        djBpm = bpm,
        djEnergy = energy,
        djConfidence = 0.9f,
        djAnalyzedAt = analyzedAt,
    )

    @Test
    fun `fresh measurement speaks stale and legacy do not`() {
        assertEquals(
            AutoDjFreshness.State.FRESH,
            AutoDjFreshness.classify(120f, now - day, now),
        )
        assertEquals(
            AutoDjFreshness.State.STALE,
            AutoDjFreshness.classify(120f, now - 31 * day, now),
        )
        // Legacy row: measured once, no timestamp = unknown
        // age, stale — never fresh by default.
        assertEquals(
            AutoDjFreshness.State.STALE,
            AutoDjFreshness.classify(120f, null, now),
        )
        assertEquals(
            AutoDjFreshness.State.STALE,
            AutoDjFreshness.classify(120f, 0L, now),
        )
        assertEquals(
            AutoDjFreshness.State.UNKNOWN,
            AutoDjFreshness.classify(null, now, now),
        )
        assertEquals(
            AutoDjFreshness.State.UNKNOWN,
            AutoDjFreshness.classify(Float.NaN, now, now),
        )
        // Exactly 30 days is still fresh; a day past is stale.
        assertTrue(
            AutoDjFreshness.isFresh(120f, now - 30 * day, now),
        )
        assertFalse(
            AutoDjFreshness.isFresh(120f, now - 30 * day - 1, now),
        )
    }

    @Test
    fun `future timestamp within skew fresh far future stale`() {
        assertTrue(
            AutoDjFreshness.isFresh(120f, now + day / 2, now),
        )
        assertFalse(
            AutoDjFreshness.isFresh(120f, now + 7 * day, now),
        )
    }

    @Test
    fun `stale track reads unknown in planner fresh stays known`() {
        val fresh = song(1, bpm = 120f, energy = 0.8f, analyzedAt = now - day)
        val stale = song(2, bpm = 90f, energy = 0.2f, analyzedAt = now - 60 * day)
        val legacy = song(3, bpm = 100f, energy = 0.5f, analyzedAt = null)
        assertTrue(fresh.toAutoDjTrack(now)!!.known)
        val staleTrack = stale.toAutoDjTrack(now)!!
        assertFalse(staleTrack.known)
        assertNull(staleTrack.bpm)
        assertNull(staleTrack.energy)
        assertNull(staleTrack.confidence)
        assertFalse(legacy.toAutoDjTrack(now)!!.known)
        // Planner still includes stale tracks (unknown tempo,
        // end of mix) — ignored analysis, never dropped song.
        val plan = AutoDjPolicy.plan(
            listOf(fresh, stale, legacy)
                .mapNotNull { it.toAutoDjTrack(now) },
            AutoDjSource.SONGS, AutoDjMode.LONG_DRIVE,
        )
        assertEquals(3, plan.tracks.size)
        assertEquals(1, plan.knownTempo)
        assertEquals(2, plan.unknownTempo)
        assertEquals(1L, plan.tracks.first().id)
    }

    @Test
    fun `freshness counts are honest`() {
        val counts = AutoDjFreshness.counts(
            listOf(
                120f to now - day,
                90f to now - 90 * day,
                100f to null,
                null to null,
                Float.NaN to now,
            ),
            now,
        )
        assertEquals(1, counts.fresh)
        assertEquals(2, counts.stale)
        assertEquals(2, counts.unknown)
        assertEquals(5, counts.total)
    }

    @Test
    fun `car targets all meet the 72dp floor`() {
        assertTrue(CarControlSizes.MIN_TOUCH_DP >= 72)
        assertTrue(
            CarControlSizes.SECTION_TAB_HEIGHT_DP >=
                CarControlSizes.MIN_TOUCH_DP,
        )
        assertTrue(
            CarControlSizes.LIST_TAB_HEIGHT_DP >=
                CarControlSizes.MIN_TOUCH_DP,
        )
        assertTrue(
            CarControlSizes.TRACK_ROW_MIN_HEIGHT_DP >=
                CarControlSizes.MIN_TOUCH_DP,
        )
        assertTrue(
            CarControlSizes.TRANSPORT_BUTTON_DP >=
                CarControlSizes.MIN_TOUCH_DP,
        )
        assertTrue(
            CarControlSizes.PLAY_BUTTON_DP >=
                CarControlSizes.MIN_TOUCH_DP,
        )
    }

    @Test
    fun `legacy playlist baseline only for history-less tracks`() {
        val legacy = song(1)
        assertEquals(
            4.0,
            AiSongsPolicy.legacyPlaylistBaseline(
                legacy, listOf("Drive"),
            ),
            0.001,
        )
        // Duplicates and blanks do not inflate; cap holds.
        assertEquals(
            8.0,
            AiSongsPolicy.legacyPlaylistBaseline(
                legacy, listOf("Drive", "Drive", " ", "Night"),
            ),
            0.001,
        )
        assertEquals(
            12.0,
            AiSongsPolicy.legacyPlaylistBaseline(
                legacy, listOf("A", "B", "C", "D", "E"),
            ),
            0.001,
        )
        // Played / favourite already speak: no double count.
        assertEquals(
            0.0,
            AiSongsPolicy.legacyPlaylistBaseline(
                song(2, plays = 3), listOf("Drive"),
            ),
            0.001,
        )
        assertEquals(
            0.0,
            AiSongsPolicy.legacyPlaylistBaseline(
                song(3, favourite = true), listOf("Drive"),
            ),
            0.001,
        )
        assertEquals(
            0.0,
            AiSongsPolicy.legacyPlaylistBaseline(
                legacy, emptyList(),
            ),
            0.001,
        )
    }

    @Test
    fun `legacy playlist category is not starved in allocation`() {
        // Songs: played history. Naat: only a legacy playlist,
        // zero plays. Before v3.72 Naat weight was 1/track and
        // allocation could give it nothing.
        val songs = listOf(
            song(1, "SONGS", plays = 2),
            song(2, "NAAT"),
            song(3, "NAAT"),
            song(4, "NAAT"),
        )
        val playlists = mapOf(
            2L to listOf("Mehfil"),
            3L to listOf("Mehfil"),
            4L to listOf("Mehfil"),
        )
        val profiles = AiSongsPolicy.profiles(
            songs, emptyList(), emptyList(), playlists, now,
        )
        val naat = profiles.first {
            it.category == ContentCategory.NAAT
        }
        // 3 tracks x (1 base + 4 baseline).
        assertEquals(15.0, naat.weight, 0.001)
        val allocation = AiSongsPolicy.allocation(profiles)
        assertEquals(5, allocation.values.sum())
        assertTrue((allocation[ContentCategory.NAAT] ?: 0) >= 1)
        // No evidence, no invention: Qawwali stays zero.
        assertEquals(0, allocation[ContentCategory.QAWWALI] ?: 0)
    }

    @Test
    fun `stale analysis does not teach taste mood`() {
        val staleHot = song(
            1, bpm = 140f, energy = 0.9f,
            analyzedAt = now - 90 * day, plays = 5,
        )
        val freshHot = song(
            2, bpm = 140f, energy = 0.9f,
            analyzedAt = now - day, plays = 5,
        )
        val staleProfile = AiSongsPolicy.profiles(
            listOf(staleHot), emptyList(), emptyList(),
            emptyMap(), now,
        ).first { it.category == ContentCategory.SONGS }
        assertTrue(
            staleProfile.moods.none { it.first == "party" },
        )
        val freshProfile = AiSongsPolicy.profiles(
            listOf(freshHot), emptyList(), emptyList(),
            emptyMap(), now,
        ).first { it.category == ContentCategory.SONGS }
        assertTrue(
            freshProfile.moods.any { it.first == "party" },
        )
    }

    @Test
    fun `cache health is read-only arithmetic`() {
        val half = CacheHealthPolicy.health(128, 256)
        assertEquals(50, half.percentOfLimit)
        assertFalse(half.overLimit)
        assertEquals(128L, half.headroomBytes)
        val over = CacheHealthPolicy.health(512, 256)
        assertEquals(200, over.percentOfLimit)
        assertTrue(over.overLimit)
        assertEquals(0L, over.headroomBytes)
        val unknown = CacheHealthPolicy.health(100, 0)
        assertNull(unknown.percentOfLimit)
        assertFalse(unknown.overLimit)
        val negative = CacheHealthPolicy.health(-5, -1)
        assertEquals(0L, negative.cacheBytes)
        assertNull(negative.percentOfLimit)
        // Corrupt huge cache cannot overflow the readout.
        val huge = CacheHealthPolicy.health(Long.MAX_VALUE / 2, 1)
        assertEquals(999, huge.percentOfLimit)
    }
}
