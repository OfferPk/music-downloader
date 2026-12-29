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
        return byPair.values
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
    fun decode(text: String): List<PendingAiTagMark> {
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
        return merge(emptyList(), marks)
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

    fun load(): List<PendingAiTagMark> = synchronized(LOCK) {
        if (!file.isFile) return emptyList()
        runCatching {
            PendingAiTagMarksPolicy.decode(file.readText())
        }.getOrDefault(emptyList())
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
        if (added.isEmpty()) {
            return AddResult(loadLocked(), 0, writeOk = true)
        }
        val merged = PendingAiTagMarksPolicy.merge(
            loadLocked(), added,
        )
        val writeOk = writeLocked(merged)
        // On a failed write the marks on disk are the
        // old set; report exactly that, not the merge.
        AddResult(
            marks = if (writeOk) merged else loadLocked(),
            requested = added.size,
            writeOk = writeOk,
        )
    }

    /** Drop marks whose tag has been applied. */
    fun remove(
        pairs: Set<Pair<String, String>>,
    ): List<PendingAiTagMark> = synchronized(LOCK) {
        if (pairs.isEmpty()) return loadLocked()
        val kept = PendingAiTagMarksPolicy.remaining(
            loadLocked(), pairs,
        )
        // Failed write = marks stay on disk; return
        // what is really stored, not the intention.
        if (writeLocked(kept)) kept else loadLocked()
    }

    private fun loadLocked(): List<PendingAiTagMark> {
        if (!file.isFile) return emptyList()
        return runCatching {
            PendingAiTagMarksPolicy.decode(file.readText())
        }.getOrDefault(emptyList())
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
        return written && loadLocked() == marks
    }

    companion object {
        const val FILE_NAME: String =
            "pending-ai-tag-marks.txt"

        private val LOCK = Any()
    }
}
