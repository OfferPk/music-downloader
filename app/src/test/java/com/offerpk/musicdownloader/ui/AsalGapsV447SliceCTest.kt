package com.offerpk.musicdownloader.ui

import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.playback.AutoDjMode
import com.offerpk.musicdownloader.playback.AutoDjPolicy
import com.offerpk.musicdownloader.playback.AutoDjSource
import com.offerpk.musicdownloader.playback.AutoDjTrack
import com.offerpk.musicdownloader.playback.EXTRA_PODCAST_CATEGORY
import com.offerpk.musicdownloader.playback.PodcastCategoryExtra
import com.offerpk.musicdownloader.widget.NowPlayingWidgetPolicy
import com.offerpk.musicdownloader.widget.WidgetCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.47 slice C (UI / Urdu / widget / AutoDJ):
 * classify status truth, Khudkaar path helpers,
 * podcast field label guards, large-font widget face
 * and the outside-pool AutoDJ seed. Categories never
 * mix and unknown never reads as Songs.
 */
class AsalGapsV447SliceCTest {

    // ---- Core 6: every failure its own sentence ----

    @Test
    fun classifyFailureNamesMapToOwnKinds() {
        assertEquals(
            ClassifyFailureKind.NO_KEY,
            classifyFailureKind("NO_KEY"),
        )
        assertEquals(
            ClassifyFailureKind.INVALID_KEY,
            classifyFailureKind("INVALID_KEY"),
        )
        assertEquals(
            ClassifyFailureKind.RATE_LIMITED,
            classifyFailureKind("RATE_LIMITED"),
        )
        assertEquals(
            ClassifyFailureKind.WAITING_WIFI,
            classifyFailureKind("WAITING_WIFI"),
        )
        assertEquals(
            ClassifyFailureKind.AUTO_OFF,
            classifyFailureKind("AUTO_OFF"),
        )
        assertEquals(
            ClassifyFailureKind.MODEL_NOT_FOUND,
            classifyFailureKind("MODEL_NOT_FOUND"),
        )
        assertEquals(
            ClassifyFailureKind.BAD_ANSWER,
            classifyFailureKind("BAD_ANSWER"),
        )
        assertEquals(
            ClassifyFailureKind.NETWORK,
            classifyFailureKind("NETWORK"),
        )
        assertEquals(
            ClassifyFailureKind.NOTHING_LEFT,
            classifyFailureKind("NOTHING_LEFT"),
        )
        // A future/unknown value never crashes the UI
        // and never borrows another failure's sentence.
        assertEquals(
            ClassifyFailureKind.UNKNOWN,
            classifyFailureKind("SOMETHING_NEW"),
        )
        assertEquals(
            ClassifyFailureKind.UNKNOWN,
            classifyFailureKind(""),
        )
    }

    @Test
    fun classifyFailureSentencesAreAllDistinct() {
        val resources = ClassifyFailureKind.entries
            .map { classifyFailureMessageRes(it) }
        assertEquals(resources.size, resources.toSet().size)
        // The new failures speak through the rescued
        // v446b strings, not a generic line.
        assertEquals(
            R.string.v446b_classify_failed_invalid_key,
            classifyFailureMessageRes(
                ClassifyFailureKind.INVALID_KEY,
            ),
        )
        assertEquals(
            R.string.v446b_classify_failed_rate_limited,
            classifyFailureMessageRes(
                ClassifyFailureKind.RATE_LIMITED,
            ),
        )
        assertEquals(
            R.string.v446b_classify_failed_waiting_wifi,
            classifyFailureMessageRes(
                ClassifyFailureKind.WAITING_WIFI,
            ),
        )
        assertEquals(
            R.string.v446b_classify_failed_auto_off,
            classifyFailureMessageRes(
                ClassifyFailureKind.AUTO_OFF,
            ),
        )
        assertEquals(
            R.string.v446b_classify_nothing_left,
            classifyFailureMessageRes(
                ClassifyFailureKind.NOTHING_LEFT,
            ),
        )
    }

    @Test
    fun keyFailuresOfferSettingsPausesAreInfo() {
        assertTrue(
            classifyFailureNeedsSettings(
                ClassifyFailureKind.NO_KEY,
            ),
        )
        assertTrue(
            classifyFailureNeedsSettings(
                ClassifyFailureKind.INVALID_KEY,
            ),
        )
        assertFalse(
            classifyFailureNeedsSettings(
                ClassifyFailureKind.NETWORK,
            ),
        )
        assertTrue(
            classifyFailureIsInfo(
                ClassifyFailureKind.NOTHING_LEFT,
            ),
        )
        assertTrue(
            classifyFailureIsInfo(
                ClassifyFailureKind.WAITING_WIFI,
            ),
        )
        assertTrue(
            classifyFailureIsInfo(
                ClassifyFailureKind.AUTO_OFF,
            ),
        )
        assertFalse(
            classifyFailureIsInfo(
                ClassifyFailureKind.INVALID_KEY,
            ),
        )
    }

    // ---- Core 8: podcast field extra, strict guard ----

    @Test
    fun podcastCategoryExtraAcceptsOnlySixFields() {
        for (field in PodcastCategoryExtra.KNOWN) {
            assertEquals(
                field, PodcastCategoryExtra.sanitize(field),
            )
            assertEquals(
                field,
                PodcastCategoryExtra.sanitize(
                    " " + field.lowercase() + " ",
                ),
            )
        }
        // A library section can never ride this key.
        assertNull(PodcastCategoryExtra.sanitize("SONGS"))
        assertNull(PodcastCategoryExtra.sanitize("NAAT"))
        assertNull(PodcastCategoryExtra.sanitize("QAWWALI"))
        assertNull(PodcastCategoryExtra.sanitize(""))
        assertNull(PodcastCategoryExtra.sanitize(null))
        assertNull(PodcastCategoryExtra.sanitize("SPORTS"))
        assertEquals(
            "podcast_category", EXTRA_PODCAST_CATEGORY,
        )
        assertNotEquals("category", EXTRA_PODCAST_CATEGORY)
    }

    @Test
    fun widgetPodcastFieldOnlyOnProvenPodcast() {
        assertEquals(
            "ISP",
            NowPlayingWidgetPolicy.podcastCategoryFor(
                WidgetCategory.PODCAST, "isp",
            ),
        )
        assertNull(
            NowPlayingWidgetPolicy.podcastCategoryFor(
                WidgetCategory.PODCAST, "SONGS",
            ),
        )
        assertNull(
            NowPlayingWidgetPolicy.podcastCategoryFor(
                WidgetCategory.PODCAST, null,
            ),
        )
        // A library track carrying the extra is ignored.
        assertNull(
            NowPlayingWidgetPolicy.podcastCategoryFor(
                WidgetCategory.SONGS, "ISP",
            ),
        )
        assertNull(
            NowPlayingWidgetPolicy.podcastCategoryFor(
                WidgetCategory.UNKNOWN, "ISP",
            ),
        )
    }

    @Test
    fun widgetStateCarriesPodcastField() {
        val state = NowPlayingWidgetPolicy.stateFor(
            mediaId = "podcast:abc12345678",
            title = "Fiber bill talk",
            artist = "Show",
            categoryExtra = "PODCAST",
            isPlaying = true,
            hasNext = false,
            hasPrevious = false,
            artworkUri = null,
            queueSize = 1,
            playerIdle = false,
            podcastCategoryExtra = "ISP",
        )
        assertEquals(WidgetCategory.PODCAST, state?.category)
        assertEquals("ISP", state?.podcastCategory)
        // Without the extra the pill is plain Podcast.
        val plain = NowPlayingWidgetPolicy.stateFor(
            mediaId = "podcast:abc12345678",
            title = "Fiber bill talk",
            artist = "Show",
            categoryExtra = "PODCAST",
            isPlaying = true,
            hasNext = false,
            hasPrevious = false,
            artworkUri = null,
            queueSize = 1,
            playerIdle = false,
        )
        assertNull(plain?.podcastCategory)
    }

    // ---- Enh3: large-font widget face ----

    @Test
    fun largeFontDropsPillThenArtistSummaryStays() {
        assertTrue(NowPlayingWidgetPolicy.showCategoryPill(1f))
        assertTrue(
            NowPlayingWidgetPolicy.showCategoryPill(1.29f),
        )
        assertFalse(
            NowPlayingWidgetPolicy.showCategoryPill(1.3f),
        )
        assertFalse(
            NowPlayingWidgetPolicy.showCategoryPill(2f),
        )
        assertTrue(NowPlayingWidgetPolicy.showArtist(1.3f))
        assertFalse(NowPlayingWidgetPolicy.showArtist(1.6f))
        // A broken scale reads as normal, never blank.
        assertTrue(
            NowPlayingWidgetPolicy.showCategoryPill(Float.NaN),
        )
        assertTrue(
            NowPlayingWidgetPolicy.showArtist(Float.NaN),
        )
    }

    @Test
    fun tallerWidgetEarnsSecondTitleLine() {
        assertEquals(
            1, NowPlayingWidgetPolicy.titleMaxLines(0),
        )
        assertEquals(
            1, NowPlayingWidgetPolicy.titleMaxLines(72),
        )
        assertEquals(
            2, NowPlayingWidgetPolicy.titleMaxLines(110),
        )
        assertEquals(
            2, NowPlayingWidgetPolicy.titleMaxLines(180),
        )
    }

    // ---- Enh5: AutoDJ seed outside the pool ----

    private fun track(
        id: Long,
        category: ContentCategory,
        bpm: Float? = null,
        energy: Float? = null,
    ) = AutoDjTrack(
        id = id, category = category, bpm = bpm,
        energy = energy, artist = "artist$id",
    )

    @Test
    fun outsidePoolSeedCategoryBeatsDominant() {
        // Favourites pool is mostly Songs, but a Naat is
        // playing outside the pool: the mix stays Naat.
        val pool = listOf(
            track(1, ContentCategory.SONGS, 100f),
            track(2, ContentCategory.SONGS, 102f),
            track(3, ContentCategory.SONGS, 104f),
            track(4, ContentCategory.NAAT, 80f),
            track(5, ContentCategory.NAAT, 82f),
        )
        val plan = AutoDjPolicy.plan(
            pool = pool,
            source = AutoDjSource.FAVOURITES,
            mode = AutoDjMode.MATCH_CURRENT,
            seedId = 99L,
            seedCategory = ContentCategory.NAAT,
            seedBpm = 81f,
        )
        assertEquals(ContentCategory.NAAT, plan.category)
        assertTrue(
            plan.tracks.all {
                it.category == ContentCategory.NAAT
            },
        )
        assertEquals(3, plan.excludedOtherCategory)
    }

    @Test
    fun sectionSourceStaysAboveSeed() {
        // The Songs chip wins even while a Naat plays:
        // the explicit section source is never
        // overridden by the seed.
        val pool = listOf(
            track(1, ContentCategory.SONGS, 100f),
            track(2, ContentCategory.NAAT, 80f),
        )
        val plan = AutoDjPolicy.plan(
            pool = pool,
            source = AutoDjSource.SONGS,
            mode = AutoDjMode.MATCH_CURRENT,
            seedId = 99L,
            seedCategory = ContentCategory.NAAT,
            seedBpm = 80f,
        )
        assertEquals(ContentCategory.SONGS, plan.category)
        assertEquals(listOf(1L), plan.tracks.map { it.id })
    }

    @Test
    fun matchCurrentRemembersOutsidePoolSeedTempo() {
        val pool = listOf(
            track(1, ContentCategory.SONGS, 70f, 0.3f),
            track(2, ContentCategory.SONGS, 120f, 0.6f),
            track(3, ContentCategory.SONGS, 121f, 0.6f),
            track(4, ContentCategory.SONGS, 170f, 0.9f),
        )
        val plan = AutoDjPolicy.plan(
            pool = pool,
            source = AutoDjSource.SONGS,
            mode = AutoDjMode.MATCH_CURRENT,
            seedId = 99L,
            seedCategory = ContentCategory.SONGS,
            seedBpm = 120f,
            seedEnergy = 0.6f,
        )
        // Opener is the track at the seed tempo, not the
        // old deterministic smallest id.
        assertEquals(2L, plan.tracks.first().id)
    }

    @Test
    fun unknownSeedTempoIsNeverGuessed() {
        val pool = listOf(
            track(5, ContentCategory.SONGS, 120f),
            track(3, ContentCategory.SONGS, 90f),
        )
        // No seed tempo: deterministic opener as before.
        val plan = AutoDjPolicy.plan(
            pool = pool,
            source = AutoDjSource.SONGS,
            mode = AutoDjMode.MATCH_CURRENT,
            seedId = 99L,
        )
        assertEquals(3L, plan.tracks.first().id)
        assertNull(
            AutoDjPolicy.closestToSeed(pool, null, null),
        )
        assertNull(
            AutoDjPolicy.closestToSeed(pool, 300f, null),
        )
        assertNull(
            AutoDjPolicy.closestToSeed(pool, Float.NaN, null),
        )
    }

    @Test
    fun unknownSeedNeverBecomesSongsByItself() {
        // A Naat-only favourites pool with an unknown
        // seed (null category) stays Naat by dominance;
        // nothing invents a Songs mix.
        val pool = listOf(
            track(1, ContentCategory.NAAT, 80f),
            track(2, ContentCategory.NAAT, 82f),
        )
        val plan = AutoDjPolicy.plan(
            pool = pool,
            source = AutoDjSource.FAVOURITES,
            mode = AutoDjMode.MATCH_CURRENT,
            seedId = 99L,
            seedCategory = null,
        )
        assertEquals(ContentCategory.NAAT, plan.category)
        assertTrue(plan.tracks.isNotEmpty())
    }
}
