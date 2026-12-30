package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiCategoryProfile
import com.offerpk.musicdownloader.ai.AiGeminiIdeasPolicy
import com.offerpk.musicdownloader.ai.AiSongsPolicy
import com.offerpk.musicdownloader.ai.AiTombstone
import com.offerpk.musicdownloader.ai.PodcastAiPolicy
import com.offerpk.musicdownloader.ai.PodcastCategoryAiPolicy
import com.offerpk.musicdownloader.ai.PodcastClassifyBatchItem
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.ContentCategoryClassifier
import com.offerpk.musicdownloader.download.BatchLinkIntake
import com.offerpk.musicdownloader.download.PodcastCategory
import com.offerpk.musicdownloader.download.PodcastCategoryInterest
import com.offerpk.musicdownloader.download.PodcastCategoryPlanner
import com.offerpk.musicdownloader.download.PodcastCategorySource
import com.offerpk.musicdownloader.download.PodcastEpisode
import com.offerpk.musicdownloader.download.PodcastInterestEntry
import com.offerpk.musicdownloader.download.PodcastInterestLedgerPolicy
import com.offerpk.musicdownloader.download.PodcastInterestLedgerState
import com.offerpk.musicdownloader.download.PodcastInterestQueueRanking
import com.offerpk.musicdownloader.download.PodcastInterestQuickSkip
import com.offerpk.musicdownloader.playback.RadioBrowser
import com.offerpk.musicdownloader.search.SearchResult
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.53 slice B asal gaps: Naat+Qawwali conflict
 * unknown -> Review (Core 5), Urdu tombstone
 * noise/variant (Core 6), podcast scrub-blank
 * classify guard (Core 7), radio heal all-mirrors
 * AnsweredEmpty (Core 8), skip-only signed podcast
 * interest (Enh 2), AI genre mood-gate (Extra).
 * No new strings, no version bump in this slice.
 */
class AsalGapsV453SliceBTest {

    private fun result(
        id: String,
        title: String,
        artist: String = "Unknown Singer",
        durationSec: Long = 600L,
    ) = SearchResult(id, title, artist, durationSec, null)

    private fun profile(
        category: ContentCategory,
        artists: List<Pair<String, Double>> = emptyList(),
        genres: List<Pair<String, Double>> = emptyList(),
        moods: List<Pair<String, Double>> = emptyList(),
        dislikedArtists: Set<String> = emptySet(),
        dislikedMoods: Set<String> = emptySet(),
    ) = AiCategoryProfile(
        category = category,
        weight = 1.0,
        artists = artists,
        genres = genres,
        moods = moods,
        dislikedArtists = dislikedArtists,
        dislikedMoods = dislikedMoods,
    )

    // ---- Core 5: Naat + Qawwali conflict ----

    @Test
    fun `conflicting strong evidence is unknown not qawwali`() {
        val conflict = "Naat Sharif Qawwali Mehfil"
        assertEquals(
            setOf(ContentCategory.NAAT, ContentCategory.QAWWALI),
            ContentCategoryClassifier.evidenceCategories(conflict),
        )
        assertTrue(
            ContentCategoryClassifier
                .hasConflictingStrongEvidence(conflict),
        )
        assertNull(
            ContentCategoryClassifier
                .classifyForAiUnambiguous(conflict),
        )
        // Conflict can arrive split across fields.
        assertNull(
            ContentCategoryClassifier.classifyForAiUnambiguous(
                "Mehfil",
                artist = "Owais Raza Qadri",
                tags = "qawwali",
            ),
        )
        // Urdu script conflict too.
        assertNull(
            ContentCategoryClassifier
                .classifyForAiUnambiguous("نعت قوالی"),
        )
        // Single strong kind and the rest behave as before.
        assertEquals(
            ContentCategory.NAAT,
            ContentCategoryClassifier
                .classifyForAiUnambiguous("Naat Sharif"),
        )
        assertEquals(
            ContentCategory.QAWWALI,
            ContentCategoryClassifier
                .classifyForAiUnambiguous("Qawwali Mehfil"),
        )
        assertEquals(
            ContentCategory.SONGS,
            ContentCategoryClassifier
                .classifyForAiUnambiguous("Punjabi Song"),
        )
        assertNull(
            ContentCategoryClassifier
                .classifyForAiUnambiguous("Dil Ki Baat"),
        )
        // Weak Naat words are not strong evidence.
        assertEquals(
            ContentCategory.NAAT,
            ContentCategoryClassifier
                .classifyForAiUnambiguous("Madina Madina"),
        )
        assertEquals(
            ContentCategory.QAWWALI,
            ContentCategoryClassifier
                .classifyForAiUnambiguous("Salam Qawwali"),
        )
        // Legacy classify() is untouched: Qawwali
        // first-wins and the Songs fallback stand.
        assertEquals(
            ContentCategory.QAWWALI,
            ContentCategoryClassifier.classify(conflict),
        )
        assertEquals(
            ContentCategory.SONGS,
            ContentCategoryClassifier.classify("Dil Ki Baat"),
        )
        // Batch hint already refused the same conflict.
        assertNull(BatchLinkIntake.hintCategory("Naat Qawwali"))
    }

    @Test
    fun `gate blocks conflict everywhere except manual pick`() {
        val title = "Naat Qawwali Mehfil"
        for (category in ContentCategory.entries) {
            assertEquals(
                AiGeminiIdeasPolicy.GateBlock.UNKNOWN_CATEGORY,
                AiGeminiIdeasPolicy.gateBlock(
                    title, "Singer", 600L, category,
                    emptyList(), emptySet(),
                ),
            )
            // A queued/index retry may not admit it either.
            assertEquals(
                AiGeminiIdeasPolicy.GateBlock.UNKNOWN_CATEGORY,
                AiGeminiIdeasPolicy.gateBlock(
                    title, "Singer", 600L, category,
                    emptyList(), emptySet(),
                    unknownAllowed = true,
                ),
            )
            // The user's own Review pick may.
            assertNull(
                AiGeminiIdeasPolicy.gateBlock(
                    title, "Singer", 600L, category,
                    emptyList(), emptySet(),
                    userChoseCategory = true,
                ),
            )
        }
        // Tombstone first, even over a manual pick.
        val stone = AiGeminiIdeasPolicy.tombstoneFor(
            title, "Singer", 600L, ContentCategory.QAWWALI,
        )
        assertEquals(
            AiGeminiIdeasPolicy.GateBlock.TOMBSTONE,
            AiGeminiIdeasPolicy.gateBlock(
                title, "Singer", 600L,
                ContentCategory.QAWWALI,
                listOf(stone), emptySet(),
                userChoseCategory = true,
            ),
        )
        // Mute first, even over a manual pick.
        val muted = setOf(
            AiGeminiIdeasPolicy.scopedSourceKey(
                "Singer", ContentCategory.NAAT,
            ),
        )
        assertEquals(
            AiGeminiIdeasPolicy.GateBlock.MUTED_SOURCE,
            AiGeminiIdeasPolicy.gateBlock(
                title, "Singer", 600L,
                ContentCategory.NAAT,
                emptyList(), muted,
                userChoseCategory = true,
            ),
        )
    }

    @Test
    fun `conflict goes to review on taste match only`() {
        val candidate = result(
            "conflict1",
            "Naat Qawwali Sad Mehfil",
            artist = "Liked Singer",
        )
        // Liked artist of the section: still Review,
        // never auto-filed (plain unknown would clear).
        for (category in listOf(
            ContentCategory.NAAT, ContentCategory.QAWWALI,
        )) {
            val review = AiGeminiIdeasPolicy.reviewCandidates(
                listOf(candidate),
                profile(
                    category,
                    artists = listOf("Liked Singer" to 10.0),
                ),
                emptySet(), emptyList(), emptySet(),
            )
            assertEquals(1, review.size)
            assertEquals(category, review.single().wantedCategory)
            assertTrue(review.single().unknownCategory)
        }
        // Mood-only taste match also holds it for Review.
        val moodReview = AiGeminiIdeasPolicy.reviewCandidates(
            listOf(
                result(
                    "conflict2",
                    "Naat Qawwali Sad Mehfil",
                    artist = "Stranger",
                ),
            ),
            profile(
                ContentCategory.QAWWALI,
                moods = listOf("sad" to 10.0),
            ),
            emptySet(), emptyList(), emptySet(),
        )
        assertEquals(1, moodReview.size)
        // No taste match: silently dropped, not Review.
        val noTaste = AiGeminiIdeasPolicy.reviewCandidates(
            listOf(
                result(
                    "conflict3",
                    "Naat Qawwali Mehfil",
                    artist = "Stranger",
                ),
            ),
            profile(
                ContentCategory.QAWWALI,
                artists = listOf("Someone Else" to 10.0),
                moods = listOf("romantic" to 10.0),
            ),
            emptySet(), emptyList(), emptySet(),
        )
        assertTrue(noTaste.isEmpty())
        // Contrast: plain unknown by a liked artist of
        // the section is not doubtful and not Review.
        val plain = AiGeminiIdeasPolicy.reviewCandidates(
            listOf(
                result(
                    "plain1", "Dil Ki Baat",
                    artist = "Liked Singer",
                ),
            ),
            profile(
                ContentCategory.QAWWALI,
                artists = listOf("Liked Singer" to 10.0),
            ),
            emptySet(), emptyList(), emptySet(),
        )
        assertTrue(plain.isEmpty())
        // Tombstoned conflict never reaches Review.
        val stone = AiGeminiIdeasPolicy.tombstoneFor(
            candidate.title, candidate.artist, 600L,
            ContentCategory.QAWWALI,
        )
        val blocked = AiGeminiIdeasPolicy.reviewCandidates(
            listOf(candidate),
            profile(
                ContentCategory.QAWWALI,
                artists = listOf("Liked Singer" to 10.0),
            ),
            emptySet(), listOf(stone), emptySet(),
        )
        assertTrue(blocked.isEmpty())
    }

    @Test
    fun `conflict never ranks even relaxed or liked`() {
        val liked = profile(
            ContentCategory.QAWWALI,
            artists = listOf("Liked Singer" to 10.0),
            moods = listOf("sad" to 10.0),
        )
        val conflict = result(
            "conflict1",
            "Naat Qawwali Sad Mehfil",
            artist = "Liked Singer",
        )
        assertTrue(
            AiSongsPolicy.rankCandidates(
                listOf(conflict), liked, emptySet(),
            ).isEmpty(),
        )
        assertTrue(
            AiSongsPolicy.rankCandidates(
                listOf(conflict), liked, emptySet(),
                relaxed = true,
            ).isEmpty(),
        )
        // Sanity: unambiguous Qawwali by the liked
        // artist still ranks.
        val clean = result(
            "clean1", "Qawwali Sad Mehfil",
            artist = "Liked Singer",
        )
        assertEquals(
            listOf("clean1"),
            AiSongsPolicy.rankCandidates(
                listOf(clean), liked, emptySet(),
            ).map { it.videoId },
        )
    }

    // ---- Core 6: Urdu tombstone noise / variant ----

    @Test
    fun `urdu dressing strips token exact`() {
        val base = AiGeminiIdeasPolicy.tombstoneTitleKey(
            "دل محبت", "Singer",
        )
        for (suffix in listOf(
            "لائیو", "ریمکس", "کور", "سلو", "ریورب",
            "آفیشل", "ویڈیو", "آڈیو", "گانا",
            "آفیشل ویڈیو", "سلو ریورب", "گانا لائیو",
            "لائیو آفیشل ویڈیو",
        )) {
            assertEquals(
                "suffix: $suffix",
                base,
                AiGeminiIdeasPolicy.tombstoneTitleKey(
                    "دل محبت $suffix", "Singer",
                ),
            )
        }
        // Fingerprint noise parity with Latin dressing.
        assertEquals(
            AiGeminiIdeasPolicy.normalizeKey("دل محبت"),
            AiGeminiIdeasPolicy.normalizeKey(
                "دل محبت آفیشل ویڈیو",
            ),
        )
        assertEquals(
            AiGeminiIdeasPolicy.normalizeKey("دل محبت"),
            AiGeminiIdeasPolicy.normalizeKey("دل محبت ریمکس"),
        )
        // Live/cover stay tombstone-only, like Latin.
        assertFalse(
            AiGeminiIdeasPolicy.normalizeKey("دل محبت") ==
                AiGeminiIdeasPolicy.normalizeKey("دل محبت لائیو"),
        )
        // Variant marks earn the window; dressing does not.
        for (word in listOf("لائیو", "ریمکس", "کور", "سلو", "ریورب")) {
            assertTrue(
                word,
                AiGeminiIdeasPolicy.hasTombstoneNoise(
                    "دل محبت $word",
                ),
            )
        }
        for (word in listOf("آفیشل", "ویڈیو", "آڈیو", "گانا")) {
            assertFalse(
                word,
                AiGeminiIdeasPolicy.hasTombstoneNoise(
                    "دل محبت $word",
                ),
            )
        }
        // Noise-only bucket, Urdu form.
        assertTrue(AiGeminiIdeasPolicy.isNoiseOnlyTitle("لائیو"))
        assertTrue(
            AiGeminiIdeasPolicy.isNoiseOnlyTitle("آفیشل ویڈیو"),
        )
        assertTrue(AiGeminiIdeasPolicy.isNoiseOnlyTitle("گانا"))
        assertTrue(
            AiGeminiIdeasPolicy.isNoiseOnlyTitle("گانا آفیشل"),
        )
        assertFalse(
            AiGeminiIdeasPolicy.isNoiseOnlyTitle("گانا دل"),
        )
        assertFalse(
            AiGeminiIdeasPolicy.isNoiseOnlyTitle("دل گانا"),
        )
    }

    @Test
    fun `urdu variant tombstone window and old keys`() {
        val stone = AiGeminiIdeasPolicy.tombstoneFor(
            "دل محبت", "Singer", 240L, ContentCategory.SONGS,
        )
        // Slowed/reverb re-upload at a shifted length.
        assertTrue(
            AiGeminiIdeasPolicy.tombstoneMatches(
                stone, "دل محبت سلو ریورب", "Singer",
                360L, ContentCategory.SONGS,
            ),
        )
        assertTrue(
            AiGeminiIdeasPolicy.tombstoneMatches(
                stone, "دل محبت لائیو", "Singer",
                300L, ContentCategory.SONGS,
            ),
        )
        // Plain re-upload at that length is a different
        // recording; dressing earns no window either.
        assertFalse(
            AiGeminiIdeasPolicy.tombstoneMatches(
                stone, "دل محبت", "Singer",
                360L, ContentCategory.SONGS,
            ),
        )
        assertFalse(
            AiGeminiIdeasPolicy.tombstoneMatches(
                stone, "دل محبت آفیشل ویڈیو", "Singer",
                360L, ContentCategory.SONGS,
            ),
        )
        assertTrue(
            AiGeminiIdeasPolicy.tombstoneMatches(
                stone, "دل محبت آفیشل ویڈیو", "Singer",
                241L, ContentCategory.SONGS,
            ),
        )
        // Old stored keys canonicalise the same way.
        val oldStone = AiTombstone(
            titleKey = "دل محبت لائیو آفیشل ویڈیو",
            artistKey = "singer",
            durationSec = 240L,
            category = ContentCategory.SONGS,
        )
        assertTrue(
            AiGeminiIdeasPolicy.tombstoneMatches(
                oldStone, "دل محبت", "Singer",
                240L, ContentCategory.SONGS,
            ),
        )
        val oldGaana = AiTombstone(
            titleKey = "دل محبت گانا",
            artistKey = "singer",
            durationSec = 240L,
            category = ContentCategory.SONGS,
        )
        assertTrue(
            AiGeminiIdeasPolicy.tombstoneMatches(
                oldGaana, "دل محبت", "Singer",
                240L, ContentCategory.SONGS,
            ),
        )
        // Owned variant duplicate, Urdu form.
        assertTrue(
            AiGeminiIdeasPolicy.sameOwnedVariant(
                "دل محبت", "Singer", 240L,
                "دل محبت لائیو", "Singer", 300L,
            ),
        )
    }

    @Test
    fun `urdu noise never overblocks`() {
        val stone = AiGeminiIdeasPolicy.tombstoneFor(
            "دل محبت", "Singer", 240L, ContentCategory.SONGS,
        )
        // Different song, same artist, same dressing.
        assertFalse(
            AiGeminiIdeasPolicy.tombstoneMatches(
                stone, "محبت لائیو", "Singer",
                240L, ContentCategory.SONGS,
            ),
        )
        assertFalse(
            AiGeminiIdeasPolicy.sameOwnedVariant(
                "دل محبت", "Singer", 240L,
                "محبت لائیو", "Singer", 240L,
            ),
        )
        // Leading / mid-title گانا is a real word.
        assertFalse(
            AiGeminiIdeasPolicy.tombstoneMatches(
                stone, "گانا دل محبت", "Singer",
                240L, ContentCategory.SONGS,
            ),
        )
        assertFalse(
            AiGeminiIdeasPolicy.tombstoneMatches(
                stone, "دل گانا محبت", "Singer",
                240L, ContentCategory.SONGS,
            ),
        )
        // Substring never strips: کورس is not کور.
        assertFalse(
            AiGeminiIdeasPolicy.tombstoneMatches(
                stone, "دل محبت کورس", "Singer",
                240L, ContentCategory.SONGS,
            ),
        )
        assertFalse(
            AiGeminiIdeasPolicy.hasTombstoneNoise("دل کورس"),
        )
        assertFalse(
            AiGeminiIdeasPolicy.isNoiseOnlyTitle("کورس"),
        )
    }

    // ---- Core 7: podcast scrub-blank ----

    private fun episode(
        id: String,
        title: String,
        show: String,
        source: PodcastCategorySource =
            PodcastCategorySource.NONE,
        category: PodcastCategory? = null,
        addedAtMs: Long = 0L,
    ) = PodcastEpisode(
        id = id,
        url = "https://www.youtube.com/watch?v=$id",
        title = title,
        show = show,
        durationMs = 3_600_000L,
        addedAtMs = addedAtMs,
        category = category,
        categorySource = source,
    )

    @Test
    fun `scrub blank both fields never eligible`() {
        val blanks = listOf(
            episode(
                "b1", "https://example.com/x",
                "0300 1234567",
            ),
            episode(
                "b2", "user@example.com", "www.example.com",
            ),
            episode(
                "b3", "0300 1234567", "https://example.com",
                source = PodcastCategorySource.LOCAL,
            ),
        )
        for (blank in blanks) {
            val item = PodcastCategoryAiPolicy.itemFor(blank)
            assertEquals("", item.title)
            assertEquals("", item.show)
            assertFalse(
                PodcastCategoryAiPolicy
                    .hasClassifiableText(blank),
            )
            assertFalse(
                PodcastCategoryAiPolicy.isEligible(blank),
            )
        }
        val normal = episode("n1", "Fiber Talk", "ISP Show")
        assertEquals(
            listOf("n1"),
            PodcastCategoryAiPolicy
                .selectBatch(blanks + normal)
                .map { it.id },
        )
        // Only scrub-blank rows: no batch, so no Gemini
        // call and no ledger row can follow; the manual
        // tap's eligible count is zero (NothingLeft).
        assertTrue(
            PodcastCategoryAiPolicy.selectBatch(blanks)
                .isEmpty(),
        )
        // One surviving field classifies normally.
        val titleGone = episode(
            "s1", "https://example.com/x", "Fiber Talk",
        )
        assertTrue(PodcastCategoryAiPolicy.isEligible(titleGone))
        assertEquals(
            "Fiber Talk",
            PodcastCategoryAiPolicy.itemFor(titleGone).show,
        )
        val showGone = episode(
            "s2", "Router Talk", "0300 1234567",
        )
        assertTrue(PodcastCategoryAiPolicy.isEligible(showGone))
        // MANUAL / GEMINI stay ineligible as before.
        assertFalse(
            PodcastCategoryAiPolicy.isEligible(
                normal.copy(
                    categorySource =
                    PodcastCategorySource.MANUAL,
                ),
            ),
        )
        assertFalse(
            PodcastCategoryAiPolicy.isEligible(
                normal.copy(
                    categorySource =
                    PodcastCategorySource.GEMINI,
                ),
            ),
        )
    }

    @Test
    fun `blank fingerprint answer never spreads`() {
        val blank1 = episode(
            "b1", "https://example.com/x", "0300 1234567",
        )
        val blank2 = episode(
            "b2", "user@example.com", "www.example.com",
        )
        val normal = episode("n1", "Fiber Talk", "ISP Show")
        val batch = listOf(
            PodcastClassifyBatchItem(
                "b1",
                PodcastCategoryAiPolicy.fingerprint("", ""),
            ),
            PodcastClassifyBatchItem(
                "n1",
                PodcastCategoryAiPolicy.fingerprintOf(normal),
            ),
        )
        val (next, applied) = PodcastCategoryAiPolicy
            .applyResultsGuarded(
                listOf(blank1, blank2, normal),
                batch,
                mapOf(
                    0 to PodcastCategory.NEWS,
                    1 to PodcastCategory.ISP,
                ),
            )
        assertEquals(1, applied)
        assertNull(next[0].category)
        assertNull(next[1].category)
        assertEquals(PodcastCategory.ISP, next[2].category)
        assertEquals(
            PodcastCategorySource.GEMINI,
            next[2].categorySource,
        )
        // A GEMINI scrub-blank twin does not spread on
        // upsert either.
        val twin = blank1.copy(
            category = PodcastCategory.NEWS,
            categorySource = PodcastCategorySource.GEMINI,
        )
        val refreshed = PodcastCategoryAiPolicy
            .refreshCategoryOnUpsert(
                null, blank2, listOf(twin, blank2),
            )
        assertNull(refreshed.category)
        assertEquals(
            PodcastCategorySource.NONE,
            refreshed.categorySource,
        )
        // Sanity: a real twin still spreads.
        val realTwin = normal.copy(
            id = "n0",
            category = PodcastCategory.ISP,
            categorySource = PodcastCategorySource.GEMINI,
        )
        val realRefreshed = PodcastCategoryAiPolicy
            .refreshCategoryOnUpsert(
                null, normal, listOf(realTwin, normal),
            )
        assertEquals(PodcastCategory.ISP, realRefreshed.category)
        assertEquals(
            PodcastCategorySource.GEMINI,
            realRefreshed.categorySource,
        )
    }

    // ---- Core 8: radio heal all-mirrors ----

    private fun healOutcome(
        vararg answers: () -> String,
    ): RadioBrowser.HealFetchOutcome {
        val byHost = mapOf(
            "de1" to answers.getOrElse(0) { { "[]" } },
            "nl1" to answers.getOrElse(1) { { "[]" } },
            "de2" to answers.getOrElse(2) { { "[]" } },
        )
        return RadioBrowser.fetchByUuidOutcome(
            "dead-uuid",
            transport = { url ->
                byHost.entries
                    .first { url.contains(it.key) }
                    .value()
            },
        )
    }

    @Test
    fun `answered empty only when every mirror answers`() {
        assertEquals(
            RadioBrowser.HealFetchOutcome.AnsweredEmpty,
            healOutcome({ "[]" }, { "[]" }, { "[]" }),
        )
        // One failure anywhere: no burn.
        assertEquals(
            RadioBrowser.HealFetchOutcome.TransportFailure,
            healOutcome(
                { "[]" },
                { throw IOException("offline") },
                { "[]" },
            ),
        )
        assertEquals(
            RadioBrowser.HealFetchOutcome.TransportFailure,
            healOutcome(
                { throw IOException("offline") },
                { "[]" }, { "[]" },
            ),
        )
        assertEquals(
            RadioBrowser.HealFetchOutcome.TransportFailure,
            healOutcome({ "[]" }, { "not json" }, { "[]" }),
        )
        assertEquals(
            RadioBrowser.HealFetchOutcome.TransportFailure,
            healOutcome(
                { throw IOException("offline") },
                { throw IOException("offline") },
                { throw IOException("offline") },
            ),
        )
        assertEquals(
            RadioBrowser.HealFetchOutcome.TransportFailure,
            healOutcome({ "x" }, { "y" }, { "z" }),
        )
        // Parsed rows for OTHER uuids still answered empty.
        val other =
            """[{"stationuuid":"other","name":"S",""" +
                """"url":"https://example.com/live"}]"""
        assertEquals(
            RadioBrowser.HealFetchOutcome.AnsweredEmpty,
            healOutcome({ other }, { other }, { other }),
        )
    }

    @Test
    fun `found returns at once and deadline failure no burn`() {
        val foundBody =
            """[{"stationuuid":"dead-uuid","name":"S",""" +
                """"url":"https://example.com/live"}]"""
        // Found on the last mirror after empty + failure.
        val found = healOutcome(
            { "[]" },
            { throw IOException("offline") },
            { foundBody },
        )
        assertTrue(found is RadioBrowser.HealFetchOutcome.Found)
        // Found on the first mirror: later mirrors unasked.
        var calls = 0
        val immediate = RadioBrowser.fetchByUuidOutcome(
            "dead-uuid",
            transport = { calls++; foundBody },
        )
        assertTrue(
            immediate is RadioBrowser.HealFetchOutcome.Found,
        )
        assertEquals(1, calls)
        // Deadline after one empty answer: the unasked
        // mirrors might know it — TransportFailure.
        var now = 0L
        var deadlineCalls = 0
        val deadline = RadioBrowser.fetchByUuidOutcome(
            "dead-uuid",
            deadlineMs = 15_000L,
            nowMs = { now },
            transport = {
                deadlineCalls++
                now += 20_000L
                "[]"
            },
        )
        assertEquals(
            RadioBrowser.HealFetchOutcome.TransportFailure,
            deadline,
        )
        assertEquals(1, deadlineCalls)
        // Deadline already spent: nothing asked, no burn.
        var zeroCalls = 0
        assertEquals(
            RadioBrowser.HealFetchOutcome.TransportFailure,
            RadioBrowser.fetchByUuidOutcome(
                "dead-uuid",
                deadlineMs = 0L,
                transport = { zeroCalls++; "[]" },
            ),
        )
        assertEquals(0, zeroCalls)
        // Invalid uuid rule unchanged: burns, unasked.
        var invalidCalls = 0
        assertEquals(
            RadioBrowser.HealFetchOutcome.AnsweredEmpty,
            RadioBrowser.fetchByUuidOutcome(
                "bad uuid",
                transport = { invalidCalls++; "[]" },
            ),
        )
        assertEquals(0, invalidCalls)
    }

    // ---- Enh 2: skip-only signed interest ----

    private val now = 1_800_000_000_000L

    private fun skip(
        id: String,
        category: PodcastCategory,
        atMs: Long = now,
    ) = PodcastInterestQuickSkip(id, category, 10_000L, atMs)

    @Test
    fun `skip only category signed bounded negative`() {
        var state = PodcastInterestLedgerState()
        state = PodcastInterestLedgerPolicy.recordQuickSkip(
            state, skip("ep1", PodcastCategory.ISP),
        )
        var weights = PodcastInterestLedgerPolicy.weights(
            state, null, now,
        )
        assertEquals(
            -2.0, weights[PodcastCategory.ISP] ?: 0.0, 0.001,
        )
        // Repeated skips of one episode cap, then the
        // category bound holds however many episodes.
        repeat(20) {
            state = PodcastInterestLedgerPolicy
                .recordQuickSkip(
                    state, skip("ep1", PodcastCategory.ISP),
                )
        }
        repeat(20) { i ->
            state = PodcastInterestLedgerPolicy
                .recordQuickSkip(
                    state,
                    skip("epx$i", PodcastCategory.ISP),
                )
        }
        weights = PodcastInterestLedgerPolicy.weights(
            state, null, now,
        )
        assertEquals(
            -PodcastInterestLedgerPolicy
                .MAX_NEGATIVE_CATEGORY_MINUTES,
            weights[PodcastCategory.ISP] ?: 0.0,
            0.001,
        )
        // Heard category keeps its positive floor.
        val heard = PodcastInterestLedgerState(
            entries = mapOf(
                "ep1" to PodcastInterestEntry(
                    episodeId = "ep1",
                    category = PodcastCategory.ISP,
                    accruedMs = 600_000L,
                    penaltyMs = 600_000L,
                    lastListenedAtMs = now,
                    lastSkipAtMs = now,
                ),
            ),
        )
        assertEquals(
            PodcastInterestLedgerPolicy.MIN_CATEGORY_MINUTES,
            PodcastInterestLedgerPolicy.weights(
                heard, null, now,
            )[PodcastCategory.ISP] ?: -1.0,
            0.0001,
        )
        // Old skips decay towards zero, still negative.
        val old = PodcastInterestLedgerState(
            entries = mapOf(
                "ep1" to PodcastInterestEntry(
                    episodeId = "ep1",
                    category = PodcastCategory.ISP,
                    penaltyMs = 600_000L,
                    lastSkipAtMs = now - 365L * 86_400_000L,
                ),
            ),
        )
        val oldWeight = PodcastInterestLedgerPolicy.weights(
            old, null, now,
        )[PodcastCategory.ISP] ?: 0.0
        assertTrue(oldWeight < 0.0)
        assertTrue(
            oldWeight >
                -PodcastInterestLedgerPolicy
                    .MAX_NEGATIVE_CATEGORY_MINUTES,
        )
    }

    @Test
    fun `display clamps negative percent sum stays 100`() {
        val weights = mapOf(
            PodcastCategory.ISP to -10.0,
            PodcastCategory.BUSINESS to 30.0,
            PodcastCategory.NEWS to 10.0,
        )
        val percents = PodcastCategoryInterest.percents(weights)
        assertEquals(0, percents[PodcastCategory.ISP])
        assertEquals(75, percents[PodcastCategory.BUSINESS])
        assertEquals(25, percents[PodcastCategory.NEWS])
        assertEquals(100, percents.values.sum())
        assertEquals(
            PodcastCategory.BUSINESS,
            PodcastCategoryInterest.topCategory(weights),
        )
        // Negative-only: truthful empty display.
        val onlyNegative = mapOf(
            PodcastCategory.ISP to -10.0,
        )
        assertTrue(
            PodcastCategoryInterest.percents(onlyNegative)
                .values.all { it == 0 },
        )
        assertNull(
            PodcastCategoryInterest.topCategory(onlyNegative),
        )
    }

    @Test
    fun `skip only sinks in ranking age can still win`() {
        val weights = mapOf(
            PodcastCategory.ISP to -10.0,
            PodcastCategory.BUSINESS to 100.0,
            PodcastCategory.NEWS to 0.0,
        )
        // Rank boost: negative below unknown below heard.
        assertTrue(
            PodcastCategoryInterest.rankBoost(
                PodcastCategory.ISP, weights,
            ) < 0.0,
        )
        assertEquals(
            0.0,
            PodcastCategoryInterest.rankBoost(
                PodcastCategory.NEWS, weights,
            ),
            0.0001,
        )
        assertTrue(
            PodcastCategoryInterest.rankBoost(
                PodcastCategory.BUSINESS, weights,
            ) > 0.0,
        )
        // Bounded even for a hand-built huge negative.
        assertEquals(
            -PodcastCategoryInterest.MAX_NEGATIVE_RANK_BOOST,
            PodcastCategoryInterest.rankBoost(
                PodcastCategory.ISP,
                mapOf(PodcastCategory.ISP to -1_000.0),
            ),
            0.0001,
        )
        // All-list order: heard, unknown, skip-only.
        val episodes = listOf(
            episode(
                "e1", "Fiber", "Show",
                category = PodcastCategory.ISP,
            ),
            episode(
                "e2", "News", "Show",
                category = PodcastCategory.NEWS,
            ),
            episode(
                "e3", "Biz", "Show",
                category = PodcastCategory.BUSINESS,
            ),
        )
        assertEquals(
            listOf("e3", "e2", "e1"),
            PodcastCategoryPlanner
                .rankedByInterest(episodes, weights)
                .map { it.id },
        )
        // Queue: fresh skip-only sinks below fresh
        // unknown, but a long-waiting skip-only episode
        // beats a fresh top-interest one (anti-starve).
        val freshSkip = episode(
            "q1", "Fiber", "Show",
            category = PodcastCategory.ISP,
            addedAtMs = now,
        )
        val freshUnknown = episode(
            "q2", "News", "Show",
            category = PodcastCategory.NEWS,
            addedAtMs = now,
        )
        val freshTop = episode(
            "q3", "Biz", "Show",
            category = PodcastCategory.BUSINESS,
            addedAtMs = now,
        )
        val oldSkip = freshSkip.copy(
            id = "q4",
            addedAtMs = now - 180L * 86_400_000L,
        )
        assertTrue(
            PodcastInterestQueueRanking.score(
                freshSkip, weights, now,
            ) < PodcastInterestQueueRanking.score(
                freshUnknown, weights, now,
            ),
        )
        assertTrue(
            PodcastInterestQueueRanking.score(
                oldSkip, weights, now,
            ) > PodcastInterestQueueRanking.score(
                freshTop, weights, now,
            ),
        )
        // Daily-pick bonus sinks the same way, bounded,
        // even with no positive field at all.
        assertEquals(
            -PodcastAiPolicy.INTEREST_RANK_SINK,
            PodcastAiPolicy.interestBonus(
                PodcastCategory.ISP, weights,
            ),
            0.0001,
        )
        assertEquals(
            0.0,
            PodcastAiPolicy.interestBonus(
                PodcastCategory.NEWS, weights,
            ),
            0.0001,
        )
        assertTrue(
            PodcastAiPolicy.interestBonus(
                PodcastCategory.ISP,
                mapOf(PodcastCategory.ISP to -4.0),
            ) < 0.0,
        )
        // Profile keeps the negative locally; the Gemini
        // summary never carries it (phone-only).
        val profile = PodcastAiPolicy.buildProfile(
            emptyList(), emptyList(), emptyList(),
            categoryInterestWeights = weights,
        )
        assertEquals(
            -10.0,
            profile.categoryInterest[PodcastCategory.ISP]
                ?: 0.0,
            0.0001,
        )
        assertFalse(profile.summaryForGemini().contains("ISP"))
        assertFalse(profile.summaryForGemini().contains("-10"))
        assertNull(
            PodcastAiPolicy.topInterestCategory(
                mapOf(PodcastCategory.ISP to -10.0),
            ),
        )
    }

    @Test
    fun `reset clears skip only negative`() {
        var state = PodcastInterestLedgerPolicy.recordQuickSkip(
            PodcastInterestLedgerState(),
            skip("ep1", PodcastCategory.ISP),
        )
        assertTrue(
            (PodcastInterestLedgerPolicy.weights(
                state, null, now,
            )[PodcastCategory.ISP] ?: 0.0) < 0.0,
        )
        state = PodcastInterestLedgerPolicy.reset(
            state, now + 1_000L,
        )
        assertTrue(
            PodcastInterestLedgerPolicy.weights(
                state, null, now + 2_000L,
            ).values.all { it == 0.0 },
        )
        // A skip after the reset counts again.
        state = PodcastInterestLedgerPolicy.recordQuickSkip(
            state,
            skip("ep1", PodcastCategory.ISP, now + 3_000L),
        )
        assertEquals(
            -2.0,
            PodcastInterestLedgerPolicy.weights(
                state, null, now + 4_000L,
            )[PodcastCategory.ISP] ?: 0.0,
            0.001,
        )
    }

    // ---- Extra: genre mood gate ----

    @Test
    fun `genre admits explicit correct category only`() {
        val strong = profile(
            ContentCategory.SONGS,
            genres = listOf("folk" to 5.0),
            moods = listOf("sad" to 10.0),
        )
        // Explicit Songs + genre, no artist/mood/word:
        // admitted by the genre the score already used.
        assertEquals(
            listOf("g1"),
            AiSongsPolicy.rankCandidates(
                listOf(result("g1", "Folk Song Dil")),
                strong, emptySet(),
            ).map { it.videoId },
        )
        // Explicit Songs without genre/mood: still a guess.
        assertTrue(
            AiSongsPolicy.rankCandidates(
                listOf(result("g2", "Hindi Song Dil")),
                strong, emptySet(),
            ).isEmpty(),
        )
        // Unknown + genre: never admitted by genre.
        assertTrue(
            AiSongsPolicy.rankCandidates(
                listOf(result("g3", "Folk Dil")),
                strong, emptySet(),
            ).isEmpty(),
        )
        assertTrue(
            AiSongsPolicy.rankCandidates(
                listOf(result("g3", "Folk Dil")),
                strong, emptySet(), relaxed = true,
            ).isEmpty(),
        )
        // Wrong explicit category + genre: never mixes.
        assertTrue(
            AiSongsPolicy.rankCandidates(
                listOf(result("g4", "Folk Naat")),
                strong, emptySet(),
            ).isEmpty(),
        )
        // Token-exact: pop does not match popular.
        val pop = profile(
            ContentCategory.SONGS,
            genres = listOf("pop" to 5.0),
            moods = listOf("sad" to 10.0),
        )
        assertTrue(
            AiSongsPolicy.rankCandidates(
                listOf(result("g5", "Popular Song Dil")),
                pop, emptySet(),
            ).isEmpty(),
        )
        assertEquals(
            listOf("g6"),
            AiSongsPolicy.rankCandidates(
                listOf(result("g6", "Pop Song Dil")),
                pop, emptySet(),
            ).map { it.videoId },
        )
    }

    @Test
    fun `genre never overrides disliked veto`() {
        val dislikedArtist = profile(
            ContentCategory.SONGS,
            genres = listOf("folk" to 5.0),
            moods = listOf("sad" to 10.0),
            dislikedArtists = setOf("Blocked Singer"),
        )
        assertTrue(
            AiSongsPolicy.rankCandidates(
                listOf(
                    result(
                        "v1", "Folk Song Dil",
                        artist = "Blocked Singer",
                    ),
                ),
                dislikedArtist, emptySet(),
            ).isEmpty(),
        )
        val dislikedMood = profile(
            ContentCategory.SONGS,
            artists = listOf("Liked Singer" to 10.0),
            genres = listOf("folk" to 5.0),
            moods = listOf("sad" to 1.0),
            dislikedMoods = setOf("sad"),
        )
        assertTrue(
            AiSongsPolicy.rankCandidates(
                listOf(result("v2", "Folk Song Sad")),
                dislikedMood, emptySet(),
            ).isEmpty(),
        )
        // Score and gate share the helper: of two
        // mood-matching explicit songs, the genre one
        // ranks first.
        val strong = profile(
            ContentCategory.SONGS,
            genres = listOf("folk" to 5.0),
            moods = listOf("sad" to 10.0),
        )
        val ranked = AiSongsPolicy.rankCandidates(
            listOf(
                result("s2", "Hindi Song Sad Bbb"),
                result("s1", "Folk Song Sad Aaa"),
            ),
            strong, emptySet(),
        )
        assertEquals(
            listOf("s1", "s2"), ranked.map { it.videoId },
        )
    }
}
