package com.offerpk.musicdownloader.download

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.47 Slice A asal gaps: interest from real
 * playing (ledger, seed, decay, quick-skip, reset
 * baseline), bounded interest + age ordering for
 * prefetch / cap-held, and the title-first scored
 * classifier. Interest is phone-only taste: never
 * backup, never Gemini, never transfer.
 */
class AsalGapsV447SliceATest {

    private val dayMs = 86_400_000L
    private val now = 1_800_000_000_000L

    private fun episode(
        id: String = "abc12345678",
        title: String = "Episode $id",
        show: String = "Show A",
        durationMs: Long = 3_600_000L,
        positionMs: Long = 0L,
        played: Boolean = false,
        status: PodcastDownloadStatus =
            PodcastDownloadStatus.NOT_DOWNLOADED,
        addedAtMs: Long = now,
        category: PodcastCategory? = PodcastCategory.ISP,
        source: PodcastCategorySource =
            PodcastCategorySource.LOCAL,
        sourceSubscriptionUrl: String = "",
        capHeld: Boolean = false,
        autoQueued: Boolean = false,
    ) = PodcastEpisode(
        id = id,
        url = "https://www.youtube.com/watch?v=$id",
        title = title,
        show = show,
        durationMs = durationMs,
        positionMs = positionMs,
        played = played,
        status = status,
        addedAtMs = addedAtMs,
        category = category,
        categorySource = source,
        sourceSubscriptionUrl = sourceSubscriptionUrl,
        capHeld = capHeld,
        autoQueued = autoQueued,
    )

    private fun accrue(
        state: PodcastInterestLedgerState,
        episode: PodcastEpisode,
        totalMs: Long,
        atMs: Long = now,
    ): PodcastInterestLedgerState {
        var current = state
        var remaining = totalMs
        while (remaining > 0L) {
            val step = minOf(
                remaining,
                PodcastInterestLedgerPolicy.MAX_STEP_MS,
            )
            current = PodcastInterestLedgerPolicy.recordDelta(
                current,
                PodcastInterestAccrual(
                    episodeId = episode.id,
                    category = PodcastCategoryPlanner
                        .displayCategory(episode),
                    deltaMs = step,
                    atMs = atMs,
                    durationMs = episode.durationMs,
                ),
            )
            remaining -= step
        }
        return current
    }

    // ---- Core 1: real playing delta only ----

    @Test
    fun smallPlayingStepsAccrueSeekJumpDoesNot() {
        val ep = episode()
        val session = PodcastInterestAccrualSession()
        // Anchor at a resume point: not listening.
        assertNull(
            session.observe(ep, 600_000L, ep.durationMs, true, now),
        )
        // 5s tick at 1x, then 10s tick at 2x: both count.
        assertEquals(
            5_000L,
            session.observe(
                ep, 605_000L, ep.durationMs, true, now + 5_000L,
            )?.deltaMs,
        )
        assertEquals(
            10_000L,
            session.observe(
                ep, 615_000L, ep.durationMs, true, now + 10_000L,
            )?.deltaMs,
        )
        // Seek jump to near the end in one tick: nothing.
        assertNull(
            session.observe(
                ep, 3_500_000L, ep.durationMs, true, now + 15_000L,
            ),
        )
        // The small step after the seek counts from there.
        assertEquals(
            5_000L,
            session.observe(
                ep, 3_505_000L, ep.durationMs, true, now + 20_000L,
            )?.deltaMs,
        )
        assertEquals(20_000L, session.currentSessionAccruedMs)
    }

    @Test
    fun pausedScrubAndImplausibleStepDoNotAccrue() {
        val ep = episode()
        val session = PodcastInterestAccrualSession()
        session.observe(ep, 0L, ep.durationMs, false, now)
        // Scrub while paused, then press play there.
        assertNull(
            session.observe(ep, 20_000L, ep.durationMs, false, now + 5_000L),
        )
        assertNull(
            session.observe(ep, 20_000L, ep.durationMs, true, now + 6_000L),
        )
        // 25s of position in 5s of wall time is a seek,
        // not 2x playback.
        assertNull(
            session.observe(ep, 45_000L, ep.durationMs, true, now + 11_000L),
        )
        // Pause observation counts the step just played.
        assertEquals(
            4_000L,
            session.observe(
                ep, 49_000L, ep.durationMs, false, now + 15_000L,
            )?.deltaMs,
        )
        // Still paused: position creep counts nothing.
        assertNull(
            session.observe(ep, 54_000L, ep.durationMs, false, now + 20_000L),
        )
    }

    @Test
    fun rewindErasesNothingReplayCountsAgain() {
        val ep = episode()
        val session = PodcastInterestAccrualSession()
        session.observe(ep, 100_000L, ep.durationMs, true, now)
        assertNotNull(
            session.observe(ep, 110_000L, ep.durationMs, true, now + 10_000L),
        )
        // Rewind 60s: no negative accrual.
        assertNull(
            session.observe(ep, 50_000L, ep.durationMs, true, now + 12_000L),
        )
        assertEquals(10_000L, session.currentSessionAccruedMs)
        // Replaying the rewound stretch counts again.
        assertEquals(
            10_000L,
            session.observe(
                ep, 60_000L, ep.durationMs, true, now + 22_000L,
            )?.deltaMs,
        )
        assertEquals(20_000L, session.currentSessionAccruedMs)
    }

    @Test
    fun episodeSwitchAnchorsAndMarkPlayedMintsNothing() {
        val first = episode(id = "aaa12345678")
        val second = episode(
            id = "bbb12345678",
            category = PodcastCategory.NEWS,
        )
        val session = PodcastInterestAccrualSession()
        session.observe(first, 0L, first.durationMs, true, now)
        session.observe(first, 5_000L, first.durationMs, true, now + 5_000L)
        // Switching anchors the new episode at its
        // resume point; the jump there is not listening.
        assertNull(
            session.observe(
                second, 900_000L, second.durationMs, true, now + 6_000L,
            ),
        )
        assertEquals(0L, session.currentSessionAccruedMs)

        // Mark-played after the seed changes no weight:
        // interest comes from the ledger, not the flag.
        val seeded = PodcastInterestLedgerPolicy.seed(
            PodcastInterestLedgerState(),
            listOf(first.copy(positionMs = 600_000L)),
            emptyMap(),
            now,
        )
        val before = PodcastInterestLedgerPolicy.weights(
            seeded, listOf(first, second), now,
        )
        val marked = PodcastEpisodePlanner.setPlayed(
            listOf(first, second), second.id, played = true,
        )
        val after = PodcastInterestLedgerPolicy.weights(
            seeded, marked, now,
        )
        assertEquals(before, after)
        assertEquals(0.0, after[PodcastCategory.NEWS] ?: -1.0, 0.0001)
    }

    @Test
    fun replayAccruesUpToPerEpisodeCap() {
        val short = episode(durationMs = 60_000L)
        var state = accrue(
            PodcastInterestLedgerState(), short, 600_000L,
        )
        // Cap is 3x duration: replays count, bounded.
        assertEquals(
            180_000L,
            state.entry(short.id)?.effectiveMs,
        )
        // Last-listened still moves at the cap.
        state = PodcastInterestLedgerPolicy.recordDelta(
            state,
            PodcastInterestAccrual(
                short.id, PodcastCategory.ISP,
                5_000L, now + dayMs, short.durationMs,
            ),
        )
        assertEquals(180_000L, state.entry(short.id)?.effectiveMs)
        assertEquals(
            now + dayMs,
            state.entry(short.id)?.lastListenedAtMs,
        )
        // One oversized caller delta is re-clamped.
        val clamped = PodcastInterestLedgerPolicy.recordDelta(
            PodcastInterestLedgerState(),
            PodcastInterestAccrual(
                short.id, PodcastCategory.ISP,
                3_600_000L, now, short.durationMs,
            ),
        )
        assertEquals(
            PodcastInterestLedgerPolicy.MAX_STEP_MS,
            clamped.entry(short.id)?.effectiveMs,
        )
    }

    @Test
    fun seedOnceFromOldHisaabMinusLegacyBaseline() {
        val isp = episode(
            id = "isp12345678",
            positionMs = 1_800_000L,
        )
        val news = episode(
            id = "new12345678",
            category = PodcastCategory.NEWS,
            played = true,
        )
        val legacy = mapOf(isp.id to 600_000L)
        val seeded = PodcastInterestLedgerPolicy.seed(
            PodcastInterestLedgerState(),
            listOf(isp, news),
            legacy,
            now,
        )
        assertEquals(now, seeded.seededAtMs)
        assertTrue(seeded.legacyBaselineMigrated)
        // Raw 30min minus old baseline 10min = 20min.
        assertEquals(
            1_200_000L,
            seeded.entry(isp.id)?.effectiveMs,
        )
        // Played raw includes the old completion bonus.
        assertEquals(
            4_500_000L,
            seeded.entry(news.id)?.effectiveMs,
        )
        // Seed matches the v4.46 displayed weights.
        val oldWeights = PodcastCategoryInterest.weights(
            listOf(isp, news), legacy,
        )
        val newWeights = PodcastInterestLedgerPolicy.weights(
            seeded, listOf(isp, news), now,
        )
        for (category in PodcastCategory.entries) {
            assertEquals(
                oldWeights[category] ?: 0.0,
                newWeights[category] ?: 0.0,
                0.0001,
            )
        }
        // Ek dafa: a second seed with more played /
        // seeked rows changes nothing at all.
        val reseeded = PodcastInterestLedgerPolicy.seed(
            seeded,
            listOf(
                isp.copy(played = true, positionMs = 0L),
                news,
            ),
            emptyMap(),
            now + dayMs,
        )
        assertEquals(seeded, reseeded)
    }

    @Test
    fun resetBaselineThenListeningAgainCounts() {
        val ep = episode()
        var state = accrue(
            PodcastInterestLedgerState(), ep, 1_800_000L,
        )
        state = PodcastInterestLedgerPolicy.reset(state, now)
        assertEquals(0L, state.entry(ep.id)?.effectiveMs)
        assertEquals(
            0.0,
            PodcastInterestLedgerPolicy.weights(
                state, listOf(ep), now,
            )[PodcastCategory.ISP] ?: -1.0,
            0.0001,
        )
        // Dobara sunna ginna jata hai, cap dobara milta hai.
        state = accrue(state, ep, 600_000L, now + dayMs)
        assertEquals(
            600_000L,
            state.entry(ep.id)?.effectiveMs,
        )
        assertEquals(
            10.0,
            PodcastInterestLedgerPolicy.weights(
                state, listOf(ep), now + dayMs,
            )[PodcastCategory.ISP] ?: -1.0,
            0.0001,
        )
        // Reset before any seed suppresses the seed:
        // old hisaab can never resurrect after a reset.
        val resetFirst = PodcastInterestLedgerPolicy.reset(
            PodcastInterestLedgerState(), now,
        )
        val seededAfter = PodcastInterestLedgerPolicy.seed(
            resetFirst,
            listOf(ep.copy(played = true)),
            emptyMap(),
            now + dayMs,
        )
        assertEquals(resetFirst, seededAfter)
    }

    // ---- Core 2: recency decay + quick-skip ----

    @Test
    fun lightDecayAndLastListenedPerCategory() {
        val isp = episode(id = "isp12345678")
        val news = episode(
            id = "new12345678",
            category = PodcastCategory.NEWS,
        )
        var state = accrue(
            PodcastInterestLedgerState(), isp, 3_600_000L, now,
        )
        state = accrue(state, news, 3_600_000L, now - 120 * dayMs)
        val weights = PodcastInterestLedgerPolicy.weights(
            state, listOf(isp, news), now,
        )
        // Same minutes: recent ISP full, 120-day News
        // at the 25% floor — halki decay, ghayab nahi.
        assertEquals(
            60.0, weights[PodcastCategory.ISP] ?: -1.0, 0.001,
        )
        assertEquals(
            15.0, weights[PodcastCategory.NEWS] ?: -1.0, 0.001,
        )
        assertEquals(
            PodcastCategory.entries.toSet(), weights.keys,
        )
        val last = PodcastInterestLedgerPolicy.lastListenedAtMs(
            state, listOf(isp, news),
        )
        assertEquals(now, last[PodcastCategory.ISP])
        assertEquals(now - 120 * dayMs, last[PodcastCategory.NEWS])
        assertEquals(0L, last[PodcastCategory.MUSIC])
        // 60 days = half, never below the floor.
        assertEquals(
            0.5,
            PodcastInterestLedgerPolicy.decayFactor(
                now - 60 * dayMs, now,
            ),
            0.001,
        )
        assertEquals(
            PodcastInterestLedgerPolicy.DECAY_FLOOR,
            PodcastInterestLedgerPolicy.decayFactor(
                now - 3_650 * dayMs, now,
            ),
            0.0001,
        )
    }

    @Test
    fun quickSkipSmallNegativeCategoryNeverVanishes() {
        val ep = episode()
        val session = PodcastInterestAccrualSession()
        session.observe(ep, 0L, ep.durationMs, true, now)
        session.observe(ep, 10_000L, ep.durationMs, true, now + 10_000L)
        val skip = session.finish(
            ep, 10_000L, ep.durationMs, now + 11_000L,
        )
        assertNotNull(skip)
        assertEquals(10_000L, skip?.sessionListenedMs)
        // Finish is one-shot; a second call is no skip.
        assertNull(
            session.finish(ep, 10_000L, ep.durationMs, now + 12_000L),
        )

        var state = accrue(
            PodcastInterestLedgerState(), ep, 600_000L,
        )
        state = PodcastInterestLedgerPolicy.recordQuickSkip(
            state, skip!!,
        )
        val weights = PodcastInterestLedgerPolicy.weights(
            state, listOf(ep), now,
        )
        // 10 heard minutes minus 2 penalty minutes.
        assertEquals(
            8.0, weights[PodcastCategory.ISP] ?: -1.0, 0.001,
        )
        // Repeated skips cap at 10 penalty minutes and
        // the heard category keeps a positive floor.
        repeat(20) {
            state = PodcastInterestLedgerPolicy.recordQuickSkip(
                state, skip,
            )
        }
        assertEquals(
            PodcastInterestLedgerPolicy.MAX_PENALTY_EFFECTIVE_MS,
            state.entry(ep.id)?.effectivePenaltyMs,
        )
        val floored = PodcastInterestLedgerPolicy.weights(
            state, listOf(ep), now,
        )[PodcastCategory.ISP] ?: -1.0
        assertTrue(floored > 0.0)
        assertEquals(
            PodcastInterestLedgerPolicy.MIN_CATEGORY_MINUTES,
            floored,
            0.0001,
        )
        // A long listen is never a quick skip, and a
        // finished episode is not skipped either.
        val longSession = PodcastInterestAccrualSession()
        longSession.observe(ep, 0L, ep.durationMs, true, now)
        longSession.observe(ep, 30_000L, ep.durationMs, true, now + 30_000L)
        longSession.observe(ep, 60_000L, ep.durationMs, true, now + 60_000L)
        assertNull(
            longSession.finish(ep, 60_000L, ep.durationMs, now + 61_000L),
        )
        val finishSession = PodcastInterestAccrualSession()
        finishSession.observe(
            ep, ep.durationMs - 20_000L, ep.durationMs, true, now,
        )
        finishSession.observe(
            ep, ep.durationMs - 10_000L, ep.durationMs, true, now + 10_000L,
        )
        assertNull(
            finishSession.finish(
                ep, ep.durationMs - 5_000L, ep.durationMs, now + 11_000L,
            ),
        )
        // Policy guard: a claimed long session is refused.
        val refused = PodcastInterestLedgerPolicy.recordQuickSkip(
            PodcastInterestLedgerState(),
            PodcastInterestQuickSkip(
                ep.id, PodcastCategory.ISP, 600_000L, now,
            ),
        )
        assertTrue(refused.entries.isEmpty())
    }

    @Test
    fun manualReclassifyMovesListeningWithEpisode() {
        val ep = episode()
        val state = accrue(
            PodcastInterestLedgerState(), ep, 600_000L,
        )
        val moved = ep.copy(
            category = PodcastCategory.BUSINESS,
            categorySource = PodcastCategorySource.MANUAL,
        )
        val weights = PodcastInterestLedgerPolicy.weights(
            state, listOf(moved), now,
        )
        assertEquals(
            10.0,
            weights[PodcastCategory.BUSINESS] ?: -1.0,
            0.001,
        )
        assertEquals(
            0.0, weights[PodcastCategory.ISP] ?: -1.0, 0.0001,
        )
        // Percents still sum to 100 through the old API.
        assertEquals(
            100,
            PodcastCategoryInterest.percents(weights)
                .values.sum(),
        )
    }

    // ---- Core 3: no-backup store, migrate/prune/cap/commit ----

    @Test
    fun storeRoundTripSeedMigrateClearAndReset() {
        val dir = Files.createTempDirectory("ledger").toFile()
        try {
            val file = File(dir, PodcastInterestLedgerStore.FILE_NAME)
            val store = PodcastInterestLedgerStore(file)
            assertEquals(
                PodcastInterestLedgerStore.LoadOutcome.ABSENT,
                store.loaded().outcome,
            )
            assertNull(store.weightsIfPresent(emptyList(), now))

            val ep = episode(positionMs = 1_800_000L)
            var legacyCleared = false
            val result = store.ensureSeeded(
                listOf(ep),
                mapOf(ep.id to 600_000L),
                now,
                clearLegacy = { legacyCleared = true; true },
            )
            assertTrue(result.writeOk)
            assertTrue(result.seededNow)
            assertTrue(result.legacyCleared)
            assertTrue(legacyCleared)
            assertTrue(file.isFile)

            // Reload from disk: seed + baseline survive.
            val reloaded = PodcastInterestLedgerStore(file).load()
            assertEquals(
                1_200_000L,
                reloaded.entry(ep.id)?.effectiveMs,
            )
            assertNotNull(store.weightsIfPresent(listOf(ep), now))

            // Second ensureSeeded: no re-seed, no rewrite
            // of interest from a now-played row.
            val again = store.ensureSeeded(
                listOf(ep.copy(played = true)),
                emptyMap(),
                now + dayMs,
            )
            assertFalse(again.seededNow)
            assertEquals(
                1_200_000L,
                store.load().entry(ep.id)?.effectiveMs,
            )

            // Accrual + reset commit through the store.
            assertTrue(
                store.recordAccrual(
                    PodcastInterestAccrual(
                        ep.id, PodcastCategory.ISP,
                        5_000L, now + dayMs, ep.durationMs,
                    ),
                ),
            )
            assertEquals(
                1_205_000L,
                store.load().entry(ep.id)?.effectiveMs,
            )
            assertTrue(store.reset(now + 2 * dayMs))
            assertEquals(
                0L,
                PodcastInterestLedgerStore(file)
                    .load().entry(ep.id)?.effectiveMs,
            )
            // Listening again after reset counts.
            assertTrue(
                store.recordAccrual(
                    PodcastInterestAccrual(
                        ep.id, PodcastCategory.ISP,
                        5_000L, now + 3 * dayMs, ep.durationMs,
                    ),
                ),
            )
            assertEquals(
                5_000L,
                store.load().entry(ep.id)?.effectiveMs,
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun codecStrictValidityAndPruneCap() {
        val ep = episode()
        val state = accrue(
            PodcastInterestLedgerState(), ep, 600_000L,
        )
        val encoded = PodcastInterestLedgerPolicy.encode(state)
        assertTrue(
            PodcastInterestLedgerPolicy.isValidEncoded(encoded),
        )
        assertEquals(
            state.entries,
            PodcastInterestLedgerPolicy.decode(encoded).entries,
        )
        // Corrupt rows / duplicate ids / blank are invalid
        // whole-file, so the vault quarantines them.
        assertFalse(
            PodcastInterestLedgerPolicy.isValidEncoded(""),
        )
        assertFalse(
            PodcastInterestLedgerPolicy.isValidEncoded(
                encoded + "\n" + encoded.lines().last(),
            ),
        )
        assertFalse(
            PodcastInterestLedgerPolicy.isValidEncoded(
                encoded.replace("ISP", "SONGS"),
            ),
        )
        assertTrue(
            PodcastInterestLedgerPolicy.decode("junk")
                .entries.isEmpty(),
        )

        // Prune: stale unknown drops, known stays,
        // entry cap keeps the most recent.
        val many = (0 until
            PodcastInterestLedgerPolicy.MAX_ENTRIES + 50)
            .associate { i ->
                val id = "ep%08d".format(i)
                id to PodcastInterestEntry(
                    episodeId = id,
                    category = PodcastCategory.NEWS,
                    accruedMs = 60_000L,
                    lastListenedAtMs = now + i,
                )
            }
        val pruned = PodcastInterestLedgerPolicy.prune(
            PodcastInterestLedgerState(entries = many),
            knownEpisodeIds = setOf("ep00000000"),
            nowMs = now,
        )
        assertEquals(
            PodcastInterestLedgerPolicy.MAX_ENTRIES,
            pruned.entries.size,
        )
        assertTrue("ep00000000" in pruned.entries)

        val staleUnknown = PodcastInterestLedgerPolicy.prune(
            PodcastInterestLedgerState(
                entries = mapOf(
                    ep.id to PodcastInterestEntry(
                        episodeId = ep.id,
                        category = PodcastCategory.ISP,
                        accruedMs = 600_000L,
                        lastListenedAtMs = now - 365 * dayMs,
                    ),
                ),
            ),
            knownEpisodeIds = emptySet(),
            nowMs = now,
        )
        assertTrue(staleUnknown.entries.isEmpty())
        val knownOld = PodcastInterestLedgerPolicy.prune(
            staleUnknown.copy(
                entries = mapOf(
                    ep.id to PodcastInterestEntry(
                        episodeId = ep.id,
                        category = PodcastCategory.ISP,
                        accruedMs = 600_000L,
                        lastListenedAtMs = now - 365 * dayMs,
                    ),
                ),
            ),
            knownEpisodeIds = setOf(ep.id),
            nowMs = now,
        )
        assertEquals(1, knownOld.entries.size)
    }

    @Test
    fun ledgerIsNoBackupAndNeverInBackupOrGemini() {
        val ledger = src(
            "src/main/java/com/offerpk/musicdownloader/" +
                "download/PodcastInterestLedger.kt",
        )
        assertTrue(ledger.contains("noBackupFilesDir"))
        assertTrue(ledger.contains("LEGACY_PREFS"))
        assertTrue(ledger.contains(".commit()"))
        for (name in listOf(
            "data/BackupExport.kt",
            "data/BackupRestore.kt",
            "data/AutoBackup.kt",
            "data/EncryptedBackup.kt",
            "ai/PodcastCategoryAi.kt",
        )) {
            val text = src(
                "src/main/java/com/offerpk/" +
                    "musicdownloader/$name",
            )
            assertFalse(
                "$name must not carry the interest ledger",
                text.contains("PodcastInterestLedger") ||
                    text.contains("podcast-interest-ledger"),
            )
        }
    }

    // ---- Core 9: prefetch / cap-held ordering ----

    private fun held(
        id: String,
        category: PodcastCategory,
        addedAtMs: Long,
    ) = episode(
        id = id,
        category = category,
        addedAtMs = addedAtMs,
        sourceSubscriptionUrl = "https://youtube.com/@show",
        capHeld = true,
    )

    @Test
    fun capHeldInterestBoostBoundedAgeAntiStarve() {
        val weights = mapOf(
            PodcastCategory.ISP to 600.0,
            PodcastCategory.NEWS to 0.0,
        )
        val freshIsp = held("isp12345678", PodcastCategory.ISP, now)
        val weekOldNews = held(
            "new12345678", PodcastCategory.NEWS, now - 7 * dayMs,
        )
        val monthOldNews = held(
            "ne2" + "12345678", PodcastCategory.NEWS,
            now - 40 * dayMs,
        )
        // Fresh top-interest passes a week-old episode.
        assertEquals(
            listOf(freshIsp.id, weekOldNews.id),
            PodcastSubscriptionPlanner.capHeldPromotionIds(
                listOf(weekOldNews, freshIsp),
                existingAutoActive = 8,
                interestWeights = weights,
                nowMs = now,
            ),
        )
        // Anti-starve: 40 days of waiting beats any
        // interest boost — the old episode goes first.
        assertEquals(
            listOf(monthOldNews.id, freshIsp.id),
            PodcastSubscriptionPlanner.capHeldPromotionIds(
                listOf(freshIsp, monthOldNews),
                existingAutoActive = 8,
                interestWeights = weights,
                nowMs = now,
            ),
        )
        // Boosts are bounded as documented.
        assertTrue(
            PodcastInterestQueueRanking.ageBoost(
                now - 3_650 * dayMs, now,
            ) <= PodcastInterestQueueRanking.MAX_AGE_BOOST,
        )
        assertTrue(
            PodcastInterestQueueRanking.MAX_AGE_BOOST >
                PodcastInterestQueueRanking.MAX_INTEREST_BOOST,
        )
        // Legacy call (no clock/weights): newest first,
        // exactly as before.
        assertEquals(
            listOf(freshIsp.id, weekOldNews.id),
            PodcastSubscriptionPlanner.capHeldPromotionIds(
                listOf(weekOldNews, freshIsp),
                existingAutoActive = 8,
            ),
        )
        // Caps and eligibility never move for interest:
        // full cap promotes nothing, manual/downloaded
        // rows never promote.
        assertTrue(
            PodcastSubscriptionPlanner.capHeldPromotionIds(
                listOf(freshIsp),
                existingAutoActive = 10,
                interestWeights = weights,
                nowMs = now,
            ).isEmpty(),
        )
        val manual = episode(
            id = "man12345678",
            addedAtMs = now,
            capHeld = false,
        )
        assertEquals(
            listOf(weekOldNews.id),
            PodcastSubscriptionPlanner.capHeldPromotionIds(
                listOf(manual, weekOldNews),
                existingAutoActive = 0,
                interestWeights = weights,
                nowMs = now,
            ),
        )
    }

    @Test
    fun prefetchInterestOrderWithinShowOldestGatesKept() {
        val showA = "https://youtube.com/@a"
        val showB = "https://youtube.com/@b"
        val subs = listOf(
            PodcastSubscription(url = showA),
            PodcastSubscription(url = showB),
        )
        fun backlog(
            id: String,
            show: String,
            category: PodcastCategory,
            addedAtMs: Long,
        ) = episode(
            id = id,
            category = category,
            addedAtMs = addedAtMs,
            sourceSubscriptionUrl = show,
        )
        val aOld = backlog(
            "aold1234567", showA, PodcastCategory.NEWS,
            now - 7 * dayMs,
        )
        val aNewer = backlog(
            "anew1234567", showA, PodcastCategory.ISP, now,
        )
        val bFresh = backlog(
            "bfr12345678", showB, PodcastCategory.ISP, now,
        )
        val weights = mapOf(
            PodcastCategory.ISP to 600.0,
            PodcastCategory.NEWS to 0.0,
        )
        // Across shows interest lifts B's fresh ISP
        // ahead of A's week-old News; within A the
        // oldest unplayed is still A's candidate.
        assertEquals(
            listOf(bFresh.id, aOld.id),
            PodcastSubscriptionPlanner.backlogPrefetchIds(
                listOf(aNewer, aOld, bFresh),
                subs,
                enabled = true,
                existingAutoActive = 0,
                interestWeights = weights,
                nowMs = now,
            ),
        )
        // Anti-starve across shows: a 40-day-old News
        // backlog beats fresh top-interest.
        val aAncient = aOld.copy(addedAtMs = now - 40 * dayMs)
        assertEquals(
            listOf(aAncient.id, bFresh.id),
            PodcastSubscriptionPlanner.backlogPrefetchIds(
                listOf(aAncient, bFresh),
                subs,
                enabled = true,
                existingAutoActive = 0,
                interestWeights = weights,
                nowMs = now,
            ),
        )
        // Toggle off / cap full / manual rows: interest
        // changes nothing.
        assertTrue(
            PodcastSubscriptionPlanner.backlogPrefetchIds(
                listOf(aOld, bFresh), subs,
                enabled = false, existingAutoActive = 0,
                interestWeights = weights, nowMs = now,
            ).isEmpty(),
        )
        assertTrue(
            PodcastSubscriptionPlanner.backlogPrefetchIds(
                listOf(aOld, bFresh), subs,
                enabled = true, existingAutoActive = 10,
                interestWeights = weights, nowMs = now,
            ).isEmpty(),
        )
        val manual = episode(id = "man12345678", addedAtMs = now)
        assertTrue(
            PodcastSubscriptionPlanner.backlogPrefetchIds(
                listOf(manual), subs,
                enabled = true, existingAutoActive = 0,
                interestWeights = weights, nowMs = now,
            ).isEmpty(),
        )
        // Legacy call: oldest first, exactly as before.
        assertEquals(
            listOf(aOld.id, bFresh.id),
            PodcastSubscriptionPlanner.backlogPrefetchIds(
                listOf(bFresh, aOld), subs,
                enabled = true, existingAutoActive = 0,
            ),
        )
    }

    // ---- Core 10a: title-first scored classifier ----

    @Test
    fun classifierTitleFirstShowFallback() {
        // Title field beats show field.
        assertEquals(
            PodcastCategory.BUSINESS,
            PodcastCategoryClassifier.classify(
                "Karobar aur munafa ki baat",
                "ISP Fiber Show",
            ),
        )
        assertEquals(
            PodcastCategory.ISP,
            PodcastCategoryClassifier.classify(
                "Router aur fiber masla",
                "Business News Show",
            ),
        )
        // Generic title: show decides.
        assertEquals(
            PodcastCategory.ISP,
            PodcastCategoryClassifier.classify(
                "Episode 12", "ISP Wala Show",
            ),
        )
        assertEquals(
            PodcastCategory.NEWS,
            PodcastCategoryClassifier.classify(
                "Mehmaan se guftagu", "Subah Ki Khabren",
            ),
        )
        // Generic everywhere: PODCAST; nothing: OTHERS.
        assertEquals(
            PodcastCategory.PODCAST,
            PodcastCategoryClassifier.classify(
                "Podcast interview", "Daily Talk",
            ),
        )
        assertEquals(
            PodcastCategory.OTHERS,
            PodcastCategoryClassifier.classify(
                "Gaon ki sair", "Daily Life",
            ),
        )
    }

    @Test
    fun classifierScoredHitsBeatPrecedenceTieKeepsIt() {
        // Three Business hits beat one ISP hit.
        assertEquals(
            PodcastCategory.BUSINESS,
            PodcastCategoryClassifier.classify(
                "Business market profit aur ek router",
                "",
            ),
        )
        // Equal hits: ISP precedence breaks the tie.
        assertEquals(
            PodcastCategory.ISP,
            PodcastCategoryClassifier.classify(
                "Router aur karobar", "",
            ),
        )
        val scores = PodcastCategoryClassifier.scoresFor(
            "Business market profit aur ek router",
        )
        assertEquals(3, scores[PodcastCategory.BUSINESS])
        assertEquals(1, scores[PodcastCategory.ISP])
        assertEquals(0, scores[PodcastCategory.OTHERS])
        // Existing v4.46 expectations still hold.
        assertEquals(
            PodcastCategory.ISP,
            PodcastCategoryClassifier.classify(
                "Business podcast: broadband billing news",
                "Business Show",
            ),
        )
        assertEquals(
            PodcastCategory.BUSINESS,
            PodcastCategoryClassifier.classify(
                "کاروبار اور منافع کی گفتگو", "",
            ),
        )
    }

    @Test
    fun classifierMissingFieldWords() {
        val cases = listOf(
            "Bill aa gaya, connection slow hai" to
                PodcastCategory.ISP,
            "Naya package lena hai" to PodcastCategory.ISP,
            "بل آ گیا، کنکشن بند ہے" to PodcastCategory.ISP,
            "نیا پیکیج کب آئے گا" to PodcastCategory.ISP,
            "Online earning ka sach" to
                PodcastCategory.BUSINESS,
            "آمدنی اور تنخواہ کی بات" to
                PodcastCategory.BUSINESS,
            "Aaj ka tajzia" to PodcastCategory.NEWS,
            "حالات کا تجزیہ" to PodcastCategory.NEWS,
            "کاروباری تجزیہ" to PodcastCategory.BUSINESS,
        )
        for ((title, expected) in cases) {
            assertEquals(
                title,
                expected,
                PodcastCategoryClassifier.classify(title, ""),
            )
        }
    }

    @Test
    fun classifierSubstringNeverFalseFires() {
        val others = listOf(
            "Billboard awards night",
            "Learnings from a long journey",
            "Connectionless world tour",
            "Packaged food ki kahani",
            "بلدیہ کا دورہ",
            "Songwriter ki kahani",
            "Businessman of the year",
            "Networking event highlights",
        )
        for (title in others) {
            assertEquals(
                title,
                PodcastCategory.OTHERS,
                PodcastCategoryClassifier.classify(title, ""),
            )
        }
    }

    @Test
    fun classifierNeverOverwritesManualOrGemini() {
        for (source in listOf(
            PodcastCategorySource.MANUAL,
            PodcastCategorySource.GEMINI,
        )) {
            val kept = PodcastCategoryClassifier
                .withLocalCategory(
                    episode(
                        title = "Bill connection package special",
                        category = PodcastCategory.NEWS,
                        source = source,
                    ),
                )
            assertEquals(PodcastCategory.NEWS, kept.category)
            assertEquals(source, kept.categorySource)
            // Refresh/upsert keeps it too.
            val refreshed = PodcastEpisodePlanner.upsert(
                listOf(kept),
                episode(
                    title = "Bill connection package special",
                    show = "ISP Show",
                ),
            ).single()
            assertEquals(PodcastCategory.NEWS, refreshed.category)
            assertEquals(source, refreshed.categorySource)
        }
        // Unset still fills locally with the new words.
        val filled = PodcastCategoryClassifier.withLocalCategory(
            episode(
                title = "بل اور کنکشن کا مسئلہ",
                category = null,
                source = PodcastCategorySource.NONE,
            ),
        )
        assertEquals(PodcastCategory.ISP, filled.category)
        assertEquals(
            PodcastCategorySource.LOCAL, filled.categorySource,
        )
    }

    private fun src(relative: String): String {
        var dir: File? = File(".").absoluteFile
        repeat(10) {
            val base = dir ?: return@repeat
            for (candidate in listOf(
                File(base, relative),
                File(base, "app/$relative"),
            )) {
                if (candidate.isFile) {
                    return candidate.readText()
                }
            }
            dir = base.parentFile
        }
        error("not found $relative")
    }
}
