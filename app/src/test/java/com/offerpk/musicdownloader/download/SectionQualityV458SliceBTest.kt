package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.BackupFormat
import com.offerpk.musicdownloader.data.BackupSettings
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.SettingsResetGroup
import com.offerpk.musicdownloader.data.SettingsResetPolicy
import com.offerpk.musicdownloader.data.SettingsStore
import com.offerpk.musicdownloader.data.backupSettingsFields
import com.offerpk.musicdownloader.data.canonicalBackupSettings
import com.offerpk.musicdownloader.data.countSettingsChanges
import com.offerpk.musicdownloader.data.countSettingsPresent
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.58 slice B: Songs quality asal gaps.
 *
 * Shipped before (not rebuilt): global 128/320/M4A,
 * size preflight, storage warn, Wi-Fi only, budget
 * warn, extractor phone path. New here: per-minute MB
 * estimate in the selector, playlist-preview total
 * estimated MB, per-section quality seeded from
 * global with submit-time snapshot, and a mobile-data
 * warn-not-block toast. Categories never mix, queued
 * jobs keep their snapshot, nothing is deleted.
 */
class SectionQualityV458SliceBTest {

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

    // ---- Estimate math ----

    @Test fun perMinuteEstimatesAreHonest() {
        assertEquals(
            0.96,
            DownloadQualityPolicy.mbPerMinute(
                SettingsStore.QUALITY_MP3_128,
            ),
            0.0001,
        )
        assertEquals(
            2.4,
            DownloadQualityPolicy.mbPerMinute(
                SettingsStore.QUALITY_MP3_320,
            ),
            0.0001,
        )
        // M4A Best: original stream, up to ~160 kbps.
        assertEquals(
            1.2,
            DownloadQualityPolicy.mbPerMinute(
                SettingsStore.QUALITY_M4A_BEST,
            ),
            0.0001,
        )
        // Unknown quality reads as the 320 default,
        // never as a made-up number.
        assertEquals(
            2.4,
            DownloadQualityPolicy.mbPerMinute("flac_ultra"),
            0.0001,
        )
        assertEquals(
            2.4,
            DownloadQualityPolicy.mbPerMinute(null),
            0.0001,
        )
    }

    @Test fun durationAndPlaylistEstimates() {
        // 4 minutes at 128k = 3.84 MB.
        assertEquals(
            3.84,
            DownloadQualityPolicy.estimatedMb(
                SettingsStore.QUALITY_MP3_128, 240L,
            ),
            0.0001,
        )
        // Unknown duration estimates nothing.
        assertEquals(
            0.0,
            DownloadQualityPolicy.estimatedMb(
                SettingsStore.QUALITY_MP3_320, 0L,
            ),
            0.0001,
        )
        assertEquals(
            0.0,
            DownloadQualityPolicy.estimatedMb(
                SettingsStore.QUALITY_MP3_320, -5L,
            ),
            0.0001,
        )
        val estimate = DownloadQualityPolicy
            .playlistEstimate(
                SettingsStore.QUALITY_MP3_320,
                listOf(180L, 240L, 0L, -1L),
            )
        // 7 minutes at 2.4 MB/min; 2 unknown uncounted.
        assertEquals(16.8, estimate.totalMb, 0.0001)
        assertEquals(2, estimate.knownCount)
        assertEquals(2, estimate.unknownCount)
        val none = DownloadQualityPolicy.playlistEstimate(
            SettingsStore.QUALITY_M4A_BEST,
            listOf(0L, 0L),
        )
        assertEquals(0.0, none.totalMb, 0.0001)
        assertEquals(0, none.knownCount)
        assertEquals(2, none.unknownCount)
        val empty = DownloadQualityPolicy.playlistEstimate(
            SettingsStore.QUALITY_MP3_128, emptyList(),
        )
        assertEquals(0, empty.knownCount)
        assertEquals(0, empty.unknownCount)
    }

    @Test fun formatMbTrimsAndStaysUsDigits() {
        assertEquals("0.96", DownloadQualityPolicy.formatMb(0.96))
        assertEquals("1.2", DownloadQualityPolicy.formatMb(1.2))
        assertEquals("2.4", DownloadQualityPolicy.formatMb(2.4))
        assertEquals("12", DownloadQualityPolicy.formatMb(12.0))
        assertEquals(
            "16.8", DownloadQualityPolicy.formatMb(16.8),
        )
        assertEquals("0", DownloadQualityPolicy.formatMb(0.0))
        assertEquals("0", DownloadQualityPolicy.formatMb(-3.0))
        assertEquals(
            "0", DownloadQualityPolicy.formatMb(Double.NaN),
        )
    }

    // ---- Seed + snapshot ----

    @Test fun sectionSeedsFromGlobalUntilSetApart() {
        // Never set: seeded from the old global choice.
        assertEquals(
            SettingsStore.QUALITY_MP3_128,
            DownloadQualityPolicy.resolveSectionQuality(
                null, SettingsStore.QUALITY_MP3_128,
            ),
        )
        assertEquals(
            SettingsStore.QUALITY_M4A_BEST,
            DownloadQualityPolicy.resolveSectionQuality(
                null, SettingsStore.QUALITY_M4A_BEST,
            ),
        )
        // Own choice wins over global.
        assertEquals(
            SettingsStore.QUALITY_MP3_128,
            DownloadQualityPolicy.resolveSectionQuality(
                SettingsStore.QUALITY_MP3_128,
                SettingsStore.QUALITY_MP3_320,
            ),
        )
        // Corrupt stored value falls back to the seed,
        // corrupt global to the 320 default.
        assertEquals(
            SettingsStore.QUALITY_M4A_BEST,
            DownloadQualityPolicy.resolveSectionQuality(
                "flac_ultra",
                SettingsStore.QUALITY_M4A_BEST,
            ),
        )
        assertEquals(
            SettingsStore.QUALITY_MP3_320,
            DownloadQualityPolicy.resolveSectionQuality(
                null, "flac_ultra",
            ),
        )
        assertEquals(
            SettingsStore.QUALITY_MP3_320,
            DownloadQualityPolicy.resolveSectionQuality(
                null, null,
            ),
        )
    }

    @Test fun snapshotUsesKnownSectionOnly() {
        // Known section: its own stored quality.
        assertEquals(
            SettingsStore.QUALITY_MP3_128,
            DownloadQualityPolicy.snapshotQuality(
                ContentCategory.NAAT,
                SettingsStore.QUALITY_MP3_128,
                SettingsStore.QUALITY_MP3_320,
            ),
        )
        // Known section, never set: global seed.
        assertEquals(
            SettingsStore.QUALITY_M4A_BEST,
            DownloadQualityPolicy.snapshotQuality(
                ContentCategory.QAWWALI,
                null,
                SettingsStore.QUALITY_M4A_BEST,
            ),
        )
        // Unknown section (auto-classify): global,
        // never a guessed section's quality.
        assertEquals(
            SettingsStore.QUALITY_MP3_320,
            DownloadQualityPolicy.snapshotQuality(
                null,
                SettingsStore.QUALITY_MP3_128,
                SettingsStore.QUALITY_MP3_320,
            ),
        )
    }

    @Test fun engineSnapshotsSectionAndKeepsQueued() {
        val engine = source("download/DownloadEngine.kt")
        // Every new-job snapshot site asks submitQuality
        // (YouTube, downloadAnyway, shared, retry).
        assertEquals(
            4,
            Regex("submitQuality\\(category\\)")
                .findAll(engine).count(),
        )
        assertTrue(engine.contains("rawQualityForCategory"))
        // A job carrying its own snapshot keeps it:
        // decode first, fresh snapshot only as fallback.
        assertTrue(
            engine.contains(
                "QueueDownloadOptions.decodeSnapshot(options)",
            ),
        )
        // Podcast keeps the global quality (not a
        // Songs/Naat/Qawwali section job).
        assertTrue(
            engine.contains(
                "private fun qualityBitrate(): String = " +
                    "when (settings.downloadQuality)",
            ),
        )
    }

    @Test fun settingsKeysAreSeparatePerSection() {
        val store = source("data/SettingsStore.kt")
        assertTrue(
            store.contains(
                "\"download_quality_songs\"",
            ),
        )
        assertTrue(
            store.contains("\"download_quality_naat\""),
        )
        assertTrue(
            store.contains(
                "\"download_quality_qawwali\"",
            ),
        )
        // Reset group carries exactly the three keys.
        val keys = SettingsResetPolicy.keysFor(
            SettingsResetGroup.DOWNLOADS_NETWORK,
        )
        assertTrue("download_quality_songs" in keys)
        assertTrue("download_quality_naat" in keys)
        assertTrue("download_quality_qawwali" in keys)
        // Never-reset guard untouched by the new keys.
        assertTrue(
            SettingsResetPolicy.allKeys
                .intersect(SettingsResetPolicy.neverKeys)
                .isEmpty(),
        )
    }

    // ---- Backup additive / old restore safe ----

    @Test fun backupRoundTripsSectionQualities() {
        val settings = BackupSettings(
            downloadQuality = SettingsStore.QUALITY_MP3_320,
            songsDownloadQuality =
                SettingsStore.QUALITY_MP3_128,
            naatDownloadQuality =
                SettingsStore.QUALITY_M4A_BEST,
            // Qawwali never set apart: absent.
            qawwaliDownloadQuality = null,
        )
        val json = BackupFormat.settingsToJson(settings)
        assertEquals(
            "mp3_128", json.getString("songsDownloadQuality"),
        )
        assertEquals(
            "m4a_best", json.getString("naatDownloadQuality"),
        )
        assertFalse(json.has("qawwaliDownloadQuality"))
        val parsed = BackupFormat.parseSettings(json)
        assertEquals(settings, parsed)
        assertEquals(
            settings, canonicalBackupSettings(settings),
        )
        // Counted in preview/undo like every field.
        assertEquals(3, countSettingsPresent(settings))
        val names = backupSettingsFields(settings)
            .map { it.first }
        assertTrue("songsDownloadQuality" in names)
        assertTrue("naatDownloadQuality" in names)
        assertTrue("qawwaliDownloadQuality" in names)
    }

    @Test fun oldBackupLeavesSectionsAlone() {
        // Pre-v4.58 backup: only the global quality.
        val old = BackupFormat.parseSettings(
            JSONObject(
                """{"downloadQuality":"mp3_128"}""",
            ),
        )
        assertEquals("mp3_128", old.downloadQuality)
        assertNull(old.songsDownloadQuality)
        assertNull(old.naatDownloadQuality)
        assertNull(old.qawwaliDownloadQuality)
        // Against a phone with section choices, the old
        // backup changes only the global field.
        val phone = BackupSettings(
            downloadQuality = SettingsStore.QUALITY_MP3_320,
            songsDownloadQuality =
                SettingsStore.QUALITY_M4A_BEST,
            naatDownloadQuality =
                SettingsStore.QUALITY_MP3_128,
        )
        assertEquals(1, countSettingsChanges(old, phone))
        // Invalid section values are dropped, not applied.
        val bad = BackupFormat.parseSettings(
            JSONObject(
                """{"songsDownloadQuality":"flac_ultra",""" +
                    """"naatDownloadQuality":"mp3_128"}""",
            ),
        )
        assertNull(bad.songsDownloadQuality)
        assertEquals("mp3_128", bad.naatDownloadQuality)
        // Canonical form drops invalid section values too.
        val canonical = canonicalBackupSettings(
            BackupSettings(
                songsDownloadQuality = " flac_ultra ",
                naatDownloadQuality = " mp3_320 ",
            ),
        )
        assertNull(canonical.songsDownloadQuality)
        assertEquals("mp3_320", canonical.naatDownloadQuality)
    }

    @Test fun backupWriteAnchorsPerSection() {
        val export = source("data/BackupExport.kt")
        assertTrue(
            export.contains("rawQualityForCategory"),
        )
        assertTrue(
            export.contains("\"songsDownloadQuality\" ->"),
        )
        assertTrue(
            export.contains("\"naatDownloadQuality\" ->"),
        )
        assertTrue(
            export.contains("\"qawwaliDownloadQuality\" ->"),
        )
    }

    // ---- Mobile-data warn-not-block policy ----

    @Test fun mobileWarnPolicyMatrix() {
        fun warn(
            manual: Boolean = true,
            metered: Boolean = true,
            wifiOnly: Boolean = false,
            decision: BudgetDecision =
                BudgetDecision.ALLOW,
            last: Long = 0L,
            now: Long = 1_000_000L,
        ) = DownloadDataSaver.shouldWarnMobileData(
            manual, metered, wifiOnly, decision, last, now,
        )
        // The one warning case.
        assertTrue(warn())
        // Automatic downloads never toast.
        assertFalse(warn(manual = false))
        // Unmetered: nothing to warn about.
        assertFalse(warn(metered = false))
        // Wi-Fi Only on: the job held for Wi-Fi instead.
        assertFalse(warn(wifiOnly = true))
        // Budget warn/pause already told the user.
        assertFalse(warn(decision = BudgetDecision.WARN))
        assertFalse(warn(decision = BudgetDecision.PAUSE))
    }

    @Test fun mobileWarnCooldown() {
        val cooldown =
            DownloadDataSaver.MOBILE_WARN_COOLDOWN_MS
        val t0 = 5_000_000L
        fun warn(last: Long, now: Long) =
            DownloadDataSaver.shouldWarnMobileData(
                manual = true,
                metered = true,
                wifiOnlyEnabled = false,
                budgetDecision = BudgetDecision.ALLOW,
                lastWarnAtMs = last,
                nowMs = now,
            )
        assertTrue(warn(0L, t0))
        // Inside cooldown: a batch warns once.
        assertFalse(warn(t0, t0 + 1L))
        assertFalse(warn(t0, t0 + cooldown - 1L))
        // Cooldown over: warns again.
        assertTrue(warn(t0, t0 + cooldown))
        // Backwards clock counts as inside cooldown.
        assertFalse(warn(t0, t0 - 60_000L))
    }

    @Test fun mobileWarnNeverBlocksAnchors() {
        val engine = source("download/DownloadEngine.kt")
        assertTrue(engine.contains("warnMobileDataIfNeeded"))
        assertTrue(
            engine.contains(
                "R.string.download_mobile_data_warning",
            ),
        )
        // Warn only after a job really queued (added),
        // beside the low-storage warn; no gate added.
        assertEquals(
            2,
            Regex(
                "if \\(added\\) warnMobileDataIfNeeded",
            ).findAll(engine).count(),
        )
    }

    // ---- UI / strings EN+UR ----

    @Test fun selectorAndPlaylistEstimateAnchors() {
        val screen = source("ui/DownloadScreen.kt")
        assertTrue(screen.contains("setSectionQuality"))
        assertTrue(screen.contains("sectionQualities"))
        assertTrue(
            screen.contains("v458_quality_per_minute_short"),
        )
        assertTrue(
            screen.contains("v458_quality_option_a11y"),
        )
        assertTrue(
            screen.contains("v458_quality_m4a_note"),
        )
        assertTrue(
            screen.contains("v458_playlist_estimate"),
        )
        assertTrue(
            screen.contains("PlaylistPreviewPolicy"),
        )
        val share = source("ShareActivity.kt")
        assertTrue(share.contains("qualityForCategory"))
        assertTrue(share.contains("setQualityForCategory"))
        assertTrue(
            share.contains("v458_quality_per_minute_short"),
        )
    }

    @Test fun stringsExistInEnglishAndUrdu() {
        val en = resSource("values/strings.xml")
        val ur = resSource("values-ur/strings.xml")
        val names = listOf(
            "v458_quality_section_note",
            "v458_quality_per_minute",
            "v458_quality_per_minute_short",
            "v458_quality_m4a_note",
            "v458_quality_option_a11y",
            "v458_playlist_estimate",
            "v458_playlist_estimate_unknown",
            "v458_playlist_estimate_none",
            "download_mobile_data_warning",
        )
        for (name in names) {
            assertTrue(name, en.contains("name=\"$name\""))
            assertTrue(name, ur.contains("name=\"$name\""))
        }
        // Takreeban wording is in both languages.
        assertTrue(en.contains("About %1\$s MB per minute"))
        assertTrue(ur.contains("تقریباً"))
        // Warn-not-block wording says it still starts.
        assertTrue(en.contains("It will still start"))
        assertTrue(ur.contains("پھر بھی شروع ہوگا"))
    }
}
