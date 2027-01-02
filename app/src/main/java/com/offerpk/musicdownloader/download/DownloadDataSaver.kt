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
 *   approximate: info/thumbnail traffic is not counted. The
 *   tracker is seeded with the job's kept .part bytes before
 *   the transfer (v4.50), so a fresh download's first tick
 *   counts in full and a resumed download counts only beyond
 *   its kept bytes — the resumed part is never recounted.
 *   The queue screen's total-size figure stays a separate
 *   ESTIMATE from percent-complete; the two are labelled
 *   differently in the UI.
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

    /**
     * Shared active-transfer count for the global
     * speed cap (v4.53 Enh 1): queue jobs, the
     * podcast episode and the updater transfer all
     * draw from the one global cap, so every
     * denominator must count all three. Before,
     * the queue counted the podcast but not the
     * updater, and the updater counted the queue
     * but not the podcast — two transfers could
     * each take a share computed as if the other
     * did not exist and together exceed the cap
     * Chief set. Callers pass their own transfer
     * as active (the queue count already includes
     * a queued job; a podcast/updater caller marks
     * itself), so the result is at least 1 for a
     * running transfer and the share math never
     * divides by zero.
     */
    fun sharedActiveTransferCount(
        queueActive: Int,
        podcastActive: Boolean,
        updaterActive: Boolean,
    ): Int = queueActive.coerceAtLeast(0) +
        (if (podcastActive) 1 else 0) +
        (if (updaterActive) 1 else 0)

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

    /** Budget WARN toast cooldown (v4.49 Enh 1): ~10 min. */
    const val BUDGET_WARN_COOLDOWN_MS = 10L * 60L * 1000L

    /**
     * Escalation level of a budget standing (v4.49
     * Enh 1): 0 when not warning, 1 at the warn
     * fraction, 2 once a warned budget is actually
     * full (WARN_ONLY still lets downloads start, so
     * crossing 100% is a real escalation the user
     * should hear about even inside the cooldown).
     */
    fun budgetWarnLevel(status: BudgetStatus): Int {
        if (status.decision != BudgetDecision.WARN) {
            return 0
        }
        val dailyFull = status.dailyBudgetBytes > 0L &&
            status.dailyUsedBytes >= status.dailyBudgetBytes
        val monthlyFull = status.monthlyBudgetBytes > 0L &&
            status.monthlyUsedBytes >=
            status.monthlyBudgetBytes
        return if (dailyFull || monthlyFull) 2 else 1
    }

    /** True when [scope] adds nothing beyond [warned]. */
    private fun budgetScopeCovered(
        scope: BudgetScope,
        warned: BudgetScope,
    ): Boolean = when (warned) {
        BudgetScope.BOTH -> true
        BudgetScope.DAILY ->
            scope == BudgetScope.DAILY ||
                scope == BudgetScope.NONE
        BudgetScope.MONTHLY ->
            scope == BudgetScope.MONTHLY ||
                scope == BudgetScope.NONE
        BudgetScope.NONE -> scope == BudgetScope.NONE
    }

    /**
     * Budget WARN toast truth (v4.49 Enh 1): gating is
     * untouched — this only decides whether the toast
     * shows. The same scope at the same level warns at
     * most once per [BUDGET_WARN_COOLDOWN_MS], so a
     * batch/playlist start cannot spam one toast per
     * song. A widened scope (daily warned, now both —
     * or the other budget newly warning) or a higher
     * escalation level warns at once, cooldown or not.
     * A clock reading before the last warning counts
     * as inside the cooldown (backwards-clock safe,
     * like LowStoragePolicy), never as a reason to
     * warn again — escalation still breaks through.
     */
    fun shouldWarnBudget(
        status: BudgetStatus,
        lastWarnScope: BudgetScope?,
        lastWarnLevel: Int,
        lastWarnAtMs: Long,
        nowMs: Long,
        cooldownMs: Long = BUDGET_WARN_COOLDOWN_MS,
    ): Boolean {
        val level = budgetWarnLevel(status)
        if (level == 0) return false
        if (lastWarnScope == null || lastWarnAtMs <= 0L) {
            return true
        }
        if (level > lastWarnLevel) return true
        if (!budgetScopeCovered(status.scope, lastWarnScope)) {
            return true
        }
        return nowMs - lastWarnAtMs >=
            cooldownMs.coerceAtLeast(0L)
    }

    /** Mobile-data warn toast cooldown (v4.58): ~10 min. */
    const val MOBILE_WARN_COOLDOWN_MS = 10L * 60L * 1000L

    /**
     * Mobile-data warn-not-block truth (v4.58 slice B):
     * a MANUAL download that really queued on a metered
     * connection, with Wi-Fi Only off (so nothing held
     * it for Wi-Fi) and no budget warning standing
     * (WARN/PAUSE already told the user — never two
     * data toasts for one start), earns one plain
     * "this uses mobile data" toast. It NEVER blocks,
     * holds or changes the job; automatic downloads
     * never toast. A batch warns at most once per
     * [MOBILE_WARN_COOLDOWN_MS]; a clock reading before
     * the last warning counts as inside the cooldown
     * (backwards-clock safe, like the budget warn).
     */
    fun shouldWarnMobileData(
        manual: Boolean,
        metered: Boolean,
        wifiOnlyEnabled: Boolean,
        budgetDecision: BudgetDecision,
        lastWarnAtMs: Long,
        nowMs: Long,
        cooldownMs: Long = MOBILE_WARN_COOLDOWN_MS,
    ): Boolean {
        if (!manual || !metered || wifiOnlyEnabled) {
            return false
        }
        if (budgetDecision != BudgetDecision.ALLOW) {
            return false
        }
        if (lastWarnAtMs <= 0L) return true
        return nowMs - lastWarnAtMs >=
            cooldownMs.coerceAtLeast(0L)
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
     * v4.17: an UNSEEDED first tick is only a baseline
     * (delta 0) — counting it in full recounted a running
     * song's whole progress (and a resumed song's kept
     * bytes) into the budget, pausing downloads on a
     * jhoota-full budget. v4.50: the engines now seed the
     * tracker with the job's kept .part bytes before the
     * transfer starts (see [seededFirstTickDelta]), so a
     * fresh job's first tick counts and a resumed job
     * counts only beyond its kept bytes; this unseeded
     * baseline remains the fallback when no seed was set.
     */
    fun progressDelta(lastBytes: Long?, currentBytes: Long): Long {
        if (currentBytes <= 0L) return 0L
        if (lastBytes == null) return 0L
        if (currentBytes < lastBytes) {
            return currentBytes
        }
        return currentBytes - lastBytes
    }

    /**
     * First tick after seeding (v4.50 Core 2): the
     * tracker was seeded with the pre-existing kept
     * .part/resume bytes for this exact output (0 for
     * a fresh download), and yt-dlp's cumulative tick
     * includes those kept bytes. Only the part beyond
     * the seed is new measured usage: fresh (seed 0)
     * counts the whole first tick, resumed counts
     * only past its kept bytes, and a tick at or below
     * the seed (nothing new yet, or the kept file was
     * restarted smaller) counts nothing — never the
     * new-file recount [progressDelta] would give a
     * drop, because this file's identity is proven.
     */
    fun seededFirstTickDelta(
        seedBytes: Long,
        currentBytes: Long,
    ): Long {
        if (currentBytes <= 0L) return 0L
        return (currentBytes - seedBytes.coerceAtLeast(0L))
            .coerceAtLeast(0L)
    }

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
    ): Long = finalFlushDelta(
        lastBytes, finalBytes, countSeededTail = false,
    )

    /**
     * Final flush with a seeded tracker (v4.50 Core 2).
     * [countSeededTail] is true only when the tracker
     * was seeded with kept .part bytes (> 0) and no
     * progress tick ever arrived: the finished size
     * beyond the seed is then genuinely new usage
     * (the resume completed between ticks) and counts
     * once. A fresh seed (0) with no tick counts
     * nothing — the file may have already been
     * complete on disk with zero data spent, and a
     * jhoota-full budget must never pause downloads.
     * After any tick the plain tail rule applies, so
     * seeded bytes are never double-counted.
     */
    fun finalFlushDelta(
        lastBytes: Long?,
        finalBytes: Long,
        countSeededTail: Boolean,
    ): Long {
        if (lastBytes == null || finalBytes <= lastBytes) {
            return 0L
        }
        if (!countSeededTail && lastBytes == 0L) {
            // Seeded fresh, no tick: see above. A tick
            // would have moved lastBytes past 0 (or the
            // caller passes countSeededTail for a real
            // kept-partial seed).
            return 0L
        }
        return finalBytes - lastBytes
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
    ): UsageLedger = addUsageAttributed(
        ledger, bytes,
        bucketDayKey = todayKey,
        bucketMonthKey = thisMonthKey,
        todayKey = todayKey,
        thisMonthKey = thisMonthKey,
    )

    /**
     * Add measured bytes to the period they were
     * actually spent in (v4.51 Core 3). Buffered bytes
     * used to land in whatever day the flush happened
     * to run: a download crossing midnight charged
     * yesterday's bytes to today (and a month-crossing
     * flush charged last month to this month), so the
     * gate paused on a jhoota-full day. Now a bucket
     * from an earlier day adds to the month only (same
     * month) or to neither counter (earlier month —
     * that period's counter has already rolled over
     * and must not be re-charged). A bucket dated
     * after today (clock moved backwards between
     * spend and flush) counts as today's: the bytes
     * were really spent and dropping them would make
     * the gate lie the other way. ISO keys compare
     * correctly as strings.
     */
    fun addUsageAttributed(
        ledger: UsageLedger,
        bytes: Long,
        bucketDayKey: String,
        bucketMonthKey: String,
        todayKey: String,
        thisMonthKey: String,
    ): UsageLedger {
        val rolled = rollover(ledger, todayKey, thisMonthKey)
        val add = bytes.coerceAtLeast(0L)
        return rolled.copy(
            dayBytes = if (bucketDayKey >= todayKey) {
                saturatingAdd(rolled.dayBytes, add)
            } else {
                rolled.dayBytes
            },
            monthBytes = if (bucketMonthKey >= thisMonthKey) {
                saturatingAdd(rolled.monthBytes, add)
            } else {
                rolled.monthBytes
            },
        )
    }

    /**
     * Ledger plus still-buffered pending bytes (v4.51
     * Core 3): the budget gate must see measured bytes
     * the accumulator has not written yet, or a burst
     * of parallel downloads each read the same stale
     * ledger and all start past a full budget.
     * [pendingDayBytes]/[pendingMonthBytes] are
     * already attributed to today/this month by the
     * registry, so yesterday's buffered tail never
     * inflates today.
     */
    fun withPending(
        ledger: UsageLedger,
        pendingDayBytes: Long,
        pendingMonthBytes: Long,
    ): UsageLedger = ledger.copy(
        dayBytes = saturatingAdd(
            ledger.dayBytes.coerceAtLeast(0L),
            pendingDayBytes.coerceAtLeast(0L),
        ),
        monthBytes = saturatingAdd(
            ledger.monthBytes.coerceAtLeast(0L),
            pendingMonthBytes.coerceAtLeast(0L),
        ),
    )

    private fun saturatingAdd(a: Long, b: Long): Long =
        if (a > Long.MAX_VALUE - b) Long.MAX_VALUE else a + b
}

/**
 * One day-attributed slice of measured usage (v4.51
 * Core 3): bytes spent on [dayKey]/[monthKey], kept
 * apart in the accumulator so a flush after midnight
 * charges the day the data actually travelled.
 */
data class UsageBucket(
    val bytes: Long,
    val dayKey: String,
    val monthKey: String,
)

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
 * without Android.
 *
 * v4.51 Core 3: buffered bytes keep the day/month
 * they were spent in ([UsageBucket]s), so a flush
 * after midnight charges the right day, and the
 * still-buffered total is readable through
 * [pendingFor] for the budget gate. Internally
 * synchronized: the gate reads pending bytes from
 * other threads than the ones feeding ticks.
 */
class UsageAccumulator(
    private val flushBytes: Long = FLUSH_BYTES,
    private val flushAfterMs: Long = FLUSH_AFTER_MS,
) {
    private val buckets = LinkedHashMap<Pair<String, String>, Long>()
    private var bufferedBytes: Long = 0L
    private var firstBufferedAtMs: Long = 0L

    /** Bytes waiting for the next flush (tests/UI truth). */
    val pendingBytes: Long
        @Synchronized get() = bufferedBytes

    /**
     * Buffered bytes attributed to [todayKey] /
     * [thisMonthKey] (v4.51): a bucket from yesterday
     * counts toward this month only, a bucket from
     * last month toward neither, and a future-dated
     * bucket (clock moved back) counts as today's —
     * the same attribution the ledger write uses, so
     * gate truth and ledger truth can never disagree.
     */
    @Synchronized
    fun pendingFor(
        todayKey: String,
        thisMonthKey: String,
    ): Pair<Long, Long> {
        var day = 0L
        var month = 0L
        for ((keys, bytes) in buckets) {
            if (keys.first >= todayKey) {
                day = saturatingAdd(day, bytes)
            }
            if (keys.second >= thisMonthKey) {
                month = saturatingAdd(month, bytes)
            }
        }
        return day to month
    }

    /**
     * Add one recordable delta spent on
     * [dayKey]/[monthKey]; returns the buckets to
     * write to the ledger now (empty = keep
     * buffering). A non-positive delta writes nothing
     * and does not start the clock.
     */
    @Synchronized
    fun add(
        deltaBytes: Long,
        nowMs: Long,
        dayKey: String,
        monthKey: String,
    ): List<UsageBucket> {
        if (deltaBytes <= 0L) return emptyList()
        if (bufferedBytes == 0L) firstBufferedAtMs = nowMs
        val key = dayKey to monthKey
        buckets[key] = saturatingAdd(
            buckets[key] ?: 0L, deltaBytes,
        )
        bufferedBytes = saturatingAdd(
            bufferedBytes, deltaBytes,
        )
        return if (bufferedBytes >= flushBytes ||
            nowMs - firstBufferedAtMs >= flushAfterMs
        ) {
            drainLocked()
        } else {
            emptyList()
        }
    }

    /**
     * Terminal flush: every buffered bucket, exactly
     * once. A second call returns empty — the ledger
     * can never double-count a job's tail.
     */
    @Synchronized
    fun flush(): List<UsageBucket> = drainLocked()

    private fun drainLocked(): List<UsageBucket> {
        if (buckets.isEmpty()) return emptyList()
        val out = buckets.map { (keys, bytes) ->
            UsageBucket(bytes, keys.first, keys.second)
        }
        buckets.clear()
        bufferedBytes = 0L
        firstBufferedAtMs = 0L
        return out
    }

    private fun saturatingAdd(a: Long, b: Long): Long =
        if (a > Long.MAX_VALUE - b) Long.MAX_VALUE else a + b

    companion object {
        const val FLUSH_BYTES: Long = 256L * 1024L
        const val FLUSH_AFTER_MS: Long = 2_000L
    }
}

/**
 * Every live usage accumulator in the process (v4.51
 * Core 3): the download engine's and the updater's.
 * The budget gate reads their combined still-buffered
 * bytes through here, so measured data one engine
 * has not written yet already counts against the
 * budget for the next start in any engine. Owners
 * register at creation and unregister when they die
 * (after their terminal flush); the app-scoped
 * engine registers for the process life.
 */
object PendingUsageRegistry {

    private val accumulators =
        LinkedHashSet<UsageAccumulator>()

    @Synchronized
    fun register(accumulator: UsageAccumulator) {
        accumulators += accumulator
    }

    @Synchronized
    fun unregister(accumulator: UsageAccumulator) {
        accumulators -= accumulator
    }

    /**
     * Combined buffered bytes attributed to
     * [todayKey]/[thisMonthKey] across every
     * registered accumulator.
     */
    @Synchronized
    fun pendingFor(
        todayKey: String,
        thisMonthKey: String,
    ): Pair<Long, Long> {
        var day = 0L
        var month = 0L
        for (accumulator in accumulators) {
            val (d, m) = accumulator.pendingFor(
                todayKey, thisMonthKey,
            )
            day = if (day > Long.MAX_VALUE - d) {
                Long.MAX_VALUE
            } else {
                day + d
            }
            month = if (month > Long.MAX_VALUE - m) {
                Long.MAX_VALUE
            } else {
                month + m
            }
        }
        return day to month
    }
}
