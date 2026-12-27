package com.offerpk.musicdownloader.download

import android.content.Context
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pending public-publish record (R1, v3.52).
 *
 * When MediaStore publishing fails (or its read-back does
 * not prove the public copy), the private file stays the
 * library path and the song plays — but before R1 the
 * failure was silent forever: the public copy simply never
 * appeared for other players, with no record and no retry.
 * Now the engine records the private file here (device
 * prefs only, no schema or backup-format change) and the
 * next app start retries the publish once, bounded.
 *
 * Safety: reconciliation never deletes anything. A missing
 * private file only clears its entry; a successful publish
 * only clears its entry — the library row keeps pointing at
 * the private path, which is true either way.
 */
internal object PendingPublish {

    data class Entry(
        val privatePath: String,
        val isVideo: Boolean,
        val categoryFolder: String?,
        val engine: String,
        val atMs: Long,
    )

    enum class ReconcileDecision { REPUBLISH, CLEAR_ENTRY_ONLY }

    /**
     * Pure decision: the private file is still there, so the
     * publish can be retried; it is gone, so only the stale
     * entry is cleared. There is deliberately no DELETE
     * outcome — this background path never deletes user audio.
     */
    fun reconcileDecision(fileExists: Boolean): ReconcileDecision =
        if (fileExists) {
            ReconcileDecision.REPUBLISH
        } else {
            ReconcileDecision.CLEAR_ENTRY_ONLY
        }

    /**
     * Pure read-back proof: the published copy counts only
     * when it exists with exactly the source size. A mismatch
     * keeps the private file as the path and earns a pending
     * entry — a half public copy is never Done's proof.
     */
    fun publishProven(
        publishedExists: Boolean,
        publishedLength: Long,
        sourceLength: Long,
    ): Boolean =
        publishedExists && sourceLength > 0L &&
            publishedLength == sourceLength

    // ---- Device-prefs store (never in backup export) ----

    private const val PREFS = "pending_publish"
    private const val KEY_ENTRIES = "entries_v1"
    private const val MAX_ENTRIES = 20
    private const val SEP = "\t"

    private val reconciling = AtomicBoolean(false)

    // v4.15: one lock for every read-modify-write, so
    // parallel engines cannot overwrite each other's
    // entry and reconcile cannot erase a failure that
    // was recorded while it was publishing.
    private val lock = Any()

    fun record(context: Context, entry: Entry) {
        synchronized(lock) {
            runCatching {
                val prefs = context.applicationContext
                    .getSharedPreferences(
                        PREFS, Context.MODE_PRIVATE,
                    )
                val kept = decode(
                    prefs.getString(KEY_ENTRIES, null),
                ).filter {
                    it.privatePath != entry.privatePath
                }
                val all = (kept + entry).takeLast(MAX_ENTRIES)
                // Synchronous: process death right after a
                // failed publish must not lose the record.
                prefs.edit()
                    .putString(KEY_ENTRIES, encode(all))
                    .commit()
            }
        }
    }

    fun entries(context: Context): List<Entry> = runCatching {
        val prefs = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        decode(prefs.getString(KEY_ENTRIES, null))
    }.getOrDefault(emptyList())

    private fun store(context: Context, entries: List<Entry>) {
        synchronized(lock) {
            runCatching {
                context.applicationContext
                    .getSharedPreferences(
                        PREFS, Context.MODE_PRIVATE,
                    )
                    .edit()
                    .putString(KEY_ENTRIES, encode(entries))
                    .commit()
            }
        }
    }

    /**
     * Pure merge after a reconcile pass (v4.15): entries
     * recorded DURING the pass survive; only paths the
     * pass actually cleared are removed, failed paths
     * stay, and a re-recorded path keeps its newest row.
     */
    internal fun mergeAfterReconcile(
        current: List<Entry>,
        clearedPaths: Set<String>,
        failed: List<Entry>,
        snapshot: List<Entry> = emptyList(),
    ): List<Entry> {
        // v4.16: identity is the whole entry (atMs
        // included), not just the path. A path cleared by
        // the pass but re-recorded DURING it (newer atMs)
        // is a new failure and survives; only the exact
        // snapshot entry the pass cleared is removed.
        val failedPaths = failed.map { it.privatePath }.toSet()
        val clearedEntries = snapshot.filter {
            it.privatePath in clearedPaths
        }.toSet()
        val kept = current.filter {
            it !in clearedEntries &&
                (it.privatePath !in clearedPaths ||
                    it.privatePath in failedPaths ||
                    snapshot.isNotEmpty())
        }
        val present = kept.map { it.privatePath }.toSet()
        return (kept + failed.filter {
            it.privatePath !in present
        }).takeLast(MAX_ENTRIES)
    }

    internal fun encode(entries: List<Entry>): String =
        entries.filter { entry ->
            // v4.16: a tab/newline field can never
            // round-trip; skip persistence, never corrupt
            // the neighbouring entries.
            listOf(
                entry.privatePath,
                entry.categoryFolder.orEmpty(),
                entry.engine,
            ).none { field ->
                field.any { it == '\t' || it == '\n' || it == '\r' }
            }
        }.joinToString("\n") { entry ->
            listOf(
                entry.privatePath,
                if (entry.isVideo) "1" else "0",
                entry.categoryFolder ?: "",
                entry.engine,
                entry.atMs.toString(),
            ).joinToString(SEP)
        }

    internal fun decode(raw: String?): List<Entry> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.lines().mapNotNull { line ->
            val parts = line.split(SEP)
            if (parts.size != 5 || parts[0].isBlank()) {
                null
            } else {
                Entry(
                    privatePath = parts[0],
                    isVideo = parts[1] == "1",
                    categoryFolder = parts[2].ifBlank { null },
                    engine = parts[3],
                    atMs = parts[4].toLongOrNull() ?: 0L,
                )
            }
        }.distinctBy { it.privatePath }
            .takeLast(MAX_ENTRIES)
    }

    /**
     * One bounded reconciliation pass at app start: retry
     * each pending publish once. Success clears the entry;
     * failure keeps it for the next start; a missing private
     * file clears only the entry. Nothing is ever deleted,
     * and the library row's path never changes.
     */
    fun reconcileOnce(context: Context) {
        if (!reconciling.compareAndSet(false, true)) return
        try {
            val pending = entries(context)
            if (pending.isEmpty()) return
            val remaining = mutableListOf<Entry>()
            val cleared = mutableSetOf<String>()
            for (entry in pending) {
                val file = File(entry.privatePath)
                when (reconcileDecision(file.isFile)) {
                    ReconcileDecision.CLEAR_ENTRY_ONLY ->
                        cleared += entry.privatePath
                    ReconcileDecision.REPUBLISH -> {
                        val published = MediaStorePublisher.publish(
                            context, file,
                            isVideo = entry.isVideo,
                            subfolder = entry.categoryFolder,
                        )
                        if (published == null) {
                            remaining += entry
                        } else {
                            cleared += entry.privatePath
                        }
                    }
                }
            }
            // Merge against the CURRENT store, not the
            // snapshot: a failure recorded mid-pass stays.
            synchronized(lock) {
                store(
                    context,
                    mergeAfterReconcile(
                        entries(context), cleared, remaining,
                        snapshot = pending,
                    ),
                )
            }
        } catch (_: Exception) {
            // Best-effort: entries stay for the next start.
        } finally {
            reconciling.set(false)
        }
    }
}
