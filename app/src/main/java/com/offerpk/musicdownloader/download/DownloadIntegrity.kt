package com.offerpk.musicdownloader.download

import android.media.MediaMetadataRetriever
import androidx.annotation.StringRes
import com.offerpk.musicdownloader.R
import java.io.File

/**
 * Download integrity + recovery rules, shared by all three engines
 * (YouTube/shared, TikTok, Facebook).
 *
 * A yt-dlp exit code of 0 is not proof the file on disk is whole:
 * a dropped connection, a killed process or a bad merge can leave a
 * truncated or unreadable file behind, and before this check that
 * file went straight into the library / public folder and only
 * failed later, at play time, with no explanation.
 *
 * Contract:
 * - [verify] runs BEFORE a finished download is published or added
 *   to the library. It checks the file exists, is not empty/tiny,
 *   can be probed for a real duration (playability), carries the
 *   expected kind of track, and is not drastically shorter than the
 *   duration the source reported (truncation). Embedded title/artist
 *   metadata is read where feasible but its absence never fails a
 *   download — tagging is best-effort in the engines.
 * - A file that fails is NEVER deleted. [quarantine] renames it to
 *   "<name>.corrupt-<timestamp>" so the bytes survive, the broken
 *   file leaves the song/video lists, and a retry can download
 *   fresh instead of yt-dlp reporting "already downloaded" for the
 *   corrupt copy. Quarantined files are swept only after
 *   [QUARANTINE_MAX_AGE_MS].
 * - Orphan temps from a crashed auto-sort / trim
 *   (".autosort-<n>.tmp", "trim-pcm-<n>.tmp") are swept only once
 *   a day old, whatever sweep asks: a fresher one may belong to a
 *   move/trim still running, and no cancel may delete it mid-copy.
 * - Partial files (.part/.ytdl/merge temps) are kept after a
 *   failure so a retry or a process-death restore can resume them
 *   (engines pass --continue). They are swept at once only on an
 *   explicit cancel, and at app start only once they are older
 *   than [STALE_PART_MAX_AGE_MS]. A real song/video file name never
 *   matches the partial patterns, so the sweep cannot delete user
 *   audio.
 */
object DownloadIntegrity {

    enum class Reason {
        OK, MISSING, EMPTY, TOO_SMALL, UNREADABLE,
        NO_AUDIO, NO_VIDEO, TRUNCATED, WRONG_DURATION,
    }

    /** What the platform probe could read from the file. */
    data class Probe(
        val readable: Boolean,
        val durationMs: Long?,
        val hasAudio: Boolean?,
        val hasVideo: Boolean?,
        val title: String?,
        val artist: String?,
        val bitrateBps: Long?,
    )

    data class Result(
        val ok: Boolean,
        val reason: Reason,
        val sizeBytes: Long,
        val probe: Probe?,
        val expectedDurationSec: Long,
    ) {
        /** Real duration from the file itself; 0 when unknown. */
        val durationSec: Long
            get() = (probe?.durationMs ?: 0L) / 1000L

        /**
         * One plain line for the user as a string resource (EN/UR in
         * strings.xml); the engine resolves it with its Context.
         * [isVideo] picks the song/video wording. 0 when OK.
         */
        @StringRes
        fun userMessageRes(isVideo: Boolean): Int = when (reason) {
            Reason.OK -> 0
            Reason.MISSING ->
                if (isVideo) R.string.err_file_missing_video
                else R.string.err_file_missing_song
            else ->
                if (isVideo) R.string.err_incomplete_video
                else R.string.err_incomplete_song
        }

        /** Raw detail for the Error "Details" view. */
        fun details(): String =
            "integrity=${reason.name} sizeBytes=$sizeBytes " +
                "durationMs=${probe?.durationMs} " +
                "expectedSec=$expectedDurationSec " +
                "hasAudio=${probe?.hasAudio} hasVideo=${probe?.hasVideo} " +
                "bitrate=${probe?.bitrateBps}"
    }

    /** Below this an "audio" file cannot hold a playable song. */
    const val MIN_AUDIO_BYTES = 8L * 1024L

    /** Below this a "video" file cannot hold a playable clip. */
    const val MIN_VIDEO_BYTES = 32L * 1024L

    /** Partials older than this are swept at app start. */
    const val STALE_PART_MAX_AGE_MS = 7L * 24L * 60L * 60L * 1000L

    /** Quarantined corrupt files are kept this long, then swept. */
    const val QUARANTINE_MAX_AGE_MS = 7L * 24L * 60L * 60L * 1000L

    /** Orphan auto-sort/trim temps are swept only past this age. */
    const val ORPHAN_TEMP_MAX_AGE_MS = 24L * 60L * 60L * 1000L

    /**
     * Containers MediaMetadataRetriever often cannot probe even
     * though the player can play them. For these an unreadable
     * probe is not proof of corruption, so size-versus-duration
     * plausibility decides instead. mp3/m4a/mp4 (what the engines
     * actually produce) stay strict.
     */
    private val LENIENT_EXTENSIONS =
        setOf("opus", "ogg", "aac", "flac", "webm", "mkv")

    /** Verify a finished download on disk. Never throws. */
    fun verify(
        file: File,
        expectedDurationSec: Long,
        isVideo: Boolean,
    ): Result {
        val exists = file.exists()
        val isFile = exists && file.isFile
        val size = if (isFile) file.length() else 0L
        val probe = if (isFile && size > 0L) probe(file) else null
        return evaluate(
            exists = exists,
            isFile = isFile,
            sizeBytes = size,
            extension = file.extension.lowercase(),
            probe = probe,
            expectedDurationSec = expectedDurationSec,
            isVideo = isVideo,
        )
    }

    /**
     * The pure verdict, split from disk/Android so it is unit
     * testable. Conservative on purpose: it must never reject a
     * playable file (short clips, silent videos, missing tags,
     * containers the probe cannot read).
     */
    fun evaluate(
        exists: Boolean,
        isFile: Boolean,
        sizeBytes: Long,
        extension: String,
        probe: Probe?,
        expectedDurationSec: Long,
        isVideo: Boolean,
    ): Result {
        fun result(reason: Reason) = Result(
            ok = reason == Reason.OK,
            reason = reason,
            sizeBytes = sizeBytes,
            probe = probe,
            expectedDurationSec = expectedDurationSec,
        )
        if (!exists || !isFile) return result(Reason.MISSING)
        if (sizeBytes == 0L) return result(Reason.EMPTY)
        val minBytes = if (isVideo) MIN_VIDEO_BYTES else MIN_AUDIO_BYTES
        if (sizeBytes < minBytes) return result(Reason.TOO_SMALL)

        val durationMs = probe?.durationMs
        if (probe == null || !probe.readable ||
            durationMs == null || durationMs <= 0L
        ) {
            // Unprobeable. Strict for the containers the engines
            // produce; size-plausibility for the rest.
            if (extension.lowercase() !in LENIENT_EXTENSIONS) {
                return result(Reason.UNREADABLE)
            }
            val plausible = if (expectedDurationSec > 0L) {
                // >= ~48 kbps average for the reported duration.
                sizeBytes >= expectedDurationSec * 6_000L
            } else {
                sizeBytes >= if (isVideo) 256L * 1024L else 64L * 1024L
            }
            return result(if (plausible) Reason.OK else Reason.UNREADABLE)
        }

        // Track kind: an audio download with no audio track is
        // broken; a video download needs a video track but may
        // legitimately be silent, so audio is not required there.
        if (!isVideo && probe.hasAudio == false) {
            return result(Reason.NO_AUDIO)
        }
        if (isVideo && probe.hasVideo == false) {
            return result(Reason.NO_VIDEO)
        }

        // Truncation: drastically shorter than the source said.
        // Both conditions together (under 40% AND over 15s missing,
        // only for sources of 20s+) keep wrong source metadata and
        // short clips from false-rejecting a good file.
        if (expectedDurationSec >= 20L &&
            durationMs < expectedDurationSec * 400L &&
            expectedDurationSec * 1000L - durationMs > 15_000L
        ) {
            return result(Reason.TRUNCATED)
        }
        // Readable header, impossible bytes (v4.09): a
        // 20 KB file claiming 180 seconds cannot play it.
        if (durationMs >= 20_000L) {
            val floorPerSec = if (isVideo) 4_000L else 1_000L
            if (sizeBytes < durationMs / 1000L * floorPerSec) {
                return result(Reason.TRUNCATED)
            }
        }
        if (expectedDurationSec >= 20L &&
            durationMs > expectedDurationSec * 2_000L &&
            durationMs - expectedDurationSec * 1000L >
            120_000L
        ) {
            return result(Reason.WRONG_DURATION)
        }
        return result(Reason.OK)
    }

    /** Probe duration/tracks/metadata. Never throws. */
    fun probe(file: File): Probe {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            fun meta(key: Int): String? =
                retriever.extractMetadata(key)?.takeIf { it.isNotBlank() }
            Probe(
                readable = true,
                durationMs = meta(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull(),
                hasAudio = meta(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)
                    ?.let { it == "yes" },
                hasVideo = meta(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)
                    ?.let { it == "yes" },
                title = meta(MediaMetadataRetriever.METADATA_KEY_TITLE),
                artist = meta(MediaMetadataRetriever.METADATA_KEY_ARTIST),
                bitrateBps = meta(MediaMetadataRetriever.METADATA_KEY_BITRATE)
                    ?.toLongOrNull(),
            )
        } catch (_: Exception) {
            Probe(
                readable = false, durationMs = null, hasAudio = null,
                hasVideo = null, title = null, artist = null,
                bitrateBps = null,
            )
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
                // Nothing to release cleanly; the probe result stands.
            }
        }
    }

    /**
     * Rename a corrupt finished file out of the way — never delete
     * it. Returns the quarantined file, or null when the rename
     * failed (the original is then left exactly as it was).
     */
    fun quarantine(
        file: File,
        nowMs: Long = System.currentTimeMillis(),
    ): File? {
        if (!file.isFile) return null
        val parent = file.parentFile ?: return null
        var target = File(parent, "${file.name}.corrupt-$nowMs")
        var counter = 1
        while (target.exists()) {
            target = File(parent, "${file.name}.corrupt-$nowMs-${counter++}")
        }
        return if (file.renameTo(target)) target else null
    }

    /**
     * yt-dlp/ffmpeg partials only: "<name>.mp3.part",
     * "<name>.part-Frag0", "<name>.ytdl", merge temps
     * "<name>.temp.mp4", aria2 control files. Deliberately strict —
     * a finished song whose title merely contains ".part" (e.g.
     * "my.part.song.mp3") must never match.
     */
    fun isPartFile(name: String): Boolean {
        val lower = name.lowercase()
        return lower.endsWith(".part") ||
            lower.endsWith(".ytdl") ||
            lower.endsWith(".aria2") ||
            PART_FRAGMENT.matches(lower) ||
            MERGE_TEMP.matches(lower)
    }

    private val PART_FRAGMENT = Regex(""".*\.part-frag\d+$""")
    private val MERGE_TEMP =
        Regex(""".*\.temp\.(mp4|m4a|mp3|webm|mkv)$""")

    /**
     * Exact output identity of one download job
     * (v4.50 Core 3): the deterministic name its
     * engine writes, known before the transfer starts.
     * [PREFIX] jobs write "<token>.<ext>" (YouTube
     * "<videoId>.mp3", shared "web-<id>.mp3", podcast
     * "podcast-<id>.mp3"); [SUFFIX_ID] jobs write
     * "<title>-<token>.<ext>" (Facebook/TikTok). The
     * cancel sweep and the usage seed match partials
     * by this identity only — time-window alone used
     * to delete another failed job's kept .part whose
     * mtime fell inside the cancelled task's window.
     * A token too short or carrying a path separator
     * or whitespace proves nothing and never matches
     * (zero-deletion bias).
     */
    data class OutputIdentity(
        val kind: Kind,
        val token: String,
    ) {
        enum class Kind { PREFIX, SUFFIX_ID }

        /** True when [name] is this job's own partial. */
        fun matchesPartial(name: String): Boolean {
            if (!isPartFile(name) || !tokenUsable()) {
                return false
            }
            val base = partialBaseName(name)
            return when (kind) {
                Kind.PREFIX ->
                    base == token ||
                        base.startsWith("$token.")
                Kind.SUFFIX_ID -> {
                    // "<title>-<id>.<ext>", plus the
                    // format-segment form merged streams
                    // leave ("<title>-<id>.f137.mp4").
                    // Dash/dot boundaries keep a longer
                    // id that merely contains this one
                    // from matching.
                    val stem = base.substringBeforeLast(
                        '.', base,
                    )
                    stem.endsWith("-$token") ||
                        stem.contains("-$token.")
                }
            }
        }

        private fun tokenUsable(): Boolean =
            token.length >= MIN_TOKEN_LENGTH &&
                token.none {
                    it == '/' || it == '\\' ||
                        it.isWhitespace()
                }

        companion object {
            /** Shorter tokens cannot prove identity. */
            const val MIN_TOKEN_LENGTH = 4

            fun prefix(token: String): OutputIdentity =
                OutputIdentity(Kind.PREFIX, token.trim())

            fun suffixId(token: String): OutputIdentity =
                OutputIdentity(Kind.SUFFIX_ID, token.trim())
        }
    }

    /**
     * The output name under a partial suffix:
     * "song.mp3.part" -> "song.mp3",
     * "song.mp3.part-Frag0" -> "song.mp3",
     * "song.temp.mp4" -> "song", "song.mp3.ytdl" ->
     * "song.mp3". Non-partials return unchanged.
     */
    fun partialBaseName(name: String): String {
        val lower = name.lowercase()
        return when {
            lower.endsWith(".part") ->
                name.dropLast(".part".length)
            PART_FRAGMENT.matches(lower) ->
                name.replace(
                    Regex(
                        """\.part-frag\d+$""",
                        RegexOption.IGNORE_CASE,
                    ),
                    "",
                )
            lower.endsWith(".ytdl") ->
                name.dropLast(".ytdl".length)
            lower.endsWith(".aria2") ->
                name.dropLast(".aria2".length)
            MERGE_TEMP.matches(lower) ->
                name.replace(
                    Regex(
                        """\.temp\.(mp4|m4a|mp3|webm|mkv)$""",
                        RegexOption.IGNORE_CASE,
                    ),
                    "",
                )
            else -> name
        }
    }

    /**
     * Kept resume bytes to seed the usage tracker
     * with (v4.50 Core 2), from (name, size) pairs in
     * the job's folders. Only this identity's own
     * ".part" files count — ".ytdl"/".aria2" control
     * files and merge temps are not downloaded bytes,
     * and another job's kept partial never seeds this
     * job. Several stream partials (merged video +
     * audio) seed by the LARGEST single file, because
     * yt-dlp progress is cumulative per stream file
     * and the first tick belongs to one stream;
     * fragment files of one stream sum instead, since
     * the cumulative tick includes every fragment
     * already on disk. No identity / no kept partial
     * = 0 (fresh download, first tick counts whole).
     */
    fun keptPartialSeedBytes(
        files: List<Pair<String, Long>>,
        identity: OutputIdentity?,
    ): Long {
        if (identity == null) return 0L
        var largestPart = 0L
        var fragmentSum = 0L
        for ((name, size) in files) {
            if (size <= 0L ||
                !identity.matchesPartial(name)
            ) {
                continue
            }
            val lower = name.lowercase()
            when {
                lower.endsWith(".part") ->
                    largestPart = maxOf(largestPart, size)
                PART_FRAGMENT.matches(lower) ->
                    fragmentSum =
                        if (fragmentSum >
                            Long.MAX_VALUE - size
                        ) {
                            Long.MAX_VALUE
                        } else {
                            fragmentSum + size
                        }
                else -> Unit
            }
        }
        return maxOf(largestPart, fragmentSum)
    }

    /**
     * A file [quarantine] renamed aside: "<name>.corrupt-<ts>" or
     * "<name>.corrupt-<ts>-<n>", nothing after the stamp. A finished
     * song whose title merely contains ".corrupt-" (e.g.
     * "my.corrupt-2020.mp3") must never match — the loose check
     * this replaces would have swept that user audio after a week.
     */
    fun isQuarantineFile(name: String): Boolean =
        QUARANTINE_FILE.matches(name.lowercase())

    private val QUARANTINE_FILE =
        Regex(""".*\.corrupt-\d+(-\d+)?$""")

    /**
     * A temp file only this app's own code creates, orphaned by a
     * crash/kill mid-move or mid-trim: the auto-sort copy temp
     * ".autosort-<random>.tmp" and the trimmer PCM spill
     * "trim-pcm-<random>.tmp". Strict on purpose — a user file
     * named "notes.tmp" or "trim-pcm-song.tmp" never matches.
     */
    fun isOrphanTempFile(name: String): Boolean =
        ORPHAN_TEMP_FILE.matches(name.lowercase())

    private val ORPHAN_TEMP_FILE =
        Regex("""(\.autosort-|trim-pcm-)\d+\.tmp$""")

    /**
     * Should the sweep remove this file? Partials only at/before
     * [partCutoffMs] (cancel passes "now", app start passes
     * now-minus-[STALE_PART_MAX_AGE_MS] so a restored download can
     * still resume); quarantined files only once older than
     * [QUARANTINE_MAX_AGE_MS]; orphan temps only once older than
     * [ORPHAN_TEMP_MAX_AGE_MS] (a cancel sweep must not delete a
     * temp an auto-sort/trim is still writing). Everything else —
     * every real song/video — never.
     */
    fun shouldSweep(
        name: String,
        lastModifiedMs: Long,
        nowMs: Long,
        partCutoffMs: Long,
    ): Boolean = when {
        isPartFile(name) -> lastModifiedMs <= partCutoffMs
        isQuarantineFile(name) ->
            nowMs - lastModifiedMs > QUARANTINE_MAX_AGE_MS
        isOrphanTempFile(name) ->
            nowMs - lastModifiedMs > ORPHAN_TEMP_MAX_AGE_MS
        else -> false
    }

    /**
     * Cancel sweep (v3.36): only partials this task itself
     * touched may go. The old cancel sweep removed EVERY
     * partial in the engine's folders, so cancelling one
     * song silently threw away the kept resume bytes of an
     * earlier failed song — its retry then restarted from
     * zero. A partial last modified before [taskStartMs]
     * belongs to another (kept) download and survives;
     * quarantined/orphan rules are unchanged.
     *
     * v4.50 Core 3: time-window alone still was not
     * identity — another failed job's kept .part whose
     * mtime fell inside this task's window (touched by
     * a retry, a parallel engine, clock granularity)
     * was deleted. A partial now goes only when its
     * name matches one of this task's registered
     * [OutputIdentity] values AND it was touched in
     * the window. No registered identity (cancelled
     * before the output id was known) or no match =
     * the file stays: identity unproven, zero
     * deletion, and a kept .part simply resumes on a
     * later retry. The cancelled job's own partial,
     * identity registered before its transfer, is
     * cleaned exactly as before.
     */
    fun shouldSweepOnCancel(
        name: String,
        lastModifiedMs: Long,
        nowMs: Long,
        taskStartMs: Long,
        otherActive: Boolean = false,
        identities: Set<OutputIdentity> = emptySet(),
    ): Boolean = when {
        // v4.17: a parallel engine may still be writing
        // its .part inside this task's time window in the
        // same folders; time alone cannot tell whose bytes
        // they are, so while another task is active no
        // .part is swept at all (kept bytes, zero deletion).
        otherActive && isPartFile(name) -> false
        // v4.16: upper bound too — a parallel engine's
        // fresh .part (modified after this task ended,
        // i.e. after nowMs snapshot) is never swept.
        // v4.50: and the name must prove it is THIS
        // task's output, not another job's kept bytes.
        isPartFile(name) ->
            lastModifiedMs in taskStartMs..nowMs &&
                identities.any { it.matchesPartial(name) }
        isQuarantineFile(name) ->
            nowMs - lastModifiedMs > QUARANTINE_MAX_AGE_MS
        isOrphanTempFile(name) ->
            nowMs - lastModifiedMs > ORPHAN_TEMP_MAX_AGE_MS
        else -> false
    }

    /**
     * Queue auto-retry delay for this failure, or null
     * when auto-retry must not happen (v4.10). Classified
     * by kind, not "retryable unless permanent": 429
     * honours Retry-After and retries once; bot-check,
     * postprocessing and save-path never auto-retry (the
     * engines already tried their fallbacks; hammering
     * again only deepens a block or repeats the same
     * write failure). A 403/signature refusal keeps its
     * proven queue retry (v3.54).
     */
    fun queueRetryDelayMs(
        message: String?,
        details: String?,
        count: Int,
        jitterFraction: Double = 0.0,
    ): Long? {
        if (count < 1 || count > 3) return null
        val combined = "${message.orEmpty()} ${details.orEmpty()}"
        val lower = combined.lowercase()
        // v4.16: storage/permanent verdicts first — a 403
        // that also says private/login/storage must never
        // auto-retry into a deeper block.
        if (isStorageFailure(lower)) return null
        val permanentPhrases = listOf(
            "private", "login", "log in", "sign in", "cookies",
            "unsupported url", "not a tiktok video",
            "not a facebook video", "not a youtube link",
            "age-restricted", "age restricted", "copyright",
            "not available in your country", "geo-restricted",
            "geo restricted", "account terminated",
            "private hai", "login chahiye", "sign-in mangti",
            "link facebook video ka nahi",
            "link tiktok video ka nahi",
            "youtube link nahi lagta",
            "facebook video link nahi lagta",
            "tiktok link nahi lagta", "playlist private hai",
        )
        // v4.16: bare "cookies" hint beside a proven
        // 403/signature refusal still retries (Chief
        // phone case v3.54); private/login/storage do not.
        val forbidden =
            YoutubeClients.isForbiddenOrSignatureError(combined)
        val phrases = if (forbidden) {
            permanentPhrases - "cookies"
        } else {
            permanentPhrases
        }
        if (phrases.any { it in lower }) return null
        if (forbidden) {
            return AntiBlockPolicy.queueRetryDelayMs(
                count, jitterFraction,
            )
        }
        // Engine-broken after forbidden: "signature
        // extraction failed" is a site refusal, not a
        // broken bundle (proven 403 case).
        if (EngineInitPolicy.isEngineBrokenError(combined)) {
            return null
        }
        return when (classifyDownloadError(combined)) {
            DownloadErrorKind.RATE_LIMITED -> {
                if (count > 1) {
                    null
                } else {
                    // v4.14: a Retry-After beyond the queue
                    // cap is honoured by NOT auto-retrying
                    // early; the honest rate-limit error
                    // stands and a manual retry stays open.
                    val serverSec = AntiBlockPolicy
                        .parseRetryAfterSec(combined)
                    if (serverSec != null &&
                        serverSec * 1000L > 120_000L
                    ) {
                        null
                    } else {
                        maxOf(
                            AntiBlockPolicy.queueRetryDelayMs(
                                count, jitterFraction,
                            ),
                            serverSec?.let { it * 1000L }
                                ?: 20_000L,
                        )
                    }
                }
            }
            DownloadErrorKind.BOT_CHECK,
            DownloadErrorKind.POSTPROCESSING,
            DownloadErrorKind.SAVE_PATH,
            DownloadErrorKind.STORAGE,
            DownloadErrorKind.ENGINE_BROKEN,
            DownloadErrorKind.AGE_RESTRICTED,
            DownloadErrorKind.LOGIN_REQUIRED,
            DownloadErrorKind.PLAYLIST_PRIVATE,
            DownloadErrorKind.PRIVATE_VIDEO,
            DownloadErrorKind.VIDEO_UNAVAILABLE,
            -> null
            DownloadErrorKind.FORBIDDEN,
            DownloadErrorKind.FORMAT_UNAVAILABLE,
            DownloadErrorKind.NETWORK,
            DownloadErrorKind.GENERIC,
            -> AntiBlockPolicy.queueRetryDelayMs(
                count, jitterFraction,
            )
        }
    }

    /**
     * Is auto-retrying this failure sensible? Permanent
     * failures (private/login/unsupported/removed) would
     * only loop; network, rate-limit and integrity
     * failures can succeed on a retry, resuming the kept
     * partial where one exists. (v4.10: one decision
     * function above; this is its boolean face.)
     */
    fun isRetryableError(message: String?, details: String?): Boolean =
        queueRetryDelayMs(message, details, count = 1) != null
}
