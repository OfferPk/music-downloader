package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.ai.AiAutoNetworkDecision
import com.offerpk.musicdownloader.ai.GeminiGeneratePolicy
import com.offerpk.musicdownloader.ai.GeminiPodcastClient
import com.offerpk.musicdownloader.ai.PodcastAiPolicy
import com.offerpk.musicdownloader.ai.PodcastCategoryAiPolicy
import com.offerpk.musicdownloader.ai.PodcastCategoryClassifyFailure
import com.offerpk.musicdownloader.ai.PodcastHistoryItem
import com.offerpk.musicdownloader.ai.PodcastProfile
import com.offerpk.musicdownloader.ai.PodcastRecommendation
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.49 slice B asal gaps (Core 1-6): classify
 * thinkingBudget really sent, fingerprint dedupe
 * across duplicates, per-batch auto gate recheck
 * truth, daily-pick auto-recheck cooldown, offline
 * fallback only from really downloaded episodes,
 * folded podcast search with blank-unclassified
 * truth, and show-inherit evidence bar. Categories
 * never mix; unknown is never Songs; only title +
 * show ever reach Gemini.
 */
class AsalGapsV449SliceBTest {

    private fun episode(
        id: String,
        title: String = "Episode $id",
        show: String = "Show",
        category: PodcastCategory? = null,
        source: PodcastCategorySource =
            PodcastCategorySource.NONE,
        status: PodcastDownloadStatus =
            PodcastDownloadStatus.NOT_DOWNLOADED,
        fileName: String? = null,
        addedAtMs: Long = 0L,
        durationMs: Long = 3_600_000L,
    ) = PodcastEpisode(
        id = id,
        url = "https://www.youtube.com/watch?v=$id",
        title = title,
        show = show,
        durationMs = durationMs,
        status = status,
        fileName = fileName,
        addedAtMs = addedAtMs,
        category = category,
        categorySource = source,
    )

    private fun sourceText(relative: String): String {
        val candidates = listOf(
            File("src/main/java/$relative"),
            File("app/src/main/java/$relative"),
            File("../app/src/main/java/$relative"),
        )
        return candidates.first { it.exists() }.readText()
    }

    // ---- Core 1: thinkingBudget in the real body ----

    @Test
    fun `classify body carries thinkingBudget zero, plan body none`() {
        // The exact constants the classify call passes.
        assertEquals(
            0, GeminiPodcastClient.CLASSIFY_THINKING_BUDGET,
        )
        val classifyBody = JSONObject(
            GeminiGeneratePolicy.buildGenerateBody(
                prompt = "classify",
                maxOutputTokens =
                GeminiPodcastClient.CLASSIFY_MAX_OUTPUT_TOKENS,
                temperature = 0.1,
                thinkingBudget =
                GeminiPodcastClient.CLASSIFY_THINKING_BUDGET,
            ),
        )
        val classifyConfig =
            classifyBody.getJSONObject("generationConfig")
        assertEquals(
            0,
            classifyConfig.getJSONObject("thinkingConfig")
                .getInt("thinkingBudget"),
        )
        assertEquals(
            GeminiPodcastClient.CLASSIFY_MAX_OUTPUT_TOKENS,
            classifyConfig.getInt("maxOutputTokens"),
        )
        // Plan/song shape: no budget, no thinkingConfig,
        // model default untouched.
        val planBody = JSONObject(
            GeminiGeneratePolicy.buildGenerateBody(
                prompt = "plan",
                maxOutputTokens = 256,
                temperature = 0.4,
                thinkingBudget = null,
            ),
        )
        assertFalse(
            planBody.getJSONObject("generationConfig")
                .has("thinkingConfig"),
        )
    }

    @Test
    fun `generateText sends the policy body, key stays header only`() {
        val source = sourceText(
            "com/offerpk/musicdownloader/ai/PodcastAi.kt",
        )
        val generateText = source
            .substringAfter("private suspend fun generateText(")
        // The one policy builder makes the body and the
        // caller's thinkingBudget reaches it — the old
        // hand-built body that dropped it is gone.
        assertTrue(
            generateText.contains(
                "GeminiGeneratePolicy.buildGenerateBody(",
            ),
        )
        assertTrue(
            generateText.contains(
                "thinkingBudget = thinkingBudget",
            ),
        )
        assertFalse(
            generateText.contains(
                "\"generationConfig\",\n                    JSONObject()",
            ),
        )
        // Classify passes the zero budget; plan and
        // song queries pass no thinkingBudget at all.
        val classify = source.substringAfter(
            "suspend fun classifyCategories(",
        ).substringBefore("CLASSIFY_MAX_OUTPUT_TOKENS =")
        assertTrue(
            classify.contains(
                "thinkingBudget = CLASSIFY_THINKING_BUDGET",
            ),
        )
        val plan = source.substringAfter("suspend fun plan(")
            .substringBefore("suspend fun songQueries(")
        assertFalse(plan.contains("thinkingBudget"))
        val songs = source.substringAfter(
            "suspend fun songQueries(",
        ).substringBefore("suspend fun classifyCategories(")
        assertFalse(songs.contains("thinkingBudget"))
        // Key header, timeout, deadline and cap stand.
        assertTrue(
            generateText.contains(
                "setRequestProperty(\"x-goog-api-key\", key)",
            ),
        )
        assertTrue(generateText.contains("TIMEOUT_MS"))
        assertTrue(
            generateText.contains(
                "GeminiGeneratePolicy.DEADLINE_MS",
            ),
        )
        assertTrue(generateText.contains("MAX_RESPONSE_BYTES"))
    }

    // ---- Core 2: fingerprint dedupe ----

    @Test
    fun `one representative per fingerprint, answer spreads to eligible duplicates`() {
        val title = "Fiber router billing talk"
        val show = "Fiber Adda"
        val newest = episode(
            "aaaaaaaaaaa", title, show,
            category = PodcastCategory.OTHERS,
            source = PodcastCategorySource.LOCAL,
            addedAtMs = 300L,
        )
        val olderDuplicate = episode(
            "bbbbbbbbbbb", title, show,
            category = PodcastCategory.OTHERS,
            source = PodcastCategorySource.LOCAL,
            addedAtMs = 100L,
        )
        val manualDuplicate = episode(
            "ccccccccccc", title, show,
            category = PodcastCategory.NEWS,
            source = PodcastCategorySource.MANUAL,
            addedAtMs = 200L,
        )
        val geminiDuplicate = episode(
            "ddddddddddd", title, show,
            category = PodcastCategory.BUSINESS,
            source = PodcastCategorySource.GEMINI,
            addedAtMs = 250L,
        )
        val distinct = episode(
            "eeeeeeeeeee", "Morning news headlines", show,
            category = PodcastCategory.OTHERS,
            source = PodcastCategorySource.LOCAL,
            addedAtMs = 150L,
        )
        val all = listOf(
            olderDuplicate, manualDuplicate, distinct,
            geminiDuplicate, newest,
        )
        // Only eligible rows, one per fingerprint,
        // newest representative first.
        val batch = PodcastCategoryAiPolicy.selectBatch(all)
        assertEquals(
            listOf("aaaaaaaaaaa", "eeeeeeeeeee"),
            batch.map { it.id },
        )
        // The prompt therefore asks each title+show once.
        val prompt = PodcastCategoryAiPolicy.buildPrompt(
            batch.map { PodcastCategoryAiPolicy.itemFor(it) },
        )
        assertEquals(
            1, prompt.split(title).size - 1,
        )

        val (next, applied) = PodcastCategoryAiPolicy
            .applyResultsGuarded(
                all,
                PodcastCategoryAiPolicy.batchItems(batch),
                mapOf(
                    0 to PodcastCategory.ISP,
                    1 to PodcastCategory.NEWS,
                ),
            )
        val byId = next.associateBy { it.id }
        // Both eligible duplicates took the one answer.
        assertEquals(
            PodcastCategory.ISP, byId["aaaaaaaaaaa"]!!.category,
        )
        assertEquals(
            PodcastCategory.ISP, byId["bbbbbbbbbbb"]!!.category,
        )
        assertEquals(
            PodcastCategorySource.GEMINI,
            byId["bbbbbbbbbbb"]!!.categorySource,
        )
        // MANUAL and GEMINI duplicates never overwritten.
        assertEquals(
            PodcastCategory.NEWS, byId["ccccccccccc"]!!.category,
        )
        assertEquals(
            PodcastCategorySource.MANUAL,
            byId["ccccccccccc"]!!.categorySource,
        )
        assertEquals(
            PodcastCategory.BUSINESS,
            byId["ddddddddddd"]!!.category,
        )
        assertEquals(
            PodcastCategory.NEWS, byId["eeeeeeeeeee"]!!.category,
        )
        assertEquals(3, applied)
        assertEquals(all.size, next.size)
    }

    @Test
    fun `later duplicate takes answered twin category without a new call`() {
        val title = "Fiber router billing talk"
        val show = "Fiber Adda"
        val twin = episode(
            "aaaaaaaaaaa", title, show,
            category = PodcastCategory.ISP,
            source = PodcastCategorySource.GEMINI,
        )
        val later = episode(
            "bbbbbbbbbbb", title, show,
            category = PodcastCategory.OTHERS,
            source = PodcastCategorySource.LOCAL,
        )
        val refreshed = PodcastCategoryAiPolicy
            .refreshCategoryOnUpsert(
                before = null,
                after = later,
                allAfter = listOf(twin, later),
            )
        assertEquals(PodcastCategory.ISP, refreshed.category)
        assertEquals(
            PodcastCategorySource.GEMINI,
            refreshed.categorySource,
        )

        // A MANUAL later duplicate is never overwritten.
        val manualLater = later.copy(
            category = PodcastCategory.NEWS,
            categorySource = PodcastCategorySource.MANUAL,
        )
        assertEquals(
            manualLater,
            PodcastCategoryAiPolicy.refreshCategoryOnUpsert(
                before = null,
                after = manualLater,
                allAfter = listOf(twin, manualLater),
            ),
        )

        // A MANUAL twin never spreads: only a real
        // Gemini answer for this exact title+show does,
        // and one vote is below the inherit bar.
        val manualTwin = episode(
            "ccccccccccc", "Quiet walk", "Adda",
            category = PodcastCategory.ISP,
            source = PodcastCategorySource.MANUAL,
        )
        val quietLater = episode(
            "ddddddddddd", "Quiet walk", "Adda",
            category = PodcastCategory.OTHERS,
            source = PodcastCategorySource.LOCAL,
        )
        val quietRefreshed = PodcastCategoryAiPolicy
            .refreshCategoryOnUpsert(
                before = null,
                after = quietLater,
                allAfter = listOf(manualTwin, quietLater),
            )
        assertEquals(
            PodcastCategory.OTHERS, quietRefreshed.category,
        )
        assertEquals(
            PodcastCategorySource.LOCAL,
            quietRefreshed.categorySource,
        )

        // Blank title+show never matches a twin.
        val blankTwin = episode(
            "eeeeeeeeeee", "", "",
            category = PodcastCategory.ISP,
            source = PodcastCategorySource.GEMINI,
        )
        val blankLater = episode("fffffffffff", "", "")
        val blankRefreshed = PodcastCategoryAiPolicy
            .refreshCategoryOnUpsert(
                before = null,
                after = blankLater,
                allAfter = listOf(blankTwin, blankLater),
            )
        assertNull(blankRefreshed.category)
        assertEquals(
            PodcastCategorySource.NONE,
            blankRefreshed.categorySource,
        )
    }

    // ---- Core 3: gate recheck + daily cooldown ----

    @Test
    fun `auto gate failure keeps wifi and auto off apart`() {
        assertEquals(
            PodcastCategoryClassifyFailure.AUTO_OFF,
            PodcastCategoryAiPolicy.autoGateFailure(
                AiAutoNetworkDecision.OFF,
            ),
        )
        assertEquals(
            PodcastCategoryClassifyFailure.WAITING_WIFI,
            PodcastCategoryAiPolicy.autoGateFailure(
                AiAutoNetworkDecision.WAITING_WIFI,
            ),
        )
        assertNull(
            PodcastCategoryAiPolicy.autoGateFailure(
                AiAutoNetworkDecision.ALLOWED,
            ),
        )
        assertNull(
            PodcastCategoryAiPolicy.autoGateFailure(
                AiAutoNetworkDecision.MANUAL,
            ),
        )
    }

    @Test
    fun `classify loop rechecks gate before each batch without ledger failure`() {
        val source = sourceText(
            "com/offerpk/musicdownloader/download/" +
                "PodcastViewModel.kt",
        )
        val run = source.substringAfter(
            "private suspend fun runClassifyWithGemini(",
        ).substringBefore(
            "private fun maybeAutoClassifyWithGemini(",
        )
        // Gate check sits inside the batch loop, before
        // the Gemini call of that batch.
        val loopAt = run.indexOf("while (true)")
        val gateAt = run.indexOf("autoGateFailure(")
        val callAt = run.indexOf("categoryAiService.classify(")
        assertTrue(loopAt in 0 until gateAt)
        assertTrue(gateAt in 0 until callAt)
        // Closed gate: truthful status + timed recheck,
        // and the gate branch records no ledger failure.
        val gateBranch = run.substring(gateAt, callAt)
        assertTrue(gateBranch.contains("scheduleRecheck("))
        assertFalse(gateBranch.contains("ledgerAfterFailed"))
        assertFalse(gateBranch.contains("persistClassifyLedger"))
    }

    @Test
    fun `daily pick auto recheck rests after failure, manual bypasses`() {
        val cooldown =
            PodcastAiPolicy.DAILY_PICK_AUTO_RECHECK_COOLDOWN_MS
        assertTrue(cooldown in 15L * 60_000L..30L * 60_000L)
        val failedAt = 1_800_000_000_000L
        // No failure recorded: no rest.
        assertTrue(
            PodcastAiPolicy.dailyPickAutoRecheckAllowed(
                0L, failedAt, manual = false,
            ),
        )
        // Inside the rest: automatic rings wait.
        assertFalse(
            PodcastAiPolicy.dailyPickAutoRecheckAllowed(
                failedAt, failedAt + cooldown - 1L,
                manual = false,
            ),
        )
        // At the boundary the recheck may run again.
        assertTrue(
            PodcastAiPolicy.dailyPickAutoRecheckAllowed(
                failedAt, failedAt + cooldown,
                manual = false,
            ),
        )
        // The user's own tap always bypasses.
        assertTrue(
            PodcastAiPolicy.dailyPickAutoRecheckAllowed(
                failedAt, failedAt + 1L, manual = true,
            ),
        )
        // A clock before the failure proves nothing.
        assertFalse(
            PodcastAiPolicy.dailyPickAutoRecheckAllowed(
                failedAt, failedAt - 1L, manual = false,
            ),
        )
    }

    // ---- Core 4: offline only downloaded ----

    @Test
    fun `offline playable needs downloaded status safe name and present file`() {
        val present = setOf("podcast-aaaaaaaaaaa.m4a")
        fun playable(ep: PodcastEpisode) =
            PodcastEpisodePlanner.isOfflinePlayable(ep) {
                it in present
            }
        val downloaded = episode(
            "aaaaaaaaaaa",
            status = PodcastDownloadStatus.DOWNLOADED,
            fileName = "podcast-aaaaaaaaaaa.m4a",
        )
        assertTrue(playable(downloaded))
        // Merely listed / queued / failed: not offline.
        for (status in listOf(
            PodcastDownloadStatus.NOT_DOWNLOADED,
            PodcastDownloadStatus.QUEUED,
            PodcastDownloadStatus.DOWNLOADING,
            PodcastDownloadStatus.FAILED,
            PodcastDownloadStatus.WAITING_WIFI,
        )) {
            assertFalse(
                playable(downloaded.copy(status = status)),
            )
        }
        // Missing file, missing name, unsafe name.
        assertFalse(
            playable(
                downloaded.copy(
                    fileName = "podcast-bbbbbbbbbbb.m4a",
                ),
            ),
        )
        assertFalse(playable(downloaded.copy(fileName = null)))
        assertFalse(
            playable(
                downloaded.copy(
                    fileName = "../podcast-aaaaaaaaaaa.m4a",
                ),
            ),
        )
        assertFalse(
            playable(
                downloaded.copy(fileName = "song-aaaaaaaaaaa.m4a"),
            ),
        )
        assertEquals(
            listOf(downloaded),
            PodcastEpisodePlanner.offlinePlayableEpisodes(
                listOf(
                    episode("bbbbbbbbbbb"),
                    downloaded,
                    downloaded.copy(
                        id = "ccccccccccc",
                        fileName = "podcast-ccccccccccc.m4a",
                    ),
                ),
            ) { it in present },
        )
    }

    @Test
    fun `offline fallback pool is downloaded only and none means no pick`() {
        val profile = PodcastProfile(
            topics = emptyList(),
            channels = emptyList(),
            preferredMinutes = 60,
            listenedCount = 0,
            completedCount = 0,
            skippedCount = 0,
        )
        fun historyOf(ep: PodcastEpisode) = PodcastHistoryItem(
            id = ep.id,
            title = ep.title,
            channel = ep.show,
            durationMs = ep.durationMs,
            positionMs = 0L,
            played = false,
        )
        val listed = episode(
            "aaaaaaaaaaa", "Fiber router talk", "Fiber Adda",
        )
        val downloaded = episode(
            "bbbbbbbbbbb", "Business growth talk", "Biz Adda",
            status = PodcastDownloadStatus.DOWNLOADED,
            fileName = "podcast-bbbbbbbbbbb.m4a",
        )
        val present = setOf("podcast-bbbbbbbbbbb.m4a")
        val pool = PodcastEpisodePlanner
            .offlinePlayableEpisodes(
                listOf(listed, downloaded),
            ) { it in present }
            .map { historyOf(it) }
        val pick = PodcastAiPolicy.offlineFallback(
            pool, profile, emptySet(),
        )
        assertEquals("bbbbbbbbbbb", pick!!.id)
        // Nothing downloaded: pick is null, never the
        // listed episode dressed as offline.
        val emptyPool = PodcastEpisodePlanner
            .offlinePlayableEpisodes(listOf(listed)) {
                it in present
            }
            .map { historyOf(it) }
        assertNull(
            PodcastAiPolicy.offlineFallback(
                emptyPool, profile, emptySet(),
            ),
        )
    }

    @Test
    fun `offline downloaded flag survives json and legacy decodes false`() {
        val pick = PodcastRecommendation(
            videoId = "bbbbbbbbbbb",
            title = "Business growth talk",
            channel = "Biz Adda",
            durationSec = 3600L,
            thumbnailUrl = null,
            reason = "reason",
            fromGemini = false,
            day = "2026-12-29",
            offlineDownloaded = true,
        )
        val decoded = PodcastRecommendation.fromJson(
            JSONObject(pick.toJson().toString()),
        )
        assertEquals(pick, decoded)
        val legacy = JSONObject(pick.toJson().toString())
        legacy.remove("offlineDownloaded")
        assertFalse(
            PodcastRecommendation.fromJson(legacy)!!
                .offlineDownloaded,
        )
    }

    // ---- Core 5: folded search + blank truth ----

    @Test
    fun `podcast search folds harakaat arabic variants and roman alias`() {
        val urdu = episode(
            "aaaaaaaaaaa", "دِل محبت کی بات", "اسلامی کتاب",
        )
        // Harakaat in the title, plain query.
        assertTrue(
            PodcastCategoryPlanner.matchesSearch(urdu, "دل"),
        )
        assertTrue(
            PodcastCategoryPlanner.matchesSearch(
                urdu, "محبت دل",
            ),
        )
        // Arabic keyboard ي/ك against Urdu ی/ک.
        assertTrue(
            PodcastCategoryPlanner.matchesSearch(
                urdu, "اسلامي كتاب",
            ),
        )
        // Roman alias finds the Urdu-script title.
        assertTrue(
            PodcastCategoryPlanner.matchesSearch(
                urdu, "dil mohabbat",
            ),
        )
        val roman = episode(
            "bbbbbbbbbbb", "Dilbar Sessions", "Adda",
        )
        // Urdu alias query finds the Roman title, by
        // word prefix — Adil is not a dil match.
        assertTrue(
            PodcastCategoryPlanner.matchesSearch(roman, "دل"),
        )
        val adil = episode(
            "ccccccccccc", "Adil Sessions", "Adda",
        )
        assertFalse(
            PodcastCategoryPlanner.matchesSearch(adil, "dil"),
        )
        // Ordinary substring search still works, across
        // title and show, any order.
        val fiber = episode(
            "ddddddddddd", "Fiber router talk", "Shahdara Adda",
        )
        assertTrue(
            PodcastCategoryPlanner.matchesSearch(
                fiber, "adda rout",
            ),
        )
        assertFalse(
            PodcastCategoryPlanner.matchesSearch(
                fiber, "adda business",
            ),
        )
        // Blank / punctuation-only query matches all.
        assertTrue(
            PodcastCategoryPlanner.matchesSearch(fiber, "  "),
        )
        assertTrue(
            PodcastCategoryPlanner.matchesSearch(fiber, "!!!"),
        )
        // Folded form itself: variants and digits agree.
        assertEquals(
            PodcastCategoryPlanner.searchFold("اسلامی ۲۰۲۴"),
            PodcastCategoryPlanner.searchFold("اسلامي 2024"),
        )
    }

    @Test
    fun `blank unclassified stays in all but never in others chip or filter`() {
        val blank = episode("aaaaaaaaaaa", "", "")
        val others = episode(
            "bbbbbbbbbbb", "Quiet walk", "Adda",
        )
        val isp = episode(
            "ccccccccccc", "Fiber talk", "Adda",
            category = PodcastCategory.ISP,
            source = PodcastCategorySource.LOCAL,
        )
        val all = listOf(blank, others, isp)
        assertTrue(
            PodcastCategoryPlanner.isBlankUnclassified(blank),
        )
        val counts = PodcastCategoryPlanner.counts(all)
        assertEquals(1, counts[PodcastCategory.OTHERS])
        assertEquals(1, counts[PodcastCategory.ISP])
        assertEquals(2, counts.values.sum())
        // All chip keeps the blank row.
        assertEquals(
            listOf("aaaaaaaaaaa", "bbbbbbbbbbb", "ccccccccccc"),
            PodcastCategoryPlanner.filter(
                all, null, PodcastEpisodeFilter.ALL, "",
            ).map { it.id },
        )
        // Others chip does not claim it.
        assertEquals(
            listOf("bbbbbbbbbbb"),
            PodcastCategoryPlanner.filter(
                all, PodcastCategory.OTHERS,
                PodcastEpisodeFilter.ALL, "",
            ).map { it.id },
        )
        // A stored category on a blank row still counts
        // exactly as stored (the user's own pick).
        val manualBlank = blank.copy(
            category = PodcastCategory.OTHERS,
            categorySource = PodcastCategorySource.MANUAL,
        )
        assertFalse(
            PodcastCategoryPlanner
                .isBlankUnclassified(manualBlank),
        )
        assertEquals(
            2,
            PodcastCategoryPlanner.counts(
                listOf(manualBlank, others),
            )[PodcastCategory.OTHERS],
        )
        assertEquals(
            listOf("aaaaaaaaaaa", "bbbbbbbbbbb"),
            PodcastCategoryPlanner.filter(
                listOf(manualBlank, others),
                PodcastCategory.OTHERS,
                PodcastEpisodeFilter.ALL, "",
            ).map { it.id },
        )
    }

    // ---- Core 6: show-inherit evidence bar ----

    private fun vote(
        id: String,
        show: String,
        category: PodcastCategory,
        source: PodcastCategorySource,
    ) = episode(
        id, "Talk $id", show,
        category = category, source = source,
    )

    @Test
    fun `show inherit needs three votes and weighted majority margin`() {
        val show = "Fiber Adda"
        // One LOCAL vote never colours the show.
        assertNull(
            PodcastCategoryInherit.suggestedCategory(
                listOf(
                    vote(
                        "aaaaaaaaaaa", show,
                        PodcastCategory.ISP,
                        PodcastCategorySource.LOCAL,
                    ),
                ),
                show,
            ),
        )
        // Two MANUAL votes are still below three votes.
        assertNull(
            PodcastCategoryInherit.suggestedCategory(
                listOf(
                    vote(
                        "aaaaaaaaaaa", show,
                        PodcastCategory.ISP,
                        PodcastCategorySource.MANUAL,
                    ),
                    vote(
                        "bbbbbbbbbbb", show,
                        PodcastCategory.ISP,
                        PodcastCategorySource.MANUAL,
                    ),
                ),
                show,
            ),
        )
        // Three LOCAL votes with a majority margin.
        assertEquals(
            PodcastCategory.ISP,
            PodcastCategoryInherit.suggestedCategory(
                listOf(
                    vote(
                        "aaaaaaaaaaa", show,
                        PodcastCategory.ISP,
                        PodcastCategorySource.LOCAL,
                    ),
                    vote(
                        "bbbbbbbbbbb", show,
                        PodcastCategory.ISP,
                        PodcastCategorySource.LOCAL,
                    ),
                    vote(
                        "ccccccccccc", show,
                        PodcastCategory.NEWS,
                        PodcastCategorySource.LOCAL,
                    ),
                ),
                show,
            ),
        )
        // Tie and plurality suggest nothing.
        assertNull(
            PodcastCategoryInherit.suggestedCategory(
                listOf(
                    vote(
                        "aaaaaaaaaaa", show,
                        PodcastCategory.ISP,
                        PodcastCategorySource.LOCAL,
                    ),
                    vote(
                        "bbbbbbbbbbb", show,
                        PodcastCategory.ISP,
                        PodcastCategorySource.LOCAL,
                    ),
                    vote(
                        "ccccccccccc", show,
                        PodcastCategory.NEWS,
                        PodcastCategorySource.LOCAL,
                    ),
                    vote(
                        "ddddddddddd", show,
                        PodcastCategory.NEWS,
                        PodcastCategorySource.LOCAL,
                    ),
                ),
                show,
            ),
        )
        assertNull(
            PodcastCategoryInherit.suggestedCategory(
                listOf(
                    vote(
                        "aaaaaaaaaaa", show,
                        PodcastCategory.ISP,
                        PodcastCategorySource.LOCAL,
                    ),
                    vote(
                        "bbbbbbbbbbb", show,
                        PodcastCategory.ISP,
                        PodcastCategorySource.LOCAL,
                    ),
                    vote(
                        "ccccccccccc", show,
                        PodcastCategory.ISP,
                        PodcastCategorySource.LOCAL,
                    ),
                    vote(
                        "ddddddddddd", show,
                        PodcastCategory.NEWS,
                        PodcastCategorySource.LOCAL,
                    ),
                    vote(
                        "eeeeeeeeeee", show,
                        PodcastCategory.NEWS,
                        PodcastCategorySource.LOCAL,
                    ),
                    vote(
                        "fffffffffff", show,
                        PodcastCategory.MUSIC,
                        PodcastCategorySource.LOCAL,
                    ),
                    vote(
                        "ggggggggggg", show,
                        PodcastCategory.MUSIC,
                        PodcastCategorySource.LOCAL,
                    ),
                ),
                show,
            ),
        )
        // Heavy MANUAL/GEMINI votes outweigh light
        // LOCAL ones: 3 LOCAL ISP (3) vs 2 GEMINI
        // NEWS (4) suggests NEWS.
        assertEquals(
            PodcastCategory.NEWS,
            PodcastCategoryInherit.suggestedCategory(
                listOf(
                    vote(
                        "aaaaaaaaaaa", show,
                        PodcastCategory.ISP,
                        PodcastCategorySource.LOCAL,
                    ),
                    vote(
                        "bbbbbbbbbbb", show,
                        PodcastCategory.ISP,
                        PodcastCategorySource.LOCAL,
                    ),
                    vote(
                        "ccccccccccc", show,
                        PodcastCategory.ISP,
                        PodcastCategorySource.LOCAL,
                    ),
                    vote(
                        "ddddddddddd", show,
                        PodcastCategory.NEWS,
                        PodcastCategorySource.GEMINI,
                    ),
                    vote(
                        "eeeeeeeeeee", show,
                        PodcastCategory.NEWS,
                        PodcastCategorySource.GEMINI,
                    ),
                ),
                show,
            ),
        )
        // The v4.46 majority shape still suggests:
        // LOCAL + MANUAL ISP (3) vs GEMINI NEWS (2).
        assertEquals(
            PodcastCategory.ISP,
            PodcastCategoryInherit.suggestedCategory(
                listOf(
                    vote(
                        "aaaaaaaaaaa", show,
                        PodcastCategory.ISP,
                        PodcastCategorySource.LOCAL,
                    ),
                    vote(
                        "bbbbbbbbbbb", " fiber adda ",
                        PodcastCategory.ISP,
                        PodcastCategorySource.MANUAL,
                    ),
                    vote(
                        "ccccccccccc", show,
                        PodcastCategory.NEWS,
                        PodcastCategorySource.GEMINI,
                    ),
                ),
                show,
            ),
        )
    }

    @Test
    fun `show key folds punctuation case and arabic variants`() {
        assertEquals(
            PodcastCategoryInherit.showKey("Fiber Adda!"),
            PodcastCategoryInherit.showKey("fiber-adda"),
        )
        assertEquals(
            PodcastCategoryInherit.showKey("اسلامی کتاب"),
            PodcastCategoryInherit.showKey("اسلامي كتاب"),
        )
        // Votes under folded spellings are one show.
        val votes = listOf(
            vote(
                "aaaaaaaaaaa", "Fiber-Adda!",
                PodcastCategory.ISP,
                PodcastCategorySource.LOCAL,
            ),
            vote(
                "bbbbbbbbbbb", "FIBER ADDA",
                PodcastCategory.ISP,
                PodcastCategorySource.LOCAL,
            ),
            vote(
                "ccccccccccc", "fiber  adda",
                PodcastCategory.ISP,
                PodcastCategorySource.LOCAL,
            ),
        )
        assertEquals(
            PodcastCategory.ISP,
            PodcastCategoryInherit.suggestedCategory(
                votes, "Fiber Adda",
            ),
        )
        // A different show and a blank show suggest
        // nothing; self is excluded from its own votes.
        assertNull(
            PodcastCategoryInherit.suggestedCategory(
                votes, "Other Adda",
            ),
        )
        assertNull(
            PodcastCategoryInherit.suggestedCategory(
                votes, "  ",
            ),
        )
        assertNull(
            PodcastCategoryInherit.suggestedFor(
                votes[0], votes.take(1),
            ),
        )
    }
}
