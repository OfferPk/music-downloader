package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.GeminiGenerateOutcome
import com.offerpk.musicdownloader.ai.GeminiGenerateResult
import com.offerpk.musicdownloader.ai.PodcastCategoryAiPolicy
import com.offerpk.musicdownloader.ai.PodcastCategoryAiService
import com.offerpk.musicdownloader.ai.PodcastCategoryClassifyFailure
import com.offerpk.musicdownloader.ai.PodcastClassifyAttempt
import com.offerpk.musicdownloader.ai.PodcastClassifyAttemptStore
import com.offerpk.musicdownloader.ai.PodcastClassifyLedger
import com.offerpk.musicdownloader.data.AutoBackupPlan
import com.offerpk.musicdownloader.download.PodcastCategory
import com.offerpk.musicdownloader.download.PodcastEpisode
import com.offerpk.musicdownloader.download.PodcastInterestAccrual
import com.offerpk.musicdownloader.download.PodcastInterestLedgerPolicy
import com.offerpk.musicdownloader.download.PodcastInterestLedgerState
import com.offerpk.musicdownloader.download.PodcastInterestLedgerStore
import com.offerpk.musicdownloader.download.PodcastInterestQuickSkip
import com.offerpk.musicdownloader.playback.RadioBrowser
import com.offerpk.musicdownloader.playback.RadioHealAttemptStore
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.51 slice B asal gaps: classify run cap, Gemini
 * outcome race, radio heal answered-empty, auto-backup
 * retention sach, classify ledger hifazat, interest
 * reset sach.
 */
class AsalGapsV451SliceBTest {

    private fun episode(id: String) = PodcastEpisode(
        id = id,
        url = "https://www.youtube.com/watch?v=$id",
        title = "Fiber talk $id",
        show = "ISP Show",
        durationMs = 3_600_000L,
    )

    // ---- Core 4: classify run cap ----

    @Test
    fun `one classify run asks at most five batches`() {
        assertEquals(
            5, PodcastCategoryAiPolicy.MAX_BATCHES_PER_RUN,
        )
        for (asked in 0 until 5) {
            assertTrue(
                PodcastCategoryAiPolicy
                    .runMayAskAnotherBatch(asked),
            )
        }
        assertFalse(
            PodcastCategoryAiPolicy
                .runMayAskAnotherBatch(5),
        )
        assertFalse(
            PodcastCategoryAiPolicy
                .runMayAskAnotherBatch(50),
        )
        // Worst case one trigger: 5 calls, 100 rows —
        // never a whole restore backlog at once.
        assertEquals(
            100,
            PodcastCategoryAiPolicy.MAX_BATCHES_PER_RUN *
                PodcastCategoryAiPolicy.MAX_BATCH,
        )
    }

    // ---- Core 5: Gemini outcome race ----

    @Test
    fun `classify reads its own outcome not a shared slot`() =
        runBlocking {
            var call = 0
            val service = PodcastCategoryAiService(
                readKey = { "key" },
                generate = { _, _ ->
                    call++
                    if (call == 1) {
                        GeminiGenerateResult(
                            null,
                            GeminiGenerateOutcome
                                .RATE_LIMITED,
                        )
                    } else {
                        // A later call's different outcome
                        // can never rewrite the first
                        // call's reason, and vice versa.
                        GeminiGenerateResult(
                            null,
                            GeminiGenerateOutcome
                                .INVALID_KEY,
                        )
                    }
                },
            )
            assertEquals(
                PodcastCategoryAiService.Result.Failed(
                    PodcastCategoryClassifyFailure
                        .RATE_LIMITED,
                ),
                service.classify(listOf(episode("a"))),
            )
            assertEquals(
                PodcastCategoryAiService.Result.Failed(
                    PodcastCategoryClassifyFailure
                        .INVALID_KEY,
                ),
                service.classify(listOf(episode("b"))),
            )
        }

    // ---- Core 6: radio heal answered-empty ----

    @Test
    fun `answered empty is not transport failure`() {
        // Directory answered, uuid unknown: burn.
        assertEquals(
            RadioBrowser.HealFetchOutcome.AnsweredEmpty,
            RadioBrowser.fetchByUuidOutcome(
                "dead-uuid",
                transport = { "[]" },
            ),
        )
        // No mirror answered: heal remains.
        assertEquals(
            RadioBrowser.HealFetchOutcome
                .TransportFailure,
            RadioBrowser.fetchByUuidOutcome(
                "dead-uuid",
                transport = { throw IOException("offline") },
            ),
        )
        // Garbage is not an answer either.
        assertEquals(
            RadioBrowser.HealFetchOutcome
                .TransportFailure,
            RadioBrowser.fetchByUuidOutcome(
                "dead-uuid",
                transport = { "not json" },
            ),
        )
        // Exact row found.
        val found = RadioBrowser.fetchByUuidOutcome(
            "abc",
            transport = {
                """[{"stationuuid":"abc","name":"S",""" +
                    """"url":"https://example.com/live"}]"""
            },
        )
        assertTrue(
            found is RadioBrowser.HealFetchOutcome.Found,
        )
        assertEquals(
            "https://example.com/live",
            (found as RadioBrowser.HealFetchOutcome.Found)
                .station.streamUrl,
        )
        // An unaskable uuid burns without any transport.
        var calls = 0
        assertEquals(
            RadioBrowser.HealFetchOutcome.AnsweredEmpty,
            RadioBrowser.fetchByUuidOutcome(
                "bad uuid",
                transport = { calls++; "[]" },
            ),
        )
        assertEquals(0, calls)
    }

    @Test
    fun `spent heal keys persist and survive torn write`() {
        val dir = Files.createTempDirectory(
            "v451-heal",
        ).toFile()
        try {
            val store = RadioHealAttemptStore(dir)
            assertTrue(store.read().isEmpty())
            assertTrue(
                store.write(setOf("abc|https://x/dead")),
            )
            assertTrue(
                store.write(
                    setOf(
                        "abc|https://x/dead",
                        "xyz|https://y/dead",
                    ),
                ),
            )
            // v4.52 Core 10: stored keys are hashed;
            // the spent heal is the same, the URL
            // itself is never stored.
            assertEquals(
                setOf(
                    "abc|" + RadioBrowser.sha256Hex(
                        "https://x/dead",
                    ),
                    "xyz|" + RadioBrowser.sha256Hex(
                        "https://y/dead",
                    ),
                ),
                RadioHealAttemptStore(dir).read(),
            )
            // Torn main: last-good copy answers, the
            // spent attempt is not forgotten.
            File(
                dir, RadioHealAttemptStore.FILE_NAME,
            ).writeText("torn-row-without-pipe")
            assertEquals(
                setOf(
                    "abc|" + RadioBrowser.sha256Hex(
                        "https://x/dead",
                    ),
                ),
                RadioHealAttemptStore(dir).read(),
            )
            // Codec junk never becomes a key; an old
            // URL key migrates on decode.
            assertEquals(
                setOf(
                    "abc|" + RadioBrowser.sha256Hex(
                        "https://x/dead",
                    ),
                ),
                RadioBrowser.decodeHealAttemptKeys(
                    "junk\nabc|https://x/dead\n",
                ),
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---- Core 10: auto-backup retention sach ----

    private fun backup(
        stamp: String,
        lastModified: Long,
        uri: String,
    ) = AutoBackupPlan.FolderFile(
        name = "music-downloader-auto-backup-" +
            "$stamp.json",
        lastModified = lastModified,
        uri = uri,
    )

    @Test
    fun `future named old copy never prunes newer backup`() {
        val futureNamedOld = backup(
            "20990101-000000-000", 1_000L, "content://old",
        )
        val pastNamedNew = backup(
            "20200101-000000-000", 9_000L, "content://new",
        )
        assertEquals(
            listOf("content://old"),
            AutoBackupPlan.retentionDeletions(
                listOf(futureNamedOld, pastNamedNew),
                keep = 1,
            ).map { it.uri },
        )
        // Just-written is kept even if its mtime is the
        // oldest (clock moved backwards mid-write).
        val justWritten = backup(
            "20261230-120000-000", 500L, "content://just",
        )
        val deletions = AutoBackupPlan.retentionDeletions(
            listOf(justWritten, pastNamedNew),
            keep = 1,
            justWrittenUri = "content://just",
        )
        assertEquals(
            listOf("content://new"),
            deletions.map { it.uri },
        )
        // Same lastModified: name stamp breaks the tie.
        val a = backup(
            "20261230-100000-000", 5_000L, "content://a",
        )
        val b = backup(
            "20261230-110000-000", 5_000L, "content://b",
        )
        assertEquals(
            listOf("content://a"),
            AutoBackupPlan.retentionDeletions(
                listOf(a, b), keep = 1,
            ).map { it.uri },
        )
    }

    // ---- Enh 3: classify ledger hifazat ----

    private fun fingerprint(n: Int): String =
        "%032x".format(n)

    @Test
    fun `answered rows survive ledger prune`() {
        val answered = (0 until 400).associate { n ->
            fingerprint(n) to PodcastClassifyAttempt(
                fingerprint = fingerprint(n),
                attemptedAtMs = 1_000L + n,
                answered = true,
            )
        }
        val fresh = (400 until 600).associate { n ->
            fingerprint(n) to PodcastClassifyAttempt(
                fingerprint = fingerprint(n),
                attemptedAtMs = 100_000L + n,
            )
        }
        val pruned = PodcastCategoryAiPolicy
            .pruneAttempts(answered + fresh)
        assertEquals(500, pruned.size)
        // Every answered row survives, however old.
        assertTrue(
            answered.keys.all { it in pruned },
        )
        // The newest unprotected fill the room; the
        // oldest unprotected prune first.
        assertTrue(fingerprint(599) in pruned)
        assertFalse(fingerprint(400) in pruned)
        // Exhausted-by-cap rows are protected too.
        val exhausted = (0 until 600).associate { n ->
            fingerprint(n) to PodcastClassifyAttempt(
                fingerprint = fingerprint(n),
                attemptedAtMs = n.toLong(),
                autoFailures =
                PodcastCategoryAiPolicy.MAX_AUTO_ATTEMPTS,
            )
        }
        assertEquals(
            600,
            PodcastCategoryAiPolicy
                .pruneAttempts(exhausted).size,
        )
    }

    @Test
    fun `torn ledger write falls back to last good`() {
        val dir = Files.createTempDirectory(
            "v451-ledger",
        ).toFile()
        try {
            val store = PodcastClassifyAttemptStore(dir)
            val first = PodcastClassifyLedger(
                attempts = mapOf(
                    fingerprint(1) to
                        PodcastClassifyAttempt(
                            fingerprint(1), 1_000L,
                            answered = true,
                        ),
                ),
            )
            val second = PodcastClassifyLedger(
                attempts = first.attempts + (
                    fingerprint(2) to
                        PodcastClassifyAttempt(
                            fingerprint(2), 2_000L,
                            answered = true,
                        )
                    ),
            )
            assertTrue(store.write(first))
            assertTrue(store.write(second))
            assertEquals(
                second.attempts.keys,
                PodcastClassifyAttemptStore(dir)
                    .read().attempts.keys,
            )
            // Torn main (truncated row): the last-good
            // ledger answers, never a silent empty.
            val main = File(
                dir, PodcastClassifyAttemptStore.FILE_NAME,
            )
            val encoded = PodcastCategoryAiPolicy
                .encodeLedger(second)
            assertTrue(
                PodcastCategoryAiPolicy
                    .isValidLedgerText(encoded),
            )
            val torn = encoded.dropLast(10)
            assertFalse(
                PodcastCategoryAiPolicy
                    .isValidLedgerText(torn),
            )
            main.writeText(torn)
            assertEquals(
                first.attempts.keys,
                PodcastClassifyAttemptStore(dir)
                    .read().attempts.keys,
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---- Enh 4: interest reset sach ----

    @Test
    fun `pre reset accrual and skip are dropped`() {
        val state = PodcastInterestLedgerState(
            resetAtMs = 10_000L,
        )
        fun accrual(atMs: Long) = PodcastInterestAccrual(
            episodeId = "ep1",
            category = PodcastCategory.ISP,
            deltaMs = 5_000L,
            atMs = atMs,
            durationMs = 3_600_000L,
        )
        // At the reset instant and before: dropped.
        assertEquals(
            state,
            PodcastInterestLedgerPolicy.recordDelta(
                state, accrual(10_000L),
            ),
        )
        assertEquals(
            state,
            PodcastInterestLedgerPolicy.recordDelta(
                state, accrual(9_999L),
            ),
        )
        // After the reset: counts.
        val after = PodcastInterestLedgerPolicy
            .recordDelta(state, accrual(10_001L))
        assertEquals(
            5_000L, after.entry("ep1")!!.effectiveMs,
        )
        fun skip(atMs: Long) = PodcastInterestQuickSkip(
            episodeId = "ep1",
            category = PodcastCategory.ISP,
            sessionListenedMs = 5_000L,
            atMs = atMs,
        )
        assertEquals(
            state,
            PodcastInterestLedgerPolicy.recordQuickSkip(
                state, skip(10_000L),
            ),
        )
        assertTrue(
            PodcastInterestLedgerPolicy.recordQuickSkip(
                state, skip(10_001L),
            ).entry("ep1")!!.effectivePenaltyMs > 0L,
        )
    }

    @Test
    fun `queued pre reset accrual cannot resurrect bars`() {
        val dir = Files.createTempDirectory(
            "v451-interest",
        ).toFile()
        try {
            val file = File(dir, "ledger.v1")
            val store = PodcastInterestLedgerStore(file)
            fun accrual(
                deltaMs: Long,
                atMs: Long,
                flushNow: Boolean = false,
            ) = PodcastInterestAccrual(
                episodeId = "ep1",
                category = PodcastCategory.ISP,
                deltaMs = deltaMs,
                atMs = atMs,
                durationMs = 3_600_000L,
                flushNow = flushNow,
            )
            // Listening lands, then the user resets.
            assertTrue(
                store.recordAccrual(
                    accrual(20_000L, 190_000L, true),
                ),
            )
            assertTrue(store.reset(200_000L))
            assertEquals(
                0L,
                store.load().entry("ep1")!!.effectiveMs,
            )
            // A queued pre-reset tick arrives late and
            // buffers beside a genuine post-reset tick.
            assertTrue(
                store.recordAccrual(
                    accrual(20_000L, 195_000L),
                ),
            )
            assertTrue(
                store.recordAccrual(
                    accrual(5_000L, 205_000L),
                ),
            )
            assertTrue(store.flushPending())
            // Only the post-reset listening counts.
            assertEquals(
                5_000L,
                store.load().entry("ep1")!!.effectiveMs,
            )
        } finally {
            dir.deleteRecursively()
        }
    }
}
