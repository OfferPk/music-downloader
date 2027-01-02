package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategory
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.62 slice B: Songs-only failed-download recovery.
 * Duplicate check before retry, quality+section kept,
 * resume stated, incomplete file deleted only on explicit
 * confirmation with provable identity. Naat/Qawwali/auto
 * cards get no plan at all (categories never mix).
 */
class SongsFailedRecoveryV462SliceBTest {

    private val watch =
        "https://www.youtube.com/watch?v=abc123XYZ09"

    private fun plan(
        owner: String = "youtube",
        url: String = watch,
        category: ContentCategory? = ContentCategory.SONGS,
        options: String? = "yt:mp3_320",
        retryable: Boolean = true,
        others: List<SongsFailedRecovery.OtherJob> = emptyList(),
    ) = SongsFailedRecovery.plan(
        owner, url, category, options, retryable, others,
    )

    private fun other(
        url: String = watch,
        category: ContentCategory? = ContentCategory.SONGS,
        status: DownloadQueue.JobStatus =
            DownloadQueue.JobStatus.DONE,
        owner: String = "youtube",
    ) = SongsFailedRecovery.OtherJob(
        owner, url, category, status,
    )

    @Test
    fun onlySongsGetsAPlan() {
        assertNotNull(plan())
        assertNull(plan(category = ContentCategory.NAAT))
        assertNull(plan(category = ContentCategory.QAWWALI))
        assertNull(plan(category = null))
    }

    @Test
    fun qualityComesFromSavedSnapshotNeverGuessed() {
        assertEquals(
            SongsFailedRecovery.QualityKind.MP3_320,
            plan()!!.quality,
        )
        assertEquals(
            SongsFailedRecovery.QualityKind.MP3_128,
            plan(options = "yt:mp3_128")!!.quality,
        )
        assertEquals(
            SongsFailedRecovery.QualityKind.M4A_BEST,
            plan(options = "shared:m4a_best")!!.quality,
        )
        assertEquals(
            SongsFailedRecovery.QualityKind.MP3_128,
            plan(owner = "tiktok", options = "tt:mp3_128")!!
                .quality,
        )
        assertEquals(
            SongsFailedRecovery.QualityKind.FB_AUDIO_128,
            plan(owner = "facebook", options = "AUDIO:BEST")!!
                .quality,
        )
        assertEquals(
            SongsFailedRecovery.QualityKind.FB_VIDEO_720,
            plan(owner = "facebook", options = "VIDEO:P720")!!
                .quality,
        )
        // Old/corrupt/mismatched snapshots stay honest.
        assertEquals(
            SongsFailedRecovery.QualityKind.UNKNOWN,
            plan(options = null)!!.quality,
        )
        assertEquals(
            SongsFailedRecovery.QualityKind.UNKNOWN,
            plan(options = "yt:mp3_999")!!.quality,
        )
        assertEquals(
            SongsFailedRecovery.QualityKind.UNKNOWN,
            plan(owner = "tiktok", options = "yt:mp3_320")!!
                .quality,
        )
    }

    @Test
    fun duplicateDoneInSongsNeedsConfirm() {
        val p = plan(others = listOf(other()))!!
        assertEquals(
            SongsFailedRecovery.Duplicate.DONE_IN_SONGS,
            p.duplicate,
        )
        assertTrue(p.needsDuplicateConfirm)
    }

    @Test
    fun duplicateBusyWinsOverDone() {
        val p = plan(
            others = listOf(
                other(),
                other(
                    status = DownloadQueue.JobStatus.QUEUED,
                ),
            ),
        )!!
        assertEquals(
            SongsFailedRecovery.Duplicate.ALREADY_BUSY,
            p.duplicate,
        )
        assertTrue(p.needsDuplicateConfirm)
    }

    @Test
    fun duplicateInNaatIsNamedNeverMixed() {
        val p = plan(
            others = listOf(
                other(category = ContentCategory.NAAT),
            ),
        )!!
        assertEquals(
            SongsFailedRecovery.Duplicate
                .DONE_OTHER_SECTION,
            p.duplicate,
        )
        assertEquals(
            ContentCategory.NAAT, p.duplicateSection,
        )
    }

    @Test
    fun differentSongAndFailedRowsAreNoDuplicate() {
        val p = plan(
            others = listOf(
                other(
                    url = "https://www.youtube.com/" +
                        "watch?v=zzz999XYZ09",
                ),
                other(
                    status = DownloadQueue.JobStatus.FAILED,
                ),
                other(
                    status =
                        DownloadQueue.JobStatus.CANCELLED,
                ),
            ),
        )!!
        assertEquals(
            SongsFailedRecovery.Duplicate.NONE, p.duplicate,
        )
        assertFalse(p.needsDuplicateConfirm)
    }

    @Test
    fun sameSongAcrossLinkFormsAndTracking() {
        assertTrue(
            SongsFailedRecovery.sameSong(
                watch,
                "https://youtu.be/abc123XYZ09?si=share1",
            ),
        )
        assertTrue(
            SongsFailedRecovery.sameSong(
                watch + "&utm_source=share",
                "https://www.youtube.com/shorts/" +
                    "abc123XYZ09",
            ),
        )
        assertFalse(
            SongsFailedRecovery.sameSong(watch, ""),
        )
        assertFalse(
            SongsFailedRecovery.sameSong(
                watch,
                "https://www.youtube.com/watch?v=abc123XYZ0",
            ),
        )
    }

    @Test
    fun resumeOnlyForRetryableKnownOwners() {
        assertTrue(plan()!!.resumeEligible)
        assertFalse(plan(retryable = false)!!.resumeEligible)
        assertFalse(
            plan(owner = "unknown")!!.resumeEligible,
        )
    }

    @Test
    fun partialIdentityOnlyWhenLinkProvesIt() {
        assertNotNull(plan()!!.partialIdentity)
        assertNull(
            plan(
                owner = "facebook",
                url = "https://www.facebook.com/watch/?v=123",
                options = "AUDIO:BEST",
            )!!.partialIdentity,
        )
        assertNull(
            plan(url = "https://example.com/song")!!
                .partialIdentity,
        )
    }

    @Test
    fun partialDeleteNeedsConfirmIdentityAndNoBusyCopy() {
        val identity = plan()!!.partialIdentity
        val none = SongsFailedRecovery.Duplicate.NONE
        assertTrue(
            SongsFailedRecovery.canDeletePartial(
                true, "abc123XYZ09.mp3.part", identity, none,
            ),
        )
        // No confirmation: nothing goes.
        assertFalse(
            SongsFailedRecovery.canDeletePartial(
                false, "abc123XYZ09.mp3.part", identity, none,
            ),
        )
        // A finished song never matches, confirmed or not.
        assertFalse(
            SongsFailedRecovery.canDeletePartial(
                true, "abc123XYZ09.mp3", identity, none,
            ),
        )
        // Another song's partial never matches.
        assertFalse(
            SongsFailedRecovery.canDeletePartial(
                true, "zzz999XYZ09.mp3.part", identity, none,
            ),
        )
        // No identity / busy copy: nothing goes.
        assertFalse(
            SongsFailedRecovery.canDeletePartial(
                true, "abc123XYZ09.mp3.part", null, none,
            ),
        )
        assertFalse(
            SongsFailedRecovery.canDeletePartial(
                true,
                "abc123XYZ09.mp3.part",
                identity,
                SongsFailedRecovery.Duplicate.ALREADY_BUSY,
            ),
        )
        assertTrue(plan()!!.partialDeleteNeedsConfirm)
    }

    @Test
    fun recoveryStringsExistInEnglishAndUrdu() {
        fun read(path: String): String =
            listOf(File(path), File("app/$path"))
                .first { it.exists() }.readText()
        val en = read("src/main/res/values/strings.xml")
        val ur = read("src/main/res/values-ur/strings.xml")
        val names = listOf(
            "songs_recovery_quality_kept",
            "songs_recovery_quality_unknown",
            "songs_recovery_resume",
            "songs_recovery_duplicate_done",
            "songs_recovery_duplicate_busy",
            "songs_recovery_duplicate_other",
            "songs_recovery_duplicate_confirm_title",
            "songs_recovery_duplicate_confirm_body",
            "songs_recovery_duplicate_confirm_yes",
            "songs_recovery_delete_partial",
            "songs_recovery_delete_partial_title",
            "songs_recovery_delete_partial_body",
            "songs_recovery_delete_partial_yes",
            "songs_recovery_partial_deleted",
            "songs_recovery_partial_none",
        )
        names.forEach { name ->
            assertTrue("$name missing EN", name in en)
            assertTrue("$name missing UR", name in ur)
        }
        // Urdu wajah is real Urdu script, not Roman.
        assertTrue("ادھوری فائل" in ur)
        assertTrue("نقل کی جانچ" in ur)
    }

    @Test
    fun queueScreenWiresConfirmAndBulkGuardAt360Safe() {
        fun read(path: String): String =
            listOf(File(path), File("app/$path"))
                .first { it.exists() }.readText()
        val screen = read(
            "src/main/java/com/offerpk/musicdownloader/" +
                "ui/DownloadsQueueScreen.kt",
        )
        // Duplicate confirm before variant retry, partial
        // delete behind its own dialog, bulk retry holds
        // duplicate-confirm Songs out.
        assertTrue("pendingDuplicateRetry" in screen)
        assertTrue("pendingPartialDelete" in screen)
        assertTrue("needsDuplicateConfirm" in screen)
        assertTrue("onDeleteSongsPartial" in screen)
        // Buttons wrap in FlowRow (360px), never a fixed
        // wide row for the recovery actions.
        assertTrue("FlowRow(" in screen)
    }
}
