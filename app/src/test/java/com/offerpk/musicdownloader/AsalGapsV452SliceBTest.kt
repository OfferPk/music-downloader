package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.GeminiGeneratePolicy
import com.offerpk.musicdownloader.ai.GeminiPodcastClient
import com.offerpk.musicdownloader.ai.PodcastCategoryAiPolicy
import com.offerpk.musicdownloader.ai.PodcastCategoryAutoDecision
import com.offerpk.musicdownloader.ai.PodcastCategoryClassifyFailure
import com.offerpk.musicdownloader.ai.PodcastClassifyAttempt
import com.offerpk.musicdownloader.ai.PodcastClassifyLedger
import com.offerpk.musicdownloader.data.AutoBackupPlan
import com.offerpk.musicdownloader.data.AutoBackupRunLock
import com.offerpk.musicdownloader.download.PodcastCategory
import com.offerpk.musicdownloader.download.PodcastCategorySource
import com.offerpk.musicdownloader.download.PodcastEpisode
import com.offerpk.musicdownloader.playback.RadioBrowser
import com.offerpk.musicdownloader.playback.RadioHealAttemptStore
import com.offerpk.musicdownloader.playback.RadioStation
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.52 slice B asal gaps: classify scrub privacy
 * (Core 3), config-error ledger sach (Core 4),
 * auto-backup hifazat (Core 5), radio heal hash
 * key (Core 10), clock clamp (Enh 3), pending
 * manual classify (Enh 4). EN/UR parity for the
 * one new string. No version bump in this slice.
 */
class AsalGapsV452SliceBTest {

    private fun episode(
        id: String,
        title: String = "Fiber talk $id",
        show: String = "ISP Show",
    ) = PodcastEpisode(
        id = id,
        url = "https://www.youtube.com/watch?v=$id",
        title = title,
        show = show,
        durationMs = 3_600_000L,
    )

    private fun clean(title: String): String =
        PodcastCategoryAiPolicy.cleanField(
            title,
            PodcastCategoryAiPolicy.MAX_TITLE_CHARS,
        )

    private fun sourceText(relative: String): String {
        val candidates = listOf(
            File("src/main/$relative"),
            File("app/src/main/$relative"),
            File("../app/src/main/$relative"),
        )
        return candidates.first { it.exists() }.readText()
    }

    // ---- Core 3: classify scrub privacy ----

    @Test
    fun `scrub strips bracket slash double-space phones`() {
        for (dirty in listOf(
            "Router talk (0300)1234567 end",
            "Router talk (0300) 1234567 end",
            "Router talk (0300 1234567) end",
            "Router talk 0300/1234567 end",
            "Router talk 0300 / 123 / 4567 end",
            // Double space between the groups.
            "Router talk 0300  1234567 end",
            "Router talk +92 (300) 1234567 end",
            "Router talk +92(300)1234567 end",
            "Router talk 0092 300 1234567 end",
        )) {
            assertEquals(
                "scrub left a phone in: $dirty",
                "Router talk end",
                clean(dirty),
            )
        }
    }

    @Test
    fun `scrub strips labelled secret values`() {
        for ((dirty, secret) in listOf(
            "Router password: hunter2 end" to "hunter2",
            "Router password: hunter end" to "hunter",
            "Router api key = abc123xyz end" to
                "abc123xyz",
            "Router api-key: xyz987 end" to "xyz987",
            "Router token: abc end" to "abc",
            "Router secret is mysecret end" to "mysecret",
            "Router secret hunter2 end" to "hunter2",
            "Router access token: tok12345 end" to
                "tok12345",
        )) {
            val cleaned = clean(dirty)
            assertTrue(cleaned.contains("Router"))
            assertTrue(cleaned.contains("end"))
            assertFalse(
                "scrub left $secret in: $cleaned",
                cleaned.contains(secret),
            )
        }
        // Ordinary label words are title text, kept.
        for (title in listOf(
            "Password safety talk",
            "Secret recipe episode",
            "Token economy talk",
            "API key safety talk",
            "Secret - recipe talk",
        )) {
            assertEquals(title, clean(title))
        }
    }

    @Test
    fun `scrub strips coordinate pairs`() {
        for (dirty in listOf(
            "Meet 33.7294, 73.0931 end",
            "Meet 33.7294 73.0931 end",
            "Meet -33.729, 73.093 end",
            "Meet 33.7294° N, 73.0931° E end",
            "Meet 51.5074,-0.1278 end",
            "Meet 33.7294/73.0931 end",
        )) {
            val cleaned = clean(dirty)
            assertEquals(
                "scrub left coordinates in: $dirty",
                "Meet end",
                cleaned,
            )
        }
        // An ordinary decimal is not a coordinate.
        assertEquals("3.5 hours talk", clean("3.5 hours talk"))
        assertEquals(
            "v4.46 release notes",
            clean("v4.46 release notes"),
        )
    }

    @Test
    fun `scrub keeps year episode and mbps unchanged`() {
        for (title in listOf(
            "Episode 12: 100 Mbps package Rs 2,500",
            "Shahdara Fiber Net 2024 update",
            "Season 2 episode 9 mein 50 Mbps",
            "2024 ki khabrein episode 12",
        )) {
            assertEquals(title, clean(title))
        }
    }

    @Test
    fun `fingerprint and prompt ride on scrubbed text`() {
        val plain = PodcastCategoryAiPolicy.fingerprint(
            "Router talk", "ISP Show",
        )
        // A secret in the title changes neither the
        // fingerprint nor what Gemini sees: both ride
        // on the scrubbed text only.
        for (dirty in listOf(
            "Router talk 0300/1234567",
            "Router talk (0300)1234567",
            "Router talk 33.7294, 73.0931",
        )) {
            assertEquals(
                dirty,
                plain,
                PodcastCategoryAiPolicy.fingerprint(
                    dirty, "ISP Show",
                ),
            )
        }
        // A labelled secret: the harmless label stays
        // in the scrubbed text, the value never does —
        // two different values fingerprint the same.
        assertEquals(
            PodcastCategoryAiPolicy.fingerprint(
                "Router talk password", "ISP Show",
            ),
            PodcastCategoryAiPolicy.fingerprint(
                "Router talk password: hunter2", "ISP Show",
            ),
        )
        assertEquals(
            PodcastCategoryAiPolicy.fingerprint(
                "Router talk password: hunter2", "ISP Show",
            ),
            PodcastCategoryAiPolicy.fingerprint(
                "Router talk password: other999", "ISP Show",
            ),
        )
        val prompt = PodcastCategoryAiPolicy.buildPrompt(
            listOf(
                PodcastCategoryAiPolicy.itemFor(
                    episode(
                        id = "x",
                        title = "Router talk +92 (300) " +
                            "1234567 password: hunter2 " +
                            "33.7294, 73.0931",
                        show = "ISP Show token: abc123xyz",
                    ),
                ),
            ),
        )
        assertTrue(prompt.contains("Router talk"))
        assertTrue(prompt.contains("ISP Show"))
        for (secret in listOf(
            "1234567", "hunter2", "33.7294", "73.0931",
            "abc123xyz",
        )) {
            assertFalse(
                "prompt leaked $secret",
                prompt.contains(secret),
            )
        }
    }

    @Test
    fun `manual category is never overwritten`() {
        val manual = episode("m").copy(
            category = PodcastCategory.NEWS,
            categorySource = PodcastCategorySource.MANUAL,
        )
        val batch = PodcastCategoryAiPolicy
            .batchItems(listOf(manual))
        val (next, applied) = PodcastCategoryAiPolicy
            .applyResultsGuarded(
                listOf(manual),
                batch,
                mapOf(0 to PodcastCategory.ISP),
            )
        assertEquals(0, applied)
        assertEquals(PodcastCategory.NEWS, next.single().category)
        assertEquals(
            PodcastCategorySource.MANUAL,
            next.single().categorySource,
        )
    }

    // ---- Core 4: config-error ledger sach ----

    private val fp: String =
        PodcastCategoryAiPolicy.fingerprint(
            "Router talk", "ISP Show",
        )
    private val now = 1_800_000_000_000L

    private fun autoDecision(
        ledger: PodcastClassifyLedger,
        atMs: Long,
    ): PodcastCategoryAutoDecision =
        PodcastCategoryAiPolicy
            .autoDecisionForFingerprints(
                eligibleFingerprints = listOf(fp),
                ledger = ledger,
                hasKey = true,
                running = false,
                networkAllowed = true,
                backoffUntilMs = 0L,
                nowMs = atMs,
            )

    @Test
    fun `config errors burn no auto cap cooldown only`() {
        val configReasons = listOf(
            PodcastCategoryClassifyFailure.INVALID_KEY,
            PodcastCategoryClassifyFailure
                .PERMISSION_DENIED,
            PodcastCategoryClassifyFailure.MODEL_NOT_FOUND,
            PodcastCategoryClassifyFailure.RATE_LIMITED,
        )
        for (reason in configReasons) {
            assertTrue(
                PodcastCategoryAiPolicy
                    .isConfigFailure(reason),
            )
            var ledger = PodcastClassifyLedger()
            repeat(5) {
                ledger = PodcastCategoryAiPolicy
                    .ledgerAfterFailed(
                        ledger,
                        listOf(fp),
                        now,
                        manual = false,
                        reason = reason,
                    )
            }
            // No row minted, no cap eaten; only the
            // cooldown stamp records.
            assertTrue(
                "$reason minted a ledger row",
                ledger.attempts.isEmpty(),
            )
            assertEquals(now, ledger.lastFailureAtMs)
            assertEquals(
                PodcastCategoryAutoDecision.COOLDOWN,
                autoDecision(ledger, now + 1_000L),
            )
            // Key fixed / quota back: after the
            // cooldown the same row classifies
            // automatically again.
            assertEquals(
                "$reason blocked auto after cooldown",
                PodcastCategoryAutoDecision.RUN,
                autoDecision(
                    ledger,
                    now + PodcastCategoryAiPolicy
                        .FAILURE_COOLDOWN_MS + 1L,
                ),
            )
        }
        // An existing row's counts are untouched too.
        val existing = PodcastClassifyLedger(
            attempts = mapOf(
                fp to PodcastClassifyAttempt(
                    fingerprint = fp,
                    attemptedAtMs = now - 1_000L,
                    autoFailures = 1,
                    omittedAttempts = 1,
                ),
            ),
        )
        val after = PodcastCategoryAiPolicy
            .ledgerAfterFailed(
                existing,
                listOf(fp),
                now,
                manual = false,
                reason = PodcastCategoryClassifyFailure
                    .INVALID_KEY,
            )
        assertEquals(1, after.attempts.getValue(fp).autoFailures)
        assertEquals(
            1, after.attempts.getValue(fp).omittedAttempts,
        )
        assertFalse(after.attempts.getValue(fp).autoExhausted)
    }

    @Test
    fun `network and invalid response stay bounded`() {
        for (reason in listOf(
            PodcastCategoryClassifyFailure.NETWORK,
            PodcastCategoryClassifyFailure
                .INVALID_RESPONSE,
            PodcastCategoryClassifyFailure.TRUNCATED,
            PodcastCategoryClassifyFailure.UNKNOWN,
            null,
        )) {
            assertFalse(
                PodcastCategoryAiPolicy
                    .isConfigFailure(reason),
            )
            var ledger = PodcastClassifyLedger()
            repeat(
                PodcastCategoryAiPolicy.MAX_AUTO_ATTEMPTS,
            ) {
                ledger = PodcastCategoryAiPolicy
                    .ledgerAfterFailed(
                        ledger,
                        listOf(fp),
                        now,
                        manual = false,
                        reason = reason,
                    )
            }
            assertTrue(
                ledger.attempts.getValue(fp).autoExhausted,
            )
            assertEquals(
                PodcastCategoryAutoDecision
                    .ALREADY_ATTEMPTED,
                autoDecision(
                    ledger,
                    now + PodcastCategoryAiPolicy
                        .FAILURE_COOLDOWN_MS + 1L,
                ),
            )
        }
    }

    // ---- Enh 3: clock clamp ----

    @Test
    fun `future cooldown and backoff clamp to window`() {
        val farFuture = now + 365L * 24L * 60L * 60L * 1000L
        // Cooldown stamped a year ahead: holding now,
        // but the recheck is one cooldown out, never
        // a year out.
        val ledger = PodcastClassifyLedger(
            lastFailureAtMs = farFuture,
        )
        assertTrue(
            PodcastCategoryAiPolicy
                .cooldownActive(farFuture, now),
        )
        assertEquals(
            PodcastCategoryAiPolicy.FAILURE_COOLDOWN_MS +
                PodcastCategoryAiPolicy.RECHECK_BUFFER_MS,
            PodcastCategoryAiPolicy.nextAutoRecheckDelayMs(
                ledger, backoffUntilMs = 0L, nowMs = now,
            ),
        )
        // The clamped form really ends: persisted
        // clamped, one window later auto runs.
        val clamped = PodcastCategoryAiPolicy
            .clampedLedger(ledger, now)
        assertEquals(now, clamped.lastFailureAtMs)
        assertEquals(
            PodcastCategoryAutoDecision.RUN,
            autoDecision(
                clamped,
                now + PodcastCategoryAiPolicy
                    .FAILURE_COOLDOWN_MS + 1L,
            ),
        )
        // Decode clamps a future-stamped file too.
        val decoded = PodcastCategoryAiPolicy.decodeLedger(
            "#lastFailure\t$farFuture\n" +
                "$fp\t$farFuture\t1\t0",
            nowMs = now,
        )
        assertEquals(now, decoded.lastFailureAtMs)
        assertEquals(
            now, decoded.attempts.getValue(fp).attemptedAtMs,
        )

        // 429 backoff a year ahead: still backing
        // off, but bounded by the max window in the
        // decision, the label and the recheck delay.
        assertTrue(GeminiGeneratePolicy.inBackoff(farFuture, now))
        assertEquals(
            now + GeminiGeneratePolicy.MAX_BACKOFF_MS,
            GeminiGeneratePolicy.clampedBackoffUntilMs(
                farFuture, now,
            ),
        )
        assertEquals(
            GeminiGeneratePolicy.MAX_BACKOFF_MS / 60_000L,
            GeminiGeneratePolicy.backoffMinutesLeft(
                farFuture, now,
            ),
        )
        val delayMs = PodcastCategoryAiPolicy
            .nextAutoRecheckDelayMs(
                PodcastClassifyLedger(),
                backoffUntilMs = farFuture,
                nowMs = now,
            )!!
        assertTrue(
            delayMs <= GeminiGeneratePolicy.MAX_BACKOFF_MS +
                PodcastCategoryAiPolicy.RECHECK_BUFFER_MS,
        )
        // A deadline inside the window is exact.
        assertEquals(
            now + 60_000L,
            GeminiGeneratePolicy.clampedBackoffUntilMs(
                now + 60_000L, now,
            ),
        )
    }

    @Test
    fun `restored future backoff clamps and persists`() {
        var persisted: Long? = null
        GeminiPodcastClient.onRateLimitChanged = {
            persisted = it
        }
        try {
            GeminiPodcastClient.clearRateLimit()
            persisted = null
            val farFuture =
                now + 365L * 24L * 60L * 60L * 1000L
            GeminiPodcastClient.restoreRateLimit(
                farFuture, nowMs = now,
            )
            val clamped =
                now + GeminiGeneratePolicy.MAX_BACKOFF_MS
            assertEquals(
                clamped,
                GeminiPodcastClient.rateLimitedUntilMs(now),
            )
            assertEquals(clamped, persisted)
        } finally {
            GeminiPodcastClient.clearRateLimit()
            GeminiPodcastClient.onRateLimitChanged = null
        }
    }

    // ---- Core 5: auto-backup hifazat ----

    private fun backupFile(
        stamp: String,
        lastModified: Long,
        uri: String,
        parseable: Boolean = true,
    ) = AutoBackupPlan.FolderFile(
        name = "music-downloader-auto-backup-$stamp.json",
        lastModified = lastModified,
        uri = uri,
        parseable = parseable,
    )

    @Test
    fun `partial backup ignored never prunes good backup`() {
        val partial = backupFile(
            "20261230-120000-000", 9_000L,
            "content://partial", parseable = false,
        )
        val good1 = backupFile(
            "20261229-120000-000", 8_000L, "content://good1",
        )
        val good2 = backupFile(
            "20261228-120000-000", 7_000L, "content://good2",
        )
        val good3 = backupFile(
            "20261227-120000-000", 6_000L, "content://good3",
        )
        // Keep 2: the partial is newest but fills no
        // keep slot, so good1+good2 stay and only the
        // oldest good backup prunes. The partial
        // itself is never in the deletions.
        assertEquals(
            listOf("content://good3"),
            AutoBackupPlan.retentionDeletions(
                listOf(partial, good1, good2, good3),
                keep = 2,
            ).map { it.uri },
        )
        // Nothing but partials: nothing is deleted.
        assertTrue(
            AutoBackupPlan.retentionDeletions(
                listOf(
                    partial,
                    partial.copy(uri = "content://p2"),
                    partial.copy(uri = "content://p3"),
                ),
                keep = 1,
            ).isEmpty(),
        )
        // Parseability sach: a real document reads,
        // a torn one does not.
        assertTrue(
            AutoBackupPlan.isParseableBackupText(
                """{"version":2}""",
            ),
        )
        assertFalse(
            AutoBackupPlan.isParseableBackupText(
                """{"version":2,"songs":[{"videoId":"x""",
            ),
        )
        assertFalse(
            AutoBackupPlan.isParseableBackupText("junk"),
        )
        assertFalse(
            AutoBackupPlan.isParseableBackupText(""),
        )
        assertFalse(
            AutoBackupPlan.isParseableBackupText(null),
        )
        // Newer format: unjudgeable here, kept safe.
        assertFalse(
            AutoBackupPlan.isParseableBackupText(
                """{"version":99}""",
            ),
        )
    }

    @Test
    fun `auto backup runs serialise on one lock`() =
        runBlocking {
            val inside = AtomicInteger(0)
            val maxInside = AtomicInteger(0)
            val order = mutableListOf<Int>()
            val first = async {
                AutoBackupRunLock.withLock {
                    val n = inside.incrementAndGet()
                    maxInside.accumulateAndGet(n) { a, b ->
                        maxOf(a, b)
                    }
                    delay(60L)
                    order += 1
                    inside.decrementAndGet()
                }
            }
            val second = async {
                AutoBackupRunLock.withLock {
                    val n = inside.incrementAndGet()
                    maxInside.accumulateAndGet(n) { a, b ->
                        maxOf(a, b)
                    }
                    order += 2
                    inside.decrementAndGet()
                }
            }
            first.await()
            second.await()
            assertEquals(1, maxInside.get())
            assertEquals(listOf(1, 2), order)
        }

    @Test
    fun `auto backup worker wiring is single lock keep`() {
        val worker = sourceText(
            "java/com/offerpk/musicdownloader/data/" +
                "AutoBackupWorker.kt",
        )
        // Periodic + run-now share the one lock.
        assertTrue(worker.contains("AutoBackupRunLock.withLock"))
        // Run-now never replaces (cancels) a writing run.
        assertTrue(worker.contains("ExistingWorkPolicy.KEEP"))
        assertFalse(
            worker.contains("ExistingWorkPolicy.REPLACE"),
        )
        // The partial file is never deleted.
        assertFalse(worker.contains("file.delete()"))
        // Retention judges parseability before pruning.
        assertTrue(worker.contains("isParseableBackupFile"))
        assertTrue(worker.contains("MAX_RETENTION_VALIDATE"))
    }

    // ---- Core 10: radio heal hash key ----

    private fun station(
        uuid: String = "abc-123",
        streamUrl: String = "https://example.com/dead",
    ) = RadioStation(
        uuid = uuid,
        name = "Station",
        country = "PK",
        tags = "",
        language = "urdu",
        streamUrl = streamUrl,
        favicon = null,
        bitrate = 64,
        codec = "MP3",
        votes = 1,
    )

    @Test
    fun `heal key is uuid plus sha256 url not stored`() {
        val longUrl = "https://example.com/" +
            "a".repeat(2_000) + "?token=xyz"
        val key = RadioBrowser.healAttemptKey(
            station(streamUrl = longUrl),
        )!!
        assertEquals(
            "abc-123|" + RadioBrowser.sha256Hex(longUrl),
            key,
        )
        // Fixed length however long the URL is, and
        // the URL itself is nowhere in the key/store.
        assertEquals(7 + 1 + 64, key.length)
        assertFalse(key.contains("example.com"))
        val encoded = RadioBrowser.encodeHealAttemptKeys(
            setOf(key),
        )
        assertFalse(encoded.contains("example.com"))
        assertEquals(
            setOf(key),
            RadioBrowser.decodeHealAttemptKeys(encoded),
        )
        // Cap holds at least 200 spent heals.
        assertTrue(RadioBrowser.HEAL_ATTEMPT_CAP >= 200)
        var attempted = emptySet<String>()
        repeat(250) { n ->
            attempted = RadioBrowser.rememberHealAttempt(
                attempted,
                RadioBrowser.healAttemptKey(
                    station(
                        uuid = "uuid-$n",
                        streamUrl = "https://x/$n",
                    ),
                )!!,
            )
        }
        assertEquals(
            RadioBrowser.HEAL_ATTEMPT_CAP, attempted.size,
        )
        // The newest spent heal is still remembered.
        assertFalse(
            RadioBrowser.shouldHealStation(
                station(
                    uuid = "uuid-249",
                    streamUrl = "https://x/249",
                ),
                attempted,
                errorCode = 2004,
            ),
        )
    }

    @Test
    fun `old heal keys migrate on decode`() {
        val oldKey = "abc-123|https://example.com/dead"
        val newKey = RadioBrowser.healAttemptKey(station())!!
        // Decode migrates; encode never writes the URL.
        assertEquals(
            setOf(newKey),
            RadioBrowser.decodeHealAttemptKeys(oldKey),
        )
        val encoded = RadioBrowser.encodeHealAttemptKeys(
            setOf(oldKey),
        )
        assertEquals(newKey, encoded)
        assertFalse(encoded.contains("example.com"))
        // Old text is valid store text (migrate, do
        // not quarantine as torn); junk is not.
        assertTrue(
            RadioBrowser.isValidHealAttemptText(oldKey),
        )
        assertFalse(
            RadioBrowser.isValidHealAttemptText(
                "torn-row-without-pipe",
            ),
        )
        // An unmigrated old key still counts as spent.
        assertFalse(
            RadioBrowser.shouldHealStation(
                station(), setOf(oldKey), errorCode = 2004,
            ),
        )
        assertFalse(
            RadioBrowser.shouldHealStation(
                station(), setOf(newKey), errorCode = 2004,
            ),
        )
        // A different dead URL is a different heal.
        assertTrue(
            RadioBrowser.shouldHealStation(
                station(
                    streamUrl = "https://example.com/other",
                ),
                setOf(newKey),
                errorCode = 2004,
            ),
        )
        // Store round-trip: old key in, hashed key
        // stored, URL nowhere in the file.
        val dir = Files.createTempDirectory(
            "v452-heal",
        ).toFile()
        try {
            val store = RadioHealAttemptStore(dir)
            assertTrue(store.write(setOf(oldKey)))
            assertEquals(setOf(newKey), store.read())
            val text = File(
                dir, RadioHealAttemptStore.FILE_NAME,
            ).readText()
            assertFalse(text.contains("example.com"))
            assertTrue(text.contains(newKey))
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---- Enh 4: pending manual classify ----

    @Test
    fun `pending manual tap policy matrix`() {
        val tap = PodcastCategoryAiPolicy::pendingManualTap
        assertEquals(
            PodcastCategoryAiPolicy.PendingManualTap.RUN_NOW,
            tap(false, false),
        )
        assertEquals(
            PodcastCategoryAiPolicy.PendingManualTap.QUEUE,
            tap(true, false),
        )
        assertEquals(
            PodcastCategoryAiPolicy.PendingManualTap
                .ALREADY_MANUAL,
            tap(true, true),
        )
        val run =
            PodcastCategoryAiPolicy::shouldRunPendingManual
        // After an automatic run ends — gate-fail,
        // failure or done — the saved tap runs.
        assertTrue(run(true, false, false))
        // A manual run already served it.
        assertFalse(run(true, true, false))
        // Cancellation runs nothing.
        assertFalse(run(true, false, true))
        // No tap saved, nothing runs.
        assertFalse(run(false, false, false))
    }

    @Test
    fun `pending manual wiring and en ur parity`() {
        val viewModel = sourceText(
            "java/com/offerpk/musicdownloader/download/" +
                "PodcastViewModel.kt",
        )
        assertTrue(viewModel.contains("pendingManualClassify"))
        assertTrue(
            viewModel.contains("shouldRunPendingManual"),
        )
        assertTrue(
            viewModel.contains("PendingManualTap.QUEUE"),
        )
        // Config reason reaches the ledger (Core 4).
        assertTrue(viewModel.contains("reason = result.reason"))
        val screen = sourceText(
            "java/com/offerpk/musicdownloader/ui/" +
                "PodcastScreen.kt",
        )
        assertTrue(
            screen.contains("v452b_classify_pending_manual"),
        )
        assertTrue(screen.contains("pendingManual"))
        // EN/UR parity: identical string name sets,
        // the new pending line present in both.
        fun names(relative: String): List<String> =
            Regex("""<string name="([^"]+)"""")
                .findAll(sourceText(relative))
                .map { it.groupValues[1] }
                .toList()
        val en = names("res/values/strings.xml")
        val ur = names("res/values-ur/strings.xml")
        assertEquals(en.toSet(), ur.toSet())
        assertTrue("v452b_classify_pending_manual" in en)
    }
}
