package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.SettingsStore
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.60 slice B: Songs Download Link Doctor.
 *
 * Audit: batch intake already marks duplicates
 * inside one paste and the v4.59 playlist preview
 * marks owned/queued inside a playlist, but a
 * single link showed nothing before Download —
 * not its kind (single/playlist/Shorts/live/
 * upcoming), length, exact-section duplicate mark,
 * format availability, or a wrong-section warning.
 * This slice adds that preflight card only:
 * warnings never block, sections never mix in the
 * marking, and the download/updater paths are
 * untouched. Nothing is deleted; signing and
 * library data are untouched.
 */
class LinkDoctorV460SliceBTest {

    private fun source(rel: String): String {
        val candidates = listOf(
            File("src/main/java/com/offerpk/musicdownloader/$rel"),
            File(
                "app/src/main/java/com/offerpk/" +
                    "musicdownloader/$rel",
            ),
        )
        return candidates.firstOrNull { it.exists() }
            ?.readText() ?: error("missing source $rel")
    }

    private fun resSource(rel: String): String {
        val candidates = listOf(
            File("src/main/res/$rel"),
            File("app/src/main/res/$rel"),
        )
        return candidates.firstOrNull { it.exists() }
            ?.readText() ?: error("missing res $rel")
    }

    private val watch =
        "https://www.youtube.com/watch?v=abcdefghijk"

    private fun metadata(
        title: String = "A Song",
        durationSec: Long = 214L,
        liveStatus: String? = "not_live",
        formats: List<LinkDoctorPolicy.FormatInfo> = listOf(
            LinkDoctorPolicy.FormatInfo(
                "m4a", "mp4a.40.2", "none", 128.0,
            ),
            LinkDoctorPolicy.FormatInfo(
                "webm", "opus", "none", 160.0,
            ),
        ),
    ) = LinkDoctorPolicy.Metadata(
        title = title,
        uploader = "Channel",
        durationSec = durationSec,
        liveStatus = liveStatus,
        formats = formats,
    )

    // ---- Link kind from the URL ----

    @Test fun urlKindsAreNamedBeforeAnyNetwork() {
        assertEquals(
            LinkDoctorPolicy.Kind.SINGLE,
            LinkDoctorPolicy.urlKind(watch),
        )
        assertEquals(
            LinkDoctorPolicy.Kind.SINGLE,
            LinkDoctorPolicy.urlKind(
                "https://youtu.be/abcdefghijk",
            ),
        )
        assertEquals(
            LinkDoctorPolicy.Kind.SHORTS,
            LinkDoctorPolicy.urlKind(
                "https://www.youtube.com/shorts/abcdefghijk",
            ),
        )
        assertEquals(
            LinkDoctorPolicy.Kind.LIVE,
            LinkDoctorPolicy.urlKind(
                "https://www.youtube.com/live/abcdefghijk",
            ),
        )
        assertEquals(
            LinkDoctorPolicy.Kind.PLAYLIST,
            LinkDoctorPolicy.urlKind(
                "https://www.youtube.com/playlist?list=PLx",
            ),
        )
        // Watch + list is a playlist link, exactly as
        // the Download button already treats it.
        assertEquals(
            LinkDoctorPolicy.Kind.PLAYLIST,
            LinkDoctorPolicy.urlKind("$watch&list=PLx"),
        )
        assertEquals(
            LinkDoctorPolicy.Kind.UNKNOWN,
            LinkDoctorPolicy.urlKind(""),
        )
        // Other ready platforms are one item.
        assertEquals(
            LinkDoctorPolicy.Kind.SINGLE,
            LinkDoctorPolicy.urlKind(
                "https://www.tiktok.com/@a/video/123",
            ),
        )
    }

    @Test fun liveAndUpcomingRefineFromMetadata() {
        val live = LinkDoctorPolicy.report(
            url = watch,
            chosenSection = ContentCategory.SONGS,
            quality = SettingsStore.QUALITY_MP3_320,
            metadata = metadata(
                liveStatus = "is_live", durationSec = 0L,
            ),
        )
        assertEquals(LinkDoctorPolicy.Kind.LIVE, live.kind)
        assertTrue(
            LinkDoctorPolicy.Warning.LIVE_NOW in live.warnings,
        )
        // Warn, never block.
        assertTrue(live.downloadAllowed)

        val upcoming = LinkDoctorPolicy.report(
            url = watch,
            chosenSection = ContentCategory.SONGS,
            quality = SettingsStore.QUALITY_MP3_320,
            metadata = metadata(
                liveStatus = "is_upcoming",
                durationSec = 0L,
            ),
        )
        assertEquals(
            LinkDoctorPolicy.Kind.UPCOMING, upcoming.kind,
        )
        assertTrue(
            LinkDoctorPolicy.Warning.UPCOMING in
                upcoming.warnings,
        )
        assertTrue(upcoming.downloadAllowed)
        // No false "length unknown" on a stream that
        // has not started / is still running.
        assertFalse(
            LinkDoctorPolicy.Warning.DURATION_UNKNOWN in
                upcoming.warnings,
        )
    }

    @Test fun wasLiveAndShortsAndLongAreNamed() {
        val wasLive = LinkDoctorPolicy.report(
            url = watch,
            chosenSection = null,
            quality = SettingsStore.QUALITY_MP3_128,
            metadata = metadata(
                liveStatus = "was_live",
                durationSec = 3L * 3600L,
            ),
        )
        assertEquals(
            LinkDoctorPolicy.Kind.SINGLE, wasLive.kind,
        )
        assertTrue(
            LinkDoctorPolicy.Warning.WAS_LIVE in
                wasLive.warnings,
        )
        assertTrue(
            LinkDoctorPolicy.Warning.LONG_DURATION in
                wasLive.warnings,
        )

        val shorts = LinkDoctorPolicy.report(
            url = "https://www.youtube.com/shorts/abcdefghijk",
            chosenSection = null,
            quality = SettingsStore.QUALITY_MP3_128,
            metadata = metadata(durationSec = 42L),
        )
        assertEquals(
            LinkDoctorPolicy.Kind.SHORTS, shorts.kind,
        )
        assertTrue(
            LinkDoctorPolicy.Warning.SHORTS in
                shorts.warnings,
        )
        assertEquals(
            "0:42",
            LinkDoctorPolicy.formatDuration(shorts.durationSec),
        )
    }

    // ---- Exact-section duplicate marking ----

    @Test fun duplicateMarkIsExactSectionOnly() {
        val inNaat = LinkDoctorPolicy.report(
            url = watch,
            chosenSection = ContentCategory.SONGS,
            quality = SettingsStore.QUALITY_MP3_320,
            metadata = metadata(),
            ownedSections = setOf(ContentCategory.NAAT),
        )
        // A Naat copy is never a Songs duplicate.
        assertFalse(inNaat.duplicateInChosenSection)
        assertEquals(
            setOf(ContentCategory.NAAT),
            inNaat.ownedElsewhere,
        )
        assertTrue(
            LinkDoctorPolicy.Warning.OWNED_ELSEWHERE in
                inNaat.warnings,
        )
        assertFalse(
            LinkDoctorPolicy.Warning
                .DUPLICATE_IN_SECTION in inNaat.warnings,
        )

        val inSongs = LinkDoctorPolicy.report(
            url = watch,
            chosenSection = ContentCategory.SONGS,
            quality = SettingsStore.QUALITY_MP3_320,
            metadata = metadata(),
            ownedSections = setOf(
                ContentCategory.SONGS,
                ContentCategory.NAAT,
            ),
            queuedSections = setOf(ContentCategory.SONGS),
        )
        assertTrue(inSongs.duplicateInChosenSection)
        assertTrue(
            LinkDoctorPolicy.Warning
                .DUPLICATE_IN_SECTION in inSongs.warnings,
        )
        assertTrue(
            LinkDoctorPolicy.Warning
                .QUEUED_IN_SECTION in inSongs.warnings,
        )
        // Even a duplicate keeps Download usable; the
        // existing duplicate dialog decides from there.
        assertTrue(inSongs.downloadAllowed)
    }

    @Test fun autoNamesOwnedSectionsWithoutMixing() {
        val auto = LinkDoctorPolicy.report(
            url = watch,
            chosenSection = null,
            quality = SettingsStore.QUALITY_MP3_320,
            metadata = metadata(),
            ownedSections = setOf(ContentCategory.QAWWALI),
            queuedSections = setOf(ContentCategory.NAAT),
        )
        assertFalse(auto.duplicateInChosenSection)
        assertTrue(auto.ownedElsewhere.isEmpty())
        assertTrue(
            LinkDoctorPolicy.Warning.OWNED_ELSEWHERE in
                auto.warnings,
        )
        assertTrue(
            LinkDoctorPolicy.Warning.QUEUED_ELSEWHERE in
                auto.warnings,
        )
    }

    // ---- Wrong-section warning ----

    @Test fun wrongSectionWarnsButNeverBlocks() {
        val report = LinkDoctorPolicy.report(
            url = watch,
            chosenSection = ContentCategory.SONGS,
            quality = SettingsStore.QUALITY_MP3_320,
            metadata = metadata(title = "Beautiful Naat Sharif"),
        )
        assertEquals(
            ContentCategory.NAAT, report.suggestedSection,
        )
        assertTrue(
            LinkDoctorPolicy.Warning.WRONG_SECTION in
                report.warnings,
        )
        assertTrue(report.downloadAllowed)

        // Same title, right section: no warning.
        val right = LinkDoctorPolicy.report(
            url = watch,
            chosenSection = ContentCategory.NAAT,
            quality = SettingsStore.QUALITY_MP3_320,
            metadata = metadata(title = "Beautiful Naat Sharif"),
        )
        assertFalse(
            LinkDoctorPolicy.Warning.WRONG_SECTION in
                right.warnings,
        )

        // Auto never warns wrong-section; it suggests.
        val auto = LinkDoctorPolicy.report(
            url = watch,
            chosenSection = null,
            quality = SettingsStore.QUALITY_MP3_320,
            metadata = metadata(title = "Beautiful Naat Sharif"),
        )
        assertEquals(
            ContentCategory.NAAT, auto.suggestedSection,
        )
        assertFalse(
            LinkDoctorPolicy.Warning.WRONG_SECTION in
                auto.warnings,
        )
    }

    @Test fun conflictingEvidenceAsksUserToPick() {
        val report = LinkDoctorPolicy.report(
            url = watch,
            chosenSection = ContentCategory.SONGS,
            quality = SettingsStore.QUALITY_MP3_320,
            metadata = metadata(title = "Naat and Qawwali night"),
        )
        assertNull(report.suggestedSection)
        assertTrue(
            LinkDoctorPolicy.Warning.CONFLICTING_SECTION in
                report.warnings,
        )
        assertTrue(report.downloadAllowed)
    }

    // ---- Format availability ----

    @Test fun formatVerdictFollowsChosenQuality() {
        assertEquals(
            LinkDoctorPolicy.FormatVerdict.NOT_CHECKED,
            LinkDoctorPolicy.formatVerdict(
                SettingsStore.QUALITY_MP3_320, null,
            ),
        )
        assertEquals(
            LinkDoctorPolicy.FormatVerdict.MP3_FROM_AUDIO,
            LinkDoctorPolicy.formatVerdict(
                SettingsStore.QUALITY_MP3_320, metadata(),
            ),
        )
        assertEquals(
            LinkDoctorPolicy.FormatVerdict.M4A_NATIVE,
            LinkDoctorPolicy.formatVerdict(
                SettingsStore.QUALITY_M4A_BEST, metadata(),
            ),
        )
        val opusOnly = metadata(
            formats = listOf(
                LinkDoctorPolicy.FormatInfo(
                    "webm", "opus", "none", 160.0,
                ),
            ),
        )
        assertEquals(
            LinkDoctorPolicy.FormatVerdict.M4A_FALLBACK,
            LinkDoctorPolicy.formatVerdict(
                SettingsStore.QUALITY_M4A_BEST, opusOnly,
            ),
        )
        val videoOnly = metadata(
            formats = listOf(
                LinkDoctorPolicy.FormatInfo(
                    "mp4", "none", "avc1", 0.0,
                ),
            ),
        )
        assertEquals(
            LinkDoctorPolicy.FormatVerdict.NO_AUDIO,
            LinkDoctorPolicy.formatVerdict(
                SettingsStore.QUALITY_MP3_128, videoOnly,
            ),
        )
        val report = LinkDoctorPolicy.report(
            url = watch,
            chosenSection = null,
            quality = SettingsStore.QUALITY_MP3_128,
            metadata = videoOnly,
        )
        assertTrue(
            LinkDoctorPolicy.Warning.NO_AUDIO_FORMAT in
                report.warnings,
        )
        assertTrue(report.downloadAllowed)
    }

    @Test fun bestAudioIsHighestReportedKbps() {
        val report = LinkDoctorPolicy.report(
            url = watch,
            chosenSection = null,
            quality = SettingsStore.QUALITY_MP3_320,
            metadata = metadata(),
        )
        assertEquals("webm", report.bestAudioExt)
        assertEquals(160, report.bestAudioKbps)
        assertEquals(
            "3:34",
            LinkDoctorPolicy.formatDuration(report.durationSec),
        )
        assertEquals(
            "1:02:03",
            LinkDoctorPolicy.formatDuration(3723L),
        )
        assertNull(LinkDoctorPolicy.formatDuration(0L))
    }

    @Test fun playlistStaysPlaylistAndPointsToPreview() {
        val report = LinkDoctorPolicy.report(
            url = "$watch&list=PLx",
            chosenSection = ContentCategory.SONGS,
            quality = SettingsStore.QUALITY_MP3_320,
            // Even live metadata cannot turn a playlist
            // link into a live single here.
            metadata = metadata(liveStatus = "is_live"),
        )
        assertEquals(
            LinkDoctorPolicy.Kind.PLAYLIST, report.kind,
        )
        assertTrue(
            LinkDoctorPolicy.Warning.PLAYLIST in
                report.warnings,
        )
        assertTrue(report.downloadAllowed)
    }

    // ---- Wiring: preflight only, paths untouched ----

    @Test fun engineInspectionIsReadOnly() {
        val engine = source("download/DownloadEngine.kt")
        val start = engine.indexOf("suspend fun inspectLink(")
        assertTrue(start >= 0)
        val end = engine.indexOf(
            "Exact-section queued marking", start,
        )
        assertTrue(end > start)
        val body = engine.substring(start, end)
        // Bounded metadata read, same route as the
        // playlist preview; sensitive links refused.
        assertTrue(body.contains("--dump-json"))
        assertTrue(body.contains("--no-playlist"))
        assertTrue(
            body.contains(
                "hasCredentialsOrSensitiveParams",
            ),
        )
        // Preflight only: no queueing, no updater, no
        // download state, no library write, no delete.
        assertFalse(body.contains("updateYtdlp"))
        assertFalse(body.contains("ensureDownloaderFresh"))
        assertFalse(body.contains("_state.value"))
        assertFalse(body.contains("repository.insert"))
        assertFalse(body.contains(".delete("))
        // Owned marking is live-file exact-section,
        // the playlist preview's own truth.
        assertTrue(body.contains("audioFileExists"))
        assertTrue(body.contains("parseStrict"))
    }

    @Test fun cardWarnsAndDownloadStaysUsable() {
        val screen = source("ui/DownloadScreen.kt")
        assertTrue(screen.contains("LinkDoctorCard("))
        assertTrue(screen.contains("v460_doctor_never_blocks"))
        // The picked doctor section is the section the
        // one download uses; Auto stays null.
        assertTrue(screen.contains("doctorItem != null"))
        // Card layout: full width, one column, 48dp
        // check button — whole at 360px, EN and UR.
        val cardStart = screen.indexOf("fun LinkDoctorCard(")
        assertTrue(cardStart >= 0)
        val card = screen.substring(
            cardStart,
            screen.indexOf("fun BatchPreviewCard(", cardStart),
        )
        assertTrue(card.contains("Modifier.fillMaxWidth()"))
        assertTrue(card.contains("heightIn(min = 48.dp)"))
        assertFalse(card.contains(".width("))
    }

    @Test fun doctorStringsExistInEnglishAndUrdu() {
        val en = resSource("values/strings.xml")
        val ur = resSource("values-ur/strings.xml")
        val keys = Regex("name=\"(v460_doctor_[^\"]+)\"")
            .findAll(en).map { it.groupValues[1] }.toList()
        assertTrue(keys.size >= 35)
        assertEquals(keys.size, keys.distinct().size)
        for (key in keys) {
            assertTrue("missing UR $key", ur.contains(key))
        }
        // Format placeholders survive translation.
        for (key in listOf(
            "v460_doctor_duration",
            "v460_doctor_owned_in",
            "v460_doctor_warn_wrong_section",
        )) {
            val enLine = en.lineSequence()
                .first { it.contains(key) }
            val urLine = ur.lineSequence()
                .first { it.contains(key) }
            val enArgs = Regex("%\\d+\\$[sd]")
                .findAll(enLine).map { it.value }.toSet()
            val urArgs = Regex("%\\d+\\$[sd]")
                .findAll(urLine).map { it.value }.toSet()
            assertEquals(key, enArgs, urArgs)
        }
    }
}
