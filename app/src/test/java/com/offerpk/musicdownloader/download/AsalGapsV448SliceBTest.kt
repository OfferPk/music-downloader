package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.ai.GeminiGenerateOutcome
import com.offerpk.musicdownloader.ai.GeminiGeneratePolicy
import com.offerpk.musicdownloader.ai.PodcastAiPolicy
import com.offerpk.musicdownloader.ai.PodcastAutoRecheckBus
import com.offerpk.musicdownloader.ai.PodcastCategoryAiPolicy
import com.offerpk.musicdownloader.ai.PodcastCategoryAutoDecision
import com.offerpk.musicdownloader.ai.PodcastCategoryClassifyFailure
import com.offerpk.musicdownloader.ai.PodcastClassifyLedger
import com.offerpk.musicdownloader.ai.PodcastHistoryItem
import com.offerpk.musicdownloader.search.SearchResult
import java.io.File
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.48 slice B asal gaps (Core 1/2/3 + Enh1):
 * partial Gemini classify answers (answered only
 * where parsed, omitted bounded retry, manual
 * failure never eats the auto cap, thinking budget
 * + finishReason sach), automatic recheck timing,
 * daily pick evolving from really-played interest
 * locally only, and the interest-ledger flush
 * throttle with its bounded crash window.
 */
class AsalGapsV448SliceBTest {

    private val now = 1_800_000_000_000L

    private fun fp(seed: String): String =
        PodcastCategoryAiPolicy.fingerprint(seed, "Show")

    // ---- Core 1: partial answer ledger ----

    @Test
    fun `partial answer marks only parsed answered, omitted retries bounded`() {
        val answered = fp("Fiber router talk")
        val omitted = fp("Business growth talk")
        var ledger = PodcastCategoryAiPolicy
            .ledgerAfterAnswered(
                PodcastClassifyLedger(),
                answeredFingerprints = listOf(answered),
                omittedFingerprints = listOf(omitted),
                nowMs = now,
                manual = false,
            )
        assertTrue(ledger.attempts[answered]!!.answered)
        assertTrue(ledger.attempts[answered]!!.autoExhausted)
        val omittedRow = ledger.attempts[omitted]!!
        assertFalse(omittedRow.answered)
        assertEquals(1, omittedRow.omittedAttempts)
        assertFalse(omittedRow.autoExhausted)
        // Omitted row is auto-eligible again (bounded).
        assertEquals(
            PodcastCategoryAutoDecision.RUN,
            PodcastCategoryAiPolicy
                .autoDecisionForFingerprints(
                    listOf(omitted), ledger,
                    hasKey = true, running = false,
                    networkAllowed = true,
                    backoffUntilMs = 0L, nowMs = now,
                ),
        )
        // Two more automatic omissions reach the cap:
        // total automatic asks bounded, never a loop.
        repeat(2) { step ->
            ledger = PodcastCategoryAiPolicy
                .ledgerAfterAnswered(
                    ledger,
                    answeredFingerprints = listOf(answered),
                    omittedFingerprints = listOf(omitted),
                    nowMs = now + step + 1,
                    manual = false,
                )
        }
        assertEquals(
            PodcastCategoryAiPolicy
                .MAX_OMITTED_AUTO_ATTEMPTS,
            ledger.attempts[omitted]!!.omittedAttempts,
        )
        assertTrue(ledger.attempts[omitted]!!.autoExhausted)
        assertEquals(
            PodcastCategoryAutoDecision.ALREADY_ATTEMPTED,
            PodcastCategoryAiPolicy
                .autoDecisionForFingerprints(
                    listOf(omitted), ledger,
                    hasKey = true, running = false,
                    networkAllowed = true,
                    backoffUntilMs = 0L, nowMs = now,
                ),
        )
    }

    @Test
    fun `manual omission and manual failure never eat auto caps`() {
        val row = fp("News politics talk")
        // Manual partial: omitted row untouched.
        var ledger = PodcastCategoryAiPolicy
            .ledgerAfterAnswered(
                PodcastClassifyLedger(),
                answeredFingerprints = emptyList(),
                omittedFingerprints = listOf(row),
                nowMs = now,
                manual = true,
            )
        assertNull(ledger.attempts[row])
        // Manual failures: no cap eaten, no row minted,
        // but the quota cooldown still records.
        repeat(5) { step ->
            ledger = PodcastCategoryAiPolicy
                .ledgerAfterFailed(
                    ledger, listOf(row),
                    nowMs = now + step, manual = true,
                )
        }
        assertNull(ledger.attempts[row])
        assertEquals(now + 4, ledger.lastFailureAtMs)
        // After the cooldown the auto retry is whole.
        assertEquals(
            PodcastCategoryAutoDecision.RUN,
            PodcastCategoryAiPolicy
                .autoDecisionForFingerprints(
                    listOf(row), ledger,
                    hasKey = true, running = false,
                    networkAllowed = true,
                    backoffUntilMs = 0L,
                    nowMs = now + 4 +
                        PodcastCategoryAiPolicy
                            .FAILURE_COOLDOWN_MS + 1,
                ),
        )
        // One auto failure counts one; a manual failure
        // after it adds nothing.
        ledger = PodcastCategoryAiPolicy.ledgerAfterFailed(
            ledger, listOf(row), nowMs = now, manual = false,
        )
        ledger = PodcastCategoryAiPolicy.ledgerAfterFailed(
            ledger, listOf(row), nowMs = now, manual = true,
        )
        assertEquals(1, ledger.attempts[row]!!.autoFailures)
        assertFalse(ledger.attempts[row]!!.autoExhausted)
    }

    @Test
    fun `answered stays answered, codec round trips omitted`() {
        val row = fp("Music singer talk")
        var ledger = PodcastCategoryAiPolicy
            .ledgerAfterAnswered(
                PodcastClassifyLedger(),
                answeredFingerprints = listOf(row),
                omittedFingerprints = emptyList(),
                nowMs = now,
                manual = false,
            )
        ledger = PodcastCategoryAiPolicy
            .ledgerAfterAnswered(
                ledger,
                answeredFingerprints = emptyList(),
                omittedFingerprints = listOf(row),
                nowMs = now + 1,
                manual = true,
            )
        assertTrue(ledger.attempts[row]!!.answered)

        val omitted = fp("Omitted talk")
        val withOmitted = PodcastCategoryAiPolicy
            .ledgerAfterAnswered(
                PodcastClassifyLedger(),
                answeredFingerprints = listOf(row),
                omittedFingerprints = listOf(omitted),
                nowMs = now,
                manual = false,
            )
        val decoded = PodcastCategoryAiPolicy.decodeLedger(
            PodcastCategoryAiPolicy.encodeLedger(withOmitted),
            now,
        )
        assertEquals(
            withOmitted.attempts, decoded.attempts,
        )
        // Legacy v4.47 four-column file still decodes,
        // omitted reads as zero.
        val legacy = "#lastFailure\t0\n" +
            "$row\t$now\t1\t0"
        val legacyDecoded =
            PodcastCategoryAiPolicy.decodeLedger(legacy, now)
        assertEquals(
            1, legacyDecoded.attempts[row]!!.autoFailures,
        )
        assertEquals(
            0, legacyDecoded.attempts[row]!!.omittedAttempts,
        )
    }

    @Test
    fun `thinking budget zero for classify and finishReason tells truth`() {
        val body = JSONObject(
            GeminiGeneratePolicy.buildGenerateBody(
                prompt = "classify",
                maxOutputTokens = 1024,
                temperature = 0.1,
                thinkingBudget = 0,
            ),
        )
        val config = body.getJSONObject("generationConfig")
        assertEquals(
            0,
            config.getJSONObject("thinkingConfig")
                .getInt("thinkingBudget"),
        )
        assertEquals(1024, config.getInt("maxOutputTokens"))
        // No budget asked = no thinkingConfig (plan and
        // song calls keep the model default).
        val plain = JSONObject(
            GeminiGeneratePolicy.buildGenerateBody(
                prompt = "plan",
                maxOutputTokens = 256,
                temperature = 0.4,
                thinkingBudget = null,
            ),
        )
        assertFalse(
            plain.getJSONObject("generationConfig")
                .has("thinkingConfig"),
        )

        assertEquals(
            GeminiGenerateOutcome.TRUNCATED,
            GeminiGeneratePolicy.finishOutcome(
                "MAX_TOKENS", null, hasText = true,
            ),
        )
        assertEquals(
            GeminiGenerateOutcome.TRUNCATED,
            GeminiGeneratePolicy.finishOutcome(
                "MAX_TOKENS", null, hasText = false,
            ),
        )
        assertEquals(
            GeminiGenerateOutcome.BLOCKED,
            GeminiGeneratePolicy.finishOutcome(
                "SAFETY", null, hasText = false,
            ),
        )
        assertEquals(
            GeminiGenerateOutcome.BLOCKED,
            GeminiGeneratePolicy.finishOutcome(
                null, "SAFETY", hasText = false,
            ),
        )
        assertEquals(
            GeminiGenerateOutcome.EMPTY,
            GeminiGeneratePolicy.finishOutcome(
                "STOP", null, hasText = false,
            ),
        )
        assertEquals(
            GeminiGenerateOutcome.OK,
            GeminiGeneratePolicy.finishOutcome(
                "STOP", null, hasText = true,
            ),
        )
        assertEquals(
            PodcastCategoryClassifyFailure.TRUNCATED,
            PodcastCategoryAiPolicy.failureForOutcome(
                GeminiGenerateOutcome.TRUNCATED,
            ),
        )
        assertEquals(
            PodcastCategoryClassifyFailure.INVALID_RESPONSE,
            PodcastCategoryAiPolicy.failureForOutcome(
                GeminiGenerateOutcome.BLOCKED,
            ),
        )
    }

    // ---- Core 2: recheck timing + bell ----

    @Test
    fun `recheck delay is the later gate end, null when open`() {
        val ledger = PodcastClassifyLedger(
            lastFailureAtMs = now,
        )
        val cooldown = PodcastCategoryAiPolicy
            .FAILURE_COOLDOWN_MS
        assertEquals(
            cooldown +
                PodcastCategoryAiPolicy.RECHECK_BUFFER_MS,
            PodcastCategoryAiPolicy.nextAutoRecheckDelayMs(
                ledger, backoffUntilMs = 0L, nowMs = now,
            ),
        )
        // Backoff later than cooldown wins.
        assertEquals(
            cooldown + 60_000L +
                PodcastCategoryAiPolicy.RECHECK_BUFFER_MS,
            PodcastCategoryAiPolicy.nextAutoRecheckDelayMs(
                ledger,
                backoffUntilMs = now + cooldown + 60_000L,
                nowMs = now,
            ),
        )
        assertNull(
            PodcastCategoryAiPolicy.nextAutoRecheckDelayMs(
                PodcastClassifyLedger(),
                backoffUntilMs = 0L, nowMs = now,
            ),
        )
        assertNull(
            PodcastCategoryAiPolicy.nextAutoRecheckDelayMs(
                ledger, backoffUntilMs = 0L,
                nowMs = now + cooldown + 1,
            ),
        )
        val before = PodcastAutoRecheckBus.requests.value
        PodcastAutoRecheckBus.request()
        assertEquals(
            before + 1,
            PodcastAutoRecheckBus.requests.value,
        )
    }

    // ---- Core 3: accrued profile + local interest ----

    private fun historyItem(
        id: String,
        title: String,
        accruedMs: Long?,
        positionMs: Long = 0L,
        played: Boolean = false,
        category: PodcastCategory? = null,
    ) = PodcastHistoryItem(
        id = id,
        title = title,
        channel = "Channel",
        durationMs = 3_600_000L,
        positionMs = positionMs,
        played = played,
        accruedMs = accruedMs,
        category = category,
    )

    @Test
    fun `seek and mark played weigh nothing, real listening weighs`() {
        val seeked = historyItem(
            "seek", "Business podcast",
            accruedMs = 0L,
            positionMs = 3_600_000L, played = true,
        )
        assertEquals(
            0.0, PodcastAiPolicy.listenWeight(seeked), 0.0,
        )
        assertFalse(PodcastAiPolicy.isCompleted(seeked))

        val heard = historyItem(
            "heard", "Business podcast",
            accruedMs = 3_200_000L,
        )
        assertEquals(
            5.0, PodcastAiPolicy.listenWeight(heard), 0.0,
        )
        assertTrue(PodcastAiPolicy.isCompleted(heard))

        val profile = PodcastAiPolicy.buildProfile(
            listOf(seeked, heard),
            emptyList(),
            emptyList(),
        )
        assertEquals(1, profile.listenedCount)
        assertEquals(1, profile.completedCount)
    }

    @Test
    fun `interest steers local query and ranking, never the Gemini summary`() {
        val weights = mapOf(
            PodcastCategory.ISP to 87.0,
            PodcastCategory.BUSINESS to 10.0,
        )
        val profile = PodcastAiPolicy.buildProfile(
            emptyList(),
            emptyList(),
            emptyList(),
            categoryInterestWeights = weights,
        )
        assertEquals(
            PodcastCategory.ISP,
            PodcastAiPolicy.topInterestCategory(weights),
        )
        assertTrue(
            PodcastAiPolicy.localQuery(profile)
                .contains("fiber"),
        )
        assertTrue(
            PodcastAiPolicy.variantQueries(
                "business podcast", profile,
            ).any { it.contains("fiber") },
        )
        // Weights and field names stay off the wire.
        val summary = profile.summaryForGemini()
        assertFalse(summary.contains("87"))
        assertFalse(summary.contains("ISP"))
        assertFalse(summary.lowercase().contains("fiber"))

        // Spread-out interest steers nothing.
        assertNull(
            PodcastAiPolicy.topInterestCategory(
                mapOf(
                    PodcastCategory.ISP to 25.0,
                    PodcastCategory.BUSINESS to 25.0,
                    PodcastCategory.NEWS to 25.0,
                    PodcastCategory.MUSIC to 25.0,
                ),
            ),
        )
        assertEquals(
            0.0,
            PodcastAiPolicy.interestBonus(
                PodcastCategory.NEWS, emptyMap(),
            ),
            0.0,
        )

        // Ranking: equal candidates, ISP interest wins.
        val ranked = PodcastAiPolicy.rankCandidates(
            listOf(
                SearchResult(
                    "biz1", "Business podcast episode",
                    "Biz Show", 2700, null,
                ),
                SearchResult(
                    "isp1",
                    "Fiber router internet podcast episode",
                    "Net Show", 2700, null,
                ),
            ),
            profile,
            excludedIds = emptySet(),
        )
        assertEquals("isp1", ranked.first().videoId)
    }

    @Test
    fun `offline fallback picks marked played but unheard, interest ranks`() {
        val profile = PodcastAiPolicy.buildProfile(
            emptyList(),
            emptyList(),
            emptyList(),
            categoryInterestWeights = mapOf(
                PodcastCategory.ISP to 100.0,
            ),
        )
        val pick = PodcastAiPolicy.offlineFallback(
            listOf(
                historyItem(
                    "biz", "Business podcast episode",
                    accruedMs = 0L, played = true,
                    category = PodcastCategory.BUSINESS,
                ),
                historyItem(
                    "isp", "Fiber podcast episode",
                    accruedMs = 0L, played = true,
                    category = PodcastCategory.ISP,
                ),
                historyItem(
                    "heard", "Fiber podcast episode two",
                    accruedMs = 3_000_000L,
                    category = PodcastCategory.ISP,
                ),
            ),
            profile,
            seenIds = emptySet(),
        )
        assertEquals("isp", pick?.id)
    }

    // ---- Enh1: flush throttle ----

    @Test
    fun `accrual buffers, pause and switch flush in full`() {
        val dir = Files.createTempDirectory(
            "v448-interest",
        ).toFile()
        try {
            val file = File(dir, "ledger.v1")
            val store = PodcastInterestLedgerStore(file)
            assertNull(store.accruedEffectiveMsIfPresent())

            fun accrual(
                id: String,
                deltaMs: Long,
                atMs: Long,
                flushNow: Boolean = false,
            ) = PodcastInterestAccrual(
                episodeId = id,
                category = PodcastCategory.ISP,
                deltaMs = deltaMs,
                atMs = atMs,
                durationMs = 3_600_000L,
                flushNow = flushNow,
            )

            // First step flushes (no flush yet on record).
            assertTrue(
                store.recordAccrual(
                    accrual("ep1", 5_000L, now),
                ),
            )
            assertEquals(
                5_000L,
                store.load().entry("ep1")!!.effectiveMs,
            )
            assertEquals(
                5_000L,
                store.accruedEffectiveMsIfPresent()!!["ep1"],
            )

            // Playing ticks inside the minute buffer in
            // memory; disk truth is unchanged meanwhile.
            assertTrue(
                store.recordAccrual(
                    accrual("ep1", 20_000L, now + 10_000L),
                ),
            )
            assertTrue(
                store.recordAccrual(
                    accrual("ep1", 20_000L, now + 20_000L),
                ),
            )
            assertEquals(40_000L, store.pendingAccruedMs())
            assertEquals(
                5_000L,
                store.load().entry("ep1")!!.effectiveMs,
            )

            // Pause step flushes everything, in full —
            // the 45s buffered total is chunked under
            // the per-step clamp, never shrunk by it.
            assertTrue(
                store.recordAccrual(
                    accrual(
                        "ep1", 5_000L, now + 30_000L,
                        flushNow = true,
                    ),
                ),
            )
            assertEquals(0L, store.pendingAccruedMs())
            assertEquals(
                50_000L,
                store.load().entry("ep1")!!.effectiveMs,
            )

            // Switch: a different episode's step flushes
            // the previous episode's buffer first.
            assertTrue(
                store.recordAccrual(
                    accrual("ep1", 10_000L, now + 40_000L),
                ),
            )
            assertEquals(10_000L, store.pendingAccruedMs())
            assertTrue(
                store.recordAccrual(
                    accrual("ep2", 5_000L, now + 45_000L),
                ),
            )
            assertEquals(0L, store.pendingAccruedMs())
            assertEquals(
                60_000L,
                store.load().entry("ep1")!!.effectiveMs,
            )
            assertEquals(
                5_000L,
                store.load().entry("ep2")!!.effectiveMs,
            )

            // A minute after the last flush, a playing
            // tick flushes by itself.
            assertTrue(
                store.recordAccrual(
                    accrual("ep2", 5_000L, now + 50_000L),
                ),
            )
            assertEquals(5_000L, store.pendingAccruedMs())
            assertTrue(
                store.recordAccrual(
                    accrual(
                        "ep2", 5_000L,
                        now + 45_000L +
                            PodcastInterestLedgerStore
                                .FLUSH_INTERVAL_MS,
                    ),
                ),
            )
            assertEquals(0L, store.pendingAccruedMs())
            assertEquals(
                15_000L,
                store.load().entry("ep2")!!.effectiveMs,
            )

            // Quick-skip finish flushes before penalty.
            assertTrue(
                store.recordAccrual(
                    accrual(
                        "ep2", 5_000L,
                        now + 45_000L +
                            PodcastInterestLedgerStore
                                .FLUSH_INTERVAL_MS + 5_000L,
                    ),
                ),
            )
            assertTrue(
                store.recordQuickSkip(
                    PodcastInterestQuickSkip(
                        episodeId = "ep2",
                        category = PodcastCategory.ISP,
                        sessionListenedMs = 5_000L,
                        atMs = now + 200_000L,
                    ),
                ),
            )
            assertEquals(0L, store.pendingAccruedMs())
            assertEquals(
                20_000L,
                store.load().entry("ep2")!!.effectiveMs,
            )
            assertTrue(
                store.load().entry("ep2")!!
                    .effectivePenaltyMs > 0L,
            )

            // Reset covers buffered listening: nothing
            // resurrects after it.
            assertTrue(
                store.recordAccrual(
                    accrual("ep1", 10_000L, now + 150_000L),
                ),
            )
            assertTrue(store.reset(now + 220_000L))
            assertEquals(0L, store.pendingAccruedMs())
            assertTrue(store.flushPending())
            assertEquals(
                0L,
                store.load().entry("ep1")!!.effectiveMs,
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `session pause observation asks for immediate flush`() {
        val episode = PodcastEpisode(
            id = "ep1",
            url = "https://www.youtube.com/watch?v=ep1",
            title = "Fiber podcast",
            show = "Net Show",
            durationMs = 3_600_000L,
        )
        val session = PodcastInterestAccrualSession()
        assertNull(
            session.observe(
                episode, 0L, 3_600_000L,
                isPlaying = true, nowMs = now,
            ),
        )
        val playing = session.observe(
            episode, 5_000L, 3_600_000L,
            isPlaying = true, nowMs = now + 5_000L,
        )
        assertFalse(playing!!.flushNow)
        val paused = session.observe(
            episode, 10_000L, 3_600_000L,
            isPlaying = false, nowMs = now + 10_000L,
        )
        assertTrue(paused!!.flushNow)
        assertEquals(5_000L, paused.deltaMs)
    }
}
