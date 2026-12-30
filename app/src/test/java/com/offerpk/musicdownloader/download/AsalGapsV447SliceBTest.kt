package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.ai.GeminiGenerateOutcome
import com.offerpk.musicdownloader.ai.PodcastCategoryAiPolicy
import com.offerpk.musicdownloader.ai.PodcastCategoryAiService
import com.offerpk.musicdownloader.ai.PodcastCategoryAutoDecision
import com.offerpk.musicdownloader.ai.PodcastCategoryClassifyFailure
import com.offerpk.musicdownloader.ai.PodcastCategoryClassifyStatus
import com.offerpk.musicdownloader.ai.PodcastClassifyAttempt
import com.offerpk.musicdownloader.ai.PodcastClassifyAttemptStore
import com.offerpk.musicdownloader.ai.PodcastClassifyLedger
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.47 slice B asal gaps (Core 4/5/6-engine/7-engine/
 * 10b): persisted attempted/cooldown ledger keyed by
 * title+show fingerprint, fingerprint-guarded Gemini
 * apply, LOCAL title-change reclassify, show-inherit
 * suggestion wiring, truthful status values, manual
 * back-to-Auto, and sensitive scrub before Gemini.
 * Pure policy/codec/store truth; the ViewModel and
 * manager only wire these decisions.
 */
class AsalGapsV447SliceBTest {

    private val now = 1_800_000_000_000L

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
        addedAtMs = addedAtMs,
        category = category,
        categorySource = source,
    )

    // ---- Core 4: fingerprint ----

    @Test
    fun `fingerprint stable for case and spacing, changes with title or show`() {
        val base = PodcastCategoryAiPolicy.fingerprint(
            "Fiber Router Talk", "ISP Show",
        )
        assertEquals(
            base,
            PodcastCategoryAiPolicy.fingerprint(
                "  fiber   router talk ", "isp show",
            ),
        )
        assertNotEquals(
            base,
            PodcastCategoryAiPolicy.fingerprint(
                "Breaking news today", "ISP Show",
            ),
        )
        assertNotEquals(
            base,
            PodcastCategoryAiPolicy.fingerprint(
                "Fiber Router Talk", "Other Show",
            ),
        )
        // 128-bit hex, no title text inside.
        assertTrue(base.matches(Regex("[0-9a-f]{32}")))
        assertFalse(base.contains("fiber"))
    }

    @Test
    fun `scrubbed secret does not change fingerprint`() {
        assertEquals(
            PodcastCategoryAiPolicy.fingerprint(
                "Router talk", "ISP Show",
            ),
            PodcastCategoryAiPolicy.fingerprint(
                "Router talk aqib@example.com", "ISP Show",
            ),
        )
    }

    // ---- Core 4: ledger codec + store ----

    @Test
    fun `ledger codec roundtrips and carries no title or key`() {
        val fp = PodcastCategoryAiPolicy.fingerprint(
            "Fiber router billing talk", "ISP Show",
        )
        val ledger = PodcastClassifyLedger(
            attempts = mapOf(
                fp to PodcastClassifyAttempt(
                    fingerprint = fp,
                    attemptedAtMs = now,
                    autoFailures = 2,
                    answered = false,
                ),
            ),
            lastFailureAtMs = now - 1_000L,
        )
        val encoded = PodcastCategoryAiPolicy
            .encodeLedger(ledger)
        assertFalse(encoded.contains("Fiber"))
        assertFalse(encoded.contains("ISP Show"))
        assertFalse(encoded.lowercase().contains("key"))
        assertFalse(encoded.lowercase().contains("interest"))
        assertEquals(
            ledger,
            PodcastCategoryAiPolicy.decodeLedger(encoded),
        )
    }

    @Test
    fun `ledger decode drops corrupt lines and clamps counts`() {
        val fp = "a".repeat(32)
        val raw = listOf(
            "#lastFailure\t${now}",
            "$fp\t$now\t99\t0",
            "not-a-fingerprint\t$now\t1\t1",
            "b".repeat(32) + "\tNaN\t1\t1",
            "c".repeat(32) + "\t$now\t1\tmaybe",
            "garbage line",
            "",
        ).joinToString("\n")
        val ledger = PodcastCategoryAiPolicy.decodeLedger(raw)
        assertEquals(now, ledger.lastFailureAtMs)
        assertEquals(1, ledger.attempts.size)
        assertEquals(
            PodcastCategoryAiPolicy.MAX_AUTO_ATTEMPTS,
            ledger.attempts.getValue(fp).autoFailures,
        )
        assertEquals(
            PodcastClassifyLedger(),
            PodcastCategoryAiPolicy.decodeLedger(null),
        )
        assertEquals(
            PodcastClassifyLedger(),
            PodcastCategoryAiPolicy.decodeLedger("  "),
        )
    }

    @Test
    fun `ledger is bounded to newest entries`() {
        val attempts = (0 until 600).associate { i ->
            val fp = "%032x".format(i)
            fp to PodcastClassifyAttempt(
                fingerprint = fp,
                attemptedAtMs = now + i,
                answered = true,
            )
        }
        val pruned = PodcastCategoryAiPolicy
            .pruneAttempts(attempts)
        assertEquals(
            PodcastCategoryAiPolicy.MAX_LEDGER_ENTRIES,
            pruned.size,
        )
        // Oldest pruned, newest kept.
        assertFalse(pruned.containsKey("%032x".format(0)))
        assertTrue(pruned.containsKey("%032x".format(599)))
        // Encode enforces the same bound.
        val encoded = PodcastCategoryAiPolicy.encodeLedger(
            PodcastClassifyLedger(attempts = attempts),
        )
        assertEquals(
            PodcastCategoryAiPolicy.MAX_LEDGER_ENTRIES + 1,
            encoded.lines().size,
        )
    }

    @Test
    fun `attempt store persists across cold start in its file`() {
        val dir = Files.createTempDirectory(
            "classify-ledger-test",
        ).toFile()
        try {
            val fp = PodcastCategoryAiPolicy.fingerprint(
                "Router talk", "ISP Show",
            )
            val ledger = PodcastCategoryAiPolicy
                .ledgerAfterFailed(
                    PodcastClassifyLedger(),
                    listOf(fp),
                    now,
                )
            val store = PodcastClassifyAttemptStore(dir)
            assertTrue(store.write(ledger))
            // A fresh store instance = cold start: the
            // attempt and cooldown are still there, so
            // quota is not re-spent.
            val restored = PodcastClassifyAttemptStore(dir)
                .read()
            assertEquals(ledger, restored)
            assertEquals(now, restored.lastFailureAtMs)
            val fileText = File(
                dir,
                PodcastClassifyAttemptStore.FILE_NAME,
            ).readText()
            assertFalse(fileText.contains("Router"))
            // Missing file reads empty, never crashes.
            val emptyDir = Files.createTempDirectory(
                "classify-ledger-empty",
            ).toFile()
            try {
                assertEquals(
                    PodcastClassifyLedger(),
                    PodcastClassifyAttemptStore(emptyDir)
                        .read(),
                )
            } finally {
                emptyDir.deleteRecursively()
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---- Core 4: ledger transitions + auto decision ----

    @Test
    fun `answered exhausts auto, failures cap, forget reopens`() {
        val fp = "d".repeat(32)
        var ledger = PodcastClassifyLedger()
        repeat(PodcastCategoryAiPolicy.MAX_AUTO_ATTEMPTS) {
            ledger = PodcastCategoryAiPolicy
                .ledgerAfterFailed(
                    ledger, listOf(fp), now + it,
                )
        }
        assertTrue(
            ledger.attempts.getValue(fp).autoExhausted,
        )
        // Further failures stay clamped at the cap.
        ledger = PodcastCategoryAiPolicy.ledgerAfterFailed(
            ledger, listOf(fp), now + 99,
        )
        assertEquals(
            PodcastCategoryAiPolicy.MAX_AUTO_ATTEMPTS,
            ledger.attempts.getValue(fp).autoFailures,
        )
        // Answered: exhausted at once, failures reset,
        // cooldown cleared.
        val answered = PodcastCategoryAiPolicy
            .ledgerAfterAnswered(ledger, listOf(fp), now)
        assertTrue(answered.attempts.getValue(fp).answered)
        assertEquals(
            0, answered.attempts.getValue(fp).autoFailures,
        )
        assertEquals(0L, answered.lastFailureAtMs)
        // A later (manual) failure never un-answers it.
        val failedAfter = PodcastCategoryAiPolicy
            .ledgerAfterFailed(answered, listOf(fp), now)
        assertTrue(
            failedAfter.attempts.getValue(fp).answered,
        )
        assertTrue(
            failedAfter.attempts.getValue(fp).autoExhausted,
        )
        // Forget (back to Auto) reopens exactly that row.
        val forgotten = PodcastCategoryAiPolicy
            .ledgerAfterForget(failedAfter, fp)
        assertFalse(forgotten.attempts.containsKey(fp))
        assertEquals(
            forgotten,
            PodcastCategoryAiPolicy.ledgerAfterForget(
                forgotten, fp,
            ),
        )
    }

    private fun autoFor(
        fingerprints: List<String>,
        ledger: PodcastClassifyLedger =
            PodcastClassifyLedger(),
        hasKey: Boolean = true,
        networkAllowed: Boolean = true,
        backoffUntilMs: Long = 0L,
        nowMs: Long = now,
    ) = PodcastCategoryAiPolicy
        .autoDecisionForFingerprints(
            eligibleFingerprints = fingerprints,
            ledger = ledger,
            hasKey = hasKey,
            running = false,
            networkAllowed = networkAllowed,
            backoffUntilMs = backoffUntilMs,
            nowMs = nowMs,
        )

    @Test
    fun `auto decision honours persisted attempted and cooldown`() {
        val fp = "e".repeat(32)
        val other = "f".repeat(32)
        assertEquals(
            PodcastCategoryAutoDecision.RUN, autoFor(listOf(fp)),
        )
        assertEquals(
            PodcastCategoryAutoDecision.NOTHING_TO_DO,
            autoFor(emptyList()),
        )
        assertEquals(
            PodcastCategoryAutoDecision.NO_KEY,
            autoFor(listOf(fp), hasKey = false),
        )
        assertEquals(
            PodcastCategoryAutoDecision.NETWORK_GATED,
            autoFor(listOf(fp), networkAllowed = false),
        )
        assertEquals(
            PodcastCategoryAutoDecision.BACKOFF,
            autoFor(listOf(fp), backoffUntilMs = now + 1),
        )
        // Answered before a cold start: never auto-asked
        // again, quota safe.
        val answeredLedger = PodcastCategoryAiPolicy
            .ledgerAfterAnswered(
                PodcastClassifyLedger(), listOf(fp), now,
            )
        assertEquals(
            PodcastCategoryAutoDecision.ALREADY_ATTEMPTED,
            autoFor(listOf(fp), answeredLedger),
        )
        // A genuinely new fingerprint still runs.
        assertEquals(
            PodcastCategoryAutoDecision.RUN,
            autoFor(listOf(fp, other), answeredLedger),
        )
        // Failure cooldown persists: inside it, even a
        // new episode waits; after it, the failed row
        // under the cap retries.
        val failedLedger = PodcastCategoryAiPolicy
            .ledgerAfterFailed(
                PodcastClassifyLedger(), listOf(fp), now,
            )
        assertEquals(
            PodcastCategoryAutoDecision.COOLDOWN,
            autoFor(
                listOf(fp, other), failedLedger,
                nowMs = now + 1_000L,
            ),
        )
        assertEquals(
            PodcastCategoryAutoDecision.RUN,
            autoFor(
                listOf(fp), failedLedger,
                nowMs = now +
                    PodcastCategoryAiPolicy
                        .FAILURE_COOLDOWN_MS + 1L,
            ),
        )
        // At the auto cap, no more automatic retries.
        var capped = PodcastClassifyLedger()
        repeat(PodcastCategoryAiPolicy.MAX_AUTO_ATTEMPTS) {
            capped = PodcastCategoryAiPolicy
                .ledgerAfterFailed(capped, listOf(fp), now)
        }
        assertEquals(
            PodcastCategoryAutoDecision.ALREADY_ATTEMPTED,
            autoFor(
                listOf(fp),
                capped.copy(lastFailureAtMs = 0L),
            ),
        )
    }

    // ---- Core 5: fingerprint-guarded apply ----

    @Test
    fun `gemini answer applies only on fingerprint match`() {
        val sent = episode(
            "a",
            category = PodcastCategory.OTHERS,
            source = PodcastCategorySource.LOCAL,
        )
        val batch = PodcastCategoryAiPolicy
            .batchItems(listOf(sent))
        // Title changed while the call was in flight:
        // the old title's answer must not land.
        val changed = sent.copy(
            title = "Breaking news headlines",
            category = PodcastCategory.NEWS,
        )
        val (nextChanged, appliedChanged) =
            PodcastCategoryAiPolicy.applyResultsGuarded(
                listOf(changed), batch,
                mapOf(0 to PodcastCategory.ISP),
            )
        assertEquals(0, appliedChanged)
        assertEquals(
            PodcastCategory.NEWS, nextChanged[0].category,
        )
        assertEquals(
            PodcastCategorySource.LOCAL,
            nextChanged[0].categorySource,
        )
        // Same title+show: answer lands as GEMINI.
        val (nextSame, appliedSame) =
            PodcastCategoryAiPolicy.applyResultsGuarded(
                listOf(sent), batch,
                mapOf(0 to PodcastCategory.ISP),
            )
        assertEquals(1, appliedSame)
        assertEquals(PodcastCategory.ISP, nextSame[0].category)
        assertEquals(
            PodcastCategorySource.GEMINI,
            nextSame[0].categorySource,
        )
    }

    @Test
    fun `manual and gemini never overwritten by apply`() {
        val manual = episode(
            "m",
            category = PodcastCategory.NEWS,
            source = PodcastCategorySource.MANUAL,
        )
        val gemini = episode(
            "g",
            category = PodcastCategory.BUSINESS,
            source = PodcastCategorySource.GEMINI,
        )
        val batch = PodcastCategoryAiPolicy
            .batchItems(listOf(manual, gemini))
        val (next, applied) = PodcastCategoryAiPolicy
            .applyResultsGuarded(
                listOf(manual, gemini), batch,
                mapOf(
                    0 to PodcastCategory.ISP,
                    1 to PodcastCategory.ISP,
                ),
            )
        assertEquals(0, applied)
        assertEquals(PodcastCategory.NEWS, next[0].category)
        assertEquals(
            PodcastCategorySource.MANUAL,
            next[0].categorySource,
        )
        assertEquals(
            PodcastCategory.BUSINESS, next[1].category,
        )
        assertEquals(
            PodcastCategorySource.GEMINI,
            next[1].categorySource,
        )
        // Nothing deleted, order kept.
        assertEquals(listOf("m", "g"), next.map { it.id })
    }

    // ---- Core 5: LOCAL reclassify + show-inherit ----

    @Test
    fun `local title change reclassifies, manual and gemini stand`() {
        val before = episode(
            "a",
            title = "Fiber router billing talk",
            show = "Daily Show",
            category = PodcastCategory.ISP,
            source = PodcastCategorySource.LOCAL,
        )
        val after = before.copy(
            title = "Breaking news headlines",
        )
        val refreshed = PodcastCategoryAiPolicy
            .refreshCategoryOnUpsert(
                before, after, listOf(after),
            )
        assertEquals(PodcastCategory.NEWS, refreshed.category)
        assertEquals(
            PodcastCategorySource.LOCAL,
            refreshed.categorySource,
        )
        // Same fingerprint: no reclassify, row stands.
        val same = PodcastCategoryAiPolicy
            .refreshCategoryOnUpsert(
                before, before, listOf(before),
            )
        assertEquals(before, same)
        // Title/show blanked: back to unclassified,
        // no stale guess.
        val blanked = before.copy(title = "", show = "")
        val blankRefreshed = PodcastCategoryAiPolicy
            .refreshCategoryOnUpsert(
                before, blanked, listOf(blanked),
            )
        assertNull(blankRefreshed.category)
        assertEquals(
            PodcastCategorySource.NONE,
            blankRefreshed.categorySource,
        )
        // MANUAL and GEMINI survive any title change.
        for (source in listOf(
            PodcastCategorySource.MANUAL,
            PodcastCategorySource.GEMINI,
        )) {
            val owned = before.copy(
                category = PodcastCategory.MUSIC,
                categorySource = source,
            )
            val ownedAfter = owned.copy(
                title = "Breaking news headlines",
            )
            assertEquals(
                ownedAfter,
                PodcastCategoryAiPolicy
                    .refreshCategoryOnUpsert(
                        owned, ownedAfter,
                        listOf(ownedAfter),
                    ),
            )
        }
    }

    private fun showMates(): List<PodcastEpisode> = listOf(
        episode(
            "s1", title = "Dukaan munafa",
            show = "Biz Show",
            category = PodcastCategory.BUSINESS,
            source = PodcastCategorySource.MANUAL,
        ),
        episode(
            "s2", title = "Startup paisa",
            show = "Biz Show",
            category = PodcastCategory.BUSINESS,
            source = PodcastCategorySource.GEMINI,
        ),
        episode(
            "s3", title = "Market talk",
            show = "Biz Show",
            category = PodcastCategory.NEWS,
            source = PodcastCategorySource.LOCAL,
        ),
    )

    @Test
    fun `show inherit suggestion wires below manual and gemini`() {
        val mates = showMates()
        // Brand-new episode of the show: strict
        // majority BUSINESS suggests itself, source
        // stays LOCAL so Gemini can still refine.
        val fresh = episode(
            "new", title = "Aam guftagu", show = "Biz Show",
            category = PodcastCategory.OTHERS,
            source = PodcastCategorySource.LOCAL,
        )
        val inherited = PodcastCategoryAiPolicy
            .refreshCategoryOnUpsert(
                before = null,
                after = fresh,
                allAfter = mates + fresh,
            )
        assertEquals(
            PodcastCategory.BUSINESS, inherited.category,
        )
        assertEquals(
            PodcastCategorySource.LOCAL,
            inherited.categorySource,
        )
        assertTrue(
            PodcastCategoryAiPolicy.isEligible(inherited),
        )
        // Existing unchanged LOCAL row: no flip on a
        // plain refresh.
        val existing = fresh.copy(id = "old")
        val unchanged = PodcastCategoryAiPolicy
            .refreshCategoryOnUpsert(
                before = existing,
                after = existing,
                allAfter = mates + existing,
            )
        assertEquals(PodcastCategory.OTHERS, unchanged.category)
        // MANUAL/GEMINI rows never take the suggestion.
        for (source in listOf(
            PodcastCategorySource.MANUAL,
            PodcastCategorySource.GEMINI,
        )) {
            val owned = fresh.copy(
                id = "owned-$source",
                category = PodcastCategory.MUSIC,
                categorySource = source,
            )
            assertEquals(
                owned,
                PodcastCategoryAiPolicy
                    .refreshCategoryOnUpsert(
                        before = null,
                        after = owned,
                        allAfter = mates + owned,
                    ),
            )
        }
        // A tie suggests nothing.
        val tied = listOf(
            episode(
                "t1", show = "Tie Show",
                category = PodcastCategory.BUSINESS,
                source = PodcastCategorySource.MANUAL,
            ),
            episode(
                "t2", show = "Tie Show",
                category = PodcastCategory.NEWS,
                source = PodcastCategorySource.MANUAL,
            ),
        )
        val tieFresh = episode(
            "t3", title = "Aam guftagu", show = "Tie Show",
            category = PodcastCategory.OTHERS,
            source = PodcastCategorySource.LOCAL,
        )
        assertEquals(
            PodcastCategory.OTHERS,
            PodcastCategoryAiPolicy.refreshCategoryOnUpsert(
                before = null,
                after = tieFresh,
                allAfter = tied + tieFresh,
            ).category,
        )
    }

    // ---- Core 7-engine: back to Auto ----

    @Test
    fun `back to auto releases manual and reopens eligibility`() {
        val manual = episode(
            "a",
            title = "Fiber router billing talk",
            category = PodcastCategory.NEWS,
            source = PodcastCategorySource.MANUAL,
        )
        assertFalse(PodcastCategoryAiPolicy.isEligible(manual))
        val auto = PodcastCategoryAiPolicy.autoCategoryFor(
            manual, listOf(manual),
        )
        assertEquals(PodcastCategory.ISP, auto.category)
        assertEquals(
            PodcastCategorySource.LOCAL, auto.categorySource,
        )
        assertTrue(PodcastCategoryAiPolicy.isEligible(auto))
        // Same-category tap then Auto: identical path,
        // nothing locks.
        val sameTap = manual.copy(
            category = PodcastCategory.ISP,
        )
        assertEquals(
            auto,
            PodcastCategoryAiPolicy.autoCategoryFor(
                sameTap, listOf(sameTap),
            ),
        )
        // Blank title/show returns to NONE, not a guess.
        val blank = manual.copy(title = "", show = "")
        val blankAuto = PodcastCategoryAiPolicy
            .autoCategoryFor(blank, listOf(blank))
        assertNull(blankAuto.category)
        assertEquals(
            PodcastCategorySource.NONE,
            blankAuto.categorySource,
        )
        // Show-inherit suggestion joins the Auto path.
        val mates = showMates()
        val bizManual = episode(
            "b", title = "Aam guftagu", show = "Biz Show",
            category = PodcastCategory.MUSIC,
            source = PodcastCategorySource.MANUAL,
        )
        val bizAuto = PodcastCategoryAiPolicy
            .autoCategoryFor(bizManual, mates + bizManual)
        assertEquals(
            PodcastCategory.BUSINESS, bizAuto.category,
        )
        assertEquals(
            PodcastCategorySource.LOCAL,
            bizAuto.categorySource,
        )
    }

    // ---- Core 6-engine: status sach values ----

    @Test
    fun `every failure keeps its own ui value`() {
        val values = PodcastCategoryClassifyUiFailure.entries
        // v4.50 Enh 3: PERMISSION_DENIED is the tenth.
        assertEquals(10, values.size)
        assertEquals(values.size, values.toSet().size)
        // The eight named causes plus no-key are all
        // distinct values slice C can word separately.
        for (name in listOf(
            "NO_KEY", "INVALID_KEY", "PERMISSION_DENIED",
            "RATE_LIMITED",
            "WAITING_WIFI", "AUTO_OFF", "MODEL_NOT_FOUND",
            "BAD_ANSWER", "NETWORK", "UNKNOWN",
        )) {
            assertTrue(
                values.any { it.name == name },
            )
        }
        assertEquals(
            10, PodcastCategoryClassifyFailure.entries.size,
        )
    }

    @Test
    fun `running done nothing-left and failed carry real counts`() {
        val running = PodcastCategoryClassifyState
            .Running(done = 20, total = 45)
        assertEquals(20, running.done)
        assertEquals(45, running.total)
        val done = PodcastCategoryClassifyState.Done(
            classifiedCount = 18, remainingCount = 2,
        )
        assertEquals(18, done.classifiedCount)
        assertEquals(2, done.remainingCount)
        // Nothing-left is its own state, never Done(0).
        assertNotEquals(
            PodcastCategoryClassifyState.Done(0, 0)
                as PodcastCategoryClassifyState,
            PodcastCategoryClassifyState.NothingLeft
                as PodcastCategoryClassifyState,
        )
        val failed = PodcastCategoryClassifyState.Failed(
            PodcastCategoryClassifyUiFailure.RATE_LIMITED,
            remainingCount = 7,
        )
        assertEquals(7, failed.remainingCount)
        // Engine status mirrors the same truth.
        assertEquals(
            PodcastCategoryClassifyStatus.Running(0, 20),
            PodcastCategoryClassifyStatus.Running(0, 20),
        )
        assertEquals(
            3,
            PodcastCategoryClassifyStatus
                .Done(count = 17, remaining = 3).remaining,
        )
    }

    @Test
    fun `unexpected engine error is unknown not a crash`() =
        runBlocking {
            val service = PodcastCategoryAiService(
                readKey = { "key" },
                generate = { _, _ ->
                    throw IllegalStateException("boom")
                },
                lastOutcome = { GeminiGenerateOutcome.OK },
            )
            assertEquals(
                PodcastCategoryAiService.Result.Failed(
                    PodcastCategoryClassifyFailure.UNKNOWN,
                ),
                service.classify(listOf(episode("a"))),
            )
            assertFalse(service.isRunning)
        }

    // ---- Core 10b: sensitive scrub ----

    @Test
    fun `scrub removes email phone domain and token shapes`() {
        val dirty = "Router talk aqib.abbasi+isp@example.com " +
            "call 0300-1234567 or +92 333 5001667 " +
            "35202-1234567-1 shahdarafibernet.pk/offer " +
            "www.spam.example https://evil.example/x?t=1 " +
            "AIzaSyA1234567890abcdefghijklmnopqrstuv " +
            "sk-1234567890abcdefghij " +
            "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0" +
            ".SflKxwRJSMeKKF2QT4fwpMeJf36POk6yJV_adQssw5c " +
            "0123456789abcdef0123456789abcdef end"
        val cleaned = PodcastCategoryAiPolicy.cleanField(
            dirty, PodcastCategoryAiPolicy.MAX_TITLE_CHARS,
        )
        assertTrue(cleaned.contains("Router talk"))
        assertTrue(cleaned.contains("end"))
        for (secret in listOf(
            "aqib.abbasi", "example.com", "0300",
            "1234567", "5001667", "35202",
            "shahdarafibernet", "spam.example",
            "evil.example", "AIza", "sk-1234",
            "eyJhbGci", "0123456789abcdef",
        )) {
            assertFalse(
                "scrub left $secret in: $cleaned",
                cleaned.contains(secret),
            )
        }
    }

    @Test
    fun `ordinary titles pass scrub unchanged`() {
        for (title in listOf(
            "Fiber router billing talk",
            "Episode 12: 100 Mbps package Rs 2,500",
            "Shahdara Fiber Net 2024 update",
            "Mr. Khan se guftagu 3.5 hours",
            "v4.46 release notes",
            "انٹرنیٹ پیکج کی قیمت",
            "Breaking news headlines today",
            "Wi-Fi masla hal karein",
        )) {
            assertEquals(
                title,
                PodcastCategoryAiPolicy.cleanField(
                    title,
                    PodcastCategoryAiPolicy.MAX_TITLE_CHARS,
                ),
            )
        }
    }

    @Test
    fun `prompt carries scrubbed title and show only`() {
        val ep = episode(
            id = "SECRETVID01",
            title = "Router talk 0300-1234567 " +
                "aqib@example.com shahdara.pk",
            show = "ISP Show +92 333 5001667",
        )
        val prompt = PodcastCategoryAiPolicy.buildPrompt(
            listOf(PodcastCategoryAiPolicy.itemFor(ep)),
        )
        assertTrue(prompt.contains("Router talk"))
        assertTrue(prompt.contains("ISP Show"))
        for (secret in listOf(
            "SECRETVID01", "0300", "1234567",
            "aqib@example.com", "shahdara.pk", "5001667",
            "youtube.com",
        )) {
            assertFalse(
                "prompt leaked $secret",
                prompt.contains(secret),
            )
        }
    }
}
