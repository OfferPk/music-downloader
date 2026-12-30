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

    /** v4.17: future stamp must not mute auto checks. */
    fun autoCheckDue(
        nowMs: Long,
        lastCheckMs: Long,
        intervalMs: Long,
    ): Boolean =
        lastCheckMs > nowMs || nowMs - lastCheckMs >= intervalMs

    /** Extra free space demanded beyond the bytes still needed. */
    const val SPACE_MARGIN_BYTES: Long = 8L * 1024L * 1024L

    /** Attempts per download tap before giving up honestly. */
    const val MAX_ATTEMPTS: Int = 5

    /**
     * Slow-drip deadline (v4.24): readTimeout only catches
     * silence. A server sending a byte every few seconds
     * held the update forever; below [MIN_WINDOW_BYTES]
     * in [THROUGHPUT_WINDOW_MS] the attempt ends and the
     * kept .part resumes on the next attempt.
     */
    const val THROUGHPUT_WINDOW_MS: Long = 60_000L
    const val MIN_WINDOW_BYTES: Long = 128L * 1024L
    const val THROUGHPUT_GRACE_MS: Long = 60_000L

    /** Marker in the slow-drip IOException message. */
    const val SLOW_DRIP_MARKER = "update download too slow"

    class ThroughputWindow(
        startMs: Long,
        startBytes: Long,
        private val windowMs: Long = THROUGHPUT_WINDOW_MS,
        private val minBytes: Long = MIN_WINDOW_BYTES,
        private val graceMs: Long = THROUGHPUT_GRACE_MS,
    ) {
        private val attemptStartMs = startMs
        private var windowStartMs = startMs
        private var windowStartBytes = startBytes
        private var graceEnded = graceMs <= 0L

        /**
         * True when this attempt is a slow drip. The
         * first grace minute never aborts; after that a
         * full window under [minBytes] aborts, while a
         * steady slow connection resets the window and
         * keeps going. A backwards clock never aborts.
         */
        fun shouldAbort(nowMs: Long, doneBytes: Long): Boolean {
            if (nowMs < attemptStartMs ||
                nowMs < windowStartMs
            ) {
                return false
            }
            if (!graceEnded) {
                if (nowMs - attemptStartMs < graceMs) {
                    return false
                }
                graceEnded = true
                // Measured window starts at grace end;
                // grace bytes/silence never abort. A first
                // check a full window past grace with too
                // few bytes is still a drip.
                if (nowMs - attemptStartMs <
                    graceMs + windowMs
                ) {
                    windowStartMs = nowMs
                    windowStartBytes = doneBytes
                    return false
                }
            }
            if (nowMs - windowStartMs < windowMs) return false
            if (doneBytes - windowStartBytes >= minBytes) {
                windowStartMs = nowMs
                windowStartBytes = doneBytes
                return false
            }
            return true
        }
    }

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

    internal fun saturatingAdd(a: Long, b: Long): Long =
        if (a > Long.MAX_VALUE - b) Long.MAX_VALUE else a + b

    /**
     * True when [availableBytes] can hold the whole
     * job: the [remainingBytes] still to fetch, PLUS
     * Android's install copy of the full [apkBytes]
     * (v4.51 Core 2), plus a safety margin. The old
     * check counted only the remainder, so an auto
     * download happily spent the data, then install
     * died for want of the copy space the preflight
     * never asked about. [apkBytes] defaults to 0 for
     * callers that only mean the transfer itself.
     */
    fun hasSpaceFor(
        availableBytes: Long,
        remainingBytes: Long,
        apkBytes: Long = 0L,
    ): Boolean =
        // Exactly nothing left to fetch (a complete .part,
        // v3.36): finishing is a rename, so demanding the
        // margin blocked a finished update on a nearly-full
        // disk with a false "not enough space". The
        // install copy is judged at install time then
        // (kept APK, honest message) — a finished
        // download is never blocked here. A negative
        // remainder (should not happen; oversized parts are
        // discarded first) keeps the old margin demand.
        remainingBytes == 0L ||
            // v4.16: saturating adds — overflow must never
            // read as "plenty of space".
            availableBytes >= saturatingAdd(
                saturatingAdd(
                    remainingBytes.coerceAtLeast(0L),
                    apkBytes.coerceAtLeast(0L),
                ),
                SPACE_MARGIN_BYTES,
            )

    /**
     * Bytes the pre-download warning must quote as
     * needed (v4.51 Core 2): remainder + install copy.
     * A complete .part needs nothing more fetched, so
     * it quotes 0 — finishing is a rename.
     */
    fun spaceNeededBytes(
        remainingBytes: Long,
        apkBytes: Long,
    ): Long = if (remainingBytes <= 0L) {
        0L
    } else {
        saturatingAdd(
            remainingBytes, apkBytes.coerceAtLeast(0L),
        )
    }

    /** What a space-short update start should do (v4.51). */
    enum class SpaceStartDecision {
        /** Enough room for download + install copy. */
        START,

        /**
         * Automatic start, space short: park quietly
         * as Available with the warning showing. No
         * data is spent on a download whose install
         * copy cannot fit; the .part and pending
         * record stay exactly as they are.
         */
        PARK_AUTO,

        /**
         * Chief tapped Download with the low-space
         * warning in front of him: his choice is not
         * blocked. The transfer proceeds; if space
         * really runs out it fails honestly with the
         * .part kept, and the install step judges its
         * own copy space with the kept APK.
         */
        START_MANUAL_WARNED,
    }

    fun spaceStartDecision(
        availableBytes: Long,
        remainingBytes: Long,
        apkBytes: Long,
        manualTap: Boolean,
    ): SpaceStartDecision = when {
        hasSpaceFor(availableBytes, remainingBytes, apkBytes) ->
            SpaceStartDecision.START
        manualTap -> SpaceStartDecision.START_MANUAL_WARNED
        else -> SpaceStartDecision.PARK_AUTO
    }

    /**
     * Updater auto-check gate (v4.51 Enh 2): the
     * silent launch check spends data nobody asked
     * for, so it defers while Wi-Fi-only blocks a
     * metered connection or the data budget pauses.
     * Deferring consumes no stamp — the caller simply
     * does not check, so the next gate-open launch
     * still checks. A manual check tap is exempt
     * (the caller never asks this for it).
     */
    enum class AutoCheckGate { RUN, DEFER_WIFI, DEFER_BUDGET }

    fun autoCheckGate(
        wifiOnlyDownloads: Boolean,
        metered: Boolean,
        budgetPaused: Boolean,
    ): AutoCheckGate = when {
        wifiOnlyDownloads && metered ->
            AutoCheckGate.DEFER_WIFI
        budgetPaused -> AutoCheckGate.DEFER_BUDGET
        else -> AutoCheckGate.RUN
    }

    /**
     * True when the server's answer will not change by
     * asking again (v3.36): a permanent 4xx (not the
     * transient 408/429) or an unusable redirect. The
     * transfer loop used to retry these through all
     * [MAX_ATTEMPTS] with backoff before admitting the
     * refusal; now it stops at once, .part kept.
     */
    fun isPermanentServerRefusal(httpStatus: Int): Boolean =
        httpStatus in 300..399 ||
            (httpStatus in 400..499 &&
                httpStatus != 408 && httpStatus != 429)

    /**
     * v4.21: a chunked 200 answering a resume request can
     * neither append nor safely truncate kept bytes in place.
     * Discard it unread and ask once from zero (bounded by the
     * caller's fresh-restart cap); from zero the same chunked
     * body is accepted under the write cap + SHA-256.
     */
    fun unknownLengthNeedsFreshRequest(
        httpStatus: Int,
        contentLength: Long,
        existingBytes: Long,
    ): Boolean = httpStatus == 200 && contentLength < 0L &&
        existingBytes > 0L

    /** Parse the end of "bytes 123-456/789", or null. */
    fun contentRangeEnd(header: String?): Long? {
        if (header.isNullOrBlank()) return null
        val match = Regex("""bytes\s+\d+-(\d+)""")
            .find(header.trim()) ?: return null
        return match.groupValues[1].toLongOrNull()
    }

    /** Parse the total of "bytes 123-456/789", or null. */
    fun contentRangeTotal(header: String?): Long? {
        if (header.isNullOrBlank()) return null
        val match = Regex("""bytes\s+\d+-\d+/(\d+)""")
            .find(header.trim()) ?: return null
        return match.groupValues[1].toLongOrNull()
    }

    /**
     * True when the body in hand really is (the rest of)
     * the published asset (v3.36). A 200 whose length is
     * not the published size is a different file or an
     * error page: writing it used to truncate the kept
     * .part first, destroying resume progress for bytes
     * that could never pass the checksum. A 206 whose
     * Content-Range total/end disagrees with the
     * published size is likewise another asset's suffix.
     * Unknown lengths (chunked, no header) pass: the
     * size cap while writing and the final SHA-256 still
     * guard those.
     */
    fun bodyMatchesAsset(
        httpStatus: Int,
        contentLength: Long,
        existingBytes: Long,
        expectedBytes: Long,
        contentRangeHeader: String?,
    ): Boolean {
        if (expectedBytes <= 0L) return true
        return when (httpStatus) {
            // Unknown-length 200 may write only from zero;
            // it must never truncate kept resume bytes.
            200 -> contentLength == expectedBytes ||
                (contentLength < 0L && existingBytes == 0L)
            206 -> {
                val start = contentRangeStart(contentRangeHeader)
                val total = contentRangeTotal(contentRangeHeader)
                val end = contentRangeEnd(contentRangeHeader)
                // v4.16: a partial 206 chunk of the same
                // asset is lawful HTTP — accept any end
                // inside the asset whose length agrees;
                // the caller resumes for the rest.
                start == existingBytes &&
                    // v4.25: "bytes a-b/*" (total unknown)
                    // is lawful HTTP; start/end/length +
                    // write cap + final SHA-256 still guard.
                    (total == expectedBytes ||
                        (total == null &&
                            contentRangeHeader?.trim()
                                ?.endsWith("/*") == true)) &&
                    end != null &&
                    end in existingBytes until expectedBytes &&
                    // v4.21: chunked 206 has no length; the
                    // range itself + write cap + final SHA-256
                    // guard it. Rejecting trapped Retry forever.
                    (contentLength < 0L ||
                        contentLength ==
                        end - existingBytes + 1L)
            }
            else -> true
        }
    }

    /** Backoff before retry number [attempt] (1-based). */
    fun backoffMs(attempt: Int): Long = when (attempt) {
        1 -> 2_000L
        2 -> 5_000L
        3 -> 10_000L
        else -> 20_000L
    }

    /** Longest server-asked wait we honour in one tap. */
    const val MAX_RETRY_AFTER_MS: Long = 120_000L

    /**
     * Retry-After header (v4.11): delta-seconds or an
     * HTTP-date. Null when absent/unparseable — the plain
     * backoff then decides, exactly as before.
     */
    fun parseRetryAfterMs(
        header: String?,
        nowMs: Long,
    ): Long? {
        val raw = header?.trim().orEmpty()
        if (raw.isEmpty()) return null
        raw.toLongOrNull()?.let { seconds ->
            // Saturate (v4.15): a huge header must read as
            // too-long, never overflow negative and slip
            // past the cap into an early retry.
            return if (seconds < 0L) {
                null
            } else {
                (seconds.coerceAtMost(86_400L)) * 1000L
            }
        }
        return try {
            val format = java.text.SimpleDateFormat(
                "EEE, dd MMM yyyy HH:mm:ss zzz",
                java.util.Locale.US,
            ).apply {
                timeZone = java.util.TimeZone
                    .getTimeZone("GMT")
            }
            val at = format.parse(raw)?.time ?: return null
            (at - nowMs).coerceIn(0L, 86_400_000L)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Delay before the next attempt (v4.11): never sooner
     * than the server asked (429/503), never longer than
     * the cap. A wait past the cap is the caller's honest
     * fail, not a burned attempt loop.
     */
    fun retryDelayMs(attempt: Int, retryAfterMs: Long?): Long =
        maxOf(backoffMs(attempt), retryAfterMs ?: 0L)
            .coerceAtMost(MAX_RETRY_AFTER_MS)

    /** True when the server asked for a wait past the cap. */
    fun retryAfterTooLong(retryAfterMs: Long?): Boolean =
        (retryAfterMs ?: 0L) > MAX_RETRY_AFTER_MS

    /** What tapping Retry after a failure should do (v3.37). */
    enum class RetryAction {
        /** A verified APK is already on disk: open the
         *  installer again, never re-download tens of MB. */
        INSTALL_KEPT,
        /** Re-download the trusted release (resume kept). */
        DOWNLOAD,
        /** No trusted release known: check again first. */
        CHECK,
    }

    /**
     * Retry used to re-download the whole APK even when the
     * failure was only "could not open the installer" and the
     * verified file was still sitting on disk (v3.37) — on a
     * metered connection that burned the full update size
     * again for nothing.
     */
    fun retryAction(
        keptInstallFileExists: Boolean,
        hasTrustedRelease: Boolean,
    ): RetryAction = when {
        keptInstallFileExists -> RetryAction.INSTALL_KEPT
        hasTrustedRelease -> RetryAction.DOWNLOAD
        else -> RetryAction.CHECK
    }

    /** What a saved pending update means on launch (v3.37). */
    enum class PendingResumeAction {
        /** Already installed (or older): drop its kept bytes. */
        DROP_INSTALLED,
        /** Final APK already on disk: validate + offer it. */
        REUSE_FINAL,
        /** Only a .part (or nothing): resume the transfer. */
        RESUME_PART,
    }

    fun pendingResumeAction(
        installedVersionCode: Long,
        pendingVersionCode: Long,
        finalFileExists: Boolean,
    ): PendingResumeAction = when {
        pendingVersionCode <= installedVersionCode ->
            PendingResumeAction.DROP_INSTALLED
        finalFileExists -> PendingResumeAction.REUSE_FINAL
        else -> PendingResumeAction.RESUME_PART
    }

    /** Launch resume gate (v4.02): Installing wins; Wi-Fi-only
     *  on metered never auto-spends mobile data. */
    enum class LaunchResumeGate {
        RESUME, WAIT_INSTALLING, WAIT_WIFI,

        /**
         * The download schedule window is closed
         * (v4.53 Core 1): an automatic resume parks
         * exactly like a Wi-Fi wait — .part and
         * pending record kept, schedule wake armed —
         * instead of spending data outside the
         * window Chief chose. A manual Download tap
         * never asks this gate.
         */
        WAIT_SCHEDULE,
    }

    fun launchResumeGate(
        installing: Boolean,
        wifiOnlyDownloads: Boolean,
        metered: Boolean,
        // v4.31: auto-resume also obeys the data-saver
        // budget pause; a manual tap still overrides.
        budgetPaused: Boolean = false,
        // v4.53 Core 1: auto-resume also obeys the
        // download schedule (window / quiet hours /
        // charging), the same wait the silent check
        // already honoured.
        scheduleWait: Boolean = false,
    ): LaunchResumeGate = when {
        installing -> LaunchResumeGate.WAIT_INSTALLING
        wifiOnlyDownloads && metered ->
            LaunchResumeGate.WAIT_WIFI
        budgetPaused -> LaunchResumeGate.WAIT_WIFI
        scheduleWait -> LaunchResumeGate.WAIT_SCHEDULE
        else -> LaunchResumeGate.RESUME
    }

    /**
     * Who started this transfer (v4.53 Core 1).
     * [AUTO] is every start nobody tapped for: the
     * launch resume, the gate wake, the foreground
     * park resume and each retry inside one. It
     * obeys Wi-Fi, budget AND schedule at every
     * attempt and mid-transfer recheck. [MANUAL_TAP]
     * is Chief tapping Download/Retry: exempt from
     * the schedule (his tap is the consent the
     * window was waiting for), while the Wi-Fi /
     * budget override still has to be earned at tap
     * time exactly as v4.40 decided — a clean-Wi-Fi
     * tap still parks if Wi-Fi drops mid-APK.
     */
    enum class TransferOrigin { AUTO, MANUAL_TAP }

    /**
     * Mid-transfer / before-retry gate (v4.32): an
     * AUTO transfer rechecks Wi-Fi-only + budget while
     * it runs and before every retry attempt, so Wi-Fi
     * dropping mid-APK cannot spend the whole file on
     * mobile data. A MANUAL download is the user's
     * explicit override and always continues. Pausing
     * keeps the .part exactly as it is.
     */
    /**
     * Manual override earned (v4.40): a Download tap
     * only overrides the Wi-Fi/budget gates when a
     * gate was actually blocked or a data warning
     * was showing at tap time — the user then knows
     * mobile data will be spent. A tap on clean
     * Wi-Fi earns no override: if Wi-Fi drops
     * mid-APK the transfer parks (.part kept)
     * instead of silently spending mobile data.
     */
    fun manualOverrideEarned(
        gateBlocked: Boolean,
        warned: Boolean,
    ): Boolean = gateBlocked || warned

    enum class AutoTransferGate { CONTINUE, PAUSE_WAIT }
    fun autoTransferGate(
        manualOverride: Boolean,
        wifiOnlyDownloads: Boolean,
        metered: Boolean,
        budgetPaused: Boolean,
        // v4.53 Core 1: the schedule gate joins the
        // recheck for AUTO transfers only. A manual
        // tap is exempt from the schedule even when
        // it earned no Wi-Fi/budget override.
        scheduleWait: Boolean = false,
        origin: TransferOrigin = TransferOrigin.AUTO,
    ): AutoTransferGate = when {
        manualOverride -> AutoTransferGate.CONTINUE
        wifiOnlyDownloads && metered ->
            AutoTransferGate.PAUSE_WAIT
        budgetPaused -> AutoTransferGate.PAUSE_WAIT
        scheduleWait &&
            origin == TransferOrigin.AUTO ->
            AutoTransferGate.PAUSE_WAIT
        else -> AutoTransferGate.CONTINUE
    }

    /**
     * Later snooze length (v4.53 Core 2): tapping
     * Later on one version pauses every automatic
     * start of THAT version for 24 hours. The
     * pending record and the kept .part stay
     * exactly as they are; only auto-start waits.
     */
    const val LATER_SNOOZE_MS: Long = 24L * 60L * 60L * 1000L

    /**
     * True while a persisted Later snooze still
     * binds [versionCode] (v4.53 Core 2). No snooze
     * stored (an older record without the field,
     * version -1 / until 0) binds nothing — the
     * transfer behaves exactly as before. A newer
     * version is never bound by an older version's
     * snooze. An expired snooze binds nothing. A
     * snooze ending implausibly far ahead (the
     * clock was set back after Later was tapped)
     * is treated as expired rather than stretching
     * "not now" past the day Chief asked for; a
     * small slack covers the tap-to-write moment.
     */
    fun laterSnoozeActive(
        snoozeVersionCode: Long,
        snoozeUntilMs: Long,
        versionCode: Long,
        nowMs: Long,
    ): Boolean {
        if (snoozeVersionCode <= 0L ||
            snoozeUntilMs <= 0L ||
            versionCode != snoozeVersionCode
        ) {
            return false
        }
        val remainingMs = snoozeUntilMs - nowMs
        return remainingMs > 0L &&
            remainingMs <= LATER_SNOOZE_MS + 5L * 60L * 1000L
    }

    /** When a Later tap at [nowMs] stops binding. */
    fun laterSnoozeUntilMs(nowMs: Long): Long =
        nowMs + LATER_SNOOZE_MS

    /** What dismissing the update dialog means. */
    enum class DismissAction {
        /** Downloading: Hide only, transfer runs on. */
        HIDE_DOWNLOADING,

        /** Installing: Hide only, Android decides. */
        HIDE_INSTALLING,

        /**
         * Later (v4.53 Core 2): dialog closes, gate
         * wake disarms and the version snoozes for
         * 24 hours so no relaunch or wake auto-starts
         * what Chief just put off. .part kept.
         */
        LATER_SNOOZE,

        /** Nothing on show to put off: plain close. */
        CLOSE,
    }

    /**
     * Dismiss meaning by dialog state (v4.53 Core
     * 2). Downloading/Installing dismiss is Hide
     * and never snoozes — the transfer/install is
     * already running and must not be paused by
     * hiding its dialog. Available / ready /
     * permission / failed dismiss is Later and
     * snoozes that version. Checking dismiss is
     * Later only when a release/pending record
     * names a version to snooze; idle/up-to-date
     * dismiss snoozes nothing.
     */
    fun dismissAction(
        stateKind: String,
        hasSnoozeTarget: Boolean,
    ): DismissAction = when (stateKind) {
        "Downloading" -> DismissAction.HIDE_DOWNLOADING
        "Installing" -> DismissAction.HIDE_INSTALLING
        "Available", "ReadyToInstall",
        "NeedsPermission", "Failed" ->
            if (hasSnoozeTarget) {
                DismissAction.LATER_SNOOZE
            } else {
                DismissAction.CLOSE
            }
        "Checking" ->
            if (hasSnoozeTarget) {
                DismissAction.LATER_SNOOZE
            } else {
                DismissAction.CLOSE
            }
        else -> DismissAction.CLOSE
    }

    /**
     * Mid-transfer gate recheck cadence (v4.41):
     * every [GATE_RECHECK_BYTES] of progress OR
     * every [GATE_RECHECK_AFTER_MS] with bytes
     * moving, whichever comes first. The byte-only
     * cadence let a slow drip spend metered data
     * for minutes after Wi-Fi dropped before the
     * gate was ever re-asked. A backwards clock
     * never forces a recheck by itself.
     */
    const val GATE_RECHECK_BYTES: Long = 256L * 1024L
    const val GATE_RECHECK_AFTER_MS: Long = 5_000L

    fun gateRecheckDue(
        bytesSinceLastCheck: Long,
        elapsedSinceLastCheckMs: Long,
    ): Boolean =
        bytesSinceLastCheck >= GATE_RECHECK_BYTES ||
            (bytesSinceLastCheck > 0L &&
                elapsedSinceLastCheckMs >=
                GATE_RECHECK_AFTER_MS)

    /** Check generation gate (v4.02): only latest may publish. */
    fun checkMayPublish(generation: Int, latest: Int): Boolean =
        generation == latest

    enum class FailureKind { STORAGE, SAVE_PATH, NETWORK, SERVER, UNKNOWN }

    private val STORAGE_NEEDLES = listOf(
        // ENOSPC only (v3.53): read-only/permission is a
        // save-path failure, never "storage is full".
        "no space left", "errno 28", "enospc",
    )

    /** True when an I/O failure is ENOSPC, not the network. */
    fun isStorageError(message: String?): Boolean {
        val lower = message?.lowercase() ?: return false
        return STORAGE_NEEDLES.any { it in lower }
    }

    private val SAVE_PATH_NEEDLES = listOf(
        "permission denied", "errno 13", "eacces",
        "read-only file system", "errno 30", "erofs",
        "file exists", "errno 17", "eexist",
    )

    /** Save-path failure (v3.53): never storage-full,
     *  never blamed on the connection. */
    fun isSavePathError(message: String?): Boolean {
        val lower = message?.lowercase() ?: return false
        return SAVE_PATH_NEEDLES.any { it in lower }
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
        isSavePathError(ioMessage) -> FailureKind.SAVE_PATH
        httpStatus != null && httpStatus in 400..599 ->
            FailureKind.SERVER
        ioMessage != null -> FailureKind.NETWORK
        else -> FailureKind.UNKNOWN
    }
}
