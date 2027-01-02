package com.offerpk.musicdownloader.download

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.63 slice A: Podcast storage detail.
 * Duplicate audit: per-show bytes already showed
 * (storageByShow), played-cleanup review already
 * listed every played file (v4.58 C), mobile-data
 * budget counts network bytes — none rebuilt.
 * New only: per-show MB + episodes + suni/unplayed
 * split, phone-local storage budget warning, and
 * purani-suni (30+ days) review whose delete runs
 * only on Chief's explicit confirm tap through the
 * existing cleanup path. Local only: never backup,
 * never Gemini, no wipe, library untouched.
 */
class PodcastStorageV463SliceATest {

    private val now = 1_800_000_000_000L
    private val day = 24L * 60L * 60L * 1_000L

    private fun ep(
        id: String,
        show: String = "Show A",
        played: Boolean = false,
        status: PodcastDownloadStatus =
            PodcastDownloadStatus.DOWNLOADED,
        sizeBytes: Long = 10_000_000L,
        addedAtMs: Long = 0L,
        fileName: String? = "podcast-$id.mp3",
    ) = PodcastEpisode(
        id = id,
        url = "https://www.youtube.com/watch?v=$id",
        title = "Episode $id",
        show = show,
        played = played,
        status = status,
        fileName = fileName,
        sizeBytes = sizeBytes,
        addedAtMs = addedAtMs,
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

    @Test
    fun perShowMbEpisodesAndSuniUnplayedSplit() {
        val shows = PodcastStoragePlanner.byShow(
            listOf(
                ep("a1", played = true, sizeBytes = 30_000_000L),
                ep("a2", played = false, sizeBytes = 20_000_000L),
                ep("a3", played = false, sizeBytes = 10_000_000L),
                ep(
                    "b1", show = "Show B", played = true,
                    sizeBytes = 5_000_000L,
                ),
            ),
        )
        assertEquals(2, shows.size)
        // Biggest show first.
        val a = shows[0]
        assertEquals("Show A", a.show)
        assertEquals(3, a.downloadedEpisodes)
        assertEquals(60_000_000L, a.totalBytes)
        assertEquals(1, a.playedEpisodes)
        assertEquals(30_000_000L, a.playedBytes)
        assertEquals(2, a.unplayedEpisodes)
        assertEquals(30_000_000L, a.unplayedBytes)
        assertEquals(0, a.unknownSizeEpisodes)
        val b = shows[1]
        assertEquals(1, b.downloadedEpisodes)
        assertEquals(5_000_000L, b.playedBytes)
        assertEquals(0, b.unplayedEpisodes)
    }

    @Test
    fun onlyDownloadedCountsAndDuplicatesNeverDouble() {
        val shows = PodcastStoragePlanner.byShow(
            listOf(
                ep("a1", sizeBytes = 10_000_000L),
                // Same id again: counted once.
                ep("a1", sizeBytes = 10_000_000L),
                ep(
                    "a2",
                    status = PodcastDownloadStatus.QUEUED,
                    sizeBytes = 99_000_000L,
                ),
                ep(
                    "a3",
                    status =
                        PodcastDownloadStatus.NOT_DOWNLOADED,
                    sizeBytes = 99_000_000L,
                ),
                // Blank show groups as unknown, still counted.
                ep("a4", show = "  ", sizeBytes = 1_000_000L),
            ),
        )
        assertEquals(2, shows.size)
        assertEquals(1, shows[0].downloadedEpisodes)
        assertEquals(10_000_000L, shows[0].totalBytes)
        assertEquals("", shows[1].show)
        val total = PodcastStoragePlanner.total(
            listOf(
                ep("a1", sizeBytes = 10_000_000L),
                ep("a1", sizeBytes = 10_000_000L),
            ),
        )
        assertEquals(1, total.downloadedEpisodes)
        assertEquals(10_000_000L, total.totalBytes)
    }

    @Test
    fun unknownAndCorruptSizesAreHonest() {
        val shows = PodcastStoragePlanner.byShow(
            listOf(
                ep("a1", sizeBytes = 0L),
                ep("a2", sizeBytes = -5L, played = true),
                ep("a3", sizeBytes = 7_000_000L),
            ),
        )
        val a = shows.single()
        assertEquals(3, a.downloadedEpisodes)
        assertEquals(7_000_000L, a.totalBytes)
        assertEquals(2, a.unknownSizeEpisodes)
        // Negative size never becomes negative space.
        assertEquals(0L, a.playedBytes)
        assertTrue(
            PodcastStoragePlanner.byShow(emptyList())
                .isEmpty(),
        )
    }

    @Test
    fun budgetOffOkNearOverAndExactBoundary() {
        val off = PodcastStoragePlanner
            .budgetStatus(9_000_000_000L, 0)
        assertEquals(
            PodcastStorageBudgetLevel.OFF, off.level,
        )
        assertEquals(0L, off.overBytes)

        val ok = PodcastStoragePlanner
            .budgetStatus(100_000_000L, 1_000)
        assertEquals(PodcastStorageBudgetLevel.OK, ok.level)
        assertEquals(10, ok.percentUsed)
        assertEquals(900_000_000L, ok.remainingBytes)
        assertEquals(0L, ok.overBytes)

        val near = PodcastStoragePlanner
            .budgetStatus(800_000_000L, 1_000)
        assertEquals(
            PodcastStorageBudgetLevel.NEAR, near.level,
        )
        assertEquals(80, near.percentUsed)

        // Exactly at budget: near, not over.
        val exact = PodcastStoragePlanner
            .budgetStatus(1_000_000_000L, 1_000)
        assertEquals(
            PodcastStorageBudgetLevel.NEAR, exact.level,
        )
        assertEquals(0L, exact.remainingBytes)
        assertEquals(0L, exact.overBytes)

        val over = PodcastStoragePlanner
            .budgetStatus(1_250_000_000L, 1_000)
        assertEquals(
            PodcastStorageBudgetLevel.OVER, over.level,
        )
        assertEquals(250_000_000L, over.overBytes)
        assertEquals(0L, over.remainingBytes)
        assertEquals(125, over.percentUsed)
    }

    @Test
    fun budgetSanitizeCapsCorruptValues() {
        assertEquals(
            0, PodcastStoragePlanner.sanitizeBudgetMb(-50),
        )
        assertEquals(
            PodcastStoragePlanner.MAX_BUDGET_MB,
            PodcastStoragePlanner
                .sanitizeBudgetMb(Int.MAX_VALUE),
        )
        assertTrue(
            PodcastStoragePlanner.BUDGET_MB_CHOICES
                .contains(0),
        )
        assertEquals(
            PodcastStoragePlanner.BUDGET_MB_CHOICES
                .distinct().size,
            PodcastStoragePlanner.BUDGET_MB_CHOICES.size,
        )
        // Negative used bytes never warn.
        assertEquals(
            PodcastStorageBudgetLevel.OK,
            PodcastStoragePlanner
                .budgetStatus(-1L, 500).level,
        )
    }

    @Test
    fun oldPlayedReviewOnlyPuraniSuniDownloaded() {
        val review = PodcastStoragePlanner.oldPlayedReview(
            listOf(
                ep(
                    "old1", played = true,
                    addedAtMs = now - 90 * day,
                    sizeBytes = 40_000_000L,
                ),
                ep(
                    "old2", played = true,
                    addedAtMs = now - 30 * day,
                    sizeBytes = 10_000_000L,
                ),
                // Suni but recent: not purani.
                ep(
                    "new1", played = true,
                    addedAtMs = now - 29 * day,
                ),
                // Purani but unplayed: never listed.
                ep(
                    "unp1", played = false,
                    addedAtMs = now - 90 * day,
                ),
                // Unknown added date: never guessed purani.
                ep("unk1", played = true, addedAtMs = 0L),
                // Future date (clock moved): not purani.
                ep(
                    "fut1", played = true,
                    addedAtMs = now + 90 * day,
                ),
                // Unsafe file name: cleanup gate drops it.
                ep(
                    "bad1", played = true,
                    addedAtMs = now - 90 * day,
                    fileName = "../song.mp3",
                ),
                // Not downloaded: no file to review.
                ep(
                    "nod1", played = true,
                    addedAtMs = now - 90 * day,
                    status =
                        PodcastDownloadStatus.NOT_DOWNLOADED,
                    fileName = null,
                ),
            ),
            now,
        )
        // Oldest first.
        assertEquals(
            listOf("old1", "old2"), review.map { it.id },
        )
        assertEquals(90L, review[0].ageDays)
        assertEquals(30L, review[1].ageDays)
    }

    @Test
    fun oldPlayedSelectionRevalidatesAtConfirm() {
        val episodes = listOf(
            ep(
                "old1", played = true,
                addedAtMs = now - 60 * day,
                sizeBytes = 40_000_000L,
            ),
            ep(
                "old2", played = true,
                addedAtMs = now - 40 * day,
                sizeBytes = 10_000_000L,
            ),
        )
        // Only ticked ids survive.
        val ticked = PodcastStoragePlanner
            .oldPlayedSelection(
                episodes, setOf("old2"), now,
            )
        assertEquals(listOf("old2"), ticked.map { it.id })
        assertEquals(
            10_000_000L,
            PodcastStoragePlanner.oldPlayedSelectedBytes(
                episodes, setOf("old2"), now,
            ),
        )
        // Unticked / unknown ids delete nothing.
        assertTrue(
            PodcastStoragePlanner.oldPlayedSelection(
                episodes, emptySet(), now,
            ).isEmpty(),
        )
        assertTrue(
            PodcastStoragePlanner.oldPlayedSelection(
                episodes, setOf("zz"), now,
            ).isEmpty(),
        )
        // Unplayed while dialog open: drops out.
        val changed = episodes.map {
            if (it.id == "old1") it.copy(played = false)
            else it
        }
        assertEquals(
            listOf("old2"),
            PodcastStoragePlanner.oldPlayedSelection(
                changed, setOf("old1", "old2"), now,
            ).map { it.id },
        )
    }

    @Test
    fun budgetAndReviewAreLocalOnlyNoBackupNoGemini() {
        val storage = source("download/PodcastStorage.kt")
        assertTrue(
            storage.contains("podcast_storage_budget"),
        )
        // The planner itself has no network/AI/backup path.
        assertFalse(storage.contains("BackupExport"))
        assertFalse(storage.contains("GeminiKey"))
        assertFalse(storage.contains("http"))
        // Backup export never learns the budget key.
        val backup = source("data/BackupExport.kt")
        assertFalse(backup.contains("podcast_storage_budget"))
        assertFalse(backup.contains("PodcastStoragePlanner"))
        assertFalse(backup.contains("budget_mb_v1"))
    }

    @Test
    fun uiWiresCardBudgetAndConfirmedDeleteOnly() {
        val screen = source("ui/PodcastScreen.kt")
        // Per-show detail + budget chips on the
        // existing storage card (no duplicate card).
        assertTrue(screen.contains("pc_storage_show_detail"))
        assertTrue(screen.contains("BUDGET_MB_CHOICES"))
        assertTrue(screen.contains("PodcastStorageBudgetStore"))
        // Purani-suni delete: revalidate, then the
        // existing confirmed cleanup — never a
        // direct file delete from this slice.
        assertTrue(screen.contains("oldPlayedSelection"))
        assertTrue(screen.contains("pc_old_played_delete"))
        val dialog = screen.substringAfter("oldPlayedDialog")
            .substringBefore("managerNote")
        assertTrue(dialog.contains("cleanupPlayedEpisodes"))
        assertTrue(dialog.contains("confirmed = true"))
        assertFalse(dialog.contains(".delete()"))
        // No version bump in this slice.
        val gradle = listOf(
            File("build.gradle.kts"),
            File("app/build.gradle.kts"),
        ).first { it.exists() }.readText()
        assertTrue(gradle.contains("versionName = \"4.63\""))
        assertTrue(gradle.contains("versionCode = 266"))
    }

    @Test
    fun stringsExistInEnglishAndUrdu() {
        val en = strings("values/strings.xml")
        val ur = strings("values-ur/strings.xml")
        val keys = listOf(
            "pc_storage_show_detail",
            "pc_storage_unknown_size",
            "pc_storage_budget_title",
            "pc_storage_budget_note",
            "pc_storage_budget_off",
            "pc_storage_budget_ok",
            "pc_storage_budget_near",
            "pc_storage_budget_over",
            "pc_old_played_button",
            "pc_old_played_title",
            "pc_old_played_body",
            "pc_old_played_item_desc",
            "pc_old_played_delete",
        )
        keys.forEach { key ->
            assertTrue("EN missing $key", en.contains(key))
            assertTrue("UR missing $key", ur.contains(key))
        }
        // Urdu really is Urdu script, not copied English.
        assertTrue(ur.contains("پرانی سنی ہوئی"))
        assertTrue(ur.contains("بجٹ"))
    }
}
