package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.data.BackupBookmark
import com.offerpk.musicdownloader.data.BackupData
import com.offerpk.musicdownloader.data.BackupExportResult
import com.offerpk.musicdownloader.data.BackupExportSnapshot
import com.offerpk.musicdownloader.data.BackupFormat
import com.offerpk.musicdownloader.data.BackupLibrary
import com.offerpk.musicdownloader.data.BackupPodcastSubscription
import com.offerpk.musicdownloader.data.BackupSong
import com.offerpk.musicdownloader.data.ImportResult
import com.offerpk.musicdownloader.data.PendingAiTagMark
import com.offerpk.musicdownloader.data.PendingAiTagMarksPolicy
import com.offerpk.musicdownloader.data.PendingAiTagMarksStore
import com.offerpk.musicdownloader.data.UndoJournalPersistOutcome
import com.offerpk.musicdownloader.data.backupLibraryMemberKeys
import com.offerpk.musicdownloader.data.backupLibraryUnknownKeyIds
import com.offerpk.musicdownloader.data.podcastSubscriptionsToAdd
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.44 slice B asal gaps:
 * Core5 unknown-category export dropped+counted, never
 * legacy-absent; playlist legacy only on a truly absent
 * key. Core6 undo journal persisted truth. Core7 new
 * podcast duplicates restrictive-merge. Core8 pending
 * AI-tag marks fail-closed file handling. Enh3
 * restore/undo prefetch trigger.
 */
class AsalGapsV444SliceBTest {

    private fun source(rel: String): String {
        val candidates = listOf(
            File("src/main/java/com/offerpk/musicdownloader/$rel"),
            File("app/src/main/java/com/offerpk/musicdownloader/$rel"),
            File("../app/src/main/java/com/offerpk/musicdownloader/$rel"),
        )
        return candidates.firstOrNull { it.exists() }?.readText()
            ?: error("missing source $rel")
    }

    private fun res(rel: String): String {
        val candidates = listOf(
            File("src/main/res/$rel"),
            File("app/src/main/res/$rel"),
            File("../app/src/main/res/$rel"),
        )
        return candidates.firstOrNull { it.exists() }?.readText()
            ?: error("missing res $rel")
    }

    private fun song(
        id: String,
        category: String?,
        bookmarks: List<BackupBookmark> = emptyList(),
    ) = BackupSong(
        videoId = id, title = "T-$id", uploader = "U",
        isFavourite = false, category = category,
        bookmarks = bookmarks,
    )

    // ---- Core5: unknown-category export ----

    @Test fun core5UnknownSongDroppedCountedNeverAbsent() {
        val clean = BackupExportSnapshot.sanitize(
            BackupData(
                version = BackupFormat.VERSION,
                exportedAt = 1_700_000_000_000L,
                songs = listOf(
                    song("known1", "NAAT"),
                    song("odd1", "WHATEVER"),
                    song("blank1", ""),
                    // Truly absent stays legacy.
                    song("legacy1", null),
                ),
                libraries = emptyList(),
            ),
        )
        assertEquals(
            listOf("known1", "legacy1"),
            clean.songs.map { it.videoId },
        )
        assertEquals(2, clean.droppedUnknownCategorySongs)
        // The exported file carries no trace of the
        // unknown rows as legacy-absent rows.
        val parsed = BackupFormat.parse(
            BackupFormat.toJson(clean),
        )
        assertEquals(
            listOf("known1", "legacy1"),
            parsed.songs.map { it.videoId },
        )
        assertEquals(0, parsed.droppedUnknownCategorySongs)
        assertEquals(
            null,
            parsed.songs.first { it.videoId == "legacy1" }
                .category,
        )
    }

    @Test fun core5UnknownBookmarkCountedOnExport() {
        val clean = BackupExportSnapshot.sanitize(
            BackupData(
                version = BackupFormat.VERSION,
                exportedAt = 1_700_000_000_000L,
                songs = listOf(
                    song(
                        "known1", "SONGS",
                        bookmarks = listOf(
                            BackupBookmark(
                                positionMs = 1_000L,
                                category = "SONGS",
                            ),
                            BackupBookmark(
                                positionMs = 2_000L,
                                category = "WHATEVER",
                            ),
                        ),
                    ),
                ),
                libraries = emptyList(),
            ),
        )
        assertEquals(1, clean.songs.single().bookmarks.size)
        assertEquals(
            1, clean.droppedUnknownCategoryBookmarks,
        )
    }

    @Test fun core5PlaylistLegacyOnlyWhenKeyAbsent() {
        // Present-but-unknown key: not legacy.
        val unknown = BackupLibrary(
            name = "Mix",
            songVideoIds = listOf("odd1", "legacy1"),
            songKeys = listOf("WHATEVER:odd1"),
        )
        assertEquals(
            setOf("odd1"),
            backupLibraryUnknownKeyIds(unknown.songKeys),
        )
        assertEquals(
            listOf(":legacy1"),
            backupLibraryMemberKeys(unknown),
        )
        // Truly absent keys: legacy as before.
        val legacy = BackupLibrary(
            name = "Old",
            songVideoIds = listOf("a1", "b1"),
        )
        assertEquals(
            listOf(":a1", ":b1"),
            backupLibraryMemberKeys(legacy),
        )
        // A valid key for the same id still claims
        // exactly its own section.
        val both = BackupLibrary(
            name = "Both",
            songVideoIds = listOf("x1"),
            songKeys = listOf("WHATEVER:x1", "NAAT:x1"),
        )
        assertEquals(
            listOf("NAAT:x1"),
            backupLibraryMemberKeys(both),
        )
    }

    @Test fun core5SanitizeAndParseStripUnknownMember() {
        val clean = BackupExportSnapshot.sanitize(
            BackupData(
                version = BackupFormat.VERSION,
                exportedAt = 1_700_000_000_000L,
                songs = emptyList(),
                libraries = listOf(
                    // Ids-only copy must not resurrect
                    // the unknown-key member as legacy.
                    BackupLibrary(
                        "Mix", listOf("odd1", "keep1"),
                    ),
                    BackupLibrary(
                        "mix", listOf("odd1"),
                        songKeys = listOf("WHATEVER:odd1"),
                    ),
                ),
            ),
        )
        assertEquals(
            listOf("keep1"),
            clean.libraries.single().songVideoIds,
        )
        // Hand-edited file: same rule on parse.
        val parsed = BackupFormat.parse(
            """
            {"version":2,"exportedAt":1,"songs":[],
             "libraries":[{"name":"Mix",
               "songVideoIds":["odd1","keep1"],
               "songKeys":["WHATEVER:odd1"]}]}
            """.trimIndent(),
        )
        assertEquals(
            listOf("keep1"),
            parsed.libraries.single().songVideoIds,
        )
        assertEquals(
            listOf(":keep1"),
            backupLibraryMemberKeys(
                parsed.libraries.single(),
            ),
        )
    }

    @Test fun core5ExportResultCarriesDroppedCounts() {
        val result = BackupExportResult(
            json = "{}",
            droppedUnknownCategorySongs = 2,
            droppedUnknownCategoryBookmarks = 1,
        )
        assertEquals(2, result.droppedUnknownCategorySongs)
        val ui = source("ui/NetworkBackupSection.kt")
        assertTrue(ui.contains("exportJsonWithResult()"))
        assertTrue(
            ui.contains(
                "backup_export_unknown_category_dropped",
            ),
        )
        assertTrue(
            res("values/strings.xml").contains(
                "backup_export_unknown_category_dropped",
            ),
        )
        assertTrue(
            res("values-ur/strings.xml").contains(
                "backup_export_unknown_category_dropped",
            ),
        )
    }

    // ---- Core6: undo journal truth ----

    @Test fun core6PersistedFlagTruth() {
        val notSaved = ImportResult(
            favouritesRestored = 0,
            librariesCreated = 0,
            songsLinkedToLibraries = 0,
            missingSongs = emptyList(),
            undoJournalPersisted = false,
        )
        assertTrue(notSaved.undoJournalNotSaved)
        val saved = notSaved.copy(
            undoJournalPersisted = true,
        )
        assertFalse(saved.undoJournalNotSaved)
        val outcome = UndoJournalPersistOutcome(
            journal = null, persisted = false,
        )
        assertFalse(outcome.persisted)
    }

    @Test fun core6SummaryAndBannerTellTheTruth() {
        val manager = source("data/BackupExport.kt")
        // Write failure is carried, not swallowed.
        assertTrue(
            manager.contains("UndoJournalPersistOutcome("),
        )
        assertTrue(
            manager.contains("journalOutcome.persisted"),
        )
        // Marker clears only on a landed write.
        assertTrue(
            manager.contains("if (landed && clearMarker)"),
        )
        val ui = source("ui/NetworkBackupSection.kt")
        assertTrue(ui.contains("suppressStaleUndoBanner"))
        assertTrue(ui.contains("!suppressStaleUndoBanner"))
        assertTrue(
            ui.contains("backup_summary_undo_not_saved"),
        )
        assertTrue(
            ui.contains("backup_summary_undo_not_cleared"),
        )
        for (rel in listOf(
            "values/strings.xml", "values-ur/strings.xml",
        )) {
            val text = res(rel)
            assertTrue(
                text.contains(
                    "backup_summary_undo_not_saved",
                ),
            )
            assertTrue(
                text.contains(
                    "backup_summary_undo_not_cleared",
                ),
            )
        }
    }

    // ---- Core7: podcast duplicate restrictive ----

    @Test fun core7NewShowDuplicatesMergeRestrictive() {
        val looseFirst = listOf(
            BackupPodcastSubscription(
                url = "https://www.youtube.com/@ShowOne",
                autoDownload = true,
                autoWifiOnly = false,
                addedAtMs = 0L,
            ),
            BackupPodcastSubscription(
                url = "https://youtube.com/@showone/videos",
                autoDownload = false,
                autoWifiOnly = true,
                addedAtMs = 123L,
            ),
        )
        val toAdd = podcastSubscriptionsToAdd(
            emptySet(), looseFirst,
        )
        assertEquals(1, toAdd.size)
        // auto AND, Wi-Fi OR: the loose first row
        // never wins over the restrictive duplicate.
        assertFalse(toAdd.single().autoDownload)
        assertTrue(toAdd.single().autoWifiOnly)
        assertEquals(123L, toAdd.single().addedAtMs)
        // Restrictive first, loose second: same result.
        val reversed = podcastSubscriptionsToAdd(
            emptySet(), looseFirst.reversed(),
        )
        assertEquals(1, reversed.size)
        assertFalse(reversed.single().autoDownload)
        assertTrue(reversed.single().autoWifiOnly)
    }

    @Test fun core7ExistingExcludedAndOrderKept() {
        val rows = listOf(
            BackupPodcastSubscription(
                url = "https://www.youtube.com/@Alpha",
                autoDownload = true,
                autoWifiOnly = false,
            ),
            BackupPodcastSubscription(
                url = "https://www.youtube.com/@Beta",
                autoDownload = true,
                autoWifiOnly = false,
            ),
            BackupPodcastSubscription(
                url = "https://www.youtube.com/@alpha",
                autoDownload = true,
                autoWifiOnly = true,
            ),
        )
        val toAdd = podcastSubscriptionsToAdd(
            emptySet(), rows,
        )
        // First-appearance order, duplicates merged
        // before the cap: preview count = owner count.
        assertEquals(2, toAdd.size)
        assertTrue(toAdd[0].url.contains("alpha"))
        assertTrue(toAdd[0].autoDownload)
        assertTrue(toAdd[0].autoWifiOnly)
        assertTrue(toAdd[1].url.contains("beta"))
        // Existing shows are never re-added.
        val none = podcastSubscriptionsToAdd(
            toAdd.map { it.url }.toSet(), rows,
        )
        assertTrue(none.isEmpty())
    }

    // ---- Core8: pending AI-tag marks fail-closed ----

    private fun tempStore(): Pair<File, PendingAiTagMarksStore> {
        val dir = Files.createTempDirectory(
            "pending-marks-test",
        ).toFile()
        val file = File(
            dir, PendingAiTagMarksStore.FILE_NAME,
        )
        return file to PendingAiTagMarksStore(file)
    }

    private fun mark(
        id: String = "abcDEF123_-",
        category: String = "NAAT",
        atMs: Long = System.currentTimeMillis(),
    ) = PendingAiTagMark(id, category, atMs)

    @Test fun core8ValidEncodedIsStrict() {
        val good = PendingAiTagMarksPolicy.encode(
            listOf(mark()),
        )
        assertTrue(
            PendingAiTagMarksPolicy.isValidEncoded(good),
        )
        assertTrue(
            PendingAiTagMarksPolicy.isValidEncoded(""),
        )
        assertFalse(
            PendingAiTagMarksPolicy
                .isValidEncoded("garbage line"),
        )
        assertFalse(
            PendingAiTagMarksPolicy.isValidEncoded(
                good + "\nnot-a-mark",
            ),
        )
        assertFalse(
            PendingAiTagMarksPolicy.isValidEncoded(
                "abcDEF123_-\tWHATEVER\t123",
            ),
        )
    }

    @Test fun core8RoundTripAndBakRotation() {
        val (file, store) = tempStore()
        val first = store.add(listOf(mark()))
        assertTrue(first.writeOk)
        assertEquals(1, store.load().size)
        val second = store.add(
            listOf(mark("xyzABC987_-", "SONGS")),
        )
        assertTrue(second.writeOk)
        assertEquals(2, store.load().size)
        // Last-good .bak holds the previous set.
        val bak = File(file.parentFile, file.name + ".bak")
        assertTrue(bak.isFile)
        assertEquals(
            1,
            PendingAiTagMarksPolicy.decode(
                bak.readText(),
            ).size,
        )
        // No fixed-name temp is left behind.
        assertFalse(
            File(file.parentFile, file.name + ".tmp")
                .exists(),
        )
    }

    @Test fun core8CorruptMainQuarantinedBakServes() {
        val (file, store) = tempStore()
        assertTrue(store.add(listOf(mark())).writeOk)
        assertTrue(
            store.add(
                listOf(mark("xyzABC987_-", "SONGS")),
            ).writeOk,
        )
        // Corrupt the main; the .bak (first set)
        // serves and the corrupt bytes are preserved
        // aside, never silently overwritten.
        file.writeText("corrupt!!!")
        val loaded = store.load()
        assertEquals(1, loaded.size)
        assertEquals("abcDEF123_-", loaded.single().videoId)
        val quarantined = file.parentFile.listFiles()
            .orEmpty().filter {
                it.name.contains(".corrupt-")
            }
        assertTrue(quarantined.isNotEmpty())
        assertTrue(
            quarantined.any {
                it.readText() == "corrupt!!!"
            },
        )
        // A later add builds on the recovered set.
        val added = store.add(
            listOf(mark("xyzABC987_-", "SONGS")),
        )
        assertTrue(added.writeOk)
        assertEquals(2, store.load().size)
    }

    @Test fun core8CorruptBothPreservedThenFresh() {
        val (file, store) = tempStore()
        assertTrue(store.add(listOf(mark())).writeOk)
        file.writeText("bad main")
        File(file.parentFile, file.name + ".bak")
            .writeText("bad bak")
        // Nothing readable: load is empty, corrupt
        // bytes quarantined (preserved), and only
        // then may a fresh set land.
        assertTrue(store.load().isEmpty())
        val quarantined = file.parentFile.listFiles()
            .orEmpty().filter {
                it.name.contains(".corrupt-")
            }
        assertTrue(
            quarantined.any { it.readText() == "bad main" },
        )
        assertTrue(
            quarantined.any { it.readText() == "bad bak" },
        )
        val added = store.add(listOf(mark()))
        assertTrue(added.writeOk)
        assertEquals(1, store.load().size)
    }

    @Test fun core8OversizeNeverReadWhole() {
        val (file, store) = tempStore()
        file.writeText(
            "x".repeat(
                (PendingAiTagMarksPolicy.MAX_FILE_BYTES +
                    10).toInt(),
            ),
        )
        assertTrue(store.load().isEmpty())
        val quarantined = file.parentFile.listFiles()
            .orEmpty().filter {
                it.name.contains(".corrupt-")
            }
        assertTrue(quarantined.isNotEmpty())
        // Source truth: no unbounded read, no fixed
        // temp, no truncating fallback remains.
        val text = source("data/PendingAiTagMarks.kt")
        assertFalse(text.contains("file.readText()"))
        assertFalse(text.contains("\"\$FILE_NAME.tmp\""))
        assertFalse(text.contains("file.writeText("))
        assertTrue(text.contains("AiVault.readOutcome"))
        assertTrue(text.contains("AiVault.write"))
    }

    @Test fun core8SpendAndRemoveStillExact() {
        val (_, store) = tempStore()
        val now = System.currentTimeMillis()
        assertTrue(
            store.add(
                listOf(
                    mark(atMs = now - 1_000L),
                    mark("xyzABC987_-", "SONGS", now),
                ),
            ).writeOk,
        )
        // Spend exact pair only.
        assertEquals(
            1,
            store.spend(
                setOf("abcDEF123_-" to "NAAT"), now,
            ),
        )
        assertEquals(1, store.load().size)
        val kept = store.remove(
            setOf("xyzABC987_-" to "SONGS"),
        )
        assertTrue(kept.isEmpty())
        assertTrue(store.load().isEmpty())
    }

    // ---- Enh3: restore/undo prefetch trigger ----

    @Test fun enh3RefreshTriggersPrefetchWhenOptInOn() {
        val ui = source("ui/NetworkBackupSection.kt")
        val refresh = ui.substringAfter(
            "fun refreshSettingsUi()",
        ).substringBefore("fun showImportSummary")
        assertTrue(
            refresh.contains(
                "settings.podcastBacklogPrefetchEnabled",
            ),
        )
        assertTrue(refresh.contains("runBacklogPrefetch()"))
        // Gates stay fresh inside the manager.
        val manager = source(
            "download/PodcastSubscriptionManager.kt",
        )
        val prefetch = manager.substringAfter(
            "fun runBacklogPrefetch()",
        )
        assertTrue(
            prefetch.contains("backlogPrefetchEnabled()"),
        )
        assertTrue(
            prefetch.contains("prefetchBatteryAllows()"),
        )
    }
}
