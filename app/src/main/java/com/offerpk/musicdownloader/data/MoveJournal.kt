package com.offerpk.musicdownloader.data

import android.content.Context
import com.offerpk.musicdownloader.ai.AiVault
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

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

    /** Append one batch; returns false if the write failed. */
    fun record(
        entries: List<MoveJournalEntry>,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        val real = entries.filter {
            it.fromCategory != it.toCategory
        }
        if (real.isEmpty()) return true
        val batches = MoveJournalPolicy.prune(
            load(nowMs) + MoveJournalBatch(
                batchId = nowMs,
                atMs = nowMs,
                entries = real,
            ),
            nowMs,
        )
        return AiVault.write(
            file,
            MoveJournalPolicy.encode(batches),
            MoveJournalPolicy::isValid,
        )
    }

    /** Drop one batch after a successful undo. */
    fun removeBatch(batchId: Long): Boolean {
        val batches = load().filter { it.batchId != batchId }
        return AiVault.write(
            file,
            MoveJournalPolicy.encode(batches),
            MoveJournalPolicy::isValid,
        )
    }
}
