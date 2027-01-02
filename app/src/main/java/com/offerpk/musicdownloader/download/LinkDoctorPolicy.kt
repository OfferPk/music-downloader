package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.ContentCategoryClassifier
import com.offerpk.musicdownloader.data.SettingsStore

/**
 * Songs Download Link Doctor preflight (v4.60 slice B).
 *
 * Duplicate audit before building this: the batch
 * intake already marks duplicate / unsupported /
 * private-looking links inside one paste, and the
 * v4.59 playlist preview already marks owned/queued
 * songs inside a playlist. Neither answers the
 * single-link question before Download is tapped:
 * is this one song, a playlist, a Short, live now or
 * upcoming, how long is it, is it already in the
 * chosen section, does an audio format exist for the
 * chosen quality, and does the title clearly belong
 * to another section?
 *
 * This object is the pure decision layer for that
 * card. It never blocks: live, upcoming, duplicate
 * and wrong-section findings are warnings only
 * ([Report.downloadAllowed] is always true), the
 * existing download / duplicate-dialog / gate paths
 * still decide at download time, and nothing here
 * queues, downloads, updates the engine, deletes or
 * rewrites a library row. Section truth is exact:
 * a copy in Naat never reads as a copy in Songs —
 * it is named as owned elsewhere, so sections never
 * mix in the marking either.
 */
object LinkDoctorPolicy {

    /** What the pasted link is, before any download. */
    enum class Kind {
        SINGLE, PLAYLIST, SHORTS, LIVE, UPCOMING,
        UNKNOWN,
    }

    /** One warning line on the card; none of them block. */
    enum class Warning {
        LIVE_NOW,
        UPCOMING,
        WAS_LIVE,
        SHORTS,
        PLAYLIST,
        DUPLICATE_IN_SECTION,
        OWNED_ELSEWHERE,
        QUEUED_IN_SECTION,
        QUEUED_ELSEWHERE,
        WRONG_SECTION,
        CONFLICTING_SECTION,
        NO_AUDIO_FORMAT,
        DURATION_UNKNOWN,
        LONG_DURATION,
    }

    /** One format the extractor reported for the link. */
    data class FormatInfo(
        val ext: String?,
        val acodec: String?,
        val vcodec: String?,
        /** Audio bitrate in kbps; 0 when unreported. */
        val abrKbps: Double = 0.0,
    ) {
        val hasAudio: Boolean
            get() = !acodec.isNullOrBlank() &&
                !acodec.equals("none", ignoreCase = true)
    }

    /**
     * Metadata read for the doctor card only. Every
     * field is as reported; blank/zero means unknown,
     * never guessed. [liveStatus] is yt-dlp's own
     * wording: is_live / is_upcoming / was_live /
     * post_live / not_live.
     */
    data class Metadata(
        val title: String = "",
        val uploader: String = "",
        val durationSec: Long = 0L,
        val liveStatus: String? = null,
        val formats: List<FormatInfo> = emptyList(),
    )

    /** Format truth for the chosen quality. */
    enum class FormatVerdict {
        /** Metadata not read yet (or unreadable). */
        NOT_CHECKED,

        /** Checked: no audio format was reported. */
        NO_AUDIO,

        /** Audio exists; MP3 is made from it. */
        MP3_FROM_AUDIO,

        /** Native M4A audio exists for M4A Best. */
        M4A_NATIVE,

        /** Audio exists but no native M4A stream. */
        M4A_FALLBACK,
    }

    data class Report(
        val kind: Kind,
        val title: String,
        val durationSec: Long,
        /** Section the user picked; null = Auto. */
        val chosenSection: ContentCategory?,
        /** Exact sections already holding this track. */
        val ownedSections: Set<ContentCategory>,
        /** Exact sections it is already queued in. */
        val queuedSections: Set<ContentCategory>,
        /** Clear title evidence, else null. */
        val suggestedSection: ContentCategory?,
        val formatVerdict: FormatVerdict,
        /** Best reported audio ext, e.g. "m4a". */
        val bestAudioExt: String?,
        /** Best reported audio kbps, 0 = unreported. */
        val bestAudioKbps: Int,
        val warnings: List<Warning>,
    ) {
        /**
         * Warn, never block (the slice rule): even a
         * live, upcoming, duplicate or wrong-section
         * link keeps its Download button; the normal
         * download path answers honestly from there.
         */
        val downloadAllowed: Boolean get() = true

        /** Already in the picked section, exactly. */
        val duplicateInChosenSection: Boolean
            get() = chosenSection != null &&
                chosenSection in ownedSections

        /** Owned, but only in other section(s). */
        val ownedElsewhere: Set<ContentCategory>
            get() = if (chosenSection == null) {
                emptySet()
            } else {
                ownedSections - chosenSection
            }
    }

    /**
     * Link kind from the URL shape alone, readable
     * instantly before any network read. A watch link
     * carrying a list is a playlist link here, exactly
     * as the Download button already treats it.
     * Live/upcoming refine later from metadata; a
     * /live/ path is live-shaped already. Non-YouTube
     * ready links (Facebook/TikTok/web) are one item.
     */
    fun urlKind(url: String): Kind {
        val raw = url.trim().lowercase()
        if (raw.isEmpty()) return Kind.UNKNOWN
        val host = BatchLinkIntake.hostOf(raw).orEmpty()
        val isYouTube = host == "youtube.com" ||
            host.endsWith(".youtube.com") ||
            host == "youtu.be" ||
            host.endsWith(".youtu.be")
        if (!isYouTube) {
            return if (host.contains('.')) {
                Kind.SINGLE
            } else {
                Kind.UNKNOWN
            }
        }
        val path = raw.substringAfter("://", raw)
            .substringAfter('/', "")
            .substringBefore('?')
            .substringBefore('#')
        return when {
            path.startsWith("shorts/") -> Kind.SHORTS
            path.startsWith("live/") -> Kind.LIVE
            path == "playlist" ||
                Regex("[?&]list=[^&#]+")
                    .containsMatchIn(raw) -> Kind.PLAYLIST
            path == "watch" ||
                host.contains("youtu.be") ||
                path.startsWith("embed/") ||
                path.startsWith("v/") -> Kind.SINGLE
            else -> Kind.UNKNOWN
        }
    }

    /**
     * Refine the URL kind with reported metadata.
     * A playlist stays a playlist (its entries are
     * judged in the playlist preview, not here);
     * is_live / is_upcoming name the stream state a
     * plain watch link cannot show by itself.
     */
    fun refinedKind(
        urlKind: Kind,
        metadata: Metadata?,
    ): Kind {
        if (urlKind == Kind.PLAYLIST || metadata == null) {
            return urlKind
        }
        return when (
            metadata.liveStatus?.trim()?.lowercase()
        ) {
            "is_live" -> Kind.LIVE
            "is_upcoming" -> Kind.UPCOMING
            else -> urlKind
        }
    }

    /** Format verdict for [quality] from [metadata]. */
    fun formatVerdict(
        quality: String?,
        metadata: Metadata?,
    ): FormatVerdict {
        if (metadata == null) {
            return FormatVerdict.NOT_CHECKED
        }
        val audio = metadata.formats.filter { it.hasAudio }
        if (audio.isEmpty()) return FormatVerdict.NO_AUDIO
        return if (quality == SettingsStore.QUALITY_M4A_BEST) {
            if (audio.any {
                    it.ext.equals("m4a", ignoreCase = true)
                }
            ) {
                FormatVerdict.M4A_NATIVE
            } else {
                FormatVerdict.M4A_FALLBACK
            }
        } else {
            FormatVerdict.MP3_FROM_AUDIO
        }
    }

    /** Best reported audio format: highest kbps wins. */
    fun bestAudio(metadata: Metadata?): FormatInfo? =
        metadata?.formats
            ?.filter { it.hasAudio }
            ?.maxByOrNull { it.abrKbps }

    /** Over two hours: worth naming before queueing. */
    const val LONG_DURATION_SEC = 2L * 60L * 60L

    /**
     * Build the card report. [titleHint] is the text
     * pasted beside the link; it only feeds the
     * section suggestion until real metadata lands.
     * Owned/queued sets are exact-section sets from
     * the caller (live file checked there); this
     * layer only names them, never merges them.
     */
    fun report(
        url: String,
        chosenSection: ContentCategory?,
        quality: String?,
        metadata: Metadata? = null,
        ownedSections: Set<ContentCategory> = emptySet(),
        queuedSections: Set<ContentCategory> = emptySet(),
        titleHint: String = "",
    ): Report {
        val kind = refinedKind(urlKind(url), metadata)
        val title = metadata?.title?.takeIf {
            it.isNotBlank()
        } ?: titleHint.trim()
        val conflicting = title.isNotBlank() &&
            ContentCategoryClassifier
                .hasConflictingStrongEvidence(
                    title, metadata?.uploader.orEmpty(),
                )
        val suggested = if (title.isBlank() || conflicting) {
            null
        } else {
            ContentCategoryClassifier
                .classifyForAiUnambiguous(
                    title, metadata?.uploader.orEmpty(),
                )
        }
        val verdict = formatVerdict(quality, metadata)
        val best = bestAudio(metadata)
        val duration = metadata?.durationSec
            ?.coerceAtLeast(0L) ?: 0L

        val warnings = mutableListOf<Warning>()
        when (kind) {
            Kind.LIVE -> warnings += Warning.LIVE_NOW
            Kind.UPCOMING -> warnings += Warning.UPCOMING
            Kind.SHORTS -> warnings += Warning.SHORTS
            Kind.PLAYLIST -> warnings += Warning.PLAYLIST
            else -> Unit
        }
        if (metadata?.liveStatus?.trim()?.lowercase() in
            setOf("was_live", "post_live")
        ) {
            warnings += Warning.WAS_LIVE
        }
        if (chosenSection != null &&
            chosenSection in ownedSections
        ) {
            warnings += Warning.DUPLICATE_IN_SECTION
        } else if (ownedSections.isNotEmpty()) {
            // Auto, or owned only elsewhere: named, but
            // never read as a duplicate in the picked
            // section — sections do not mix.
            warnings += Warning.OWNED_ELSEWHERE
        }
        if (chosenSection != null &&
            chosenSection in queuedSections
        ) {
            warnings += Warning.QUEUED_IN_SECTION
        } else if (queuedSections.isNotEmpty()) {
            warnings += Warning.QUEUED_ELSEWHERE
        }
        if (conflicting) {
            warnings += Warning.CONFLICTING_SECTION
        } else if (chosenSection != null &&
            suggested != null &&
            suggested != chosenSection
        ) {
            warnings += Warning.WRONG_SECTION
        }
        if (verdict == FormatVerdict.NO_AUDIO) {
            warnings += Warning.NO_AUDIO_FORMAT
        }
        if (metadata != null && duration <= 0L &&
            kind != Kind.LIVE && kind != Kind.UPCOMING &&
            kind != Kind.PLAYLIST
        ) {
            warnings += Warning.DURATION_UNKNOWN
        }
        if (duration > LONG_DURATION_SEC) {
            warnings += Warning.LONG_DURATION
        }

        return Report(
            kind = kind,
            title = title,
            durationSec = duration,
            chosenSection = chosenSection,
            ownedSections = ownedSections,
            queuedSections = queuedSections,
            suggestedSection = suggested,
            formatVerdict = verdict,
            bestAudioExt = best?.ext
                ?.takeIf { it.isNotBlank() }
                ?.lowercase(),
            bestAudioKbps = best?.abrKbps
                ?.takeIf { it > 0.0 }
                ?.let { kotlin.math.round(it).toInt() }
                ?: 0,
            warnings = warnings,
        )
    }

    /**
     * Duration as m:ss / h:mm:ss with US digits in
     * both languages; null when unknown, so the card
     * shows the unknown wording instead of 0:00.
     */
    fun formatDuration(durationSec: Long): String? {
        if (durationSec <= 0L) return null
        val hours = durationSec / 3600L
        val minutes = (durationSec % 3600L) / 60L
        val seconds = durationSec % 60L
        return if (hours > 0L) {
            "%d:%02d:%02d".format(hours, minutes, seconds)
        } else {
            "%d:%02d".format(minutes, seconds)
        }
    }
}
