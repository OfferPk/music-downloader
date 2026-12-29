package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Queue-card label parity across sources (v3.41). */
class QueueCardLabelTest {

    @Test fun facebookLabelCarriesCategory() {
        assertEquals(
            QueueCardLabel.Label(
                QueueCardLabel.Kind.FACEBOOK_AUDIO,
                ContentCategory.NAAT,
            ),
            QueueCardLabel.label(
                "facebook", "AUDIO:P480", ContentCategory.NAAT,
            ),
        )
        assertEquals(
            QueueCardLabel.Label(
                QueueCardLabel.Kind.FACEBOOK_VIDEO_480,
                ContentCategory.QAWWALI,
            ),
            QueueCardLabel.label(
                "facebook", "VIDEO:P480", ContentCategory.QAWWALI,
            ),
        )
        // Null category stays null (Auto), never invented.
        assertEquals(
            QueueCardLabel.Label(
                QueueCardLabel.Kind.FACEBOOK_VIDEO_BEST, null,
            ),
            QueueCardLabel.label("facebook", "VIDEO:BEST", null),
        )
    }

    @Test fun youtubeTiktokSharedLabelsUnchanged() {
        assertEquals(
            QueueCardLabel.Kind.YOUTUBE_MP3_320,
            QueueCardLabel.label(
                "youtube", "yt:mp3_320", ContentCategory.SONGS,
            )?.kind,
        )
        assertEquals(
            QueueCardLabel.Kind.SHARED_M4A_BEST,
            QueueCardLabel.label(
                "youtube", "shared:m4a_best", null,
            )?.kind,
        )
        assertEquals(
            QueueCardLabel.Kind.TIKTOK_MP3_128,
            QueueCardLabel.label(
                "tiktok", "tt:mp3_128", ContentCategory.NAAT,
            )?.kind,
        )
    }

    @Test fun oldOrCorruptSnapshotShowsOwnerOnlyNeverGuesses() {
        for ((owner, options) in listOf(
            "facebook" to null,
            "facebook" to "junk",
            "facebook" to "yt:mp3_320",
            "youtube" to null,
            "youtube" to "AUDIO:P480",
            "tiktok" to "tt:mp3_320",
        )) {
            val label = QueueCardLabel.label(
                owner, options, ContentCategory.SONGS,
            )
            assertEquals(
                QueueCardLabel.Kind.OWNER_ONLY, label?.kind,
            )
            assertEquals(ContentCategory.SONGS, label?.category)
        }
    }

    @Test fun unknownOwnerGetsNoLabel() {
        assertNull(
            QueueCardLabel.label(
                "podcast", "yt:mp3_320", ContentCategory.SONGS,
            ),
        )
        assertNull(QueueCardLabel.label("", null, null))
    }

    @Test fun categoryPillNamesOwnSectionNeverMixed() {
        // v4.38 pill: each section its own, Auto neutral,
        // unknown owner no pill, podcast its own pill and
        // never a ContentCategory.
        assertEquals(
            QueueCardLabel.Pill.SONGS,
            QueueCardLabel.pill("youtube", ContentCategory.SONGS),
        )
        assertEquals(
            QueueCardLabel.Pill.NAAT,
            QueueCardLabel.pill("facebook", ContentCategory.NAAT),
        )
        assertEquals(
            QueueCardLabel.Pill.QAWWALI,
            QueueCardLabel.pill("tiktok", ContentCategory.QAWWALI),
        )
        assertEquals(
            QueueCardLabel.Pill.AUTO,
            QueueCardLabel.pill("youtube", null),
        )
        assertNull(QueueCardLabel.pill("podcast", ContentCategory.SONGS))
        assertNull(QueueCardLabel.pill("", null))
        assertEquals(
            QueueCardLabel.Pill.PODCAST,
            QueueCardLabel.podcastPill(),
        )
    }
}
