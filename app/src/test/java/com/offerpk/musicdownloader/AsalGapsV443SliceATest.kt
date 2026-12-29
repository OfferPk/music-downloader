package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.download.DownloadQueue
import com.offerpk.musicdownloader.download.DownloadQueueUx
import com.offerpk.musicdownloader.download.DownloadState
import com.offerpk.musicdownloader.download.NotificationCancelPolicy
import com.offerpk.musicdownloader.download.PendingPublish
import com.offerpk.musicdownloader.download.PodcastDownloadStatus
import com.offerpk.musicdownloader.download.PodcastEpisode
import com.offerpk.musicdownloader.download.PodcastEpisodePlanner
import com.offerpk.musicdownloader.download.PodcastEpisodeStoreCodec
import com.offerpk.musicdownloader.download.PodcastEpisodeUrlPolicy
import com.offerpk.musicdownloader.download.PreviewRetryPolicy
import com.offerpk.musicdownloader.download.SensitiveLinkPolicy
import com.offerpk.musicdownloader.download.ShareDownloadOutcome
import com.offerpk.musicdownloader.download.ShareHeldFallbackPolicy
import com.offerpk.musicdownloader.download.WaitingJobs
import com.offerpk.musicdownloader.download.WaitingSlot
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.43 slice A asal gaps: MediaStore fallback
 * identity proof (renamed row + empty DATA + old
 * same-size file never deletes the private copy),
 * podcast pasted-URL canonicalisation, preview
 * update-engine-retry waiting overwrite, cancel job
 * identity (waiting/active/podcast), share held
 * toast truth, sensitive-param shapes. Pure rules +
 * source anchors.
 */
class AsalGapsV443SliceATest {

    private fun source(rel: String): String {
        val candidates = listOf(
            File("src/main/java/com/offerpk/musicdownloader/$rel"),
            File("app/src/main/java/com/offerpk/musicdownloader/$rel"),
            File("../app/src/main/java/com/offerpk/musicdownloader/$rel"),
        )
        return candidates.firstOrNull { it.exists() }?.readText()
            ?: error("missing source $rel")
    }

    // ---- Core 1: MediaStore fallback identity proof ----

    private fun proven(
        row: PendingPublish.RowReadBack?,
        probe: (String) -> PendingPublish.CandidateProbe,
    ): String? = PendingPublish.provenPublishedPath(
        row = row,
        requestedName = "Song [abc].mp3",
        expectedRelativePath = "Music/MusicDownloader/Songs",
        sourceLength = 1000L,
        candidateFor = { name -> "/pub/Songs/$name" },
        probe = probe,
    )

    @Test fun renamedRowEmptyDataOldSameSizeNotProven() {
        // MediaStore renamed the row; DATA empty; the
        // requested-name path is an OLD same-size file
        // (hash differs) and even the actual-name
        // candidate is not hash-identical: not proven,
        // private copy stays.
        val row = PendingPublish.RowReadBack(
            displayName = "Song [abc] (1).mp3",
            relativePath = "Music/MusicDownloader/Songs/",
            dataPath = "",
            sizeBytes = 1000L,
        )
        assertNull(proven(row) {
            PendingPublish.CandidateProbe(
                exists = true, length = 1000L,
                hashIdentical = false,
            )
        })
    }

    @Test fun renamedRowEmptyDataHashProofUsesActualName() {
        val row = PendingPublish.RowReadBack(
            displayName = "Song [abc] (1).mp3",
            relativePath = "Music/MusicDownloader/Songs",
            dataPath = null,
            sizeBytes = 1000L,
        )
        var probed: String? = null
        val path = proven(row) {
            probed = it
            PendingPublish.CandidateProbe(
                exists = true, length = 1000L,
                hashIdentical = true,
            )
        }
        assertEquals("/pub/Songs/Song [abc] (1).mp3", path)
        assertEquals("/pub/Songs/Song [abc] (1).mp3", probed)
    }

    @Test fun dataPathRowProvenAndMismatchesRefused() {
        val row = PendingPublish.RowReadBack(
            displayName = "Song [abc] (2).mp3",
            relativePath = "Music/MusicDownloader/Songs",
            dataPath = "/pub/Songs/Song [abc] (2).mp3",
            sizeBytes = 1000L,
        )
        assertEquals(
            "/pub/Songs/Song [abc] (2).mp3",
            proven(row) {
                PendingPublish.CandidateProbe(true, 1000L)
            },
        )
        // Wrong folder (another section) never proves.
        assertNull(proven(
            row.copy(
                relativePath = "Music/MusicDownloader/Naat",
            ),
        ) { PendingPublish.CandidateProbe(true, 1000L) })
        // Size mismatch never proves.
        assertNull(proven(row.copy(sizeBytes = 999L)) {
            PendingPublish.CandidateProbe(true, 1000L)
        })
        // Unrelated display name never proves.
        assertNull(proven(
            row.copy(displayName = "Other.mp3"),
        ) { PendingPublish.CandidateProbe(true, 1000L) })
        // Missing row never proves.
        assertNull(proven(null) {
            PendingPublish.CandidateProbe(true, 1000L)
        })
    }

    @Test fun privateCopyDeleteNeedsHashIdentity() {
        val dir = createTempDir("v443core1")
        try {
            val privateFile = File(dir, "private.mp3")
                .apply { writeBytes(ByteArray(64) { 7 }) }
            val oldSameSize = File(dir, "old.mp3")
                .apply { writeBytes(ByteArray(64) { 9 }) }
            val identical = File(dir, "public.mp3")
                .apply { writeBytes(ByteArray(64) { 7 }) }
            assertFalse(
                PendingPublish.privateCopyMayDelete(
                    oldSameSize, privateFile,
                ),
            )
            assertFalse(
                PendingPublish.privateCopyMayDelete(
                    null, privateFile,
                ),
            )
            assertFalse(
                PendingPublish.privateCopyMayDelete(
                    privateFile, privateFile,
                ),
            )
            assertTrue(
                PendingPublish.privateCopyMayDelete(
                    identical, privateFile,
                ),
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun publisherOneQueryAndDeleteGuardAnchors() {
        val publisher = source(
            "download/MediaStorePublisher.kt",
        )
        assertTrue(publisher.contains("queryRowReadBack"))
        assertTrue(
            publisher.contains(
                "MediaStore.MediaColumns.DISPLAY_NAME",
            ),
        )
        assertTrue(
            publisher.contains(
                "MediaStore.MediaColumns.RELATIVE_PATH",
            ),
        )
        assertTrue(publisher.contains("provenPublishedPath"))
        val engine = source("download/DownloadEngine.kt")
        assertTrue(engine.contains("privateCopyMayDelete"))
    }

    // ---- Core 2: podcast pasted URL canonical ----

    @Test fun pastedSensitiveUrlCanonicalisesEverywhere() {
        val raw = "https://www.youtube.com/watch" +
            "?v=abcdefghijk&token=SECRET&code=XYZ"
        val episode = PodcastEpisode(
            id = "abcdefghijk", url = raw, title = "Ep",
            status = PodcastDownloadStatus.DOWNLOADED,
            fileName = "podcast-abcdefghijk.mp3",
            sizeBytes = 123L, positionMs = 45_000L,
            durationMs = 90_000L, played = true,
        )
        val canonical =
            "https://www.youtube.com/watch?v=abcdefghijk"
        assertEquals(
            canonical,
            PodcastEpisodeUrlPolicy.persistableUrl(episode),
        )
        // Encode never persists the raw token URL.
        val encoded = PodcastEpisodeStoreCodec
            .encode(listOf(episode))
        assertFalse(encoded.contains("SECRET"))
        // Decode of an old row canonicalises, keeping
        // status/file/resume/played exactly.
        val oldEncoded = PodcastEpisodeStoreCodec.encode(
            listOf(episode.copy(url = canonical)),
        ).replace(
            java.net.URLEncoder.encode(canonical, "UTF-8"),
            java.net.URLEncoder.encode(raw, "UTF-8"),
        )
        val decoded = PodcastEpisodeStoreCodec
            .decode(oldEncoded).single()
        assertEquals(canonical, decoded.url)
        assertEquals(
            PodcastDownloadStatus.DOWNLOADED, decoded.status,
        )
        assertEquals(
            "podcast-abcdefghijk.mp3", decoded.fileName,
        )
        assertEquals(45_000L, decoded.positionMs)
        assertTrue(decoded.played)
        // Upsert reduces an incoming raw URL too.
        val upserted = PodcastEpisodePlanner.upsert(
            emptyList(), episode,
        ).single()
        assertEquals(canonical, upserted.url)
    }

    @Test fun sensitiveNonCanonicalNeverDownloads() {
        val bad = PodcastEpisode(
            id = "not-valid",
            url = "https://example.com/ep?token=SECRET",
            title = "Ep",
        )
        assertNull(PodcastEpisodeUrlPolicy.downloadUrl(bad))
        assertEquals(
            "",
            PodcastEpisodeUrlPolicy.persistableUrl(bad),
        )
        val manager = source(
            "download/PodcastDownloadManager.kt",
        )
        assertTrue(manager.contains("downloadUrl(next)"))
        assertTrue(manager.contains("canonicalUrl(videoId)"))
    }

    // ---- Core 3: preview retry waiting overwrite ----

    @Test fun previewRetryDecisionMatrix() {
        val waitingOther = DownloadState.QueuedForWifi(
            "https://www.youtube.com/watch?v=other000001",
            ContentCategory.NAAT, "yt:mp3_320", false,
        )
        val url = "https://www.youtube.com/watch?v=abcdefghijk"
        assertEquals(
            PreviewRetryPolicy.Decision.HELD_SAVE,
            PreviewRetryPolicy.decide(
                waitingOther, url, ContentCategory.SONGS,
                "yt:mp3_320",
                updateRunning = false, extractorBusy = false,
            ),
        )
        // Same job already waiting: refuse, gate stands.
        val waitingSame = DownloadState.QueuedForWifi(
            url, ContentCategory.SONGS, "yt:mp3_320", false,
        )
        assertEquals(
            PreviewRetryPolicy.Decision.REFUSE,
            PreviewRetryPolicy.decide(
                waitingSame, url, ContentCategory.SONGS,
                "yt:mp3_320",
                updateRunning = false, extractorBusy = false,
            ),
        )
        // Same link, other category: held-save, no mix.
        assertEquals(
            PreviewRetryPolicy.Decision.HELD_SAVE,
            PreviewRetryPolicy.decide(
                waitingSame, url, ContentCategory.NAAT,
                "yt:mp3_320",
                updateRunning = false, extractorBusy = false,
            ),
        )
        assertEquals(
            PreviewRetryPolicy.Decision.REFUSE,
            PreviewRetryPolicy.decide(
                DownloadState.Idle, url,
                ContentCategory.SONGS, "yt:mp3_320",
                updateRunning = true, extractorBusy = false,
            ),
        )
        assertEquals(
            PreviewRetryPolicy.Decision.START,
            PreviewRetryPolicy.decide(
                DownloadState.Idle, url,
                ContentCategory.SONGS, "yt:mp3_320",
                updateRunning = false, extractorBusy = false,
            ),
        )
    }

    @Test fun previewRetryCasAndCategoryAnchors() {
        val engine = source("download/DownloadEngine.kt")
        assertTrue(engine.contains("PreviewRetryPolicy.decide"))
        assertTrue(
            engine.contains(
                "_state.compareAndSet(captured, updating)",
            ),
        )
        assertTrue(
            engine.contains("download(\n                            url, category = category,"),
        )
        val main = source("MainActivity.kt")
        assertTrue(main.contains("updateEngineAndRetry("))
        assertTrue(main.contains("default100PreviewVideoId"))
    }

    // ---- Core 4: cancel job identity ----

    @Test fun waitingCancelNamesExactJob() {
        val jobA = WaitingJobs.Job(
            "youtube",
            WaitingJobs.Gate.WIFI,
            "https://www.youtube.com/watch?v=aaaaaaaaaaa",
            ContentCategory.SONGS, "yt:mp3_320",
            wifiOnly = false,
        )
        val stateA = DownloadState.QueuedForWifi(
            jobA.url, jobA.category, jobA.options, false,
        )
        val flow = MutableStateFlow<DownloadState>(stateA)
        // Wrong gate / owner / category: no-op.
        assertFalse(WaitingSlot.cancelJob(
            flow, "youtube",
            jobA.copy(gate = WaitingJobs.Gate.BUDGET),
        ))
        assertFalse(WaitingSlot.cancelJob(
            flow, "facebook", jobA,
        ))
        assertFalse(WaitingSlot.cancelJob(
            flow, "youtube",
            jobA.copy(category = ContentCategory.NAAT),
        ))
        assertEquals(stateA, flow.value)
        // Exact job cancels once; double tap then
        // cannot cancel the NEXT waiting job.
        assertTrue(WaitingSlot.cancelJob(flow, "youtube", jobA))
        val stateB = DownloadState.QueuedForWifi(
            "https://www.youtube.com/watch?v=bbbbbbbbbbb",
            ContentCategory.SONGS, "yt:mp3_320", false,
        )
        flow.value = stateB
        assertFalse(WaitingSlot.cancelJob(flow, "youtube", jobA))
        assertEquals(stateB, flow.value)
    }

    @Test fun activeCancelIdentityGeneration() {
        val identity = DownloadQueue.ActiveIdentity(
            "youtube",
            "https://www.youtube.com/watch?v=aaaaaaaaaaa",
            ContentCategory.SONGS, "yt:mp3_320", 5L,
        )
        assertTrue(identity.matches(
            "youtube", identity.url,
            ContentCategory.SONGS, "yt:mp3_320", 5L,
        ))
        // Same pair re-queued = new generation: no match.
        assertFalse(identity.matches(
            "youtube", identity.url,
            ContentCategory.SONGS, "yt:mp3_320", 6L,
        ))
        assertFalse(identity.matches(
            "facebook", identity.url,
            ContentCategory.SONGS, "yt:mp3_320", 5L,
        ))
        assertFalse(identity.matches(
            "youtube", identity.url,
            ContentCategory.NAAT, "yt:mp3_320", 5L,
        ))
        // Notification identity parsing: stale/missing
        // parts are a no-op, never cancel-current.
        assertNull(NotificationCancelPolicy.songIdentity(
            null, identity.url, "SONGS", "yt:mp3_320", 5L,
        ))
        assertNull(NotificationCancelPolicy.songIdentity(
            "youtube", identity.url, "SONGS",
            "yt:mp3_320", 0L,
        ))
        assertEquals(
            identity,
            NotificationCancelPolicy.songIdentity(
                "youtube", identity.url, "SONGS",
                "yt:mp3_320", 5L,
            ),
        )
        // Podcast: exact episode only.
        assertTrue(NotificationCancelPolicy
            .podcastCancelApplies("ep1", "ep1"))
        assertFalse(NotificationCancelPolicy
            .podcastCancelApplies("ep1", "ep2"))
        assertFalse(NotificationCancelPolicy
            .podcastCancelApplies(null, "ep2"))
    }

    @Test fun cancelIdentityAnchors() {
        val service = source("download/DownloadService.kt")
        assertTrue(service.contains("cancelActiveExact"))
        assertTrue(service.contains("EXTRA_CANCEL_GENERATION"))
        assertTrue(service.contains("cancelActiveEpisodeExact"))
        assertFalse(service.contains("cancelActiveAll()"))
        val queue = source("download/DownloadQueue.kt")
        assertTrue(queue.contains("++nextTaskGeneration"))
        val main = source("MainActivity.kt")
        assertTrue(main.contains("cancelWaiting(waiting)"))
        assertTrue(main.contains("job.generation"))
    }

    // ---- Enh 1: share held toast truth ----

    @Test fun shareHeldToastAndQualityTruth() {
        val saved = DownloadQueueUx.HeldSaveResult(
            text = "x", saved = 1, refused = 0, totalHeld = 1,
        )
        val refused = DownloadQueueUx.HeldSaveResult(
            text = "x", saved = 0, refused = 1, totalHeld = 9,
        )
        assertEquals(
            ShareDownloadOutcome.HELD_SAVED,
            ShareHeldFallbackPolicy.toastOutcome(saved),
        )
        assertEquals(
            ShareDownloadOutcome.HELD_REFUSED_FULL,
            ShareHeldFallbackPolicy.toastOutcome(refused),
        )
        // Held reason = actual blocker.
        assertEquals(
            DownloadQueueUx.HeldGate.WIFI,
            ShareHeldFallbackPolicy.heldGate(
                ShareHeldFallbackPolicy.Blocker.OFFLINE,
            ),
        )
        assertNull(ShareHeldFallbackPolicy.heldGate(
            ShareHeldFallbackPolicy.Blocker.ENGINE_NOT_READY,
        ))
        assertNull(ShareHeldFallbackPolicy.heldGate(
            ShareHeldFallbackPolicy.Blocker.HAND_OFF_IN_FLIGHT,
        ))
        assertTrue(ShareHeldFallbackPolicy.wifiOnly(
            ShareHeldFallbackPolicy.Blocker.OFFLINE,
        ))
        assertFalse(ShareHeldFallbackPolicy.wifiOnly(
            ShareHeldFallbackPolicy.Blocker.ENGINE_NOT_READY,
        ))
        // Global quality only on accepted outcomes.
        assertTrue(ShareHeldFallbackPolicy
            .persistGlobalQuality(ShareDownloadOutcome.QUEUED))
        assertTrue(ShareHeldFallbackPolicy
            .persistGlobalQuality(
                ShareDownloadOutcome.HELD_SAVED,
            ))
        assertFalse(ShareHeldFallbackPolicy
            .persistGlobalQuality(
                ShareDownloadOutcome.HELD_REFUSED_FULL,
            ))
        assertFalse(ShareHeldFallbackPolicy
            .persistGlobalQuality(
                ShareDownloadOutcome.NOT_STARTED,
            ))
        assertFalse(ShareHeldFallbackPolicy
            .persistGlobalQuality(
                ShareDownloadOutcome.ALREADY_QUEUED,
            ))
        val share = source("ShareActivity.kt")
        assertTrue(share.contains("toastOutcome(result)"))
        assertTrue(share.contains("persistGlobalIfAccepted"))
    }

    // ---- Enh 2: sensitive-param shapes ----

    @Test fun sensitiveParamShapesRefused() {
        val sensitive = listOf(
            "https://x.example/a?access-token=abc",
            "https://x.example/a?client_secret=abc",
            "https://x.example/a?X-Amz-Security-Token=abc",
            "https://x.example/a?Policy=abc&Signature=def",
            "https://x.example/a?Key-Pair-Id=abc",
            "https://x.example/a?GoogleAccessId=abc",
            "https://x.example/a?access%5Ftoken=abc",
            "https://x.example/a?%61ccess_token=abc",
            "https://x.example/a?%2561ccess_token=abc",
            "https://x.example/a#access-token=abc",
            "https://x.example/a?client%5Fsecret=abc",
        )
        sensitive.forEach {
            assertTrue(
                it,
                SensitiveLinkPolicy
                    .hasCredentialsOrSensitiveParams(it),
            )
        }
    }

    @Test fun cleanLinksStillAllowed() {
        val clean = listOf(
            "https://www.youtube.com/watch?v=abcdefghijk",
            "https://www.youtube.com/watch?v=abcdefghijk&list=PL123&t=42",
            "https://youtu.be/abcdefghijk?si=share123",
            "https://x.example/policy?policy=privacy",
            "https://x.example/a?q=token%20economy",
            "https://x.example/a?feature=share&lang=ur",
        )
        clean.forEach {
            assertFalse(
                it,
                SensitiveLinkPolicy
                    .hasCredentialsOrSensitiveParams(it),
            )
        }
    }
}
