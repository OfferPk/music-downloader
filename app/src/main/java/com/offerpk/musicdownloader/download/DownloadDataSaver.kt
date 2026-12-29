package com.offerpk.musicdownloader.download

/** What happens when a mobile-data budget is used up (v2.67). */
enum class BudgetAction {
    /** Warn at 80% and again at 100%, but downloads still start. */
    WARN_ONLY,

    /** Warn at 80%; at 100% new downloads wait (Download Anyway overrides). */
    PAUSE_AT_LIMIT,
}

enum class BudgetDecision { ALLOW, WARN, PAUSE }

enum class BudgetScope { NONE, DAILY, MONTHLY, BOTH }

/**
 * Result of checking the daily/monthly mobile-data budgets.
 * [dailyBudgetBytes]/[monthlyBudgetBytes] are 0 when that budget is
 * off (unlimited). Fractions are null when the budget is off.
 */
data class BudgetStatus(
    val decision: BudgetDecision,
    val scope: BudgetScope,
    val dailyUsedBytes: Long,
    val monthlyUsedBytes: Long,
    val dailyBudgetBytes: Long,
    val monthlyBudgetBytes: Long,
) {
    val dailyFraction: Double?
        get() = if (dailyBudgetBytes > 0L) {
            dailyUsedBytes.toDouble() / dailyBudgetBytes.toDouble()
        } else {
            null
        }

    val monthlyFraction: Double?
        get() = if (monthlyBudgetBytes > 0L) {
            monthlyUsedBytes.toDouble() / monthlyBudgetBytes.toDouble()
        } else {
            null
        }
}

/**
 * Measured download usage for the current day/month. Keys are local
 * calendar keys ("2026-12-18" / "2026-12"); a stale key means the
 * period rolled over and that counter starts again from zero.
 */
data class UsageLedger(
    val dayKey: String = "",
    val dayBytes: Long = 0L,
    val monthKey: String = "",
    val monthBytes: Long = 0L,
)

/**
 * Pure download data-saver policy (v2.67): speed caps, mobile-data
 * budgets and the measured-usage ledger. No Android types here, so
 * every rule is unit-tested; the engines only feed it the metered
 * flag, the saved settings and yt-dlp progress bytes.
 *
 * Honest limits, by construction:
 * - The speed cap is yt-dlp's own `--limit-rate`, applied to each
 *   download process. Every engine in this app (YouTube, TikTok,
 *   Facebook, podcast, shared links) downloads through yt-dlp, so
 *   all of them support it; the small info/thumbnail fetches before
 *   a download are not rate-limited.
 * - The global cap is split across the downloads active when a
 *   download starts. A download that starts later gets a smaller
 *   share, but one already running keeps its share, so the total
 *   can pass the global cap for a while after a new download joins.
 * - Usage is MEASURED from yt-dlp progress bytes (the bytes the
 *   downloader reports receiving), never simulated. It is still
 *   approximate: info/thumbnail traffic is not counted, and a
 *   resumed download can count its resumed part again. The queue
 *   screen's total-size figure stays a separate ESTIMATE from
 *   percent-complete; the two are labelled differently in the UI.
 * - A budget pause applies before a download starts. A download
 *   already running when the budget fills up is not killed; the
 *   next one waits.
 */
object DownloadDataSaver {

    /** Speed choices in KB/s; 0 = unlimited. */
    val SPEED_CHOICES_KB_PER_SEC = listOf(0, 128, 256, 512, 1024, 2048)

    /** Daily mobile-data budget choices in MB; 0 = unlimited. */
    val DAILY_BUDGET_MB_CHOICES = listOf(0, 100, 250, 500, 1024, 2048)

    /** Monthly mobile-data budget choices in MB; 0 = unlimited. */
    val MONTHLY_BUDGET_MB_CHOICES =
        listOf(0, 1024, 2048, 5120, 10240, 20480)

    /** Warn once this fraction of a budget is used. */
    const val WARN_FRACTION = 0.8

    private const val MIN_SPEED_KB_PER_SEC = 16
    private const val MAX_SPEED_KB_PER_SEC = 10240
    private const val MAX_BUDGET_MB = 102400
    private const val BYTES_PER_MB = 1024L * 1024L

    /** 0 (or negative) stays unlimited; anything else is clamped. */
    fun sanitizeSpeedKbPerSec(value: Int): Int =
        if (value <= 0) {
            0
        } else {
            value.coerceIn(MIN_SPEED_KB_PER_SEC, MAX_SPEED_KB_PER_SEC)
        }

    /** 0 (or negative) stays unlimited; anything else is clamped. */
    fun sanitizeBudgetMb(value: Int): Int =
        if (value <= 0) 0 else value.coerceAtMost(MAX_BUDGET_MB)

    fun parseBudgetAction(name: String?): BudgetAction =
        BudgetAction.entries.firstOrNull { it.name == name }
            ?: BudgetAction.PAUSE_AT_LIMIT

    /**
     * The cap one download process gets, in KB/s (0 = unlimited):
     * the smaller of the per-download cap and this download's share
     * of the global cap. On an unmetered connection with
     * [wifiUnlimited] on, there is no cap at all.
     */
    fun effectivePerDownloadKbPerSec(
        globalKbPerSec: Int,
        perDownloadKbPerSec: Int,
        activeDownloads: Int,
        metered: Boolean,
        wifiUnlimited: Boolean,
    ): Int {
        if (!metered && wifiUnlimited) return 0
        val global = sanitizeSpeedKbPerSec(globalKbPerSec)
        val perDownload = sanitizeSpeedKbPerSec(perDownloadKbPerSec)
        val globalShare = if (global > 0) {
            (global / activeDownloads.coerceAtLeast(1))
                .coerceAtLeast(MIN_SPEED_KB_PER_SEC)
        } else {
            0
        }
        return when {
            globalShare > 0 && perDownload > 0 ->
                minOf(globalShare, perDownload)
            globalShare > 0 -> globalShare
            else -> perDownload
        }
    }

    /** yt-dlp `--limit-rate` value ("512K"), or null for unlimited. */
    fun ytDlpLimitRateArg(kbPerSec: Int): String? {
        val sanitized = sanitizeSpeedKbPerSec(kbPerSec)
        return if (sanitized > 0) "${sanitized}K" else null
    }

    fun budgetBytes(budgetMb: Int): Long =
        sanitizeBudgetMb(budgetMb).toLong() * BYTES_PER_MB

    /**
     * Decide whether a new download may start. On an unmetered
     * connection with [wifiUnlimited] on the budget never blocks.
     * [estimatedAdditionalBytes] lets a caller that knows a size
     * estimate warn/pause before the download would cross a budget;
     * callers without an estimate pass 0 and the check is on usage
     * already measured.
     */
    fun evaluateBudget(
        metered: Boolean,
        wifiUnlimited: Boolean,
        dailyUsedBytes: Long,
        monthlyUsedBytes: Long,
        dailyBudgetMb: Int,
        monthlyBudgetMb: Int,
        action: BudgetAction,
        estimatedAdditionalBytes: Long = 0L,
    ): BudgetStatus {
        val dailyBudget = budgetBytes(dailyBudgetMb)
        val monthlyBudget = budgetBytes(monthlyBudgetMb)
        val dailyUsed = dailyUsedBytes.coerceAtLeast(0L)
        val monthlyUsed = monthlyUsedBytes.coerceAtLeast(0L)
        if (!metered && wifiUnlimited) {
            return BudgetStatus(
                BudgetDecision.ALLOW, BudgetScope.NONE,
                dailyUsed, monthlyUsed, dailyBudget, monthlyBudget,
            )
        }
        val extra = estimatedAdditionalBytes.coerceAtLeast(0L)
        // v4.16: saturating sums — overflow must never
        // wrap negative and read as budget available.
        fun sat(a: Long, b: Long): Long =
            if (a > Long.MAX_VALUE - b) Long.MAX_VALUE
            else a + b
        val dailyTotal = sat(dailyUsed, extra)
        val monthlyTotal = sat(monthlyUsed, extra)
        val dailyFull = dailyBudget > 0L &&
            dailyTotal >= dailyBudget
        val monthlyFull = monthlyBudget > 0L &&
            monthlyTotal >= monthlyBudget
        val dailyWarn = dailyBudget > 0L &&
            dailyTotal.toDouble() >=
            dailyBudget.toDouble() * WARN_FRACTION
        val monthlyWarn = monthlyBudget > 0L &&
            monthlyTotal.toDouble() >=
            monthlyBudget.toDouble() * WARN_FRACTION
        val scope = when {
            (dailyFull || dailyWarn) && (monthlyFull || monthlyWarn) ->
                BudgetScope.BOTH
            dailyFull || dailyWarn -> BudgetScope.DAILY
            monthlyFull || monthlyWarn -> BudgetScope.MONTHLY
            else -> BudgetScope.NONE
        }
        val decision = when {
            (dailyFull || monthlyFull) &&
                action == BudgetAction.PAUSE_AT_LIMIT ->
                BudgetDecision.PAUSE
            dailyWarn || monthlyWarn -> BudgetDecision.WARN
            else -> BudgetDecision.ALLOW
        }
        return BudgetStatus(
            decision, scope,
            dailyUsed, monthlyUsed, dailyBudget, monthlyBudget,
        )
    }

    /**
     * Whether progress bytes on this connection count toward the
     * budget: metered bytes always count; unmetered bytes count
     * only when the user turned Wi-Fi-unlimited off, so the budget
     * then covers every download.
     */
    fun shouldRecordUsage(metered: Boolean, wifiUnlimited: Boolean): Boolean =
        metered || !wifiUnlimited

    /**
     * New measured bytes since the last progress tick of one
     * download. yt-dlp reports cumulative bytes per file, so a
     * drop means a new file/stream started (next playlist song,
     * merged audio track) and its bytes count from its own start.
     * v4.17: a first tick is only a baseline (delta 0). The
     * tracker resets at enqueue, so counting the first tick
     * in full recounted a running song's whole progress (and
     * a resumed song's kept bytes) into the budget, pausing
     * downloads on a jhoota-full budget. Undercounting one
     * first tick is the honest side.
     */
    /**
     * Final flush delta (v4.30): progress ticks stop
     * before the last bytes land, so the ledger
     * undercounted every finished download's tail.
     * The finished file size closes the gap; a final
     * size below the last tick (merge shrink) adds
     * nothing, and no tick at all stays the honest
     * v4.17 baseline (resumed bytes never recount).
     */
    fun finalFlushDelta(
        lastBytes: Long?,
        finalBytes: Long,
    ): Long {
        if (lastBytes == null || finalBytes <= lastBytes) {
            return 0L
        }
        return finalBytes - lastBytes
    }

    fun progressDelta(lastBytes: Long?, currentBytes: Long): Long {
        if (currentBytes <= 0L) return 0L
        if (lastBytes == null) return 0L
        if (currentBytes < lastBytes) {
            return currentBytes
        }
        return currentBytes - lastBytes
    }

    // v4.16: Locale.US digits always — a locale change
    // must not change the key and zero the counter.
    fun dayKey(year: Int, month: Int, day: Int): String =
        "%04d-%02d-%02d".format(
            java.util.Locale.US, year, month, day,
        )

    fun monthKey(year: Int, month: Int): String =
        "%04d-%02d".format(java.util.Locale.US, year, month)

    /** Zero the counters whose period has rolled over. */
    fun rollover(
        ledger: UsageLedger,
        todayKey: String,
        thisMonthKey: String,
    ): UsageLedger = UsageLedger(
        dayKey = todayKey,
        dayBytes = if (ledger.dayKey == todayKey) {
            ledger.dayBytes.coerceAtLeast(0L)
        } else {
            0L
        },
        monthKey = thisMonthKey,
        monthBytes = if (ledger.monthKey == thisMonthKey) {
            ledger.monthBytes.coerceAtLeast(0L)
        } else {
            0L
        },
    )

    /** Add measured bytes, rolling the periods over first. */
    fun addUsage(
        ledger: UsageLedger,
        bytes: Long,
        todayKey: String,
        thisMonthKey: String,
    ): UsageLedger {
        val rolled = rollover(ledger, todayKey, thisMonthKey)
        val add = bytes.coerceAtLeast(0L)
        return rolled.copy(
            dayBytes = saturatingAdd(rolled.dayBytes, add),
            monthBytes = saturatingAdd(rolled.monthBytes, add),
        )
    }

    private fun saturatingAdd(a: Long, b: Long): Long =
        if (a > Long.MAX_VALUE - b) Long.MAX_VALUE else a + b
}

/**
 * Usage-ledger write accumulator (v4.39): progress
 * ticks used to write the ledger prefs on EVERY tick
 * from every engine. Recordable deltas now buffer
 * here and flush to the ledger only when 256 KB has
 * gathered or 2 s has passed since the first buffered
 * byte — whichever first — plus a terminal flush when
 * a job finishes, parks or is reset, so no measured
 * byte is ever dropped, only batched. Pure and
 * clock-fed: the engine passes nowMs, tests drive it
 * without Android. Not thread-safe by itself; the
 * engine calls it under its usage lock.
 */
class UsageAccumulator(
    private val flushBytes: Long = FLUSH_BYTES,
    private val flushAfterMs: Long = FLUSH_AFTER_MS,
) {
    private var bufferedBytes: Long = 0L
    private var firstBufferedAtMs: Long = 0L

    /** Bytes waiting for the next flush (tests/UI truth). */
    val pendingBytes: Long
        get() = bufferedBytes

    /**
     * Add one recordable delta; returns the bytes to
     * write to the ledger now (0 = keep buffering).
     * A non-positive delta writes nothing and does not
     * start the clock.
     */
    fun add(deltaBytes: Long, nowMs: Long): Long {
        if (deltaBytes <= 0L) return 0L
        if (bufferedBytes == 0L) firstBufferedAtMs = nowMs
        bufferedBytes =
            if (bufferedBytes > Long.MAX_VALUE - deltaBytes) {
                Long.MAX_VALUE
            } else {
                bufferedBytes + deltaBytes
            }
        return if (bufferedBytes >= flushBytes ||
            nowMs - firstBufferedAtMs >= flushAfterMs
        ) {
            drain()
        } else {
            0L
        }
    }

    /**
     * Terminal flush: everything buffered, exactly
     * once. A second call returns 0 — the ledger can
     * never double-count a job's tail.
     */
    fun flush(): Long = drain()

    private fun drain(): Long {
        val out = bufferedBytes
        bufferedBytes = 0L
        firstBufferedAtMs = 0L
        return out
    }

    companion object {
        const val FLUSH_BYTES: Long = 256L * 1024L
        const val FLUSH_AFTER_MS: Long = 2_000L
    }
}
