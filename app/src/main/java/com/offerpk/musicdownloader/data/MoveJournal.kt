package com.offerpk.musicdownloader.data

import android.content.Context
import com.offerpk.musicdownloader.ai.AiVault
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Category-move journal (v3.84): manual, bulk and auto-sort
 * moves record one batch so "Undo last move" can put the
 * batch back. The restore undo journal already existed;
 * this covers the moves the user makes by hand, which had
 * no way back except moving again one by one.
 *
 * Safety: the journal is an app-private atomic file
 * (AiVault temp+rename, last-good backup). Undo is guarded
 * by [MoveJournalPolicy.undoable]: a record is only moved
 * back while it is still exactly in the journal's
 * after-state, so a later edit/move is never clobbered.
 * Pruning touches journal entries only — never audio,
 * never library rows. Nothing leaves the phone.
 */
data class MoveJournalEntry(
    val songId: Long,
    val videoId: String,
    val fromCategory: ContentCategory,
    val toCategory: ContentCategory,
    val fromPath: String,
    val toPath: String,
)

data class MoveJournalBatch(
    val batchId: Long,
    val atMs: Long,
    val entries: List<MoveJournalEntry>,
)

/**
 * What one undo attempt did to one journal entry (v3.85).
 * The Library wiring records RESTORED_FILE / CATEGORY_ONLY /
 * FAILED for the entries it actually attempts; the two
 * SKIPPED values are derived by [MoveJournalPolicy.breakdown]
 * from the pre-undo library snapshot and never need to be
 * recorded by hand.
 */
enum class MoveUndoEntryOutcome {
    /** File moved back to its old category folder. */
    RESTORED_FILE,

    /** Only the category label went back; file stayed put. */
    CATEGORY_ONLY,

    /** The library row is gone; nothing to move back. */
    SKIPPED_MISSING,

    /** Row exists but was changed since the journal entry. */
    SKIPPED_CHANGED,

    /** Attempted (or never proven) and did not go back. */
    FAILED,
}

/**
 * Exact undo accounting (v3.85): every journal entry lands
 * in exactly one bucket, so [total] always equals the
 * batch size — the message can never claim more (or
 * fewer) songs than the batch held. Pure value, no I/O.
 */
data class MoveUndoBreakdown(
    val restoredFile: Int = 0,
    val categoryOnly: Int = 0,
    val skippedMissing: Int = 0,
    val skippedChanged: Int = 0,
    val failed: Int = 0,
) {
    init {
        require(
            restoredFile >= 0 && categoryOnly >= 0 &&
                skippedMissing >= 0 && skippedChanged >= 0 &&
                failed >= 0,
        ) { "MoveUndoBreakdown counts must not be negative" }
    }

    /** Invariant: sum of every bucket. */
    val total: Int
        get() = restoredFile + categoryOnly +
            skippedMissing + skippedChanged + failed

    /** Entries that went back, file or category-only. */
    val restored: Int
        get() = restoredFile + categoryOnly

    /** Entries left exactly as they were, by the guard. */
    val skipped: Int
        get() = skippedMissing + skippedChanged

    /** Everything that did not go back (skipped + failed). */
    val leftAsIs: Int
        get() = skipped + failed

    operator fun plus(
        other: MoveUndoBreakdown,
    ): MoveUndoBreakdown = MoveUndoBreakdown(
        restoredFile = restoredFile + other.restoredFile,
        categoryOnly = categoryOnly + other.categoryOnly,
        skippedMissing = skippedMissing + other.skippedMissing,
        skippedChanged = skippedChanged + other.skippedChanged,
        failed = failed + other.failed,
    )
}

/**
 * Boot-prune decision (v3.85): the batches to keep and
 * whether persisting them would change anything. The
 * store writes only when [shouldPersist] is true, so a
 * healthy journal is never rewritten on boot and a
 * corrupt one is never overwritten with an empty list.
 */
data class MoveJournalPruneDecision(
    val batches: List<MoveJournalBatch>,
    val shouldPersist: Boolean,
)

object MoveJournalPolicy {

    /** Journal entries older than this are pruned (entries only). */
    const val PRUNE_AGE_MS = 30L * 24 * 60 * 60 * 1000

    /** Hard cap so the journal file can never grow unbounded. */
    const val MAX_BATCHES = 20
    const val MAX_ENTRIES_PER_BATCH = 500

    /**
     * Keep fresh batches only, newest last, capped. A batch
     * timestamped in the future (clock moved back) is kept —
     * doubt keeps, it never prunes the undo the user may need.
     */
    fun prune(
        batches: List<MoveJournalBatch>,
        nowMs: Long,
    ): List<MoveJournalBatch> = batches
        .filter { it.entries.isNotEmpty() }
        .filter { nowMs - it.atMs <= PRUNE_AGE_MS }
        .takeLast(MAX_BATCHES)
        .map {
            it.copy(
                entries = it.entries.take(MAX_ENTRIES_PER_BATCH),
            )
        }

    /**
     * Which entries of [batch] may still be undone against
     * the current library: the row must exist, still sit in
     * the journal's to-category, and still point at the
     * journal's to-path (a category-only move keeps the same
     * path both ways). Anything the user changed since is
     * left exactly as it is.
     */
    fun undoable(
        batch: MoveJournalBatch,
        current: List<Song>,
    ): List<MoveJournalEntry> {
        val byId = current.associateBy { it.id }
        return batch.entries.filter { entry ->
            val song = byId[entry.songId] ?: return@filter false
            song.videoId == entry.videoId &&
                ContentCategory.parseStrict(song.category) ==
                entry.toCategory &&
                song.filePath == entry.toPath
        }
    }

    /**
     * Exact breakdown of one undo (v3.85), pure.
     *
     * [current] MUST be the library snapshot from BEFORE
     * the undo loop runs: restored rows leave the journal's
     * after-state as they go back, so classifying against
     * a post-undo snapshot would misread them as changed.
     * [outcomes] is keyed by songId and only needs the
     * entries the wiring attempted (RESTORED_FILE /
     * CATEGORY_ONLY / FAILED); skipped entries are derived
     * here — row absent is SKIPPED_MISSING, row present
     * but no longer in the after-state (moved again,
     * re-categorised, identity replaced) is
     * SKIPPED_CHANGED. An undoable entry with no recorded
     * outcome counts as FAILED: not proven restored is
     * never claimed restored. The result's total always
     * equals batch.entries.size.
     */
    fun breakdown(
        batch: MoveJournalBatch,
        current: List<Song>,
        outcomes: Map<Long, MoveUndoEntryOutcome> = emptyMap(),
    ): MoveUndoBreakdown {
        val byId = current.associateBy { it.id }
        var restoredFile = 0
        var categoryOnly = 0
        var skippedMissing = 0
        var skippedChanged = 0
        var failed = 0
        for (entry in batch.entries) {
            val song = byId[entry.songId]
            when {
                song == null -> skippedMissing++
                song.videoId != entry.videoId ||
                    ContentCategory.parseStrict(song.category) !=
                    entry.toCategory ||
                    song.filePath != entry.toPath ->
                    skippedChanged++
                else -> when (outcomes[entry.songId]) {
                    MoveUndoEntryOutcome.RESTORED_FILE ->
                        restoredFile++
                    MoveUndoEntryOutcome.CATEGORY_ONLY ->
                        categoryOnly++
                    // FAILED, a skipped value recorded by
                    // mistake, or no outcome at all: the
                    // entry was undoable but is not proven
                    // back, so it is honestly failed.
                    else -> failed++
                }
            }
        }
        return MoveUndoBreakdown(
            restoredFile = restoredFile,
            categoryOnly = categoryOnly,
            skippedMissing = skippedMissing,
            skippedChanged = skippedChanged,
            failed = failed,
        )
    }

    /**
     * Boot prune (v3.85), pure decision: persist only when
     * pruning actually changes the decoded journal.
     * Blank/absent raw persists nothing; corrupt raw
     * (unparseable, wrong version) persists nothing either
     * — it is never overwritten with an empty journal, so
     * the last-good backup / quarantine path stays in
     * charge of recovery. A valid journal whose batches
     * are all fresh is left byte-for-byte alone.
     */
    fun pruneOnBoot(
        raw: String?,
        nowMs: Long,
    ): MoveJournalPruneDecision {
        if (raw.isNullOrBlank() || !isValid(raw)) {
            return MoveJournalPruneDecision(
                batches = emptyList(),
                shouldPersist = false,
            )
        }
        val decoded = decode(raw)
        val pruned = prune(decoded, nowMs)
        return MoveJournalPruneDecision(
            batches = pruned,
            shouldPersist = pruned != decoded,
        )
    }

    fun encode(batches: List<MoveJournalBatch>): String {
        val root = JSONObject().put("v", 1)
        val array = JSONArray()
        batches.forEach { batch ->
            val obj = JSONObject()
                .put("batchId", batch.batchId)
                .put("atMs", batch.atMs)
            val entries = JSONArray()
            batch.entries.forEach { entry ->
                entries.put(
                    JSONObject()
                        .put("songId", entry.songId)
                        .put("videoId", entry.videoId)
                        .put("from", entry.fromCategory.name)
                        .put("to", entry.toCategory.name)
                        .put("fromPath", entry.fromPath)
                        .put("toPath", entry.toPath),
                )
            }
            obj.put("entries", entries)
            array.put(obj)
        }
        root.put("batches", array)
        return root.toString()
    }

    /** Corrupt/hand-edited journal decodes to empty, never throws. */
    fun decode(raw: String?): List<MoveJournalBatch> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val root = JSONObject(raw)
            if (root.optInt("v", 0) != 1) return emptyList()
            val array = root.optJSONArray("batches")
                ?: return emptyList()
            val batches = mutableListOf<MoveJournalBatch>()
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val entriesArray = obj.optJSONArray("entries")
                    ?: continue
                val entries = mutableListOf<MoveJournalEntry>()
                for (j in 0 until entriesArray.length()) {
                    val e = entriesArray.optJSONObject(j)
                        ?: continue
                    val from = ContentCategory.parseStrict(
                        e.optString("from"),
                    ) ?: continue
                    val to = ContentCategory.parseStrict(
                        e.optString("to"),
                    ) ?: continue
                    val songId = e.optLong("songId", 0L)
                    val videoId = e.optString("videoId")
                    if (songId <= 0 || videoId.isBlank()) continue
                    if (from == to) continue
                    entries += MoveJournalEntry(
                        songId = songId,
                        videoId = videoId,
                        fromCategory = from,
                        toCategory = to,
                        fromPath = e.optString("fromPath"),
                        toPath = e.optString("toPath"),
                    )
                }
                if (entries.isNotEmpty()) {
                    batches += MoveJournalBatch(
                        batchId = obj.optLong("batchId", 0L),
                        atMs = obj.optLong("atMs", 0L),
                        entries = entries,
                    )
                }
            }
            batches
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun isValid(raw: String): Boolean =
        raw.isBlank() || decode(raw).isNotEmpty() ||
            runCatching {
                JSONObject(raw).optInt("v", 0) == 1
            }.getOrDefault(false)
}

/** App-private journal file; atomic via [AiVault]. */
class MoveJournalStore(context: Context) {

    private val file = File(
        context.applicationContext.filesDir,
        "move-journal.json",
    )

    fun load(nowMs: Long = System.currentTimeMillis()):
        List<MoveJournalBatch> = MoveJournalPolicy.prune(
        MoveJournalPolicy.decode(
            AiVault.read(file, MoveJournalPolicy::isValid),
        ),
        nowMs,
    )

    fun lastBatch(
        nowMs: Long = System.currentTimeMillis(),
    ): MoveJournalBatch? = load(nowMs).lastOrNull()

    /**
     * Boot prune (v3.85): persist the pruned journal only
     * when pruning changed it. A healthy journal is not
     * rewritten, and a corrupt file is never overwritten
     * with an empty one — [AiVault.read] quarantines a
     * corrupt main file and hands back the last-good
     * backup, and only that valid text can reach the
     * decision. Journal entries only; audio and library
     * rows are never touched. Returns true only when a
     * pruned journal was actually written. Call off the
     * main thread.
     */
    fun pruneOnBoot(
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean = storeLock.withLock {
        val decision = MoveJournalPolicy.pruneOnBoot(
            AiVault.read(file, MoveJournalPolicy::isValid),
            nowMs,
        )
        if (!decision.shouldPersist) return@withLock false
        AiVault.write(
            file,
            MoveJournalPolicy.encode(decision.batches),
            MoveJournalPolicy::isValid,
        )
    }

    /** Append one batch; returns false if the write failed. */
    fun record(
        entries: List<MoveJournalEntry>,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean = storeLock.withLock {
        // Whole load-modify-write under one lock (v3.86):
        // concurrent records can no longer overwrite each
        // other between load and write.
        val real = entries.filter {
            it.fromCategory != it.toCategory
        }
        if (real.isEmpty()) return@withLock true
        val batches = MoveJournalPolicy.prune(
            load(nowMs) + MoveJournalBatch(
                batchId = nowMs,
                atMs = nowMs,
                entries = real,
            ),
            nowMs,
        )
        AiVault.write(
            file,
            MoveJournalPolicy.encode(batches),
            MoveJournalPolicy::isValid,
        )
    }

    /** Drop one batch after a successful undo. */
    fun removeBatch(batchId: Long): Boolean =
        storeLock.withLock {
            val current = load()
            val batches = current.filter {
                it.batchId != batchId
            }
            // Persist-on-change (v3.86): absent batch, no write.
            if (batches.size == current.size) {
                return@withLock true
            }
            AiVault.write(
                file,
                MoveJournalPolicy.encode(batches),
                MoveJournalPolicy::isValid,
            )
        }

    companion object {
        /** One lock for every journal store instance. */
        private val storeLock = ReentrantLock()
    }
}
