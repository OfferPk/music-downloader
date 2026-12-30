package com.offerpk.musicdownloader.data

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Scheduled auto-backup planning (v2.59) — pure logic, unit-tested.
 *
 * The worker writes the SAME backup document the manual Export button
 * writes ([BackupManager.exportJson]: playlists, favourites,
 * categories, lyrics, restorable settings — no audio files, no file
 * paths, no device/session state, and no secrets or tokens of any
 * kind) into a folder the user picks with the system folder picker
 * (SAF). Restore is unchanged: Import Backup reads any of these
 * files exactly like a manual export.
 *
 * Automatic backups are deliberately NOT password-encrypted
 * (v2.71): this worker runs with nobody present to type a
 * password, and the app never stores the backup password, so
 * there is no safe key to encrypt with. Password protection is
 * manual-Export only; Settings says so next to these controls.
 *
 * Retention safety rule: pruning may only ever delete files whose
 * names match [isOwnBackupFile] — files this feature itself created.
 * A manual export (`music-downloader-backup.json`), the user's
 * audio, and anything else in that folder can never match, so they
 * can never be pruned.
 */
enum class AutoBackupFrequency { OFF, DAILY, WEEKLY }

enum class AutoBackupStatus { NEVER, SUCCESS, FAILED, PERMISSION_LOST }

/**
 * Auto-backup failure notification rule (v4.30): a
 * silent failure meant the user believed backups were
 * landing. Notify only when retrying cannot help
 * (permission lost) or retries are exhausted, and at
 * most once a day per status — never a retry storm.
 */
object AutoBackupNotifyPolicy {
    const val DEDUPE_MS: Long = 24L * 60L * 60L * 1000L

    fun shouldNotify(
        status: AutoBackupStatus,
        runAttemptCount: Int,
        maxRetries: Int,
        lastNotifiedStatus: String,
        lastNotifiedAtMs: Long,
        nowMs: Long,
    ): Boolean {
        val final = when (status) {
            AutoBackupStatus.PERMISSION_LOST -> true
            AutoBackupStatus.FAILED ->
                runAttemptCount >= maxRetries
            else -> false
        }
        if (!final) return false
        if (lastNotifiedStatus == status.name &&
            nowMs - lastNotifiedAtMs < DEDUPE_MS
        ) {
            return false
        }
        return true
    }
}

object AutoBackupPlan {
    const val DAY_MS: Long = 24L * 60L * 60L * 1000L
    const val WEEK_MS: Long = 7L * DAY_MS

    /** Retention choices offered in Settings; default keeps 5. */
    val KEEP_CHOICES: List<Int> = listOf(3, 5, 10)
    const val DEFAULT_KEEP: Int = 5

    fun parseFrequency(raw: String?): AutoBackupFrequency =
        AutoBackupFrequency.entries.firstOrNull { it.name == raw }
            ?: AutoBackupFrequency.OFF

    fun parseStatus(raw: String?): AutoBackupStatus =
        AutoBackupStatus.entries.firstOrNull {
            it.name == raw?.trim()?.substringBefore(':')
        } ?: AutoBackupStatus.NEVER

    /**
     * Retention-prune outcome (v4.37): how many own
     * backups were actually pruned and how many prune
     * deletions failed. Carried in the stored status
     * string so a backup whose prune half-failed no
     * longer reports a silent plain SUCCESS.
     */
    data class PruneOutcome(
        val pruned: Int = 0,
        val failures: Int = 0,
    ) {
        val attempted: Int get() = pruned + failures
    }

    /** `SUCCESS:pruned=2,prune_failed=1` (v4.37). */
    fun successStatusWithPrune(outcome: PruneOutcome): String =
        AutoBackupStatus.SUCCESS.name +
            ":pruned=" + outcome.pruned.coerceAtLeast(0) +
            ",prune_failed=" +
            outcome.failures.coerceAtLeast(0)

    /**
     * Prune outcome encoded in a stored status, or
     * null for a legacy plain status / junk. Counts
     * only — no file name, URI or path ever rides here.
     */
    fun pruneOutcomeFromStatus(raw: String?): PruneOutcome? {
        val text = raw?.trim().orEmpty()
        if (!text.startsWith(
                AutoBackupStatus.SUCCESS.name + ":",
            )
        ) {
            return null
        }
        val fields = text.substringAfter(':')
            .split(',')
            .mapNotNull { part ->
                val key = part.substringBefore('=').trim()
                val value = part.substringAfter('=', "")
                    .trim().toIntOrNull()
                if (value == null || value < 0) {
                    null
                } else {
                    key to value
                }
            }.toMap()
        val pruned = fields["pruned"] ?: return null
        val failures = fields["prune_failed"] ?: return null
        return PruneOutcome(pruned, failures)
    }

    /** 0 when off — no schedule at all. */
    fun intervalMs(frequency: AutoBackupFrequency): Long = when (frequency) {
        AutoBackupFrequency.OFF -> 0L
        AutoBackupFrequency.DAILY -> DAY_MS
        AutoBackupFrequency.WEEKLY -> WEEK_MS
    }

    fun sanitizeKeep(keep: Int): Int = keep.coerceIn(1, 30)

    /**
     * When the next backup is due, or null when off. Never backed up
     * (last success 0) is due immediately, so turning the feature on
     * produces a first backup straight away instead of a silent wait.
     * A last-success implausibly far in the future (clock moved
     * backwards / corrupt value) is also due now, so auto-backup can
     * never be postponed for longer than one interval by a bad clock.
     */
    fun nextDueAt(
        frequency: AutoBackupFrequency,
        lastSuccessAt: Long,
        now: Long,
    ): Long? {
        val interval = intervalMs(frequency)
        if (interval == 0L) return null
        if (lastSuccessAt <= 0L) return now
        if (lastSuccessAt > now + interval) return now
        return lastSuccessAt + interval
    }

    fun isDue(
        frequency: AutoBackupFrequency,
        lastSuccessAt: Long,
        now: Long,
    ): Boolean {
        val due = nextDueAt(frequency, lastSuccessAt, now) ?: return false
        return now >= due
    }

    /** Delay before the periodic worker's first run; 0 when due now. */
    fun initialDelayMs(
        frequency: AutoBackupFrequency,
        lastSuccessAt: Long,
        now: Long,
    ): Long {
        val due = nextDueAt(frequency, lastSuccessAt, now) ?: return 0L
        return (due - now).coerceAtLeast(0L)
    }

    private val nameFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS", Locale.US)

    /**
     * `music-downloader-auto-backup-20261217-235959.json` — sortable,
     * unambiguous, and recognisable as this feature's own file.
     */
    fun fileName(now: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        "music-downloader-auto-backup-" +
            nameFormatter.format(Instant.ofEpochMilli(now).atZone(zone)) +
            ".json"

    // The optional " (n)" suffix is what some SAF providers append
    // when a file of the same name already exists in the folder.
    private val ownFileRegex = Regex(
        """^music-downloader-auto-backup-\d{8}-\d{6}(-\d{3})?( \(\d+\))?\.json$""",
    )

    /** True only for files this feature itself created. See header. */
    fun isOwnBackupFile(name: String?): Boolean =
        name != null && ownFileRegex.matches(name)

    /**
     * One file seen in the chosen folder, for
     * retention planning. [parseable] is false for a
     * partial / unparseable own-pattern file (a torn
     * write, a cancelled run): retention ignores it
     * completely — it does not count toward the keep
     * number, it is never deleted, and a good backup
     * is never pruned because of it (v4.52 Core 5,
     * zero deletion).
     */
    data class FolderFile(
        val name: String,
        val lastModified: Long,
        val uri: String,
        val parseable: Boolean = true,
    )

    /**
     * Is this text a backup [BackupFormat] can read
     * (v4.52 Core 5)? A truncated/partial document,
     * a corrupt integrity hash, or plain junk is
     * not. A newer-format backup also reads false
     * here — retention then keeps it untouched,
     * which is the safe side for a file this version
     * cannot judge. Content is judged, never logged.
     */
    fun isParseableBackupText(text: String?): Boolean {
        if (text.isNullOrBlank()) return false
        return runCatching { BackupFormat.parse(text) }
            .isSuccess
    }

    /**
     * Which files retention may delete: this feature's own backups
     * beyond the newest [keep]. Everything else in the folder —
     * manual exports, audio, anything — is invisible to this plan
     * and is therefore never deleted. Newest first by ACTUAL
     * lastModified (v4.51 Core 10): a future-dated name on an old
     * copy (clock moved, file copied in) must not outrank — and
     * prune — a genuinely newer backup. The name stamp and SAF
     * suffix only break lastModified ties, deterministically.
     * The just-written backup is always kept.
     * Partial/unparseable own files are invisible to
     * this plan (v4.52 Core 5): they neither fill a
     * keep slot nor appear in the deletions, so a
     * torn write can never push a good backup out
     * and is itself never deleted here.
     */
    fun retentionDeletions(
        files: List<FolderFile>,
        keep: Int,
        justWrittenUri: String? = null,
    ): List<FolderFile> {
        fun nameStamp(file: FolderFile): String =
            file.name.removePrefix(
                "music-downloader-auto-backup-",
            ).removeSuffix(".json")
        fun suffix(file: FolderFile): Int =
            Regex("""\((\d+)\)""").find(file.name)
                ?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val own = files.filter {
            isOwnBackupFile(it.name) && it.parseable
        }
        val sorted = own.sortedWith(
            compareByDescending<FolderFile> {
                it.uri == justWrittenUri
            }.thenByDescending { it.lastModified }
                .thenByDescending { nameStamp(it) }
                .thenByDescending { suffix(it) },
        )
        return sorted.drop(sanitizeKeep(keep))
            .filter { it.uri != justWrittenUri }
    }
}
