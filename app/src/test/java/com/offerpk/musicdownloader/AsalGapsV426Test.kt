package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiCategoryProfile
import com.offerpk.musicdownloader.ai.AiGeminiIdeasPolicy
import com.offerpk.musicdownloader.ai.AiRecordEvent
import com.offerpk.musicdownloader.ai.AiRecordPolicy
import com.offerpk.musicdownloader.ai.AiSongsPolicy
import com.offerpk.musicdownloader.ai.PodcastAiPolicy
import com.offerpk.musicdownloader.data.BackupPrivacyMerge
import com.offerpk.musicdownloader.data.BackupSettings
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.ContentCategoryClassifier
import com.offerpk.musicdownloader.data.Default100Catalog
import com.offerpk.musicdownloader.data.Default100Policy
import com.offerpk.musicdownloader.data.SmartPlaylist
import com.offerpk.musicdownloader.data.SmartPlaylistRuleSet
import com.offerpk.musicdownloader.data.SmartPlaylistRules
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.data.effectiveBackupSettings
import com.offerpk.musicdownloader.download.CookiePlatform
import com.offerpk.musicdownloader.download.CookieStore
import com.offerpk.musicdownloader.playback.RadioBrowser
import com.offerpk.musicdownloader.playback.RadioBrowseQuery
import com.offerpk.musicdownloader.playback.RadioCategory
import com.offerpk.musicdownloader.playback.RadioStation
import com.offerpk.musicdownloader.search.RecentSearches
import com.offerpk.musicdownloader.search.SavedSearch
import com.offerpk.musicdownloader.search.SavedSearchKind
import com.offerpk.musicdownloader.search.SavedSearchPlanner
import com.offerpk.musicdownloader.ui.LibraryBackAction
import com.offerpk.musicdownloader.ui.LibraryBackPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** v4.26 asal gaps: Core 10 + 5 enhancements. */
class AsalGapsV426Test {

    @Test fun classifierUrduWordBoundary() {
        assertEquals(
            ContentCategory.SONGS,
            ContentCategoryClassifier.classify("محمد گانا"),
        )
        assertEquals(
            null,
            ContentCategoryClassifier.classifyForAi(
                "احمد", "احمد",
            ),
        )
        assertEquals(
            ContentCategory.NAAT,
            ContentCategoryClassifier.classify("حمد شریف"),
        )
        assertEquals(
            ContentCategory.NAAT,
            ContentCategoryClassifier.classify("محمد نعت"),
        )
        assertEquals(
            ContentCategory.QAWWALI,
            ContentCategoryClassifier.classify("قوالی"),
        )
        assertEquals(
            ContentCategory.NAAT,
            ContentCategoryClassifier.classify("نعتوں"),
        )
    }

    @Test fun aliasTombstoneFingerprintOwned() {
        val stone = AiGeminiIdeasPolicy.tombstoneFor(
            "Dil Mohabbat", "Atif", 240,
            ContentCategory.SONGS,
        )
        assertTrue(
            AiGeminiIdeasPolicy.isTombstoned(
                "دل محبت", "Atif", 241,
                listOf(stone), ContentCategory.SONGS,
            ),
        )
        assertFalse(
            AiGeminiIdeasPolicy.isTombstoned(
                "دلبر محبت", "Atif", 240,
                listOf(stone), ContentCategory.SONGS,
            ),
        )
        assertTrue(
            AiGeminiIdeasPolicy.sameFingerprint(
                "Dil Mohabbat", "Atif", 240,
                "دل محبت", "Atif", 242,
            ),
        )
        assertTrue(
            AiGeminiIdeasPolicy.sameOwnedVariant(
                "Dil Mohabbat", "Atif", 240,
                "دل محبت Live", "Atif", 260,
            ),
        )
        // Category guard still separates sections.
        assertFalse(
            AiGeminiIdeasPolicy.isTombstoned(
                "دل محبت", "Atif", 240,
                listOf(stone), ContentCategory.NAAT,
            ),
        )
    }

    @Test fun owedFromStatusMigration() {
        assertEquals(1, AiSongsPolicy.owedFromStatus("partial_4_of_5"))
        assertEquals(3, AiSongsPolicy.owedFromStatus("partial_2_of_5"))
        assertEquals(0, AiSongsPolicy.owedFromStatus("added_5_SONGS"))
        assertEquals(0, AiSongsPolicy.owedFromStatus("partial_0_of_5"))
        assertEquals(0, AiSongsPolicy.owedFromStatus("off"))
        assertEquals(
            5,
            AiSongsPolicy.partialTopUpRemaining("added_5"),
        )
    }

    private fun profile(
        category: ContentCategory,
        weight: Double,
    ) = AiCategoryProfile(
        category, weight, emptyList(), emptyList(),
    )

    @Test fun allocationSmallCategoryNotStarved() {
        val profiles = listOf(
            profile(ContentCategory.SONGS, 90.0),
            profile(ContentCategory.NAAT, 10.0),
        )
        val epoch0 = AiSongsPolicy.allocation(profiles, 5, 0)
        val epoch1 = AiSongsPolicy.allocation(profiles, 5, 1)
        assertEquals(5, epoch0.values.sum())
        assertEquals(5, epoch1.values.sum())
        assertTrue((epoch1[ContentCategory.NAAT] ?: 0) >= 1)
        // Zero-weight section never invents taste.
        val songsOnly = AiSongsPolicy.allocation(
            listOf(profile(ContentCategory.SONGS, 10.0)),
            5, 3,
        )
        assertEquals(
            mapOf(ContentCategory.SONGS to 5), songsOnly,
        )
    }

    private fun song(playCount: Int, favourite: Boolean = false) =
        Song(
            id = 1, videoId = "v1", title = "Dil Mohabbat",
            uploader = "Atif", durationSec = 240,
            filePath = "/tmp/1.mp3", thumbnailPath = null,
            isFavourite = favourite, category = "SONGS",
            playCount = playCount,
        )

    @Test fun tasteDiminishingReturns() {
        val one = AiSongsPolicy.songWeight(song(1))
        val hundred = AiSongsPolicy.songWeight(song(100))
        assertTrue(hundred > one)
        assertTrue(hundred < 30.0)
        val loved = AiRecordPolicy.signalWeight(
            AiRecordEvent(videoId = "v", fullPlays = 100),
        )
        assertTrue(loved > 0.0 && loved < 40.0)
        val skipped = AiRecordPolicy.signalWeight(
            AiRecordEvent(videoId = "v", skips = 100),
        )
        assertTrue(skipped < 0.0 && skipped > -30.0)
        // Title words canonicalise Roman/Urdu.
        val profiles = AiSongsPolicy.profiles(
            listOf(song(3, favourite = true)), emptyList(),
        )
        val words = profiles.first {
            it.category == ContentCategory.SONGS
        }.titleWords.map { it.first }
        assertTrue("دل" in words)
        assertTrue("محبت" in words)
    }

    @Test fun podcastUrduVocabulary() {
        assertTrue(
            PodcastAiPolicy.hasPodcastEvidence(
                "بیان خطبہ", "Channel",
            ),
        )
        assertFalse(
            PodcastAiPolicy.hasPodcastEvidence(
                "مدرسہ", "Channel",
            ),
        )
        assertTrue(
            "islamic talk" in PodcastAiPolicy.topicsIn(
                "سیرت اور قرآن کا درس",
            ),
        )
        assertTrue(
            "true crime" in PodcastAiPolicy.topicsIn(
                "قتل اور جرم کی کہانی",
            ),
        )
        assertTrue(
            PodcastAiPolicy.passesPodcastGate(
                "بیان", "مفتی صاحب", 1800,
            ),
        )
    }

    private fun station(tags: String, language: String = "") =
        RadioStation(
            uuid = "u", name = "FM", country = "",
            tags = tags, language = language,
            streamUrl = "https://x", favicon = null,
            bitrate = 64, codec = "MP3", votes = 0,
        )

    @Test fun radioUrduAliasAndCategories() {
        assertTrue(
            RadioBrowser.matchesCategory(
                station("bayan"), RadioCategory.ISLAMIC,
            ),
        )
        assertTrue(
            RadioBrowser.matchesCategory(
                station("منقبت"), RadioCategory.ISLAMIC,
            ),
        )
        assertTrue(
            RadioBrowser.matchesCategory(
                station("خبریں"), RadioCategory.NEWS,
            ),
        )
        assertTrue(
            RadioBrowser.matchesCategory(
                station("کرکٹ"), RadioCategory.SPORTS,
            ),
        )
        assertTrue(
            RadioBrowser.matchesCategory(
                station("", "ਪੰਜਾਬੀ"),
                RadioCategory.PUNJABI,
            ),
        )
        assertEquals(
            RadioBrowseQuery(search = "dil").cacheKey,
            RadioBrowseQuery(search = "دل").cacheKey,
        )
        val forms = RadioBrowser.searchForms("دل")
        assertTrue("dil" in forms && "دل" in forms)
        val plans = RadioBrowser.requestPlans(
            RadioBrowseQuery(
                countryCode = null, search = "دل",
            ),
        )
        assertTrue(plans.size >= 8)
        val limit = plans.first().params
            .first { it.first == "limit" }.second.toInt()
        assertTrue(limit * plans.size <= 120)
        assertTrue(
            RadioBrowser.categoryFilters(
                RadioCategory.ISLAMIC,
            ).contains("tag" to "بیان"),
        )
    }

    @Test fun recentSearchQueryPlusCategory() {
        var list = RecentSearches.addEntry(
            emptyList(), "mustafa", ContentCategory.SONGS,
        )
        list = RecentSearches.addEntry(
            list, "mustafa", ContentCategory.NAAT,
        )
        assertEquals(2, list.size)
        list = RecentSearches.addEntry(
            list, "Mustafa", ContentCategory.SONGS,
        )
        assertEquals(2, list.size)
        assertEquals(ContentCategory.SONGS, list.first().category)
        val removed = RecentSearches.removeEntry(
            list, "mustafa", ContentCategory.NAAT,
        )
        assertEquals(1, removed.size)
        assertEquals(
            ContentCategory.SONGS, removed.single().category,
        )
        val decoded = RecentSearches.decodeEntries(
            RecentSearches.encodeEntries(list),
        )
        assertEquals(2, decoded.size)
    }

    @Test fun libraryBackClearsSearchAfterSelection() {
        assertEquals(
            LibraryBackAction.CLEAR_SELECTION,
            LibraryBackPolicy.resolve(
                true, true, false, false,
                searchQuery = "dil",
            ),
        )
        assertEquals(
            LibraryBackAction.CLEAR_SEARCH,
            LibraryBackPolicy.resolve(
                false, true, false, false,
                searchQuery = "dil",
            ),
        )
        assertEquals(
            LibraryBackAction.NONE,
            LibraryBackPolicy.resolve(
                false, true, false, false,
                searchQuery = "dil", searchVisible = false,
            ),
        )
    }

    @Test fun cookieSoonestScopeMatchedOnly() {
        val now = 1_700_000_000L
        val text = listOf(
            "accounts.google.com\tFALSE\t/\tTRUE\t" +
                "${now + 100}\tSID\tsecret",
            ".youtube.com\tTRUE\t/\tTRUE\t" +
                "${now + 10_000}\tSID\tsecret",
            ".example.com\tTRUE\t/\tTRUE\t" +
                "${now + 50}\tX\tsecret",
        ).joinToString("\n")
        val summary = CookieStore.parse(text, now)!!
        assertTrue(summary.covers(CookiePlatform.YOUTUBE))
        assertEquals(now + 10_000, summary.soonestExpirySec)
    }

    @Test fun backupUnionAndAliasDedupe() {
        val ids = Default100Catalog.entries.take(2).map { it.id }
        val hidden = BackupPrivacyMerge.effective(
            "default100HiddenIds", ids[0], ids[1],
        ) as String
        assertEquals(
            ids.toSet(), Default100Policy.decodeHidden(hidden),
        )
        val ambient = BackupPrivacyMerge.effective(
            "ambientVolumes", "RAIN=50", "RAIN=10,WIND=20",
        ) as String
        assertTrue("RAIN=50" in ambient)
        assertTrue("WIND=20" in ambient)
        val savedCurrent = SavedSearchPlanner.encode(
            listOf(
                SavedSearch(
                    id = "1", name = "Dil", query = "dil",
                    category = ContentCategory.SONGS,
                    kind = SavedSearchKind.SEARCH,
                    createdAtMs = 1,
                ),
            ),
        )
        val savedBackup = SavedSearchPlanner.encode(
            listOf(
                SavedSearch(
                    id = "2", name = "دل", query = "دل",
                    category = ContentCategory.SONGS,
                    kind = SavedSearchKind.SEARCH,
                    createdAtMs = 2,
                ),
            ),
        )
        val savedMerged = SavedSearchPlanner.decode(
            BackupPrivacyMerge.effective(
                "savedSearches", savedCurrent, savedBackup,
            ) as String,
        )
        assertEquals(1, savedMerged.size)
        val smartCurrent = SmartPlaylistRules.encode(
            listOf(
                SmartPlaylist(
                    id = "1", name = "Dil",
                    rules = SmartPlaylistRuleSet(
                        category = ContentCategory.SONGS,
                        artistContains = "atif",
                    ),
                    createdAtMs = 1, updatedAtMs = 1,
                ),
            ),
        )
        val smartBackup = SmartPlaylistRules.encode(
            listOf(
                SmartPlaylist(
                    id = "2", name = "دل",
                    rules = SmartPlaylistRuleSet(
                        category = ContentCategory.SONGS,
                        artistContains = "atif",
                    ),
                    createdAtMs = 2, updatedAtMs = 2,
                ),
            ),
        )
        val smartMerged = SmartPlaylistRules.decode(
            BackupPrivacyMerge.effective(
                "smartPlaylists", smartCurrent, smartBackup,
            ) as String,
        )
        assertEquals(1, smartMerged.size)
        val effective = effectiveBackupSettings(
            BackupSettings(
                ambientVolumes = "RAIN=50",
                default100HiddenIds = ids[0],
            ),
            BackupSettings(
                ambientVolumes = "WIND=20",
                default100HiddenIds = ids[1],
            ),
        )
        assertTrue(effective.ambientVolumes!!.contains("RAIN=50"))
        assertEquals(
            ids.toSet(),
            Default100Policy.decodeHidden(
                effective.default100HiddenIds,
            ),
        )
    }

    @Test fun geminiSummaryAllocatedOnly() {
        val profiles = listOf(
            AiCategoryProfile(
                ContentCategory.SONGS, 10.0,
                listOf("A" to 1.0), emptyList(),
                moods = listOf("sad" to 1.0),
            ),
            AiCategoryProfile(
                ContentCategory.NAAT, 10.0,
                listOf("B" to 1.0), emptyList(),
                moods = listOf("sufi" to 1.0),
            ),
        )
        val summary = AiSongsPolicy.summaryForGemini(
            profiles, null, setOf(ContentCategory.SONGS),
        )
        assertTrue("SONGS" in summary)
        assertFalse("NAAT" in summary)
        assertFalse("sufi" in summary)
    }

    @Test fun failedDuplicateAndUiWiringPresent() {
        val roots = listOf(
            File("app/src/main/java/com/offerpk/musicdownloader"),
            File("src/main/java/com/offerpk/musicdownloader"),
        )
        val root = roots.first { it.isDirectory }
        val queue = File(
            root, "download/DownloadQueue.kt",
        ).readText()
        assertTrue(queue.contains("known.add("))
        assertTrue(
            queue.contains(
                "terminalState is DownloadState.Error",
            ),
        )
        val library = File(
            root, "ui/LibraryScreen.kt",
        ).readText()
        assertTrue(library.contains("CLEAR_SEARCH"))
        val download = File(
            root, "ui/DownloadScreen.kt",
        ).readText()
        assertTrue(download.contains("refreshCookieSummary"))
        assertTrue(download.contains("cookies_expiry"))
        val nowPlaying = File(
            root, "ui/NowPlayingScreen.kt",
        ).readText()
        assertTrue(nowPlaying.contains("sleepRemainingMs"))
        val components = File(
            root, "ui/Components.kt",
        ).readText()
        assertTrue(
            components.split("bidiIsolate").size >= 6,
        )
    }
}
