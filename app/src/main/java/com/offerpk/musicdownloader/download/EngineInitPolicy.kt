package com.offerpk.musicdownloader.download

/**
 * When the bundled yt-dlp engine itself is the problem
 * (v3.36), and what starting it again can fix.
 *
 * Audit gap: engine init ran exactly once at app start.
 * If that first start failed — a half-unpacked Python /
 * yt-dlp bundle after an update, the process killed
 * mid-extraction, a transient I/O hiccup — the engine
 * stayed dead for the whole session: every download tap
 * said "still starting" forever, and the only way out
 * was force-stopping the app. The failure message also
 * always blamed the phone's architecture, even when the
 * real cause was a full disk or a corrupt extraction.
 *
 * Now init retries a bounded number of times with
 * backoff, a later download tap re-runs init when it
 * previously failed, and each failure kind gets its own
 * honest message. A storage failure is not retried
 * blindly (the disk is still full) and an unsupported
 * architecture cannot succeed on a retry; a corrupt or
 * incomplete extraction and transient failures can.
 * Pure functions, no Android.
 */
object EngineInitPolicy {

    enum class FailureKind {
        /** Disk full / unwritable: retrying changes nothing. */
        STORAGE,

        /** Half-unpacked or damaged bundle: re-init can heal. */
        CORRUPT_EXTRACTION,

        /** Wrong CPU architecture: no retry can succeed. */
        UNSUPPORTED_ARCH,

        /** Anything else: bounded retry, then honest failure. */
        TRANSIENT,
    }

    /** Total init attempts per start (first try + retries). */
    const val MAX_ATTEMPTS: Int = 3

    private val STORAGE_NEEDLES = listOf(
        "no space left", "errno 28", "enospc", "disk full",
        "not enough space", "insufficient storage",
        "read-only file system", "errno 30", "erofs",
    )

    private val ARCH_NEEDLES = listOf(
        "exec format error", "cannot execute binary",
        "wrong elf class", "not a 64-bit", "x86_64",
        "unsupported architecture", "no implementation found",
    )

    private val CORRUPT_NEEDLES = listOf(
        "zip exception", "zip file", "crc", "unexpected end",
        "end-of-central-directory", "invalid zip",
        "failed to extract", "extraction failed",
        "noclassdeffounderror", "classnotfounderror",
        "unsatisfiedlinkerror", "no module named",
        "modulenotfounderror", "libpython",
        "permission denied", "errno 13", "eacces",
        "no such file or directory", "errno 2",
    )

    /** Name what actually stopped the engine from starting. */
    fun classifyInitFailure(raw: String?): FailureKind {
        val lower = raw?.lowercase().orEmpty()
        return when {
            lower.isBlank() -> FailureKind.TRANSIENT
            STORAGE_NEEDLES.any { it in lower } ->
                FailureKind.STORAGE
            ARCH_NEEDLES.any { it in lower } ->
                FailureKind.UNSUPPORTED_ARCH
            CORRUPT_NEEDLES.any { it in lower } ->
                FailureKind.CORRUPT_EXTRACTION
            else -> FailureKind.TRANSIENT
        }
    }

    /**
     * May init try again after attempt number [attempt]
     * (1-based, the attempt that just failed)? Storage and
     * architecture failures stop at once with their real
     * reason; corrupt/transient failures retry until
     * [MAX_ATTEMPTS].
     */
    fun shouldRetryInit(attempt: Int, kind: FailureKind): Boolean =
        attempt < MAX_ATTEMPTS && when (kind) {
            FailureKind.CORRUPT_EXTRACTION,
            FailureKind.TRANSIENT,
            -> true
            FailureKind.STORAGE,
            FailureKind.UNSUPPORTED_ARCH,
            -> false
        }

    /** Backoff before the retry after attempt [attempt]. */
    fun retryBackoffMs(attempt: Int): Long = when (attempt) {
        1 -> 2_000L
        else -> 5_000L
    }

    private val ENGINE_BROKEN_NEEDLES = listOf(
        "noclassdeffounderror", "classnotfounderror",
        "unsatisfiedlinkerror", "no module named yt_dlp",
        "modulenotfounderror", "libpython",
        "cannot execute binary", "exec format error",
        // Not "failed to extract": yt-dlp says that about a
        // player response too, which is a site failure.
        "extraction failed",
        "zip exception", "invalid zip",
        "downloader could not start",
        "engine is not ready", "engine not ready",
    )

    /**
     * True when a download error's own words say the
     * engine (yt-dlp / Python / ffmpeg bundle) is broken
     * or missing, not the song, the site or the network.
     * Switching player client, plain/native fallbacks and
     * queue auto-retry all fail the same way against a
     * broken engine; re-initialising it is the only fix.
     * Deliberately narrow: a plain "ffmpeg exited" during
     * conversion stays POSTPROCESSING, and a missing
     * output file stays an integrity failure.
     */
    fun isEngineBrokenError(raw: String?): Boolean {
        val lower = raw?.lowercase().orEmpty()
        if (lower.isBlank()) return false
        if (ENGINE_BROKEN_NEEDLES.any { it in lower }) {
            return true
        }
        // A missing interpreter/extractor binary, named as
        // such — not any missing file.
        return "no such file or directory" in lower &&
            listOf("python", "yt-dlp", "yt_dlp", "ffmpeg")
                .any { it in lower }
    }
}
