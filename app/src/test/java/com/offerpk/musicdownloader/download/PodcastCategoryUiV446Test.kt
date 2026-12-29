package com.offerpk.musicdownloader.download

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.46 slice C pure rules: chip counts, exact
 * chip+filter+search combination, interest percent
 * display mapping, All-list ranking, reset baseline,
 * codec round-trip and EN/UR label-key parity.
 */
class PodcastCategoryUiV446Test {

    private fun episode(
        id: String,
        title: String = "Episode $id",
        show: String = "Show",
        category: PodcastCategory? = null,
        source: PodcastCategorySource =
            PodcastCategorySource.NONE,
        positionMs: Long = 0L,
        durationMs: Long = 3_600_000L,
        played: Boolean = false,
        status: PodcastDownloadStatus =
            PodcastDownloadStatus.NOT_DOWNLOADED,
    ) = PodcastEpisode(
        id = id,
        url = "https://www.youtube.com/watch?v=$id",
        title = title,
        show = show,
        durationMs = durationMs,
        positionMs = positionMs,
        played = played,
        status = status,
        category = category,
        categorySource = source,
    )

    @Test
    fun countsCoverAllSixAndNullClassifiesLocally() {
        val episodes = listOf(
            episode("aaaaaaaaaaa", category = PodcastCategory.ISP),
            episode(
                "bbbbbbbbbbb",
                title = "Fiber router billing guide",
            ),
            episode("ccccccccccc", title = "Morning news headlines"),
            episode("ddddddddddd", title = "Quiet walk"),
        )
        val counts = PodcastCategoryPlanner.counts(episodes)
        assertEquals(6, counts.size)
        assertEquals(2, counts[PodcastCategory.ISP])
        assertEquals(1, counts[PodcastCategory.NEWS])
        // Unknown is OTHERS inside podcast, never Songs.
        assertEquals(1, counts[PodcastCategory.OTHERS])
        assertEquals(episodes.size, counts.values.sum())
    }

    @Test
    fun chipFilterAndSearchCombineExactly() {
        val episodes = listOf(
            episode(
                "aaaaaaaaaaa", title = "ISP billing talk",
                category = PodcastCategory.ISP,
            ),
            episode(
                "bbbbbbbbbbb", title = "ISP router talk",
                category = PodcastCategory.ISP, played = true,
                status = PodcastDownloadStatus.DOWNLOADED,
            ),
            episode(
                "ccccccccccc", title = "Business billing talk",
                category = PodcastCategory.BUSINESS,
            ),
        )
        val unplayedIsp = PodcastCategoryPlanner.filter(
            episodes, PodcastCategory.ISP,
            PodcastEpisodeFilter.UNPLAYED, "",
        )
        assertEquals(listOf("aaaaaaaaaaa"), unplayedIsp.map { it.id })
        val searched = PodcastCategoryPlanner.filter(
            episodes, PodcastCategory.ISP,
            PodcastEpisodeFilter.ALL, "router",
        )
        assertEquals(listOf("bbbbbbbbbbb"), searched.map { it.id })
        val allChip = PodcastCategoryPlanner.filter(
            episodes, null, PodcastEpisodeFilter.DOWNLOADED, "talk",
        )
        assertEquals(listOf("bbbbbbbbbbb"), allChip.map { it.id })
        // Filtered order is the list's own order.
        val ispAll = PodcastCategoryPlanner.filter(
            episodes, PodcastCategory.ISP,
            PodcastEpisodeFilter.ALL, "",
        )
        assertEquals(
            listOf("aaaaaaaaaaa", "bbbbbbbbbbb"),
            ispAll.map { it.id },
        )
    }

    @Test
    fun interestPercentsSumToHundredAndEmptyIsTruthful() {
        val weights = mapOf(
            PodcastCategory.ISP to 30.0,
            PodcastCategory.NEWS to 10.0,
            PodcastCategory.MUSIC to 0.0,
        )
        val percents = PodcastCategoryInterest.percents(weights)
        assertEquals(100, percents.values.sum())
        assertEquals(75, percents[PodcastCategory.ISP])
        assertEquals(25, percents[PodcastCategory.NEWS])
        assertEquals(0, percents[PodcastCategory.OTHERS])
        assertEquals(
            PodcastCategory.ISP,
            PodcastCategoryInterest.topCategory(weights),
        )
        val empty = PodcastCategoryInterest.percents(emptyMap())
        assertTrue(empty.values.all { it == 0 })
        assertNull(PodcastCategoryInterest.topCategory(emptyMap()))
    }

    @Test
    fun interestWeightsFollowListeningAndResetBaseline() {
        val isp = episode(
            "aaaaaaaaaaa", category = PodcastCategory.ISP,
            positionMs = 1_800_000L,
        )
        val news = episode(
            "bbbbbbbbbbb", category = PodcastCategory.NEWS,
            positionMs = 600_000L,
        )
        val weights = PodcastCategoryInterest
            .weights(listOf(isp, news), emptyMap())
        assertEquals(30.0, weights[PodcastCategory.ISP]!!, 0.001)
        assertEquals(10.0, weights[PodcastCategory.NEWS]!!, 0.001)
        // Reset: baseline subtracts, episodes untouched,
        // only later listening counts again.
        val baseline = PodcastCategoryInterest
            .baselineOf(listOf(isp, news))
        val afterReset = PodcastCategoryInterest
            .weights(listOf(isp, news), baseline)
        assertTrue(afterReset.values.all { it == 0.0 })
        val listenedMore = isp.copy(positionMs = 2_400_000L)
        val regrown = PodcastCategoryInterest
            .weights(listOf(listenedMore, news), baseline)
        assertEquals(10.0, regrown[PodcastCategory.ISP]!!, 0.001)
        assertEquals(0.0, regrown[PodcastCategory.NEWS]!!, 0.001)
    }

    @Test
    fun rankingRaisesListenedCategoryAndHidesNothing() {
        val episodes = listOf(
            episode("aaaaaaaaaaa", category = PodcastCategory.NEWS),
            episode("bbbbbbbbbbb", category = PodcastCategory.ISP),
            episode("ccccccccccc", category = PodcastCategory.OTHERS),
            episode("ddddddddddd", category = PodcastCategory.ISP),
        )
        val weights = mapOf(
            PodcastCategory.ISP to 60.0,
            PodcastCategory.NEWS to 5.0,
        )
        val ranked = PodcastCategoryPlanner
            .rankedByInterest(episodes, weights)
        assertEquals(episodes.size, ranked.size)
        assertEquals(
            listOf(
                "bbbbbbbbbbb", "ddddddddddd",
                "aaaaaaaaaaa", "ccccccccccc",
            ),
            ranked.map { it.id },
        )
        // No listening yet: order unchanged.
        assertEquals(
            episodes.map { it.id },
            PodcastCategoryPlanner
                .rankedByInterest(episodes, emptyMap())
                .map { it.id },
        )
    }

    @Test
    fun manualCategorySurvivesCodecAndLegacyDecodes() {
        val manual = episode(
            "aaaaaaaaaaa", category = PodcastCategory.BUSINESS,
            source = PodcastCategorySource.MANUAL,
        )
        val decoded = PodcastEpisodeStoreCodec.decode(
            PodcastEpisodeStoreCodec.encode(listOf(manual)),
        )
        assertEquals(1, decoded.size)
        assertEquals(
            PodcastCategory.BUSINESS, decoded[0].category,
        )
        assertEquals(
            PodcastCategorySource.MANUAL,
            decoded[0].categorySource,
        )
        // Legacy 11-field row: null / NONE, row kept.
        val legacy = listOf(
            "bbbbbbbbbbb",
            "https://www.youtube.com/watch?v=bbbbbbbbbbb",
            "Old episode", "Old show", "3600000", "0",
            "false", "NOT_DOWNLOADED", "", "0", "1000",
        ).joinToString("\t") {
            java.net.URLEncoder.encode(it, "UTF-8")
        }
        val legacyDecoded =
            PodcastEpisodeStoreCodec.decode(legacy)
        assertEquals(1, legacyDecoded.size)
        assertNull(legacyDecoded[0].category)
        assertEquals(
            PodcastCategorySource.NONE,
            legacyDecoded[0].categorySource,
        )
    }

    @Test
    fun v446cLabelKeysExistInBothLocales() {
        fun readStrings(localeDir: String): String {
            val candidates = listOf(
                File("src/main/res/$localeDir/strings.xml"),
                File("app/src/main/res/$localeDir/strings.xml"),
                File("../app/src/main/res/$localeDir/strings.xml"),
            )
            return candidates.first { it.exists() }.readText()
        }
        val en = readStrings("values")
        val ur = readStrings("values-ur")
        fun keys(xml: String): Set<String> =
            Regex("""name="(v446c_[^"]+)"""")
                .findAll(xml).map { it.groupValues[1] }.toSet()
        val enKeys = keys(en)
        // v4.47: v446c_pill_a11y was replaced by the
        // source-aware pill label, so 35 remain.
        assertTrue(enKeys.size >= 35)
        assertEquals(enKeys, keys(ur))
        // Urdu labels are Urdu script, not Roman.
        assertTrue(ur.contains("موسیقی"))
        assertTrue(ur.contains("آپ سب سے زیادہ"))
    }
}
