package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.data.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v3.71 Truth, Boundary & Flow — playback slice (core 5-7):
 * service restore preserves the queue tag, queue edits exit
 * Auto-DJ/Arc explicitly, live state is derived from live
 * items, external intentional queues need the exact same
 * library tag + exact membership, and AI outcomes classify
 * internal advances as full, errors as neutral and manual
 * moves as skips with played-segment percent. Categories
 * never mix; an intentional mixed playlist is preserved
 * exactly.
 */
class PlaybackBoundaryV371Test {

    private fun song(id: Long, category: String) = Song(
        id = id,
        videoId = "video$id",
        title = "Track $id",
        uploader = "Artist",
        durationSec = 180,
        filePath = "/tmp/$id.mp3",
        thumbnailPath = null,
        category = category,
    )

    // ---- core 5: service restore preserves queueTag ----

    @Test fun restoreQueueSourceKeepsStrictTagOnly() {
        // Bluetooth / play / resumption stamp exactly this.
        assertEquals(
            "autodj:5",
            LiveQueueTagPolicy.restoreQueueSource("autodj:5"),
        )
        assertEquals(
            "aiarc:3",
            LiveQueueTagPolicy.restoreQueueSource("aiarc:3"),
        )
        assertNull(LiveQueueTagPolicy.restoreQueueSource(null))
        // Forged/stale tags never ride back in.
        assertNull(
            LiveQueueTagPolicy.restoreQueueSource("autodj:12"),
        )
        assertNull(
            LiveQueueTagPolicy.restoreQueueSource("aiarc:8"),
        )
        assertNull(
            LiveQueueTagPolicy.restoreQueueSource("library:5"),
        )
    }

    @Test fun restoredPlanTagSurvivesToLiveItems() {
        val library = listOf(
            song(1, "SONGS"), song(2, "SONGS"), song(3, "NAAT"),
        )
        val session = PlaybackSessionPolicy.build(
            entries = listOf(
                SessionQueueEntry(1, "SONGS"),
                SessionQueueEntry(2, "SONGS"),
            ),
            currentIndex = 0,
            positionMs = 4_000L,
            repeatMode = PlaybackSessionPolicy.MODE_ALL,
            shuffleEnabled = false,
            savedAtMs = 1_000_000L,
            queueTag = "autodj:8",
        )!!
        val plan = PlaybackSessionPolicy.planRestore(
            raw = PlaybackSessionPolicy.encode(session),
            library = library,
            nowMs = 1_000_000L,
        )
        assertEquals(
            PlaybackRestoreStatus.RESTORED, plan.status,
        )
        assertEquals("autodj:8", plan.queueTag)
        // The service stamps restoreQueueSource on every
        // item; the live derivation then reads it back.
        val stamped = plan.queue.map {
            LiveQueueTagPolicy.restoreQueueSource(plan.queueTag)
        }
        assertEquals("autodj:8", LiveQueueTagPolicy.derive(stamped))
        assertTrue(LiveQueueTagPolicy.autoDjActive(stamped))
    }

    // ---- core 6: live derived state ----

    @Test fun liveTagDerivedFromItemsOnly() {
        assertEquals(
            "autodj:3",
            LiveQueueTagPolicy.derive(
                listOf("autodj:3", "autodj:3"),
            ),
        )
        assertEquals(
            "aiarc:3",
            LiveQueueTagPolicy.derive(listOf("aiarc:3")),
        )
        // One untagged insert ends the tag truthfully.
        assertNull(
            LiveQueueTagPolicy.derive(
                listOf("autodj:3", null, "autodj:3"),
            ),
        )
        // Disagreement, browse sources and empty are plain.
        assertNull(
            LiveQueueTagPolicy.derive(
                listOf("autodj:3", "aiarc:3"),
            ),
        )
        assertNull(
            LiveQueueTagPolicy.derive(
                listOf("library:5", "library:5"),
            ),
        )
        assertNull(LiveQueueTagPolicy.derive(emptyList()))
        assertNull(
            LiveQueueTagPolicy.derive(listOf("autodj:05")),
        )
    }

    @Test fun autoDjActiveFollowsLiveTagTransitions() {
        // Service-started Auto-DJ, then a queue-edit exit,
        // then an Arc: active follows the items each time.
        assertTrue(
            LiveQueueTagPolicy.autoDjActive(
                listOf("autodj:5", "autodj:5"),
            ),
        )
        assertFalse(
            LiveQueueTagPolicy.autoDjActive(
                listOf(null, null),
            ),
        )
        assertFalse(
            LiveQueueTagPolicy.autoDjActive(
                listOf("aiarc:3", "aiarc:3"),
            ),
        )
        assertFalse(LiveQueueTagPolicy.autoDjActiveForTag(null))
        assertTrue(
            LiveQueueTagPolicy.autoDjActiveForTag("autodj:8"),
        )
    }

    // ---- core 6: queue edits explicit exit or refuse ----

    @Test fun queueEditsExitTaggedQueueExplicitly() {
        for (tag in listOf("autodj:3", "autodj:5", "aiarc:3")) {
            for (kind in listOf(
                QueueEditKind.INSERT,
                QueueEditKind.MOVE,
                QueueEditKind.REMOVE,
                QueueEditKind.CLEAR_UPCOMING,
            )) {
                assertEquals(
                    "$tag $kind",
                    QueueEditDecision.EXIT_TAG_THEN_EDIT,
                    QueueEditPolicy.decide(tag, kind),
                )
            }
            // Navigation preserves the remaining plan.
            assertEquals(
                QueueEditDecision.PRESERVE_TAG,
                QueueEditPolicy.decide(tag, QueueEditKind.JUMP),
            )
        }
    }

    @Test fun queueEditsPlainQueueUnchanged() {
        for (kind in QueueEditKind.entries) {
            assertEquals(
                QueueEditDecision.ALLOW_PLAIN,
                QueueEditPolicy.decide(null, kind),
            )
            // A library source is not a DJ/Arc tag: the
            // intentional playlist edits as before.
            assertEquals(
                QueueEditDecision.ALLOW_PLAIN,
                QueueEditPolicy.decide("library:5", kind),
            )
        }
    }

    @Test fun crossCategoryInsertRefusedBeforeAnyExit() {
        // Naat into a Songs Auto-DJ: refused, tag untouched.
        assertEquals(
            QueueEditDecision.REFUSE_CATEGORY,
            QueueEditPolicy.decide(
                "autodj:5",
                QueueEditKind.INSERT,
                insertCategoryAllowed = false,
            ),
        )
        assertEquals(
            QueueEditDecision.REFUSE_CATEGORY,
            QueueEditPolicy.decide(
                "aiarc:3",
                QueueEditKind.INSERT,
                insertCategoryAllowed = false,
            ),
        )
        assertEquals(
            QueueEditDecision.REFUSE_CATEGORY,
            QueueEditPolicy.decide(
                null,
                QueueEditKind.INSERT,
                insertCategoryAllowed = false,
            ),
        )
        // The category guard itself: one-section queues take
        // only their section; intentional mixed takes any.
        val songsQueue = listOf(song(1, "SONGS"), song(2, "SONGS"))
        assertFalse(
            canInsertIntoQueue(songsQueue, song(3, "NAAT")),
        )
        assertTrue(
            canInsertIntoQueue(songsQueue, song(3, "SONGS")),
        )
        val mixed = listOf(song(1, "SONGS"), song(2, "NAAT"))
        assertTrue(canInsertIntoQueue(mixed, song(3, "QAWWALI")))
    }

    // ---- core 6: external intentional exactness ----

    @Test fun externalIntentionalExactTagAndMembership() {
        val libraryIds = listOf(1L, 2L, 3L)
        val sources = listOf("library:7", "library:7", "library:7")
        // Exact membership, requested order preserved by the
        // caller (a reordered exact list is still exact).
        assertEquals(
            7L,
            ExternalIntentionalPolicy.exactIntentionalLibraryId(
                sources, listOf(1L, 2L, 3L), libraryIds,
            ),
        )
        assertEquals(
            7L,
            ExternalIntentionalPolicy.exactIntentionalLibraryId(
                sources, listOf(3L, 1L, 2L), libraryIds,
            ),
        )
        // The mixed playlist itself survives untouched.
        val mixed = listOf(
            song(1, "SONGS"), song(2, "NAAT"), song(3, "QAWWALI"),
        )
        assertEquals(
            listOf(3L, 1L, 2L),
            scopeExternalQueue(
                listOf(mixed[2], mixed[0], mixed[1]),
                startIndex = 0,
                intentional = true,
            ).map { it.id },
        )
    }

    @Test fun externalIntentionalRejectsInexactClaims() {
        val libraryIds = listOf(1L, 2L, 3L)
        fun exact(
            sources: List<String?>,
            requested: List<Long?>,
        ) = ExternalIntentionalPolicy.exactIntentionalLibraryId(
            sources, requested, libraryIds,
        )
        // One tagged item never vouches for the rest.
        assertNull(
            exact(
                listOf("library:7", null, null),
                listOf(1L, 2L, 3L),
            ),
        )
        // A different library's tag breaks the claim.
        assertNull(
            exact(
                listOf("library:7", "library:7", "library:9"),
                listOf(1L, 2L, 3L),
            ),
        )
        // Section/search sources are not intentional claims.
        assertNull(
            exact(
                listOf("section:SONGS", "section:SONGS"),
                listOf(1L, 2L),
            ),
        )
        // Subset, extra, duplicate and non-member all fail.
        assertNull(
            exact(
                listOf("library:7", "library:7"),
                listOf(1L, 2L),
            ),
        )
        assertNull(
            exact(
                listOf(
                    "library:7", "library:7",
                    "library:7", "library:7",
                ),
                listOf(1L, 2L, 3L, 4L),
            ),
        )
        assertNull(
            exact(
                listOf("library:7", "library:7", "library:7"),
                listOf(1L, 1L, 2L),
            ),
        )
        assertNull(
            exact(
                listOf("library:7", "library:7", "library:7"),
                listOf(1L, 2L, 99L),
            ),
        )
        assertNull(
            exact(
                listOf("library:7", "library:7", "library:7"),
                listOf(1L, 2L, null),
            ),
        )
        // Forged node ids are not libraries.
        for (forged in listOf(
            "library:0", "library:05", "library:-7",
            "library:7 ", "library:", "library:7x",
        )) {
            assertNull(
                forged,
                ExternalIntentionalPolicy.libraryIdOf(forged),
            )
            assertNull(
                exact(
                    listOf(forged, forged, forged),
                    listOf(1L, 2L, 3L),
                ),
            )
        }
    }

    @Test fun externalSingleTapExpandsOnlyForMember() {
        val libraryIds = listOf(1L, 2L, 3L)
        assertEquals(
            7L,
            ExternalIntentionalPolicy.singleMemberLibraryId(
                "library:7", 2L, libraryIds,
            ),
        )
        // Tagged with a library it does not belong to: no
        // expansion, no mixing — section scope instead.
        assertNull(
            ExternalIntentionalPolicy.singleMemberLibraryId(
                "library:7", 99L, libraryIds,
            ),
        )
        assertNull(
            ExternalIntentionalPolicy.singleMemberLibraryId(
                "library:07", 2L, libraryIds,
            ),
        )
        assertNull(
            ExternalIntentionalPolicy.singleMemberLibraryId(
                null, 2L, libraryIds,
            ),
        )
    }

    @Test fun externalInexactMixedScopesToOneSection() {
        val mixed = listOf(
            song(1, "SONGS"), song(2, "NAAT"), song(3, "SONGS"),
        )
        // Not exact intentional => start section only.
        assertEquals(
            listOf(1L, 3L),
            scopeExternalQueueForRequest(
                mixed, listOf(1L, 2L, 3L),
                startIndex = 0, intentional = false,
            ).map { it.id },
        )
        assertEquals(
            listOf(2L),
            scopeExternalQueueForRequest(
                mixed, listOf(1L, 2L, 3L),
                startIndex = 1, intentional = false,
            ).map { it.id },
        )
    }

    // ---- core 7: internal advance outcome ----

    @Test fun internalAdvanceIsFullNeverSkip() {
        // Crossfade hand-over and outro advance arrive as
        // SEEK transitions; the internal flag makes them FULL.
        for (kind in listOf(
            AiTransitionKind.SEEK,
            AiTransitionKind.AUTO,
            AiTransitionKind.ENDED,
        )) {
            val outcome = AiOutcomePolicy.outcome(
                kind,
                previousSongId = 1L,
                newSongId = 2L,
                internalAdvance = true,
                playedMs = 170_000L,
                segmentPercent = 94,
            )!!
            assertEquals(AiOutcomeKind.FULL, outcome.kind)
            assertEquals(94, outcome.percent) // v4.17 asal segment
        }
        // Natural end / repeat wrap are full without a flag.
        assertEquals(
            AiOutcomeKind.FULL,
            AiOutcomePolicy.classify(
                AiTransitionKind.AUTO, 1L, 2L,
                playedMs = 180_000L,
            ),
        )
        assertEquals(
            AiOutcomeKind.FULL,
            AiOutcomePolicy.classify(
                AiTransitionKind.REPEAT, 1L, 1L,
                playedMs = 180_000L,
            ),
        )
        assertEquals(
            AiOutcomeKind.FULL,
            AiOutcomePolicy.classify(
                AiTransitionKind.ENDED, 1L, null,
                playedMs = 180_000L,
            ),
        )
    }

    @Test fun errorAdvanceIsNeutral() {
        val outcome = AiOutcomePolicy.outcome(
            AiTransitionKind.SEEK,
            previousSongId = 1L,
            newSongId = 2L,
            errorAdvance = true,
            playedMs = 5_000L,
            segmentPercent = 2,
        )!!
        assertEquals(AiOutcomeKind.NEUTRAL, outcome.kind)
        assertEquals(-1, outcome.percent)
        // Error wins even over an internal flag pairing.
        assertEquals(
            AiOutcomeKind.NEUTRAL,
            AiOutcomePolicy.classify(
                AiTransitionKind.SEEK, 1L, 2L,
                internalAdvance = true,
                errorAdvance = true,
                playedMs = 5_000L,
            ),
        )
    }

    @Test fun manualMoveIsSkipOnlyWhenSounded() {
        val skip = AiOutcomePolicy.outcome(
            AiTransitionKind.SEEK,
            previousSongId = 1L,
            newSongId = 2L,
            playedMs = 18_000L,
            segmentPercent = 10,
        )!!
        assertEquals(AiOutcomeKind.SKIP, skip.kind)
        assertEquals(10, skip.percent)
        // Starting another queue/stream is a manual move too.
        assertEquals(
            AiOutcomeKind.SKIP,
            AiOutcomePolicy.classify(
                AiTransitionKind.PLAYLIST_CHANGED, 1L, null,
                playedMs = 18_000L,
            ),
        )
        // Never sounded (paused restored track abandoned):
        // neutral, no early-skip penalty.
        assertEquals(
            AiOutcomeKind.NEUTRAL,
            AiOutcomePolicy.classify(
                AiTransitionKind.SEEK, 1L, 2L, playedMs = 0L,
            ),
        )
        assertEquals(
            AiOutcomeKind.NEUTRAL,
            AiOutcomePolicy.classify(
                AiTransitionKind.PLAYLIST_CHANGED, 1L, 2L,
                playedMs = 0L,
            ),
        )
        // Same-song restart/rebuild is never a skip.
        assertEquals(
            AiOutcomeKind.NEUTRAL,
            AiOutcomePolicy.classify(
                AiTransitionKind.SEEK, 1L, 1L,
                playedMs = 18_000L,
            ),
        )
        assertEquals(
            AiOutcomeKind.NEUTRAL,
            AiOutcomePolicy.classify(
                AiTransitionKind.PLAYLIST_CHANGED, 1L, 1L,
                playedMs = 18_000L,
            ),
        )
        assertNull(
            AiOutcomePolicy.outcome(
                AiTransitionKind.SEEK, null, 2L,
            ),
        )
    }

    @Test fun sameTrackRebuildCarriesSegmentsRestartDoesNot() {
        assertTrue(
            AiOutcomePolicy.carrySegments(
                AiTransitionKind.PLAYLIST_CHANGED,
                1L, 1L,
                previousPositionMs = 60_000L,
                newPositionMs = 60_400L,
            ),
        )
        // Restart from the beginning: fresh instance.
        assertFalse(
            AiOutcomePolicy.carrySegments(
                AiTransitionKind.PLAYLIST_CHANGED,
                1L, 1L,
                previousPositionMs = 60_000L,
                newPositionMs = 0L,
            ),
        )
        // A different track never carries.
        assertFalse(
            AiOutcomePolicy.carrySegments(
                AiTransitionKind.PLAYLIST_CHANGED,
                1L, 2L,
                previousPositionMs = 60_000L,
                newPositionMs = 60_000L,
            ),
        )
    }

    // ---- core 7: played media segments, not wall clock ----

    @Test fun percentFromSegmentsIgnoresPausedWallClock() {
        val tracker = PlayedSegmentTracker()
        tracker.start(
            songId = 1L, durationMs = 100_000L,
            positionMs = 0L, isPlaying = true, nowMs = 0L,
        )
        // 10s of media over 10s of samples.
        tracker.sample(
            1L, 100_000L, positionMs = 10_000L,
            isPlaying = true, nowMs = 10_000L,
        )
        // Paused for an hour of wall clock: nothing added.
        tracker.sample(
            1L, 100_000L, positionMs = 10_000L,
            isPlaying = false, nowMs = 10_000L,
        )
        tracker.sample(
            1L, 100_000L, positionMs = 10_000L,
            isPlaying = false, nowMs = 3_610_000L,
        )
        assertEquals(10_000L, tracker.playedMs())
        assertEquals(10, tracker.percent())
        // Resume and hear 10s more: 20% total, not 100%.
        tracker.sample(
            1L, 100_000L, positionMs = 10_000L,
            isPlaying = true, nowMs = 3_610_000L,
        )
        tracker.sample(
            1L, 100_000L, positionMs = 20_000L,
            isPlaying = true, nowMs = 3_620_000L,
        )
        assertEquals(20_000L, tracker.playedMs())
        assertEquals(20, tracker.percent())
    }

    @Test fun segmentsUnionSeeksAndRehearing() {
        val tracker = PlayedSegmentTracker()
        tracker.start(
            songId = 1L, durationMs = 100_000L,
            positionMs = 0L, isPlaying = true, nowMs = 0L,
        )
        tracker.sample(
            1L, 100_000L, positionMs = 30_000L,
            isPlaying = true, nowMs = 30_000L,
        )
        // Seek forward: 30-80 jumped over, not played.
        tracker.onSeek(
            oldPositionMs = 30_000L,
            newPositionMs = 80_000L,
            isPlaying = true, nowMs = 30_000L,
        )
        tracker.sample(
            1L, 100_000L, positionMs = 90_000L,
            isPlaying = true, nowMs = 40_000L,
        )
        // Seek back and re-hear 10-20: counts once.
        tracker.onSeek(
            oldPositionMs = 90_000L,
            newPositionMs = 10_000L,
            isPlaying = true, nowMs = 40_000L,
        )
        tracker.sample(
            1L, 100_000L, positionMs = 20_000L,
            isPlaying = true, nowMs = 50_000L,
        )
        // Union: 0-30 + 80-90 = 40s of 100s.
        assertEquals(40_000L, tracker.playedMs())
        assertEquals(40, tracker.percent())
    }

    @Test fun segmentsClipToSkipRangeAndSpeedIsMedia() {
        val tracker = PlayedSegmentTracker()
        // Effective range 10s..90s of a 100s track.
        tracker.start(
            songId = 1L, durationMs = 100_000L,
            rangeStartMs = 10_000L, rangeEndMs = 90_000L,
            positionMs = 10_000L, isPlaying = true, nowMs = 0L,
        )
        // At 2x, 20s of media pass in 10s of samples.
        tracker.sample(
            1L, 100_000L,
            rangeStartMs = 10_000L, rangeEndMs = 90_000L,
            positionMs = 30_000L,
            isPlaying = true, speed = 2f, nowMs = 10_000L,
        )
        assertEquals(20_000L, tracker.playedMs())
        // 20s of the 80s effective range = 25%.
        assertEquals(25, tracker.percent())
        // Hearing into the outro tail adds nothing past 90s.
        tracker.onSeek(
            oldPositionMs = 30_000L,
            newPositionMs = 85_000L,
            isPlaying = true, nowMs = 10_000L,
        )
        tracker.sample(
            1L, 100_000L,
            rangeStartMs = 10_000L, rangeEndMs = 90_000L,
            positionMs = 95_000L,
            isPlaying = true, nowMs = 20_000L,
        )
        // 10-30 (20s) + 85-90 (5s) = 25s of 80s = 31%.
        assertEquals(25_000L, tracker.playedMs())
        assertEquals(31, tracker.percent())
    }

    @Test fun segmentPercentUnknownDurationAndCarry() {
        val tracker = PlayedSegmentTracker()
        tracker.start(
            songId = 1L, durationMs = 0L,
            positionMs = 0L, isPlaying = true, nowMs = 0L,
        )
        tracker.sample(
            1L, 0L, positionMs = 5_000L,
            isPlaying = true, nowMs = 5_000L,
        )
        assertEquals(5_000L, tracker.playedMs())
        assertEquals(-1, tracker.percent())
        // Carry-over keeps segments across a rebuild.
        tracker.carryOver(
            durationMs = 100_000L,
            positionMs = 5_000L,
            isPlaying = true, nowMs = 5_000L,
        )
        tracker.sample(
            1L, 100_000L, positionMs = 15_000L,
            isPlaying = true, nowMs = 15_000L,
        )
        assertEquals(15_000L, tracker.playedMs())
        assertEquals(15, tracker.percent())
        // A sample for another song never pollutes it.
        tracker.sample(
            2L, 100_000L, positionMs = 90_000L,
            isPlaying = true, nowMs = 16_000L,
        )
        assertEquals(15_000L, tracker.playedMs())
        tracker.clear()
        assertNull(tracker.songId)
        assertEquals(0L, tracker.playedMs())
    }

    @Test fun sameTrackRebuildKeepsRepeatCount() {
        // Queue-edit exit / shuffle / Stop Auto-DJ rebuild the
        // same track in place: the counted repeat survives.
        val counter = RepeatCounter()
        counter.setTarget(3, 1L, RepeatCounter.MODE_ALL)
        counter.onRepeatTransition(1L)
        assertEquals(
            RepeatModeAction.NONE,
            counter.onPlaylistChanged(1L),
        )
        assertTrue(counter.isActive)
        assertEquals(1, counter.completed)
        // A genuinely new queue still cancels it.
        assertEquals(
            RepeatModeAction.RESTORE_FALLBACK,
            counter.onPlaylistChanged(5L),
        )
        assertFalse(counter.isActive)
    }

    @Test fun closeAtExactSeekAwayPosition() {
        val tracker = PlayedSegmentTracker()
        tracker.start(
            songId = 1L, durationMs = 100_000L,
            positionMs = 0L, isPlaying = true, nowMs = 0L,
        )
        tracker.sample(
            1L, 100_000L, positionMs = 19_800L,
            isPlaying = true, nowMs = 19_800L,
        )
        // Manual Next at exactly 20s: percent is 20, not the
        // last sample's 19.
        tracker.closeAt(20_000L, nowMs = 20_000L)
        assertEquals(20_000L, tracker.playedMs())
        assertEquals(20, tracker.percent())
    }

    @Test fun crossfadeOverlapSeedCountsIncomingHead() {
        // The incoming track sounded 0-5s on the overlap
        // player before the main player transitioned to it.
        val tracker = PlayedSegmentTracker()
        tracker.start(
            songId = 2L, durationMs = 100_000L,
            positionMs = 5_000L, isPlaying = true, nowMs = 0L,
            heardFromMs = 0L,
        )
        tracker.sample(
            2L, 100_000L, positionMs = 15_000L,
            isPlaying = true, nowMs = 10_000L,
        )
        assertEquals(15_000L, tracker.playedMs())
        assertEquals(15, tracker.percent())
    }
}
