package com.offerpk.musicdownloader.ui

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.playback.RadioStation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v3.71 UI slice: Podcast Urdu single-controller driver
 * decision, AI Downloads collapsed/show-more paging, privacy
 * auto-network gate, Tools missing search doors + landings,
 * and Radio favourite dedupe/search scope. Pure logic only;
 * categories never mix and nothing is deleted.
 */
class UiV371Test {

    // ---- Podcast Urdu driver (core 8) ----

    @Test
    fun urduStartsForNewEpisodeAndTicksWhileBound() {
        assertEquals(
            PodcastUrduDriverAction.START_AND_TICK,
            PodcastUrduDriverPolicy.decide(
                urduChosen = true,
                playingVideoId = "ep1",
                podcastStreamActive = true,
                activeVideoId = null,
            ),
        )
        assertEquals(
            PodcastUrduDriverAction.TICK,
            PodcastUrduDriverPolicy.decide(
                urduChosen = true,
                playingVideoId = "ep1",
                podcastStreamActive = true,
                activeVideoId = "ep1",
            ),
        )
        // A different episode rebinds instead of ticking stale.
        assertEquals(
            PodcastUrduDriverAction.START_AND_TICK,
            PodcastUrduDriverPolicy.decide(
                urduChosen = true,
                playingVideoId = "ep2",
                podcastStreamActive = true,
                activeVideoId = "ep1",
            ),
        )
    }

    @Test
    fun urduStopsOnLanguageChangeStopAndSongTakeover() {
        // Language back to original.
        assertEquals(
            PodcastUrduDriverAction.STOP,
            PodcastUrduDriverPolicy.decide(
                urduChosen = false,
                playingVideoId = "ep1",
                podcastStreamActive = true,
                activeVideoId = "ep1",
            ),
        )
        // Podcast stopped: no episode.
        assertEquals(
            PodcastUrduDriverAction.STOP,
            PodcastUrduDriverPolicy.decide(
                urduChosen = true,
                playingVideoId = null,
                podcastStreamActive = false,
                activeVideoId = "ep1",
            ),
        )
        // A song/preview took the player: Urdu never speaks
        // over it even while podcast state catches up.
        assertEquals(
            PodcastUrduDriverAction.STOP,
            PodcastUrduDriverPolicy.decide(
                urduChosen = true,
                playingVideoId = "ep1",
                podcastStreamActive = false,
                activeVideoId = "ep1",
            ),
        )
        // Nothing bound, nothing chosen: idle, no stop spam.
        assertEquals(
            PodcastUrduDriverAction.IDLE,
            PodcastUrduDriverPolicy.decide(
                urduChosen = false,
                playingVideoId = null,
                podcastStreamActive = false,
                activeVideoId = null,
            ),
        )
    }

    // ---- AI Downloads collapsed / show more (core 9) ----

    @Test
    fun aiDownloadsCollapsedShowsSummaryOnly() {
        assertEquals(
            0,
            AiDownloadsListPolicy.visibleCount(
                total = 37, expanded = false, showAll = false,
            ),
        )
        assertFalse(
            AiDownloadsListPolicy.hasMore(
                total = 37, expanded = false, showAll = false,
            ),
        )
    }

    @Test
    fun aiDownloadsExpandedPageThenShowAllEntries() {
        assertEquals(
            AiDownloadsListPolicy.PAGE_SIZE,
            AiDownloadsListPolicy.visibleCount(
                total = 37, expanded = true, showAll = false,
            ),
        )
        assertTrue(
            AiDownloadsListPolicy.hasMore(
                total = 37, expanded = true, showAll = false,
            ),
        )
        assertEquals(
            37 - AiDownloadsListPolicy.PAGE_SIZE,
            AiDownloadsListPolicy.hiddenCount(
                total = 37, expanded = true, showAll = false,
            ),
        )
        // Show more reveals every entry — no cap.
        assertEquals(
            37,
            AiDownloadsListPolicy.visibleCount(
                total = 37, expanded = true, showAll = true,
            ),
        )
        assertFalse(
            AiDownloadsListPolicy.hasMore(
                total = 37, expanded = true, showAll = true,
            ),
        )
        // Small lists show whole, with no dead Show more.
        assertEquals(
            3,
            AiDownloadsListPolicy.visibleCount(
                total = 3, expanded = true, showAll = false,
            ),
        )
        assertFalse(
            AiDownloadsListPolicy.hasMore(
                total = 3, expanded = true, showAll = false,
            ),
        )
        assertEquals(
            0,
            AiDownloadsListPolicy.visibleCount(
                total = 0, expanded = true, showAll = true,
            ),
        )
    }

    // ---- Privacy auto-network gate (core 10) ----

    @Test
    fun autoNetworkNeedsSwitchAndWifiGate() {
        assertTrue(
            AiAutoNetworkPolicy.mayAutoNetwork(
                enabled = true, wifiOnly = true, unmetered = true,
            ),
        )
        // Wi-Fi gate holds auto fetch on mobile data.
        assertFalse(
            AiAutoNetworkPolicy.mayAutoNetwork(
                enabled = true, wifiOnly = true, unmetered = false,
            ),
        )
        // Gate off: auto fetch may use mobile data.
        assertTrue(
            AiAutoNetworkPolicy.mayAutoNetwork(
                enabled = true, wifiOnly = false, unmetered = false,
            ),
        )
        // Feature switch off wins over everything.
        assertFalse(
            AiAutoNetworkPolicy.mayAutoNetwork(
                enabled = false, wifiOnly = false, unmetered = true,
            ),
        )
        // Defaults: auto on, Wi-Fi gate on (daily-songs parity).
        assertTrue(AiPrivacySettings.DEFAULT_PODCAST_AI_AUTO_NETWORK)
        assertTrue(AiPrivacySettings.DEFAULT_AI_INDEX_AUTO_NETWORK)
        assertTrue(AiPrivacySettings.DEFAULT_AI_AUTO_NETWORK_WIFI_ONLY)
    }

    // ---- Tools missing doors + landings (enhancement) ----

    @Test
    fun toolsSearchFindsNaatQawwaliFavouritesPlaylists8dPodcast() {
        fun ids(query: String) =
            ToolsCatalog.search(query).map { it.id }
        assertTrue("naat" in ids("naat"))
        assertTrue("naat" in ids("نعت"))
        assertTrue("qawwali" in ids("qawwali"))
        assertTrue("qawwali" in ids("قوالی"))
        assertTrue("favourites" in ids("favourites"))
        assertTrue("favourites" in ids("pasandeeda"))
        assertTrue("playlists" in ids("playlists"))
        assertTrue("playlists" in ids("playlist"))
        assertTrue("8d" in ids("8d"))
        assertTrue("8d" in ids("8D bass"))
        assertTrue("podcast" in ids("podcast"))
        // Plain Podcast and Podcast Urdu are separate doors:
        // plain never forces the Urdu language.
        val podcast = ToolsCatalog.entries.first { it.id == "podcast" }
        assertEquals(
            ToolsDestination.PODCAST_PLAIN, podcast.destination,
        )
        val urdu = ToolsCatalog.entries
            .first { it.id == "podcast_urdu" }
        assertEquals(ToolsDestination.PODCAST_TAB, urdu.destination)
    }

    @Test
    fun toolsLandingsKeepCategoriesIsolated() {
        val naat = AiNavRouting.sectionLanding(ContentCategory.NAAT)
        assertEquals(ContentCategory.NAAT, naat.section)
        assertEquals("ALL", naat.filterName)
        val qawwali =
            AiNavRouting.sectionLanding(ContentCategory.QAWWALI)
        assertEquals(ContentCategory.QAWWALI, qawwali.section)
        assertEquals("ALL", qawwali.filterName)
        // Favourites/playlists keep the open section.
        assertNull(AiNavRouting.favouritesLanding().section)
        assertEquals(
            "FAVOURITES", AiNavRouting.favouritesLanding().filterName,
        )
        assertNull(AiNavRouting.playlistsLanding().section)
        assertEquals(
            "LIBRARIES", AiNavRouting.playlistsLanding().filterName,
        )
    }

    // ---- Radio favourite dedupe / search scope ----

    private fun station(
        uuid: String,
        name: String,
        url: String,
        country: String = "Pakistan",
        tags: String = "urdu",
        language: String = "urdu",
    ) = RadioStation(
        uuid = uuid, name = name, country = country, tags = tags,
        language = language, streamUrl = url, favicon = null,
        bitrate = 128, codec = "MP3", votes = 0,
    )

    @Test
    fun radioDedupeByUuidAndByStreamUrl() {
        val a = station("u1", "FM A", "https://x/a")
        val aAgain = station("u1", "FM A copy", "https://x/a2")
        val aNewUuid = station("u9", "FM A relisted", "https://x/a")
        val b = station("u2", "FM B", "https://x/b")
        assertEquals(
            listOf(a, b),
            RadioListLogic.dedupe(listOf(a, aAgain, aNewUuid, b)),
        )
    }

    @Test
    fun radioToggleNeverDuplicatesAndRemovesEveryCopy() {
        val a = station("u1", "FM A", "https://x/a")
        val aNewUuid = station("u9", "FM A relisted", "https://x/a")
        var favourites = RadioListLogic.toggleFavourite(
            emptyList(), a,
        )
        assertEquals(listOf(a), favourites)
        // Same stream under a new uuid is the same favourite:
        // toggling removes it instead of adding a second copy.
        assertTrue(RadioListLogic.isFavourite(favourites, aNewUuid))
        favourites = RadioListLogic.toggleFavourite(
            favourites, aNewUuid,
        )
        assertTrue(favourites.isEmpty())
    }

    @Test
    fun radioFavouritesFollowAppliedSearchScope() {
        val urdu = station("u1", "Urdu FM", "https://x/a")
        val jazz = station(
            "u2", "Jazz Cafe", "https://x/b",
            country = "France", tags = "jazz", language = "french",
        )
        val favourites = listOf(urdu, jazz)
        assertEquals(
            favourites,
            RadioListLogic.visibleFavourites(favourites, ""),
        )
        assertEquals(
            listOf(urdu),
            RadioListLogic.visibleFavourites(favourites, "urdu"),
        )
        assertEquals(
            listOf(jazz),
            RadioListLogic.visibleFavourites(favourites, "jazz"),
        )
        assertTrue(
            RadioListLogic.visibleFavourites(favourites, "sports")
                .isEmpty(),
        )
    }

    @Test
    fun radioResultsNeverRepeatShownFavourites() {
        val fav = station("u1", "Urdu FM", "https://x/a")
        val favRelisted = station("u9", "Urdu FM", "https://x/a")
        val other = station("u2", "News FM", "https://x/b")
        assertEquals(
            listOf(other),
            RadioListLogic.visibleStations(
                listOf(favRelisted, other, other), listOf(fav),
            ),
        )
        // A favourite outside the search scope is not shown
        // above, so its result row may show below.
        assertEquals(
            listOf(favRelisted),
            RadioListLogic.visibleStations(
                listOf(favRelisted), emptyList(),
            ),
        )
    }
}
