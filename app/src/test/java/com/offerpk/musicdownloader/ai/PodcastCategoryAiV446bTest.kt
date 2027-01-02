package com.offerpk.musicdownloader.ai

import com.offerpk.musicdownloader.download.PodcastCategory
import com.offerpk.musicdownloader.download.PodcastCategorySource
import com.offerpk.musicdownloader.download.PodcastEpisode
import com.offerpk.musicdownloader.download.PodcastEpisodeStoreCodec
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * v4.46 slice B: Gemini category classify.
 * Title + show only leave the phone, strict JSON enum
 * parse, MANUAL never overwritten, no key / failure
 * keeps the local category with a truthful status.
 */
class PodcastCategoryAiV446bTest {

    private fun episode(
        id: String,
        title: String = "Fiber router billing talk",
        show: String = "ISP Show",
        category: PodcastCategory? = null,
        source: PodcastCategorySource =
            PodcastCategorySource.NONE,
        addedAtMs: Long = 0L,
    ) = PodcastEpisode(
        id = id,
        url = "https://www.youtube.com/watch?v=$id",
        title = title,
        show = show,
        durationMs = 3_600_000L,
        positionMs = 123_456L,
        addedAtMs = addedAtMs,
        category = category,
        categorySource = source,
    )

    // ---- Strict parse ----

    @Test
    fun `parse valid full answer`() {
        val results = PodcastCategoryAiPolicy.parseResults(
            """[{"index":0,"category":"ISP"},
                {"index":1,"category":"NEWS"},
                {"index":2,"category":"OTHERS"}]""",
            batchSize = 3,
        )
        assertEquals(
            mapOf(
                0 to PodcastCategory.ISP,
                1 to PodcastCategory.NEWS,
                2 to PodcastCategory.OTHERS,
            ),
            results,
        )
    }

    @Test
    fun `parse partial answer keeps missing local`() {
        val results = PodcastCategoryAiPolicy.parseResults(
            """[{"index":1,"category":"BUSINESS"}]""",
            batchSize = 3,
        )
        assertEquals(
            mapOf(1 to PodcastCategory.BUSINESS), results,
        )
    }

    @Test
    fun `parse rejects junk lowercase extra and duplicate`() {
        assertTrue(
            PodcastCategoryAiPolicy
                .parseResults("not json at all", 2).isEmpty(),
        )
        assertTrue(
            PodcastCategoryAiPolicy.parseResults(
                """{"index":0,"category":"ISP"}""", 2,
            ).isEmpty(),
        )
        // Lowercase is not the exact enum name.
        assertTrue(
            PodcastCategoryAiPolicy.parseResults(
                """[{"index":0,"category":"isp"}]""", 2,
            ).isEmpty(),
        )
        // Unknown category name.
        assertTrue(
            PodcastCategoryAiPolicy.parseResults(
                """[{"index":0,"category":"SPORTS"}]""", 2,
            ).isEmpty(),
        )
        // Extra key makes the entry untrusted.
        assertTrue(
            PodcastCategoryAiPolicy.parseResults(
                """[{"index":0,"category":"ISP","x":1}]""", 2,
            ).isEmpty(),
        )
        // Out-of-range and fractional indices drop.
        assertTrue(
            PodcastCategoryAiPolicy.parseResults(
                """[{"index":5,"category":"ISP"},
                    {"index":0.5,"category":"NEWS"}]""",
                2,
            ).isEmpty(),
        )
        // Duplicate index: neither answer is trusted,
        // the other episode still parses.
        assertEquals(
            mapOf(1 to PodcastCategory.MUSIC),
            PodcastCategoryAiPolicy.parseResults(
                """[{"index":0,"category":"ISP"},
                    {"index":0,"category":"NEWS"},
                    {"index":1,"category":"MUSIC"}]""",
                2,
            ),
        )
        // Non-object entries drop, valid ones survive.
        assertEquals(
            mapOf(0 to PodcastCategory.PODCAST),
            PodcastCategoryAiPolicy.parseResults(
                """["junk",{"index":0,"category":"PODCAST"}]""",
                2,
            ),
        )
    }

    @Test
    fun `parse tolerates markdown fence around array`() {
        assertEquals(
            mapOf(0 to PodcastCategory.ISP),
            PodcastCategoryAiPolicy.parseResults(
                "```json\n[{\"index\":0,\"category\":\"ISP\"}]\n```",
                1,
            ),
        )
    }

    // ---- Payload privacy: title + show only ----

    @Test
    fun `payload carries title and show only`() {
        val ep = episode(
            id = "SECRETVID01",
            title = "Router talk https://evil.example/x?token=abc",
            show = "ISP Show www.spam.example",
        )
        val prompt = PodcastCategoryAiPolicy.buildPrompt(
            listOf(PodcastCategoryAiPolicy.itemFor(ep)),
        )
        assertTrue(prompt.contains("Router talk"))
        assertTrue(prompt.contains("ISP Show"))
        // No url, id, position, duration, interest or
        // history string can be in the payload.
        assertFalse(prompt.contains("SECRETVID01"))
        assertFalse(prompt.contains("youtube.com"))
        assertFalse(prompt.contains("evil.example"))
        assertFalse(prompt.contains("spam.example"))
        assertFalse(prompt.contains("token=abc"))
        assertFalse(prompt.contains("123456"))
        assertFalse(prompt.contains("3600000"))
        assertFalse(prompt.lowercase().contains("interest"))
        assertFalse(prompt.lowercase().contains("history"))
        assertFalse(prompt.lowercase().contains("position"))
        // The strict contract is in the prompt itself.
        assertTrue(prompt.contains("MUSIC, PODCAST, ISP"))
        assertTrue(prompt.contains("\"index\""))
    }

    // ---- Eligibility, batch, apply ----

    @Test
    fun `batch excludes manual and gemini and caps at 20`() {
        // Distinct title+show per row: since v4.49
        // Core 2 the batch holds one representative
        // per fingerprint, so identical rows are one
        // question, not twenty.
        val episodes = (1..25).map {
            episode(
                "id$it",
                title = "Fiber router billing talk $it",
                addedAtMs = it.toLong(),
            )
        } + episode(
            "manual",
            category = PodcastCategory.NEWS,
            source = PodcastCategorySource.MANUAL,
            addedAtMs = 999L,
        ) + episode(
            "done",
            category = PodcastCategory.ISP,
            source = PodcastCategorySource.GEMINI,
            addedAtMs = 998L,
        )
        val batch = PodcastCategoryAiPolicy
            .selectBatch(episodes)
        assertEquals(20, batch.size)
        assertFalse(batch.any { it.id == "manual" })
        assertFalse(batch.any { it.id == "done" })
        // Newest first.
        assertEquals("id25", batch.first().id)
    }

    @Test
    fun `apply sets gemini source and preserves manual`() {
        val local = episode(
            "a",
            category = PodcastCategory.OTHERS,
            source = PodcastCategorySource.LOCAL,
        )
        // Became MANUAL while the call was in flight.
        val manual = episode(
            "b",
            category = PodcastCategory.NEWS,
            source = PodcastCategorySource.MANUAL,
        )
        val untouched = episode("c")
        val (next, applied) = PodcastCategoryAiPolicy
            .applyResults(
                listOf(local, manual, untouched),
                batchIds = listOf("a", "b", "gone"),
                results = mapOf(
                    0 to PodcastCategory.ISP,
                    1 to PodcastCategory.BUSINESS,
                    2 to PodcastCategory.MUSIC,
                ),
            )
        assertEquals(1, applied)
        assertEquals(PodcastCategory.ISP, next[0].category)
        assertEquals(
            PodcastCategorySource.GEMINI,
            next[0].categorySource,
        )
        assertEquals(PodcastCategory.NEWS, next[1].category)
        assertEquals(
            PodcastCategorySource.MANUAL,
            next[1].categorySource,
        )
        assertEquals(null, next[2].category)
        // Nothing deleted, order kept.
        assertEquals(listOf("a", "b", "c"), next.map { it.id })
    }

    // ---- Codec fields 18/19 (contract, additive) ----

    @Test
    fun `codec roundtrips category and legacy stays null`() {
        val ep = episode(
            "abc",
            category = PodcastCategory.BUSINESS,
            source = PodcastCategorySource.GEMINI,
        )
        val decoded = PodcastEpisodeStoreCodec.decode(
            PodcastEpisodeStoreCodec.encode(listOf(ep)),
        )
        assertEquals(PodcastCategory.BUSINESS, decoded[0].category)
        assertEquals(
            PodcastCategorySource.GEMINI,
            decoded[0].categorySource,
        )
        // Legacy row: fields 18/19 (and v4.50 field
        // 20, v4.58 field 21, v4.61 field 22) absent
        // entirely.
        val legacy = PodcastEpisodeStoreCodec
            .encode(listOf(ep))
            .split("\t").dropLast(7).joinToString("\t")
        val legacyDecoded =
            PodcastEpisodeStoreCodec.decode(legacy)
        assertEquals(1, legacyDecoded.size)
        assertEquals(null, legacyDecoded[0].category)
        assertEquals(
            PodcastCategorySource.NONE,
            legacyDecoded[0].categorySource,
        )
    }

    // ---- Service: no key, failure, single-flight ----

    @Test
    fun `no key means no network and NoKey status`() =
        runBlocking {
            val calls = AtomicInteger(0)
            val service = PodcastCategoryAiService(
                readKey = { null },
                generate = { _, _ ->
                    calls.incrementAndGet()
                    GeminiGenerateResult(
                        "[]", GeminiGenerateOutcome.OK,
                    )
                },
            )
            val result = service.classify(listOf(episode("a")))
            assertEquals(
                PodcastCategoryAiService.Result.NoKey, result,
            )
            assertEquals(0, calls.get())
            // Blank key is no key too.
            val blank = PodcastCategoryAiService(
                readKey = { "   " },
                generate = { _, _ ->
                    calls.incrementAndGet()
                    GeminiGenerateResult(
                        "[]", GeminiGenerateOutcome.OK,
                    )
                },
            )
            assertEquals(
                PodcastCategoryAiService.Result.NoKey,
                blank.classify(listOf(episode("a"))),
            )
            assertEquals(0, calls.get())
        }

    @Test
    fun `failure and junk answer keep local with reason`() =
        runBlocking {
            val rateLimited = PodcastCategoryAiService(
                readKey = { "key" },
                generate = { _, _ ->
                    GeminiGenerateResult(
                        null,
                        GeminiGenerateOutcome.RATE_LIMITED,
                    )
                },
            )
            assertEquals(
                PodcastCategoryAiService.Result.Failed(
                    PodcastCategoryClassifyFailure.RATE_LIMITED,
                ),
                rateLimited.classify(listOf(episode("a"))),
            )
            val junk = PodcastCategoryAiService(
                readKey = { "key" },
                generate = { _, _ ->
                    GeminiGenerateResult(
                        "sorry, no idea",
                        GeminiGenerateOutcome.OK,
                    )
                },
            )
            assertEquals(
                PodcastCategoryAiService.Result.Failed(
                    PodcastCategoryClassifyFailure
                        .INVALID_RESPONSE,
                ),
                junk.classify(listOf(episode("a"))),
            )
            val ok = PodcastCategoryAiService(
                readKey = { "key" },
                generate = { _, prompt ->
                    // The service prompt is title+show only.
                    assertFalse(prompt.contains("watch?v="))
                    GeminiGenerateResult(
                        """[{"index":0,"category":"ISP"}]""",
                        GeminiGenerateOutcome.OK,
                    )
                },
            )
            assertEquals(
                PodcastCategoryAiService.Result.Answered(
                    mapOf(0 to PodcastCategory.ISP),
                ),
                ok.classify(listOf(episode("a"))),
            )
        }

    @Test
    fun `single flight second run does not queue`() =
        runBlocking {
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val concurrent = AtomicInteger(0)
            val maxConcurrent = AtomicInteger(0)
            val service = PodcastCategoryAiService(
                readKey = { "key" },
                generate = { _, _ ->
                    val now = concurrent.incrementAndGet()
                    maxConcurrent.updateAndGet {
                        maxOf(it, now)
                    }
                    started.complete(Unit)
                    release.await()
                    concurrent.decrementAndGet()
                    GeminiGenerateResult(
                        """[{"index":0,"category":"NEWS"}]""",
                        GeminiGenerateOutcome.OK,
                    )
                },
            )
            val first = async {
                service.classify(listOf(episode("a")))
            }
            withTimeout(5_000) { started.await() }
            assertTrue(service.isRunning)
            assertEquals(
                PodcastCategoryAiService.Result.AlreadyRunning,
                service.classify(listOf(episode("b"))),
            )
            release.complete(Unit)
            assertTrue(
                first.await() is
                    PodcastCategoryAiService.Result.Answered,
            )
            assertEquals(1, maxConcurrent.get())
            assertFalse(service.isRunning)
        }

    @Test
    fun `cancellation propagates and frees the gate`() =
        runBlocking {
            val service = PodcastCategoryAiService(
                readKey = { "key" },
                generate = { _, _ ->
                    delay(60_000)
                    GeminiGenerateResult(
                        "[]", GeminiGenerateOutcome.OK,
                    )
                },
            )
            val job = async {
                service.classify(listOf(episode("a")))
            }
            delay(100)
            job.cancel()
            try {
                job.await()
                fail("cancellation must propagate")
            } catch (e: CancellationException) {
                // Expected: not swallowed as a failure.
            }
            assertFalse(service.isRunning)
        }

    // ---- Auto trigger / backoff policy ----

    private fun auto(
        eligible: List<String> = listOf("a"),
        attempted: Set<String> = emptySet(),
        hasKey: Boolean = true,
        running: Boolean = false,
        networkAllowed: Boolean = true,
        backoffUntilMs: Long = 0L,
        lastFailureAtMs: Long = 0L,
        nowMs: Long = 1_000_000L,
    ) = PodcastCategoryAiPolicy.autoDecision(
        eligible, attempted, hasKey, running,
        networkAllowed, backoffUntilMs, lastFailureAtMs,
        nowMs,
    )

    @Test
    fun `auto decision gates key network backoff cooldown`() {
        assertEquals(
            PodcastCategoryAutoDecision.RUN, auto(),
        )
        assertEquals(
            PodcastCategoryAutoDecision.NO_KEY,
            auto(hasKey = false),
        )
        assertEquals(
            PodcastCategoryAutoDecision.NOTHING_TO_DO,
            auto(eligible = emptyList()),
        )
        assertEquals(
            PodcastCategoryAutoDecision.ALREADY_RUNNING,
            auto(running = true),
        )
        assertEquals(
            PodcastCategoryAutoDecision.NETWORK_GATED,
            auto(networkAllowed = false),
        )
        // Inside the shared 429 backoff: no auto call.
        assertEquals(
            PodcastCategoryAutoDecision.BACKOFF,
            auto(backoffUntilMs = 2_000_000L),
        )
        // Failure cooldown: no retry storm, even for a
        // newly arrived episode.
        assertEquals(
            PodcastCategoryAutoDecision.COOLDOWN,
            auto(
                eligible = listOf("a", "new"),
                attempted = setOf("a"),
                lastFailureAtMs = 999_000L,
            ),
        )
        // Cooldown over: the failed batch may retry.
        assertEquals(
            PodcastCategoryAutoDecision.RUN,
            auto(
                attempted = setOf("a"),
                lastFailureAtMs = 1_000_000L -
                    PodcastCategoryAiPolicy
                        .FAILURE_COOLDOWN_MS - 1L,
            ),
        )
        // Partial answer, no failure: attempted rows do
        // not loop; a new episode asks again.
        assertEquals(
            PodcastCategoryAutoDecision.ALREADY_ATTEMPTED,
            auto(attempted = setOf("a")),
        )
        assertEquals(
            PodcastCategoryAutoDecision.RUN,
            auto(
                eligible = listOf("a", "new"),
                attempted = setOf("a"),
            ),
        )
    }

    @Test
    fun `outcome mapping is truthful`() {
        assertEquals(
            PodcastCategoryClassifyFailure.INVALID_KEY,
            PodcastCategoryAiPolicy.failureForOutcome(
                GeminiGenerateOutcome.INVALID_KEY,
            ),
        )
        assertEquals(
            PodcastCategoryClassifyFailure.RATE_LIMITED,
            PodcastCategoryAiPolicy.failureForOutcome(
                GeminiGenerateOutcome.BACKOFF,
            ),
        )
        assertEquals(
            PodcastCategoryClassifyFailure.NETWORK,
            PodcastCategoryAiPolicy.failureForOutcome(
                GeminiGenerateOutcome.DEADLINE,
            ),
        )
        assertEquals(
            PodcastCategoryClassifyFailure.INVALID_RESPONSE,
            PodcastCategoryAiPolicy.failureForOutcome(null),
        )
    }
}
