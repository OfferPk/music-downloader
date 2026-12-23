package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PasteAutoDownloadPolicyTest {

    private fun start(text: String): PasteAutoDownloadDecision.Start {
        val decision = PasteAutoDownloadPolicy.decide(text)
        assertTrue("expected Start, was $decision", decision is PasteAutoDownloadDecision.Start)
        return decision as PasteAutoDownloadDecision.Start
    }

    @Test
    fun youtubeWatchPasteStartsOnceNormalized() {
        val decision = start(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ&utm_source=share",
        )
        assertEquals(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            PasteAutoDownloadPolicy.submittedKey(decision),
        )
        assertEquals(
            BatchPlatform.YOUTUBE,
            decision.intake.readyItems.single().platform,
        )
    }

    @Test
    fun youtubeShortFormsStartSameVideo() {
        for (link in listOf(
            "https://youtu.be/dQw4w9WgXcQ?si=abc",
            "https://www.youtube.com/shorts/dQw4w9WgXcQ",
            "https://music.youtube.com/watch?v=dQw4w9WgXcQ",
        )) {
            assertEquals(
                "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                PasteAutoDownloadPolicy.submittedKey(start(link)),
            )
        }
    }

    @Test
    fun tiktokPasteStarts() {
        val decision = start(
            "https://www.tiktok.com/@user/video/7300000000000000000?_r=1",
        )
        assertEquals(
            BatchPlatform.TIKTOK,
            decision.intake.readyItems.single().platform,
        )
        assertEquals(
            "https://www.tiktok.com/@user/video/7300000000000000000",
            PasteAutoDownloadPolicy.submittedKey(decision),
        )
    }

    @Test
    fun captionLinkStartsAndCategoryChoicePreserved() {
        val decision = PasteAutoDownloadPolicy.decide(
            "Naat Sharif https://youtu.be/dQw4w9WgXcQ",
            category = ContentCategory.NAAT,
        ) as PasteAutoDownloadDecision.Start
        assertEquals(ContentCategory.NAAT, decision.intake.category)
        assertEquals(
            ContentCategory.NAAT,
            decision.intake.readyItems.single().category,
        )
        assertTrue(
            decision.intake.readyItems.single().titleHint
                .contains("Naat"),
        )
    }

    @Test
    fun sameLinkInsideGuardWindowIsDuplicate() {
        val first = start("https://youtu.be/dQw4w9WgXcQ?si=one")
        val key = PasteAutoDownloadPolicy.submittedKey(first)
        // Same video, different shape + tracking: still duplicate.
        val second = PasteAutoDownloadPolicy.decide(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ&utm_source=x",
            lastSubmittedKey = key,
            lastSubmittedAtMs = 10_000L,
            nowMs = 11_000L,
        )
        assertEquals(PasteAutoDownloadDecision.Duplicate, second)
    }

    @Test
    fun sameLinkAfterGuardWindowMayRetry() {
        val decision = PasteAutoDownloadPolicy.decide(
            "https://youtu.be/dQw4w9WgXcQ",
            lastSubmittedKey =
                "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            lastSubmittedAtMs = 10_000L,
            nowMs = 10_000L + PasteAutoDownloadPolicy.DUPLICATE_GUARD_MS,
        )
        assertTrue(decision is PasteAutoDownloadDecision.Start)
    }

    @Test
    fun incompleteOrWrongLinksNeverStart() {
        for (text in listOf(
            "https://www.youtube.com/watch?v=short",
            "https://www.youtube.com/@somechannel",
            "https://www.tiktok.com/@onlyprofile",
            "youtube.com",
            "ye gaana boht acha hai",
            "https://www.youtube.com/playlist?list=WL",
            "https://user:pass@youtube.com/watch?v=dQw4w9WgXcQ",
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ&token=secret",
        )) {
            assertEquals(
                text,
                PasteAutoDownloadDecision.Invalid,
                PasteAutoDownloadPolicy.decide(text),
            )
        }
    }

    @Test
    fun blankPasteIsIgnored() {
        assertEquals(
            PasteAutoDownloadDecision.Ignore,
            PasteAutoDownloadPolicy.decide("   "),
        )
    }

    @Test
    fun otherPlatformsStayManual() {
        assertEquals(
            PasteAutoDownloadDecision.ManualOnly,
            PasteAutoDownloadPolicy.decide(
                "https://www.facebook.com/reel/789",
            ),
        )
    }

    @Test
    fun manyLinksKeepBatchPreview() {
        assertEquals(
            PasteAutoDownloadDecision.BatchPreview,
            PasteAutoDownloadPolicy.decide(
                "https://youtu.be/dQw4w9WgXcQ\n" +
                    "https://youtu.be/abcdefghijk",
            ),
        )
        // One ready + one unsupported also never auto-starts.
        assertEquals(
            PasteAutoDownloadDecision.BatchPreview,
            PasteAutoDownloadPolicy.decide(
                "https://youtu.be/dQw4w9WgXcQ https://x.com/u/status/1",
            ),
        )
    }

    @Test
    fun playlistOpensPreviewNotDownload() {
        val decision = PasteAutoDownloadPolicy.decide(
            "https://www.youtube.com/playlist?list=PLabc123&utm_source=x",
        )
        assertTrue(
            decision is PasteAutoDownloadDecision.OpenPlaylistPreview,
        )
    }

    @Test
    fun fieldPasteDetectionIgnoresTyping() {
        val link = "https://youtu.be/dQw4w9WgXcQ"
        // Whole link inserted at once into an empty field: paste.
        assertTrue(PasteAutoDownloadPolicy.isLinkPaste("", link))
        // Caption + link pasted over old text: paste.
        assertTrue(
            PasteAutoDownloadPolicy.isLinkPaste(
                "old text",
                "Naat $link",
            ),
        )
        // Typing the last letter of a link: not a paste.
        assertFalse(
            PasteAutoDownloadPolicy.isLinkPaste(
                link.dropLast(1),
                link,
            ),
        )
        // Deleting / plain words: not a paste.
        assertFalse(PasteAutoDownloadPolicy.isLinkPaste(link, ""))
        assertFalse(
            PasteAutoDownloadPolicy.isLinkPaste("", "hello there friend"),
        )
        // Unchanged (restored / recomposed) field: not a paste.
        assertFalse(PasteAutoDownloadPolicy.isLinkPaste(link, link))
    }
}
