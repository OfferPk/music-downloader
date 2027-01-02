package com.offerpk.musicdownloader.download

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.59 slice C: podcast catch-up pack. Pure local
 * planner — 15/30/60 minute budget, oldest unplayed
 * first, greedy skip, played / 20%-heard /
 * user-deleted out, unknown duration counted never
 * packed, undated after dated, duplicate ids deduped.
 * No network, no Gemini, no download/delete/mark, and
 * episodes stay podcast-only.
 */
class PodcastCatchupV459SliceCTest {

    private fun episode(
        id: String,
        durationMin: Long = 10L,
        positionMs: Long = 0L,
        played: Boolean = false,
        userDeleted: Boolean = false,
        addedAtMs: Long = 1_000L,
        durationMs: Long = durationMin * 60_000L,
    ) = PodcastEpisode(
        id = id,
        url = "https://www.youtube.com/watch?v=$id",
        title = "Ep $id",
        show = "Show",
        durationMs = durationMs,
        positionMs = positionMs,
        played = played,
        addedAtMs = addedAtMs,
        userDeleted = userDeleted,
    )

    private fun ids(plan: PodcastCatchupPlan): List<String> =
        plan.items.map { it.episode.id }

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

    // ---- budgets ----

    @Test
    fun budgetsAre15_30_60Only() {
        assertEquals(
            listOf(15, 30, 60),
            PodcastCatchupBudget.entries.map { it.minutes },
        )
        assertEquals(
            15L * 60_000L,
            PodcastCatchupBudget.FIFTEEN.budgetMs,
        )
        assertEquals(
            60L * 60_000L,
            PodcastCatchupBudget.SIXTY.budgetMs,
        )
        assertEquals(
            PodcastCatchupBudget.FIFTEEN,
            PodcastCatchupBudget.fromMinutes(15),
        )
        // A stale/foreign saved choice lands on 30.
        assertEquals(
            PodcastCatchupBudget.THIRTY,
            PodcastCatchupBudget.fromMinutes(45),
        )
    }

    @Test
    fun packTotalNeverPassesBudget() {
        val episodes = (1..10).map {
            episode("ep$it", durationMin = 7L, addedAtMs = it * 1_000L)
        }
        for (budget in PodcastCatchupBudget.entries) {
            val plan = PodcastCatchupPlanner.plan(episodes, budget)
            assertTrue(
                plan.totalRemainingMs <= budget.budgetMs,
            )
            assertEquals(
                budget.budgetMs,
                plan.totalRemainingMs + plan.remainingBudgetMs,
            )
            assertEquals(
                plan.totalRemainingMs,
                plan.items.sumOf { it.remainingMs },
            )
        }
        // 30 minutes: four 7-minute episodes, 2 left.
        val thirty = PodcastCatchupPlanner.plan(
            episodes, PodcastCatchupBudget.THIRTY,
        )
        assertEquals(4, thirty.packedCount)
        assertEquals(2L * 60_000L, thirty.remainingBudgetMs)
        assertEquals(6, thirty.notFittedCount)
        assertEquals(0, thirty.oversizeCount)
    }

    @Test
    fun exactBoundaryPacksAndOneMsOverSkips() {
        val exact = listOf(
            episode("a", durationMin = 10L, addedAtMs = 1L),
            episode("b", durationMin = 5L, addedAtMs = 2L),
        )
        val plan = PodcastCatchupPlanner.plan(
            exact, PodcastCatchupBudget.FIFTEEN,
        )
        assertEquals(listOf("a", "b"), ids(plan))
        assertEquals(0L, plan.remainingBudgetMs)

        val over = listOf(
            episode("a", durationMin = 10L, addedAtMs = 1L),
            episode(
                "b",
                durationMs = 5L * 60_000L + 1L,
                addedAtMs = 2L,
            ),
        )
        val overPlan = PodcastCatchupPlanner.plan(
            over, PodcastCatchupBudget.FIFTEEN,
        )
        assertEquals(listOf("a"), ids(overPlan))
        assertEquals(1, overPlan.notFittedCount)
        assertEquals(0, overPlan.oversizeCount)
    }

    // ---- order + greedy ----

    @Test
    fun oldestFirstAndUndatedAfterDated() {
        val episodes = listOf(
            episode("new", durationMin = 5L, addedAtMs = 3_000L),
            episode("undated1", durationMin = 5L, addedAtMs = 0L),
            episode("old", durationMin = 5L, addedAtMs = 1_000L),
            episode("undated2", durationMin = 5L, addedAtMs = -5L),
            episode("mid", durationMin = 5L, addedAtMs = 2_000L),
        )
        val plan = PodcastCatchupPlanner.plan(
            episodes, PodcastCatchupBudget.SIXTY,
        )
        assertEquals(
            listOf("old", "mid", "new", "undated1", "undated2"),
            ids(plan),
        )
    }

    @Test
    fun greedySkipsOversizeAndPacksShorterLater() {
        val episodes = listOf(
            episode("big", durationMin = 40L, addedAtMs = 1L),
            episode("fits", durationMin = 10L, addedAtMs = 2L),
            episode("also", durationMin = 5L, addedAtMs = 3L),
        )
        val plan = PodcastCatchupPlanner.plan(
            episodes, PodcastCatchupBudget.FIFTEEN,
        )
        assertEquals(listOf("fits", "also"), ids(plan))
        // Longer than the whole budget: oversize, said so.
        assertEquals(1, plan.oversizeCount)
        assertEquals(0, plan.notFittedCount)
        assertEquals(3, plan.eligibleCount)
    }

    @Test
    fun greedySkipsNotFittedAndPacksShorterLater() {
        val episodes = listOf(
            episode("a", durationMin = 12L, addedAtMs = 1L),
            episode("b", durationMin = 10L, addedAtMs = 2L),
            episode("c", durationMin = 3L, addedAtMs = 3L),
        )
        val plan = PodcastCatchupPlanner.plan(
            episodes, PodcastCatchupBudget.FIFTEEN,
        )
        assertEquals(listOf("a", "c"), ids(plan))
        assertEquals(1, plan.notFittedCount)
        assertEquals(0, plan.oversizeCount)
    }

    // ---- exclusions ----

    @Test
    fun playedAndUserDeletedAreOut() {
        val episodes = listOf(
            episode("played", played = true, addedAtMs = 1L),
            episode(
                "deleted", userDeleted = true, addedAtMs = 2L,
            ),
            episode("kept", durationMin = 5L, addedAtMs = 3L),
        )
        val plan = PodcastCatchupPlanner.plan(
            episodes, PodcastCatchupBudget.THIRTY,
        )
        assertEquals(listOf("kept"), ids(plan))
        assertEquals(1, plan.eligibleCount)
    }

    @Test
    fun twentyPercentBoundaryExactly() {
        // 10 minutes: 2:00 heard is exactly 20% — out.
        val exactly = episode(
            "exactly",
            durationMin = 10L,
            positionMs = 120_000L,
        )
        // 1ms under 20% — still catch-up, by remaining.
        val justUnder = episode(
            "under",
            durationMin = 10L,
            positionMs = 119_999L,
            addedAtMs = 2_000L,
        )
        assertTrue(
            PodcastCatchupPlanner
                .listenedAtLeast20Percent(exactly),
        )
        assertFalse(
            PodcastCatchupPlanner
                .listenedAtLeast20Percent(justUnder),
        )
        val plan = PodcastCatchupPlanner.plan(
            listOf(exactly, justUnder),
            PodcastCatchupBudget.THIRTY,
        )
        assertEquals(listOf("under"), ids(plan))
        assertEquals(
            600_000L - 119_999L,
            plan.items.single().remainingMs,
        )
    }

    @Test
    fun remainingTimePacksNotFullDuration() {
        // 20-minute episode, 10% heard: 18 minutes left,
        // so it fits a 30-minute pack with 12 to spare —
        // and a following 12-minute episode exactly fits.
        val episodes = listOf(
            episode(
                "part",
                durationMin = 20L,
                positionMs = 120_000L,
                addedAtMs = 1L,
            ),
            episode("next", durationMin = 12L, addedAtMs = 2L),
        )
        val plan = PodcastCatchupPlanner.plan(
            episodes, PodcastCatchupBudget.THIRTY,
        )
        assertEquals(listOf("part", "next"), ids(plan))
        assertEquals(0L, plan.remainingBudgetMs)
    }

    @Test
    fun heardPastEndIsOutEvenIfNotMarkedPlayed() {
        val episodes = listOf(
            episode(
                "done",
                durationMin = 10L,
                positionMs = 600_000L,
            ),
        )
        val plan = PodcastCatchupPlanner.plan(
            episodes, PodcastCatchupBudget.SIXTY,
        )
        assertTrue(plan.items.isEmpty())
        assertEquals(0, plan.eligibleCount)
    }

    // ---- unknown duration ----

    @Test
    fun unknownDurationCountedNeverPacked() {
        val episodes = listOf(
            episode("zero", durationMs = 0L, addedAtMs = 1L),
            episode("neg", durationMs = -1L, addedAtMs = 2L),
            episode("known", durationMin = 5L, addedAtMs = 3L),
            // Played / deleted unknowns are not counted.
            episode(
                "playedUnknown",
                durationMs = 0L,
                played = true,
                addedAtMs = 4L,
            ),
            episode(
                "deletedUnknown",
                durationMs = 0L,
                userDeleted = true,
                addedAtMs = 5L,
            ),
        )
        val plan = PodcastCatchupPlanner.plan(
            episodes, PodcastCatchupBudget.THIRTY,
        )
        assertEquals(listOf("known"), ids(plan))
        assertEquals(2, plan.unknownDurationCount)
        assertEquals(3, plan.eligibleCount)
        assertNull(
            PodcastCatchupPlanner.remainingMs(episodes[0]),
        )
    }

    // ---- duplicates + empty ----

    @Test
    fun duplicateIdDedupesFirstRowWins() {
        val first = episode(
            "dup", durationMin = 5L, addedAtMs = 1L,
        )
        val episodes = listOf(
            first,
            episode("dup", durationMin = 50L, addedAtMs = 2L),
            episode(
                "dup",
                durationMs = 0L,
                played = true,
                addedAtMs = 3L,
            ),
        )
        val plan = PodcastCatchupPlanner.plan(
            episodes, PodcastCatchupBudget.FIFTEEN,
        )
        assertEquals(listOf("dup"), ids(plan))
        assertSame(first, plan.items.single().episode)
        assertEquals(0, plan.unknownDurationCount)
        assertEquals(1, plan.eligibleCount)
    }

    @Test
    fun emptyAndAllPlayedPlansAreHonestlyEmpty() {
        val empty = PodcastCatchupPlanner.plan(
            emptyList(), PodcastCatchupBudget.FIFTEEN,
        )
        assertTrue(empty.items.isEmpty())
        assertEquals(0L, empty.totalRemainingMs)
        assertEquals(
            PodcastCatchupBudget.FIFTEEN.budgetMs,
            empty.remainingBudgetMs,
        )
        assertEquals(0, empty.eligibleCount)
        assertEquals(0, empty.oversizeCount)
        assertEquals(0, empty.notFittedCount)
        assertEquals(0, empty.unknownDurationCount)

        val allPlayed = PodcastCatchupPlanner.plan(
            listOf(episode("a", played = true)),
            PodcastCatchupBudget.SIXTY,
        )
        assertTrue(allPlayed.items.isEmpty())
        assertEquals(0, allPlayed.eligibleCount)
    }

    @Test
    fun inputRowsAreNeverChanged() {
        val episodes = listOf(
            episode("b", durationMin = 5L, addedAtMs = 2L),
            episode("a", durationMin = 5L, addedAtMs = 1L),
        )
        val before = episodes.toList()
        PodcastCatchupPlanner.plan(
            episodes, PodcastCatchupBudget.THIRTY,
        )
        assertEquals(before, episodes)
    }

    // ---- hard lines: local, pure, no actions ----

    @Test
    fun plannerIsPureLocalNoNetworkNoGemini() {
        val planner = source("download/PodcastCatchup.kt")
        assertFalse(planner.contains("import android"))
        assertFalse(planner.contains("java.net"))
        assertFalse(planner.contains("http"))
        assertFalse(planner.contains("Gemini"))
        assertFalse(planner.contains("SharedPreferences"))
        assertFalse(planner.contains("File("))
    }

    @Test
    fun cardPlaysExistingPathAndOffersNoOtherAction() {
        val screen = source("ui/PodcastScreen.kt")
        val card = screen.substringAfter(
            "private fun PodcastCatchupCard(",
        ).substringBefore(
            "private fun podcastCategoryLabel(",
        )
        // Chip choice survives rotation, nothing stored.
        assertTrue(card.contains("rememberSaveable"))
        assertTrue(card.contains("PodcastCatchupBudget.entries"))
        assertTrue(card.contains("FilterChip"))
        // Tap goes to the caller's play path only.
        assertTrue(card.contains("onPlay(episode)"))
        assertTrue(screen.contains("viewModel.playEpisode(episode)"))
        // Offline / stream badge from the file truth.
        assertTrue(card.contains("isOfflinePlayable(episode)"))
        assertTrue(card.contains("v459c_catchup_badge_offline"))
        assertTrue(card.contains("v459c_catchup_badge_stream"))
        // No download / delete / mark inside the card.
        assertFalse(card.contains("queueEpisodeDownload"))
        assertFalse(card.contains("onDelete"))
        assertFalse(card.contains("setEpisodePlayed"))
        assertFalse(card.contains("deleteEpisode"))
        // TalkBack: heading, chip + row descriptions, role.
        assertTrue(card.contains("heading()"))
        assertTrue(card.contains("v459c_catchup_chip_a11y_selected"))
        assertTrue(card.contains("v459c_catchup_row_a11y"))
        assertTrue(card.contains("Role.Button"))
        assertTrue(card.contains("heightIn(min = 48.dp)"))
        // Summary + left-out counts are all shown.
        assertTrue(card.contains("v459c_catchup_summary"))
        assertTrue(card.contains("v459c_catchup_oversize"))
        assertTrue(card.contains("v459c_catchup_not_fitted"))
        assertTrue(card.contains("v459c_catchup_unknown"))
        assertTrue(card.contains("v459c_catchup_empty"))
    }

    @Test
    fun catchupStringsExistEnUrWithSamePlaceholders() {
        val en = strings("values/strings.xml")
        val ur = strings("values-ur/strings.xml")
        val keys = listOf(
            "v459c_catchup_title",
            "v459c_catchup_note",
            "v459c_catchup_chip",
            "v459c_catchup_chip_a11y_selected",
            "v459c_catchup_chip_a11y_not_selected",
            "v459c_catchup_summary",
            "v459c_catchup_empty",
            "v459c_catchup_oversize",
            "v459c_catchup_not_fitted",
            "v459c_catchup_unknown",
            "v459c_catchup_tap_note",
            "v459c_catchup_badge_offline",
            "v459c_catchup_badge_stream",
            "v459c_catchup_row_a11y",
        )
        fun placeholders(xml: String, key: String): Set<String> {
            val line = xml.lineSequence()
                .firstOrNull { it.contains("name=\"$key\"") }
                ?: error("missing $key")
            return Regex("%\\d+\\$[sd]")
                .findAll(line).map { it.value }.toSet()
        }
        for (key in keys) {
            assertEquals(
                key,
                placeholders(en, key),
                placeholders(ur, key),
            )
        }
    }
}
