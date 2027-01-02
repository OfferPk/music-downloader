package com.offerpk.musicdownloader.download

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.62 slice A: Podcast Up Next drag + pin.
 * Duplicate audit: library Up Next drag orders
 * Songs/Naat/Qawwali only, the podcast download
 * queue orders downloads, Catch-up stores no
 * order — none is rebuilt here. Played episodes
 * never enter/re-enter alone, remove is never a
 * delete, order+pin persist locally on the row.
 */
class PodcastUpNextV462SliceATest {

    private fun ep(
        id: String,
        durationMs: Long = 20 * 60_000L,
        positionMs: Long = 0L,
        played: Boolean = false,
        order: Int = -1,
        pinned: Boolean = false,
        addedAtMs: Long = 0L,
    ) = PodcastEpisode(
        id = id,
        url = "https://www.youtube.com/watch?v=$id",
        title = "Episode $id",
        show = "Show A",
        durationMs = durationMs,
        positionMs = positionMs,
        played = played,
        addedAtMs = addedAtMs,
        upNextOrder = order,
        upNextPinned = pinned,
    )

    private fun ids(episodes: List<PodcastEpisode>) =
        PodcastUpNextPlanner.queue(episodes).map { it.id }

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

    @Test
    fun addAppendsInTapOrderAndNeverDuplicates() {
        var list = listOf(ep("a"), ep("b"), ep("c"))
        list = PodcastUpNextPlanner.add(list, "b")
        list = PodcastUpNextPlanner.add(list, "a")
        list = PodcastUpNextPlanner.add(list, "b")
        assertEquals(listOf("b", "a"), ids(list))
        assertEquals(
            listOf(0, 1),
            PodcastUpNextPlanner.queue(list)
                .map { it.upNextOrder },
        )
    }

    @Test
    fun playedEpisodeCanNeverBeAdded() {
        val list = listOf(ep("a", played = true), ep("b"))
        val after = PodcastUpNextPlanner.add(list, "a")
        assertTrue(ids(after).isEmpty())
        // Unknown id is a no-op, never a crash.
        assertTrue(
            ids(PodcastUpNextPlanner.add(list, "zz"))
                .isEmpty(),
        )
    }

    @Test
    fun playedRowWithStaleSlotNeverShows() {
        val list = listOf(
            ep("a", played = true, order = 0, pinned = true),
            ep("b", order = 1),
        )
        assertEquals(listOf("b"), ids(list))
        val normalized = PodcastUpNextPlanner.normalize(list)
        val a = normalized.first { it.id == "a" }
        assertEquals(-1, a.upNextOrder)
        assertFalse(a.upNextPinned)
        // Row itself is kept — never deleted.
        assertEquals(2, normalized.size)
    }

    @Test
    fun markingPlayedClearsSlotAndUnmarkingNeverReadds() {
        var list = listOf(ep("a", order = 0), ep("b", order = 1))
        list = PodcastEpisodePlanner.setPlayed(list, "a", true)
        assertEquals(listOf("b"), ids(list))
        list = PodcastEpisodePlanner.setPlayed(list, "a", false)
        // Suni hui khud nahi aati: still out until
        // the user's own Add tap.
        assertEquals(listOf("b"), ids(list))
        list = PodcastUpNextPlanner.add(list, "a")
        assertEquals(listOf("b", "a"), ids(list))
    }

    @Test
    fun finishingPlaybackClearsSlotOnly() {
        val list = listOf(
            ep(
                "a", durationMs = 60_000L, order = 0,
                pinned = true,
            ),
            ep("b", order = 1),
        )
        val after = PodcastEpisodePlanner.updatePosition(
            list, "a", 59_000L, 60_000L,
        )
        assertEquals(listOf("b"), ids(after))
        val a = after.first { it.id == "a" }
        assertTrue(a.played)
        assertEquals(-1, a.upNextOrder)
        assertFalse(a.upNextPinned)
        assertEquals(2, after.size)
    }

    @Test
    fun removeIsNotDeleteAndRenumbers() {
        val list = listOf(
            ep("a", order = 0), ep("b", order = 1),
            ep("c", order = 2),
        )
        val after = PodcastUpNextPlanner.remove(list, "b")
        assertEquals(listOf("a", "c"), ids(after))
        assertEquals(3, after.size)
        val b = after.first { it.id == "b" }
        assertEquals(-1, b.upNextOrder)
        assertFalse(b.played)
        assertEquals(
            listOf(0, 1),
            PodcastUpNextPlanner.queue(after)
                .map { it.upNextOrder },
        )
    }

    @Test
    fun pinFormsTopSegmentInPinOrder() {
        var list = listOf(
            ep("a", order = 0), ep("b", order = 1),
            ep("c", order = 2), ep("d", order = 3),
        )
        list = PodcastUpNextPlanner.setPinned(list, "c", true)
        assertEquals(listOf("c", "a", "b", "d"), ids(list))
        list = PodcastUpNextPlanner.setPinned(list, "a", true)
        // Second pin joins the end of the segment.
        assertEquals(listOf("c", "a", "b", "d"), ids(list))
        list = PodcastUpNextPlanner.setPinned(list, "c", false)
        // Unpin lands at the front of the rest.
        assertEquals(listOf("a", "c", "b", "d"), ids(list))
    }

    @Test
    fun pinningUnqueuedOrPlayedChangesNothing() {
        val list = listOf(
            ep("a"), ep("b", played = true, order = 0),
        )
        assertTrue(
            ids(PodcastUpNextPlanner.setPinned(list, "a", true))
                .isEmpty(),
        )
        assertTrue(
            ids(PodcastUpNextPlanner.setPinned(list, "b", true))
                .isEmpty(),
        )
    }

    @Test
    fun dragMoveReordersInsideSegmentOnly() {
        val list = listOf(
            ep("p", order = 0, pinned = true),
            ep("a", order = 1), ep("b", order = 2),
            ep("c", order = 3),
        )
        // Dragging "c" to the very top stops at the
        // pin line, below the pinned row.
        val after = PodcastUpNextPlanner.move(list, "c", 0)
        assertEquals(listOf("p", "c", "a", "b"), ids(after))
        // Dragging the pinned row down cannot cross
        // below the pin line either.
        val after2 = PodcastUpNextPlanner.move(list, "p", 3)
        assertEquals(listOf("p", "a", "b", "c"), ids(after2))
    }

    @Test
    fun moveByAndCanMoveByRespectPinLine() {
        val list = listOf(
            ep("p", order = 0, pinned = true),
            ep("a", order = 1), ep("b", order = 2),
        )
        assertFalse(
            PodcastUpNextPlanner.canMoveBy(list, "a", -1),
        )
        assertFalse(
            PodcastUpNextPlanner.canMoveBy(list, "p", 1),
        )
        assertTrue(
            PodcastUpNextPlanner.canMoveBy(list, "a", 1),
        )
        val after = PodcastUpNextPlanner.moveBy(list, "a", 1)
        assertEquals(listOf("p", "b", "a"), ids(after))
        // At the ends a step is a safe no-op.
        assertEquals(
            listOf("p", "a", "b"),
            ids(PodcastUpNextPlanner.moveBy(list, "b", 1)),
        )
    }

    @Test
    fun totalRemainingCountsKnownLengthsOnly() {
        val list = listOf(
            // 20 min, 5 min heard -> 15 left.
            ep(
                "a", durationMs = 20 * 60_000L,
                positionMs = 5 * 60_000L, order = 0,
            ),
            ep("b", durationMs = 10 * 60_000L, order = 1),
            // Unknown length: counted, never invented.
            ep("c", durationMs = 0L, order = 2),
            // Not queued: never counted.
            ep("d", durationMs = 99 * 60_000L),
        )
        val summary = PodcastUpNextPlanner.summary(list)
        assertEquals(3, summary.items.size)
        assertEquals(25 * 60_000L, summary.totalRemainingMs)
        assertEquals(1, summary.unknownDurationCount)
        assertEquals(0, summary.pinnedCount)
    }

    @Test
    fun codecRoundTripKeepsOrderAndPinForRestart() {
        val list = listOf(
            ep("aaaaaaaaaaa", order = 1),
            ep("bbbbbbbbbbb", order = 0, pinned = true),
            ep("ccccccccccc"),
        )
        val restored = PodcastEpisodeStoreCodec.decode(
            PodcastEpisodeStoreCodec.encode(list),
        )
        assertEquals(
            listOf("bbbbbbbbbbb", "aaaaaaaaaaa"),
            ids(restored),
        )
        assertTrue(
            restored.first { it.id == "bbbbbbbbbbb" }
                .upNextPinned,
        )
        assertEquals(
            -1,
            restored.first { it.id == "ccccccccccc" }
                .upNextOrder,
        )
    }

    @Test
    fun legacySaveDecodesWithNoInventedQueue() {
        // Pre-v4.62 row: 22 fields, no Up Next fields.
        val legacy = listOf(
            "aaaaaaaaaaa",
            "https%3A%2F%2Fwww.youtube.com%2Fwatch%3Fv%3Daaaaaaaaaaa",
            "Old", "Show", "1200000", "0", "false",
            "NOT_DOWNLOADED", "", "0", "0", "false", "",
            "false", "false", "false", "false", "", "NONE",
            "false", "false", "",
        ).joinToString("\t")
        val restored = PodcastEpisodeStoreCodec.decode(legacy)
        assertEquals(1, restored.size)
        assertEquals(-1, restored[0].upNextOrder)
        assertFalse(restored[0].upNextPinned)
    }

    @Test
    fun playedRowNeverPersistsASlot() {
        val list = listOf(
            ep("aaaaaaaaaaa", played = true, order = 0, pinned = true),
        )
        val restored = PodcastEpisodeStoreCodec.decode(
            PodcastEpisodeStoreCodec.encode(list),
        )
        assertEquals(-1, restored[0].upNextOrder)
        assertFalse(restored[0].upNextPinned)
        assertTrue(restored[0].played)
    }

    @Test
    fun refreshUpsertPreservesQueueSlot() {
        val existing = listOf(ep("a", order = 0, pinned = true))
        val refreshed = PodcastEpisodePlanner.upsert(
            existing,
            ep("a").copy(title = "New title"),
        )
        assertEquals(listOf("a"), ids(refreshed))
        assertTrue(refreshed[0].upNextPinned)
        assertEquals("New title", refreshed[0].title)
    }

    @Test
    fun duplicateAndGapOrdersNormaliseDeterministically() {
        val list = listOf(
            ep("a", order = 5, addedAtMs = 2),
            ep("b", order = 5, addedAtMs = 1),
            ep("c", order = 9),
        )
        val normalized = PodcastUpNextPlanner.normalize(list)
        assertEquals(listOf("b", "a", "c"), ids(normalized))
        assertEquals(
            listOf(0, 1, 2),
            PodcastUpNextPlanner.queue(normalized)
                .map { it.upNextOrder },
        )
    }

    @Test
    fun uiWiresDragPinTotalAndNoDelete() {
        val screen = source("ui/PodcastScreen.kt")
        assertTrue(screen.contains("PodcastUpNextCard"))
        assertTrue(screen.contains("detectVerticalDragGestures"))
        assertTrue(screen.contains("Icons.Filled.DragHandle"))
        assertTrue(screen.contains("Icons.Filled.PushPin"))
        assertTrue(screen.contains("v462a_upnext_summary"))
        assertTrue(screen.contains("v462a_upnext_add"))
        // Played rows get no Add button in the card.
        assertTrue(screen.contains("if (!episode.played)"))
        val manager = source(
            "download/PodcastDownloadManager.kt",
        )
        // Restart-safe: committed, not apply-only.
        assertTrue(manager.contains("commit = true"))
        assertTrue(manager.contains("PodcastUpNextPlanner.add"))
        // Nothing here deletes or touches signing /
        // library: the planner has no such path.
        val planner = source("download/PodcastUpNext.kt")
        assertFalse(planner.contains(".delete("))
        assertFalse(planner.contains("data.Song"))
    }

    @Test
    fun stringsExistInEnglishAndUrdu() {
        val en = strings("values/strings.xml")
        val ur = strings("values-ur/strings.xml")
        val names = listOf(
            "v462a_upnext_title", "v462a_upnext_note",
            "v462a_upnext_empty", "v462a_upnext_summary",
            "v462a_upnext_unknown",
            "v462a_upnext_pinned_count", "v462a_upnext_add",
            "v462a_upnext_remove", "v462a_upnext_pin",
            "v462a_upnext_unpin", "v462a_upnext_pinned_badge",
            "v462a_upnext_move_up", "v462a_upnext_move_down",
            "v462a_upnext_drag", "v462a_upnext_play",
            "v462a_upnext_position", "v462a_upnext_row_a11y",
            "v462a_upnext_row_a11y_unknown",
        )
        names.forEach { name ->
            assertTrue("EN $name", en.contains("name=\"$name\""))
            assertTrue("UR $name", ur.contains("name=\"$name\""))
        }
        assertEquals(
            en.split("<string").size,
            ur.split("<string").size,
        )
    }
}
