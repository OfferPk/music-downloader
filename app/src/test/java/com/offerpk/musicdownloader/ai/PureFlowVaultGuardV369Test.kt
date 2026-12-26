package com.offerpk.musicdownloader.ai

import com.offerpk.musicdownloader.data.BackupFormat
import com.offerpk.musicdownloader.data.BackupSettings
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.playback.TaggedCrossfadePolicy
import com.offerpk.musicdownloader.playback.TransitionMode
import com.offerpk.musicdownloader.search.SearchResult
import com.offerpk.musicdownloader.ui.ToolsCatalog
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v3.69 Pure Flow & Vault Guard: arc max-5/category/dedupe/
 * honest energy, tagged crossfade effective decision +
 * stillSafe, unmute baseline, cleanup reason, category-
 * scoped tombstone/mute, common gate, origin daily count,
 * Tools discoverability, backup truth, vault atomicity.
 */
class PureFlowVaultGuardV369Test {

    private fun song(
        id: Long,
        category: String = "SONGS",
        energy: Float? = null,
        bpm: Float? = null,
        videoId: String = "v$id",
        title: String = "Song $id",
    ) = Song(
        id = id,
        videoId = videoId,
        title = title,
        uploader = "Artist",
        durationSec = 240,
        filePath = "/tmp/v$id.mp3",
        thumbnailPath = null,
        category = category,
        djEnergy = energy,
        djBpm = bpm,
    )

    private fun entry(
        id: String,
        category: ContentCategory = ContentCategory.SONGS,
        status: AiSongStatus = AiSongStatus.DOWNLOADED,
        origin: String = AiSongEntry.ORIGIN_DAILY,
        day: String = "2026-12-26",
        artist: String = "Channel A",
        removedReason: String = "",
    ) = AiSongEntry(
        videoId = id,
        title = "Title $id",
        artist = artist,
        category = category,
        day = day,
        status = status,
        origin = origin,
        removedReason = removedReason,
    )

    @Test
    fun `arc is max five one category deduped file checked`() {
        val songs = (1L..9L).map { song(it, energy = it / 10f) } +
            song(20, category = "NAAT", energy = 0.1f) +
            song(1, energy = 0.2f) +
            song(21, videoId = "v2", energy = 0.2f) +
            song(22, energy = 0.2f)
        val arc = AiGeminiIdeasPolicy.arcOrder(
            songs, ContentCategory.SONGS,
        ) { it.id != 22L }
        assertEquals(5, arc.size)
        assertTrue(arc.all { it.first.category == "SONGS" })
        assertEquals(
            arc.map { it.first.id }.distinct().size, arc.size,
        )
        assertEquals(
            arc.map { it.first.videoId }.distinct().size, arc.size,
        )
        assertTrue(arc.none { it.first.id == 22L })
    }

    @Test
    fun `arc unknown energy is never false high`() {
        val arc = AiGeminiIdeasPolicy.arcOrder(
            listOf(
                song(1), song(2), song(3),
                song(4, energy = Float.NaN),
                song(5, bpm = Float.POSITIVE_INFINITY),
            ),
            ContentCategory.SONGS,
        )
        assertTrue(
            arc.none {
                it.second ==
                    AiGeminiIdeasPolicy.ArcSlot.HIGH_ENERGY
            },
        )
        assertNull(AiGeminiIdeasPolicy.arcEnergy(song(9)))
        assertEquals(
            1.0,
            AiGeminiIdeasPolicy.arcEnergy(song(9, energy = 4f))!!,
            0.001,
        )
        assertEquals(
            0.0,
            AiGeminiIdeasPolicy.arcEnergy(song(9, energy = -2f))!!,
            0.001,
        )
    }

    @Test
    fun `arc labels only earned slots in order`() {
        val arc = AiGeminiIdeasPolicy.arcOrder(
            listOf(
                song(1, energy = 0.2f),
                song(2, energy = 0.9f),
                song(3, energy = 0.5f),
                song(4, energy = 0.3f),
                song(5),
            ),
            ContentCategory.SONGS,
        )
        assertEquals(
            listOf(1L, 2L, 3L, 5L, 4L),
            arc.map { it.first.id },
        )
        assertEquals(
            AiGeminiIdeasPolicy.ArcSlot.WARM_UP, arc[0].second,
        )
        assertEquals(
            AiGeminiIdeasPolicy.ArcSlot.HIGH_ENERGY, arc[1].second,
        )
        assertEquals(
            AiGeminiIdeasPolicy.ArcSlot.COOL_DOWN, arc[4].second,
        )
    }

    @Test
    fun `tagged crossfade works when global off`() {
        val arc = TaggedCrossfadePolicy.effective(
            "aiarc:3", TransitionMode.OFF, 5,
            globalAllowNaatQawwali = false,
        )
        assertEquals(TransitionMode.CROSSFADE, arc.mode)
        assertEquals(3, arc.crossfadeSeconds)
        // Arc inside Naat/Qawwali only if user setting allows.
        assertFalse(arc.allowNaatQawwaliCrossfade)
        val arcAllowed = TaggedCrossfadePolicy.effective(
            "aiarc:3", TransitionMode.OFF, 5,
            globalAllowNaatQawwali = true,
        )
        assertTrue(arcAllowed.allowNaatQawwaliCrossfade)
        val dj = TaggedCrossfadePolicy.effective(
            "autodj:5", TransitionMode.OFF, 5,
            globalAllowNaatQawwali = false,
        )
        assertEquals(TransitionMode.CROSSFADE, dj.mode)
        assertTrue(dj.allowNaatQawwaliCrossfade)
        val plain = TaggedCrossfadePolicy.effective(
            null, TransitionMode.OFF, 5, false,
        )
        assertEquals(TransitionMode.OFF, plain.mode)
    }

    @Test
    fun `stillSafe revalidates to track category and tag`() {
        fun safe(
            nextId: String? = "7",
            nextCat: ContentCategory? = ContentCategory.SONGS,
            tag: String? = "aiarc:3",
        ) = TaggedCrossfadePolicy.stillSafe(
            fadeTag = "aiarc:3",
            fadeToId = "7",
            fadeCategory = ContentCategory.SONGS,
            currentTag = tag,
            nextId = nextId,
            nextCategory = nextCat,
            globalMode = TransitionMode.OFF,
            globalAllowNaatQawwali = false,
        )
        assertTrue(safe())
        assertFalse(safe(nextId = "8"))
        assertFalse(safe(nextCat = ContentCategory.NAAT))
        // Shuffle rebuild drops the tag: fade cancels.
        assertFalse(safe(tag = null))
    }

    @Test
    fun `unmute baseline actually unmutes until 3 new deletes`() {
        val rows = AiRecordPolicy.rows(
            (1..3).map {
                entry(
                    "d$it",
                    status = AiSongStatus.REMOVED,
                    removedReason = AiSongEntry.REASON_USER,
                )
            },
            emptyList(), emptyList(),
        )
        val unmuted = listOf(
            AiMutedSource(
                sourceKey = "channel a",
                deletes = 3,
                category = ContentCategory.SONGS,
                baselineDeletes = 3,
                active = false,
            ),
        )
        val scores = AiGeminiIdeasPolicy.sourceScores(rows, unmuted)
        assertFalse(scores.first().muted)
        assertTrue(
            AiGeminiIdeasPolicy.newlyMuted(rows, unmuted).isEmpty(),
        )
        // Three NEW deletes past the baseline re-mute.
        val moreRows = AiRecordPolicy.rows(
            (1..6).map {
                entry(
                    "d$it",
                    status = AiSongStatus.REMOVED,
                    removedReason = AiSongEntry.REASON_USER,
                )
            },
            emptyList(), emptyList(),
        )
        assertEquals(
            1,
            AiGeminiIdeasPolicy.newlyMuted(moreRows, unmuted).size,
        )
    }

    @Test
    fun `cleanup removal has no source or hisaab penalty`() {
        val rows = AiRecordPolicy.rows(
            (1..3).map {
                entry(
                    "c$it",
                    status = AiSongStatus.REMOVED,
                    removedReason = AiSongEntry.REASON_CLEANUP,
                )
            },
            emptyList(), emptyList(),
        )
        val scores = AiGeminiIdeasPolicy.sourceScores(
            rows, emptyList(),
        )
        assertEquals(0, scores.first().deleted)
        assertFalse(scores.first().muted)
        val totals = AiRecordPolicy.totals(rows)
        assertEquals(0, totals.removed)
        assertEquals(3, totals.cleanup)
    }

    @Test
    fun `tombstone and mute are category scoped legacy guards all`() {
        val stone = AiGeminiIdeasPolicy.tombstoneFor(
            "Hit Song", "Artist", 240, ContentCategory.SONGS,
        )
        assertTrue(
            AiGeminiIdeasPolicy.isTombstoned(
                "Hit Song", "Artist", 240, listOf(stone),
                ContentCategory.SONGS,
            ),
        )
        assertFalse(
            AiGeminiIdeasPolicy.isTombstoned(
                "Hit Song", "Artist", 240, listOf(stone),
                ContentCategory.NAAT,
            ),
        )
        val legacy = AiGeminiIdeasPolicy.tombstoneFor(
            "Hit Song", "Artist", 240,
        )
        assertTrue(
            AiGeminiIdeasPolicy.isTombstoned(
                "Hit Song", "Artist", 240, listOf(legacy),
                ContentCategory.NAAT,
            ),
        )
        val mutedKeys = AiGeminiIdeasPolicy.activeMutedKeys(
            listOf(
                AiMutedSource(
                    "channel a", 3,
                    category = ContentCategory.SONGS,
                ),
            ),
        )
        assertTrue(
            AiGeminiIdeasPolicy.isMutedSource(
                "Channel A", ContentCategory.SONGS, mutedKeys,
            ),
        )
        assertFalse(
            AiGeminiIdeasPolicy.isMutedSource(
                "Channel A", ContentCategory.NAAT, mutedKeys,
            ),
        )
    }

    @Test
    fun `common gate blocks tombstone mute wrong category`() {
        val stone = AiGeminiIdeasPolicy.tombstoneFor(
            "Hit Song", "Artist", 240, ContentCategory.SONGS,
        )
        assertEquals(
            AiGeminiIdeasPolicy.GateBlock.TOMBSTONE,
            AiGeminiIdeasPolicy.gateBlock(
                "Hit Song", "Artist", 240,
                ContentCategory.SONGS, listOf(stone), emptySet(),
            ),
        )
        assertEquals(
            AiGeminiIdeasPolicy.GateBlock.MUTED_SOURCE,
            AiGeminiIdeasPolicy.gateBlock(
                "Other", "Channel A", 240,
                ContentCategory.SONGS, emptyList(),
                setOf("SONGS|channel a"),
            ),
        )
        assertEquals(
            AiGeminiIdeasPolicy.GateBlock.WRONG_CATEGORY,
            AiGeminiIdeasPolicy.gateBlock(
                "Beautiful Naat Sharif", "Artist", 240,
                ContentCategory.SONGS, emptyList(), emptySet(),
            ),
        )
        // Review pick: user chose the category, classifier
        // check is skipped but tombstone still blocks.
        assertNull(
            AiGeminiIdeasPolicy.gateBlock(
                "Beautiful Naat Sharif", "Artist", 240,
                ContentCategory.SONGS, emptyList(), emptySet(),
                userChoseCategory = true,
            ),
        )
    }

    @Test
    fun `manual origin does not eat daily count`() {
        val day = "2026-12-26"
        val entries = listOf(
            entry("a", day = day),
            entry("b", day = day),
            entry(
                "c", day = day,
                origin = AiSongEntry.ORIGIN_REVIEW,
            ),
            entry(
                "d", day = day,
                origin = AiSongEntry.ORIGIN_INDEX,
            ),
            entry(
                "e", day = day,
                origin = AiSongEntry.ORIGIN_MORE,
            ),
            entry(
                "f", day = day,
                status = AiSongStatus.REMOVED,
            ),
            entry(
                "g", day = day,
                status = AiSongStatus.FAILED,
            ),
        )
        assertEquals(3, AiSongsPolicy.remainingToday(entries, day))
        // v3.82: today count is every origin, no daily cap.
        assertEquals(5, AiSongsPolicy.dailyCountToday(entries, day))
    }

    @Test
    fun `dismissed review never reoffered`() {
        val profile = AiCategoryProfile(
            category = ContentCategory.SONGS,
            weight = 50.0,
            artists = listOf("Sidhu Moose Wala" to 30.0),
            genres = emptyList(),
            moods = listOf("punjabi" to 20.0),
        )
        val candidate = SearchResult(
            "x1", "Sidhu Moose Wala Naat Sharif",
            "Sidhu Moose Wala", 240, null,
        )
        val offered = AiGeminiIdeasPolicy.reviewCandidates(
            listOf(candidate), profile, emptySet(),
            emptyList(), emptySet(),
        )
        val dismissed = AiGeminiIdeasPolicy.reviewCandidates(
            listOf(candidate), profile, emptySet(),
            emptyList(), emptySet(), setOf("x1"),
        )
        assertTrue(dismissed.isEmpty())
        assertTrue(offered.size <= 1)
    }

    @Test
    fun `tools hub finds ai default100 podcast urdu`() {
        assertTrue(
            ToolsCatalog.search("gemini").any { it.id == "ai" },
        )
        assertTrue(
            ToolsCatalog.search("default 100")
                .any { it.id == "default100" },
        )
        assertTrue(
            ToolsCatalog.search("podcast urdu")
                .any { it.id == "podcast_urdu" },
        )
    }

    @Test
    fun `backup carries only ai switches never key or taste`() {
        val json = BackupFormat.settingsToJson(
            BackupSettings(
                aiDailySongsEnabled = true,
                aiDailyWifiOnly = false,
            ),
        ).toString()
        assertTrue(json.contains("aiDailySongsEnabled"))
        assertTrue(json.contains("aiDailyWifiOnly"))
        listOf(
            "gemini", "apiKey", "taste", "tombstone",
            "aiRecord", "muted", "profile",
        ).forEach { forbidden ->
            assertFalse(
                "backup must not carry $forbidden",
                json.contains(forbidden, ignoreCase = true),
            )
        }
        // Absent in an old backup = leave current switches.
        val parsed = BackupFormat.parseSettings(
            org.json.JSONObject("{}"),
        )
        assertNull(parsed.aiDailySongsEnabled)
        assertNull(parsed.aiDailyWifiOnly)
    }

    @Test
    fun `vault write read bak and corrupt quarantine`() {
        val dir = createTempDir("ai-vault-test")
        try {
            val file = File(dir, "store.json")
            assertTrue(AiVault.write(file, """{"a":1}"""))
            assertEquals(
                """{"a":1}""",
                AiVault.read(file) { it.startsWith("{") },
            )
            assertTrue(File(dir, "store.json.bak").isFile)
            // Corrupt the main file: quarantined, bak served.
            file.writeText("not json!!")
            assertEquals(
                """{"a":1}""",
                AiVault.read(file) {
                    runCatching {
                        org.json.JSONObject(it)
                    }.isSuccess
                },
            )
            assertTrue(
                dir.listFiles().orEmpty().any {
                    it.name.contains(".corrupt-")
                },
            )
            AiVault.delete(file)
            assertFalse(file.exists())
            assertFalse(File(dir, "store.json.bak").exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
