package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiIndexEntry
import com.offerpk.musicdownloader.ai.PodcastAiPolicy
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.download.AntiBlockPolicy
import com.offerpk.musicdownloader.download.BatchLinkIntake
import com.offerpk.musicdownloader.download.BatchLinkStatus
import com.offerpk.musicdownloader.download.BudgetAction
import com.offerpk.musicdownloader.download.BudgetDecision
import com.offerpk.musicdownloader.download.DownloadDataSaver
import com.offerpk.musicdownloader.download.DownloadErrorKind
import com.offerpk.musicdownloader.download.DownloadIntegrity
import com.offerpk.musicdownloader.download.DownloadQueueUx
import com.offerpk.musicdownloader.download.PendingPublish
import com.offerpk.musicdownloader.playback.RadioBrowseQuery
import com.offerpk.musicdownloader.podcast.PodcastUrduPolicy
import com.offerpk.musicdownloader.update.UpdateDownloadPolicy
import com.offerpk.musicdownloader.update.UpdateLogic
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v4.16 asal gaps: parallel bytes, category truth, honest waits. */
class AsalGapsV416Test {

    @Test fun cancelSweepNeverTouchesPartAfterSnapshot() {
        val now = 1_000_000L
        val start = now - 60_000L
        // v4.50 Core 3: identity must also prove the
        // partial is this task's own output.
        val mine = setOf(
            DownloadIntegrity.OutputIdentity.prefix("mine"),
        )
        assertTrue(
            DownloadIntegrity.shouldSweepOnCancel(
                "mine.mp3.part", now - 1_000L, now, start,
                identities = mine,
            ),
        )
        // Parallel engine still writing after the cancel
        // snapshot: its .part survives.
        assertFalse(
            DownloadIntegrity.shouldSweepOnCancel(
                "other.mp3.part", now + 5_000L, now, start,
                identities = mine,
            ),
        )
    }

    @Test fun pendingPublishReRecordedDuringReconcileSurvives() {
        val old = PendingPublish.Entry(
            "/p/song.mp3", false, "Songs", "youtube", 100L,
        )
        val fresh = old.copy(atMs = 200L)
        val merged = PendingPublish.mergeAfterReconcile(
            current = listOf(fresh),
            clearedPaths = setOf(old.privatePath),
            failed = emptyList(),
            snapshot = listOf(old),
        )
        assertEquals(listOf(fresh), merged)
        // The exact snapshot entry itself still clears.
        assertTrue(
            PendingPublish.mergeAfterReconcile(
                current = listOf(old),
                clearedPaths = setOf(old.privatePath),
                failed = emptyList(),
                snapshot = listOf(old),
            ).isEmpty(),
        )
        // Decode dedupes corrupt prefs. v4.50 Enh 4:
        // no silent cap eviction — all 30 retained,
        // overflow counted visibly instead.
        val raw = (1..30).joinToString("\n") {
            "/p/$it.mp3\t0\tSongs\tyoutube\t$it"
        } + "\n/p/30.mp3\t0\tSongs\tyoutube\t99"
        assertEquals(30, PendingPublish.decode(raw).size)
        assertEquals(10, PendingPublish.overflowCountFor(30))
        // Tab in a field never persists/corrupts neighbours.
        val bad = old.copy(privatePath = "/p/a\tb.mp3")
        assertEquals(
            listOf(old),
            PendingPublish.decode(
                PendingPublish.encode(listOf(bad, old)),
            ),
        )
    }

    @Test fun decodeFailedUnknownCategoryFailsClosed() {
        val v2 = "v2|youtube|FUTURE_KIND|opts|msg|" +
            "https://youtu.be/abc"
        val plain = "youtube|FUTURE_KIND|msg|https://youtu.be/abc"
        assertTrue(DownloadQueueUx.decodeFailed(v2).isEmpty())
        assertTrue(DownloadQueueUx.decodeFailed(plain).isEmpty())
        val naat = "youtube|NAAT|msg|https://youtu.be/abc"
        assertEquals(
            ContentCategory.NAAT,
            DownloadQueueUx.decodeFailed(naat).single().category,
        )
        // Line-breaking owner/url never persists.
        val bad = DownloadQueueUx.FailedJob(
            owner = "you|tube", url = "https://youtu.be/abc",
        )
        val badUrl = DownloadQueueUx.FailedJob(
            owner = "youtube", url = "https://youtu.be/a\nb",
        )
        assertEquals(
            "", DownloadQueueUx.encodeFailed(listOf(bad, badUrl)),
        )
    }

    @Test fun updaterAcceptsPartial206Chunk() {
        assertTrue(
            UpdateDownloadPolicy.bodyMatchesAsset(
                httpStatus = 206,
                contentLength = 400L,
                existingBytes = 600L,
                expectedBytes = 2_000L,
                contentRangeHeader = "bytes 600-999/2000",
            ),
        )
        // Wrong total / length disagreement still rejected.
        assertFalse(
            UpdateDownloadPolicy.bodyMatchesAsset(
                206, 400L, 600L, 2_000L, "bytes 600-999/3000",
            ),
        )
        assertFalse(
            UpdateDownloadPolicy.bodyMatchesAsset(
                206, 399L, 600L, 2_000L, "bytes 600-999/2000",
            ),
        )
        // Full remainder still accepted.
        assertTrue(
            UpdateDownloadPolicy.bodyMatchesAsset(
                206, 1_400L, 600L, 2_000L, "bytes 600-1999/2000",
            ),
        )
    }

    @Test fun queueRetryForbiddenWithPrivateOrStorageNeverRetries() {
        assertNull(
            DownloadIntegrity.queueRetryDelayMs(
                "HTTP Error 403: Forbidden",
                "This video is private, login required",
                count = 1,
            ),
        )
        assertNull(
            DownloadIntegrity.queueRetryDelayMs(
                "HTTP Error 403: Forbidden",
                "No space left on device",
                count = 1,
            ),
        )
        // Plain 403/signature keeps its proven retry.
        assertTrue(
            DownloadIntegrity.queueRetryDelayMs(
                "HTTP Error 403: Forbidden",
                "signature verification failed",
                count = 1,
            ) != null,
        )
    }

    @Test fun retryAfterNeverShortensBaseBackoff() {
        val delay = AntiBlockPolicy.retryDelayMs(
            DownloadErrorKind.RATE_LIMITED, attempt = 1,
            retryAfterSec = 1L,
        )
        assertEquals(20_000L, delay)
        // A longer hint still wins; past cap honest fail.
        assertEquals(
            30_000L,
            AntiBlockPolicy.retryDelayMs(
                DownloadErrorKind.RATE_LIMITED, 1, 30L,
            ),
        )
        assertNull(
            AntiBlockPolicy.retryDelayMs(
                DownloadErrorKind.RATE_LIMITED, 1, 999L,
            ),
        )
    }

    @Test fun indexTombstonePreviousFormKeysExist() {
        // The move carries all three forms (source guard:
        // migrate is Android-bound, keys are pure).
        val prev = AiIndexEntry.previousKeyOf(
            "Dil", "Singer", ContentCategory.SONGS,
        )
        val prevNaat = AiIndexEntry.previousKeyOf(
            "Dil", "Singer", ContentCategory.NAAT,
        )
        assertTrue(prev.startsWith("SONGS|"))
        assertTrue(prevNaat.startsWith("NAAT|"))
        val src = File(
            "src/main/java/com/offerpk/musicdownloader/" +
                "ai/AiIndex.kt",
        ).readText()
        assertTrue(
            src.contains(
                "AiIndexEntry.previousKeyOf(name, artist, from)",
            ),
        )
        assertTrue(
            src.contains(
                "AiIndexEntry.previousKeyOf(name, artist, to)",
            ),
        )
    }

    @Test fun podcastSeenKeepsFiveThousandShownPicks() {
        var seen = (1..600).map { "id$it" }
        seen = PodcastAiPolicy.appendSeen(seen, "new")
        assertEquals(601, seen.size)
        assertTrue("id1" in seen)
        val big = PodcastAiPolicy.appendSeen(
            (1..6_000).map { "id$it" }, "new",
        )
        assertEquals(PodcastAiPolicy.MAX_SEEN, big.size)
        assertEquals("new", big.last())
    }

    @Test fun radioCacheKeyFoldsUrduAndSpaces() {
        val a = RadioBrowseQuery(search = "  نعت   ریڈیو ")
        val b = RadioBrowseQuery(search = "نعت ریڈیو")
        assertEquals(a.cacheKey, b.cacheKey)
        val arabic = RadioBrowseQuery(search = "يك")
        val urdu = RadioBrowseQuery(search = "یک")
        assertEquals(arabic.cacheKey, urdu.cacheKey)
        assertEquals(
            120,
            RadioBrowseQuery(search = "x".repeat(300))
                .trimmedSearch.length,
        )
    }

    @Test fun overflowNeverAllowsOrWraps() {
        val status = DownloadDataSaver.evaluateBudget(
            metered = true, wifiUnlimited = false,
            dailyUsedBytes = Long.MAX_VALUE - 10L,
            monthlyUsedBytes = 0L,
            dailyBudgetMb = 100, monthlyBudgetMb = 0,
            action = BudgetAction.PAUSE_AT_LIMIT,
            estimatedAdditionalBytes = 1_000_000L,
        )
        assertEquals(BudgetDecision.PAUSE, status.decision)
        assertFalse(
            UpdateDownloadPolicy.hasSpaceFor(
                availableBytes = 1_000L,
                remainingBytes = Long.MAX_VALUE - 10L,
            ),
        )
        assertEquals(
            50,
            UpdateLogic.percent(
                Long.MAX_VALUE / 2, Long.MAX_VALUE,
            ),
        )
        assertFalse(
            UpdateLogic.isTrustedRelease(
                "https://github.com/OfferPk/music-downloader/" +
                    "releases/download/latest/x.apk",
                "a".repeat(64),
                3_000_000_000L,
            ),
        )
    }

    @Test fun autodjStringsLocaleTruth() {
        val en = File("src/main/res/values/strings.xml")
            .readText()
        val ur = File("src/main/res/values-ur/strings.xml")
            .readText()
        assertTrue(en.contains(">Play mix<"))
        assertFalse(en.contains("Mix chalain"))
        assertTrue(ur.contains("مکس چلائیں"))
        assertFalse(ur.contains("Mix chalain"))
        assertTrue(ur.contains(">نعت<"))
    }

    @Test fun urOrigBeatsManualEnglish() {
        val langs = PodcastUrduPolicy.CAPTION_ATTEMPTS
            .map { it.subLangs }
        assertTrue(
            langs.indexOf("ur-orig") <
                langs.indexOf("en,en-US,en-GB,en-orig"),
        )
        val fetcher = File(
            "src/main/java/com/offerpk/musicdownloader/" +
                "podcast/PodcastCaptionFetcher.kt",
        ).readText()
        assertTrue(fetcher.contains("\"|v416\""))
    }

    @Test fun batchFragmentTokenMarkedPrivate() {
        val frag = BatchLinkIntake.parse(
            "https://example.com/watch#access_token=abc123",
        )
        assertEquals(
            BatchLinkStatus.PRIVATE_LOOKING,
            frag.items.single().status,
        )
        val semi = BatchLinkIntake.parse(
            "https://example.com/watch;token=abc123",
        )
        assertEquals(
            BatchLinkStatus.PRIVATE_LOOKING,
            semi.items.single().status,
        )
    }

    @Test fun podcastSwitchRowsOneTalkBackStop() {
        val src = File(
            "src/main/java/com/offerpk/musicdownloader/" +
                "ui/PodcastScreen.kt",
        ).readText()
        // v4.37: backlog-prefetch toggle is the third
        // one-stop switch row. v4.47 Enh2: interest
        // row, category pill and collapsible header
        // are also one TalkBack stop each (3 + 3).
        // v4.57: episode duration/progress row is one more (7).
        // v4.58: notes panel header row is one more (8).
        // v4.59: catchup card header row is one more (9).
        assertEquals(
            9,
            src.split("semantics(mergeDescendants = true)")
                .size - 1,
        )
    }

    @Test fun dayKeyStableAsciiDigits() {
        assertEquals(
            "2026-12-28", DownloadDataSaver.dayKey(2026, 12, 28),
        )
        assertEquals(
            "2026-12", DownloadDataSaver.monthKey(2026, 12),
        )
        val src = File(
            "src/main/java/com/offerpk/musicdownloader/" +
                "download/DownloadDataSaver.kt",
        ).readText()
        assertTrue(src.contains("java.util.Locale.US, year"))
    }
}
