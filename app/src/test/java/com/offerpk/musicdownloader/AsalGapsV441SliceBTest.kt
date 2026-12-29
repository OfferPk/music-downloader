package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiBatchGate
import com.offerpk.musicdownloader.ai.AiBatchPhase
import com.offerpk.musicdownloader.download.PodcastPeriodicSavePolicy
import com.offerpk.musicdownloader.playback.RadioBrowser
import com.offerpk.musicdownloader.playback.RadioBufferingWatchdogPolicy
import com.offerpk.musicdownloader.playback.RadioHealPolicy
import com.offerpk.musicdownloader.playback.RadioStation
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * v4.41 slice B asal gaps: backup partial-failure undo
 * journal, radio buffering watchdog + one uuid heal for
 * any station, podcast periodic position save in the
 * service, CancellationException rethrow, AI Try More
 * truthful waiting state.
 */
class AsalGapsV441SliceBTest {

    private fun source(rel: String): String {
        val candidates = listOf(
            File("src/main/java/com/offerpk/musicdownloader/$rel"),
            File("app/src/main/java/com/offerpk/musicdownloader/$rel"),
            File("../app/src/main/java/com/offerpk/musicdownloader/$rel"),
        )
        return candidates.firstOrNull { it.exists() }?.readText()
            ?: error("missing source $rel")
    }

    private fun station(
        uuid: String = "uuid-1",
        url: String = "https://dead.example/stream",
    ) = RadioStation(
        uuid = uuid, name = "Station", country = "Pakistan",
        tags = "", language = "", streamUrl = url,
        favicon = null, bitrate = 64, codec = "MP3", votes = 1,
    )

    // ---- 1: backup partial-failure journal ----

    @Test fun importCheckpointsAndJournalsOnFailure() {
        val src = source("data/BackupExport.kt")
        val import = src.substringAfter("suspend fun importJson")
            .substringBefore("fun pendingUndoJournal")
        // Phase checkpoints + failure journal + rethrow.
        assertTrue(import.contains("checkpointJournal()"))
        assertTrue(import.contains("catch (e: Throwable)"))
        assertTrue(import.contains("withContext(NonCancellable)"))
        assertTrue(import.contains("throw e"))
        // Marker clears only inside persist, after landing.
        assertTrue(import.contains("store.writeJournal(journal)"))
        // Settings journalled as applied only once started.
        assertTrue(import.contains("settingsPhaseStarted"))
        // Failed empty import keeps the previous journal.
        assertTrue(import.contains("replaceEmpty = false"))
        assertTrue(import.contains("replaceEmpty = true"))
    }

    @Test fun backupNeverCarriesKeyTasteTombstone() {
        val src = source("data/BackupExport.kt")
        // The exclusions stay stated and no export field
        // for them exists.
        assertFalse(src.contains("geminiApiKey"))
        assertFalse(src.contains("tasteProfile ="))
        assertFalse(src.contains("tombstones ="))
    }

    // ---- 2: radio watchdog + heal any station ----

    @Test fun watchdogBoundedAndPausedNeverArms() {
        assertTrue(
            RadioBufferingWatchdogPolicy.TIMEOUT_MS in
                15_000L..20_000L,
        )
        val buffering = RadioBufferingWatchdogPolicy
            .STATE_BUFFERING
        assertTrue(
            RadioBufferingWatchdogPolicy.shouldArm(
                "radio:uuid-1", "https://x/s", buffering, true,
            ),
        )
        // Paused: never armed, never auto-played.
        assertFalse(
            RadioBufferingWatchdogPolicy.shouldArm(
                "radio:uuid-1", "https://x/s", buffering, false,
            ),
        )
        // Ready / non-radio never arm.
        assertFalse(
            RadioBufferingWatchdogPolicy.shouldArm(
                "radio:uuid-1", "https://x/s", 3, true,
            ),
        )
        assertFalse(
            RadioBufferingWatchdogPolicy.shouldArm(
                "podcast:abc", "https://x/s", buffering, true,
            ),
        )
        assertTrue(
            RadioBufferingWatchdogPolicy.expired(1_000L, 19_000L),
        )
        assertFalse(
            RadioBufferingWatchdogPolicy.expired(1_000L, 18_999L),
        )
    }

    @Test fun watchdogFireRevalidatesExactStation() {
        val buffering = RadioBufferingWatchdogPolicy
            .STATE_BUFFERING
        val key = RadioBufferingWatchdogPolicy.keyFor(
            "radio:uuid-1", "https://x/s",
        )
        assertTrue(
            RadioBufferingWatchdogPolicy.shouldFire(
                key, "radio:uuid-1", "https://x/s",
                buffering, true,
            ),
        )
        // Switched station / paused / ready: no fire.
        assertFalse(
            RadioBufferingWatchdogPolicy.shouldFire(
                key, "radio:uuid-2", "https://x/s",
                buffering, true,
            ),
        )
        assertFalse(
            RadioBufferingWatchdogPolicy.shouldFire(
                key, "radio:uuid-1", "https://x/s",
                buffering, false,
            ),
        )
        assertFalse(
            RadioBufferingWatchdogPolicy.shouldFire(
                key, "radio:uuid-1", "https://x/s", 3, true,
            ),
        )
    }

    @Test fun deadStationHealsOnceFavouriteOrNot() {
        val browse = station()
        // Definitive dead-stream code heals a browse station.
        assertTrue(
            RadioBrowser.shouldHealStation(
                browse, emptySet(), errorCode = 2004,
            ),
        )
        // Watchdog expiry heals with no error code.
        assertTrue(
            RadioBrowser.shouldHealStation(
                browse, emptySet(), errorCode = null,
                watchdogExpired = true,
            ),
        )
        // Plain network loss never burns the one try.
        assertFalse(
            RadioBrowser.shouldHealStation(
                browse, emptySet(), errorCode = 2001,
            ),
        )
        assertFalse(
            RadioBrowser.shouldHealStation(
                browse, emptySet(), errorCode = 2002,
            ),
        )
        // No trigger at all: no heal.
        assertFalse(
            RadioBrowser.shouldHealStation(
                browse, emptySet(), errorCode = null,
            ),
        )
        // Exactly once per dead URL: attempted key blocks.
        val key = RadioBrowser.healAttemptKey(browse)!!
        assertFalse(
            RadioBrowser.shouldHealStation(
                browse, setOf(key), errorCode = 2004,
            ),
        )
        assertFalse(
            RadioBrowser.shouldHealStation(
                browse, setOf(key), errorCode = null,
                watchdogExpired = true,
            ),
        )
        // Uuid-less station can never heal by uuid.
        assertFalse(
            RadioBrowser.shouldHealStation(
                station(uuid = ""), emptySet(), errorCode = 2004,
            ),
        )
    }

    @Test fun healTargetBrowseAndFavourite() {
        val favourite = station()
        val favTarget = RadioHealPolicy.stationForError(
            favourites = listOf(favourite),
            mediaId = "radio:uuid-1",
            currentUri = favourite.streamUrl,
        )
        assertTrue(favTarget!!.isFavourite)
        assertEquals(favourite, favTarget.station)

        // Browse station: rebuilt from the live item.
        val browseTarget = RadioHealPolicy.stationForError(
            favourites = emptyList(),
            mediaId = "radio:uuid-9",
            currentUri = "https://dead.example/s",
            shownName = "Browse FM",
            shownCountry = "Pakistan",
        )
        assertFalse(browseTarget!!.isFavourite)
        assertEquals("uuid-9", browseTarget.station.uuid)
        assertEquals("Browse FM", browseTarget.station.name)
        assertEquals(
            "https://dead.example/s",
            browseTarget.station.streamUrl,
        )

        // Uuid-less / non-radio / no URI: never heals.
        assertNull(
            RadioHealPolicy.stationForError(
                emptyList(), "radio:url-123",
                "https://dead.example/s",
            ),
        )
        assertNull(
            RadioHealPolicy.stationForError(
                emptyList(), "podcast:abc",
                "https://dead.example/s",
            ),
        )
        assertNull(
            RadioHealPolicy.stationForError(
                emptyList(), "radio:uuid-9", null,
            ),
        )
    }

    @Test fun serviceWiresWatchdogAndCleanError() {
        val svc = source("playback/PlaybackService.kt")
        assertTrue(svc.contains("refreshRadioWatchdog()"))
        assertTrue(svc.contains("onRadioWatchdogExpired"))
        assertTrue(svc.contains("maybeHealRadioStation("))
        assertTrue(svc.contains("EXTRA_RADIO_FAILED_MEDIA_ID"))
        // Paused heal stays paused; failure lands paused.
        assertTrue(svc.contains("player.pause()"))
        val controller = source("playback/PlayerController.kt")
        assertTrue(controller.contains("applyRadioHealExtras"))
        assertTrue(
            controller.contains("EXTRA_RADIO_FAILED_ERROR_CODE"),
        )
    }

    // ---- 3: podcast periodic save ----

    @Test fun podcastPeriodicSaveDecisions() {
        val decide = PodcastPeriodicSavePolicy::decide
        val saveBoth = PodcastPeriodicSavePolicy.Action.SAVE_BOTH
        val saveEpisode =
            PodcastPeriodicSavePolicy.Action.SAVE_EPISODE
        val saveSaved =
            PodcastPeriodicSavePolicy.Action.SAVE_SAVED_PODCAST
        val finished = PodcastPeriodicSavePolicy.Action.FINISHED
        val none = PodcastPeriodicSavePolicy.Action.NONE
        // Playing known + ad-hoc both save.
        assertEquals(saveBoth, decide(true, 60_000L, 600_000L, true))
        assertEquals(saveSaved, decide(true, 60_000L, 600_000L, false))
        // Paused never saves on the timer.
        assertEquals(none, decide(false, 60_000L, 600_000L, true))
        assertEquals(none, decide(false, 60_000L, 600_000L, false))
        // Zero guard: never overwrite a stored point.
        assertEquals(none, decide(true, 0L, 600_000L, true))
        assertEquals(none, decide(true, 0L, 600_000L, false))
        // Too close to start: episode only, no ad-hoc slot.
        assertEquals(saveEpisode, decide(true, 3_000L, 600_000L, true))
        assertEquals(none, decide(true, 3_000L, 600_000L, false))
        // End margin counts as finished.
        assertEquals(finished, decide(true, 595_000L, 600_000L, true))
        assertEquals(finished, decide(true, 595_000L, 600_000L, false))
        // Unknown duration still saves.
        assertEquals(saveBoth, decide(true, 60_000L, 0L, true))
    }

    @Test fun serviceSavesPodcastPeriodically() {
        val svc = source("playback/PlaybackService.kt")
        assertTrue(svc.contains("savePodcastPositionPeriodic()"))
        assertTrue(svc.contains("PodcastPeriodicSavePolicy.decide"))
        assertTrue(svc.contains("SavedPodcastStore.write"))
        assertTrue(svc.contains("isKnownEpisode"))
    }

    // ---- 4: cancellation rethrow ----

    @Test fun cancellationRethrownEverywhere() {
        val ai = source("ai/AiSongs.kt")
        val worker = ai.substringAfter("class AiDailySongsWorker")
        assertTrue(worker.contains("catch (e: CancellationException)"))
        assertTrue(worker.contains("throw e"))

        val schedule = source("download/DownloadScheduleWorker.kt")
        assertEquals(
            2,
            schedule.split("catch (e: CancellationException)")
                .size - 1,
        )

        val backupUi = source("ui/NetworkBackupSection.kt")
        val generic = backupUi.split("catch (e: Exception)")
            .size - 1
        val rethrows = backupUi
            .split("catch (e: CancellationException)").size - 1
        assertTrue(generic > 0)
        assertEquals(generic, rethrows)

        val aiUi = source("ui/AiUi.kt")
        assertTrue(
            aiUi.split("catch (e: CancellationException)")
                .size - 1 >= 2,
        )
    }

    // ---- 5: Try More waiting truth ----

    @Test fun batchGateQueuesTruthfullyNoPreempt() = runBlocking {
        val gate = AiBatchGate()
        val order = mutableListOf<String>()
        val first = async {
            gate.run({ phase -> order += "first:$phase" }) {
                delay(80)
                order += "first:done"
                "first"
            }
        }
        delay(20)
        val secondPhases = mutableListOf<AiBatchPhase>()
        val second = async {
            gate.run({ phase -> secondPhases += phase }) {
                order += "second:ran"
                "second"
            }
        }
        assertEquals("first", first.await())
        assertEquals("second", second.await())
        // Queued first, running only after its turn; the
        // running batch finished before the queued ran.
        assertEquals(
            listOf(AiBatchPhase.QUEUED, AiBatchPhase.RUNNING),
            secondPhases,
        )
        assertTrue(
            order.indexOf("first:done") <
                order.indexOf("second:ran"),
        )
    }

    @Test fun batchGateCancelWhileQueuedNeverRuns() = runBlocking {
        val gate = AiBatchGate()
        val first = async {
            gate.run { delay(120); "first" }
        }
        delay(20)
        var ran = false
        val second = async {
            gate.run { ran = true; "second" }
        }
        delay(20)
        second.cancel()
        try {
            second.await()
            fail("queued cancel must throw")
        } catch (_: CancellationException) {
            // Expected: block never ran.
        }
        assertFalse(ran)
        assertEquals("first", first.await())
    }

    @Test fun tryMoreShowsQueuedState() {
        val aiUi = source("ui/AiUi.kt")
        assertTrue(aiUi.contains("AiBatchPhase.QUEUED"))
        assertTrue(aiUi.contains("morePhase"))
        val ai = source("ai/AiSongs.kt")
        assertTrue(ai.contains("class AiBatchGate"))
        assertTrue(ai.contains("onPhase"))
    }
}
