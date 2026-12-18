package com.offerpk.musicdownloader.diagnostics

/**
 * Download health score (v2.89): one explainable score built only
 * from signals the app actually measured — engine readiness, the
 * current network state, real free storage / cache / leftover
 * counts, and the real queue + scrubbed error-history counts.
 *
 * No fake metrics: a signal that is not known yet (network probe
 * failed, storage scan still running) is excluded from both the
 * earned points and the maximum, and the result says how many of
 * the four checks were known. Nothing here guesses a speed, a
 * success rate or a finish time.
 *
 * Privacy: the input carries only enums, counts and byte sizes —
 * no titles, links, file paths, owners or error text can enter —
 * so the score and its issue codes are safe for the copyable
 * diagnostics report exactly as they are.
 *
 * Every deduction is an [Issue] with a stable code, so the UI can
 * show the problem and the next step in English / Roman Urdu and
 * the report can carry the code alone. This engine never deletes
 * anything; its actions are advice (connect Wi-Fi, free space by
 * hand, retry from Downloads), never an automatic cleanup of
 * finished audio.
 */
object DownloadHealth {

    enum class NetworkState {
        UNKNOWN, OFFLINE, LIMITED, METERED, UNMETERED,
    }

    enum class Section { ENGINE, NETWORK, STORAGE, QUEUE }

    enum class Severity { INFO, WARNING, CRITICAL }

    enum class IssueCode {
        ENGINE_NOT_READY,
        NETWORK_OFFLINE,
        NETWORK_LIMITED,
        NETWORK_METERED,
        STORAGE_CRITICAL,
        STORAGE_LOW,
        STORAGE_TIGHT,
        CACHE_OVER_LIMIT,
        LEFTOVER_FILES,
        QUEUE_FAILED,
        QUEUE_BACKLOG,
        REPEATED_ERRORS,
    }

    enum class Grade {
        UNKNOWN, EXCELLENT, GOOD, FAIR, POOR, CRITICAL,
    }

    /**
     * One scored problem. [detailCount] / [detailBytes] carry the
     * measured size of the problem (failed jobs, free bytes, ...)
     * for the UI text; both are plain numbers, never user content.
     */
    data class Issue(
        val code: IssueCode,
        val section: Section,
        val severity: Severity,
        val deduction: Int,
        val detailCount: Int = 0,
        val detailBytes: Long = 0L,
    )

    /** [score] is null when that check is not known yet. */
    data class SectionScore(
        val section: Section,
        val score: Int?,
        val max: Int,
    )

    data class Input(
        /** Null = readiness not known yet. */
        val engineReady: Boolean?,
        val network: NetworkState,
        /** Null until the storage scan has really measured them. */
        val deviceFreeBytes: Long?,
        val deviceTotalBytes: Long?,
        val cacheBytes: Long?,
        val cacheLimitBytes: Long,
        val leftoverCount: Int?,
        val leftoverBytes: Long?,
        val activeJobs: Int,
        val queuedJobs: Int,
        val failedJobs: Int,
        /** Distinct scrubbed history entries and their total repeats. */
        val recentErrorEntries: Int,
        val recentErrorOccurrences: Int,
    )

    data class Result(
        /** Earned points over the known checks only. */
        val earned: Int,
        /** Maximum over the known checks only (100 when all known). */
        val maxKnown: Int,
        val maxTotal: Int,
        /** Earned as a percentage of [maxKnown]; null if none known. */
        val percent: Int?,
        val grade: Grade,
        val sections: List<SectionScore>,
        /** Worst first: severity, then deduction, then code. */
        val issues: List<Issue>,
    ) {
        val knownChecks: Int get() = sections.count { it.score != null }
        val totalChecks: Int get() = sections.size
    }

    const val ENGINE_MAX = 20
    const val NETWORK_MAX = 25
    const val STORAGE_MAX = 25
    const val QUEUE_MAX = 30
    const val MAX_TOTAL = ENGINE_MAX + NETWORK_MAX + STORAGE_MAX + QUEUE_MAX

    // Storage thresholds: a download needs room for the file plus
    // its .part twin, so "some bytes free" is not healthy.
    private const val STORAGE_CRITICAL_BYTES = 500_000_000L
    private const val STORAGE_LOW_BYTES = 2_000_000_000L
    private const val STORAGE_TIGHT_BYTES = 5_000_000_000L
    private const val BACKLOG_JOBS = 10

    fun evaluate(input: Input): Result {
        val issues = mutableListOf<Issue>()
        val sections = listOf(
            engineSection(input, issues),
            networkSection(input, issues),
            storageSection(input, issues),
            queueSection(input, issues),
        )
        val earned = sections.sumOf { it.score ?: 0 }
        val maxKnown = sections.filter { it.score != null }
            .sumOf { it.max }
        val percent = if (maxKnown == 0) {
            null
        } else {
            (earned * 100 + maxKnown / 2) / maxKnown
        }
        return Result(
            earned = earned,
            maxKnown = maxKnown,
            maxTotal = MAX_TOTAL,
            percent = percent,
            grade = gradeFor(percent),
            sections = sections,
            issues = issues.sortedWith(
                compareByDescending<Issue> { it.severity.ordinal }
                    .thenByDescending { it.deduction }
                    .thenBy { it.code.name },
            ),
        )
    }

    fun gradeFor(percent: Int?): Grade = when {
        percent == null -> Grade.UNKNOWN
        percent >= 90 -> Grade.EXCELLENT
        percent >= 75 -> Grade.GOOD
        percent >= 55 -> Grade.FAIR
        percent >= 35 -> Grade.POOR
        else -> Grade.CRITICAL
    }

    private fun engineSection(
        input: Input,
        issues: MutableList<Issue>,
    ): SectionScore = when (input.engineReady) {
        null -> SectionScore(Section.ENGINE, null, ENGINE_MAX)
        true -> SectionScore(Section.ENGINE, ENGINE_MAX, ENGINE_MAX)
        false -> {
            issues += Issue(
                code = IssueCode.ENGINE_NOT_READY,
                section = Section.ENGINE,
                severity = Severity.CRITICAL,
                deduction = ENGINE_MAX,
            )
            SectionScore(Section.ENGINE, 0, ENGINE_MAX)
        }
    }

    private fun networkSection(
        input: Input,
        issues: MutableList<Issue>,
    ): SectionScore {
        fun scored(deduction: Int, issue: Issue?): SectionScore {
            if (issue != null) issues += issue
            return SectionScore(
                Section.NETWORK,
                NETWORK_MAX - deduction,
                NETWORK_MAX,
            )
        }
        return when (input.network) {
            NetworkState.UNKNOWN ->
                SectionScore(Section.NETWORK, null, NETWORK_MAX)
            NetworkState.UNMETERED -> scored(0, null)
            NetworkState.METERED -> scored(
                10,
                Issue(
                    IssueCode.NETWORK_METERED, Section.NETWORK,
                    Severity.WARNING, deduction = 10,
                ),
            )
            NetworkState.LIMITED -> scored(
                15,
                Issue(
                    IssueCode.NETWORK_LIMITED, Section.NETWORK,
                    Severity.WARNING, deduction = 15,
                ),
            )
            NetworkState.OFFLINE -> scored(
                NETWORK_MAX,
                Issue(
                    IssueCode.NETWORK_OFFLINE, Section.NETWORK,
                    Severity.CRITICAL, deduction = NETWORK_MAX,
                ),
            )
        }
    }

    private fun storageSection(
        input: Input,
        issues: MutableList<Issue>,
    ): SectionScore {
        val free = input.deviceFreeBytes
        val total = input.deviceTotalBytes
        // Without a real free/total measurement the whole storage
        // check is unknown — cache and leftover counts alone must
        // not invent a storage score.
        if (free == null || total == null || total <= 0L || free < 0L) {
            return SectionScore(Section.STORAGE, null, STORAGE_MAX)
        }
        val safeFree = free.coerceAtMost(total)
        val ratio = safeFree.toDouble() / total.toDouble()
        var deduction = 0
        when {
            safeFree < STORAGE_CRITICAL_BYTES || ratio < 0.02 -> {
                deduction += STORAGE_MAX
                issues += Issue(
                    IssueCode.STORAGE_CRITICAL, Section.STORAGE,
                    Severity.CRITICAL, deduction = STORAGE_MAX,
                    detailBytes = safeFree,
                )
            }
            safeFree < STORAGE_LOW_BYTES || ratio < 0.05 -> {
                deduction += 17
                issues += Issue(
                    IssueCode.STORAGE_LOW, Section.STORAGE,
                    Severity.WARNING, deduction = 17,
                    detailBytes = safeFree,
                )
            }
            safeFree < STORAGE_TIGHT_BYTES || ratio < 0.10 -> {
                deduction += 9
                issues += Issue(
                    IssueCode.STORAGE_TIGHT, Section.STORAGE,
                    Severity.INFO, deduction = 9,
                    detailBytes = safeFree,
                )
            }
        }
        val cache = input.cacheBytes?.coerceAtLeast(0L)
        if (cache != null && input.cacheLimitBytes > 0L &&
            cache > input.cacheLimitBytes
        ) {
            deduction += 5
            issues += Issue(
                IssueCode.CACHE_OVER_LIMIT, Section.STORAGE,
                Severity.WARNING, deduction = 5,
                detailBytes = cache,
            )
        }
        val leftovers = input.leftoverCount?.coerceAtLeast(0)
        if (leftovers != null && leftovers > 0) {
            val leftoverDeduction = minOf(5, leftovers)
            deduction += leftoverDeduction
            issues += Issue(
                IssueCode.LEFTOVER_FILES, Section.STORAGE,
                Severity.INFO, deduction = leftoverDeduction,
                detailCount = leftovers,
                detailBytes = (input.leftoverBytes ?: 0L)
                    .coerceAtLeast(0L),
            )
        }
        return SectionScore(
            Section.STORAGE,
            (STORAGE_MAX - deduction).coerceAtLeast(0),
            STORAGE_MAX,
        )
    }

    private fun queueSection(
        input: Input,
        issues: MutableList<Issue>,
    ): SectionScore {
        var deduction = 0
        val failed = input.failedJobs.coerceAtLeast(0)
        if (failed > 0) {
            val failedDeduction = minOf(18, failed * 6)
            deduction += failedDeduction
            issues += Issue(
                IssueCode.QUEUE_FAILED, Section.QUEUE,
                if (failed >= 3) Severity.CRITICAL else Severity.WARNING,
                deduction = failedDeduction,
                detailCount = failed,
            )
        }
        val queued = input.queuedJobs.coerceAtLeast(0)
        if (queued > BACKLOG_JOBS) {
            deduction += 5
            issues += Issue(
                IssueCode.QUEUE_BACKLOG, Section.QUEUE,
                Severity.INFO, deduction = 5,
                detailCount = queued,
            )
        }
        // Recent failures that keep repeating, from the scrubbed
        // history. Counted once here, capped, so a retry loop
        // cannot zero the queue score on its own; active and
        // cancelled jobs never deduct (working / user's choice).
        val entries = input.recentErrorEntries.coerceAtLeast(0)
        val occurrences = input.recentErrorOccurrences
            .coerceAtLeast(entries)
        val repeats = occurrences - entries
        if (entries >= 3 || repeats >= 3) {
            val repeatDeduction = minOf(7, maxOf(entries, repeats))
            deduction += repeatDeduction
            issues += Issue(
                IssueCode.REPEATED_ERRORS, Section.QUEUE,
                Severity.WARNING, deduction = repeatDeduction,
                detailCount = occurrences,
            )
        }
        return SectionScore(
            Section.QUEUE,
            (QUEUE_MAX - deduction).coerceAtLeast(0),
            QUEUE_MAX,
        )
    }

    /**
     * Report lines: score, section points and issue codes only.
     * The input has no user content, so nothing here can leak one.
     */
    fun reportLines(result: Result): List<String> {
        val lines = mutableListOf<String>()
        val percent = result.percent
        lines += if (percent == null) {
            "Download health: unknown (0/${result.totalChecks} checks known)"
        } else {
            "Download health: $percent% (${result.earned}/" +
                "${result.maxKnown} points, ${result.knownChecks}/" +
                "${result.totalChecks} checks known, " +
                "grade ${result.grade.name.lowercase()})"
        }
        result.sections.forEach { section ->
            val name = section.section.name.lowercase()
            lines += if (section.score == null) {
                "- health $name: unknown"
            } else {
                "- health $name: ${section.score}/${section.max}"
            }
        }
        if (result.issues.isEmpty()) {
            lines += "- health issues: none"
        } else {
            result.issues.forEach { issue ->
                lines += "- health issue ${issue.code.name} " +
                    "(-${issue.deduction})"
            }
        }
        return lines
    }
}
