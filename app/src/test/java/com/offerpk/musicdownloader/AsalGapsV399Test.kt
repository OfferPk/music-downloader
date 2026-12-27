package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.GeminiKeyFile
import com.offerpk.musicdownloader.data.BackupSettings
import com.offerpk.musicdownloader.data.countSettingsChanges
import com.offerpk.musicdownloader.data.effectiveBackupSettings
import com.offerpk.musicdownloader.download.BatchLinkIntake
import com.offerpk.musicdownloader.download.BatchLinkStatus
import com.offerpk.musicdownloader.download.BatchPlatform
import com.offerpk.musicdownloader.download.CategoryCopyGuard
import com.offerpk.musicdownloader.download.PrivateHostGuard
import com.offerpk.musicdownloader.download.QueueDedupe
import com.offerpk.musicdownloader.download.ShareSource
import com.offerpk.musicdownloader.download.extractFirstUrl
import com.offerpk.musicdownloader.download.extractSharedDownload
import com.offerpk.musicdownloader.playback.RadioBrowseQuery
import com.offerpk.musicdownloader.playback.RadioBrowser
import com.offerpk.musicdownloader.playback.RadioStation
import com.offerpk.musicdownloader.podcast.PodcastUrduPolicy
import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AsalGapsV399Test {

    @Test fun privateHostGuardCoversEncodedForms() {
        listOf(
            "127.0.0.1", "127.1", "2130706433", "0x7f000001",
            "0177.0.0.1", "10.0.0.5", "192.168.1.1",
            "172.16.0.9", "100.64.1.2", "0.0.0.0", "0.1.2.3",
            "169.254.1.1", "localhost", "router.local",
            "[::1]", "[fe80::1]", "[fd00::1]",
        ).forEach {
            assertTrue(it, PrivateHostGuard.isPrivateOrLocalHost(it))
        }
        listOf(
            "youtube.com", "8.8.8.8", "100.128.0.1",
            "172.32.0.1", "example.com",
        ).forEach {
            assertFalse(it, PrivateHostGuard.isPrivateOrLocalHost(it))
        }
        assertTrue(
            PrivateHostGuard.isPrivateOrLocalUrl(
                "https://192.168.1.1/admin",
            ),
        )
        assertFalse(
            PrivateHostGuard.isPrivateOrLocalUrl(
                "https://www.youtube.com/watch?v=abcdefghijk",
            ),
        )
    }

    @Test fun shareFallbackSkipsPrivateLinks() {
        assertNull(extractFirstUrl("yeh lo https://192.168.1.1/song.mp3"))
        assertNull(extractFirstUrl("https://127.1/x.mp3"))
        assertEquals(
            "https://example.com/song.mp3",
            extractFirstUrl(
                "https://10.0.0.1/a.mp3 phir https://example.com/song.mp3",
            ),
        )
    }

    @Test fun batchLookalikeHostIsWebAndPrivateRejected() {
        val lookalike = BatchLinkIntake.parse(
            "https://notyoutube.com/watch?v=abcdefghijk",
        ).items.single()
        assertEquals(BatchPlatform.WEB, lookalike.platform)
        val real = BatchLinkIntake.parse(
            "https://music.youtube.com/watch?v=abcdefghijk",
        ).items.single()
        assertEquals(BatchPlatform.YOUTUBE, real.platform)
        val priv = BatchLinkIntake.parse(
            "https://0x7f000001/song.mp3",
        ).items.single()
        assertEquals(BatchLinkStatus.PRIVATE_LOOKING, priv.status)
    }

    @Test fun queueDedupeIsPairExact() {
        val existing = listOf(
            listOf("youtube", "https://youtu.be/abc", "SONGS", null),
        )
        assertTrue(
            QueueDedupe.isAlreadyQueued(
                existing, "youtube", "https://youtu.be/abc", "SONGS",
            ),
        )
        // Same link, explicit Naat copy: a different job.
        assertFalse(
            QueueDedupe.isAlreadyQueued(
                existing, "youtube", "https://youtu.be/abc", "NAAT",
            ),
        )
        assertFalse(
            QueueDedupe.isAlreadyQueued(
                existing, "youtube", "https://youtu.be/abc", "SONGS",
                "opts2",
            ),
        )
        assertFalse(
            QueueDedupe.isAlreadyQueued(
                listOf(listOf("youtube", "", null, null)),
                "youtube", "",
            ),
        )
    }

    @Test fun shareOrderingUsesMatchedTokenNotCaptionMention() {
        val shared = extractSharedDownload(
            "youtube.com par dekha tha, yeh raha " +
                "https://www.facebook.com/watch/?v=123456789 " +
                "aur https://www.youtube.com/watch?v=abcdefghijk",
        )
        assertEquals(ShareSource.FACEBOOK, shared?.source)
    }

    @Test fun keySaveRollbackRestoresOldCiphertext() {
        val dir = Files.createTempDirectory("v399-key").toFile()
        try {
            val file = File(dir, "gemini-key.enc")
            file.writeText("old-ciphertext")
            var calls = 0
            // Temp verifies, post-rename read-back fails.
            val ok = GeminiKeyFile.writeVerified(
                dir, file, "new-ciphertext",
            ) { ++calls == 1 }
            assertFalse(ok)
            assertEquals("old-ciphertext", file.readText())
            // No old key: unverified new key must not stay.
            val fresh = File(dir, "fresh.enc")
            var calls2 = 0
            assertFalse(
                GeminiKeyFile.writeVerified(dir, fresh, "new") {
                    ++calls2 == 1
                },
            )
            assertFalse(fresh.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun backupEffectiveSettingsMatchPrivacyMerge() {
        val current = BackupSettings(
            aiDailySongsEnabled = false,
            wifiOnlyDownloads = true,
            radioFavourites = RadioBrowser.encodeStations(
                listOf(station("a", "Phone FM")),
            ),
        )
        val backup = BackupSettings(
            aiDailySongsEnabled = true,
            wifiOnlyDownloads = false,
            radioFavourites = RadioBrowser.encodeStations(
                listOf(station("b", "Backup FM")),
            ),
        )
        val effective = effectiveBackupSettings(current, backup)
        // Backup cannot re-enable AI or drop Wi-Fi-only.
        assertEquals(false, effective.aiDailySongsEnabled)
        assertEquals(true, effective.wifiOnlyDownloads)
        // Radio union: both stations survive.
        val names = RadioBrowser.decodeStations(
            effective.radioFavourites ?: "",
        ).map { it.name }
        assertEquals(setOf("Phone FM", "Backup FM"), names.toSet())
        // Preview count = only the radio union change.
        assertEquals(1, countSettingsChanges(effective, current))
    }

    @Test fun radioEmptyPlusFailedPlansThrows() {
        // Search = several plans; one answers empty, the rest
        // die on every mirror: failure, not "no stations".
        try {
            RadioBrowser.fetchPage(
                RadioBrowseQuery(countryCode = "PK", search = "fm"),
            ) { url ->
                if (url.contains("name=fm")) "[]"
                else throw IOException("down")
            }
            fail("expected IOException")
        } catch (expected: IOException) {
            // Cached list / error state is the honest answer.
        }
        // Genuinely empty, nothing failed: honest empty page.
        val page = RadioBrowser.fetchPage(
            RadioBrowseQuery(countryCode = "PK", search = "fm"),
        ) { "[]" }
        assertTrue(page.stations.isEmpty())
    }

    @Test fun podcastUrduVerdictNeedsHalfUrdu() {
        assertFalse(
            PodcastUrduPolicy.urduTranslationUsable(
                listOf("Hello world", "Second line"),
            ),
        )
        assertFalse(PodcastUrduPolicy.urduTranslationUsable(emptyList()))
        assertFalse(
            PodcastUrduPolicy.urduTranslationUsable(
                listOf("یہ اردو ہے", "English", "More English"),
            ),
        )
        assertTrue(
            PodcastUrduPolicy.urduTranslationUsable(
                listOf("یہ اردو ہے", "English"),
            ),
        )
        assertTrue(
            PodcastUrduPolicy.urduTranslationUsable(
                listOf("یہ اردو ہے", "یہ بھی اردو ہے"),
            ),
        )
    }

    @Test fun urduVoiceRankingPrefersPakistan() {
        assertEquals(
            1,
            PodcastUrduPolicy.chooseUrduVoiceIndex(
                listOf("ur-IN", "ur-PK", "hi-IN"),
            ),
        )
        assertEquals(
            1,
            PodcastUrduPolicy.chooseUrduVoiceIndex(
                listOf("ur-IN", "ur"),
            ),
        )
        assertEquals(
            0,
            PodcastUrduPolicy.chooseUrduVoiceIndex(listOf("ur-IN")),
        )
        assertEquals(
            -1,
            PodcastUrduPolicy.chooseUrduVoiceIndex(
                listOf("hi-IN", "en-US"),
            ),
        )
    }

    @Test fun categorySafeMoveVerifiedAndNoTempLeft() {
        val dir = Files.createTempDirectory("v399-move").toFile()
        try {
            val source = File(dir, "src.mp3").apply {
                writeBytes(ByteArray(4096) { (it % 251).toByte() })
            }
            val targetDir = File(dir, "NAAT").apply { mkdirs() }
            val target = File(targetDir, "song.mp3")
            val moved = CategoryCopyGuard.safeMove(source, target)
            assertEquals(target.absolutePath, moved.absolutePath)
            assertTrue(target.isFile)
            assertEquals(4096L, target.length())
            assertFalse(source.exists())
            assertTrue(
                targetDir.listFiles().orEmpty()
                    .none { it.name.contains(".moving") },
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun scannerAuditNoSilentInstallOrSensitivePermissions() {
        fun source(relative: String): String {
            var dir: File? = File(".").absoluteFile
            repeat(10) {
                val base = dir ?: return@repeat
                for (c in listOf(
                    File(base, relative), File(base, "app/$relative"),
                )) {
                    if (c.isFile) return c.readText()
                }
                dir = base.parentFile
            }
            error("source not found: $relative")
        }
        val manifest = source("src/main/AndroidManifest.xml")
        // No silent install, no fraud-abused sensitive set.
        listOf(
            "UPDATE_PACKAGES_WITHOUT_USER_ACTION",
            "READ_SMS", "RECEIVE_SMS", "READ_CONTACTS",
            "ACCESS_FINE_LOCATION", "QUERY_ALL_PACKAGES",
            "MANAGE_EXTERNAL_STORAGE", "BIND_ACCESSIBILITY",
            "SYSTEM_ALERT_WINDOW", "REQUEST_IGNORE_BATTERY",
        ).forEach { assertFalse(it, manifest.contains(it)) }
        assertTrue(manifest.contains("REQUEST_INSTALL_PACKAGES"))
        assertTrue(manifest.contains("usesCleartextTraffic=\"false\""))
        val vm = source(
            "src/main/java/com/offerpk/musicdownloader/update/" +
                "UpdateViewModel.kt",
        )
        assertFalse(vm.contains("USER_ACTION_NOT_REQUIRED"))
        assertTrue(vm.contains("USER_ACTION_REQUIRED"))
        val dialog = source(
            "src/main/java/com/offerpk/musicdownloader/ui/" +
                "UpdateDialog.kt",
        )
        assertTrue(dialog.contains("update_scanner_note"))
        // No obfuscation/packer flip: proven packaging stays.
        val gradle = source("build.gradle.kts")
        assertTrue(gradle.contains("isMinifyEnabled = false"))
        assertTrue(gradle.contains("targetSdk = 36"))
    }

    private fun station(uuid: String, name: String) = RadioStation(
        uuid = uuid, name = name, country = "Pakistan",
        tags = "", language = "urdu",
        streamUrl = "https://example.com/$uuid",
        favicon = null, bitrate = 64, codec = "MP3", votes = 1,
    )
}
