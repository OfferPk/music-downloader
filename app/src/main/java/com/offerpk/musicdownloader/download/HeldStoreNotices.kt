package com.offerpk.musicdownloader.download

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Dismissible held-store notices (v4.37), shown on
 * the queue screen like the failed-dropped notice:
 *
 * - Corrupt pending/held lines: lines that could not
 *   decode (unknown owner/category, blank url) used
 *   to vanish at the next encode with no word. They
 *   are counted once per distinct line — deduped by
 *   content key in [DownloadQueueUx.mergeCorruptNotice],
 *   so decoding the same saved text at every load or
 *   refresh never double-counts — and the count
 *   persists until the user dismisses it. Valid
 *   lines are never dropped by this counting; it
 *   only reads.
 * - Held-cap refusals: asks refused because the held
 *   store is full (see [DownloadQueueUx.MAX_HELD]).
 *   Counted cumulatively until dismissed, so a
 *   refused share/playlist remainder is visible with
 *   its count even if its toast was missed.
 *
 * Phone-local UI truth in its own prefs file, like
 * PendingPublish: counts and truncated line hashes
 * only — never a link, never backed up (sharedpref
 * is excluded from cloud/full backup), never in the
 * app backup export.
 */
object HeldStoreNotices {

    private const val PREFS = "held_store_notices"
    private const val KEY_CORRUPT_COUNT = "corrupt_count"
    private const val KEY_CORRUPT_SEEN = "corrupt_seen_keys"
    private const val KEY_REFUSED_COUNT = "held_refused_count"

    @Volatile
    private var appContext: Context? = null
    private val lock = Any()
    private var corrupt = DownloadQueueUx.CorruptNotice()

    private val _corruptLineCount = MutableStateFlow(0)

    /** Corrupt pending/held lines since last dismiss. */
    val corruptLineCount: StateFlow<Int> =
        _corruptLineCount.asStateFlow()

    private val _heldRefusedCount = MutableStateFlow(0)

    /** Held asks refused (store full) since dismiss. */
    val heldRefusedCount: StateFlow<Int> =
        _heldRefusedCount.asStateFlow()

    /**
     * Load persisted counts. Called once from the
     * download engine's init, before any held save
     * can rewrite the store; a second call keeps the
     * live state instead of recounting.
     */
    fun init(context: Context) {
        synchronized(lock) {
            if (appContext != null) return
            val ctx = context.applicationContext
            appContext = ctx
            val prefs = ctx.getSharedPreferences(
                PREFS, Context.MODE_PRIVATE,
            )
            corrupt = DownloadQueueUx.CorruptNotice(
                count = prefs.getInt(KEY_CORRUPT_COUNT, 0)
                    .coerceAtLeast(0),
                seenKeys = prefs.getString(
                    KEY_CORRUPT_SEEN, "",
                ).orEmpty()
                    .split("\n")
                    .filter { it.isNotBlank() },
            )
            _corruptLineCount.value = corrupt.count
            _heldRefusedCount.value = prefs.getInt(
                KEY_REFUSED_COUNT, 0,
            ).coerceAtLeast(0)
        }
    }

    /**
     * Count corrupt lines found in a saved pending or
     * held text. Safe to call on every decode: lines
     * already counted (same content key) never raise
     * the count again, even across restarts/dismiss.
     */
    fun recordCorruptLines(lines: List<String>) {
        if (lines.isEmpty()) return
        synchronized(lock) {
            val merged = DownloadQueueUx
                .mergeCorruptNotice(corrupt, lines)
            if (merged == corrupt) return
            corrupt = merged
            _corruptLineCount.value = merged.count
            persistLocked()
        }
    }

    /** Count [refused] held asks the full store turned away. */
    fun recordHeldRefused(refused: Int) {
        if (refused <= 0) return
        synchronized(lock) {
            _heldRefusedCount.value += refused
            persistLocked()
        }
    }

    /**
     * User saw the corrupt-line notice. The count
     * clears; the seen keys stay, so the same lines
     * still in the store do not recount — only a new
     * corrupt line raises a fresh notice.
     */
    fun dismissCorruptNotice() {
        synchronized(lock) {
            corrupt = corrupt.copy(count = 0)
            _corruptLineCount.value = 0
            persistLocked()
        }
    }

    /** User saw the held-full refusal notice. */
    fun dismissHeldRefusedNotice() {
        synchronized(lock) {
            _heldRefusedCount.value = 0
            persistLocked()
        }
    }

    /** Caller holds [lock]. commit(): counts are tiny. */
    private fun persistLocked() {
        val ctx = appContext ?: return
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_CORRUPT_COUNT, corrupt.count)
            .putString(
                KEY_CORRUPT_SEEN,
                corrupt.seenKeys.joinToString("\n"),
            )
            .putInt(KEY_REFUSED_COUNT, _heldRefusedCount.value)
            .commit()
    }
}
