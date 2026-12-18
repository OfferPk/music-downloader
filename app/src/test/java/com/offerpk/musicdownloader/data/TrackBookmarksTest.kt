package com.offerpk.musicdownloader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure bookmark / chapter / A–B-loop rules (v2.79): sanitising,
 * clamping, duplicate detection, add-only backup merge, chapter
 * navigation, timestamp parsing and the loop decision — including
 * the category-safety rule that a bookmark or loop from one section
 * (Songs / Naat / Qawwali) or track can never act on another.
 */
class TrackBookmarksTest {

    private fun bookmark(
        id: Long = 0,
        songId: Long = 7L,
        positionMs: Long = 60_000L,
        endPositionMs: Long? = null,
        title: String = "Chapter one",
        note: String = "",
        kind: BookmarkKind = BookmarkKind.CHAPTER,
        category: String = "NAAT",
        createdAt: Long = 1_000L,
    ) = TrackBookmark(
        id = id,
        songId = songId,
        positionMs = positionMs,
        endPositionMs = endPositionMs,
        title = title,
        note = note,
        kind = kind.name,
        category = category,
        createdAt = createdAt,
        updatedAt = createdAt,
    )

    @Test fun titleAndNoteAreSanitised() {
        assertEquals(
            "Ya Nabi salaam",
            BookmarkPolicy.sanitizeTitle("  Ya   Nabi\n salaam  "),
        )
        assertEquals(
            "line one\nline two",
            BookmarkPolicy.sanitizeNote(" line one\nline two "),
        )
        assertEquals(
            BookmarkPolicy.MAX_TITLE_LENGTH,
            BookmarkPolicy.sanitizeTitle("x".repeat(200)).length,
        )
        assertEquals(
            BookmarkPolicy.MAX_NOTE_LENGTH,
            BookmarkPolicy.sanitizeNote("y".repeat(900)).length,
        )
        assertEquals("", BookmarkPolicy.sanitizeTitle(null))
    }

    @Test fun positionsClampIntoTheTrack() {
        assertEquals(0L, BookmarkPolicy.clampPosition(-5_000L, 120_000L))
        assertEquals(
            120_000L, BookmarkPolicy.clampPosition(999_000L, 120_000L),
        )
        // Unknown duration: only the floor applies, nothing invented.
        assertEquals(999_000L, BookmarkPolicy.clampPosition(999_000L, 0L))
    }

    @Test fun segmentEndMustBeAfterStart() {
        assertNull(BookmarkPolicy.sanitizeEnd(60_000L, null, 180_000L))
        assertNull(BookmarkPolicy.sanitizeEnd(60_000L, 60_500L, 180_000L))
        assertEquals(
            90_000L, BookmarkPolicy.sanitizeEnd(60_000L, 90_000L, 180_000L),
        )
        // An end past the track clamps to the track end.
        assertEquals(
            180_000L,
            BookmarkPolicy.sanitizeEnd(60_000L, 999_000L, 180_000L),
        )
    }

    @Test fun loopNeedsBAfterA() {
        assertNull(
            BookmarkPolicy.makeLoop(7L, "NAAT", 90_000L, 60_000L, 180_000L),
        )
        assertNull(
            BookmarkPolicy.makeLoop(7L, "NAAT", 60_000L, 60_500L, 180_000L),
        )
        val loop = BookmarkPolicy.makeLoop(
            7L, "NAAT", 60_000L, 90_000L, 180_000L,
        )
        assertEquals(AbLoop(7L, "NAAT", 60_000L, 90_000L), loop)
        // Unknown section names normalise to Songs, never crash.
        assertEquals(
            "SONGS",
            BookmarkPolicy.makeLoop(7L, "???", 0L, 5_000L, 180_000L)?.category,
        )
    }

    @Test fun loopRestartsOnlyOnCrossingBFromInside() {
        val loop = AbLoop(7L, "NAAT", 60_000L, 90_000L)
        assertEquals(
            AbLoopAction.RESTART,
            BookmarkPolicy.loopAction(loop, 7L, "NAAT", 89_500L, 90_200L),
        )
        assertEquals(
            AbLoopAction.NONE,
            BookmarkPolicy.loopAction(loop, 7L, "NAAT", 70_000L, 70_500L),
        )
        // A manual seek from before A to after B leaves the loop
        // alone — the user chose to move on.
        assertEquals(
            AbLoopAction.NONE,
            BookmarkPolicy.loopAction(loop, 7L, "NAAT", 10_000L, 120_000L),
        )
        assertEquals(
            AbLoopAction.NONE,
            BookmarkPolicy.loopAction(null, 7L, "NAAT", 89_500L, 90_200L),
        )
    }

    @Test fun loopClearsForAnotherTrackOrSection() {
        val loop = AbLoop(7L, "NAAT", 60_000L, 90_000L)
        assertEquals(
            AbLoopAction.CLEAR,
            BookmarkPolicy.loopAction(loop, 8L, "NAAT", 89_500L, 90_200L),
        )
        // Same track id, but the queue is now Songs: never seek.
        assertEquals(
            AbLoopAction.CLEAR,
            BookmarkPolicy.loopAction(loop, 7L, "SONGS", 89_500L, 90_200L),
        )
        assertEquals(
            AbLoopAction.CLEAR,
            BookmarkPolicy.loopAction(loop, null, null, 0L, 0L),
        )
    }

    @Test fun bookmarkUsableOnlyOnItsOwnTrackAndSection() {
        val mark = bookmark()
        assertTrue(BookmarkPolicy.canUse(mark, 7L, "NAAT"))
        assertFalse(BookmarkPolicy.canUse(mark, 8L, "NAAT"))
        assertFalse(BookmarkPolicy.canUse(mark, 7L, "QAWWALI"))
        assertFalse(BookmarkPolicy.canUse(mark, null, "NAAT"))
    }

    @Test fun duplicatesAreSameKindTitleAndNearTime() {
        val existing = bookmark(id = 1L)
        assertTrue(
            BookmarkPolicy.isDuplicate(
                existing,
                bookmark(positionMs = 60_800L, title = "chapter ONE"),
            ),
        )
        assertFalse(
            BookmarkPolicy.isDuplicate(
                existing, bookmark(positionMs = 65_000L),
            ),
        )
        assertFalse(
            BookmarkPolicy.isDuplicate(
                existing, bookmark(kind = BookmarkKind.NOTE),
            ),
        )
        assertFalse(
            BookmarkPolicy.isDuplicate(
                existing, bookmark(title = "Chapter two"),
            ),
        )
        assertFalse(
            BookmarkPolicy.isDuplicate(existing, bookmark(songId = 9L)),
        )
    }

    @Test fun mergeIsAddOnlyAndIdempotent() {
        val existing = listOf(bookmark(id = 1L))
        val incoming = listOf(
            bookmark(positionMs = 60_400L), // duplicate of existing
            bookmark(positionMs = 120_000L, title = "Chapter two"),
            bookmark(positionMs = 120_300L, title = "Chapter two"),
        )
        val added = BookmarkPolicy.mergeIncoming(
            existing, incoming, songId = 7L,
            category = "NAAT", durationMs = 180_000L,
        )
        assertEquals(1, added.size)
        assertEquals(120_000L, added[0].positionMs)
        assertEquals(0L, added[0].id)
        // Re-importing the same backup adds nothing the second time.
        val again = BookmarkPolicy.mergeIncoming(
            existing + added, incoming, songId = 7L,
            category = "NAAT", durationMs = 180_000L,
        )
        assertTrue(again.isEmpty())
    }

    @Test fun mergeSkipsOtherSectionsAndSanitises() {
        val incoming = listOf(
            bookmark(category = "SONGS", title = "Wrong section"),
            bookmark(
                positionMs = 999_000L,
                title = "  Past   the end ",
                note = "n".repeat(900),
            ),
        )
        val added = BookmarkPolicy.mergeIncoming(
            emptyList(), incoming, songId = 7L,
            category = "NAAT", durationMs = 180_000L,
        )
        assertEquals(1, added.size)
        assertEquals(180_000L, added[0].positionMs)
        assertEquals("Past the end", added[0].title)
        assertEquals(BookmarkPolicy.MAX_NOTE_LENGTH, added[0].note.length)
        assertEquals("NAAT", added[0].category)
    }

    @Test fun mergeHonoursPerTrackCap() {
        val existing = (0 until BookmarkPolicy.MAX_PER_TRACK).map { i ->
            bookmark(id = i + 1L, positionMs = i * 10_000L, title = "C$i")
        }
        val added = BookmarkPolicy.mergeIncoming(
            existing,
            listOf(bookmark(positionMs = 5_000L, title = "One more")),
            songId = 7L, category = "NAAT", durationMs = 0L,
        )
        assertTrue(added.isEmpty())
    }

    @Test fun chapterNavigation() {
        val marks = listOf(
            bookmark(id = 3L, positionMs = 120_000L, title = "Three"),
            bookmark(id = 1L, positionMs = 0L, title = "One"),
            bookmark(
                id = 9L, positionMs = 90_000L, title = "A note",
                kind = BookmarkKind.NOTE,
            ),
            bookmark(id = 2L, positionMs = 60_000L, title = "Two"),
        )
        assertEquals(
            listOf("One", "Two", "Three"),
            BookmarkPolicy.chapters(marks).map { it.title },
        )
        assertEquals(
            "Two",
            BookmarkPolicy.currentChapter(marks, 90_000L)?.title,
        )
        assertNull(BookmarkPolicy.currentChapter(marks, -1L))
        assertEquals(
            "Three",
            BookmarkPolicy.nextChapter(marks, 90_000L)?.title,
        )
        assertNull(BookmarkPolicy.nextChapter(marks, 150_000L))
        // Well into chapter Two: previous restarts chapter Two.
        assertEquals(
            60_000L, BookmarkPolicy.previousChapterTarget(marks, 90_000L),
        )
        // Just into chapter Two: previous goes to chapter One.
        assertEquals(
            0L, BookmarkPolicy.previousChapterTarget(marks, 61_000L),
        )
        // Before any chapter (none here before 0) and no chapters.
        assertEquals(
            0L, BookmarkPolicy.previousChapterTarget(emptyList(), 90_000L),
        )
    }

    @Test fun segmentEndFallsBackToNextChapterThenDuration() {
        val chapter = bookmark(id = 1L, positionMs = 60_000L)
        val marks = listOf(
            chapter,
            bookmark(id = 2L, positionMs = 120_000L, title = "Two"),
        )
        assertEquals(
            120_000L, BookmarkPolicy.segmentEnd(chapter, marks, 180_000L),
        )
        val last = marks[1]
        assertEquals(
            180_000L, BookmarkPolicy.segmentEnd(last, marks, 180_000L),
        )
        // Unknown duration and no next chapter: no invented end.
        assertNull(BookmarkPolicy.segmentEnd(last, marks, 0L))
        // An explicit end wins over the next chapter.
        val ranged = chapter.copy(endPositionMs = 90_000L)
        assertEquals(
            90_000L, BookmarkPolicy.segmentEnd(ranged, marks, 180_000L),
        )
        // A plain bookmark spans to the track end.
        val plain = bookmark(
            id = 5L, positionMs = 30_000L, kind = BookmarkKind.BOOKMARK,
        )
        assertEquals(
            180_000L, BookmarkPolicy.segmentEnd(plain, marks, 180_000L),
        )
    }

    @Test fun timestampParsing() {
        assertEquals(90_000L, BookmarkPolicy.parseTimestamp("90"))
        assertEquals(90_000L, BookmarkPolicy.parseTimestamp("1:30"))
        assertEquals(3_723_000L, BookmarkPolicy.parseTimestamp("1:02:03"))
        assertEquals(0L, BookmarkPolicy.parseTimestamp("0:00"))
        assertNull(BookmarkPolicy.parseTimestamp(""))
        assertNull(BookmarkPolicy.parseTimestamp(null))
        assertNull(BookmarkPolicy.parseTimestamp("1:90"))
        assertNull(BookmarkPolicy.parseTimestamp("1:2:3:4"))
        assertNull(BookmarkPolicy.parseTimestamp("-1:30"))
        assertNull(BookmarkPolicy.parseTimestamp("abc"))
        assertNull(BookmarkPolicy.parseTimestamp("1:"))
        assertNull(BookmarkPolicy.parseTimestamp("99999999999"))
    }

    @Test fun timestampFormattingRoundTrips() {
        assertEquals("0:00", BookmarkPolicy.formatTimestamp(0L))
        assertEquals("1:30", BookmarkPolicy.formatTimestamp(90_500L))
        assertEquals("1:02:03", BookmarkPolicy.formatTimestamp(3_723_000L))
        for (ms in listOf(0L, 59_000L, 60_000L, 3_599_000L, 7_200_000L)) {
            assertEquals(
                ms,
                BookmarkPolicy.parseTimestamp(
                    BookmarkPolicy.formatTimestamp(ms),
                ),
            )
        }
    }

    @Test fun unknownKindFallsBackToBookmark() {
        assertEquals(
            BookmarkKind.BOOKMARK, BookmarkKind.fromName("SOMETHING"),
        )
        assertEquals(BookmarkKind.NOTE, BookmarkKind.fromName("NOTE"))
    }
}
