package com.offerpk.musicdownloader.data

import com.offerpk.musicdownloader.ai.AiVault
import org.json.JSONObject
import java.io.File

/**
 * Restore undo journal + in-progress marker on disk (v3.85).
 *
 * Until now the undo journal lived as one big string in
 * SharedPreferences. A large restore (many songs, lyrics,
 * settings) makes that string huge, prefs are rewritten whole
 * on every settings change, and a torn write could leave a
 * journal that looks present but cannot be decoded — the UI
 * offered Undo from a non-blank string and then found nothing.
 *
 * The journal now lives in its own file under
 * `noBackupFilesDir/backup/` (phone-only: never in a backup
 * document, never in Android cloud backup), written through
 * [AiVault] exactly like the AI stores: fsynced unique-temp
 * rename, last-good `.bak` rotation, corrupt main quarantined
 * aside (never deleted) with the `.bak` served instead.
 *
 * Migration: the first read that finds no journal file but a
 * legacy pref string decodes it, writes the file, and only
 * after that write lands clears the pref. A corrupt legacy
 * string (or corrupt file with no valid `.bak`) decodes to
 * null — Undo is simply not offered; nothing is applied from
 * a document we cannot read, and the unreadable bytes are
 * kept (quarantine / untouched pref), never wiped.
 *
 * In-progress marker: [BackupManager.importJson] persists a
 * small marker before it touches anything and clears it only
 * after the new journal is safely written. If the app dies
 * mid-restore the marker survives, so the Backup section can
 * say plainly that a restore was interrupted. The marker
 * never triggers an automatic rollback or delete — what the
 * partial restore already merged stays merged (the merge is
 * add-only), and the user decides what to do next.
 */
class RestoreJournalStore(
    private val dir: File,
    /** Legacy pref journal (pre-v3.85), read for migration. */
    private val legacyRead: () -> String = { "" },
    /** Clears the legacy pref; called only after the file lands. */
    private val legacyClear: () -> Unit = {},
) {

    /** A restore that started but never reported completion. */
    data class InProgress(
        /** Epoch ms the restore started; 0 when unreadable. */
        val startedAtMs: Long,
        /** Songs the backup carried; null when unreadable. */
        val songsTotal: Int?,
    )

    /** Journal + marker in one read, for the Backup section. */
    data class State(
        val journal: RestoreUndoJournal?,
        val inProgress: InProgress?,
        /** Write-ahead restore snapshot (v3.86), if any. */
        val snapshot: JournalSnapshot? = null,
    ) {
        /** Undo may be offered only for a journal that decodes. */
        val undoAvailable: Boolean get() = journal != null
    }

    private val journalFile: File
        get() = File(dir, JOURNAL_FILE_NAME)

    private val markerFile: File
        get() = File(dir, MARKER_FILE_NAME)

    fun state(): State = State(
        readJournal(), inProgress(), restoreSnapshot(),
    )

    /** Snapshot files share this store's no-backup folder. */
    val snapshotStore: JournalSnapshotStore by lazy {
        JournalSnapshotStore(dir)
    }

    fun restoreSnapshot(): JournalSnapshot? =
        snapshotStore.read(JournalSnapshotKind.RESTORE)

    /**
     * Write-ahead snapshot (v3.86): planned category-lift
     * entries land before restore mutates anything. False
     * means the record did not land and the caller must
     * not start mutating.
     */
    fun writeRestoreSnapshot(
        entries: List<JournalSnapshotEntry>,
        startedAtMs: Long,
    ): Boolean {
        // Overwrite guard (v3.89), same as category-move:
        // an unacknowledged interrupted restore snapshot is
        // evidence; a new restore refuses to replace it
        // until the user dismisses the banner. Completed /
        // acknowledged snapshots may be replaced.
        val existing = restoreSnapshot()
        if (existing != null &&
            existing.state ==
            JournalSnapshotState.IN_PROGRESS &&
            existing.operationId != startedAtMs
        ) {
            return false
        }
        // No category lift planned (v3.91): an empty
        // snapshot is undecodable by design, so writing
        // one made same-category / settings-only /
        // missing-songs restores fail before starting.
        // Nothing will move, so there is nothing for a
        // write-ahead record to account for; the
        // in-progress marker still lands separately.
        if (entries.isEmpty()) return true
        return snapshotStore.write(
        JournalSnapshot(
            operationId = startedAtMs,
            kind = JournalSnapshotKind.RESTORE,
            state = JournalSnapshotState.IN_PROGRESS,
            startedAtMs = startedAtMs,
            completedAtMs = 0L,
            entries = entries,
            ),
        )
    }

    fun completeRestoreSnapshot(): Boolean =
        snapshotStore.complete(JournalSnapshotKind.RESTORE)

    fun acknowledgeRestoreSnapshot(): Boolean =
        snapshotStore.acknowledge(JournalSnapshotKind.RESTORE)

    /** Boot cleanup of old completed snapshot metadata. */
    fun cleanupOldSnapshots(
        nowMs: Long = System.currentTimeMillis(),
    ) {
        snapshotStore.cleanupOld(
            JournalSnapshotKind.RESTORE, nowMs,
        )
        snapshotStore.cleanupOld(
            JournalSnapshotKind.CATEGORY_MOVE, nowMs,
        )
    }

    /**
     * The persisted undo journal, or null when there is none
     * or it cannot be decoded. Migrates the legacy pref
     * string into the file on first successful read.
     */
    fun readJournal(): RestoreUndoJournal? {
        val fromFile = AiVault.read(journalFile) { text ->
            RestoreUndoJournalCodec.decode(text) != null
        }?.let { RestoreUndoJournalCodec.decode(it) }
        if (fromFile != null) return fromFile
        // No (valid) file yet: try the legacy pref string.
        val legacy = runCatching { legacyRead() }.getOrDefault("")
        if (legacy.isBlank()) return null
        val migrated = RestoreUndoJournalCodec.decode(legacy)
            ?: return null // corrupt: no undo offer, bytes kept
        if (writeJournalFile(migrated)) {
            // Pref is cleared only after the file has landed.
            runCatching { legacyClear() }
        }
        return migrated
    }

    /**
     * Replace the journal after a restore. A null/empty
     * journal clears it (every import replaces the previous
     * journal, v3.75). Returns false when the file write
     * failed; the legacy pref is then left untouched so a
     * later read can still migrate/retry.
     */
    fun writeJournal(journal: RestoreUndoJournal?): Boolean {
        if (journal == null || journal.isEmpty) {
            // Clear truth (v3.91): a failed clear must
            // not report a landed journal replacement.
            return clearJournal()
        }
        if (!writeJournalFile(journal)) return false
        runCatching { legacyClear() }
        return true
    }

    /**
     * Undo done (or nothing to undo): journal file + pref
     * go. True only when file (main + bak, v3.91) and
     * legacy pref are really gone.
     */
    fun clearJournal(): Boolean {
        val fileGone = AiVault.delete(journalFile)
        var prefGone = true
        if (runCatching { legacyRead() }
                .getOrDefault("").isNotBlank()
        ) {
            prefGone = runCatching {
                legacyClear()
                legacyRead().isBlank()
            }.getOrDefault(false)
        }
        return fileGone && prefGone
    }

    private fun writeJournalFile(
        journal: RestoreUndoJournal,
    ): Boolean {
        val text = RestoreUndoJournalCodec.encode(journal)
        // Persist-on-change (v3.86): identical journal is
        // not rewritten.
        val existing = AiVault.read(journalFile) {
            RestoreUndoJournalCodec.decode(it) != null
        }
        if (existing == text) return true
        return AiVault.write(journalFile, text) {
            RestoreUndoJournalCodec.decode(it) != null
        }
    }

    /**
     * Persist the in-progress marker before a restore mutates
     * anything. Atomic through [AiVault]; a failed write
     * returns false and the restore still proceeds (the
     * marker is a truth-telling aid, not a gate).
     */
    fun markInProgress(startedAtMs: Long, songsTotal: Int): Boolean {
        val text = JSONObject()
            .put("v", 1)
            .put("startedAtMs", startedAtMs)
            .put("songsTotal", songsTotal)
            .toString()
        // Persist-on-change (v3.86): same marker, no rewrite.
        val existing = AiVault.readBoundedText(
            markerFile, MAX_MARKER_BYTES,
        )
        if (existing == text) return true
        return AiVault.write(markerFile, text) {
            parseMarker(it) != null
        }
    }

    /** Restore finished and journal written: marker goes. */
    fun clearInProgress() {
        AiVault.delete(markerFile)
    }

    /**
     * The surviving marker, or null when no restore is
     * outstanding. A marker file that exists but cannot be
     * parsed still counts — a restore was interrupted even
     * if its details are lost; the file is left in place
     * until the user dismisses it or a restore completes.
     */
    fun inProgress(): InProgress? {
        val file = markerFile
        if (!file.isFile) return null
        val text = AiVault.readBoundedText(
            file, MAX_MARKER_BYTES,
        )
        return text?.let { parseMarker(it) }
            ?: InProgress(startedAtMs = 0L, songsTotal = null)
    }

    // ---- Interrupted export marker (v3.89) ----
    // Manual backup export wrote straight to the picked
    // SAF stream with only an in-memory busy flag: process
    // death mid-write left a partial file and no trace.
    // The marker records only that an export started and
    // whether it was encrypted — never the URI, filename,
    // password, key or any taste/library content.

    enum class ExportKind { PLAIN, ENCRYPTED }

    data class ExportInProgress(
        val startedAtMs: Long,
        val kind: ExportKind,
        val operationId: Long = startedAtMs,
    )

    private val exportMarkerFile: File
        get() = File(dir, EXPORT_MARKER_FILE_NAME)

    fun markExportInProgress(
        kind: ExportKind,
        startedAtMs: Long,
    ): Boolean {
        val text = JSONObject()
            .put("v", 2)
            .put("startedAtMs", startedAtMs)
            .put("operationId", startedAtMs)
            .put("kind", kind.name)
            .toString()
        val existing = AiVault.readBoundedText(
            exportMarkerFile, MAX_MARKER_BYTES,
        )
        if (existing == text) return true
        return AiVault.write(exportMarkerFile, text) {
            parseExportMarker(it) != null
        }
    }

    fun clearExportInProgress(operationId: Long? = null) {
        // Operation-scoped clear (v3.90): a late clear
        // from a finished export must not erase a newer
        // export's marker. Null = user dismiss, clears.
        if (operationId != null &&
            exportInProgress()?.operationId != operationId
        ) {
            return
        }
        AiVault.delete(exportMarkerFile)
    }

    /**
     * Surviving export marker, or null. An unparseable
     * marker still counts (details lost, interruption
     * real), exactly like the restore marker.
     */
    fun exportInProgress(): ExportInProgress? {
        val file = exportMarkerFile
        if (!file.isFile) return null
        val text = AiVault.readBoundedText(
            file, MAX_MARKER_BYTES,
        )
        return text?.let { parseExportMarker(it) }
            ?: ExportInProgress(0L, ExportKind.ENCRYPTED)
    }

    private fun parseExportMarker(
        text: String,
    ): ExportInProgress? = try {
        val root = JSONObject(text)
        if (root.optInt("v", 0) !in 1..2) {
            null
        } else {
            val started = root.optLong("startedAtMs", 0L)
            ExportInProgress(
                startedAtMs = started,
                // Unknown kind never assumes PLAIN (v3.90):
                // retry asks for a password instead of
                // silently writing a plain backup.
                kind = ExportKind.entries.firstOrNull {
                    it.name == root.optString("kind")
                } ?: ExportKind.ENCRYPTED,
                operationId = root.optLong(
                    "operationId", started,
                ),
            )
        }
    } catch (e: Exception) {
        null
    }

    /**
     * True while either journal snapshot is IN_PROGRESS
     * (v3.89 boot guard): pending public publishes must
     * not re-index a category folder an interrupted
     * move/restore may have half-changed.
     */
    fun anySnapshotInProgress(): Boolean =
        inProgress() != null ||
            JournalSnapshotKind.entries.any { kind ->
                snapshotStore.guardBlocked(kind)
            }

    private fun parseMarker(text: String): InProgress? = try {
        val root = JSONObject(text)
        if (root.optInt("v", 0) != 1) {
            null
        } else {
            InProgress(
                startedAtMs = root.optLong("startedAtMs", 0L),
                songsTotal = root.optInt("songsTotal", -1)
                    .takeIf { it >= 0 },
            )
        }
    } catch (e: Exception) {
        null
    }

    companion object {
        const val JOURNAL_FILE_NAME = "restore-undo-journal.json"
        const val MARKER_FILE_NAME = "restore-in-progress.json"
        const val EXPORT_MARKER_FILE_NAME =
            "export-in-progress.json"
        // Markers are tiny JSON (v3.91): reads are
        // bounded so a corrupt huge marker cannot OOM.
        const val MAX_MARKER_BYTES = 64L * 1024L
    }
}

/**
 * One category move during restore / undo-restore (v3.85).
 *
 * When a [hook] is wired it owns the whole move — audio file
 * into the target section folder plus the database label/path
 * update — and must return true only when the track really
 * is in [toCategory] afterwards; on false (or a throw) it
 * must leave the track exactly as it was. The result is then
 * verified against [verifyCategory] (the label now on the
 * phone), so a hook that claims success without landing the
 * label still counts as a failure: the category label is
 * never reported as moved when it was not.
 *
 * With no hook, [fallbackSetCategory] runs — the pre-v3.85
 * label-only behaviour, unchanged.
 */
suspend fun applyCategoryMove(
    hook: (suspend (
        songId: Long,
        fromCategory: String,
        toCategory: String,
    ) -> Boolean)?,
    songId: Long,
    fromCategory: String,
    toCategory: String,
    fallbackSetCategory: suspend () -> Unit,
    verifyCategory: suspend () -> String?,
): Boolean {
    if (hook == null) {
        fallbackSetCategory()
        return true
    }
    val moved = try {
        hook(songId, fromCategory, toCategory)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }
    if (!moved) return false
    return verifyCategory() == toCategory
}
