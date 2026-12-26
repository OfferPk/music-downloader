package com.offerpk.musicdownloader.ai

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.playback.AutoDjMode
import com.offerpk.musicdownloader.playback.AutoDjPolicy
import com.offerpk.musicdownloader.playback.AutoDjSource
import com.offerpk.musicdownloader.playback.AutoDjTrack
import com.offerpk.musicdownloader.playback.PlaybackSessionPolicy
import com.offerpk.musicdownloader.playback.SavedPlaybackSession
import com.offerpk.musicdownloader.playback.SessionQueueEntry
import com.offerpk.musicdownloader.playback.TaggedCrossfadePolicy
import com.offerpk.musicdownloader.playback.TaggedQueueShufflePolicy
import com.offerpk.musicdownloader.playback.TransitionMode
import com.offerpk.musicdownloader.ui.toAutoDjTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v3.70 Boundary: Songs/Naat/Qawwali/Podcast-AI/AutoDJ/Arc
 * never mix, an intentional mixed user playlist is
 * preserved, and every count/tag/state claim is truthful.
 */
class BoundaryV370Test {

    private fun song(
        id: Long,
        category: String = "SONGS",
        videoId: String = "v$id",
        energy: Float? = null,
        bpm: Float? = null,
        plays: Int = 0,
        favourite: Boolean = false,
        trashed: Boolean = false,
    ) = Song(
        id = id,
        videoId = videoId,
        title = "Song $id",
        uploader = "Artist",
        durationSec = 240,
        filePath = "/tmp/v$id.mp3",
        thumbnailPath = null,
        category = category,
        playCount = plays,
        isFavourite = favourite,
        trashedAt = if (trashed) 1L else null,
        djEnergy = energy,
        djBpm = bpm,
    )

    private fun entry(
        id: String,
        category: ContentCategory = ContentCategory.SONGS,
        status: AiSongStatus = AiSongStatus.DOWNLOADED,
        origin: String = AiSongEntry.ORIGIN_DAILY,
        day: String = "2026-12-26",
        attempts: Int = 1,
        addedAtMs: Long = 1L,
    ) = AiSongEntry(
        videoId = id,
        title = "Title $id",
        artist = "Channel A",
        category = category,
        day = day,
        status = status,
        origin = origin,
        attempts = attempts,
        addedAtMs = addedAtMs,
    )

    @Test
    fun `arc playable first dedupe does not shadow playable copy`() {
        // First copy missing its file, second copy playable:
        // the playable one makes the arc.
        val songs = listOf(
            song(1, videoId = "dup", energy = 0.2f),
            song(2, videoId = "dup", energy = 0.3f),
            song(3, energy = 0.9f),
        )
        val arc = AiGeminiIdeasPolicy.arcOrder(
            songs, ContentCategory.SONGS,
        ) { it.id != 1L }
        assertEquals(listOf(2L, 3L), arc.map { it.first.id }.sorted())
        // Wrong category never enters, whatever the pool.
        val naatArc = AiGeminiIdeasPolicy.arcOrder(
            songs, ContentCategory.NAAT,
        )
        assertTrue(naatArc.isEmpty())
    }

    @Test
    fun `rotated arc validates category playable and dedupe`() {
        val arcSongs = listOf(
            song(1), song(2), song(3, category = "NAAT"),
            song(2), song(4, trashed = true), song(5),
        )
        val rotated = AiGeminiIdeasPolicy.rotatedArc(
            arcSongs, song(5), ContentCategory.SONGS,
        ) { it.id != 1L }
        // 1 dead file, 3 wrong section, dup 2, 4 trashed.
        assertEquals(listOf(5L, 2L), rotated.map { it.id })
        // Start outside arc: itself only when valid.
        assertEquals(
            listOf(9L),
            AiGeminiIdeasPolicy.rotatedArc(
                arcSongs, song(9), ContentCategory.SONGS,
            ).map { it.id },
        )
        assertTrue(
            AiGeminiIdeasPolicy.rotatedArc(
                arcSongs, song(9, category = "QAWWALI"),
                ContentCategory.SONGS,
            ).isEmpty(),
        )
    }

    @Test
    fun `strict category parse unknown drops never songs`() {
        assertNull(ContentCategory.parseStrict("PODCAST"))
        assertNull(ContentCategory.parseStrict(""))
        assertNull(ContentCategory.parseStrict(null))
        assertEquals(
            ContentCategory.NAAT,
            ContentCategory.parseStrict("NAAT"),
        )
        // AutoDJ path: unknown-category song drops out.
        assertNull(song(1, category = "PODCAST").toAutoDjTrack())
        assertEquals(
            ContentCategory.QAWWALI,
            song(2, category = "QAWWALI").toAutoDjTrack()?.category,
        )
    }

    @Test
    fun `autodj nan infinity sanitized and known count honest`() {
        val pool = listOf(
            AutoDjTrack(1, ContentCategory.SONGS, Float.NaN, Float.NaN),
            AutoDjTrack(
                2, ContentCategory.SONGS,
                Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY,
            ),
            AutoDjTrack(3, ContentCategory.SONGS, 120f, 2f),
            AutoDjTrack(4, ContentCategory.SONGS, 30f, -1f),
            AutoDjTrack(5, ContentCategory.SONGS, 90f, 0.5f),
        )
        assertEquals(2, AutoDjPolicy.knownCount(pool))
        val plan = AutoDjPolicy.plan(
            pool, AutoDjSource.SONGS, AutoDjMode.HIGH_ENERGY,
        )
        assertEquals(2, plan.knownTempo)
        assertEquals(3, plan.unknownTempo)
        assertTrue(
            plan.tracks.all {
                (it.bpm?.isFinite() ?: true) &&
                    (it.energy?.isFinite() ?: true)
            },
        )
        // Energy clamped, never above 1.
        assertEquals(
            1f,
            plan.tracks.first { it.id == 3L }.energy,
        )
    }

    @Test
    fun `crossfade strict tags autodj 358 aiarc3 only`() {
        assertEquals(3, TaggedCrossfadePolicy.taggedSeconds("autodj:3"))
        assertEquals(5, TaggedCrossfadePolicy.taggedSeconds("autodj:5"))
        assertEquals(8, TaggedCrossfadePolicy.taggedSeconds("autodj:8"))
        assertEquals(3, TaggedCrossfadePolicy.taggedSeconds("aiarc:3"))
        assertNull(TaggedCrossfadePolicy.taggedSeconds("autodj:12"))
        assertNull(TaggedCrossfadePolicy.taggedSeconds("autodj:2"))
        assertNull(TaggedCrossfadePolicy.taggedSeconds("aiarc:8"))
        assertNull(TaggedCrossfadePolicy.taggedSeconds("aiarc:5"))
        assertNull(TaggedCrossfadePolicy.taggedSeconds("autodj:05"))
        assertNull(TaggedCrossfadePolicy.taggedSeconds("autodj:5 "))
        assertNull(TaggedCrossfadePolicy.taggedSeconds("podcast:3"))
    }

    @Test
    fun `crossfade next tag must match exactly`() {
        val mismatch = TaggedCrossfadePolicy.effective(
            "autodj:5", TransitionMode.OFF, 5, false,
            nextTag = null,
        )
        assertEquals(TransitionMode.OFF, mismatch.mode)
        val otherTag = TaggedCrossfadePolicy.effective(
            "aiarc:3", TransitionMode.OFF, 5, false,
            nextTag = "autodj:3",
        )
        assertEquals(TransitionMode.OFF, otherTag.mode)
        val match = TaggedCrossfadePolicy.effective(
            "autodj:8", TransitionMode.OFF, 5, false,
            nextTag = "autodj:8",
        )
        assertEquals(TransitionMode.CROSSFADE, match.mode)
        assertEquals(8, match.crossfadeSeconds)
    }

    @Test
    fun `stillSafe checks current category and next tag`() {
        fun safe(
            currentCat: ContentCategory? = ContentCategory.SONGS,
            nextTag: String? = "aiarc:3",
        ) = TaggedCrossfadePolicy.stillSafe(
            fadeTag = "aiarc:3",
            fadeToId = "7",
            fadeCategory = ContentCategory.SONGS,
            currentTag = "aiarc:3",
            nextId = "7",
            nextCategory = ContentCategory.SONGS,
            globalMode = TransitionMode.OFF,
            globalAllowNaatQawwali = false,
            currentCategory = currentCat,
            nextTag = nextTag,
        )
        assertTrue(safe())
        assertFalse(safe(currentCat = ContentCategory.NAAT))
        assertFalse(safe(currentCat = null))
        assertFalse(safe(nextTag = null))
        assertFalse(safe(nextTag = "autodj:3"))
    }

    @Test
    fun `shuffle upcoming only preserves autodj exits arc`() {
        val queue = (1L..5L).map { song(it) }
        val shuffled = TaggedQueueShufflePolicy.shuffledQueue(
            queue, currentIndex = 1,
            reorderedUpcoming = listOf(queue[4], queue[2], queue[3]),
        )
        assertEquals(
            listOf(1L, 2L, 5L, 3L, 4L), shuffled.map { it.id },
        )
        // Not a permutation: refused, original kept.
        assertEquals(
            queue,
            TaggedQueueShufflePolicy.shuffledQueue(
                queue, 1, listOf(queue[2], queue[2], queue[3]),
            ),
        )
        assertEquals(
            "autodj:5",
            TaggedQueueShufflePolicy.tagAfterShuffle("autodj:5"),
        )
        assertNull(
            TaggedQueueShufflePolicy.tagAfterShuffle("aiarc:3"),
        )
        assertEquals(
            TaggedQueueShufflePolicy.TagAction.EXIT_ARC,
            TaggedQueueShufflePolicy.tagAction("aiarc:3"),
        )
        assertEquals(
            TaggedQueueShufflePolicy.TagAction.PLAIN,
            TaggedQueueShufflePolicy.tagAction("autodj:12"),
        )
    }

    @Test
    fun `shuffle mixed user playlist upcoming only preserved`() {
        // Intentional mixed playlist: no tag, categories and
        // played history survive a shuffle untouched.
        val queue = listOf(
            song(1), song(2, category = "NAAT"),
            song(3, category = "QAWWALI"), song(4),
        )
        val shuffled = TaggedQueueShufflePolicy.shuffledQueue(
            queue, currentIndex = 0,
            reorderedUpcoming = listOf(queue[3], queue[1], queue[2]),
        )
        assertEquals(
            listOf("SONGS", "SONGS", "NAAT", "QAWWALI"),
            shuffled.map { it.category },
        )
        assertNull(TaggedQueueShufflePolicy.tagAfterShuffle(null))
    }

    @Test
    fun `try more retry only own extras past day bounded`() {
        val today = "2026-12-26"
        val entries = listOf(
            entry(
                "a", status = AiSongStatus.QUEUED,
                origin = AiSongEntry.ORIGIN_MORE,
                day = "2026-12-25",
            ),
            entry(
                "b", status = AiSongStatus.QUEUED,
                origin = AiSongEntry.ORIGIN_DAILY,
                day = "2026-12-25",
            ),
            entry(
                "c", category = ContentCategory.NAAT,
                status = AiSongStatus.QUEUED,
                origin = AiSongEntry.ORIGIN_MORE,
                day = "2026-12-25",
            ),
            entry(
                "d", status = AiSongStatus.QUEUED,
                origin = AiSongEntry.ORIGIN_MORE,
                day = "2026-12-26+more",
            ),
            entry(
                "e", status = AiSongStatus.QUEUED,
                origin = AiSongEntry.ORIGIN_MORE,
                day = "2026-12-25", attempts = 3,
            ),
            entry(
                "f", status = AiSongStatus.QUEUED,
                origin = AiSongEntry.ORIGIN_MORE,
                day = "2026-12-27",
            ),
        )
        val forced = AiSongsPolicy.retryable(
            entries, today, ContentCategory.SONGS,
        )
        assertEquals(listOf("a"), forced.map { it.videoId })
        val daily = AiSongsPolicy.retryable(entries, today, null)
        assertEquals(
            listOf("a", "b", "c"), daily.map { it.videoId },
        )
        assertEquals(10, AiSongsPolicy.maxFillAttempts(5))
        assertEquals(2, AiSongsPolicy.maxFillAttempts(1))
        assertEquals(0, AiSongsPolicy.maxFillAttempts(0))
    }

    @Test
    fun `gemini query validation category bound and links`() {
        val songsProfile = AiSongsPolicy.profiles(
            listOf(
                song(1, plays = 10).copy(
                    title = "Punjabi Party Anthem",
                ),
            ),
            emptyList(),
        ).first { it.category == ContentCategory.SONGS }
        val local = AiSongsPolicy.localQuery(songsProfile)
        // Wrong-category query never drives this section.
        assertEquals(
            local,
            AiSongsPolicy.ensureMoodQuery(
                "punjabi naat sharif", songsProfile,
            ),
        )
        assertEquals(
            local,
            AiSongsPolicy.ensureMoodQuery(
                "punjabi party https://example.com/x",
                songsProfile,
            ),
        )
        assertEquals(
            local,
            AiSongsPolicy.ensureMoodQuery(
                "punjabi " + "word ".repeat(20), songsProfile,
            ),
        )
        assertEquals(
            "punjabi party song",
            AiSongsPolicy.ensureMoodQuery(
                "punjabi party song", songsProfile,
            ),
        )
    }

    @Test
    fun `ai record hisaab keyed by video and category`() {
        val songs = listOf(
            song(1, videoId = "same", plays = 7, favourite = true),
            song(
                2, category = "NAAT", videoId = "same",
                plays = 3,
            ),
        )
        val entries = listOf(
            entry("same", ContentCategory.SONGS),
            entry("same", ContentCategory.NAAT),
            // Duplicate entry: latest state wins, no double.
            entry(
                "same", ContentCategory.SONGS,
                addedAtMs = 2L,
            ),
        )
        val events = listOf(
            AiRecordEvent(
                "same", fullPlays = 4,
                category = ContentCategory.SONGS,
            ),
            AiRecordEvent(
                "same", fullPlays = 1, skips = 2,
                category = ContentCategory.NAAT,
            ),
        )
        val rows = AiRecordPolicy.rows(entries, songs, events)
        assertEquals(2, rows.size)
        val totals = AiRecordPolicy.totals(rows)
        assertEquals(2, totals.total)
        assertEquals(2, totals.inLibrary)
        assertEquals(1, totals.liked)
        assertEquals(10, totals.plays)
        assertEquals(5, totals.fullPlays)
        assertEquals(2, totals.skips)
        assertEquals(0, totals.deleted)
    }

    @Test
    fun `ai record legacy event claimed once not twice`() {
        val entries = listOf(
            entry("same", ContentCategory.SONGS),
            entry("same", ContentCategory.NAAT),
        )
        val events = listOf(
            AiRecordEvent("same", fullPlays = 4, skips = 1),
        )
        val totals = AiRecordPolicy.totals(
            AiRecordPolicy.rows(entries, emptyList(), events),
        )
        assertEquals(4, totals.fullPlays)
        assertEquals(1, totals.skips)
        // Downloaded but missing in its own category: deleted.
        assertEquals(2, totals.deleted)
    }

    @Test
    fun `muted source reachable orphan and visible list`() {
        val muted = listOf(
            AiMutedSource(
                "orphan channel", deletes = 5,
                category = ContentCategory.SONGS, active = true,
            ),
        )
        val scores = AiGeminiIdeasPolicy.sourceScores(
            emptyList(), muted,
        )
        assertEquals(1, scores.size)
        assertTrue(scores.first().muted)
        // Muted never buried below the visible limit.
        val many = (1..8).map {
            AiGeminiIdeasPolicy.SourceScore(
                sourceKey = "s$it",
                category = ContentCategory.SONGS,
                brought = 1, liked = 0, deleted = 0,
                score = 100 - it, muted = it == 8,
            )
        }
        val visible = AiGeminiIdeasPolicy.visibleSourceScores(many)
        assertTrue(visible.any { it.sourceKey == "s8" && it.muted })
        assertEquals(5, visible.size)
    }

    @Test
    fun `tombstone block independent of mute and category`() {
        val stone = AiGeminiIdeasPolicy.tombstoneFor(
            "Deleted Song", "Channel A", 240,
            ContentCategory.SONGS,
        )
        // No mute at all: tombstone alone blocks.
        assertEquals(
            AiGeminiIdeasPolicy.GateBlock.TOMBSTONE,
            AiGeminiIdeasPolicy.gateBlock(
                "Deleted Song", "Channel A", 241,
                ContentCategory.SONGS, listOf(stone), emptySet(),
            ),
        )
        // Same song in Naat: Songs tombstone does not block,
        // and with no mute the gate is clear of tombstone.
        assertTrue(
            AiGeminiIdeasPolicy.gateBlock(
                "Deleted Song", "Channel A", 241,
                ContentCategory.NAAT, listOf(stone), emptySet(),
                userChoseCategory = true,
            ) == null,
        )
        // Mute alone blocks too, independently.
        assertEquals(
            AiGeminiIdeasPolicy.GateBlock.MUTED_SOURCE,
            AiGeminiIdeasPolicy.gateBlock(
                "Other Song", "Channel A", 200,
                ContentCategory.SONGS, emptyList(),
                setOf("SONGS|channel a"),
                userChoseCategory = true,
            ),
        )
    }

    @Test
    fun `legacy tombstone count and clear scoped distinction`() {
        val stones = listOf(
            AiTombstone("a", "x", category = ContentCategory.SONGS),
            AiTombstone("b", "x", category = ContentCategory.SONGS),
            AiTombstone("c", "x", category = ContentCategory.NAAT),
            AiTombstone("d", "x", category = null),
        )
        val counts = AiGeminiIdeasPolicy.tombstoneCounts(
            stones, ContentCategory.SONGS,
        )
        assertEquals(2, counts.scoped)
        assertEquals(1, counts.legacy)
        assertEquals(3, counts.blocking)
        val cleared = AiGeminiIdeasPolicy.clearScopedTombstones(
            stones, ContentCategory.SONGS,
        )
        // Naat scoped + legacy survive a Songs clear.
        assertEquals(listOf("c", "d"), cleared.map { it.titleKey })
    }

    @Test
    fun `session v2 tag round trip v1 plain unchanged`() {
        val plain = SavedPlaybackSession(
            queueIds = listOf(1, 2), currentIndex = 0,
            positionMs = 100, repeatMode = 2,
            shuffleEnabled = true, category = "SONGS",
            savedAtMs = 1_700_000_000_000L,
        )
        val plainRaw = PlaybackSessionPolicy.encode(plain)
        assertTrue(plainRaw.startsWith("1|"))
        assertNull(PlaybackSessionPolicy.decode(plainRaw)?.queueTag)

        val tagged = plain.copy(queueTag = "autodj:5")
        val taggedRaw = PlaybackSessionPolicy.encode(tagged)
        assertTrue(taggedRaw.startsWith("2|"))
        assertEquals(
            "autodj:5",
            PlaybackSessionPolicy.decode(taggedRaw)?.queueTag,
        )
        // Forged tag: queue still restores, plain.
        val forged = taggedRaw.replace("autodj:5", "autodj:12")
        val decoded = PlaybackSessionPolicy.decode(forged)
        assertEquals(listOf(1L, 2L), decoded?.queueIds)
        assertNull(decoded?.queueTag)
        // v1 raw from an old install still decodes.
        assertEquals(
            listOf(1L, 2L),
            PlaybackSessionPolicy.decode(plainRaw)?.queueIds,
        )
    }

    @Test
    fun `session build drops forged tag plan carries strict`() {
        val entries = listOf(
            SessionQueueEntry(1, "SONGS"),
            SessionQueueEntry(2, "SONGS"),
        )
        val forged = PlaybackSessionPolicy.build(
            entries, 0, 0, 2, true, 1_700_000_000_000L,
            queueTag = "aiarc:8",
        )
        assertNull(forged?.queueTag)
        val arc = PlaybackSessionPolicy.build(
            entries, 0, 0, 2, true, 1_700_000_000_000L,
            queueTag = "aiarc:3",
        )
        val plan = PlaybackSessionPolicy.planRestore(
            raw = PlaybackSessionPolicy.encode(arc!!),
            library = listOf(song(1), song(2)),
            nowMs = 1_700_000_000_000L,
        )
        assertEquals("aiarc:3", plan.queueTag)
        assertEquals(listOf(1L, 2L), plan.queue.map { it.id })
        assertFalse(plan.autoPlay)
    }

    @Test
    fun `daily count distinct entries never double eats five`() {
        val entries = listOf(
            entry("a"), entry("a"), entry("b"),
            entry(
                "c", origin = AiSongEntry.ORIGIN_MORE,
                day = "2026-12-26+more",
            ),
        )
        assertEquals(
            3,
            AiSongsPolicy.remainingToday(entries, "2026-12-26"),
        )
    }
}
