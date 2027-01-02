package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.SettingsStore
import java.util.Locale

/**
 * Per-section download quality + honest size estimates
 * (v4.58 slice B).
 *
 * Songs / Naat / Qawwali each keep their own quality key.
 * A section the user has never set is SEEDED from the
 * global quality they used before (the old single
 * choice), so upgrading changes nothing until they set a
 * section apart. The seed is a read-time fallback, never
 * a write: absence stays absence, which is what lets an
 * older backup (no section fields) restore without
 * touching the phone's section choices, and lets reset /
 * undo restore absence exactly.
 *
 * Estimates are labelled "about" everywhere they show:
 * MP3 128k / 320k are fixed encoder bitrates, M4A Best
 * is the original stream (YouTube's best audio is up to
 * about 160 kbps, often less), so its per-minute figure
 * is a ceiling, not a promise. Decimal MB (1 MB =
 * 1,000,000 bytes) keeps the numbers a user can check:
 * 128 kbps = 0.96 MB/min, 320 kbps = 2.4 MB/min,
 * ~160 kbps = 1.2 MB/min.
 *
 * Pure logic only; SettingsStore / engines / UI feed it.
 */
object DownloadQualityPolicy {

    /** The only quality values any store may hold. */
    fun normalize(value: String?): String? = when (value) {
        SettingsStore.QUALITY_MP3_128,
        SettingsStore.QUALITY_MP3_320,
        SettingsStore.QUALITY_M4A_BEST,
        -> value
        else -> null
    }

    /**
     * Effective quality for one section: its own stored
     * choice when valid, else seeded from the global
     * choice, else the long-standing MP3 320 default. A
     * corrupt stored value never wins and never spreads
     * into another section.
     */
    fun resolveSectionQuality(
        storedSection: String?,
        global: String?,
    ): String = normalize(storedSection)
        ?: normalize(global)
        ?: SettingsStore.QUALITY_MP3_320

    /**
     * Quality a NEW job snapshots at submit time (v4.58):
     * a known section uses that section's quality; an
     * auto-classify job (category still unknown) uses the
     * global choice, exactly as before — the section is
     * never guessed to pick a quality. Jobs that already
     * carry a snapshot never reach here: their queued
     * quality is unchanged by later setting changes.
     */
    fun snapshotQuality(
        category: ContentCategory?,
        storedSection: String?,
        global: String?,
    ): String = if (category == null) {
        normalize(global) ?: SettingsStore.QUALITY_MP3_320
    } else {
        resolveSectionQuality(storedSection, global)
    }

    /** Nominal bitrate behind each estimate, kbps. */
    fun estimateKbps(quality: String?): Int = when (
        normalize(quality)
    ) {
        SettingsStore.QUALITY_MP3_128 -> 128
        SettingsStore.QUALITY_M4A_BEST -> 160
        else -> 320
    }

    /** About how many MB one minute takes at [quality]. */
    fun mbPerMinute(quality: String?): Double =
        estimateKbps(quality) * 60.0 / 8.0 / 1000.0

    /**
     * About how many MB [durationSec] takes. Unknown /
     * non-positive duration estimates nothing (0.0) —
     * callers count those separately and say so, never
     * invent a length.
     */
    fun estimatedMb(
        quality: String?,
        durationSec: Long,
    ): Double = if (durationSec <= 0L) {
        0.0
    } else {
        mbPerMinute(quality) * durationSec / 60.0
    }

    /** One playlist-preview estimate: total + coverage. */
    data class PlaylistEstimate(
        val totalMb: Double,
        val knownCount: Int,
        val unknownCount: Int,
    )

    /**
     * Total estimated MB for the selected playlist
     * entries from their known durations. Entries with
     * no duration are counted as unknown and add
     * nothing, so the UI can say they are not counted.
     */
    fun playlistEstimate(
        quality: String?,
        durationsSec: List<Long>,
    ): PlaylistEstimate {
        var total = 0.0
        var known = 0
        var unknown = 0
        for (duration in durationsSec) {
            if (duration > 0L) {
                known++
                total += estimatedMb(quality, duration)
            } else {
                unknown++
            }
        }
        return PlaylistEstimate(total, known, unknown)
    }

    /**
     * MB for display: two decimals at most, trailing
     * zeros trimmed (0.96, 1.2, 2.4, 12, 12.5), always
     * Locale.US digits so the number reads the same in
     * English and Urdu.
     */
    fun formatMb(mb: Double): String {
        val safe = if (mb.isFinite() && mb > 0.0) mb else 0.0
        val text = "%.2f".format(Locale.US, safe)
        return text.trimEnd('0').trimEnd('.')
            .ifEmpty { "0" }
    }
}
