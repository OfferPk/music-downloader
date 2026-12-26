package com.offerpk.musicdownloader.data

import com.offerpk.musicdownloader.ai.AiVault
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * Write-ahead journal snapshot (v3.86).
 *
 * Before a restore or a category-move batch touches a file
 * or a database row, the planned entries land in an atomic
 * phone-only snapshot under `noBackupFilesDir/backup/`.
 * If the app dies mid-operation the snapshot survives and
 * boot/UI recovery can classify each planned entry exactly
 * (already target / still source / changed / missing)
 * instead of only saying "something was interrupted".
 *
 * Privacy: entries carry identity + category + path +
 * size/mtime only. No title, artist, lyrics, settings
 * values, Gemini key or taste ever enter a snapshot, and
 * the file is never in a backup document or cloud backup.
 * Recovery is classification only: no automatic rollback,
 * category change or delete ever runs from a snapshot.
 */
enum class JournalSnapshotKind { RESTORE, CATEGORY_MOVE }

enum class JournalSnapshotState {
    IN_PROGRESS, COMPLETED, ACKNOWLEDGED,
}

data class JournalSnapshotEntry(
    val songId: Long,
    val videoId: String,
    val fromCategory: ContentCategory,
    val toCategory: ContentCategory,
    val fromPath: String,
    val destFolder: String,
    val sizeBytes: Long,
    val modifiedMs: Long,
)

data class JournalSnapshot(
    val operationId: Long,
    val kind: JournalSnapshotKind,
    val state: JournalSnapshotState,
    val startedAtMs: Long,
    val completedAtMs: Long,
    val entries: List<JournalSnapshotEntry>,
) {
    val total: Int get() = entries.size
}

/** Exact recovery classification counts; total = entries. */
data class JournalSnapshotRecovery(
    val alreadyTarget: Int = 0,
    val stillSource: Int = 0,
    val changed: Int = 0,
    val missing: Int = 0,
) {
    val total: Int
        get() = alreadyTarget + stillSource + changed + missing
}

object JournalSnapshotPolicy {

    /** Completed/acknowledged metadata cleanup age. */
    const val CLEANUP_AGE_MS = 7L * 24 * 60 * 60 * 1000

    fun entryFor(
        song: Song,
        from: ContentCategory,
        to: ContentCategory,
    ): JournalSnapshotEntry {
        val file = File(song.filePath)
        return JournalSnapshotEntry(
            songId = song.id,
            videoId = song.videoId,
            fromCategory = from,
            toCategory = to,
            fromPath = song.filePath,
            destFolder = to.folder,
            sizeBytes = if (file.isFile) file.length() else 0L,
            modifiedMs = if (file.isFile) {
                file.lastModified()
            } else {
                0L
            },
        )
    }

    /**
     * Classify planned entries against the current library.
     * Pure: identity must match, target wins, then source,
     * anything else is changed; absent row is missing.
     */
    fun classify(
        snapshot: JournalSnapshot,
        current: List<Song>,
    ): JournalSnapshotRecovery {
        val byId = current.associateBy { it.id }
        var target = 0
        var source = 0
        var changed = 0
        var missing = 0
        for (entry in snapshot.entries) {
            val song = byId[entry.songId]
            when {
                song == null -> missing++
                song.videoId != entry.videoId -> changed++
                ContentCategory.parseStrict(song.category) ==
                    entry.toCategory -> target++
                ContentCategory.parseStrict(song.category) ==
                    entry.fromCategory -> source++
                else -> changed++
            }
        }
        return JournalSnapshotRecovery(
            alreadyTarget = target,
            stillSource = source,
            changed = changed,
            missing = missing,
        )
    }

    /**
     * Only completed/acknowledged snapshot metadata older
     * than 7 days may be cleaned. In-progress and corrupt
     * snapshots are never age-deleted; audio, library rows
     * and undo journals are never cleanup targets.
     */
    fun shouldCleanup(
        snapshot: JournalSnapshot?,
        nowMs: Long,
    ): Boolean {
        if (snapshot == null) return false
        if (snapshot.state ==
            JournalSnapshotState.IN_PROGRESS
        ) {
            return false
        }
        val doneAt = snapshot.completedAtMs
            .takeIf { it > 0L } ?: return false
        return nowMs - doneAt > CLEANUP_AGE_MS
    }

    fun encode(snapshot: JournalSnapshot): String {
        val entries = JSONArray()
        snapshot.entries.forEach { entry ->
            entries.put(
                JSONObject()
                    .put("songId", entry.songId)
                    .put("videoId", entry.videoId)
                    .put("from", entry.fromCategory.name)
                    .put("to", entry.toCategory.name)
                    .put("fromPath", entry.fromPath)
                    .put("destFolder", entry.destFolder)
                    .put("sizeBytes", entry.sizeBytes)
                    .put("modifiedMs", entry.modifiedMs),
            )
        }
        return JSONObject()
            .put("v", 1)
            .put("operationId", snapshot.operationId)
            .put("kind", snapshot.kind.name)
            .put("state", snapshot.state.name)
            .put("startedAtMs", snapshot.startedAtMs)
            .put("completedAtMs", snapshot.completedAtMs)
            .put("entries", entries)
            .toString()
    }

    /**
     * Strict decode: wrong version, unknown kind/state/
     * category, blank identity, duplicate song id,
     * from == to or negative size all decode to null so a
     * hand-edited/corrupt snapshot is quarantined by
     * [AiVault] and never used for recovery.
     */
    fun decode(raw: String?): JournalSnapshot? {
        if (raw.isNullOrBlank()) return null
        return try {
            val root = JSONObject(raw)
            if (root.optInt("v", 0) != 1) return null
            val kind = JournalSnapshotKind.entries
                .firstOrNull {
                    it.name == root.optString("kind")
                } ?: return null
            val state = JournalSnapshotState.entries
                .firstOrNull {
                    it.name == root.optString("state")
                } ?: return null
            val array = root.optJSONArray("entries")
                ?: return null
            val entries = mutableListOf<JournalSnapshotEntry>()
            val seen = mutableSetOf<Long>()
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: return null
                val songId = obj.optLong("songId", 0L)
                val videoId = obj.optString("videoId")
                val from = ContentCategory.parseStrict(
                    obj.optString("from"),
                ) ?: return null
                val to = ContentCategory.parseStrict(
                    obj.optString("to"),
                ) ?: return null
                val size = obj.optLong("sizeBytes", -1L)
                val modified = obj.optLong("modifiedMs", -1L)
                if (songId <= 0L || videoId.isBlank() ||
                    from == to || size < 0L || modified < 0L ||
                    !seen.add(songId)
                ) {
                    return null
                }
                entries += JournalSnapshotEntry(
                    songId = songId,
                    videoId = videoId,
                    fromCategory = from,
                    toCategory = to,
                    fromPath = obj.optString("fromPath"),
                    destFolder = obj.optString("destFolder")
                        .ifBlank { to.folder },
                    sizeBytes = size,
                    modifiedMs = modified,
                )
            }
            JournalSnapshot(
                operationId = root.optLong("operationId", 0L),
                kind = kind,
                state = state,
                startedAtMs = root.optLong("startedAtMs", 0L),
                completedAtMs = root.optLong(
                    "completedAtMs", 0L,
                ),
                entries = entries,
            )
        } catch (_: Exception) {
            null
        }
    }

    fun isValid(raw: String): Boolean = decode(raw) != null
}

/**
 * Atomic snapshot files, one per kind, in the same
 * no-backup folder as the restore journal. Writes go
 * through [AiVault] (fsynced temp rename, last-good bak,
 * corrupt quarantine — never deleted).
 */
class JournalSnapshotStore(private val dir: File) {

    private fun fileFor(kind: JournalSnapshotKind): File =
        File(
            dir,
            when (kind) {
                JournalSnapshotKind.RESTORE ->
                    "restore.snapshot.json"
                JournalSnapshotKind.CATEGORY_MOVE ->
                    "category-move.snapshot.json"
            },
        )

    fun read(kind: JournalSnapshotKind): JournalSnapshot? =
        JournalSnapshotPolicy.decode(
            AiVault.read(
                fileFor(kind),
                JournalSnapshotPolicy::isValid,
            ),
        )?.takeIf { it.kind == kind }

    /**
     * Persist [snapshot]; an identical existing snapshot is
     * not rewritten (persist-on-change). False = the
     * write-ahead record did not land.
     */
    fun write(snapshot: JournalSnapshot): Boolean {
        if (read(snapshot.kind) == snapshot) return true
        return AiVault.write(
            fileFor(snapshot.kind),
            JournalSnapshotPolicy.encode(snapshot),
            JournalSnapshotPolicy::isValid,
        )
    }

    /** State transition, written only when it changes. */
    fun transition(
        kind: JournalSnapshotKind,
        state: JournalSnapshotState,
        atMs: Long = System.currentTimeMillis(),
    ): Boolean {
        val current = read(kind) ?: return true
        val next = current.copy(
            state = state,
            completedAtMs = if (
                state == JournalSnapshotState.IN_PROGRESS
            ) {
                current.completedAtMs
            } else if (current.completedAtMs > 0L) {
                current.completedAtMs
            } else {
                atMs
            },
        )
        if (next == current) return true
        return write(next)
    }

    fun complete(
        kind: JournalSnapshotKind,
        atMs: Long = System.currentTimeMillis(),
    ): Boolean = transition(
        kind, JournalSnapshotState.COMPLETED, atMs,
    )

    fun acknowledge(
        kind: JournalSnapshotKind,
        atMs: Long = System.currentTimeMillis(),
    ): Boolean = transition(
        kind, JournalSnapshotState.ACKNOWLEDGED, atMs,
    )

    /** Remove snapshot metadata only; never audio/rows. */
    fun clear(kind: JournalSnapshotKind) {
        val file = fileFor(kind)
        if (file.isFile) AiVault.delete(file)
    }

    /**
     * Boot cleanup: only completed/acknowledged metadata
     * older than 7 days. Returns true when removed.
     */
    fun cleanupOld(
        kind: JournalSnapshotKind,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (!JournalSnapshotPolicy.shouldCleanup(
                read(kind), nowMs,
            )
        ) {
            return false
        }
        clear(kind)
        return true
    }
}
