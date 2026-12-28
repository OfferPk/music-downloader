package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.data.AutoBackupFrequency
import com.offerpk.musicdownloader.data.AutoBackupPlan
import com.offerpk.musicdownloader.data.AutoBackupStatus
import com.offerpk.musicdownloader.data.BackupFormat
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.EncryptedBackupFormat
import com.offerpk.musicdownloader.data.TrashPolicy
import com.offerpk.musicdownloader.download.DownloadQueue
import com.offerpk.musicdownloader.download.DownloadQueueUx
import com.offerpk.musicdownloader.update.UpdateDownloadPolicy
import com.offerpk.musicdownloader.update.UpdateLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Gemini Priority 3 (v3.30): core CI regression tests for the
 * queue / trash / backup / updater rules. Every case here pins an
 * edge the earlier suites did not cover — a boundary value, a
 * corrupt/hand-edited input, or an isolation rule (Songs / Naat /
 * Qawwali and one engine's jobs never bleed into another's).
 * Test-only: no production behaviour changes in this batch.
 */
class CoreRegressionP3Test {

    // ---- Download queue ----

    @Test fun estimateBoundariesNeverGuessFromNoise() {
        // Just under the noise floor stays unknown; exactly on it
        // estimates; a finished percent returns the bytes as-is.
        assertNull(DownloadQueueUx.estimateTotalBytes(500L, 0.49f))
        assertEquals(100_000L, DownloadQueueUx.estimateTotalBytes(500L, 0.5f))
        assertEquals(999L, DownloadQueueUx.estimateTotalBytes(999L, 100f))
        assertEquals(999L, DownloadQueueUx.estimateTotalBytes(999L, 150f))
        // Corrupt inputs never produce a size.
        assertNull(DownloadQueueUx.estimateTotalBytes(0L, 50f))
        assertNull(DownloadQueueUx.estimateTotalBytes(-5L, 50f))
        assertNull(DownloadQueueUx.estimateTotalBytes(500L, Float.NaN))
        assertNull(DownloadQueueUx.estimateTotalBytes(500L, -1f))
    }

    @Test fun summaryEmptyAndFailedOnlyStayHonest() {
        val empty = DownloadQueueUx.summarize(emptyList())
        assertEquals(0, empty.activeCount)
        assertNull(empty.estimatedTotalBytes)
        assertNull(empty.estimatedRemainingBytes)
        assertEquals(0, empty.unknownSizeCount)

        val failedOnly = DownloadQueueUx.summarize(
            listOf(
                DownloadQueueUx.Job(
                    "youtube", "https://x/1",
                    DownloadQueue.JobStatus.FAILED,
                    percent = 50f, downloadedBytes = 700L,
                ),
            ),
        )
        // A failed job's bytes are history, not progress.
        assertEquals(1, failedOnly.failedCount)
        assertEquals(0L, failedOnly.downloadedBytes)
        assertNull(failedOnly.estimatedTotalBytes)
        assertEquals(0, failedOnly.unknownSizeCount)
    }

    @Test fun summaryRemainingNeverGoesNegative() {
        // One estimable job plus one unknown-size job holding
        // many bytes: remaining counts only estimable jobs
        // (v3.75 truth — unknown bytes never eat the known
        // remainder), never negative, unknown counted.
        val summary = DownloadQueueUx.summarize(
            listOf(
                DownloadQueueUx.Job(
                    "youtube", "https://x/1",
                    DownloadQueue.JobStatus.ACTIVE,
                    percent = 50f, downloadedBytes = 100L,
                ),
                DownloadQueueUx.Job(
                    "youtube", "https://x/2",
                    DownloadQueue.JobStatus.ACTIVE,
                    percent = -1f, downloadedBytes = 10_000L,
                ),
            ),
        )
        assertEquals(200L, summary.estimatedTotalBytes)
        assertEquals(10_100L, summary.downloadedBytes)
        assertEquals(100L, summary.estimatedRemainingBytes)
        assertEquals(1, summary.unknownSizeCount)
    }

    @Test fun failedGroupsAreOwnerIsolated() {
        // The same URL failed on Facebook while YouTube has it
        // active: only the YouTube copy is busy. The Facebook
        // failure must still be retryable (engines never block
        // each other), and a same-URL failure on two owners
        // retries once per owner.
        val jobs = listOf(
            DownloadQueueUx.Job(
                "youtube", "https://x/same",
                DownloadQueue.JobStatus.ACTIVE,
            ),
            DownloadQueueUx.Job(
                "facebook", "https://x/same",
                DownloadQueue.JobStatus.FAILED,
                category = ContentCategory.NAAT,
            ),
            DownloadQueueUx.Job(
                "tiktok", "https://x/same",
                DownloadQueue.JobStatus.FAILED,
                category = ContentCategory.QAWWALI,
            ),
            DownloadQueueUx.Job(
                "youtube", "https://x/same",
                DownloadQueue.JobStatus.FAILED,
            ),
        )
        val groups = DownloadQueueUx.failedGroups(jobs)
        assertEquals(setOf("facebook", "tiktok"), groups.keys)
        assertEquals(
            ContentCategory.NAAT, groups.getValue("facebook")[0].category,
        )
        assertEquals(
            ContentCategory.QAWWALI, groups.getValue("tiktok")[0].category,
        )
    }

    @Test fun pendingExplicitCategoryNeverOverwritten() {
        // v4.02 pair identity: explicit Naat and Qawwali asks
        // for the same link are two jobs; neither overwrites
        // the other, and the auto copy collapses into one.
        val saved = DownloadQueueUx.encodePending(
            listOf(
                DownloadQueueUx.PendingJob(
                    "youtube", "https://x/1", ContentCategory.NAAT,
                ),
                DownloadQueueUx.PendingJob(
                    "youtube", "https://x/1", ContentCategory.QAWWALI,
                ),
                DownloadQueueUx.PendingJob("youtube", "https://x/1", null),
            ),
        )
        val decoded = DownloadQueueUx.decodePending(saved)
        assertEquals(2, decoded.size)
        assertEquals(
            setOf(ContentCategory.NAAT, ContentCategory.QAWWALI),
            decoded.map { it.category }.toSet(),
        )
    }

    @Test fun pendingDecodeToleratesCrlfAndCorruptLines() {
        val decoded = DownloadQueueUx.decodePending(
            "youtube|NAAT|https://x/1\r\n" +
                "\r\n" +
                "facebook||https://x/2\r\n" +
                "tiktok|QAWWALI|\r\n" +
                "|SONGS|https://x/orphan",
        )
        assertEquals(2, decoded.size)
        assertEquals("https://x/1", decoded[0].url)
        assertEquals(ContentCategory.NAAT, decoded[0].category)
        assertEquals("facebook", decoded[1].owner)
        assertNull(decoded[1].category)
    }

    @Test fun failedPersistenceCapsFlattensAndRoundTrips() {
        val many = (1..501).map {
            DownloadQueueUx.FailedJob(
                "youtube", "https://x/$it", ContentCategory.SONGS,
                "boom|bad\nline\r" + "y".repeat(300),
            )
        } + DownloadQueueUx.FailedJob(
            "youtube", "https://x/1", ContentCategory.NAAT, "dup",
        )
        val decoded = DownloadQueueUx.decodeFailed(
            DownloadQueueUx.encodeFailed(many),
        )
        // Cap holds, the duplicate never restores twice, and the
        // display message can never break the line format.
        assertEquals(DownloadQueueUx.MAX_FAILED_PERSISTED, decoded.size)
        assertEquals(1, decoded.count { it.url == "https://x/1" })
        assertFalse(decoded[0].message.contains('|'))
        assertFalse(decoded[0].message.contains('\n'))
        assertTrue(decoded[0].message.length <= 200)
    }

    @Test fun failedDecodeKeepsRowWithUnknownCategory() {
        // v4.16: explicit unknown category fails closed
        // (never auto-classify into Songs); known rows and
        // a pipe inside the URL still round-trip.
        val decoded = DownloadQueueUx.decodeFailed(
            "youtube|BOGUS|some error|https://x/a|b\n" +
                "youtube|SONGS|some error|https://x/a|b\n" +
                "facebook|NAAT||https://x/2\n" +
                "broken-line",
        )
        assertEquals(2, decoded.size)
        assertEquals(ContentCategory.SONGS, decoded[0].category)
        assertEquals("https://x/a|b", decoded[0].url)
        assertEquals(ContentCategory.NAAT, decoded[1].category)
    }

    @Test fun heldStoreBlankAndForeignOwnerAreSafe() {
        val saved = DownloadQueueUx.encodePending(
            listOf(
                DownloadQueueUx.PendingJob(
                    "youtube", "https://x/1", ContentCategory.SONGS,
                ),
            ),
        )
        // A blank job changes nothing.
        assertEquals(
            saved,
            DownloadQueueUx.addHeld(
                saved, DownloadQueueUx.PendingJob("", "  "),
            ),
        )
        // Taking another engine's held jobs takes none and
        // keeps the saved text intact.
        val (taken, remaining) =
            DownloadQueueUx.takeHeld(saved, "facebook")
        assertTrue(taken.isEmpty())
        assertEquals(saved, remaining)
        // Taking from an empty store is empty, not a crash.
        val (none, rest) = DownloadQueueUx.takeHeld("", "youtube")
        assertTrue(none.isEmpty())
        assertEquals("", rest)
    }

    // ---- Trash ----

    @Test fun trashNamesHandleHiddenMultiDotAndSequences() {
        // Hidden-style name: the leading dot is not an extension.
        assertEquals(
            ".mp3 (1)",
            TrashPolicy.freeFileName(".mp3", setOf(".mp3")),
        )
        // Only the last dot splits the extension.
        assertEquals(
            "a.b (1).mp3",
            TrashPolicy.freeFileName("a.b.mp3", setOf("a.b.mp3")),
        )
        // A run of taken names skips to the first free number.
        assertEquals(
            "s (3).mp3",
            TrashPolicy.freeFileName(
                "s.mp3",
                setOf("s.mp3", "s (1).mp3", "s (2).mp3"),
            ),
        )
        // Case differs = a different file on this filesystem;
        // the exact desired name is still free.
        assertEquals(
            "Song.mp3",
            TrashPolicy.freeFileName("Song.mp3", setOf("song.mp3")),
        )
    }

    @Test fun restoredNamesHandleNoExtensionAndSequences() {
        assertEquals(
            "noext (restored)",
            TrashPolicy.restoredFileName("noext", setOf("noext")),
        )
        assertEquals(
            "s (restored 3).mp3",
            TrashPolicy.restoredFileName(
                "s.mp3",
                setOf(
                    "s.mp3", "s (restored).mp3",
                    "s (restored 2).mp3",
                ),
            ),
        )
        // A free original name is returned untouched even when
        // a "(restored)" sibling already exists.
        assertEquals(
            "s.mp3",
            TrashPolicy.restoredFileName(
                "s.mp3", setOf("s (restored).mp3"),
            ),
        )
    }

    @Test fun trashExpiryBoundaryIsExactAndNeverDeletes() {
        val trashedAt = 1_700_000_000_000L
        val expiry = TrashPolicy.expiresAt(trashedAt)
        assertEquals(
            trashedAt + TrashPolicy.RETENTION_MS, expiry,
        )
        assertFalse(TrashPolicy.isExpired(trashedAt, expiry - 1L))
        assertEquals(1, TrashPolicy.daysLeft(trashedAt, expiry - 1L))
        assertTrue(TrashPolicy.isExpired(trashedAt, expiry))
        assertEquals(0, TrashPolicy.daysLeft(trashedAt, expiry))
        // Expired subset of an empty trash is empty.
        assertTrue(TrashPolicy.expired(emptyList(), expiry).isEmpty())
    }

    // ---- Backup ----

    @Test fun autoBackupParsingFailsClosed() {
        // Only the exact stored names parse; anything else is
        // OFF / NEVER, so a corrupt preference can never start
        // a schedule or claim a backup happened.
        assertEquals(
            AutoBackupFrequency.OFF,
            AutoBackupPlan.parseFrequency("daily"),
        )
        assertEquals(
            AutoBackupFrequency.OFF,
            AutoBackupPlan.parseFrequency(" DAILY"),
        )
        assertEquals(
            AutoBackupStatus.NEVER,
            AutoBackupPlan.parseStatus("success"),
        )
        assertEquals(
            AutoBackupFrequency.DAILY,
            AutoBackupPlan.parseFrequency("DAILY"),
        )
        assertEquals(
            AutoBackupPlan.WEEK_MS,
            AutoBackupPlan.intervalMs(AutoBackupFrequency.WEEKLY),
        )
        assertEquals(1, AutoBackupPlan.sanitizeKeep(-3))
        assertEquals(5, AutoBackupPlan.sanitizeKeep(5))
    }

    @Test fun autoBackupDelayAndOwnFileLookalikes() {
        val now = 1_800_000_000_000L
        val day = AutoBackupPlan.DAY_MS
        // Off means no delay and no due time, whatever the past.
        assertEquals(
            0L,
            AutoBackupPlan.initialDelayMs(
                AutoBackupFrequency.OFF, now - 90 * day, now,
            ),
        )
        // Backed up an hour ago: first run is a day after that.
        assertEquals(
            day - 3_600_000L,
            AutoBackupPlan.initialDelayMs(
                AutoBackupFrequency.DAILY, now - 3_600_000L, now,
            ),
        )
        // Lookalikes retention must never touch.
        assertFalse(
            AutoBackupPlan.isOwnBackupFile(
                "music-downloader-auto-backup-20261217-120000.JSON",
            ),
        )
        assertFalse(
            AutoBackupPlan.isOwnBackupFile(
                "folder/music-downloader-auto-backup-20261217-120000.json",
            ),
        )
        assertFalse(
            AutoBackupPlan.isOwnBackupFile(
                "music-downloader-auto-backup-20261217-120000 (1) (2).json",
            ),
        )
        assertFalse(
            AutoBackupPlan.isOwnBackupFile(
                "music-downloader-auto-backup-2026121-120000.json",
            ),
        )
    }

    @Test fun autoBackupRetentionNegativeKeepKeepsNewest() {
        val now = 1_800_000_000_000L
        fun own(dayOffset: Long) = AutoBackupPlan.FolderFile(
            name = "music-downloader-auto-backup-202612" +
                "%02d-120000.json".format(10 + dayOffset),
            lastModified = now + dayOffset * AutoBackupPlan.DAY_MS,
            uri = "content://folder/$dayOffset",
        )
        val files = (0L..2L).map { own(it) }
        // keep <= 0 clamps to 1: the newest backup always stays.
        val deletions = AutoBackupPlan.retentionDeletions(files, -5)
        assertEquals(2, deletions.size)
        assertFalse(deletions.any { it.uri == own(2).uri })
        // Fewer files than keep: nothing is deleted.
        assertTrue(
            AutoBackupPlan.retentionDeletions(files, 10).isEmpty(),
        )
        assertTrue(
            AutoBackupPlan.retentionDeletions(emptyList(), 5).isEmpty(),
        )
    }

    @Test fun backupParseDedupesAndDropsCorruptRows() {
        // Duplicate videoIds and duplicate playlist names (any
        // case) collapse to the first copy; blank ids/names and
        // non-object rows are dropped, never fatal; negative
        // numbers clamp instead of poisoning the library.
        val json = """
            {
              "version": 2,
              "exportedAt": 42,
              "songs": [
                {"videoId": " a ", "title": "First", "uploader": "U",
                 "favourite": true, "category": "NAAT",
                 "durationSec": -9, "playCount": -3,
                 "favoritedAt": -1, "lastPlayedAt": 0},
                {"videoId": "a", "title": "Dupe", "uploader": "U",
                 "favourite": false, "category": "QAWWALI"},
                {"videoId": "  ", "title": "Blank", "uploader": "U"},
                "not-an-object",
                {"videoId": "b", "title": "Second", "uploader": "U",
                 "category": "QAWWALI"}
              ],
              "libraries": [
                {"name": "Favs", "songVideoIds": ["a", "a", " ", "b"]},
                {"name": "favs", "songVideoIds": ["b"]},
                {"name": "  ", "songVideoIds": ["a"]}
              ]
            }
        """.trimIndent()
        val parsed = BackupFormat.parse(json)
        // Identity is (videoId, category) since v3.81: the
        // same id in NAAT and QAWWALI is two songs.
        assertEquals(
            listOf("a", "a", "b"),
            parsed.songs.map { it.videoId },
        )
        assertEquals("First", parsed.songs[0].title)
        assertEquals("NAAT", parsed.songs[0].category)
        assertEquals(0L, parsed.songs[0].durationSec)
        assertEquals(0, parsed.songs[0].playCount)
        assertNull(parsed.songs[0].favoritedAt)
        assertNull(parsed.songs[0].lastPlayedAt)
        assertEquals(1, parsed.libraries.size)
        assertEquals(listOf("a", "b"), parsed.libraries[0].songVideoIds)
    }

    @Test fun backupParseRejectsNonBackupDocuments() {
        for (bad in listOf(
            "", "not json", "[]", "{}",
            """{"version": 0, "songs": []}""",
            """{"version": -1, "songs": []}""",
            """{"songs": []}""",
        )) {
            try {
                BackupFormat.parse(bad)
                fail("non-backup must be rejected: $bad")
            } catch (expected: IllegalArgumentException) {
                // expected: fail closed, never half-import
            }
        }
        // A versioned document with no arrays is an empty backup,
        // not an error.
        val empty = BackupFormat.parse("""{"version": 2}""")
        assertTrue(empty.songs.isEmpty())
        assertTrue(empty.libraries.isEmpty())
        assertNull(empty.settings)
    }

    @Test fun encryptedDetectionNeverClaimsPlainText() {
        assertFalse(EncryptedBackupFormat.isEncrypted(""))
        assertFalse(EncryptedBackupFormat.isEncrypted("not json"))
        assertFalse(EncryptedBackupFormat.isEncrypted("[]"))
        assertFalse(EncryptedBackupFormat.isEncrypted("{}"))
        assertFalse(
            EncryptedBackupFormat.isEncrypted(
                """{"version": 2, "songs": []}""",
            ),
        )
        assertFalse(
            EncryptedBackupFormat.isEncrypted(
                """{"format": "something-else"}""",
            ),
        )
    }

    // ---- Updater ----

    @Test fun resumeActionUnknownSizeAndOddStatuses() {
        val append = UpdateDownloadPolicy.ResumeAction.APPEND
        val restart = UpdateDownloadPolicy.ResumeAction.RESTART
        val retry = UpdateDownloadPolicy.ResumeAction.RETRY
        val failServer = UpdateDownloadPolicy.ResumeAction.FAIL_SERVER
        // Unknown published size: a honoured range still appends,
        // a 416 restarts, refusals fail, odd statuses retry.
        assertEquals(
            append,
            UpdateDownloadPolicy.resumeAction(100L, 0L, 206, 100L),
        )
        assertEquals(
            restart,
            UpdateDownloadPolicy.resumeAction(100L, 0L, 416, null),
        )
        assertEquals(
            failServer,
            UpdateDownloadPolicy.resumeAction(100L, 0L, 404, null),
        )
        assertEquals(
            retry,
            UpdateDownloadPolicy.resumeAction(100L, 0L, 302, null),
        )
        assertEquals(
            retry,
            UpdateDownloadPolicy.resumeAction(100L, 0L, 0, null),
        )
        // A complete .part wins over every server answer.
        assertEquals(
            UpdateDownloadPolicy.ResumeAction.COMPLETE,
            UpdateDownloadPolicy.resumeAction(500L, 500L, 404, null),
        )
        // Oversized .part: transient answers retry, a hard
        // refusal fails — neither appends to the wrong asset.
        assertEquals(
            retry,
            UpdateDownloadPolicy.resumeAction(600L, 500L, 503, null),
        )
        assertEquals(
            failServer,
            UpdateDownloadPolicy.resumeAction(600L, 500L, 403, null),
        )
    }

    @Test fun updateWriteAndSpaceBoundaries() {
        // Never write past the published size; exact room fits.
        assertEquals(0, UpdateDownloadPolicy.bytesToWrite(500L, 500L, 10))
        assertEquals(10, UpdateDownloadPolicy.bytesToWrite(490L, 500L, 10))
        assertEquals(5, UpdateDownloadPolicy.bytesToWrite(495L, 500L, 10))
        assertEquals(0, UpdateDownloadPolicy.bytesToWrite(0L, 500L, 0))
        assertEquals(0, UpdateDownloadPolicy.bytesToWrite(0L, 500L, -4))
        assertEquals(10, UpdateDownloadPolicy.bytesToWrite(0L, 0L, 10))
        // Space: remaining + margin exactly is enough, one byte
        // less is not; a negative remainder demands only margin.
        val margin = UpdateDownloadPolicy.SPACE_MARGIN_BYTES
        assertTrue(UpdateDownloadPolicy.hasSpaceFor(100L + margin, 100L))
        assertFalse(
            UpdateDownloadPolicy.hasSpaceFor(100L + margin - 1L, 100L),
        )
        assertTrue(UpdateDownloadPolicy.hasSpaceFor(margin, -50L))
        assertFalse(UpdateDownloadPolicy.hasSpaceFor(margin - 1L, -50L))
    }

    @Test fun contentRangeParsingRejectsLookalikes() {
        assertEquals(
            123L,
            UpdateDownloadPolicy.contentRangeStart("bytes 123-456/789"),
        )
        assertEquals(
            0L, UpdateDownloadPolicy.contentRangeStart("  bytes 0-99/*"),
        )
        assertNull(UpdateDownloadPolicy.contentRangeStart(null))
        assertNull(UpdateDownloadPolicy.contentRangeStart(""))
        assertNull(
            UpdateDownloadPolicy.contentRangeStart("bytes */789"),
        )
        assertNull(
            UpdateDownloadPolicy.contentRangeStart("items 123-456/789"),
        )
        // An overflowing start is unknown, never a wrapped value.
        assertNull(
            UpdateDownloadPolicy.contentRangeStart(
                "bytes 99999999999999999999-1/2",
            ),
        )
    }

    @Test fun failureClassificationNamesTheRealCause() {
        // Storage words win over an HTTP status: a full disk is
        // never reported as a connection/server problem.
        assertEquals(
            UpdateDownloadPolicy.FailureKind.STORAGE,
            UpdateDownloadPolicy.classifyFailure(
                503, "write failed: No space left on device",
            ),
        )
        assertTrue(
            UpdateDownloadPolicy.isStorageError("ENOSPC (errno 28)"),
        )
        assertFalse(UpdateDownloadPolicy.isStorageError(null))
        assertFalse(
            UpdateDownloadPolicy.isStorageError("connection reset"),
        )
        assertEquals(
            UpdateDownloadPolicy.FailureKind.SERVER,
            UpdateDownloadPolicy.classifyFailure(404, "not found"),
        )
        assertEquals(
            UpdateDownloadPolicy.FailureKind.NETWORK,
            UpdateDownloadPolicy.classifyFailure(302, "socket closed"),
        )
        assertEquals(
            UpdateDownloadPolicy.FailureKind.UNKNOWN,
            UpdateDownloadPolicy.classifyFailure(null, null),
        )
        // Backoff is capped and defined for any attempt number.
        assertEquals(2_000L, UpdateDownloadPolicy.backoffMs(1))
        assertEquals(20_000L, UpdateDownloadPolicy.backoffMs(99))
        assertEquals(20_000L, UpdateDownloadPolicy.backoffMs(0))
    }

    @Test fun abiNamesRoundTripAndUnknownFailsClosed() {
        for (abi in listOf(
            UpdateLogic.ABI_UNIVERSAL,
            UpdateLogic.ABI_ARM64_V8A,
            UpdateLogic.ABI_ARMEABI_V7A,
        )) {
            val asset = UpdateLogic.assetNameForAbi(abi)
            assertEquals(abi, UpdateLogic.abiForAssetName(asset!!))
            assertEquals(abi, UpdateLogic.abiForApkUrl(
                UpdateLogic.apkUrlForAbi(abi)!!,
            ))
            assertTrue(
                UpdateLogic.isAllowedApkUrl(
                    UpdateLogic.apkUrlForAbi(abi)!!,
                ),
            )
        }
        // Unknown ABI/asset/URL never maps to a real file.
        assertNull(UpdateLogic.assetNameForAbi("x86_64"))
        assertNull(UpdateLogic.apkUrlForAbi("riscv64"))
        assertNull(UpdateLogic.abiForAssetName("other.apk"))
        assertNull(
            UpdateLogic.abiForApkUrl(
                "https://example.com/music-downloader-debug.apk",
            ),
        )
        // Case/whitespace from the OS still resolves.
        assertEquals(
            "music-downloader-arm64-v8a.apk",
            UpdateLogic.assetNameForAbi(" ARM64-V8A "),
        )
    }

    @Test fun updateFileNamesIsolateAbiAndChecksum() {
        val shaA = "a".repeat(64)
        val shaB = "b".repeat(64)
        val arm = UpdateLogic.updateApkFileName("arm64-v8a", shaA)
        val v7 = UpdateLogic.updateApkFileName("armeabi-v7a", shaA)
        val armNext = UpdateLogic.updateApkFileName("arm64-v8a", shaB)
        // One variant/release can never reuse another's bytes.
        assertTrue(arm != v7)
        assertTrue(arm != armNext)
        assertEquals(
            "$arm.part",
            UpdateLogic.updatePartFileName("arm64-v8a", shaA),
        )
        // Unknown ABI/checksum fall back to safe fixed names,
        // never to caller-controlled path text.
        assertEquals(
            "music-downloader-update-universal-unknown.apk",
            UpdateLogic.updateApkFileName("../../etc", "junk"),
        )
        assertFalse(
            UpdateLogic.updateApkFileName("arm64-v8a", shaA)
                .contains('/'),
        )
    }

    @Test fun trustedReleaseNeedsUrlChecksumAndSize() {
        val sha = "c".repeat(64)
        assertTrue(
            UpdateLogic.isTrustedRelease(
                UpdateLogic.EXPECTED_APK_URL, sha, 1_000L,
            ),
        )
        assertTrue(
            UpdateLogic.isTrustedRelease(
                UpdateLogic.apkUrlForAbi("arm64-v8a")!!,
                "sha256:$sha", 1_000L,
            ),
        )
        assertFalse(
            UpdateLogic.isTrustedRelease(
                "https://example.com/music-downloader-debug.apk",
                sha, 1_000L,
            ),
        )
        assertFalse(
            UpdateLogic.isTrustedRelease(
                UpdateLogic.EXPECTED_APK_URL, "not-a-sha", 1_000L,
            ),
        )
        assertFalse(
            UpdateLogic.isTrustedRelease(
                UpdateLogic.EXPECTED_APK_URL, sha, 0L,
            ),
        )
        assertFalse(
            UpdateLogic.isTrustedRelease(
                UpdateLogic.EXPECTED_APK_URL, sha, -1L,
            ),
        )
    }

    @Test fun chooseAbiNeverGuessesAnotherVariant() {
        // Phone supports only an ABI with no split and no
        // universal published: nothing safe to offer.
        assertNull(
            UpdateLogic.chooseAbi(
                listOf("x86_64"), listOf("arm64-v8a"),
            ),
        )
        assertNull(UpdateLogic.chooseAbi(emptyList(), emptyList()))
        // First supported split wins, in phone order.
        assertEquals(
            "armeabi-v7a",
            UpdateLogic.chooseAbi(
                listOf("armeabi-v7a", "arm64-v8a"),
                listOf("arm64-v8a", "armeabi-v7a", "universal"),
            ),
        )
        // Universal is the only fallback.
        assertEquals(
            "universal",
            UpdateLogic.chooseAbi(
                listOf("x86_64"), listOf("universal"),
            ),
        )
    }
}
