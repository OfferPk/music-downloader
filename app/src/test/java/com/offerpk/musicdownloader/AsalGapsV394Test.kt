package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiSongsPolicy
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.diagnostics.DiagnosticsReport
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v3.94 asal gaps (Chief 10x, three audits). */
class AsalGapsV394Test {
    private fun src(relative: String): String {
        var dir: File? = File(".").absoluteFile
        repeat(10) {
            val base = dir ?: return@repeat
            for (c in listOf(
                File(base, relative),
                File(base, "app/$relative"),
            )) {
                if (c.isFile) return c.readText()
            }
            dir = base.parentFile
        }
        error("not found $relative")
    }

    private val base =
        "src/main/java/com/offerpk/musicdownloader/"

    @Test fun zeroBatchBackoffCoversNoCandidates() {
        val now = 10_000_000L
        assertTrue(
            AiSongsPolicy.searchBackoffActive(
                "no_candidates", now - 60_000, now,
            ),
        )
        assertTrue(
            AiSongsPolicy.searchBackoffActive(
                "already_queued", now - 60_000, now,
            ),
        )
        assertFalse(
            AiSongsPolicy.searchBackoffActive(
                "no_candidates",
                now - AiSongsPolicy.SEARCH_BACKOFF_MS - 1,
                now,
            ),
        )
        val ai = src(base + "ai/AiSongs.kt")
        assertTrue(ai.contains("markBatch = complete && landed > 0"))
    }

    @Test fun manualInstallGuardAndFilesDirStatFs() {
        val vm = src(base + "update/UpdateViewModel.kt")
        val manual = vm.substringAfter("fun manualInstall()")
            .substringBefore("fun openUnknownSourcesSettings")
        assertTrue(manual.contains("retryMustWait"))
        assertTrue(
            vm.contains(
                "StatFs(context.filesDir.absolutePath)",
            ),
        )
        assertFalse(
            vm.contains("StatFs(context.cacheDir"),
        )
    }

    @Test fun podcastRecordUsesRealLibraryAndKeyTruth() {
        val ui = src(base + "ui/AiUi.kt")
        // v4.18: podcast prompt no longer carries AI-song
        // record counts (cross-taste), by design.
        assertFalse(ui.contains("recordSummary"))
        assertTrue(ui.contains("ai_key_delete_failed"))
        assertTrue(ui.contains("updateExisting = true"))
        val store = src(base + "ai/GeminiKeyStore.kt")
        assertTrue(store.contains("UNREADABLE"))
    }

    @Test fun sharedHeldAndBlankIdNeverDone() {
        val engine = src(base + "download/DownloadEngine.kt")
        val shared = engine.substringAfter(
            "fun downloadSharedAudio(",
        )
        assertTrue(shared.contains("QueuedForSchedule"))
        assertTrue(shared.contains("QueuedForBudget"))
        assertFalse(shared.contains("PAUSED_NOT_SAVED"))
        assertTrue(
            src(base + "download/FacebookVideoEngine.kt")
                .contains("facebook blank id"),
        )
        assertTrue(
            src(base + "download/TikTokAudioEngine.kt")
                .contains("tiktok blank id"),
        )
    }

    @Test fun radioCapAndUrduVolumeRestore() {
        assertTrue(
            src(base + "ui/ToolsStudioNewScreens.kt")
                .contains("radio_favourites_full"),
        )
        assertTrue(
            src(base + "podcast/PodcastUrduSpeaker.kt")
                .contains("onUtteranceDone"),
        )
        assertTrue(
            src(base + "podcast/PodcastUrduController.kt")
                .contains("onUtteranceDone = { restoreVolume() }"),
        )
    }

    @Test fun categoryLabelsLocalized() {
        assertEquals(
            R.string.category_songs,
            ContentCategory.SONGS.labelRes,
        )
        assertEquals(
            R.string.category_naat,
            ContentCategory.NAAT.labelRes,
        )
        assertEquals(
            R.string.category_qawwali,
            ContentCategory.QAWWALI.labelRes,
        )
    }

    @Test fun diagnosticsScrubsNewPrivateShapes() {
        val out = DiagnosticsReport.sanitize(
            "artist=Fake Singer, query=fake search; " +
                "@fakehandle 0300.123.4567 failed",
        )
        assertFalse(out.contains("Fake Singer"))
        assertFalse(out.contains("fake search"))
        assertFalse(out.contains("fakehandle"))
        assertFalse(out.contains("0300"))
        assertTrue(out.contains("failed"))
    }
}
