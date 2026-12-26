package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.ui.toAutoDjTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * v3.72 Slice A — Queue Resilience: shuffle-off
 * deterministic restoration (Gemini item 5), snapshot
 * atomic recovery (item 9), crossfade/duck smoothing
 * (item 4), AutoDJ artist diversity (enhancement 4).
 * Haptic drop feedback (enhancement 3) is UI wiring in
 * NowPlayingScreen; drag start/swap ticks already existed.
 */
class QueueResilienceV372Test {

    private fun song(
        id: Long,
        title: String = "Track $id",
        category: String = "SONGS",
        uploader: String = "Artist $id",
    ) = Song(
        id = id,
        videoId = "video$id",
        title = title,
        uploader = uploader,
        durationSec = 180,
        filePath = "/tmp/$id.mp3",
        thumbnailPath = null,
        category = category,
    )

    // ---- shuffle-off restoration (item 5) ----

    @Test fun shuffleOffRestoresOriginalOrderNotTitleOrder() {
        val original = listOf(
            song(1, "Zebra"), song(2, "Apple"),
            song(3, "Mango"), song(4, "Banana"),
        )
        val baseline = ShuffleOffRestorationPolicy.capture(original)
        val shuffledUpcoming = listOf(
            original[3], original[1], original[2],
        )
        val restored = ShuffleOffRestorationPolicy
            .restoreUpcoming(shuffledUpcoming, baseline)
        assertEquals(listOf(2L, 3L, 4L), restored?.map { it.id })
    }

    @Test fun restorationIsExactPermutationWithDuplicates() {
        val a = song(1)
        val b = song(2)
        val original = listOf(a, b, a, song(3), b)
        val baseline = ShuffleOffRestorationPolicy.capture(original)
        val upcoming = listOf(b, a, song(3), a, b)
        val restored = ShuffleOffRestorationPolicy
            .restoreUpcoming(upcoming, baseline)
        assertEquals(
            listOf(1L, 2L, 1L, 3L, 2L), restored?.map { it.id },
        )
        assertEquals(
            upcoming.groupingBy { it.id }.eachCount(),
            restored?.groupingBy { it.id }?.eachCount(),
        )
    }

    @Test fun newcomersKeepRelativeOrderAfterRestored() {
        val original = listOf(song(1), song(2), song(3))
        val baseline = ShuffleOffRestorationPolicy.capture(original)
        // 9 and 8 were inserted (Play Next) while shuffled.
        val upcoming = listOf(
            song(9), original[2], song(8), original[1],
        )
        val restored = ShuffleOffRestorationPolicy
            .restoreUpcoming(upcoming, baseline)
        assertEquals(
            listOf(2L, 3L, 9L, 8L), restored?.map { it.id },
        )
    }

    @Test fun removedAndPlayedTracksLeaveBaselineCleanly() {
        val original = (1L..6L).map { song(it) }
        val baseline = ShuffleOffRestorationPolicy.capture(original)
        val upcoming = listOf(original[5], original[3])
        assertEquals(
            listOf(4L, 6L),
            ShuffleOffRestorationPolicy
                .restoreUpcoming(upcoming, baseline)
                ?.map { it.id },
        )
    }

    @Test fun staleBaselineFromAnotherQueueIsRefused() {
        val baseline = ShuffleOffRestorationPolicy.capture(
            listOf(song(1), song(2), song(3)),
        )
        // Mostly tracks the baseline never held.
        assertNull(
            ShuffleOffRestorationPolicy.restoreUpcoming(
                listOf(song(7), song(8), song(9), song(1)),
                baseline,
            ),
        )
        assertNull(
            ShuffleOffRestorationPolicy.restoreUpcoming(
                listOf(song(1), song(2)), null,
            ),
        )
        assertNull(
            ShuffleOffRestorationPolicy.restoreUpcoming(
                emptyList(), baseline,
            ),
        )
    }

    @Test fun categoryOutsideBaselineIsRefused() {
        val baseline = ShuffleOffRestorationPolicy.capture(
            listOf(song(1), song(2), song(3)),
        )
        assertNull(
            ShuffleOffRestorationPolicy.restoreUpcoming(
                listOf(
                    song(2), song(3),
                    song(4, category = "NAAT"),
                ),
                baseline,
            ),
        )
    }

    @Test fun intentionalMixedPlaylistRestoresItsOwnOrder() {
        val original = listOf(
            song(1, category = "SONGS"),
            song(2, category = "NAAT"),
            song(3, category = "QAWWALI"),
            song(4, category = "SONGS"),
        )
        val baseline = ShuffleOffRestorationPolicy.capture(original)
        val upcoming = listOf(original[3], original[1], original[2])
        assertEquals(
            listOf(2L, 3L, 4L),
            ShuffleOffRestorationPolicy
                .restoreUpcoming(upcoming, baseline)
                ?.map { it.id },
        )
    }

    @Test fun titleOrderFallbackIsDeterministic() {
        val upcoming = listOf(
            song(5, "same"), song(2, "Same"), song(9, "apple"),
        )
        assertEquals(
            listOf(9L, 2L, 5L),
            ShuffleOffRestorationPolicy.titleOrder(upcoming)
                .map { it.id },
        )
    }

    @Test fun captureEmptyQueueIsNull() {
        assertNull(ShuffleOffRestorationPolicy.capture(emptyList()))
    }

    // ---- snapshot atomic recovery (item 9) ----

    private val now = 1_700_000_000_000L

    private fun sessionRaw(
        ids: List<Long>,
        savedAtMs: Long = now,
    ): String = PlaybackSessionPolicy.encode(
        SavedPlaybackSession(
            queueIds = ids,
            currentIndex = 0,
            positionMs = 1_000L,
            repeatMode = PlaybackSessionPolicy.MODE_ALL,
            shuffleEnabled = true,
            category = "SONGS",
            savedAtMs = savedAtMs,
        ),
    )

    @Test fun intactPrimaryWinsOverBackup() {
        val primary = sessionRaw(listOf(1, 2))
        val backup = sessionRaw(listOf(3, 4))
        assertEquals(
            primary,
            PlaybackSessionPolicy.chooseSnapshotRaw(
                primary,
                PlaybackSessionPolicy.snapshotChecksum(primary),
                backup,
                PlaybackSessionPolicy.snapshotChecksum(backup),
            ),
        )
    }

    @Test fun truncatedPrimaryFallsBackToLastGood() {
        val primary = sessionRaw(listOf(1, 2, 3))
        val backup = sessionRaw(listOf(7, 8))
        val truncated = primary.dropLast(6)
        assertEquals(
            backup,
            PlaybackSessionPolicy.chooseSnapshotRaw(
                truncated,
                PlaybackSessionPolicy.snapshotChecksum(primary),
                backup,
                PlaybackSessionPolicy.snapshotChecksum(backup),
            ),
        )
    }

    @Test fun zeroBytePrimaryFallsBackToLastGood() {
        val backup = sessionRaw(listOf(7, 8))
        assertEquals(
            backup,
            PlaybackSessionPolicy.chooseSnapshotRaw(
                "",
                "",
                backup,
                PlaybackSessionPolicy.snapshotChecksum(backup),
            ),
        )
    }

    @Test fun parseableButBitFlippedPrimaryIsCaught() {
        val primary = sessionRaw(listOf(11, 22))
        val backup = sessionRaw(listOf(7, 8))
        // Still parses (id 11 -> 19), checksum catches it.
        val flipped = primary.replace("11,22", "19,22")
        assertTrue(PlaybackSessionPolicy.decode(flipped) != null)
        assertEquals(
            backup,
            PlaybackSessionPolicy.chooseSnapshotRaw(
                flipped,
                PlaybackSessionPolicy.snapshotChecksum(primary),
                backup,
                PlaybackSessionPolicy.snapshotChecksum(backup),
            ),
        )
    }

    @Test fun bothDamagedKeepsPrimaryForCorruptStatus() {
        assertEquals(
            "garbage",
            PlaybackSessionPolicy.chooseSnapshotRaw(
                "garbage", "x", "also-bad", "y",
            ),
        )
        assertEquals(
            "",
            PlaybackSessionPolicy.chooseSnapshotRaw(
                "", "", "", "",
            ),
        )
        assertEquals(
            "",
            PlaybackSessionPolicy.chooseSnapshotRaw(
                null, null, null, null,
            ),
        )
    }

    @Test fun legacySnapshotWithoutChecksumStillReads() {
        val legacy = sessionRaw(listOf(1, 2))
        assertTrue(
            PlaybackSessionPolicy.isIntactSnapshot(legacy, ""),
        )
        assertTrue(
            PlaybackSessionPolicy.isIntactSnapshot(legacy, null),
        )
        assertEquals(
            legacy,
            PlaybackSessionPolicy.chooseSnapshotRaw(
                legacy, "", sessionRaw(listOf(9)), "",
            ),
        )
    }

    @Test fun expiredIntactPrimaryNeverResurrectsBackup() {
        val expired = sessionRaw(
            listOf(1, 2),
            savedAtMs = now - PlaybackSessionPolicy.MAX_AGE_MS - 1,
        )
        val backup = sessionRaw(listOf(7, 8))
        val chosen = PlaybackSessionPolicy.chooseSnapshotRaw(
            expired,
            PlaybackSessionPolicy.snapshotChecksum(expired),
            backup,
            PlaybackSessionPolicy.snapshotChecksum(backup),
        )
        assertEquals(expired, chosen)
        val plan = PlaybackSessionPolicy.planRestore(
            raw = chosen,
            library = listOf(song(1), song(2), song(7), song(8)),
            nowMs = now,
        )
        assertEquals(PlaybackRestoreStatus.EXPIRED, plan.status)
    }

    @Test fun fallbackSnapshotRestoresQueue() {
        val backup = sessionRaw(listOf(7, 8))
        val chosen = PlaybackSessionPolicy.chooseSnapshotRaw(
            "1|broken", "zzz", backup,
            PlaybackSessionPolicy.snapshotChecksum(backup),
        )
        val plan = PlaybackSessionPolicy.planRestore(
            raw = chosen,
            library = listOf(song(7), song(8)),
            nowMs = now,
        )
        assertEquals(PlaybackRestoreStatus.RESTORED, plan.status)
        assertEquals(listOf(7L, 8L), plan.queue.map { it.id })
        assertFalse(plan.autoPlay)
    }

    @Test fun checksumIsStableAndContentSensitive() {
        assertEquals(
            PlaybackSessionPolicy.snapshotChecksum("abc"),
            PlaybackSessionPolicy.snapshotChecksum("abc"),
        )
        assertTrue(
            PlaybackSessionPolicy.snapshotChecksum("abc") !=
                PlaybackSessionPolicy.snapshotChecksum("abd"),
        )
    }

    // ---- crossfade / duck smoothing (item 4) ----

    @Test fun smoothedProgressNeverRunsBackwards() {
        assertEquals(
            0.5f,
            CrossfadePolicy.smoothedProgress(0.5f, 0.2f, 5_000L),
            0.0001f,
        )
    }

    @Test fun smoothedProgressCapsJumpThenCatchesUp() {
        // Fade started late / overlap buffered: raw progress
        // already 0.4 on a 3 s fade, gains glide onto it.
        var progress = 0f
        val seen = mutableListOf<Float>()
        repeat(20) {
            progress = CrossfadePolicy.smoothedProgress(
                progress, 0.4f, durationMs = 3_000L,
            )
            seen += progress
        }
        assertTrue(seen.first() < 0.1f)
        assertEquals(0.4f, seen.last(), 0.0001f)
        assertTrue(
            seen.zipWithNext().all { (a, b) -> b >= a },
        )
        // No single step jumps the gain audibly.
        val maxStep = seen.zipWithNext()
            .maxOf { (a, b) -> b - a }
        assertTrue(maxStep <= 0.051f)
    }

    @Test fun smoothedProgressNormalStepReachesRawCurve() {
        // On-time fade: 50 ms step on 5 s, raw advance is
        // one step's worth and passes through untouched.
        assertEquals(
            0.21f,
            CrossfadePolicy.smoothedProgress(
                0.20f, 0.21f, durationMs = 5_000L,
            ),
            0.0001f,
        )
        assertEquals(
            1f,
            CrossfadePolicy.smoothedProgress(0.9f, 1f, 0L),
            0.0001f,
        )
    }

    @Test fun volumeRampDuckAndRestoreAreSmoothAndExact() {
        val duck = VolumeRampPolicy.steps(1f, 0.2f)
        assertTrue(duck.isNotEmpty())
        assertEquals(0.2f, duck.last(), 0.0001f)
        assertTrue(duck.all { it in 0f..1f })
        assertTrue(
            duck.zipWithNext().all { (a, b) -> b < a },
        )
        // Largest single write is a small fraction of the
        // whole 0.8 drop (the old code wrote it in one step).
        val maxDrop = (listOf(1f) + duck).zipWithNext()
            .maxOf { (a, b) -> a - b }
        assertTrue(maxDrop < 0.2f)

        val restore = VolumeRampPolicy.steps(0.2f, 1f)
        assertEquals(1f, restore.last(), 0.0001f)
        assertTrue(
            restore.zipWithNext().all { (a, b) -> b > a },
        )
    }

    @Test fun volumeRampNoOpAndBogusInputs() {
        assertTrue(VolumeRampPolicy.steps(0.5f, 0.5f).isEmpty())
        assertTrue(
            VolumeRampPolicy.steps(Float.NaN, 0f).isEmpty(),
        )
        val clamped = VolumeRampPolicy.steps(2f, -1f)
        assertEquals(0f, clamped.last(), 0.0001f)
        assertTrue(clamped.all { it in 0f..1f })
        assertTrue(
            abs(
                VolumeRampPolicy.RAMP_DURATION_MS -
                    VolumeRampPolicy.RAMP_STEP_MS *
                    VolumeRampPolicy.steps(0f, 1f).size,
            ) < VolumeRampPolicy.RAMP_STEP_MS,
        )
    }

    // ---- AutoDJ artist diversity (enhancement 4) ----

    private fun djTrack(
        id: Long,
        artist: String,
        bpm: Float? = 100f,
        energy: Float? = 0.5f,
        category: ContentCategory = ContentCategory.SONGS,
    ) = AutoDjTrack(
        id = id,
        category = category,
        bpm = bpm,
        energy = energy,
        confidence = 0.9f,
        artist = artist,
    )

    private fun maxRun(tracks: List<AutoDjTrack>): Int {
        var best = 0
        var run = 0
        var last: String? = null
        for (track in tracks) {
            val artist = track.artist.trim().lowercase()
                .ifEmpty { null }
            run = if (artist != null && artist == last) {
                run + 1
            } else {
                if (artist == null) 0 else 1
            }
            last = artist
            best = maxOf(best, run)
        }
        return best
    }

    @Test fun diversityCapsSameArtistAtTwo() {
        val ordered = listOf(
            djTrack(1, "A"), djTrack(2, "A"), djTrack(3, "A"),
            djTrack(4, "B"), djTrack(5, "A"), djTrack(6, "A"),
            djTrack(7, "A"), djTrack(8, "C"),
        )
        val repaired = AutoDjPolicy.applyArtistDiversity(ordered)
        assertEquals(
            ordered.map { it.id }.sorted(),
            repaired.map { it.id }.sorted(),
        )
        assertTrue(maxRun(repaired) <= 2)
        // Opener never moves.
        assertEquals(1L, repaired.first().id)
    }

    @Test fun diversityAllowsRunWhenOnlyOneArtistRemains() {
        val ordered = (1L..5L).map { djTrack(it, "Solo") }
        val repaired = AutoDjPolicy.applyArtistDiversity(ordered)
        assertEquals(
            ordered.map { it.id }, repaired.map { it.id },
        )
    }

    @Test fun diversityBlankArtistNeverBlocks() {
        val ordered = listOf(
            djTrack(1, ""), djTrack(2, "  "), djTrack(3, ""),
            djTrack(4, "A"),
        )
        assertEquals(
            ordered.map { it.id },
            AutoDjPolicy.applyArtistDiversity(ordered)
                .map { it.id },
        )
    }

    @Test fun diversityArtistMatchIgnoresCaseAndSpaces() {
        val ordered = listOf(
            djTrack(1, "Nusrat Fateh Ali"),
            djTrack(2, "nusrat  fateh ali"),
            djTrack(3, " NUSRAT FATEH ALI "),
            djTrack(4, "Abida Parveen"),
        )
        val repaired = AutoDjPolicy.applyArtistDiversity(ordered)
        assertEquals(4L, repaired[2].id)
        assertTrue(maxRun(repaired) <= 2)
    }

    @Test fun diversityCarriesRunAcrossSegmentSeam() {
        val unknownSegment = listOf(
            djTrack(10, "A", bpm = null),
            djTrack(11, "B", bpm = null),
        )
        val repaired = AutoDjPolicy.applyArtistDiversity(
            unknownSegment,
            initialRunArtist = "a",
            initialRunCount = 2,
        )
        assertEquals(listOf(11L, 10L), repaired.map { it.id })
    }

    @Test fun planNeverRunsArtistThriceWhenAlternativeExists() {
        // Same tempo/energy: ordering alone would happily
        // chain one artist; the safeguard must break it.
        val pool = listOf(
            djTrack(1, "A"), djTrack(2, "A"), djTrack(3, "A"),
            djTrack(4, "A"), djTrack(5, "B"), djTrack(6, "C"),
            djTrack(7, "A"), djTrack(8, "B"),
        )
        for (mode in AutoDjMode.entries) {
            val plan = AutoDjPolicy.plan(
                pool, AutoDjSource.SONGS, mode,
            )
            assertEquals(pool.size, plan.tracks.size)
            assertTrue(
                "$mode run ${maxRun(plan.tracks)}",
                maxRun(plan.tracks) <= 2,
            )
            assertTrue(
                plan.tracks.all {
                    it.category == ContentCategory.SONGS
                },
            )
        }
    }

    @Test fun planDiversityKeepsUnknownAtEndAndSelection() {
        val pool = listOf(
            djTrack(1, "A"), djTrack(2, "A"), djTrack(3, "A"),
            djTrack(4, "B"),
            djTrack(5, "A", bpm = null),
            djTrack(6, "C", bpm = null),
            djTrack(7, "A", bpm = null),
        )
        val plan = AutoDjPolicy.plan(
            pool, AutoDjSource.SONGS, AutoDjMode.LONG_DRIVE,
            limit = 6,
        )
        assertEquals(6, plan.tracks.size)
        assertEquals(4, plan.knownTempo)
        assertEquals(2, plan.unknownTempo)
        // Unknown segment stays at the end.
        assertTrue(plan.tracks.take(4).all { it.known })
        assertTrue(plan.tracks.drop(4).none { it.known })
        assertTrue(maxRun(plan.tracks) <= 2)
    }

    @Test fun songToAutoDjTrackCarriesArtist() {
        val track = song(1, uploader = "Abida Parveen")
            .copy(djBpm = 100f, djEnergy = 0.5f)
            .toAutoDjTrack()
        assertEquals("Abida Parveen", track?.artist)
    }
}
