package com.offerpk.musicdownloader.data

import android.content.Context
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
}

/**
 * Phone-only file store for [PendingAiTagMark]s, in
 * noBackupFilesDir so Android auto-backup and the app's
 * own backup both stay free of it. Writes land by
 * temp-file rename; every operation is serialised on
 * one shared lock because the download offer and the
 * landing check hold different store instances.
 */
class PendingAiTagMarksStore(context: Context) {

    private val file = File(
        context.noBackupFilesDir, FILE_NAME,
    )

    fun load(
        nowMs: Long = System.currentTimeMillis(),
    ): List<PendingAiTagMark> = synchronized(LOCK) {
        loadLocked(nowMs, prune = true)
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
            return AddResult(
                loadLocked(nowMs, prune = true), 0,
                writeOk = true,
            )
        }
        val merged = PendingAiTagMarksPolicy.merge(
            loadLocked(nowMs), added, nowMs,
        )
        val writeOk = writeLocked(merged)
        // On a failed write the marks on disk are the
        // old set; report exactly that, not the merge.
        AddResult(
            marks = if (writeOk) {
                merged
            } else {
                loadLocked(nowMs)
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
            return loadLocked(nowMs, prune = true)
        }
        val kept = PendingAiTagMarksPolicy.remaining(
            loadLocked(nowMs), pairs,
        )
        // Failed write = marks stay on disk; return
        // what is really stored, not the intention.
        if (writeLocked(kept)) kept else loadLocked(nowMs)
    }

    /**
     * Spend marks whose download failed or was
     * cancelled (v4.43): exact pairs only, marks
     * created after the terminal moment untouched,
     * expired marks pruned in the same write.
     * Returns how many marks were spent.
     */
    fun spend(
        pairs: Set<Pair<String, String>>,
        terminalAtMs: Long = System.currentTimeMillis(),
    ): Int = synchronized(LOCK) {
        if (pairs.isEmpty()) return 0
        val current = loadLocked(terminalAtMs)
        val spent = PendingAiTagMarksPolicy.spendable(
            current, pairs, terminalAtMs,
        )
        if (spent.isEmpty()) return 0
        val kept = PendingAiTagMarksPolicy.afterSpend(
            current, pairs, terminalAtMs,
        )
        if (writeLocked(kept)) spent.size else 0
    }

    private fun loadLocked(
        nowMs: Long = System.currentTimeMillis(),
        prune: Boolean = false,
    ): List<PendingAiTagMark> {
        if (!file.isFile) return emptyList()
        val decoded = runCatching {
            PendingAiTagMarksPolicy.decode(
                file.readText(), nowMs,
            )
        }.getOrDefault(emptyList())
        if (prune) {
            // Persist the expiry prune (v4.43) so a
            // stale mark cannot sit in the file and
            // tag a manual download months later even
            // if no other write ever happens. A failed
            // prune write is harmless: decode already
            // refused the expired marks above.
            val raw = runCatching {
                PendingAiTagMarksPolicy.decode(file.readText())
            }.getOrDefault(emptyList())
            if (raw.size != decoded.size) {
                writeLocked(decoded)
            }
        }
        return decoded
    }

    /**
     * Write + read-back verify (v4.37): true only when
     * the file on disk decodes to exactly [marks].
     */
    private fun writeLocked(
        marks: List<PendingAiTagMark>,
    ): Boolean {
        val written = runCatching {
            file.parentFile?.mkdirs()
            val temp = File(file.parentFile, "$FILE_NAME.tmp")
            temp.writeText(
                PendingAiTagMarksPolicy.encode(marks),
            )
            if (!temp.renameTo(file)) {
                // Rename refused (cross-filesystem cannot
                // happen in one dir, but stay truthful):
                // fall back to a direct write of the same
                // bounded content, never a partial merge.
                file.writeText(
                    PendingAiTagMarksPolicy.encode(marks),
                )
                temp.delete()
            }
        }.isSuccess
        // Verify against the raw decode: the kept set
        // may legitimately hold a mark the expiry
        // filter would drop on a later read.
        val onDisk = runCatching {
            if (file.isFile) {
                PendingAiTagMarksPolicy.decode(
                    file.readText(),
                )
            } else {
                emptyList()
            }
        }.getOrDefault(emptyList())
        return written && onDisk == marks
    }

    companion object {
        const val FILE_NAME: String =
            "pending-ai-tag-marks.txt"

        private val LOCK = Any()
    }
}
