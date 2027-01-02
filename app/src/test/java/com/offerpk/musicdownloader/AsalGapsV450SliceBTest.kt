package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiGeminiIdeasPolicy
import com.offerpk.musicdownloader.ai.AiSongEntry
import com.offerpk.musicdownloader.ai.AiSongStatus
import com.offerpk.musicdownloader.ai.AiSongsPolicy
import com.offerpk.musicdownloader.ai.GeminiGenerateOutcome
import com.offerpk.musicdownloader.ai.GeminiGeneratePolicy
import com.offerpk.musicdownloader.ai.GeminiKeyStatus
import com.offerpk.musicdownloader.ai.PodcastCategoryAiPolicy
import com.offerpk.musicdownloader.ai.PodcastCategoryClassifyFailure
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.download.AiJobOrigin
import com.offerpk.musicdownloader.download.PodcastDownloadStatus
import com.offerpk.musicdownloader.download.PodcastEpisode
import com.offerpk.musicdownloader.download.PodcastEpisodePlanner
import com.offerpk.musicdownloader.download.PodcastEpisodeStoreCodec
import com.offerpk.musicdownloader.download.PodcastSubscription
import com.offerpk.musicdownloader.download.PodcastSubscriptionPlanner
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.50 slice B asal gaps: Core 4 AI remove/delete
 * asal cancel + publish gate, Core 5 podcast
 * prefetch deleted qist, Core 6 classify scrub,
 * Core 7 slowed/extended tombstone, Enh 3 Gemini
 * ghalti sach. Pattern-fake data only.
 */
class AsalGapsV450SliceBTest {

    private fun source(path: String): String {
        val candidates = listOf(
            File(path),
            File("app/$path"),
            File("../app/$path"),
        )
        return candidates.firstOrNull { it.exists() }
            ?.readText() ?: error("missing source $path")
    }

    private fun entry(
        videoId: String = "video000001",
        title: String = "Dil Diyan Gallan",
        artist: String = "Atif Aslam",
        category: ContentCategory = ContentCategory.SONGS,
        status: AiSongStatus = AiSongStatus.QUEUED,
        durationSec: Long = 240L,
    ) = AiSongEntry(
        videoId = videoId,
        title = title,
        artist = artist,
        category = category,
        day = "2026-12-30",
        status = status,
        durationSec = durationSec,
    )

    // ---- Core 4: publish gate + exact cancel ----

    @Test
    fun `publish gate blocks removed verdict exact pair`() {
        val origin = AiJobOrigin.of(
            "video000001", ContentCategory.SONGS,
        )!!
        val removed = entry(
            status = AiSongStatus.REMOVED,
        ).copy(
            removedReason = AiSongEntry.REASON_USER,
            removedAtMs = 10L,
        )
        assertTrue(
            AiSongsPolicy.aiPublishBlocked(
                origin, manualAsk = false,
                entries = listOf(removed),
                tombstones = emptyList(),
                title = "Dil Diyan Gallan",
                artist = "Atif Aslam",
                durationSec = 240L,
            ),
        )
        // Another category's copy is its own verdict.
        assertFalse(
            AiSongsPolicy.aiPublishBlocked(
                AiJobOrigin.of(
                    "video000001", ContentCategory.NAAT,
                )!!,
                manualAsk = false,
                entries = listOf(removed),
                tombstones = emptyList(),
                title = "Dil Diyan Gallan",
                artist = "Atif Aslam",
                durationSec = 240L,
            ),
        )
    }

    @Test
    fun `publish gate blocks fresh tombstone manual copy safe`() {
        val origin = AiJobOrigin.of(
            "video000001", ContentCategory.SONGS,
        )!!
        val stone = AiGeminiIdeasPolicy.tombstoneFor(
            "Dil Diyan Gallan", "Atif Aslam", 240L,
            ContentCategory.SONGS,
        )
        assertTrue(
            AiSongsPolicy.aiPublishBlocked(
                origin, manualAsk = false,
                entries = listOf(entry()),
                tombstones = listOf(stone),
                title = "Dil Diyan Gallan (Slowed)",
                artist = "Atif Aslam",
                durationSec = 369L,
            ),
        )
        // The user's own manual copy always lands.
        assertFalse(
            AiSongsPolicy.aiPublishBlocked(
                origin, manualAsk = true,
                entries = listOf(entry()),
                tombstones = listOf(stone),
                title = "Dil Diyan Gallan",
                artist = "Atif Aslam",
                durationSec = 240L,
            ),
        )
        assertFalse(
            AiSongsPolicy.aiPublishBlocked(
                null, manualAsk = false,
                entries = listOf(entry()),
                tombstones = listOf(stone),
                title = "Dil Diyan Gallan",
                artist = "Atif Aslam",
                durationSec = 240L,
            ),
        )
        // No verdict, no tombstone: publish proceeds.
        assertFalse(
            AiSongsPolicy.aiPublishBlocked(
                origin, manualAsk = false,
                entries = listOf(entry()),
                tombstones = emptyList(),
                title = "Dil Diyan Gallan",
                artist = "Atif Aslam",
                durationSec = 240L,
            ),
        )
    }

    @Test
    fun `tombstone write names exact queued origins only`() {
        val stone = AiGeminiIdeasPolicy.tombstoneFor(
            "Dil Diyan Gallan", "Atif Aslam", 240L,
            ContentCategory.SONGS,
        )
        val entries = listOf(
            entry(),
            entry(
                videoId = "video000002",
                title = "Other Song",
            ),
            entry(
                videoId = "video000003",
                category = ContentCategory.NAAT,
            ),
            entry(
                videoId = "video000004",
                status = AiSongStatus.DOWNLOADED,
            ),
        )
        assertEquals(
            setOf(
                AiJobOrigin.of(
                    "video000001", ContentCategory.SONGS,
                )!!,
            ),
            AiSongsPolicy.originsBlockedByTombstones(
                entries, listOf(stone),
                ContentCategory.SONGS,
            ),
        )
    }

    @Test
    fun `exact AI cancel reaches active AI-off does not`() {
        val queue = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "download/DownloadQueue.kt",
        )
        val exact = queue.substringAfter(
            "fun cancelAiQueued(origin: AiJobOrigin)",
        ).substringBefore("fun cancelAllAiQueued")
        assertTrue(exact.contains("includeActive = true"))
        val bulk = queue.substringAfter(
            "fun cancelAllAiQueued()",
        ).substringBefore("private fun cancelAiQueuedMatching")
        assertTrue(bulk.contains("includeActive = false"))
        // Manual copies are never touched by either.
        assertTrue(queue.contains("!it.manualAsk"))
        val engine = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "download/DownloadEngine.kt",
        )
        assertTrue(engine.contains("aiPublishBlockedNow"))
        assertTrue(
            engine.contains("AiSongsPolicy.aiPublishBlocked"),
        )
        val library = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "ui/LibraryViewModel.kt",
        )
        assertTrue(library.contains("cancelAiQueued(origin)"))
    }

    // ---- Core 5: podcast prefetch deleted qist ----

    private val show = "https://www.youtube.com/@show/videos"

    private fun ep(
        id: String,
        addedAtMs: Long,
        userDeleted: Boolean = false,
        capHeld: Boolean = false,
        status: PodcastDownloadStatus =
            PodcastDownloadStatus.NOT_DOWNLOADED,
        played: Boolean = false,
    ) = PodcastEpisode(
        id = id,
        url = "https://www.youtube.com/watch?v=$id",
        title = id,
        status = status,
        played = played,
        addedAtMs = addedAtMs,
        sourceSubscriptionUrl = show,
        capHeld = capHeld,
        userDeleted = userDeleted,
    )

    @Test
    fun `prefetch skips user deleted oldest unplayed`() {
        val episodes = listOf(
            ep("deleted", 1L, userDeleted = true),
            ep("next", 2L),
        )
        assertEquals(
            listOf("next"),
            PodcastSubscriptionPlanner.backlogPrefetchIds(
                episodes,
                listOf(PodcastSubscription(url = show)),
                enabled = true, existingAutoActive = 0,
            ),
        )
    }

    @Test
    fun `cap held promotion skips user deleted`() {
        val episodes = listOf(
            ep("deleted", 1L, userDeleted = true, capHeld = true),
            ep("held", 2L, capHeld = true),
        )
        assertEquals(
            listOf("held"),
            PodcastSubscriptionPlanner.capHeldPromotionIds(
                episodes, existingAutoActive = 0,
            ),
        )
    }

    @Test
    fun `user delete marks cleanup does not manual clears`() {
        val downloaded = listOf(
            ep(
                "one", 1L,
                status = PodcastDownloadStatus.DOWNLOADED,
            ).copy(
                fileName = "podcast-one.mp3",
                sizeBytes = 10L,
            ),
        )
        val userDeleted = PodcastEpisodePlanner
            .markDownloadDeleted(downloaded, "one")
        assertTrue(userDeleted.single().userDeleted)
        assertEquals(
            PodcastDownloadStatus.NOT_DOWNLOADED,
            userDeleted.single().status,
        )
        val cleaned = PodcastEpisodePlanner
            .markDownloadDeleted(
                downloaded, "one", userDeleted = false,
            )
        assertFalse(cleaned.single().userDeleted)
        // An automatic enqueue never revives it.
        val auto = PodcastEpisodePlanner.enqueue(
            userDeleted, "one",
            wifiOnly = false, metered = false,
            autoQueued = true,
        )
        assertEquals(
            PodcastDownloadStatus.NOT_DOWNLOADED,
            auto.single().status,
        )
        assertTrue(auto.single().userDeleted)
        // Only the manual Download tap clears it.
        val manual = PodcastEpisodePlanner.enqueue(
            userDeleted, "one",
            wifiOnly = false, metered = false,
            autoQueued = false,
        )
        assertEquals(
            PodcastDownloadStatus.QUEUED,
            manual.single().status,
        )
        assertFalse(manual.single().userDeleted)
    }

    @Test
    fun `user deleted marker codec round trip and legacy`() {
        val marked = ep("one", 1L, userDeleted = true)
        val decoded = PodcastEpisodeStoreCodec.decode(
            PodcastEpisodeStoreCodec.encode(listOf(marked)),
        )
        assertTrue(decoded.single().userDeleted)
        // Legacy row without fields 20-22 (userDeleted,
        // v4.58 charging, v4.61 description) decodes
        // false.
        val legacy = PodcastEpisodeStoreCodec
            .encode(listOf(ep("two", 2L)))
            .split("\t").dropLast(3)
            .joinToString("\t")
        assertFalse(
            PodcastEpisodeStoreCodec.decode(legacy)
                .single().userDeleted,
        )
    }

    // ---- Core 6: classify scrub ----

    @Test
    fun `scrub strips spaced phone cnic and urdu digits`() {
        for (dirty in listOf(
            "Router talk 0300 123 4567 end",
            "Router talk 35202 1234567 1 end",
            "Router talk +92 300 1234567 end",
            // Urdu (Extended Arabic-Indic) digits.
            "Router talk ۰۳۰۰۱۲۳۴۵۶۷ end",
            "Router talk ۰۳۰۰ ۱۲۳ ۴۵۶۷ end",
            // Arabic-Indic digits.
            "Router talk ٠٣٠٠١٢٣٤٥٦٧ end",
            "Router talk 0300.123.4567 end",
        )) {
            val cleaned = PodcastCategoryAiPolicy
                .cleanField(
                    dirty,
                    PodcastCategoryAiPolicy.MAX_TITLE_CHARS,
                )
            assertEquals(
                "scrub left digits in: $cleaned",
                "Router talk end",
                cleaned,
            )
        }
    }

    @Test
    fun `scrub keeps year episode and mbps numbers`() {
        for (title in listOf(
            "Episode 12: 100 Mbps package Rs 2,500",
            "Shahdara Fiber Net 2024 update",
            "Season 2 episode 9 mein 50 Mbps",
            "۲۰۲۴ کی خبریں قسط ۱۲",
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

    // ---- Core 7: slowed/extended tombstone ----

    @Test
    fun `slowed and extended variants stay tombstoned`() {
        val stone = AiGeminiIdeasPolicy.tombstoneFor(
            "Dil Diyan Gallan", "Atif Aslam", 240L,
            ContentCategory.SONGS,
        )
        for ((title, duration) in listOf(
            "Dil Diyan Gallan (Slowed + Reverb)" to 369L,
            "Dil Diyan Gallan (Extended Mix)" to 480L,
            "Dil Diyan Gallan (Sped Up)" to 160L,
        )) {
            assertTrue(
                "$title $duration must stay blocked",
                AiGeminiIdeasPolicy.isTombstoned(
                    title, "Atif Aslam", duration,
                    listOf(stone), ContentCategory.SONGS,
                ),
            )
        }
    }

    @Test
    fun `plain title strict rule and far variant stay free`() {
        val stone = AiGeminiIdeasPolicy.tombstoneFor(
            "Dil Diyan Gallan", "Atif Aslam", 240L,
            ContentCategory.SONGS,
        )
        // Plain title at a different length is a
        // different recording: never blocked.
        assertFalse(
            AiGeminiIdeasPolicy.isTombstoned(
                "Dil Diyan Gallan", "Atif Aslam", 369L,
                listOf(stone), ContentCategory.SONGS,
            ),
        )
        assertFalse(
            AiGeminiIdeasPolicy.isTombstoned(
                "Dil Diyan Gallan", "Atif Aslam", 270L,
                listOf(stone), ContentCategory.SONGS,
            ),
        )
        // A variant far past twice the length is a
        // compilation/loop, not this song.
        assertFalse(
            AiGeminiIdeasPolicy.isTombstoned(
                "Dil Diyan Gallan (Slowed)", "Atif Aslam",
                900L, listOf(stone),
                ContentCategory.SONGS,
            ),
        )
        // Another artist is never claimed.
        assertFalse(
            AiGeminiIdeasPolicy.isTombstoned(
                "Dil Diyan Gallan (Slowed)", "Other Singer",
                369L, listOf(stone),
                ContentCategory.SONGS,
            ),
        )
    }

    // ---- Enh 3: Gemini ghalti sach ----

    @Test
    fun `only api key invalid means invalid key`() {
        assertEquals(
            GeminiGenerateOutcome.INVALID_KEY,
            GeminiGeneratePolicy.outcomeForHttpError(
                400, "INVALID_ARGUMENT", "API_KEY_INVALID",
            ),
        )
        assertEquals(
            GeminiKeyStatus.INVALID,
            GeminiGeneratePolicy.keyStatusForHttpError(
                400, "INVALID_ARGUMENT", "API_KEY_INVALID",
            ),
        )
        // Other 400/403 keep their own truth.
        assertEquals(
            GeminiGenerateOutcome.REQUEST_REFUSED,
            GeminiGeneratePolicy.outcomeForHttpError(
                400, "INVALID_ARGUMENT", null,
            ),
        )
        assertEquals(
            GeminiGenerateOutcome.PERMISSION_DENIED,
            GeminiGeneratePolicy.outcomeForHttpError(
                403, "PERMISSION_DENIED",
                "API_KEY_SERVICE_BLOCKED",
            ),
        )
        assertEquals(
            GeminiKeyStatus.PERMISSION_DENIED,
            GeminiGeneratePolicy.keyStatusForHttpError(
                403, "PERMISSION_DENIED", null,
            ),
        )
        assertEquals(
            GeminiGenerateOutcome.MODEL_NOT_FOUND,
            GeminiGeneratePolicy.outcomeForHttpError(
                404, "NOT_FOUND", null,
            ),
        )
        assertEquals(
            GeminiGenerateOutcome.RATE_LIMITED,
            GeminiGeneratePolicy.outcomeForHttpError(
                429, "RESOURCE_EXHAUSTED", null,
            ),
        )
        // Classify failure keeps permission separate.
        assertEquals(
            PodcastCategoryClassifyFailure.PERMISSION_DENIED,
            PodcastCategoryAiPolicy.failureForOutcome(
                GeminiGenerateOutcome.PERMISSION_DENIED,
            ),
        )
        assertEquals(
            PodcastCategoryClassifyFailure.UNKNOWN,
            PodcastCategoryAiPolicy.failureForOutcome(
                GeminiGenerateOutcome.REQUEST_REFUSED,
            ),
        )
    }

    @Test
    fun `error body parse reads status and reason only`() {
        val body = """{"error":{"code":400,"message":"x",""" +
            """"status":"INVALID_ARGUMENT","details":[""" +
            """{"@type":"type.googleapis.com/""" +
            """google.rpc.ErrorInfo",""" +
            """"reason":"API_KEY_INVALID"}]}}"""
        assertEquals(
            "INVALID_ARGUMENT" to "API_KEY_INVALID",
            GeminiGeneratePolicy.parseErrorStatusReason(body),
        )
        assertEquals(
            null to null,
            GeminiGeneratePolicy.parseErrorStatusReason("junk"),
        )
        assertEquals(
            null to null,
            GeminiGeneratePolicy.parseErrorStatusReason(null),
        )
    }
}
