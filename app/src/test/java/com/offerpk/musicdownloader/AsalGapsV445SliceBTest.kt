package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiSongEntry
import com.offerpk.musicdownloader.ai.AiSongStatus
import com.offerpk.musicdownloader.ai.AiSongsPolicy
import com.offerpk.musicdownloader.data.BackupPrivacyMerge
import com.offerpk.musicdownloader.data.BackupSettings
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.PendingAiTagMarksPolicy
import com.offerpk.musicdownloader.data.PendingAiTagMarksStore
import com.offerpk.musicdownloader.data.countSettingsChanges
import com.offerpk.musicdownloader.data.effectiveBackupSettings
import com.offerpk.musicdownloader.download.AiJobOrigin
import com.offerpk.musicdownloader.download.PodcastDownloadStatus
import com.offerpk.musicdownloader.download.PodcastEpisode
import com.offerpk.musicdownloader.download.PodcastEpisodePlanner
import com.offerpk.musicdownloader.download.PodcastEpisodeStoreCodec
import com.offerpk.musicdownloader.download.PodcastForegroundPolicy
import com.offerpk.musicdownloader.download.PodcastQueueJobs
import com.offerpk.musicdownloader.download.PodcastWifiParkPolicy
import com.offerpk.musicdownloader.playback.RadioBrowser
import com.offerpk.musicdownloader.playback.RadioCacheEntry
import com.offerpk.musicdownloader.playback.RadioStation
import java.io.File
import java.net.URLEncoder
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.45 slice B asal gaps:
 * Core 5 podcast prefetch forced Wi-Fi separate flag.
 * Core 6 backup prefetch restrictive AND-merge.
 * Core 7 AI queue user terminal cancel fails entry.
 * Enh 1 radio heal refreshes browse cache + screen list.
 * Enh 2 pending AI-tag marks before submit.
 */
class AsalGapsV445SliceBTest {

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

    // ---- Core 5: forced Wi-Fi separate flag ----

    private val showUrl = "https://www.youtube.com/@show/videos"

    private fun episode(
        id: String,
        status: PodcastDownloadStatus =
            PodcastDownloadStatus.NOT_DOWNLOADED,
        autoWifi: Boolean = false,
        forced: Boolean = false,
        autoQueued: Boolean = false,
        source: String = showUrl,
    ) = PodcastEpisode(
        id = id,
        url = "https://www.youtube.com/watch?v=$id",
        title = "Ep $id",
        status = status,
        autoWifiOnly = autoWifi,
        forcedWifiOnly = forced,
        autoQueued = autoQueued,
        sourceSubscriptionUrl = source,
    )

    @Test fun core5ForceEnqueueSetsBothFlags() {
        val queued = PodcastEpisodePlanner.enqueue(
            listOf(episode("ep123456789")),
            "ep123456789",
            wifiOnly = false, metered = true,
            forceWifiOnly = true, autoQueued = true,
        ).single()
        assertTrue(queued.autoWifiOnly)
        assertTrue(queued.forcedWifiOnly)
        assertEquals(
            PodcastDownloadStatus.WAITING_WIFI, queued.status,
        )
        // Already-queued upgrade sets both too.
        val upgraded = PodcastEpisodePlanner.enqueue(
            listOf(
                episode(
                    "ep123456789",
                    PodcastDownloadStatus.QUEUED,
                    autoQueued = true,
                ),
            ),
            "ep123456789",
            wifiOnly = false, metered = false,
            forceWifiOnly = true, autoQueued = true,
        ).single()
        assertTrue(upgraded.autoWifiOnly)
        assertTrue(upgraded.forcedWifiOnly)
    }

    @Test fun core5ClearShowRuleKeepsForcedWaiting() {
        val forced = episode(
            "forced12345",
            PodcastDownloadStatus.WAITING_WIFI,
            autoWifi = true, forced = true, autoQueued = true,
        )
        val plain = episode(
            "plain123456",
            PodcastDownloadStatus.WAITING_WIFI,
            autoWifi = true, autoQueued = true,
        )
        val otherShow = episode(
            "other123456",
            PodcastDownloadStatus.WAITING_WIFI,
            autoWifi = true, forced = true,
            source = "https://www.youtube.com/@other/videos",
        )
        val cleared = PodcastEpisodePlanner.clearAutoWifiOnly(
            listOf(forced, plain, otherShow), showUrl,
        )
        // Forced: show rule gone, promise + waiting stay.
        assertFalse(cleared[0].autoWifiOnly)
        assertTrue(cleared[0].forcedWifiOnly)
        assertEquals(
            PodcastDownloadStatus.WAITING_WIFI,
            cleared[0].status,
        )
        // Plain show-rule row releases as before.
        assertFalse(cleared[1].autoWifiOnly)
        assertEquals(
            PodcastDownloadStatus.QUEUED, cleared[1].status,
        )
        // Another show untouched.
        assertEquals(otherShow, cleared[2])
    }

    @Test fun core5GatesCheckAutoOrForced() {
        val forcedOnly = episode(
            "forced12345",
            PodcastDownloadStatus.WAITING_WIFI,
            forced = true, autoQueued = true,
        )
        // nextToDownload: forced alone holds on metered.
        assertNull(
            PodcastEpisodePlanner.nextToDownload(
                listOf(forcedOnly),
                wifiOnly = false, metered = true,
            ),
        )
        assertEquals(
            "forced12345",
            PodcastEpisodePlanner.nextToDownload(
                listOf(forcedOnly),
                wifiOnly = false, metered = false,
            )?.id,
        )
        // Mid-download pause + park confirm honour forced.
        val downloading = forcedOnly.copy(
            status = PodcastDownloadStatus.DOWNLOADING,
        )
        assertTrue(
            PodcastEpisodePlanner.shouldPauseForMetered(
                downloading,
                globalWifiOnly = false, metered = true,
            ),
        )
        assertTrue(
            PodcastWifiParkPolicy.parkConfirmed(
                armedEpisodeId = downloading.id,
                activeEpisodeId = downloading.id,
                episodeNow = downloading,
                globalWifiOnlyNow = false,
                meteredNow = true,
            ),
        )
        // Foreground service is not kept alive by a
        // forced-only waiting row on metered data.
        assertNull(
            PodcastForegroundPolicy.from(
                listOf(forcedOnly),
                wifiBlocked = false, metered = true,
            ),
        )
        // Queue card Wi-Fi truth includes forced.
        val job = PodcastQueueJobs.fromEpisodes(
            listOf(forcedOnly),
        ).single()
        assertTrue(job.autoWifiOnly)
    }

    @Test fun core5ManualTapClearsBothOverrideKeepsBoth() {
        val waiting = episode(
            "forced12345",
            PodcastDownloadStatus.WAITING_WIFI,
            autoWifi = true, forced = true, autoQueued = true,
        )
        // Explicit manual tap: both clear, starts queued
        // even on metered data (Chief's will).
        val manual = PodcastEpisodePlanner.enqueue(
            listOf(waiting), waiting.id,
            wifiOnly = false, metered = true,
        ).single()
        assertFalse(manual.autoWifiOnly)
        assertFalse(manual.forcedWifiOnly)
        assertEquals(
            PodcastDownloadStatus.QUEUED, manual.status,
        )
        // Manual tap on an already-queued forced row too.
        val queuedManual = PodcastEpisodePlanner.enqueue(
            listOf(
                waiting.copy(
                    status = PodcastDownloadStatus.QUEUED,
                ),
            ),
            waiting.id,
            wifiOnly = false, metered = true,
        ).single()
        assertFalse(queuedManual.autoWifiOnly)
        assertFalse(queuedManual.forcedWifiOnly)
        // Download Now Anyway (schedule override) keeps
        // both and still waits for Wi-Fi.
        val override = PodcastEpisodePlanner.enqueue(
            listOf(waiting), waiting.id,
            wifiOnly = false, metered = true,
            keepAutoWifiOnly = true, scheduleOverride = true,
        ).single()
        assertTrue(override.autoWifiOnly)
        assertTrue(override.forcedWifiOnly)
        assertEquals(
            PodcastDownloadStatus.WAITING_WIFI,
            override.status,
        )
        // Auto re-queue without force keeps the forced
        // promise and waits on metered data.
        val auto = PodcastEpisodePlanner.enqueue(
            listOf(
                waiting.copy(
                    status =
                    PodcastDownloadStatus.NOT_DOWNLOADED,
                    autoWifiOnly = false,
                ),
            ),
            waiting.id,
            wifiOnly = false, metered = true,
            autoQueued = true,
        ).single()
        assertFalse(auto.autoWifiOnly)
        assertTrue(auto.forcedWifiOnly)
        assertEquals(
            PodcastDownloadStatus.WAITING_WIFI, auto.status,
        )
    }

    @Test fun core5CodecAppendsForcedLegacyDefaultsFalse() {
        val forced = episode(
            "forced12345",
            PodcastDownloadStatus.WAITING_WIFI,
            autoWifi = true, forced = true, autoQueued = true,
        )
        val encoded = PodcastEpisodeStoreCodec.encode(
            listOf(forced),
        )
        // Forced rides at field 17; v4.46 appended
        // category/source as fields 18/19 after it.
        assertEquals(
            "true", encoded.split("\t")[16],
        )
        assertEquals(
            forced,
            PodcastEpisodeStoreCodec.decode(encoded).single(),
        )
        // Legacy 16-field row: no forced field, decodes
        // false and the show toggle releases it exactly
        // as before.
        val legacy = listOf(
            "legacy12345",
            "https://www.youtube.com/watch?v=legacy12345",
            "Legacy", "Show", "0", "0", "false",
            "WAITING_WIFI", "", "0", "0", "true", showUrl,
            "false", "true", "false",
        ).joinToString("\t") {
            URLEncoder.encode(it, "UTF-8")
        }
        val decoded =
            PodcastEpisodeStoreCodec.decode(legacy).single()
        assertTrue(decoded.autoWifiOnly)
        assertFalse(decoded.forcedWifiOnly)
        val released = PodcastEpisodePlanner
            .clearAutoWifiOnly(listOf(decoded), showUrl)
            .single()
        assertEquals(
            PodcastDownloadStatus.QUEUED, released.status,
        )
    }

    // ---- Core 6: backup prefetch restrictive ----

    @Test fun core6BackupNeverTurnsPrefetchOn() {
        val name = "podcastBacklogPrefetchEnabled"
        // Phone off / missing + backup on: stays off.
        assertEquals(
            false, BackupPrivacyMerge.effective(name, false, true),
        )
        assertEquals(
            false, BackupPrivacyMerge.effective(name, null, true),
        )
        // Phone on + backup off: restrictive off wins.
        assertEquals(
            false, BackupPrivacyMerge.effective(name, true, false),
        )
        // Both on: stays on. Backup silent: nothing.
        assertEquals(
            true, BackupPrivacyMerge.effective(name, true, true),
        )
        assertNull(
            BackupPrivacyMerge.effective(name, true, null),
        )
        // The AI enabled switches keep their old
        // missing-default (true) — only the opt-in
        // changed.
        assertEquals(
            true,
            BackupPrivacyMerge.effective(
                "aiDailySongsEnabled", null, true,
            ),
        )
    }

    @Test fun core6EffectiveSettingsOneValueEverywhere() {
        val current = BackupSettings(
            podcastBacklogPrefetchEnabled = false,
        )
        val backup = BackupSettings(
            podcastBacklogPrefetchEnabled = true,
        )
        val effective = effectiveBackupSettings(current, backup)
        // Preview/journal/apply all read this effective
        // value: no promised change, nothing lands on.
        assertEquals(
            false, effective.podcastBacklogPrefetchEnabled,
        )
        assertEquals(
            0, countSettingsChanges(effective, current),
        )
        // Restrictive off is a real, counted change.
        val on = BackupSettings(
            podcastBacklogPrefetchEnabled = true,
        )
        val off = BackupSettings(
            podcastBacklogPrefetchEnabled = false,
        )
        val restricted = effectiveBackupSettings(on, off)
        assertEquals(
            false, restricted.podcastBacklogPrefetchEnabled,
        )
        assertEquals(1, countSettingsChanges(restricted, on))
        // Absent in backup: stays absent, never applies.
        assertNull(
            effectiveBackupSettings(
                on, BackupSettings(),
            ).podcastBacklogPrefetchEnabled,
        )
        // Apply path merges through the same policy.
        val export = source("data/BackupExport.kt")
        assertTrue(
            export.contains(
                "\"podcastBacklogPrefetchEnabled\"",
            ),
        )
        assertTrue(
            source("data/BackupRestore.kt").contains(
                "podcastBacklogPrefetchEnabled = bool(",
            ),
        )
    }

    // ---- Core 7: AI queue user terminal cancel ----

    private fun aiEntry(
        id: String,
        category: ContentCategory = ContentCategory.SONGS,
        status: AiSongStatus = AiSongStatus.QUEUED,
        attempts: Int = 1,
    ) = AiSongEntry(
        videoId = id,
        title = "Song $id",
        artist = "Artist",
        category = category,
        day = "2026-12-28",
        status = status,
        attempts = attempts,
    )

    @Test fun core7UserCancelFailsEntryTerminally() {
        val origin = AiJobOrigin.of(
            "song1234567", ContentCategory.SONGS,
        )!!
        val entries = listOf(
            aiEntry("song1234567"),
            // Same video, other category: untouched.
            aiEntry(
                "song1234567", ContentCategory.NAAT,
            ),
            // Landed / removed / failed: untouched.
            aiEntry(
                "landed12345",
                status = AiSongStatus.DOWNLOADED,
            ),
            aiEntry(
                "removed1234",
                status = AiSongStatus.REMOVED,
            ),
        )
        val next = AiSongsPolicy.markUserCancelled(
            entries, setOf(origin),
        )
        assertEquals(AiSongStatus.FAILED, next[0].status)
        assertEquals(
            AiSongEntry.FAILED_CANCELLED, next[0].failedReason,
        )
        assertTrue(
            next[0].attempts >= AiSongsPolicy.MAX_ATTEMPTS,
        )
        assertEquals(entries[1], next[1])
        assertEquals(entries[2], next[2])
        assertEquals(entries[3], next[3])
        // It never comes back: not retryable on a later
        // day, and the cancelled cause survives JSON.
        assertTrue(
            AiSongsPolicy.retryable(
                next, today = "2026-12-29",
                forcedCategory = null,
            ).none {
                it.videoId == "song1234567" &&
                    it.category == ContentCategory.SONGS
            },
        )
        val roundTrip = AiSongEntry.fromJson(next[0].toJson())!!
        assertEquals(
            AiSongEntry.FAILED_CANCELLED,
            roundTrip.failedReason,
        )
        // Empty origins: identity.
        assertEquals(
            entries,
            AiSongsPolicy.markUserCancelled(
                entries, emptySet(),
            ),
        )
    }

    @Test fun core7ManualCopyNeverFailsEntry() {
        val origin = AiJobOrigin.of(
            "song1234567", ContentCategory.SONGS,
        )!!
        // AI job without manual ask: eligible.
        assertEquals(
            origin,
            AiSongsPolicy.userCancelOrigin(origin, false),
        )
        // Manual ask copy: never eligible.
        assertNull(
            AiSongsPolicy.userCancelOrigin(origin, true),
        )
        // No AI origin: never eligible.
        assertNull(
            AiSongsPolicy.userCancelOrigin(null, false),
        )
    }

    @Test fun core7PathsWiredAiOffAndRemoveUnchanged() {
        val queue = source("download/DownloadQueue.kt")
        // User paths hook the terminal fail...
        assertTrue(queue.contains("markAiUserCancelledTasks"))
        // ...but the AI-off/Remove bulk path does not.
        val bulk = queue.substringAfter(
            "private fun cancelAiQueuedMatching",
        ).substringBefore("fun tightenAiWifiOnly")
        assertFalse(bulk.contains("markAiUserCancelled"))
        val engine = source("download/DownloadEngine.kt")
        // Held user cancel + waiting user cancel hook;
        // the AI cancel entry point does not.
        assertTrue(engine.contains("userCancel: Boolean"))
        val aiCancel = engine.substringAfter(
            "fun cancelAiQueued(origin: AiJobOrigin?)",
        ).substringBefore("fun tightenAiWifiOnly")
        assertFalse(aiCancel.contains("markHeldUserCancelled"))
        assertFalse(aiCancel.contains("markAiUserCancelled"))
        // No tombstone / taste write in the store path.
        val store = source("ai/AiSongs.kt")
            .substringAfter("fun markUserCancelled(")
            .substringBefore("fun remove(")
        assertFalse(store.contains("addTombstone"))
        assertFalse(store.contains("REASON_USER"))
        // Cancelled cause has EN + UR wording.
        assertTrue(
            res("values/strings.xml").contains(
                "v445b_ai_failed_reason_cancelled",
            ),
        )
        assertTrue(
            res("values-ur/strings.xml").contains(
                "v445b_ai_failed_reason_cancelled",
            ),
        )
    }

    // ---- Enh 1: radio heal cache + screen list ----

    private fun station(
        uuid: String,
        url: String,
        name: String = "Station $uuid",
    ) = RadioStation(
        uuid = uuid, name = name, country = "Pakistan",
        tags = "", language = "urdu", streamUrl = url,
        favicon = null, bitrate = 64, codec = "MP3",
        votes = 10,
    )

    @Test fun enh1HealRefreshesCacheRowOnly() {
        val dead = "https://dead.example/stream"
        val healed = station(
            "uuid-1", "https://live.example/stream",
        ).copy(bitrate = 128, codec = "AAC")
        val entryA = RadioCacheEntry(
            key = "PK|ALL|", savedAtMs = 111L,
            stations = listOf(
                station("uuid-9", "https://other.example/s"),
                station("uuid-1", dead),
            ),
            hasMore = true, nextOffset = 40,
            pageStep = 20, partial = false,
        )
        // Same dead URL under another uuid also heals.
        val entryB = RadioCacheEntry(
            key = "ALL|NEWS|", savedAtMs = 222L,
            stations = listOf(station("uuid-2", dead)),
        )
        val entryC = RadioCacheEntry(
            key = "PK|URDU|", savedAtMs = 333L,
            stations = listOf(
                station("uuid-3", "https://fine.example/s"),
            ),
        )
        val next = RadioBrowser.refreshCache(
            listOf(entryA, entryB, entryC), healed, dead,
        )
        // Order/count/savedAt/pagination unchanged.
        assertEquals(
            listOf("PK|ALL|", "ALL|NEWS|", "PK|URDU|"),
            next.map { it.key },
        )
        assertEquals(111L, next[0].savedAtMs)
        assertEquals(40, next[0].nextOffset)
        assertTrue(next[0].hasMore)
        assertEquals(2, next[0].stations.size)
        // Untouched row byte-identical, healed row live.
        assertEquals(entryA.stations[0], next[0].stations[0])
        assertEquals(
            "https://live.example/stream",
            next[0].stations[1].streamUrl,
        )
        assertEquals(128, next[0].stations[1].bitrate)
        assertEquals(
            "https://live.example/stream",
            next[1].stations[0].streamUrl,
        )
        // No-match entry returned untouched (no write).
        assertEquals(entryC, next[2])
        // Blank healed URL changes nothing.
        assertEquals(
            listOf(entryA),
            RadioBrowser.refreshCache(
                listOf(entryA),
                healed.copy(streamUrl = ""), dead,
            ),
        )
    }

    @Test fun enh1ScreenListAdoptsHealedUrl() {
        val dead = "https://dead.example/stream"
        val shown = listOf(
            station("uuid-1", dead),
            station("uuid-9", "https://other.example/s"),
        )
        val sources = listOf(
            station("uuid-1", "https://live.example/stream"),
        )
        val adopted = RadioBrowser.adoptHealedStations(
            shown, sources,
        )
        assertEquals(
            "https://live.example/stream",
            adopted[0].streamUrl,
        )
        assertEquals(shown[1], adopted[1])
        assertEquals(shown.size, adopted.size)
        // Service writes cache only when a row changed;
        // screen adopts into its stations list.
        val service = source("playback/PlaybackService.kt")
        assertTrue(service.contains("refreshCache"))
        assertTrue(
            service.contains("mergedCache != freshCache"),
        )
        val screen = source("ui/ToolsStudioNewScreens.kt")
        assertTrue(screen.contains("adoptHealedStations"))
        assertTrue(screen.contains("stations = adopted"))
    }

    // ---- Enh 2: marks before submit ----

    @Test fun enh2PreSubmitMarksOneTimestamp() {
        val marks = PendingAiTagMarksPolicy.preSubmitMarks(
            listOf(
                "abcDEF123_-" to "SONGS",
                "abcDEF123_-" to "NAAT",
                "abcDEF123_-" to "SONGS",
            ),
            atMs = 5_000L,
        )
        assertEquals(2, marks.size)
        assertTrue(marks.all { it.markedAtMs == 5_000L })
        // Non-accepted spend set: exact pair only, the
        // other category and accepted pairs survive.
        val spend = PendingAiTagMarksPolicy
            .pairsToSpendAfterSubmit(
                submittedAiPairs = marks.map { it.pair },
                acceptedPairs = listOf(
                    "abcDEF123_-" to "SONGS",
                ),
            )
        assertEquals(
            setOf("abcDEF123_-" to "NAAT"), spend,
        )
        val kept = PendingAiTagMarksPolicy.afterSpend(
            marks, spend, terminalAtMs = 5_000L,
        )
        assertEquals(
            listOf("abcDEF123_-" to "SONGS"),
            kept.map { it.pair },
        )
    }

    @Test fun enh2StoreSpendSynchronousAcceptedTags() {
        val dir = Files.createTempDirectory("v445b-marks")
            .toFile()
        try {
            val file = File(
                dir, PendingAiTagMarksStore.FILE_NAME,
            )
            val store = PendingAiTagMarksStore(file)
            val nowMs = System.currentTimeMillis()
            val pairs = listOf(
                "abcDEF123_-" to "SONGS",
                "xyzABC987_-" to "NAAT",
            )
            // Marks land BEFORE submit, one timestamp.
            val added = store.add(
                PendingAiTagMarksPolicy.preSubmitMarks(
                    pairs, nowMs,
                ),
            )
            assertTrue(added.writeOk)
            assertEquals(2, store.load(nowMs).size)
            // Fast failure of the NAAT pair spends its
            // mark at once; the accepted SONGS mark
            // stays for landing.
            val spent = store.spend(
                PendingAiTagMarksPolicy
                    .pairsToSpendAfterSubmit(
                        pairs,
                        listOf("abcDEF123_-" to "SONGS"),
                    ),
                terminalAtMs = nowMs,
            )
            assertEquals(1, spent)
            val remaining = store.load(nowMs)
            assertEquals(
                listOf("abcDEF123_-" to "SONGS"),
                remaining.map { it.pair },
            )
            // Landing tags exactly that pair.
            val landed = PendingAiTagMarksPolicy.landed(
                remaining,
                setOf("abcDEF123_-" to "SONGS"),
            )
            assertEquals(1, landed.size)
        } finally {
            dir.deleteRecursively()
        }
        // Handler order: add marks, then submit, then
        // synchronous spend of non-accepted.
        val main = source("MainActivity.kt")
        val handler = main.substringAfter(
            "backupMissingDownloadHandler",
        ).substringBefore("Pending AI-tag landing")
        val addAt = handler.indexOf("preSubmitMarks")
        val submitAt = handler.indexOf(
            "app.downloadEngine.download(",
        )
        val spendAt = handler.indexOf("marksStore.spend(")
        assertTrue(addAt in 0 until submitAt)
        assertTrue(spendAt > submitAt)
    }
}
