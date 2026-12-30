package com.offerpk.musicdownloader.download

import android.content.Context
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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
 *
 * v4.50 Enh 4: the entry carries the titled display
 * name/title/artist the first publish used, so the
 * retry republishes under that name instead of the
 * bare private file name ("<videoId>.mp3"). The
 * fields are additive in the codec; legacy 5-field
 * rows still decode with nulls and retry as before.
 * The old 20-entry cap silently evicted the oldest
 * entries (takeLast) — a failed publish could vanish
 * with no record and no word. Now every entry is
 * retained, one reconcile pass retries a bounded
 * batch, and the overflow beyond the batch is a
 * visible count on the queue screen. Zero deletion.
 */
internal object PendingPublish {

    data class Entry(
        val privatePath: String,
        val isVideo: Boolean,
        val categoryFolder: String?,
        val engine: String,
        val atMs: Long,
        /** Titled public name of the first publish. */
        val displayName: String? = null,
        val title: String? = null,
        val artist: String? = null,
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

    /** One MediaStore row read-back (v4.43, Core 1). */
    data class RowReadBack(
        val displayName: String?,
        val relativePath: String?,
        val dataPath: String?,
        val sizeBytes: Long,
    )

    /**
     * Identity proof for a scoped publish (v4.43): the
     * row we inserted may have been RENAMED by
     * MediaStore ("name (1).mp3") while DATA reads
     * empty — the old fallback then guessed the
     * expected-name path, which can be an older
     * same-size file, called it proven on size alone,
     * and the caller deleted the private copy: the new
     * song was lost behind the old file. Now the row's
     * actual DISPLAY_NAME / RELATIVE_PATH / DATA /
     * SIZE come from ONE query and decide:
     * - DATA present: that path is the row's own file;
     *   it must sit in the expected relative folder
     *   (when the row reports one) with the source
     *   size, under the requested name or its renamed
     *   variant.
     * - DATA empty: the candidate is built from the
     *   row's ACTUAL display name, never the requested
     *   one, and counts only with a hash identity
     *   proof ([hashIdentical]) against the source —
     *   size alone never proves a guessed path.
     * Anything else is not proven: the caller keeps
     * the private copy and records a pending publish;
     * nothing is deleted.
     *
     * Returns the proven candidate path, or null.
     * [candidateFor] builds the public path for a
     * display name; [candidateExists]/[candidateLength]
     * and [hashIdentical] are read by the caller for
     * the candidate this policy would pick — to keep
     * the policy pure the caller passes a probe keyed
     * by display name.
     */
    fun provenPublishedPath(
        row: RowReadBack?,
        requestedName: String,
        expectedRelativePath: String,
        sourceLength: Long,
        candidateFor: (String) -> String,
        probe: (String) -> CandidateProbe,
    ): String? {
        if (row == null || sourceLength <= 0L) return null
        val actualName = row.displayName
            ?.takeIf { it.isNotBlank() && '/' !in it }
            ?: return null
        if (row.sizeBytes != sourceLength) return null
        val rowFolder = row.relativePath
            ?.trim()?.trimEnd('/')
        if (!rowFolder.isNullOrBlank() &&
            rowFolder != expectedRelativePath.trimEnd('/')
        ) {
            return null
        }
        val dataPath = row.dataPath?.takeIf { it.isNotBlank() }
        if (dataPath != null) {
            // The row's own path: name must be the
            // requested name or MediaStore's renamed
            // variant of it, size must match on disk.
            if (!isNameVariant(requestedName, actualName)) {
                return null
            }
            val found = probe(dataPath)
            return dataPath.takeIf {
                publishProven(
                    found.exists, found.length, sourceLength,
                )
            }
        }
        // Guessed path from the ACTUAL name: hash proof
        // or nothing. A renamed row pointing at an old
        // same-size file under the requested name is
        // exactly the loss this refuses.
        val candidate = candidateFor(actualName)
        val found = probe(candidate)
        return candidate.takeIf {
            publishProven(found.exists, found.length, sourceLength) &&
                found.hashIdentical
        }
    }

    /** Filesystem probe for one candidate path. */
    data class CandidateProbe(
        val exists: Boolean,
        val length: Long,
        val hashIdentical: Boolean = false,
    )

    /**
     * True when [actual] is [requested] or MediaStore's
     * "name (n).ext" rename of it.
     */
    fun isNameVariant(requested: String, actual: String): Boolean {
        if (actual == requested) return true
        val dot = requested.lastIndexOf('.')
        val stem = if (dot > 0) requested.substring(0, dot) else requested
        val ext = if (dot > 0) requested.substring(dot) else ""
        if (!actual.startsWith("$stem (") ||
            !actual.endsWith(")$ext")
        ) {
            return false
        }
        val number = actual
            .removePrefix("$stem (")
            .removeSuffix(")$ext")
        return number.isNotEmpty() && number.all { it.isDigit() }
    }

    /**
     * The private copy may be deleted only behind a
     * hash identity proof (v4.43): the published file
     * exists, is a different path, same size AND
     * byte-identical. Same-size alone — an old file
     * the fallback guessed — never deletes anything.
     */
    fun privateCopyMayDelete(
        published: File?,
        privateFile: File,
    ): Boolean {
        if (published == null || !privateFile.isFile) return false
        if (published.absolutePath == privateFile.absolutePath) {
            return false
        }
        if (!publishProven(
                published.isFile, published.length(),
                privateFile.length(),
            )
        ) {
            return false
        }
        return try {
            published.inputStream().use {
                DuplicateSafety.sha256Hex(it)
            } == privateFile.inputStream().use {
                DuplicateSafety.sha256Hex(it)
            }
        } catch (_: Exception) {
            false
        }
    }

    // ---- Device-prefs store (never in backup export) ----

    private const val PREFS = "pending_publish"
    private const val KEY_ENTRIES = "entries_v1"

    /**
     * Entries one reconcile pass retries (v4.50):
     * a batch bound, no longer a storage cap. Every
     * recorded entry is retained past it — the old
     * takeLast(20) silently evicted the oldest
     * failures — and [overflowCount] makes the
     * retained overflow visible on the queue screen
     * until later passes reach it.
     */
    const val RECONCILE_BATCH = 20
    private const val SEP = "\t"

    private val reconciling = AtomicBoolean(false)

    private val _overflowCount = MutableStateFlow(0)

    /**
     * Retained entries beyond one reconcile batch
     * (v4.50 Enh 4): visible truth, never a silent
     * eviction. Updated on every record/read/store,
     * so it is right after the boot reconcile and
     * after any new failed publish.
     */
    val overflowCount: StateFlow<Int> =
        _overflowCount.asStateFlow()

    /** Pure overflow truth for [total] retained entries. */
    fun overflowCountFor(total: Int): Int =
        (total - RECONCILE_BATCH).coerceAtLeast(0)

    private fun publishOverflow(total: Int) {
        _overflowCount.value = overflowCountFor(total)
    }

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
                // v4.50 Enh 4: retained whole — past the
                // reconcile batch the overflow count
                // shows it, nothing is evicted silently.
                val all = kept + entry
                // Synchronous: process death right after a
                // failed publish must not lose the record.
                prefs.edit()
                    .putString(KEY_ENTRIES, encode(all))
                    .commit()
                publishOverflow(all.size)
            }
        }
    }

    fun entries(context: Context): List<Entry> {
        val decoded = runCatching {
            val prefs = context.applicationContext
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            decode(prefs.getString(KEY_ENTRIES, null))
        }.getOrDefault(emptyList())
        publishOverflow(decoded.size)
        return decoded
    }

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
                publishOverflow(entries.size)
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
        // v4.50 Enh 4: retained whole, overflow
        // included — entries past the reconcile batch
        // were never in the snapshot and survive here.
        return kept + failed.filter {
            it.privatePath !in present
        }
    }

    /**
     * Additive codec (v4.50 Enh 4): 8 fields — the
     * legacy 5 plus displayName/title/artist. The
     * name fields are sanitised (tab/newline become
     * spaces) instead of dropping the entry, so a
     * titled name can never lose the whole record;
     * identity fields keep the v4.16 rule (a
     * tab/newline there skips persistence, never
     * corrupts neighbouring entries).
     */
    internal fun encode(entries: List<Entry>): String =
        entries.filter { entry ->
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
                cleanField(entry.displayName),
                cleanField(entry.title),
                cleanField(entry.artist),
            ).joinToString(SEP)
        }

    private fun cleanField(value: String?): String =
        value.orEmpty().map { ch ->
            if (ch == '\t' || ch == '\n' || ch == '\r') {
                ' '
            } else {
                ch
            }
        }.joinToString("").trim()

    internal fun decode(raw: String?): List<Entry> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.lines().mapNotNull { line ->
            val parts = line.split(SEP)
            // Legacy 5-field rows (pre-v4.50) decode
            // with null name fields and retry under
            // the private name, exactly as before.
            if ((parts.size != 5 && parts.size != 8) ||
                parts[0].isBlank()
            ) {
                null
            } else {
                Entry(
                    privatePath = parts[0],
                    isVideo = parts[1] == "1",
                    categoryFolder = parts[2].ifBlank { null },
                    engine = parts[3],
                    atMs = parts[4].toLongOrNull() ?: 0L,
                    displayName = parts.getOrNull(5)
                        ?.ifBlank { null },
                    title = parts.getOrNull(6)
                        ?.ifBlank { null },
                    artist = parts.getOrNull(7)
                        ?.ifBlank { null },
                )
            }
        }.distinctBy { it.privatePath }
        // v4.50 Enh 4: no takeLast cap — retained
        // whole, overflow counted visibly instead of
        // the oldest failures vanishing silently.
    }

    /**
     * One bounded reconciliation pass at app start: retry
     * up to [RECONCILE_BATCH] pending publishes once,
     * oldest first, each under its saved titled
     * display name/title/artist (v4.50 Enh 4; legacy
     * rows retry unnamed as before). Entries past the
     * batch are retained for later passes and counted
     * in [overflowCount] — never evicted. Success
     * clears the entry; failure keeps it for the next
     * start; a missing private file clears only the
     * entry. Nothing is ever deleted, and the library
     * row's path never changes.
     */
    fun reconcileOnce(context: Context) {
        if (!reconciling.compareAndSet(false, true)) return
        try {
            val pending = entries(context)
                .take(RECONCILE_BATCH)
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
                            title = entry.title,
                            artist = entry.artist,
                            subfolder = entry.categoryFolder,
                            displayName = entry.displayName,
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
