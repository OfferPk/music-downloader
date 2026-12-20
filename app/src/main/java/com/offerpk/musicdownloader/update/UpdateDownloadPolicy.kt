package com.offerpk.musicdownloader.update

/**
 * Pure decisions for the in-app update download (v3.21).
 *
 * Babar's report, twice: the update reached 56% (40 of
 * 71.3 MB), sat "Paused — waiting to retry", then failed
 * with "Could not save update file" while the net was fine.
 * The old flow handed the transfer to DownloadManager with
 * a fixed destination name in external storage: a leftover
 * partial file, an unavailable external folder or a full
 * disk all surfaced as that one opaque save error, and the
 * 40 MB already fetched were thrown away on retry.
 *
 * The download is now ours: a .part file in internal
 * storage (always writable), resumed with an HTTP Range
 * request, retried with backoff, checked against free
 * space before it starts, and renamed only when complete.
 * This file decides what each server answer means; the
 * ViewModel only moves bytes.
 */
object UpdateDownloadPolicy {

    /** Extra free space demanded beyond the bytes still needed. */
    const val SPACE_MARGIN_BYTES: Long = 8L * 1024L * 1024L

    /** Attempts per download tap before giving up honestly. */
    const val MAX_ATTEMPTS: Int = 5

    enum class ResumeAction {
        /** Server honoured the Range: append to the .part. */
        APPEND,
        /** Server sent the whole file (or a wrong range):
         *  discard the .part and write from zero. */
        RESTART,
        /** The .part already holds every byte. */
        COMPLETE,
        /** Transient server/network answer: wait, then resume. */
        RETRY,
        /** The server refused for good (4xx): stop, say so. */
        FAIL_SERVER,
    }

    /**
     * What to do with one HTTP response.
     * [existingBytes] is the .part length, [expectedBytes]
     * the published APK size, [contentRangeStart] the start
     * parsed from Content-Range on a 206, else null.
     */
    fun resumeAction(
        existingBytes: Long,
        expectedBytes: Long,
        httpStatus: Int,
        contentRangeStart: Long?,
    ): ResumeAction {
        if (expectedBytes > 0L && existingBytes == expectedBytes) {
            return ResumeAction.COMPLETE
        }
        if (expectedBytes > 0L && existingBytes > expectedBytes) {
            // A .part longer than the published APK can only
            // be a different (older/newer) asset: never append.
            // v3.24: a 416 here used to fall into RETRY, so the
            // same impossible Range was resent until attempts
            // ran out and manual retry repeated the trap. Any
            // answer that proves the range unusable (200 full
            // body, 206 wrong range, 416 range invalid) now
            // restarts from zero instead.
            return when {
                httpStatus == 200 || httpStatus == 206 ||
                    httpStatus == 416 -> ResumeAction.RESTART
                httpStatus == 408 || httpStatus == 429 ||
                    httpStatus in 500..599 -> ResumeAction.RETRY
                httpStatus in 400..499 -> ResumeAction.FAIL_SERVER
                else -> ResumeAction.RETRY
            }
        }
        return when {
            httpStatus == 206 ->
                if (contentRangeStart != null &&
                    contentRangeStart == existingBytes
                ) {
                    ResumeAction.APPEND
                } else {
                    ResumeAction.RESTART
                }
            httpStatus == 200 -> ResumeAction.RESTART
            httpStatus == 416 ->
                if (existingBytes == expectedBytes &&
                    expectedBytes > 0L
                ) {
                    ResumeAction.COMPLETE
                } else {
                    ResumeAction.RESTART
                }
            httpStatus == 408 || httpStatus == 429 ||
                httpStatus in 500..599 -> ResumeAction.RETRY
            httpStatus in 400..499 -> ResumeAction.FAIL_SERVER
            else -> ResumeAction.RETRY
        }
    }

    /**
     * True when a RESTART cannot use the body already in
     * hand and must re-request fresh without a Range header
     * (v3.24). Only a 200 carries the whole file. A 206 with
     * a wrong/missing Content-Range carries a suffix —
     * writing it into a truncated .part poisons the partial
     * so no later resume can ever match size/sha — and a 416
     * has no usable body at all (reading it throws, which
     * used to be misread as a network failure and retried
     * with the same impossible Range forever).
     */
    fun restartNeedsFreshRequest(
        action: ResumeAction,
        httpStatus: Int,
    ): Boolean = action == ResumeAction.RESTART && httpStatus != 200

    /**
     * How many of [read] fresh bytes may be written when
     * [doneBytes] are already in the .part and the published
     * size is [expectedBytes] (v3.24). Never write past the
     * published size: an over-long body would fill disk
     * beyond the quoted size and leave an oversized .part
     * that no Range can resume. Unknown size (<= 0) writes
     * everything, as before.
     */
    fun bytesToWrite(
        doneBytes: Long,
        expectedBytes: Long,
        read: Int,
    ): Int {
        if (read <= 0) return 0
        if (expectedBytes <= 0L) return read
        val room = expectedBytes - doneBytes
        if (room <= 0L) return 0
        return minOf(read.toLong(), room).toInt()
    }

    /** Parse "bytes 123-456/789" Content-Range start, or null. */
    fun contentRangeStart(header: String?): Long? {
        if (header.isNullOrBlank()) return null
        val match = Regex("""bytes\s+(\d+)-""")
            .find(header.trim()) ?: return null
        return match.groupValues[1].toLongOrNull()
    }

    /**
     * True when [availableBytes] can hold the [remainingBytes]
     * still to fetch plus a safety margin, so the download
     * never dies at 56% for want of the last megabytes.
     */
    fun hasSpaceFor(availableBytes: Long, remainingBytes: Long): Boolean =
        availableBytes >= remainingBytes.coerceAtLeast(0L) +
            SPACE_MARGIN_BYTES

    /** Backoff before retry number [attempt] (1-based). */
    fun backoffMs(attempt: Int): Long = when (attempt) {
        1 -> 2_000L
        2 -> 5_000L
        3 -> 10_000L
        else -> 20_000L
    }

    enum class FailureKind { STORAGE, NETWORK, SERVER, UNKNOWN }

    private val STORAGE_NEEDLES = listOf(
        "no space left", "errno 28", "enospc", "disk full",
        "not enough space", "insufficient storage",
        "read-only file system", "errno 30", "erofs",
        "permission denied", "errno 13", "eacces",
        "file exists", "errno 17", "eexist",
    )

    /** True when an I/O failure is the disk, not the network. */
    fun isStorageError(message: String?): Boolean {
        val lower = message?.lowercase() ?: return false
        return STORAGE_NEEDLES.any { it in lower }
    }

    /**
     * Name the real cause. Storage words win over everything
     * (a full disk must never be reported as a connection
     * problem); an HTTP status is the server; the rest of
     * the I/O failures during a transfer are the network.
     */
    fun classifyFailure(
        httpStatus: Int?,
        ioMessage: String?,
    ): FailureKind = when {
        isStorageError(ioMessage) -> FailureKind.STORAGE
        httpStatus != null && httpStatus in 400..599 ->
            FailureKind.SERVER
        ioMessage != null -> FailureKind.NETWORK
        else -> FailureKind.UNKNOWN
    }
}
