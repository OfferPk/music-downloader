package com.offerpk.musicdownloader.data

import android.content.Context
import com.offerpk.musicdownloader.ai.AiVault
import java.io.File

/**
 * A backup AI tag waiting for its download to land
 * (v4.34). When the user opts to download missing backup
 * songs, a row the backup marked as an AI download has
 * no library row yet, so the tag cannot be applied at
 * import time. The exact (videoId, category) pair waits
 * here and is applied through
 * [SongRepository.markAiDownloads] only when that exact
 * pair appears in the library — the Songs copy landing
 * never tags a Naat copy, or the other way round.
 */
data class PendingAiTagMark(
    val videoId: String,
    /** ContentCategory name; strict-parsed on decode. */
    val category: String,
    val markedAtMs: Long,
) {
    val pair: Pair<String, String> get() = videoId to category
}

/**
 * Pure shape rules for the pending-mark store: bounded,
 * pair-deduped, and strict on decode so a hand-edited or
 * corrupt file can only lose marks, never invent one.
 * Marks are phone-only state: they never enter a backup
 * (the backup already carries the AI tag itself) and
 * never leave the phone.
 */
object PendingAiTagMarksPolicy {

    /**
     * Hard bound. A whole-library restore is far below
     * this; beyond it the newest marks win and the
     * oldest are dropped, so the file can never grow
     * without limit.
     */
    const val MAX_MARKS: Int = 10_000

    /**
     * A mark lives 30 days (v4.43). The download it
     * waits for either lands, fails or is cancelled
     * long before that; a mark older than this is
     * stale, and a manual download of the same pair
     * months later must never inherit an AI tag from
     * it. Legacy marks with no real timestamp read
     * as expired, never as fresh.
     */
    const val EXPIRY_MS: Long =
        30L * 24L * 60L * 60L * 1000L

    /** True when [mark] is past its 30-day life. */
    fun isExpired(
        mark: PendingAiTagMark,
        nowMs: Long,
    ): Boolean =
        mark.markedAtMs <= 0L ||
            nowMs - mark.markedAtMs > EXPIRY_MS

    /** Marks still alive at [nowMs]. */
    fun unexpired(
        marks: List<PendingAiTagMark>,
        nowMs: Long,
    ): List<PendingAiTagMark> =
        marks.filter { !isExpired(it, nowMs) }

    /**
     * Marks spent by a terminal outcome (v4.43): the
     * download a mark waited for failed or was
     * cancelled at [terminalAtMs], so the mark ends
     * there — a later manual download of the exact
     * pair is the user's own song, not an AI song.
     * Only marks already waiting at the terminal
     * moment spend; a mark created after it (a fresh
     * re-offer) is untouched, and other pairs and
     * categories never spend.
     */
    fun spendable(
        marks: List<PendingAiTagMark>,
        pairs: Set<Pair<String, String>>,
        terminalAtMs: Long,
    ): List<PendingAiTagMark> = marks.filter {
        it.pair in pairs &&
            it.markedAtMs in 1..terminalAtMs
    }

    /** Marks left after spending [pairs] at [terminalAtMs]. */
    fun afterSpend(
        marks: List<PendingAiTagMark>,
        pairs: Set<Pair<String, String>>,
        terminalAtMs: Long,
    ): List<PendingAiTagMark> {
        val spent = spendable(marks, pairs, terminalAtMs)
            .map { it.pair }.toSet()
        return marks.filter { it.pair !in spent }
    }

    /**
     * Pre-submit marks (v4.45, Enhancement 2):
     * one mark per exact pair, all at ONE
     * timestamp, added BEFORE the downloads are
     * submitted. A fast failure's terminal spend
     * can then never miss the mark (the old
     * submit-then-mark order created the mark
     * after the terminal moment, so it survived
     * and a later manual download inherited the
     * AI tag).
     */
    fun preSubmitMarks(
        pairs: Collection<Pair<String, String>>,
        atMs: Long,
    ): List<PendingAiTagMark> =
        pairs.distinct().map { (videoId, category) ->
            PendingAiTagMark(videoId, category, atMs)
        }

    /**
     * Pairs to spend synchronously after submit
     * (v4.45): every pre-submitted AI pair the
     * engine did NOT accept — its mark ends at
     * once, in the same call, so no stale mark
     * can tag a later manual download. An
     * accepted pair keeps its mark until the
     * download lands and tags; a pair accepted
     * under one outcome is never spent by a
     * duplicate non-accepted outcome, and the
     * other category's pair is a different pair
     * and stays untouched.
     */
    fun pairsToSpendAfterSubmit(
        submittedAiPairs: Collection<Pair<String, String>>,
        acceptedPairs: Collection<Pair<String, String>>,
    ): Set<Pair<String, String>> =
        submittedAiPairs.toSet() - acceptedPairs.toSet()

    /**
     * Merge [added] into [existing]: one mark per exact
     * pair (a re-offer refreshes its timestamp), newest
     * first kept when the bound bites. Blank or foreign
     * ids and unknown categories are refused here too,
     * so no caller can store a mark that decode would
     * drop.
     */
    fun merge(
        existing: List<PendingAiTagMark>,
        added: List<PendingAiTagMark>,
        nowMs: Long? = null,
    ): List<PendingAiTagMark> {
        val byPair = linkedMapOf<Pair<String, String>, PendingAiTagMark>()
        for (mark in existing + added) {
            if (!BackupMissingDownloadPlanner
                    .isCleanYouTubeVideoId(mark.videoId)
            ) {
                continue
            }
            if (ContentCategory.parseStrict(mark.category) == null) {
                continue
            }
            val prior = byPair[mark.pair]
            if (prior == null ||
                mark.markedAtMs >= prior.markedAtMs
            ) {
                byPair[mark.pair] = mark
            }
        }
        val alive = if (nowMs != null) {
            unexpired(byPair.values.toList(), nowMs)
        } else {
            byPair.values.toList()
        }
        return alive
            .sortedByDescending { it.markedAtMs }
            .take(MAX_MARKS)
            .sortedBy { it.markedAtMs }
    }

    /** Marks whose exact pair is now in the library. */
    fun landed(
        marks: List<PendingAiTagMark>,
        presentPairs: Set<Pair<String, String>>,
    ): List<PendingAiTagMark> =
        marks.filter { it.pair in presentPairs }

    /**
     * One honest summary line for an add outcome
     * (v4.37): counts and write truth only — no video
     * id or category ever rides in a summary.
     */
    fun addSummaryLine(
        requested: Int,
        stored: Int,
        writeOk: Boolean,
    ): String =
        "ai_tag_marks requested=" +
            requested.coerceAtLeast(0) +
            " stored=" + stored.coerceAtLeast(0) +
            " write=" + if (writeOk) "ok" else "failed"

    /** Marks still waiting after [landedPairs] applied. */
    fun remaining(
        marks: List<PendingAiTagMark>,
        landedPairs: Set<Pair<String, String>>,
    ): List<PendingAiTagMark> =
        marks.filter { it.pair !in landedPairs }

    /**
     * One mark per line: videoId, category, timestamp,
     * tab-separated. A clean YouTube id and a category
     * name contain no tab or newline, so the shape needs
     * no escaping and stays human-checkable.
     */
    fun encode(marks: List<PendingAiTagMark>): String =
        marks.joinToString("\n") { mark ->
            "${mark.videoId}\t${mark.category}\t${mark.markedAtMs}"
        }

    /** Lenient read: malformed lines drop, never guess. */
    fun decode(
        text: String,
        nowMs: Long? = null,
    ): List<PendingAiTagMark> {
        if (text.isBlank()) return emptyList()
        val marks = text.lineSequence().mapNotNull { line ->
            val parts = line.trim().split("\t")
            if (parts.size != 3) return@mapNotNull null
            val atMs = parts[2].toLongOrNull()
                ?: return@mapNotNull null
            PendingAiTagMark(
                videoId = parts[0].trim(),
                category = parts[1].trim(),
                markedAtMs = atMs.coerceAtLeast(0L),
            )
        }.toList()
        // Re-run the same gate as merge: foreign ids and
        // unknown categories never survive a decode.
        return merge(emptyList(), marks, nowMs)
    }

    /**
     * Byte bound for the marks file (v4.44): MAX_MARKS
     * lines of a clean id + section + timestamp are
     * far below this; anything larger is corrupt or
     * hostile and is never read whole into memory.
     */
    const val MAX_FILE_BYTES: Long = 1024L * 1024L

    /**
     * Strict whole-file validity (v4.44), the vault
     * schema check: every non-blank line is exactly
     * one well-formed mark (clean id, real section,
     * real timestamp) and the line count is bounded.
     * One malformed line makes the file corrupt, so
     * it is quarantined and the last-good `.bak`
     * serves — marks are never silently dropped line
     * by line and then overwritten as if the smaller
     * set were the truth. Expired marks are still
     * well-formed; expiry is a read-time prune.
     */
    fun isValidEncoded(text: String): Boolean {
        if (text.length > MAX_FILE_BYTES) return false
        if (text.isBlank()) return true
        val lines = text.lineSequence()
            .filter { it.isNotBlank() }.toList()
        if (lines.size > MAX_MARKS) return false
        return lines.all { line ->
            val parts = line.trim().split("\t")
            parts.size == 3 &&
                BackupMissingDownloadPlanner
                    .isCleanYouTubeVideoId(parts[0].trim()) &&
                ContentCategory.parseStrict(
                    parts[1].trim(),
                ) != null &&
                (parts[2].trim().toLongOrNull()
                    ?.let { it >= 0L } == true)
        }
    }
}

/**
 * Phone-only file store for [PendingAiTagMark]s, in
 * noBackupFilesDir so Android auto-backup and the app's
 * own backup both stay free of it. Every operation is
 * serialised on one shared lock because the download
 * offer and the landing check hold different store
 * instances.
 *
 * Fail-closed file handling (v4.44) through [AiVault]:
 * bounded read (never an unbounded readText), strict
 * whole-file validity, corrupt main/.bak quarantined
 * aside (bytes preserved, never silently overwritten)
 * with the last-good `.bak` serving, and writes by
 * fsynced unique-temp rename with last-good rotation
 * — never a fixed temp name and never a truncating
 * direct-write fallback. A mutator that finds the
 * record unreadable AND still in place (quarantine
 * could not preserve it) refuses: add reports
 * writeOk=false, remove/spend change nothing. Only
 * once corrupt bytes are safely quarantined aside
 * may a fresh set land; the quarantined copy stays.
 */
class PendingAiTagMarksStore internal constructor(
    private val file: File,
) {

    constructor(context: Context) : this(
        File(context.noBackupFilesDir, FILE_NAME),
    )

    fun load(
        nowMs: Long = System.currentTimeMillis(),
    ): List<PendingAiTagMark> = synchronized(LOCK) {
        loadLocked(nowMs, prune = true).marks
    }

    /**
     * Add outcome (v4.37): the stored set plus whether
     * the write actually landed, so a failed write is
     * reported to the caller instead of silently
     * claiming marks that are not on disk.
     */
    data class AddResult(
        val marks: List<PendingAiTagMark>,
        val requested: Int,
        val writeOk: Boolean,
    ) {
        /** Counts-only summary line; no ids/categories. */
        val summaryLine: String
            get() = PendingAiTagMarksPolicy.addSummaryLine(
                requested, marks.size, writeOk,
            )
    }

    /** Add marks for accepted AI items, truthfully. */
    fun add(
        added: List<PendingAiTagMark>,
    ): AddResult = synchronized(LOCK) {
        val nowMs = System.currentTimeMillis()
        if (added.isEmpty()) {
            val current = loadLocked(nowMs, prune = true)
            return AddResult(
                current.marks, 0,
                writeOk = current.writable,
            )
        }
        val current = loadLocked(nowMs)
        if (!current.writable) {
            // Fail closed (v4.44): the existing record
            // is unreadable and still in place; adding
            // would overwrite marks we cannot see.
            return AddResult(
                marks = current.marks,
                requested = added.size,
                writeOk = false,
            )
        }
        val merged = PendingAiTagMarksPolicy.merge(
            current.marks, added, nowMs,
        )
        val writeOk = writeLocked(merged)
        // On a failed write the marks on disk are the
        // old set; report exactly that, not the merge.
        AddResult(
            marks = if (writeOk) {
                merged
            } else {
                loadLocked(nowMs).marks
            },
            requested = added.size,
            writeOk = writeOk,
        )
    }

    /** Drop marks whose tag has been applied. */
    fun remove(
        pairs: Set<Pair<String, String>>,
    ): List<PendingAiTagMark> = synchronized(LOCK) {
        val nowMs = System.currentTimeMillis()
        if (pairs.isEmpty()) {
            return loadLocked(nowMs, prune = true).marks
        }
        val current = loadLocked(nowMs)
        if (!current.writable) return current.marks
        val kept = PendingAiTagMarksPolicy.remaining(
            current.marks, pairs,
        )
        // Failed write = marks stay on disk; return
        // what is really stored, not the intention.
        if (writeLocked(kept)) {
            kept
        } else {
            loadLocked(nowMs).marks
        }
    }

    /**
     * Spend marks whose download failed or was
     * cancelled (v4.43): exact pairs only, marks
     * created after the terminal moment untouched,
     * expired marks pruned in the same write.
     * Returns how many marks were spent. An
     * unreadable record spends nothing (v4.44).
     */
    fun spend(
        pairs: Set<Pair<String, String>>,
        terminalAtMs: Long = System.currentTimeMillis(),
    ): Int = synchronized(LOCK) {
        if (pairs.isEmpty()) return 0
        val current = loadLocked(terminalAtMs)
        if (!current.writable) return 0
        val spent = PendingAiTagMarksPolicy.spendable(
            current.marks, pairs, terminalAtMs,
        )
        if (spent.isEmpty()) return 0
        val kept = PendingAiTagMarksPolicy.afterSpend(
            current.marks, pairs, terminalAtMs,
        )
        if (writeLocked(kept)) spent.size else 0
    }

    /**
     * One checked read: the marks that may be trusted
     * plus whether a mutator may write over the
     * record. [writable] is false only when something
     * exists but none of it could be read AND the
     * corrupt bytes are still in place (quarantine
     * could not preserve them aside).
     */
    private data class CheckedMarks(
        val marks: List<PendingAiTagMark>,
        val writable: Boolean,
    )

    private fun loadLocked(
        nowMs: Long = System.currentTimeMillis(),
        prune: Boolean = false,
    ): CheckedMarks {
        // Bounded + strict (v4.44): an oversize or
        // malformed file quarantines and the .bak
        // serves; it is never read whole and never
        // decoded line-by-line into a smaller truth.
        if (file.isFile &&
            file.length() >
            PendingAiTagMarksPolicy.MAX_FILE_BYTES
        ) {
            // readOutcome's own cap is larger; refuse
            // past the marks bound before reading.
            AiVault.quarantine(file)
        }
        val outcome = AiVault.readOutcome(file) { text ->
            PendingAiTagMarksPolicy.isValidEncoded(text)
        }
        val checked = when (outcome) {
            is AiVault.ReadOutcome.Text -> CheckedMarks(
                marks = PendingAiTagMarksPolicy.decode(
                    outcome.text, nowMs,
                ),
                writable = true,
            )
            AiVault.ReadOutcome.Absent -> CheckedMarks(
                marks = emptyList(), writable = true,
            )
            AiVault.ReadOutcome.Unreadable -> CheckedMarks(
                marks = emptyList(),
                // Corrupt bytes quarantined aside =
                // preserved, a fresh set may land.
                // Still in place = refuse to overwrite
                // a record we cannot see.
                writable = !file.isFile &&
                    !File(file.parentFile, "$FILE_NAME.bak")
                        .isFile,
            )
        }
        if (prune && checked.writable) {
            // Persist the expiry prune (v4.43) so a
            // stale mark cannot sit in the file and
            // tag a manual download months later even
            // if no other write ever happens. Only a
            // readable record is pruned; a failed
            // prune write is harmless because decode
            // already refused the expired marks.
            val raw = when (outcome) {
                is AiVault.ReadOutcome.Text ->
                    PendingAiTagMarksPolicy.decode(
                        outcome.text,
                    )
                else -> checked.marks
            }
            if (raw.size != checked.marks.size) {
                writeLocked(checked.marks)
            }
        }
        return checked
    }

    /**
     * Vault write + read-back verify (v4.44): fsynced
     * unique-temp rename, last-good `.bak` rotation,
     * corrupt main quarantined instead of poisoned
     * over the `.bak`, and never a truncating direct
     * write. True only when the file on disk decodes
     * to exactly [marks].
     */
    private fun writeLocked(
        marks: List<PendingAiTagMark>,
    ): Boolean {
        val text = PendingAiTagMarksPolicy.encode(marks)
        if (!AiVault.write(file, text) { candidate ->
                PendingAiTagMarksPolicy
                    .isValidEncoded(candidate)
            }
        ) {
            return false
        }
        val onDisk = AiVault.read(file) { candidate ->
            PendingAiTagMarksPolicy.isValidEncoded(candidate)
        } ?: return marks.isEmpty() && !file.isFile
        return PendingAiTagMarksPolicy.decode(onDisk) ==
            marks
    }

    companion object {
        const val FILE_NAME: String =
            "pending-ai-tag-marks.txt"

        private val LOCK = Any()
    }
}
