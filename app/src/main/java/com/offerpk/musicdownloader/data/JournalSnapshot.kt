package com.offerpk.musicdownloader.data

import com.offerpk.musicdownloader.ai.AiVault
import java.io.File
import java.security.MessageDigest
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
    /** SHA-256 of the first 64 KiB (v3.87); blank on v1. */
    val headerHash: String = "",
)

/** Current on-disk facts for one planned entry (v3.87). */
data class JournalSnapshotFileProbe(
    val exists: Boolean,
    val sizeBytes: Long = 0L,
    val headerHash: String = "",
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

    /** Generous decode cap; a snapshot is one batch (v3.87). */
    const val MAX_ENTRIES = 20_000

    /** Header bytes hashed for silent-corruption checks. */
    const val HEADER_HASH_BYTES = 64 * 1024

    /**
     * SHA-256 of the first [HEADER_HASH_BYTES] of [file],
     * lowercase hex; blank when unreadable. Never throws,
     * never reads more than the header.
     */
    fun headerHashOf(file: File): String = try {
        // Zero-byte file has no header to prove (v3.89):
        // blank, never the empty-input digest posing as proof.
        if (!file.isFile || file.length() == 0L) {
            ""
        } else {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(8192)
                var remaining = HEADER_HASH_BYTES
                while (remaining > 0) {
                    val read = input.read(
                        buffer, 0, minOf(buffer.size, remaining),
                    )
                    if (read <= 0) break
                    digest.update(buffer, 0, read)
                    remaining -= read
                }
            }
            digest.digest().joinToString("") {
                "%02x".format(it)
            }
        }
    } catch (_: Exception) {
        ""
    }

    /** Probe current facts for [path]; missing = not exists. */
    fun probe(path: String): JournalSnapshotFileProbe {
        val file = File(path)
        if (!file.isFile) return JournalSnapshotFileProbe(false)
        return JournalSnapshotFileProbe(
            exists = true,
            sizeBytes = file.length(),
            headerHash = headerHashOf(file),
        )
    }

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
            headerHash = headerHashOf(file),
        )
    }

    /**
     * Probes at each entry's CURRENT row path (v3.89).
     * Probing the planned fromPath made a successfully
     * moved song report `changed`: its file is gone from
     * the old folder precisely because the move landed.
     * A missing row gets a not-exists probe.
     */
    fun probesFor(
        snapshot: JournalSnapshot,
        current: List<Song>,
    ): Map<Long, JournalSnapshotFileProbe> {
        val byId = current.associateBy { it.id }
        return snapshot.entries.associate { entry ->
            entry.songId to (
                byId[entry.songId]?.let { probe(it.filePath) }
                    ?: JournalSnapshotFileProbe(false)
                )
        }
    }

    /**
     * Classify planned entries against the current library.
     * Pure: identity must match, target wins, then source,
     * anything else is changed; absent row is missing.
     */
    fun classify(
        snapshot: JournalSnapshot,
        current: List<Song>,
    ): JournalSnapshotRecovery = classify(
        snapshot, current, emptyMap(),
    )

    /**
     * Classify with current file probes (v3.87): a row in
     * the planned source/target category whose file size
     * or header hash no longer matches the write-ahead
     * entry is `changed` — silent corruption/replacement
     * is reported, never quarantined or deleted. Entries
     * without a probe or without a recorded hash (v1)
     * keep the category-only verdict.
     */
    fun classify(
        snapshot: JournalSnapshot,
        current: List<Song>,
        probes: Map<Long, JournalSnapshotFileProbe>,
    ): JournalSnapshotRecovery {
        val byId = current.associateBy { it.id }
        var target = 0
        var source = 0
        var changed = 0
        var missing = 0
        for (entry in snapshot.entries) {
            val song = byId[entry.songId]
            val probe = probes[entry.songId]
            // Exists/size stand alone (v3.89): a blank-hash
            // (legacy v1) entry still reports a vanished or
            // resized file. A recorded hash with a blank
            // probe hash is unverifiable = changed, never a
            // silent pass. sizeBytes 0 + blank hash means
            // the file was already missing at plan time
            // (category-only move is legitimate), so only
            // the category verdict applies then.
            val plannedMissing = entry.sizeBytes == 0L &&
                entry.headerHash.isBlank()
            val fileChanged = probe != null &&
                !plannedMissing &&
                (!probe.exists ||
                    (entry.sizeBytes > 0L &&
                        probe.sizeBytes != entry.sizeBytes) ||
                    (entry.headerHash.isNotBlank() &&
                        probe.headerHash != entry.headerHash))
            when {
                song == null -> missing++
                song.videoId != entry.videoId -> changed++
                fileChanged -> changed++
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
                    .put("modifiedMs", entry.modifiedMs)
                    .put("headerHash", entry.headerHash),
            )
        }
        val root = JSONObject()
            .put("v", 3)
            .put("operationId", snapshot.operationId)
            .put("kind", snapshot.kind.name)
            .put("state", snapshot.state.name)
            .put("startedAtMs", snapshot.startedAtMs)
            .put("completedAtMs", snapshot.completedAtMs)
            .put("entries", entries)
        // Root checksum (v3.87 entries; v3.89 whole root):
        // a hand-edited but schema-valid snapshot must not
        // pass as recovery truth. The v3 checksum binds
        // every root field plus the entries, so flipping
        // state to COMPLETED cannot hide the banner or
        // open the 7-day cleanup path.
        root.put(
            "checksum",
            checksumOf(
                canonicalRoot(
                    3,
                    snapshot.operationId,
                    snapshot.kind.name,
                    snapshot.state.name,
                    snapshot.startedAtMs,
                    snapshot.completedAtMs,
                    entries.toString(),
                ),
            ),
        )
        return root.toString()
    }

    /** Canonical root string the v3 checksum binds. */
    internal fun canonicalRoot(
        version: Int,
        operationId: Long,
        kind: String,
        state: String,
        startedAtMs: Long,
        completedAtMs: Long,
        entriesJson: String,
    ): String = listOf(
        "v=$version",
        "operationId=$operationId",
        "kind=$kind",
        "state=$state",
        "startedAtMs=$startedAtMs",
        "completedAtMs=$completedAtMs",
        "entries=$entriesJson",
    ).joinToString("\n")

    /** SHA-256 hex of [text]; snapshot integrity only. */
    fun checksumOf(text: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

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
            val version = root.optInt("v", 0)
            if (version !in 1..3) return null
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
            if (array.length() > MAX_ENTRIES) return null
            if (version == 2) {
                val checksum = root.optString("checksum")
                if (checksum.isBlank() ||
                    checksum != checksumOf(array.toString())
                ) {
                    return null
                }
            }
            if (version == 3) {
                val checksum = root.optString("checksum")
                val expected = checksumOf(
                    canonicalRoot(
                        3,
                        root.optLong("operationId", 0L),
                        root.optString("kind"),
                        root.optString("state"),
                        root.optLong("startedAtMs", 0L),
                        root.optLong("completedAtMs", 0L),
                        array.toString(),
                    ),
                )
                if (checksum.isBlank() ||
                    checksum != expected
                ) {
                    return null
                }
            }
            // Downgrade guard (v3.89): a v1 document that
            // carries a checksum or per-entry header hashes
            // was written by a newer version and relabelled
            // to skip integrity checks — reject it. Genuine
            // legacy v1 has neither field.
            if (version == 1 &&
                root.optString("checksum").isNotBlank()
            ) {
                return null
            }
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
                if (version == 1 &&
                    obj.optString("headerHash").isNotBlank()
                ) {
                    return null
                }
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
                    headerHash = obj.optString("headerHash")
                        .also { hash ->
                            // A malformed hash is tamper/
                            // corruption, not "no hash"
                            // (v3.90): reject the snapshot.
                            require(
                                hash.isEmpty() ||
                                    hash.matches(
                                        Regex("[0-9a-f]{64}"),
                                    ),
                            )
                        },
                )
            }
            val operationId = root.optLong("operationId", 0L)
            val startedAt = root.optLong("startedAtMs", 0L)
            val completedAt = root.optLong("completedAtMs", 0L)
            if (operationId <= 0L || startedAt <= 0L ||
                completedAt < 0L ||
                (completedAt in 1 until startedAt) ||
                entries.isEmpty()
            ) {
                return null
            }
            JournalSnapshot(
                operationId = operationId,
                kind = kind,
                state = state,
                startedAtMs = startedAt,
                completedAtMs = completedAt,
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
            AiVault.read(fileFor(kind)) { raw ->
                // Kind-aware (v3.90): a valid snapshot in
                // the wrong kind's file quarantines like
                // any corrupt file instead of silently
                // rotating into .bak on the next write.
                JournalSnapshotPolicy.decode(raw)?.kind == kind
            },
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
        ) { raw ->
            JournalSnapshotPolicy.decode(raw)?.kind ==
                snapshot.kind
        }
    }

    /**
     * Boot guard (v3.90, fail-closed): blocked while
     * IN_PROGRESS, and also when a snapshot file exists
     * but cannot be trusted (corrupt main, kind
     * mismatch, unreadable) — serving an old COMPLETED
     * .bak must not let pending publishes resurrect a
     * public copy in the wrong section.
     */
    fun guardBlocked(kind: JournalSnapshotKind): Boolean {
        val file = fileFor(kind)
        val bak = java.io.File(
            file.parentFile, file.name + ".bak",
        )
        if (file.isFile) {
            // Bounded (v3.91): a huge corrupt snapshot
            // blocks the guard, it must not OOM it.
            val raw = AiVault.readBoundedText(
                file, AiVault.MAX_STORE_BYTES,
            )
            if (raw == null ||
                JournalSnapshotPolicy.decode(raw)?.kind != kind
            ) {
                return true
            }
        }
        val snapshot = read(kind)
        if (snapshot != null) {
            return snapshot.state ==
                JournalSnapshotState.IN_PROGRESS
        }
        return file.isFile || bak.isFile
    }

    /** State transition, written only when it changes. */
    fun transition(
        kind: JournalSnapshotKind,
        state: JournalSnapshotState,
        atMs: Long = System.currentTimeMillis(),
    ): Boolean {
        // Missing/corrupt is not a landed transition
        // (v3.91): callers hiding a banner on true
        // would claim a clean finish that never wrote.
        // Peek without read()'s quarantine side effect:
        // a corrupt file must stay in place so the boot
        // guard keeps blocking and the banner stays
        // truthful, instead of vanishing on acknowledge.
        val file = fileFor(kind)
        val bak = File(file.parentFile, file.name + ".bak")
        fun peek(f: File): JournalSnapshot? =
            AiVault.readBoundedText(f, AiVault.MAX_STORE_BYTES)
                ?.let { JournalSnapshotPolicy.decode(it) }
                ?.takeIf { it.kind == kind }
        val current = peek(file) ?: peek(bak) ?: return false
        if (peek(file) == null && file.isFile) return false
        // Forward-only state machine (v3.90): a replayed
        // or stale transition can never resurrect
        // IN_PROGRESS from COMPLETED/ACKNOWLEDGED.
        val allowed = when (current.state) {
            JournalSnapshotState.IN_PROGRESS -> true
            JournalSnapshotState.COMPLETED ->
                state != JournalSnapshotState.IN_PROGRESS
            JournalSnapshotState.ACKNOWLEDGED ->
                state == JournalSnapshotState.ACKNOWLEDGED
        }
        if (!allowed) return false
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

    /**
     * Remove snapshot metadata only; never audio/rows.
     * Always attempts main + bak (v3.91): a bak-only
     * snapshot used to survive clear and resurrect on
     * the next read. True only when both are gone.
     */
    fun clear(kind: JournalSnapshotKind): Boolean =
        AiVault.delete(fileFor(kind))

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
        return clear(kind)
    }
}
