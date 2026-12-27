package com.offerpk.musicdownloader.diagnostics

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Persistent diagnostics error history (v2.46).
 *
 * Before this, Diagnostics only saw the download queue's in-memory
 * failures, so every error vanished when the process died — exactly
 * when a support report is most needed. Now each failed download is
 * recorded on-device so the history survives restarts.
 *
 * Privacy rules, enforced in [ErrorHistoryLogic] before anything is
 * stored (not just before display):
 * - owner is whitelisted, message/details go through
 *   [DiagnosticsReport.sanitize], so links, titles in paths, file
 *   paths, emails, tokens and long digit runs never reach storage;
 * - decoding re-sanitizes every field, so even a tampered or legacy
 *   stored value cannot surface private text;
 * - storage is a private on-device preferences file that is not part
 *   of backup export, capped at [ErrorHistoryLogic.MAX_ENTRIES]
 *   entries and [ErrorHistoryLogic.RETENTION_MS] of age;
 * - the user can wipe it from the Diagnostics screen at any time.
 */
data class ErrorHistoryEntry(
    val timestampMs: Long,
    val owner: String,
    val message: String,
    val details: String? = null,
    val count: Int = 1,
)

/** Pure history rules — no Android, so unit tests cover them fully. */
object ErrorHistoryLogic {

    const val MAX_ENTRIES = 20
    const val RESERVED_PER_OWNER = 2
    const val MAX_COUNT = 999
    const val RETENTION_MS = 30L * 24 * 60 * 60 * 1000

    /**
     * Scrub one raw error into a storable entry, or null when nothing
     * meaningful survives scrubbing. A future timestamp (clock change)
     * is clamped to now so the entry cannot outlive retention.
     */
    fun sanitizeEntry(
        timestampMs: Long,
        owner: String,
        message: String,
        details: String?,
        count: Int = 1,
        nowMs: Long,
    ): ErrorHistoryEntry? {
        val cleanMessage = DiagnosticsReport.sanitize(message)
        val cleanDetails = details
            ?.let { DiagnosticsReport.sanitize(it) }
            ?.ifBlank { null }
        if (cleanMessage.isBlank() && cleanDetails == null) return null
        return ErrorHistoryEntry(
            timestampMs = timestampMs.coerceIn(0L, nowMs.coerceAtLeast(0L)),
            owner = DiagnosticsReport.safeOwner(owner),
            message = cleanMessage,
            details = cleanDetails,
            count = count.coerceIn(1, MAX_COUNT),
        )
    }

    /**
     * Newest-first, expired dropped, capped. Entries that are the
     * same error (owner + message + details) merge into one whose
     * count sums the repeats and whose time is the latest — an
     * auto-retry loop must not flood the history with copies.
     */
    fun prune(
        entries: List<ErrorHistoryEntry>,
        nowMs: Long,
    ): List<ErrorHistoryEntry> {
        val cutoff = nowMs - RETENTION_MS
        val merged = LinkedHashMap<String, ErrorHistoryEntry>()
        entries
            .mapNotNull {
                sanitizeEntry(
                    it.timestampMs, it.owner, it.message, it.details,
                    it.count, nowMs,
                )
            }
            .filter { it.timestampMs >= cutoff }
            .sortedByDescending { it.timestampMs }
            .forEach { entry ->
                val key = "${entry.owner}|${entry.message}|${entry.details}"
                val existing = merged[key]
                merged[key] = if (existing == null) {
                    entry
                } else {
                    existing.copy(
                        count = (existing.count + entry.count)
                            .coerceAtMost(MAX_COUNT),
                    )
                }
            }
        // Owner isolation (v3.90): reserve the newest
        // entries of every owner present before filling
        // the rest by recency, so one noisy owner (say
        // 20 distinct download errors) cannot evict the
        // backup/podcast evidence a support report needs.
        val all = merged.values.toList()
        val reserved = all.groupBy { it.owner }.values
            .flatMap { it.take(RESERVED_PER_OWNER) }
        val chosen = (reserved + all).distinct()
            .take(MAX_ENTRIES)
        return chosen.sortedByDescending { it.timestampMs }
    }

    /** Record one new failure at the front of [existing]. */
    fun add(
        existing: List<ErrorHistoryEntry>,
        owner: String,
        message: String,
        details: String?,
        nowMs: Long,
    ): List<ErrorHistoryEntry> {
        val entry = sanitizeEntry(nowMs, owner, message, details, 1, nowMs)
            ?: return prune(existing, nowMs)
        return prune(listOf(entry) + existing, nowMs)
    }

    /**
     * One entry per line, tab-separated:
     * timestamp, count, owner, message, details. Sanitized text has
     * no tabs or newlines (whitespace is collapsed), so the format
     * needs no escaping.
     */
    fun encode(entries: List<ErrorHistoryEntry>): String =
        entries.joinToString("\n") { entry ->
            listOf(
                entry.timestampMs.toString(),
                entry.count.toString(),
                entry.owner,
                entry.message,
                entry.details.orEmpty(),
            ).joinToString("\t")
        }

    /**
     * Defensive decode: malformed lines are dropped, every field is
     * re-sanitized, expired entries go, and the cap is re-applied —
     * whatever is in storage, only safe entries come back.
     */
    fun decode(text: String?, nowMs: Long): List<ErrorHistoryEntry> {
        if (text.isNullOrBlank()) return emptyList()
        val parsed = text.lineSequence().mapNotNull { line ->
            val parts = line.split("\t", limit = 5)
            if (parts.size < 4) return@mapNotNull null
            val timestamp = parts[0].toLongOrNull()
                ?: return@mapNotNull null
            val count = parts[1].toIntOrNull() ?: 1
            sanitizeEntry(
                timestampMs = timestamp,
                owner = parts[2],
                message = parts[3],
                details = parts.getOrNull(4)?.ifBlank { null },
                count = count,
                nowMs = nowMs,
            )
        }.toList()
        return prune(parsed, nowMs)
    }
}

/**
 * On-device storage for the history. Every operation re-reads the
 * stored value, applies [ErrorHistoryLogic], writes back and
 * publishes to [entries], so the Diagnostics screen updates live
 * and a stale in-memory copy can never overwrite newer entries.
 * Callers record from a background thread; the write is a small
 * synchronous commit so a process death right after a failure does
 * not lose the entry.
 */
object ErrorHistoryStore {

    private const val PREFS_NAME = "diagnostics-error-history"
    private const val KEY_ENTRIES = "entries_v1"

    private val lock = Any()
    private val _entries =
        MutableStateFlow<List<ErrorHistoryEntry>>(emptyList())

    /** Newest-first history, for the Diagnostics screen. */
    val entries: StateFlow<List<ErrorHistoryEntry>> =
        _entries.asStateFlow()

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(
            PREFS_NAME,
            Context.MODE_PRIVATE,
        )

    /** Load (and prune) the stored history. Safe to call repeatedly. */
    fun load(context: Context): List<ErrorHistoryEntry> =
        synchronized(lock) {
            val now = System.currentTimeMillis()
            val loaded = ErrorHistoryLogic.decode(
                prefs(context).getString(KEY_ENTRIES, null),
                now,
            )
            // Persist the pruned form so expired or unsafe legacy
            // text is removed from storage, not just hidden.
            prefs(context).edit()
                .putString(KEY_ENTRIES, ErrorHistoryLogic.encode(loaded))
                .apply()
            _entries.value = loaded
            loaded
        }

    /** Record one failed download. Scrubbing happens before storage. */
    fun record(
        context: Context,
        owner: String,
        message: String,
        details: String?,
    ): List<ErrorHistoryEntry> = synchronized(lock) {
        val now = System.currentTimeMillis()
        val current = ErrorHistoryLogic.decode(
            prefs(context).getString(KEY_ENTRIES, null),
            now,
        )
        val updated = ErrorHistoryLogic.add(
            current, owner, message, details, now,
        )
        prefs(context).edit()
            .putString(KEY_ENTRIES, ErrorHistoryLogic.encode(updated))
            .commit()
        _entries.value = updated
        updated
    }

    /** Wipe the whole history from storage and from the screen. */
    fun clear(context: Context) {
        synchronized(lock) {
            prefs(context).edit().remove(KEY_ENTRIES).commit()
            _entries.value = emptyList()
        }
    }
}
