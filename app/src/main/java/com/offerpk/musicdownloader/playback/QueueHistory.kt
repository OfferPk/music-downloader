package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import kotlin.math.abs

/**
 * Queue history (v2.88): the recently played one-section queues,
 * newest first, so a queue the user was listening to earlier can
 * be brought back exactly as it was left — paused, never playing
 * by itself.
 *
 * An entry is the same snapshot shape as the saved playback
 * session ([SavedPlaybackSession]): queue order, current track,
 * position, repeat, shuffle and the one section (Songs / Naat /
 * Qawwali) the queue belongs to. Only snapshots that already
 * passed [PlaybackSessionPolicy.build] are recorded, and that
 * builder refuses mixed queues — so an intentionally mixed
 * custom-library queue never enters the history and a restored
 * history queue can never mix sections. Preview/podcast streams
 * are not library queues and are never recorded either.
 *
 * History holds song ids only, on-device. Clearing it removes
 * only the history list: no library row and no audio file is
 * ever deleted by recording, restoring or clearing history.
 * Restoring skips tracks that were deleted, moved or moved to
 * another section since the queue was played (the same planner
 * as session restore), and always loads paused.
 */
typealias QueueHistoryEntry = SavedPlaybackSession

/** What the history list shows for one entry, against today's library. */
data class QueueHistorySummary(
    val entry: QueueHistoryEntry,
    /** Title of the track the queue was left on, if it still exists. */
    val currentTitle: String?,
    /** Tracks that can still play from this entry. */
    val survivingCount: Int,
    /** Saved tracks dropped as deleted / wrong section. */
    val skippedCount: Int,
)

/**
 * Pure queue-history planning: recording, encoding, pruning and
 * restore planning. The service records, the settings store
 * persists, the ViewModel restores; all rules live here so they
 * are unit-testable on the JVM.
 */
object QueueHistoryPolicy {

    /** Recently played queues kept; older ones fall off the end. */
    const val MAX_ENTRIES = 8

    /**
     * Per-entry queue cap. A section queue can hold the whole
     * library; history keeps a window around the current track
     * instead of eight unbounded preference strings.
     */
    const val MAX_QUEUE_SIZE = 1000

    /**
     * A history entry older than this is dropped when read: a
     * queue from a season ago is clutter, not "recently played".
     * (The live session restore keeps its own shorter limit.)
     */
    const val MAX_AGE_MS = 90L * 24L * 60L * 60L * 1000L

    /**
     * Position movement (ms) that is worth rewriting history for
     * when nothing else changed. The service saves the session
     * periodically while playing; without this, every periodic
     * save would rewrite the whole history string for a few
     * seconds of position.
     */
    const val POSITION_UPDATE_MS = 15_000L

    /** Two entries are the same queue: same section, same order. */
    fun isSameQueue(
        a: QueueHistoryEntry,
        b: QueueHistoryEntry,
    ): Boolean = a.category == b.category &&
        a.queueIds == b.queueIds &&
        // Same songs plain vs Auto-DJ/Arc are different
        // queues (v3.70): the tag is part of the promise.
        a.queueTag == b.queueTag

    /**
     * A snapshot may enter history only if it is a valid
     * one-section queue: known section, non-empty, current index
     * inside the queue, positive ids and timestamp. (Mixed queues
     * never become snapshots at all — see the file doc — this is
     * defence in depth for hand-built or corrupted values.)
     */
    fun isRecordable(entry: QueueHistoryEntry): Boolean =
        entry.queueIds.isNotEmpty() &&
            entry.currentIndex in entry.queueIds.indices &&
            entry.queueIds.all { it > 0L } &&
            entry.savedAtMs > 0L &&
            entry.positionMs >= 0L &&
            ContentCategory.entries.any { it.name == entry.category }

    /** Window an oversized queue around its current track. */
    fun windowed(entry: QueueHistoryEntry): QueueHistoryEntry {
        if (entry.queueIds.size <= MAX_QUEUE_SIZE) return entry
        val start = (entry.currentIndex - MAX_QUEUE_SIZE / 2)
            .coerceIn(0, entry.queueIds.size - MAX_QUEUE_SIZE)
        return entry.copy(
            queueIds = entry.queueIds.subList(
                start,
                start + MAX_QUEUE_SIZE,
            ),
            currentIndex = entry.currentIndex - start,
        )
    }

    /**
     * Record [session] as the most recent queue. The same queue
     * played again moves to the front with its latest track and
     * position instead of duplicating; the list is capped at
     * [MAX_ENTRIES]. Returns [history] unchanged when the session
     * is not recordable, or when it is the head entry with only a
     * small position drift (see [POSITION_UPDATE_MS]) so the
     * caller can skip the preference write entirely.
     */
    fun record(
        history: List<QueueHistoryEntry>,
        session: SavedPlaybackSession,
    ): List<QueueHistoryEntry> {
        if (!isRecordable(session)) return history
        val entry = windowed(
            session.copy(
                repeatMode = PlaybackSessionPolicy
                    .sanitizeRepeatMode(session.repeatMode),
            ),
        )
        val head = history.firstOrNull()
        if (head != null && isSameQueue(head, entry) &&
            head.currentIndex == entry.currentIndex &&
            head.repeatMode == entry.repeatMode &&
            head.shuffleEnabled == entry.shuffleEnabled &&
            head.queueTag == entry.queueTag &&
            abs(head.positionMs - entry.positionMs) <
            POSITION_UPDATE_MS
        ) {
            return history
        }
        return (listOf(entry) + history.filterNot {
            isSameQueue(it, entry)
        }).take(MAX_ENTRIES)
    }

    /** One encoded snapshot per line; empty history encodes empty. */
    fun encode(history: List<QueueHistoryEntry>): String =
        history.filter { isRecordable(it) }
            .take(MAX_ENTRIES)
            .joinToString("\n") { PlaybackSessionPolicy.encode(it) }

    /**
     * Parse [encode] output. Corrupt lines, duplicates and
     * entries older than [MAX_AGE_MS] are dropped; a saved time
     * in the future (the phone clock moved) is kept, never
     * punished. Newest first, capped at [MAX_ENTRIES].
     */
    fun decode(
        raw: String?,
        nowMs: Long,
    ): List<QueueHistoryEntry> {
        if (raw.isNullOrBlank()) return emptyList()
        val seen = mutableListOf<QueueHistoryEntry>()
        for (line in raw.lineSequence()) {
            val entry = PlaybackSessionPolicy.decode(line.trim())
                ?: continue
            if (!isRecordable(entry)) continue
            if (nowMs - entry.savedAtMs > MAX_AGE_MS) continue
            if (seen.any { isSameQueue(it, entry) }) continue
            seen += windowed(entry)
            if (seen.size >= MAX_ENTRIES) break
        }
        return seen
    }

    /** Drop one entry (e.g. every track deleted); others keep order. */
    fun remove(
        history: List<QueueHistoryEntry>,
        entry: QueueHistoryEntry,
    ): List<QueueHistoryEntry> =
        history.filterNot { isSameQueue(it, entry) }

    /**
     * Plan bringing [entry] back against the library as it is
     * now. Deleted, moved and wrong-section tracks are skipped,
     * the queue stays exactly its own section, and the plan's
     * autoPlay is always false: restoring history loads paused
     * and only the user's own play press starts the music.
     */
    fun planRestore(
        entry: QueueHistoryEntry,
        library: List<Song>,
        isPlayable: (Song) -> Boolean = { true },
        nowMs: Long,
    ): PlaybackRestorePlan = PlaybackSessionPolicy.planRestore(
        raw = PlaybackSessionPolicy.encode(entry),
        library = library,
        isPlayable = isPlayable,
        nowMs = nowMs,
        maxAgeMs = MAX_AGE_MS,
    )

    /**
     * List-row facts for [entry] against today's library: how
     * many tracks survive, how many were deleted or changed
     * section, and the title the queue was left on (the next
     * surviving track when that one is gone). A track whose
     * audio file is gone does not survive either — the restore
     * planner skips it, so counting it here promised tracks
     * (and enabled the restore row) that could never play.
     */
    fun summarize(
        entry: QueueHistoryEntry,
        library: List<Song>,
        isPlayable: (Song) -> Boolean = { true },
    ): QueueHistorySummary {
        val byId = library.associateBy { it.id }
        val surviving = entry.queueIds.mapIndexedNotNull { index, id ->
            val song = byId[id] ?: return@mapIndexedNotNull null
            if (song.category != entry.category) {
                return@mapIndexedNotNull null
            }
            if (!isPlayable(song)) return@mapIndexedNotNull null
            index to song
        }
        val current = surviving.firstOrNull {
            it.first == entry.currentIndex
        }?.second
            ?: surviving.firstOrNull {
                it.first > entry.currentIndex
            }?.second
            ?: surviving.lastOrNull()?.second
        return QueueHistorySummary(
            entry = entry,
            currentTitle = current?.title,
            survivingCount = surviving.size,
            skippedCount = entry.queueIds.size - surviving.size,
        )
    }
}
