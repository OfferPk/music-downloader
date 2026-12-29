package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiSongEntry
import com.offerpk.musicdownloader.ai.AiSongStatus
import com.offerpk.musicdownloader.ai.AiSongsPolicy
import com.offerpk.musicdownloader.data.BackupPodcastSubscription
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.PendingAiTagMark
import com.offerpk.musicdownloader.data.PendingAiTagMarksPolicy
import com.offerpk.musicdownloader.data.PodcastToggleUndoEntry
import com.offerpk.musicdownloader.data.RestoreUndoJournal
import com.offerpk.musicdownloader.data.RestoreUndoJournalCodec
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.data.podcastTogglePutBack
import com.offerpk.musicdownloader.data.podcastToggleUndoEntries
import com.offerpk.musicdownloader.download.AiJobOrigin
import com.offerpk.musicdownloader.download.DownloadQueueUx
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.43 slice B asal gaps:
 * Core5 corrupt AI-store mutators fail closed via
 * loadChecked (unknown is never empty; only an explicit
 * reset may clear it); Core6 QUEUED AI remove exact-
 * cancels and Wi-Fi-only retroactively tightens via the
 * persisted AI origin tag (manual copy untouched,
 * Download-Now-Anyway grant preserved); Core7 a removed
 * AI song teaches no net-positive taste, cleanup-removed
 * stays distinct; Core8 restore podcast-restriction undo
 * journal for toggles + preview disclosure, never
 * unsubscribe; Enh3 PendingAiTagMarks 30-day expiry and
 * spend on failed/cancelled.
 */
class AsalGapsV443SliceBTest {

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

    // ---- Core5: corrupt AI stores fail closed ----

    @Test fun core5EveryAiStoreMutatorFailsClosed() {
        val vault = source("ai/AiVault.kt")
        assertTrue(vault.contains("STORE_UNREADABLE"))
        assertTrue(vault.contains("fun storeUnreadable()"))

        val songs = source("ai/AiSongs.kt")
        assertTrue(songs.contains("fun loadChecked()"))
        // Save refuses over an unreadable record; only
        // the explicit reset may clear it.
        assertTrue(songs.contains("explicitReset"))
        assertTrue(songs.contains("resetLearning()"))
        // Batch stops before side effects, truthfully.
        assertTrue(songs.contains("\"store_unreadable\""))

        val ideas = source("ai/AiGeminiIdeas.kt")
        assertTrue(ideas.contains("fun loadChecked()"))
        assertTrue(ideas.contains("storeUnreadable()"))

        val keyStore = source("ai/GeminiKeyStore.kt")
        assertTrue(keyStore.contains("fun loadChecked()"))

        val record = source("ai/AiRecord.kt")
        assertTrue(record.contains("fun loadChecked()"))

        val index = source("ai/AiIndex.kt")
        assertTrue(index.contains("fun deletedKeysChecked()"))

        val ui = source("ui/AiUi.kt")
        assertTrue(ui.contains("R.string.ai_reason_store_unreadable"))
        assertTrue(res("values/strings.xml")
            .contains("ai_reason_store_unreadable"))
        assertTrue(res("values-ur/strings.xml")
            .contains("ai_reason_store_unreadable"))
    }

    @Test fun core5NoMutatorLoadsEmptyFallback() {
        // The empty-fallback load() must not feed a save:
        // every store file routes mutators through the
        // checked read (counts, not one token presence).
        for (rel in listOf(
            "ai/AiSongs.kt", "ai/AiGeminiIdeas.kt",
            "ai/GeminiKeyStore.kt", "ai/AiRecord.kt",
            "ai/AiIndex.kt",
        )) {
            val text = source(rel)
            val checked = Regex("loadChecked|deletedKeysChecked")
                .findAll(text).count()
            assertTrue("$rel checked reads=$checked", checked >= 3)
        }
    }

    // ---- Core6: AI origin identity ----

    @Test fun core6AiJobOriginValidatesExactly() {
        assertEquals(
            AiJobOrigin("abcDEF123_-", ContentCategory.SONGS),
            AiJobOrigin.of("abcDEF123_-", ContentCategory.SONGS),
        )
        assertNull(AiJobOrigin.of(null, ContentCategory.SONGS))
        assertNull(AiJobOrigin.of("abcDEF123_-", null))
        assertNull(AiJobOrigin.of("bad id!", ContentCategory.SONGS))
        assertNull(AiJobOrigin.of("short", ContentCategory.NAAT))
        // Categories never mix: same id, other section,
        // is a different origin.
        assertTrue(
            AiJobOrigin.of("abcDEF123_-", ContentCategory.SONGS) !=
                AiJobOrigin.of("abcDEF123_-", ContentCategory.NAAT),
        )
    }

    @Test fun core6PendingV6RoundTripsIdentityAndGrant() {
        val origin = AiJobOrigin("abcDEF123_-", ContentCategory.NAAT)
        val job = DownloadQueueUx.PendingJob(
            owner = "youtube",
            url = "https://www.youtube.com/watch?v=abcDEF123_-",
            category = ContentCategory.NAAT,
            options = "yt:high",
            gateOverride = true,
            gateOverrideAtMs = 1_700_000_000_000L,
            heldGate = DownloadQueueUx.HeldGate.WIFI,
            heldAtMs = 1_700_000_100_000L,
            wifiOnly = true,
            aiOrigin = origin,
            manualAsk = true,
        )
        val encoded = DownloadQueueUx.encodePending(listOf(job))
        assertTrue(encoded.startsWith("v6|"))
        val decoded = DownloadQueueUx.decodePending(encoded)
        assertEquals(listOf(job), decoded)
    }

    @Test fun core6PlainPendingKeepsLegacyLine() {
        val job = DownloadQueueUx.PendingJob(
            owner = "youtube",
            url = "https://www.youtube.com/watch?v=abcDEF123_-",
            category = ContentCategory.SONGS,
        )
        val encoded = DownloadQueueUx.encodePending(listOf(job))
        assertFalse(encoded.startsWith("v6|"))
        assertEquals(listOf(job), DownloadQueueUx.decodePending(encoded))
    }

    @Test fun core6FailedV6RoundTripsIdentity() {
        val job = DownloadQueueUx.FailedJob(
            owner = "youtube",
            url = "https://www.youtube.com/watch?v=abcDEF123_-",
            category = ContentCategory.QAWWALI,
            message = "boom",
            label = "Track",
            gateOverride = true,
            gateOverrideAtMs = 1_700_000_000_000L,
            wifiOnly = true,
            aiOrigin = AiJobOrigin(
                "abcDEF123_-", ContentCategory.QAWWALI,
            ),
            manualAsk = false,
            finishedAtMs = 1_700_000_200_000L,
        )
        val encoded = DownloadQueueUx.encodeFailed(listOf(job))
        assertTrue(encoded.startsWith("v6|"))
        assertEquals(listOf(job), DownloadQueueUx.decodeFailed(encoded))
    }

    @Test fun core6MergeKeepsOriginManualAskGrantWifi() {
        val url = "https://www.youtube.com/watch?v=abcDEF123_-"
        val aiCopy = DownloadQueueUx.PendingJob(
            owner = "youtube", url = url,
            category = ContentCategory.SONGS,
            wifiOnly = true,
            aiOrigin = AiJobOrigin("abcDEF123_-", ContentCategory.SONGS),
        )
        val manualCopy = DownloadQueueUx.PendingJob(
            owner = "youtube", url = url,
            category = ContentCategory.SONGS,
            gateOverride = true,
            gateOverrideAtMs = 1_700_000_000_000L,
            manualAsk = true,
        )
        val merged = DownloadQueueUx.mergePendingCopies(aiCopy, manualCopy)
        assertEquals(aiCopy.aiOrigin, merged.aiOrigin)
        assertTrue(merged.manualAsk)
        assertTrue(merged.gateOverride)
        assertEquals(1_700_000_000_000L, merged.gateOverrideAtMs)
        assertTrue(merged.wifiOnly)
    }

    @Test fun core6CancelAndTightenGuardManualCopies() {
        val queue = source("download/DownloadQueue.kt")
        // Exact origin + no manual ask, pending + backoff.
        assertTrue(queue.contains("fun cancelAiQueued(origin: AiJobOrigin)"))
        assertTrue(queue.contains("match(task) && !task.manualAsk"))
        assertTrue(queue.contains("match(it) && !it.manualAsk"))
        // Tighten sets only the flag on AI/no-manual jobs;
        // the grant fields are never rewritten here.
        val tighten = queue.substringAfter("fun tightenAiWifiOnly()")
            .substringBefore("fun spendAiTagMarks")
        assertTrue(tighten.contains("task.aiOrigin != null"))
        assertTrue(tighten.contains("!task.manualAsk"))
        assertTrue(tighten.contains("task.wifiOnly = true"))
        assertFalse(tighten.contains("gateOverride ="))

        val engine = source("download/DownloadEngine.kt")
        assertTrue(engine.contains("fun cancelAiQueued(origin: AiJobOrigin?)"))
        assertTrue(engine.contains("fun tightenAiWifiOnly()"))
        // Warned tap keeps origin and becomes a manual ask.
        assertTrue(engine.contains("aiOrigin = waitingOrigin"))
        assertTrue(engine.contains("manualAsk = true"))

        val ui = source("ui/AiUi.kt")
        // Remove cancels exactly; AI-off cancels all AI;
        // Wi-Fi-on tightens retroactively.
        assertTrue(ui.contains(".cancelAiQueued("))
        assertTrue(ui.contains(".cancelAiQueued(null)"))
        assertTrue(ui.contains(".tightenAiWifiOnly()"))

        val songs = source("ai/AiSongs.kt")
        assertTrue(songs.contains("aiOrigin = AiJobOrigin.of("))
    }

    // ---- Core7: removed AI song taste cap ----

    private fun librarySong(
        id: Long,
        videoId: String,
        category: String = "SONGS",
    ) = Song(
        id = id,
        videoId = videoId,
        title = "Dil Mohabbat Party Anthem",
        uploader = "Artist A",
        durationSec = 240,
        filePath = "/music/$videoId.mp3",
        thumbnailPath = null,
        isFavourite = true,
        category = category,
        playCount = 50,
    )

    private fun removedEntry(
        videoId: String,
        reason: String,
        category: ContentCategory = ContentCategory.SONGS,
    ) = AiSongEntry(
        videoId = videoId,
        title = "Dil Mohabbat Party Anthem",
        artist = "Artist A",
        category = category,
        day = "2026-12-29",
        status = AiSongStatus.REMOVED,
        addedAtMs = 1_000L,
        removedReason = reason,
        removedAtMs = 2_000L,
    )

    @Test fun core7UserRemovedTeachesNoPositiveTaste() {
        val now = 100L * 24 * 60 * 60 * 1000
        for (reason in listOf(AiSongEntry.REASON_USER, "")) {
            val profile = AiSongsPolicy.profiles(
                listOf(librarySong(1, "removedVid1")),
                listOf(removedEntry("removedVid1", reason)),
                emptyList(),
                playlistNamesBySongId = mapOf(1L to listOf("Party")),
                nowMs = now,
            ).first { it.category == ContentCategory.SONGS }
            // Favourite + 50 plays + playlist must not
            // outvote the removal: no net-positive signal.
            assertTrue(
                "reason=$reason artists=${profile.artists}",
                profile.artists.all { it.second <= 0.0 },
            )
            assertTrue(profile.moods.all { it.second <= 0.0 })
            assertTrue(profile.titleWords.all { it.second <= 0.0 })
            assertTrue(profile.weight <= 0.0)
        }
    }

    @Test fun core7CleanupRemovedKeepsRealEvidence() {
        val now = 100L * 24 * 60 * 60 * 1000
        val profile = AiSongsPolicy.profiles(
            listOf(librarySong(1, "cleanupVid1")),
            listOf(
                removedEntry(
                    "cleanupVid1", AiSongEntry.REASON_CLEANUP,
                ),
            ),
            emptyList(),
            playlistNamesBySongId = mapOf(1L to listOf("Party")),
            nowMs = now,
        ).first { it.category == ContentCategory.SONGS }
        assertTrue(profile.artists.any { it.second > 0.0 })
        assertTrue(profile.weight > 0.0)
    }

    @Test fun core7OtherCategoryCopyUnaffected() {
        val now = 100L * 24 * 60 * 60 * 1000
        val profiles = AiSongsPolicy.profiles(
            listOf(
                librarySong(1, "sharedVid01", "SONGS"),
                librarySong(2, "sharedVid01", "NAAT"),
            ),
            listOf(
                removedEntry(
                    "sharedVid01", AiSongEntry.REASON_USER,
                ),
            ),
            emptyList(),
            nowMs = now,
        )
        val naat = profiles.first {
            it.category == ContentCategory.NAAT
        }
        assertTrue(naat.artists.any { it.second > 0.0 })
    }

    // ---- Core8: podcast restriction undo ----

    private fun sub(
        url: String,
        auto: Boolean,
        wifi: Boolean,
    ) = BackupPodcastSubscription(
        url = url, autoDownload = auto, autoWifiOnly = wifi,
    )

    @Test fun core8UndoEntriesRestrictOnlyNeverNew() {
        val existing = listOf(
            sub("https://www.youtube.com/@show-a/videos", auto = true, wifi = false),
            sub("https://www.youtube.com/@show-b/videos", auto = false, wifi = true),
        )
        val backup = listOf(
            // Tightens a: auto off + wifi on.
            sub("https://www.youtube.com/@show-a/videos", auto = false, wifi = true),
            // Loosening attempt on b: never applied,
            // never journalled.
            sub("https://www.youtube.com/@show-b/videos", auto = true, wifi = false),
            // Brand-new subscription: added by restore,
            // never journalled (undo never unsubscribes).
            sub("https://www.youtube.com/@show-new/videos", auto = true, wifi = false),
        )
        val entries = podcastToggleUndoEntries(existing, backup)
        assertEquals(1, entries.size)
        val entry = entries.single()
        assertEquals("https://www.youtube.com/@show-a/videos", entry.url)
        assertTrue(entry.beforeAutoDownload)
        assertFalse(entry.beforeAutoWifiOnly)
        assertFalse(entry.afterAutoDownload)
        assertTrue(entry.afterAutoWifiOnly)
    }

    @Test fun core8DuplicateBackupMostRestrictiveWins() {
        val existing = listOf(
            sub("https://www.youtube.com/@show-a/videos", auto = true, wifi = false),
        )
        val backup = listOf(
            sub("https://www.youtube.com/@show-a/videos", auto = true, wifi = false),
            sub("https://www.youtube.com/@show-a/videos", auto = false, wifi = true),
        )
        val entries = podcastToggleUndoEntries(existing, backup)
        assertEquals(1, entries.size)
        assertFalse(entries.single().afterAutoDownload)
        assertTrue(entries.single().afterAutoWifiOnly)
    }

    @Test fun core8PutBackGuardedPerToggle() {
        val entry = PodcastToggleUndoEntry(
            url = "https://www.youtube.com/@show-a/videos",
            beforeAutoDownload = true,
            beforeAutoWifiOnly = false,
            afterAutoDownload = false,
            afterAutoWifiOnly = true,
        )
        // Still at restore-applied values: both go back.
        val full = podcastTogglePutBack(entry, false, true)
        assertEquals(true, full.autoDownload)
        assertEquals(false, full.autoWifiOnly)
        assertTrue(full.applies)
        // User already put auto back themselves: leave
        // it, wifi still returns.
        val partial = podcastTogglePutBack(entry, true, true)
        assertNull(partial.autoDownload)
        assertEquals(false, partial.autoWifiOnly)
        // Already fully back: nothing applies.
        val done = podcastTogglePutBack(entry, true, false)
        assertFalse(done.applies)
    }

    @Test fun core8JournalCodecRoundTripsTogglesOnly() {
        val journal = RestoreUndoJournal(
            restoredAt = 1_700_000_000_000L,
            podcastToggles = listOf(
                PodcastToggleUndoEntry(
                    url = "https://www.youtube.com/@show-a/videos",
                    beforeAutoDownload = true,
                    beforeAutoWifiOnly = false,
                    afterAutoDownload = false,
                    afterAutoWifiOnly = true,
                ),
            ),
        )
        // Restrict-only restore is a real undo offer.
        assertFalse(journal.isEmpty)
        assertEquals(1, journal.changeCount)
        val decoded = RestoreUndoJournalCodec.decode(
            RestoreUndoJournalCodec.encode(journal),
        )
        assertNotNull(decoded)
        assertEquals(journal.podcastToggles, decoded!!.podcastToggles)
    }

    @Test fun core8PreviewDisclosesAndUndoNeverUnsubscribes() {
        val section = source("ui/NetworkBackupSection.kt")
        assertTrue(
            section.contains("backup_preview_podcast_undo_note"),
        )
        assertTrue(
            section.contains("backup_undo_summary_podcast_toggles"),
        )
        val export = source("data/BackupExport.kt")
        assertTrue(export.contains("podcastToggleUndoEntries("))
        assertTrue(export.contains("podcastTogglePutBack("))
        val manager = source("download/PodcastSubscriptionManager.kt")
        assertTrue(manager.contains("fun restoreToggleUndo("))
        // The undo door never subscribes/unsubscribes.
        val undo = manager.substringAfter("fun restoreToggleUndo(")
        assertFalse(undo.contains("unsubscribe("))
        assertTrue(res("values/strings.xml")
            .contains("Undo never removes a podcast subscription"))
        assertTrue(res("values-ur/strings.xml")
            .contains("backup_preview_podcast_undo_note"))
    }

    // ---- Enh3: pending AI-tag mark expiry + spend ----

    private fun mark(
        videoId: String,
        category: String = "SONGS",
        atMs: Long,
    ) = PendingAiTagMark(videoId, category, atMs)

    @Test fun enh3ThirtyDayExpiryBoundary() {
        val born = 1_700_000_000_000L
        val m = mark("abcDEF123_-", atMs = born)
        assertFalse(
            PendingAiTagMarksPolicy.isExpired(
                m, born + PendingAiTagMarksPolicy.EXPIRY_MS,
            ),
        )
        assertTrue(
            PendingAiTagMarksPolicy.isExpired(
                m, born + PendingAiTagMarksPolicy.EXPIRY_MS + 1,
            ),
        )
        // Legacy no-timestamp mark reads expired.
        assertTrue(
            PendingAiTagMarksPolicy.isExpired(
                mark("abcDEF123_-", atMs = 0L), born,
            ),
        )
        // Future-dated mark is not expired by that alone.
        assertFalse(
            PendingAiTagMarksPolicy.isExpired(
                mark("abcDEF123_-", atMs = born + 60_000L), born,
            ),
        )
    }

    @Test fun enh3DecodeAndMergePruneExpired() {
        val now = 1_700_000_000_000L
        val fresh = mark("freshVid001", atMs = now - 1_000L)
        val stale = mark(
            "staleVid001",
            atMs = now - PendingAiTagMarksPolicy.EXPIRY_MS - 1,
        )
        val text = PendingAiTagMarksPolicy.encode(listOf(fresh, stale))
        assertEquals(
            listOf(fresh),
            PendingAiTagMarksPolicy.decode(text, nowMs = now),
        )
        assertEquals(
            listOf(fresh),
            PendingAiTagMarksPolicy.merge(
                listOf(stale), listOf(fresh), nowMs = now,
            ),
        )
    }

    @Test fun enh3SpendExactPairOnlyAndFreshReofferKept() {
        val terminalAt = 1_700_000_100_000L
        val waiting = mark("abcDEF123_-", "SONGS", terminalAt - 1_000L)
        val otherCategory = mark("abcDEF123_-", "NAAT", terminalAt - 1_000L)
        val otherSong = mark("otherVid001", "SONGS", terminalAt - 1_000L)
        val pairs = setOf("abcDEF123_-" to "SONGS")
        val left = PendingAiTagMarksPolicy.afterSpend(
            listOf(waiting, otherCategory, otherSong),
            pairs, terminalAt,
        )
        assertEquals(listOf(otherCategory, otherSong), left)
        // A mark created after the terminal moment is a
        // fresh re-offer and must not spend.
        val reoffer = mark("abcDEF123_-", "SONGS", terminalAt + 1_000L)
        assertEquals(
            listOf(reoffer),
            PendingAiTagMarksPolicy.afterSpend(
                listOf(reoffer), pairs, terminalAt,
            ),
        )
        assertTrue(
            PendingAiTagMarksPolicy.spendable(
                listOf(waiting), pairs, terminalAt,
            ).isNotEmpty(),
        )
    }

    @Test fun enh3TerminalHooksSpendMarks() {
        val queue = source("download/DownloadQueue.kt")
        assertTrue(queue.contains("fun spendAiTagMarks("))
        assertTrue(queue.contains("fun spendAiTagMarkPairs("))
        val engine = source("download/DownloadEngine.kt")
        // Waiting/held cancels spend; start/drain removal
        // must not (the job is alive).
        assertTrue(engine.contains("spendWaitingMark(waiting)"))
        assertTrue(engine.contains("spendMark: Boolean = true"))
        assertTrue(engine.contains("spendMark = false"))
        val marks = source("data/PendingAiTagMarks.kt")
        assertTrue(marks.contains("fun spend("))
        assertTrue(marks.contains("EXPIRY_MS"))
    }

    @Test fun enUrStringParity() {
        val en = res("values/strings.xml")
        val ur = res("values-ur/strings.xml")
        fun names(text: String) = Regex("<string name=\"([^\"]+)\"")
            .findAll(text).map { it.groupValues[1] }.toList()
        assertEquals(names(en).size, names(ur).size)
        assertEquals(names(en).toSet(), names(ur).toSet())
    }
}
