package com.offerpk.musicdownloader.download

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.61 slice C: podcast topic/guest filter.
 * Title+show+description local search, per-show
 * chips, duration buckets, combined with the
 * existing category + All/Unplayed/Downloaded
 * filters. Feed description stays on the phone:
 * cleaned, capped, never to AI/Gemini, never in a
 * backup. Categories never mix; nothing deleted.
 */
class PodcastTopicGuestV461SliceCTest {

    private fun episode(
        id: String,
        title: String = "Episode $id",
        show: String = "Show A",
        durationMs: Long = 20 * 60_000L,
        played: Boolean = false,
        description: String = "",
        category: PodcastCategory? = null,
    ) = PodcastEpisode(
        id = id,
        url = "https://www.youtube.com/watch?v=$id",
        title = title,
        show = show,
        durationMs = durationMs,
        played = played,
        description = description,
        category = category,
        categorySource = if (category == null) {
            PodcastCategorySource.NONE
        } else {
            PodcastCategorySource.MANUAL
        },
    )

    private fun source(rel: String): String {
        val candidates = listOf(
            File("src/main/java/com/offerpk/musicdownloader/$rel"),
            File("app/src/main/java/com/offerpk/musicdownloader/$rel"),
        )
        return candidates.firstOrNull { it.exists() }
            ?.readText() ?: error("missing source $rel")
    }

    private fun strings(rel: String): String {
        val candidates = listOf(
            File("src/main/res/$rel"),
            File("app/src/main/res/$rel"),
        )
        return candidates.firstOrNull { it.exists() }
            ?.readText() ?: error("missing strings $rel")
    }

    // ---- cleanDescription ----

    @Test
    fun cleanStripsLinksAndEmailsKeepsGuestWords() {
        val cleaned = PodcastTopicGuestFilter
            .cleanDescription(
                "Guest: Dr Ayesha Khan https://example.com/x?token=abc " +
                    "mail guest@example.com www.spam.example #solar",
            )
        assertTrue(cleaned.contains("Dr Ayesha Khan"))
        assertTrue(cleaned.contains("#solar"))
        assertFalse(cleaned.contains("http"))
        assertFalse(cleaned.contains("example.com"))
        assertFalse(cleaned.contains("@example"))
        assertFalse(cleaned.contains("token"))
    }

    @Test
    fun cleanCollapsesWhitespaceAndControls() {
        assertEquals(
            "one two three",
            PodcastTopicGuestFilter.cleanDescription(
                "  one\n\n two\tthree  ",
            ),
        )
    }

    @Test
    fun cleanBlankAndNullAreBlank() {
        assertEquals("", PodcastTopicGuestFilter.cleanDescription(null))
        assertEquals("", PodcastTopicGuestFilter.cleanDescription("  \n "))
    }

    @Test
    fun cleanCapsAtWordBoundary() {
        val raw = (1..600).joinToString(" ") { "word$it" }
        val cleaned = PodcastTopicGuestFilter.cleanDescription(raw)
        assertTrue(
            cleaned.length <=
                PodcastTopicGuestFilter.MAX_DESCRIPTION_CHARS,
        )
        assertFalse(cleaned.endsWith(" "))
        assertTrue(cleaned.startsWith("word1 word2"))
    }

    @Test
    fun cleanKeepsUrduAndHandles() {
        val cleaned = PodcastTopicGuestFilter.cleanDescription(
            "مہمان: احمد رضا @ahmadraza موضوع بجلی",
        )
        assertTrue(cleaned.contains("احمد رضا"))
        assertTrue(cleaned.contains("@ahmadraza"))
    }

    // ---- search: title + show + description ----

    @Test
    fun searchFindsGuestOnlyInDescription() {
        val ep = episode(
            "aaaaaaaaaaa",
            title = "Weekly talk",
            description = "Today our guest is Dr Ayesha Khan",
        )
        assertTrue(
            PodcastCategoryPlanner.matchesSearch(ep, "Ayesha"),
        )
        assertTrue(
            PodcastCategoryPlanner.matchesSearch(
                ep, "ayesha weekly",
            ),
        )
    }

    @Test
    fun searchFindsTopicOnlyInDescription() {
        val ep = episode(
            "aaaaaaaaaaa",
            description = "All about solar panels and batteries",
        )
        assertTrue(
            PodcastCategoryPlanner.matchesSearch(ep, "solar"),
        )
        assertFalse(
            PodcastCategoryPlanner.matchesSearch(ep, "cricket"),
        )
    }

    @Test
    fun searchStillMatchesTitleAndShowAlone() {
        val ep = episode(
            "aaaaaaaaaaa",
            title = "Fiber prices",
            show = "Shahdara Talks",
            description = "",
        )
        assertTrue(
            PodcastCategoryPlanner.matchesSearch(ep, "fiber"),
        )
        assertTrue(
            PodcastCategoryPlanner.matchesSearch(
                ep, "shahdara",
            ),
        )
        assertFalse(
            PodcastCategoryPlanner.matchesSearch(ep, "solar"),
        )
    }

    @Test
    fun searchBlankMatchesAllEvenWithoutDescription() {
        assertTrue(
            PodcastCategoryPlanner.matchesSearch(
                episode("aaaaaaaaaaa"), "  ",
            ),
        )
    }

    @Test
    fun searchUrduGuestInDescriptionFolds() {
        val ep = episode(
            "aaaaaaaaaaa",
            description = "مہمان احمد رضا کے ساتھ گفتگو",
        )
        assertTrue(
            PodcastCategoryPlanner.matchesSearch(ep, "احمد"),
        )
    }

    // ---- duration buckets ----

    @Test
    fun durationBucketBoundariesExact() {
        val f = PodcastTopicGuestFilter
        assertEquals(
            PodcastDurationFilter.UNKNOWN, f.bucketOf(0L),
        )
        assertEquals(
            PodcastDurationFilter.UNKNOWN, f.bucketOf(-5L),
        )
        assertEquals(
            PodcastDurationFilter.UP_TO_15,
            f.bucketOf(15 * 60_000L),
        )
        assertEquals(
            PodcastDurationFilter.MIN_15_TO_30,
            f.bucketOf(15 * 60_000L + 1),
        )
        assertEquals(
            PodcastDurationFilter.MIN_15_TO_30,
            f.bucketOf(30 * 60_000L),
        )
        assertEquals(
            PodcastDurationFilter.MIN_30_TO_60,
            f.bucketOf(30 * 60_000L + 1),
        )
        assertEquals(
            PodcastDurationFilter.MIN_30_TO_60,
            f.bucketOf(60 * 60_000L),
        )
        assertEquals(
            PodcastDurationFilter.OVER_60,
            f.bucketOf(60 * 60_000L + 1),
        )
    }

    @Test
    fun unknownDurationNeverGuessedIntoBucket() {
        val ep = episode("aaaaaaaaaaa", durationMs = 0L)
        assertTrue(
            PodcastTopicGuestFilter.matchesDuration(
                ep, PodcastDurationFilter.ANY,
            ),
        )
        assertTrue(
            PodcastTopicGuestFilter.matchesDuration(
                ep, PodcastDurationFilter.UNKNOWN,
            ),
        )
        assertFalse(
            PodcastTopicGuestFilter.matchesDuration(
                ep, PodcastDurationFilter.UP_TO_15,
            ),
        )
    }

    @Test
    fun durationCountsSumToTotal() {
        val episodes = listOf(
            episode("aaaaaaaaaaa", durationMs = 10 * 60_000L),
            episode("bbbbbbbbbbb", durationMs = 20 * 60_000L),
            episode("ccccccccccc", durationMs = 45 * 60_000L),
            episode("ddddddddddd", durationMs = 90 * 60_000L),
            episode("eeeeeeeeeee", durationMs = 0L),
        )
        val counts = PodcastTopicGuestFilter
            .durationCounts(episodes)
        assertEquals(5, counts[PodcastDurationFilter.ANY])
        val bucketSum = PodcastDurationFilter.entries
            .filter { it != PodcastDurationFilter.ANY }
            .sumOf { counts[it] ?: 0 }
        assertEquals(episodes.size, bucketSum)
    }

    // ---- per-show ----

    @Test
    fun showOptionsCountsSortAndBlankExcluded() {
        val episodes = listOf(
            episode("aaaaaaaaaaa", show = "Beta Show"),
            episode("bbbbbbbbbbb", show = "Alpha Show"),
            episode("ccccccccccc", show = "Alpha Show"),
            episode("ddddddddddd", show = ""),
            episode("eeeeeeeeeee", show = "  "),
        )
        val options = PodcastTopicGuestFilter
            .showOptions(episodes)
        assertEquals(2, options.size)
        assertEquals("Alpha Show", options[0].name)
        assertEquals(2, options[0].count)
        assertEquals("Beta Show", options[1].name)
        assertEquals(1, options[1].count)
    }

    @Test
    fun showOptionsFoldCaseVariantsIntoOneChip() {
        val episodes = listOf(
            episode("aaaaaaaaaaa", show = "Tech Talks"),
            episode("bbbbbbbbbbb", show = "tech talks"),
            episode("ccccccccccc", show = "Tech Talks"),
        )
        val options = PodcastTopicGuestFilter
            .showOptions(episodes)
        assertEquals(1, options.size)
        assertEquals(3, options[0].count)
        assertEquals("Tech Talks", options[0].name)
    }

    @Test
    fun matchesShowFoldedAndAllShows() {
        val ep = episode("aaaaaaaaaaa", show = "Tech Talks")
        assertTrue(
            PodcastTopicGuestFilter.matchesShow(ep, null),
        )
        assertTrue(
            PodcastTopicGuestFilter.matchesShow(ep, "  "),
        )
        assertTrue(
            PodcastTopicGuestFilter.matchesShow(
                ep, "tech talks",
            ),
        )
        assertFalse(
            PodcastTopicGuestFilter.matchesShow(ep, "Other"),
        )
        val blank = episode("bbbbbbbbbbb", show = "")
        assertFalse(
            PodcastTopicGuestFilter.matchesShow(
                blank, "Tech Talks",
            ),
        )
        assertTrue(
            PodcastTopicGuestFilter.matchesShow(blank, null),
        )
    }

    // ---- combined filter ----

    @Test
    fun combinedTopicShowDurationUnplayedExact() {
        val episodes = listOf(
            // Matches everything.
            episode(
                "aaaaaaaaaaa",
                show = "Tech Talks",
                durationMs = 20 * 60_000L,
                played = false,
                description = "Guest Ayesha on solar",
            ),
            // Played: out under Unplayed.
            episode(
                "bbbbbbbbbbb",
                show = "Tech Talks",
                durationMs = 20 * 60_000L,
                played = true,
                description = "Guest Ayesha on solar",
            ),
            // Wrong show.
            episode(
                "ccccccccccc",
                show = "Other Show",
                durationMs = 20 * 60_000L,
                description = "Guest Ayesha on solar",
            ),
            // Wrong duration bucket.
            episode(
                "ddddddddddd",
                show = "Tech Talks",
                durationMs = 90 * 60_000L,
                description = "Guest Ayesha on solar",
            ),
            // Topic absent.
            episode(
                "eeeeeeeeeee",
                show = "Tech Talks",
                durationMs = 20 * 60_000L,
                description = "Guest Bilal on cricket",
            ),
        )
        val base = PodcastCategoryPlanner.filter(
            episodes, null,
            PodcastEpisodeFilter.UNPLAYED, "ayesha solar",
        )
        val result = PodcastTopicGuestFilter.filter(
            base, "Tech Talks",
            PodcastDurationFilter.MIN_15_TO_30,
        )
        assertEquals(listOf("aaaaaaaaaaa"), result.map { it.id })
    }

    @Test
    fun combinedKeepsCategoryHardBoundary() {
        val episodes = listOf(
            episode(
                "aaaaaaaaaaa",
                description = "solar guest",
                category = PodcastCategory.NEWS,
            ),
            episode(
                "bbbbbbbbbbb",
                description = "solar guest",
                category = PodcastCategory.BUSINESS,
            ),
        )
        val base = PodcastCategoryPlanner.filter(
            episodes, PodcastCategory.NEWS,
            PodcastEpisodeFilter.ALL, "solar",
        )
        val result = PodcastTopicGuestFilter.filter(
            base, null, PodcastDurationFilter.ANY,
        )
        assertEquals(listOf("aaaaaaaaaaa"), result.map { it.id })
        // Category itself is never rewritten by filtering.
        assertEquals(
            PodcastCategory.NEWS, result[0].category,
        )
    }

    @Test
    fun filterPreservesOrderAndDeletesNothing() {
        val episodes = (1..6).map { i ->
            episode(
                "episode000$i",
                durationMs = i * 10 * 60_000L,
            )
        }
        val result = PodcastTopicGuestFilter.filter(
            episodes, null, PodcastDurationFilter.ANY,
        )
        assertEquals(episodes.map { it.id }, result.map { it.id })
        assertEquals(6, episodes.size)
    }

    @Test
    fun isActiveOnlyWhenNarrowing() {
        assertFalse(
            PodcastTopicGuestFilter.isActive(
                null, PodcastDurationFilter.ANY,
            ),
        )
        assertTrue(
            PodcastTopicGuestFilter.isActive(
                "Show A", PodcastDurationFilter.ANY,
            ),
        )
        assertTrue(
            PodcastTopicGuestFilter.isActive(
                null, PodcastDurationFilter.UP_TO_15,
            ),
        )
    }

    // ---- persistence / upsert ----

    @Test
    fun codecRoundTripKeepsDescription() {
        val ep = episode(
            "aaaaaaaaaaa",
            description = "Guest Ayesha, topic solar",
        )
        val decoded = PodcastEpisodeStoreCodec.decode(
            PodcastEpisodeStoreCodec.encode(listOf(ep)),
        )
        assertEquals(1, decoded.size)
        assertEquals(
            "Guest Ayesha, topic solar",
            decoded[0].description,
        )
    }

    @Test
    fun codecLegacyRowWithoutDescriptionDecodesBlank() {
        // 21-field v4.60 row: no description field.
        val legacy = listOf(
            "aaaaaaaaaaa",
            "https://www.youtube.com/watch?v=aaaaaaaaaaa",
            "Old episode", "Show A", "1200000", "0",
            "false", "NOT_DOWNLOADED", "", "0", "1000",
            "false", "", "false", "false", "false",
            "false", "", "NONE", "false", "false",
        ).joinToString("\t") {
            java.net.URLEncoder.encode(it, "UTF-8")
        }
        val decoded = PodcastEpisodeStoreCodec.decode(legacy)
        assertEquals(1, decoded.size)
        assertEquals("", decoded[0].description)
        assertEquals("Old episode", decoded[0].title)
    }

    @Test
    fun codecEncodeCleansHandEditedDescription() {
        val ep = episode(
            "aaaaaaaaaaa",
            description = "Guest https://x.example/?token=1 Ayesha",
        )
        val encoded = PodcastEpisodeStoreCodec
            .encode(listOf(ep))
        assertFalse(encoded.contains("token"))
        val decoded = PodcastEpisodeStoreCodec.decode(encoded)
        assertTrue(decoded[0].description.contains("Ayesha"))
        assertFalse(decoded[0].description.contains("http"))
    }

    @Test
    fun upsertNewEpisodeCleansDescription() {
        val result = PodcastEpisodePlanner.upsert(
            emptyList(),
            episode(
                "aaaaaaaaaaa",
                description = "Guest mail a@b.example Ayesha",
            ),
        )
        assertEquals(1, result.size)
        assertTrue(result[0].description.contains("Ayesha"))
        assertFalse(result[0].description.contains("@b"))
    }

    @Test
    fun upsertRefreshWithoutDescriptionKeepsStored() {
        val stored = episode(
            "aaaaaaaaaaa",
            description = "Guest Ayesha",
            played = true,
        )
        val result = PodcastEpisodePlanner.upsert(
            listOf(stored),
            episode("aaaaaaaaaaa", description = ""),
        )
        assertEquals("Guest Ayesha", result[0].description)
        assertTrue(result[0].played)
    }

    @Test
    fun upsertRefreshWithDescriptionFillsBlank() {
        val stored = episode("aaaaaaaaaaa", description = "")
        val result = PodcastEpisodePlanner.upsert(
            listOf(stored),
            episode(
                "aaaaaaaaaaa",
                description = "Guest Bilal",
            ),
        )
        assertEquals("Guest Bilal", result[0].description)
    }

    // ---- source guards: phone only, EN/UR, UI ----

    @Test
    fun descriptionNeverGoesToAiOrBackup() {
        val aiCategory = source("ai/PodcastCategoryAi.kt")
        val ai = source("ai/PodcastAi.kt")
        assertFalse(aiCategory.contains(".description"))
        assertFalse(ai.contains("episode.description"))
        val backup = source("data/BackupExport.kt")
        assertFalse(backup.contains("episode.description"))
        val restore = source("data/BackupRestore.kt")
        assertFalse(restore.contains(".description"))
    }

    @Test
    fun feedPlumbingCarriesCleanedDescription() {
        val engine = source("search/SearchEngine.kt")
        assertTrue(engine.contains("optString(\"description\")"))
        assertTrue(engine.contains("cleanDescription"))
        val manager = source(
            "download/PodcastSubscriptionManager.kt",
        )
        assertTrue(manager.contains("description = entry.description"))
        // Backfill for already-listed episodes exists.
        assertTrue(manager.contains("Description backfill"))
    }

    @Test
    fun uiWiresShowDurationAndShowAllClear() {
        val screen = source("ui/PodcastScreen.kt")
        assertTrue(screen.contains("episodeTopicGuestFilter"))
        assertTrue(screen.contains("PodcastTopicGuestFilter"))
        assertTrue(screen.contains("v461c_show_all"))
        assertTrue(screen.contains("v461c_duration_any"))
        assertTrue(screen.contains("selectedShow = null"))
        assertTrue(screen.contains("durationFilterName ="))
    }

    @Test
    fun stringsEnUrParityForV461c() {
        val en = strings("values/strings.xml")
        val ur = strings("values-ur/strings.xml")
        val names = Regex("name=\"(v461c_[^\"]+)\"")
            .findAll(en).map { it.groupValues[1] }.toList()
        assertEquals(11, names.size)
        for (name in names) {
            assertTrue(
                "missing UR $name",
                ur.contains("name=\"$name\""),
            )
        }
        assertTrue(en.contains("topic or guest"))
        assertTrue(ur.contains("موضوع یا مہمان"))
    }
}
