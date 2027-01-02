package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.ui.QueueCardIdentity
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.57 slice B: Held/Waiting card title.
 *
 * A known Search title rides the waiting state,
 * [WaitingJobs.Job] and the held/pending line as
 * optional display state. Old lines decode with no
 * label (card falls back to the URL, a name is
 * never guessed), the label is capped strictly,
 * and it is never part of a job's identity.
 */
class HeldJobLabelV457SliceBTest {

    private val url =
        "https://www.youtube.com/watch?v=abc123XYZ09"

    // ---- Old lines: decode, no label, URL fallback ----

    @Test
    fun oldHeldLinesDecodeWithNoLabelAndUrlFallback() {
        val lines = listOf(
            // Legacy owner|url.
            "youtube|$url",
            // Plain owner|CATEGORY|url.
            "youtube|SONGS|$url",
            // v4 held reason line.
            "v4|youtube|NAAT|yt:mp3_320|0|0|WIFI|" +
                "1700000000000|$url",
            // v7 retry line.
            "v7|youtube|QAWWALI|yt:m4a_best|0|0|" +
                "SCHEDULE|1700000000000|0|||0|0|0|$url",
        )
        for (line in lines) {
            val jobs = DownloadQueueUx.decodePending(line)
            assertEquals(line, 1, jobs.size)
            assertNull(line, jobs[0].heldLabel)
            // Card title falls back to the URL itself.
            assertEquals(
                url,
                HeldJobLabel.displayTitle(
                    jobs[0].heldLabel, jobs[0].url,
                ),
            )
        }
    }

    @Test
    fun unlabeledJobKeepsItsExactOlderLine() {
        // No label = byte-identical pre-v4.57 line,
        // so a downgrade / older reader loses nothing.
        val plain = DownloadQueueUx.PendingJob(
            "youtube", url, ContentCategory.SONGS,
        )
        assertEquals(
            "youtube|SONGS|$url",
            DownloadQueueUx.encodeHeld(listOf(plain)),
        )
        val held = plain.copy(
            heldGate = DownloadQueueUx.HeldGate.WIFI,
            heldAtMs = 1700000000000L,
            options = "yt:mp3_320",
        )
        assertEquals(
            "v4|youtube|SONGS|yt:mp3_320|0|0|WIFI|" +
                "1700000000000|$url",
            DownloadQueueUx.encodeHeld(listOf(held)),
        )
    }

    // ---- New line: round-trip, every flag kept ----

    @Test
    fun newHeldLineRoundTripsLabelAndEveryFlag() {
        // Pipe, newline and Urdu in the title ride
        // inside the encoded field exactly (cleaned
        // whitespace aside); nothing is guessed.
        val job = DownloadQueueUx.PendingJob(
            owner = "youtube",
            url = url,
            category = ContentCategory.NAAT,
            options = "yt:mp3_320",
            gateOverride = true,
            gateOverrideAtMs = 1700000001000L,
            heldGate = DownloadQueueUx.HeldGate.BUDGET,
            heldAtMs = 1700000000000L,
            wifiOnly = true,
            aiOrigin = AiJobOrigin.of(
                "abc123XYZ09", ContentCategory.NAAT,
            ),
            manualAsk = true,
            retryAtMs = 1700003600000L,
            retryCount = 2,
            heldLabel = "  نعت | خاص\nدوسری   سطر  ",
        )
        val encoded =
            DownloadQueueUx.encodeHeld(listOf(job))
        assertTrue(encoded, encoded.startsWith("v8|"))
        assertEquals(1, encoded.lines().size)
        val decoded =
            DownloadQueueUx.decodePending(encoded).single()
        assertEquals("نعت | خاص دوسری سطر", decoded.heldLabel)
        assertEquals(job.owner, decoded.owner)
        assertEquals(job.url, decoded.url)
        assertEquals(job.category, decoded.category)
        assertEquals(job.options, decoded.options)
        assertEquals(job.gateOverride, decoded.gateOverride)
        assertEquals(
            job.gateOverrideAtMs, decoded.gateOverrideAtMs,
        )
        assertEquals(job.heldGate, decoded.heldGate)
        assertEquals(job.heldAtMs, decoded.heldAtMs)
        assertEquals(job.wifiOnly, decoded.wifiOnly)
        assertEquals(job.aiOrigin, decoded.aiOrigin)
        assertEquals(job.manualAsk, decoded.manualAsk)
        assertEquals(job.retryAtMs, decoded.retryAtMs)
        assertEquals(job.retryCount, decoded.retryCount)
        // Re-encode is stable.
        assertEquals(
            encoded,
            DownloadQueueUx.encodeHeld(listOf(decoded)),
        )
    }

    @Test
    fun corruptLabelFieldLosesLabelNeverTheJob() {
        val good = DownloadQueueUx.encodeHeld(
            listOf(
                DownloadQueueUx.PendingJob(
                    "youtube", url, ContentCategory.SONGS,
                    heldLabel = "Known Title",
                ),
            ),
        )
        val parts = good.split("|").toMutableList()
        // Not Base64 at all.
        parts[14] = "!!!not-base64!!!"
        val decoded = DownloadQueueUx
            .decodePending(parts.joinToString("|"))
        assertEquals(1, decoded.size)
        assertNull(decoded[0].heldLabel)
        assertEquals(url, decoded[0].url)
        assertEquals(
            ContentCategory.SONGS, decoded[0].category,
        )
        // Oversized field: same rule.
        parts[14] = "A".repeat(
            HeldJobLabel.MAX_ENCODED_CHARS + 1,
        )
        val oversized = DownloadQueueUx
            .decodePending(parts.joinToString("|"))
        assertEquals(1, oversized.size)
        assertNull(oversized[0].heldLabel)
    }

    // ---- Strict cap + cleaning ----

    @Test
    fun labelCapIsStrictCodePoints() {
        val long = "a".repeat(500)
        val clean = HeldJobLabel.clean(long)!!
        assertEquals(HeldJobLabel.MAX_CHARS, clean.length)
        // Surrogate pairs count once and never split.
        val emoji = "🎵".repeat(200)
        val cleanEmoji = HeldJobLabel.clean(emoji)!!
        assertEquals(
            HeldJobLabel.MAX_CHARS,
            cleanEmoji.codePointCount(0, cleanEmoji.length),
        )
        assertEquals(
            HeldJobLabel.MAX_CHARS * 2, cleanEmoji.length,
        )
        // Encode/decode keeps the cap too.
        val decoded = DownloadQueueUx.decodePending(
            DownloadQueueUx.encodeHeld(
                listOf(
                    DownloadQueueUx.PendingJob(
                        "youtube", url,
                        ContentCategory.SONGS,
                        heldLabel = long,
                    ),
                ),
            ),
        ).single()
        assertEquals(
            HeldJobLabel.MAX_CHARS, decoded.heldLabel!!.length,
        )
    }

    @Test
    fun blankAndControlOnlyTitlesAreNoLabel() {
        assertNull(HeldJobLabel.clean(null))
        assertNull(HeldJobLabel.clean(""))
        assertNull(HeldJobLabel.clean("   \n\t  "))
        assertNull(HeldJobLabel.clean("\u0001\u0002\u202E"))
        // Bidi overrides / controls drop, words stay;
        // ZWNJ (Urdu) is kept.
        assertEquals(
            "ab cd",
            HeldJobLabel.clean("a\u202Eb\t\tc\u0007d"),
        )
        assertEquals(
            "می\u200Cخواهم",
            HeldJobLabel.clean("می\u200Cخواهم"),
        )
        // A blank label encodes as the old plain line.
        assertEquals(
            "youtube|SONGS|$url",
            DownloadQueueUx.encodeHeld(
                listOf(
                    DownloadQueueUx.PendingJob(
                        "youtube", url,
                        ContentCategory.SONGS,
                        heldLabel = "   ",
                    ),
                ),
            ),
        )
    }

    // ---- Identity: label never counts ----

    @Test
    fun samePairDifferentLabelsIsOneHeldJob() {
        val a = DownloadQueueUx.PendingJob(
            "youtube", url, ContentCategory.SONGS,
            options = "yt:mp3_320",
            heldLabel = "First Title",
        )
        val b = a.copy(heldLabel = "Other Title")
        val encoded =
            DownloadQueueUx.encodeHeld(listOf(a, b))
        assertEquals(1, encoded.lines().size)
        val decoded =
            DownloadQueueUx.decodePending(encoded)
        assertEquals(1, decoded.size)
        // First known title wins the merge.
        assertEquals("First Title", decoded[0].heldLabel)
        // A plain copy never erases a known title.
        val plainFirst = DownloadQueueUx.decodePending(
            DownloadQueueUx.encodeHeld(
                listOf(a.copy(heldLabel = null), b),
            ),
        )
        assertEquals(1, plainFirst.size)
        assertEquals("Other Title", plainFirst[0].heldLabel)
        // Duplicate saved lines collapse the same way.
        val dupLines = DownloadQueueUx.encodeHeld(listOf(a)) +
            "\n" + DownloadQueueUx.encodeHeld(listOf(b))
        assertEquals(
            1, DownloadQueueUx.decodePending(dupLines).size,
        )
        // Cancel names the pair, not the label.
        val afterRemove = DownloadQueueUx.removeHeld(
            DownloadQueueUx.encodeHeld(listOf(a)),
            b.copy(heldLabel = "Whatever"),
        )
        assertEquals("", afterRemove)
    }

    @Test
    fun categoriesNeverMixUnderOneLabel() {
        // Same link + same title, three sections:
        // three held jobs, each keeps its own label.
        val jobs = listOf(
            ContentCategory.SONGS,
            ContentCategory.NAAT,
            ContentCategory.QAWWALI,
        ).map { category ->
            DownloadQueueUx.PendingJob(
                "youtube", url, category,
                options = "yt:mp3_320",
                heldLabel = "Same Title",
            )
        }
        val decoded = DownloadQueueUx.decodePending(
            DownloadQueueUx.encodeHeld(jobs),
        )
        assertEquals(3, decoded.size)
        assertEquals(
            listOf(
                ContentCategory.SONGS,
                ContentCategory.NAAT,
                ContentCategory.QAWWALI,
            ),
            decoded.map { it.category },
        )
        assertTrue(decoded.all { it.heldLabel == "Same Title" })
    }

    @Test
    fun waitingIdentityIgnoresLabel() {
        val state = DownloadState.QueuedForWifi(
            url, ContentCategory.SONGS, "yt:mp3_320",
            heldLabel = "Known Title",
        )
        val job = WaitingJobs.jobFor("youtube", state)!!
        assertEquals("Known Title", job.heldLabel)
        // Spill to held keeps the title.
        assertEquals(
            "Known Title", job.toPendingJob().heldLabel,
        )
        // A tap naming the same gate+pair+flags with
        // a different (or no) label still matches:
        // label is display state, never identity.
        assertTrue(
            WaitingSlot.matchesJob(
                state, "youtube",
                job.copy(heldLabel = null),
            ),
        )
        assertTrue(
            WaitingSlot.matchesJob(
                state, "youtube",
                job.copy(heldLabel = "Renamed"),
            ),
        )
        // A different pair still never matches.
        assertFalse(
            WaitingSlot.matchesJob(
                state, "youtube",
                job.copy(category = ContentCategory.NAAT),
            ),
        )
        // Dialog hide key and card key ignore it too.
        val relabeled = state.copy(heldLabel = "Other")
        assertEquals(
            WaitingSlot.dialogKey(state),
            WaitingSlot.dialogKey(relabeled),
        )
        val identity = QueueCardIdentity.Identity(
            "youtube", url, "SONGS", "yt:mp3_320",
        )
        assertEquals(
            QueueCardIdentity.key(identity, 0),
            QueueCardIdentity.keys(listOf(identity)).single(),
        )
        // Cancel by the named job works label-free.
        val flow = MutableStateFlow<DownloadState>(state)
        assertTrue(
            WaitingSlot.cancelJob(
                flow, "youtube",
                job.copy(heldLabel = null),
            ),
        )
        assertEquals(DownloadState.Idle, flow.value)
    }

    @Test
    fun waitingMergeKeepsFirstKnownTitle() {
        val plain = DownloadState.QueuedForWifi(
            url, ContentCategory.SONGS, "yt:mp3_320",
        )
        val titled = DownloadState.QueuedForBudget(
            url, ContentCategory.SONGS, "yt:mp3_320",
            heldLabel = "Known Title",
        )
        // Re-submit that knows the title fills it.
        val filled = WaitingSlot.mergedWaiting(plain, titled)
            as DownloadState.QueuedForBudget
        assertEquals("Known Title", filled.heldLabel)
        // Plain re-submit never erases a known title.
        val kept = WaitingSlot.mergedWaiting(
            titled,
            plain.copy(),
        ) as DownloadState.QueuedForWifi
        assertEquals("Known Title", kept.heldLabel)
        // All three gates carry the label to the card.
        val jobs = WaitingJobs.fromStates(
            youtube = DownloadState.QueuedForSchedule(
                url, ContentCategory.QAWWALI,
                options = "yt:m4a_best",
                heldLabel = "  Schedule Title  ",
            ),
            facebook = DownloadState.Idle,
            tiktok = DownloadState.Idle,
        )
        assertEquals("Schedule Title", jobs.single().heldLabel)
        assertEquals(
            WaitingJobs.Gate.SCHEDULE, jobs.single().gate,
        )
    }
}
