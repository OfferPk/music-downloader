package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiSongsPolicy
import com.offerpk.musicdownloader.data.BackupData
import com.offerpk.musicdownloader.data.BackupFormat
import com.offerpk.musicdownloader.data.BackupLibrary
import com.offerpk.musicdownloader.data.BackupSong
import com.offerpk.musicdownloader.data.BackupSongResolution
import com.offerpk.musicdownloader.data.backupSongKey
import com.offerpk.musicdownloader.data.backupSongResolution
import com.offerpk.musicdownloader.data.parseBackupSongKey
import com.offerpk.musicdownloader.download.PodcastDownloadStatus
import com.offerpk.musicdownloader.download.PodcastEpisode
import com.offerpk.musicdownloader.download.PodcastForegroundPolicy
import com.offerpk.musicdownloader.download.PodcastQueueJobs
import com.offerpk.musicdownloader.download.PodcastSubscriptionPlanner
import com.offerpk.musicdownloader.download.ShareDownloadOutcome
import com.offerpk.musicdownloader.ui.ToolsCatalog
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AsalGapsV383Test {

    @Test fun backupIdentityExactCopyOnlyWhenBothSectionsCarried() {
        val both = setOf<String?>("SONGS", "NAAT")
        // Phone has only the Naat copy: Songs row is missing,
        // never merged into Naat (audit A1).
        assertEquals(
            BackupSongResolution.MISSING,
            backupSongResolution("SONGS", both, setOf("NAAT")),
        )
        assertEquals(
            BackupSongResolution.EXACT,
            backupSongResolution("NAAT", both, setOf("NAAT")),
        )
    }

    @Test fun backupLiftOnlyWhenNoSongsCopyCarried() {
        assertEquals(
            BackupSongResolution.LIFT_FROM_SONGS,
            backupSongResolution(
                "NAAT", setOf("NAAT"), setOf("SONGS"),
            ),
        )
        assertEquals(
            BackupSongResolution.KEEP_EXISTING,
            backupSongResolution(
                "SONGS", setOf("SONGS"), setOf("NAAT"),
            ),
        )
        assertEquals(
            BackupSongResolution.MISSING,
            backupSongResolution("NAAT", setOf("NAAT"), emptySet()),
        )
        assertEquals(
            BackupSongResolution.EXACT,
            backupSongResolution(null, setOf(null), setOf("QAWWALI")),
        )
    }

    @Test fun playlistSongKeysRoundTripAndGuard() {
        assertEquals(
            "NAAT" to "abc:def",
            parseBackupSongKey(backupSongKey("NAAT", "abc:def")),
        )
        assertNull(parseBackupSongKey("BOGUS:abc"))
        assertNull(parseBackupSongKey("NAAT:"))
        assertNull(parseBackupSongKey("abc"))
        val json = BackupFormat.toJson(
            BackupData(
                version = BackupFormat.VERSION,
                exportedAt = 1L,
                songs = listOf(
                    BackupSong("x1", "T", "U", false, "NAAT"),
                ),
                libraries = listOf(
                    BackupLibrary(
                        "Mix", listOf("x1", "x1"),
                        songKeys = listOf(
                            "SONGS:x1", "NAAT:x1", "BOGUS:x1",
                        ),
                    ),
                ),
            ),
        )
        val parsed = BackupFormat.parse(json)
        assertEquals(
            listOf("SONGS:x1", "NAAT:x1"),
            parsed.libraries.single().songKeys,
        )
    }

    @Test fun reviewRowRemovedOnlyWhenQueuedOrWaiting() {
        fun removed(outcome: ShareDownloadOutcome): Boolean =
            AiSongsPolicy.queueTruth(outcome).let {
                it == AiSongsPolicy.QueueTruth.QUEUED ||
                    it == AiSongsPolicy.QueueTruth.WAITING
            }
        assertTrue(removed(ShareDownloadOutcome.QUEUED))
        assertTrue(removed(ShareDownloadOutcome.WAITING_WIFI))
        assertFalse(removed(ShareDownloadOutcome.ALREADY_QUEUED))
        assertFalse(removed(ShareDownloadOutcome.CHECKING_DUPLICATE))
        assertFalse(removed(ShareDownloadOutcome.PAUSED_NOT_SAVED))
        assertFalse(removed(ShareDownloadOutcome.NOT_STARTED))
    }

    @Test fun podcastBackgroundCheckAutoOffNotSilenced() {
        // auto off + wifi-only default + metered: listing allowed
        assertTrue(
            PodcastSubscriptionPlanner.backgroundCheckAllowed(
                autoDownload = false, autoWifiOnly = true,
                metered = true, globalWifiOnly = false,
            ),
        )
        assertFalse(
            PodcastSubscriptionPlanner.backgroundCheckAllowed(
                autoDownload = true, autoWifiOnly = true,
                metered = true, globalWifiOnly = false,
            ),
        )
        assertFalse(
            PodcastSubscriptionPlanner.backgroundCheckAllowed(
                autoDownload = false, autoWifiOnly = false,
                metered = true, globalWifiOnly = true,
            ),
        )
        assertTrue(
            PodcastSubscriptionPlanner.backgroundCheckAllowed(
                autoDownload = true, autoWifiOnly = true,
                metered = false, globalWifiOnly = true,
            ),
        )
    }

    private fun episode(
        id: String,
        status: PodcastDownloadStatus,
        override: Boolean = false,
    ) = PodcastEpisode(
        id = id,
        url = "https://www.youtube.com/watch?v=$id",
        title = "Episode $id",
        show = "Show",
        status = status,
        scheduleOverride = override,
    )

    @Test fun queuedScheduleBlockedOffersAnywayWifiDoesNot() {
        val jobs = PodcastQueueJobs.fromEpisodes(
            listOf(
                episode("a", PodcastDownloadStatus.QUEUED),
                episode("b", PodcastDownloadStatus.WAITING_WIFI),
                episode(
                    "c", PodcastDownloadStatus.QUEUED,
                    override = true,
                ),
            ),
            scheduleBlocked = true,
        )
        assertEquals(
            PodcastQueueJobs.Kind.WAITING_SCHEDULE, jobs[0].kind,
        )
        assertTrue(jobs[0].canDownloadNowAnyway)
        assertEquals(
            PodcastQueueJobs.Kind.WAITING_WIFI, jobs[1].kind,
        )
        assertFalse(jobs[1].canDownloadNowAnyway)
        assertEquals(PodcastQueueJobs.Kind.QUEUED, jobs[2].kind)
    }

    @Test fun waitingWifiCountCountsOnlyWifi() {
        val status = PodcastForegroundPolicy.from(
            listOf(
                episode("a", PodcastDownloadStatus.DOWNLOADING),
                episode("b", PodcastDownloadStatus.WAITING_BUDGET),
                episode("c", PodcastDownloadStatus.WAITING_SCHEDULE),
            ),
            wifiBlocked = false,
        )
        assertEquals(0, status?.waitingWifiCount)
    }

    @Test fun toolsSearchFindsPodcastAutoDownload() {
        assertTrue(
            ToolsCatalog.search("podcast auto download")
                .any { it.id == "podcast" },
        )
        assertTrue(
            ToolsCatalog.search("subscription wifi")
                .any { it.id == "podcast" },
        )
        assertTrue(
            ToolsCatalog.search("episode cap")
                .any { it.id == "podcast" },
        )
    }

    @Test fun urduPodcastStringsUseAapForms() {
        val ur = File(
            "src/main/res/values-ur/strings.xml",
        ).takeIf { it.exists() }
            ?: File(
                "app/src/main/res/values-ur/strings.xml",
            )
        val pcLines = ur.readLines()
            .filter { it.contains("name=\"pc_") }
        val bad = pcLines.filter {
            Regex("\\b(karo|dabao|tumhari)\\b").containsMatchIn(it)
        }
        assertEquals(emptyList<String>(), bad)
    }
}
