package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song

/**
 * The last library playback session, saved on-device so the queue
 * can come back after the app process dies, the app is force-stopped
 * or the phone reboots: the exact queue order, the current track
 * (by index, so duplicate entries keep their occurrence), the
 * position inside it, the repeat mode, the shuffle choice and the
 * one section (Songs / Naat / Qawwali) the queue belongs to.
 *
 * A session is only ever saved for a one-section queue. An
 * intentionally mixed custom-library queue is never saved for
 * restore, so a restored queue can never mix sections — the
 * category-isolation contract holds across process death too.
 * Preview/podcast streams are not library songs and are never
 * saved either. Repeat modes are plain ints matching
 * Player.REPEAT_MODE_OFF (0), REPEAT_MODE_ONE (1) and
 * REPEAT_MODE_ALL (2), keeping this file free of Android/Media3
 * types and unit-testable on the JVM.
 */
data class SavedPlaybackSession(
    val queueIds: List<Long>,
    val currentIndex: Int,
    val positionMs: Long,
    val repeatMode: Int,
    val shuffleEnabled: Boolean,
    val category: String,
    val savedAtMs: Long,
    /**
     * Strict queue tag (v3.70 Session v2): "autodj:3/5/8"
     * or "aiarc:3", saved only when every queue item
     * carried that exact tag, so a restored Auto-DJ/Arc
     * queue keeps its crossfade and exact-order promise.
     * Null = plain queue, encoded as v1 exactly as before.
     */
    val queueTag: String? = null,
)

/** One queued track as the service sees it when saving a session. */
data class SessionQueueEntry(
    val songId: Long,
    /** The track's current section, or null when it left the library. */
    val category: String?,
)

enum class PlaybackRestoreStatus {
    /** A usable session: [PlaybackRestorePlan] carries the queue. */
    RESTORED,

    /** Nothing was ever saved (fresh install / pre-v2.57 upgrade). */
    NO_SESSION,

    /** Saved, but older than the stale-session limit. */
    EXPIRED,

    /** Saved text could not be parsed or failed validation. */
    CORRUPT,

    /** Every saved track is deleted, moved or in another section. */
    EMPTY,
}

/**
 * What to load into the player. [autoPlay] is always false here:
 * restoring a session must never start the music by itself. The
 * only paths that start playback are the user's own explicit
 * choices (pressing play, the auto-resume setting, car Bluetooth
 * auto-play), and those decide outside this plan.
 */
data class PlaybackRestorePlan(
    val status: PlaybackRestoreStatus,
    val queue: List<Song> = emptyList(),
    val startIndex: Int = 0,
    val startPositionMs: Long = 0L,
    val repeatMode: Int = PlaybackSessionPolicy.MODE_ALL,
    val shuffleEnabled: Boolean = true,
    val category: String = ContentCategory.SONGS.name,
    /** Saved tracks dropped as deleted / moved / wrong section. */
    val skippedCount: Int = 0,
    val autoPlay: Boolean = false,
    /** Strict tag to stamp on the restored queue, or null. */
    val queueTag: String? = null,
)

/**
 * Pure session save/restore planning: building and encoding a
 * snapshot, and turning a saved snapshot back into a safe queue
 * against the library as it is now. The service and ViewModel only
 * wire this to the player and the settings store.
 */
object PlaybackSessionPolicy {

    // Values match Player.REPEAT_MODE_OFF / _ONE / _ALL.
    const val MODE_OFF = 0
    const val MODE_ONE = 1
    const val MODE_ALL = 2

    /**
     * A session older than this is stale and is not restored: after
     * a week away, reopening the app to a half-finished queue from
     * long ago is a surprise, not a convenience.
     */
    const val MAX_AGE_MS = 7L * 24L * 60L * 60L * 1000L

    /**
     * Snapshot size cap. A section queue can hold the whole
     * library; beyond this many tracks a window around the current
     * track is saved instead of an unbounded preferences string.
     */
    const val MAX_QUEUE_SIZE = 5000

    private const val FORMAT_VERSION = "1"
    private const val FORMAT_VERSION_V2 = "2"

    fun sanitizeRepeatMode(mode: Int): Int =
        if (mode == MODE_OFF || mode == MODE_ONE || mode == MODE_ALL) {
            mode
        } else {
            MODE_ALL
        }

    /**
     * Build a snapshot from the playing queue, or null when the
     * queue must not be restored later: empty, a track that left
     * the library (unknown section), an unknown section name, or —
     * the hard rule — more than one section. A mixed queue returns
     * null so the caller clears any older snapshot instead of
     * letting a mixed queue ride back in after process death.
     */
    fun build(
        entries: List<SessionQueueEntry>,
        currentIndex: Int,
        positionMs: Long,
        repeatMode: Int,
        shuffleEnabled: Boolean,
        savedAtMs: Long,
        queueTag: String? = null,
    ): SavedPlaybackSession? {
        if (entries.isEmpty() || currentIndex !in entries.indices) {
            return null
        }
        if (savedAtMs <= 0L) return null
        if (entries.any { it.songId <= 0L }) return null
        val categories = entries.map { it.category }.toSet()
        if (categories.size != 1) return null
        val category = categories.single() ?: return null
        if (ContentCategory.entries.none { it.name == category }) {
            return null
        }
        val windowStart = if (entries.size <= MAX_QUEUE_SIZE) {
            0
        } else {
            (currentIndex - MAX_QUEUE_SIZE / 2)
                .coerceIn(0, entries.size - MAX_QUEUE_SIZE)
        }
        val window = entries.subList(
            windowStart,
            minOf(entries.size, windowStart + MAX_QUEUE_SIZE),
        )
        return SavedPlaybackSession(
            queueIds = window.map { it.songId },
            currentIndex = currentIndex - windowStart,
            positionMs = positionMs.coerceAtLeast(0L),
            repeatMode = sanitizeRepeatMode(repeatMode),
            shuffleEnabled = shuffleEnabled,
            category = category,
            savedAtMs = savedAtMs,
            // Only a strict tag is ever saved; anything
            // else reads as a plain queue.
            queueTag = queueTag?.takeIf {
                TaggedCrossfadePolicy.taggedSeconds(it) != null
            },
        )
    }

    /**
     * One-line encoding for the settings store (no JSON
     * needed). A plain queue encodes as v1 byte-for-byte
     * as before (restore can never break for it); only a
     * strict-tagged queue uses v2 with one extra field.
     */
    fun encode(session: SavedPlaybackSession): String {
        val tag = session.queueTag?.takeIf {
            TaggedCrossfadePolicy.taggedSeconds(it) != null
        }
        val base = listOf(
            if (tag == null) FORMAT_VERSION else FORMAT_VERSION_V2,
            session.savedAtMs.toString(),
            session.category,
            session.currentIndex.toString(),
            session.positionMs.toString(),
            sanitizeRepeatMode(session.repeatMode).toString(),
            if (session.shuffleEnabled) "1" else "0",
            session.queueIds.joinToString(","),
        )
        return (if (tag == null) base else base + tag)
            .joinToString("|")
    }

    /**
     * Checksum of one encoded snapshot (v3.72): FNV-1a 64
     * over the exact text, hex. Stored beside the snapshot
     * (never inside it, so the v1/v2 encoding stays
     * byte-for-byte and an older build still reads a plain
     * queue). A truncated or bit-flipped snapshot that
     * still happens to parse is caught by the mismatch
     * instead of restoring a wrong queue.
     */
    fun snapshotChecksum(raw: String): String {
        var hash = -3750763034362895579L // FNV offset basis
        for (byte in raw.toByteArray(Charsets.UTF_8)) {
            hash = hash xor (byte.toLong() and 0xFFL)
            hash *= 1099511628211L // FNV prime
        }
        return java.lang.Long.toHexString(hash)
    }

    /**
     * True when [raw] is a snapshot worth trusting: it
     * decodes and, when a [checksum] was stored with it,
     * the checksum matches. A missing checksum is a
     * pre-v3.72 snapshot and decode alone decides, exactly
     * as before.
     */
    fun isIntactSnapshot(raw: String?, checksum: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        if (!checksum.isNullOrBlank() &&
            checksum != snapshotChecksum(raw)
        ) {
            return false
        }
        return decode(raw) != null
    }

    /**
     * Which saved snapshot a restore should read (v3.72
     * atomic recovery): the primary when it is intact;
     * otherwise the last-good backup slot, so a kill or a
     * disk-full mid-save — or a zero-byte/truncated
     * primary — falls back to the previous valid queue
     * instead of losing the session. Both slots are
     * written/cleared in one settings edit, so a blank
     * primary beside a valid backup can only be damage,
     * never an intentional clear (a clear removes both).
     * When neither is intact the primary is returned as-is
     * so the caller still sees CORRUPT (or NO_SESSION when
     * both are blank) and clears exactly as before. An
     * intact but expired/emptied primary is returned
     * untouched: the older backup must never resurrect a
     * session the primary already aged out of.
     */
    /** Which slot a restore read (v3.73 recovery record). */
    enum class SnapshotSource { PRIMARY, BACKUP, NONE }

    /** Why the primary slot was not trusted, code only. */
    enum class SnapshotPrimaryState {
        INTACT, LEGACY_INTACT, BLANK,
        CHECKSUM_MISMATCH, UNDECODABLE,
    }

    /**
     * Snapshot choice with its reason (v3.73): same raw
     * result as [chooseSnapshotRaw], plus a privacy-safe
     * outcome code for diagnostics. The code carries no
     * queue ids, category, checksum or title.
     */
    data class SnapshotChoice(
        val raw: String,
        val source: SnapshotSource,
        val primaryState: SnapshotPrimaryState,
    ) {
        /** Record code, or null when nothing recovered. */
        val recoveryCode: String?
            get() = when (source) {
                SnapshotSource.PRIMARY -> null
                SnapshotSource.BACKUP -> when (primaryState) {
                    SnapshotPrimaryState.BLANK ->
                        "backup_recovered_blank"
                    SnapshotPrimaryState.CHECKSUM_MISMATCH ->
                        "backup_recovered_checksum_mismatch"
                    else -> "backup_recovered_undecodable"
                }
                SnapshotSource.NONE -> when (primaryState) {
                    SnapshotPrimaryState.BLANK -> null
                    SnapshotPrimaryState.CHECKSUM_MISMATCH ->
                        "snapshot_unusable_checksum_mismatch"
                    else -> "snapshot_unusable_undecodable"
                }
            }
    }

    private fun primaryState(
        primary: String?,
        primaryChecksum: String?,
    ): SnapshotPrimaryState = when {
        primary.isNullOrBlank() -> SnapshotPrimaryState.BLANK
        !primaryChecksum.isNullOrBlank() &&
            primaryChecksum != snapshotChecksum(primary) ->
            SnapshotPrimaryState.CHECKSUM_MISMATCH
        decode(primary) == null ->
            SnapshotPrimaryState.UNDECODABLE
        primaryChecksum.isNullOrBlank() ->
            SnapshotPrimaryState.LEGACY_INTACT
        else -> SnapshotPrimaryState.INTACT
    }

    fun chooseSnapshot(
        primary: String?,
        primaryChecksum: String?,
        backup: String?,
        backupChecksum: String?,
    ): SnapshotChoice {
        val state = primaryState(primary, primaryChecksum)
        if (state == SnapshotPrimaryState.INTACT ||
            state == SnapshotPrimaryState.LEGACY_INTACT
        ) {
            return SnapshotChoice(
                primary!!, SnapshotSource.PRIMARY, state,
            )
        }
        if (isIntactSnapshot(backup, backupChecksum)) {
            return SnapshotChoice(
                backup!!, SnapshotSource.BACKUP, state,
            )
        }
        return SnapshotChoice(
            primary ?: "", SnapshotSource.NONE, state,
        )
    }

    fun chooseSnapshotRaw(
        primary: String?,
        primaryChecksum: String?,
        backup: String?,
        backupChecksum: String?,
    ): String = chooseSnapshot(
        primary, primaryChecksum, backup, backupChecksum,
    ).raw

    /** Parse [encode] output; null on anything malformed. */
    fun decode(raw: String?): SavedPlaybackSession? {
        if (raw.isNullOrBlank()) return null
        val parts = raw.trim().split("|")
        val isV1 = parts.size == 8 && parts[0] == FORMAT_VERSION
        val isV2 = parts.size == 9 &&
            parts[0] == FORMAT_VERSION_V2
        if (!isV1 && !isV2) return null
        val savedAtMs = parts[1].toLongOrNull() ?: return null
        if (savedAtMs <= 0L) return null
        val category = parts[2]
        if (ContentCategory.entries.none { it.name == category }) {
            return null
        }
        val currentIndex = parts[3].toIntOrNull() ?: return null
        val positionMs = parts[4].toLongOrNull() ?: return null
        if (positionMs < 0L) return null
        val repeatMode = parts[5].toIntOrNull() ?: return null
        val shuffleEnabled = when (parts[6]) {
            "1" -> true
            "0" -> false
            else -> return null
        }
        if (parts[7].isBlank()) return null
        val queueIds = parts[7].split(",").map {
            it.toLongOrNull() ?: return null
        }
        if (queueIds.isEmpty() || queueIds.size > MAX_QUEUE_SIZE) {
            return null
        }
        if (queueIds.any { it <= 0L }) return null
        if (currentIndex !in queueIds.indices) return null
        return SavedPlaybackSession(
            queueIds = queueIds,
            currentIndex = currentIndex,
            positionMs = positionMs,
            repeatMode = sanitizeRepeatMode(repeatMode),
            shuffleEnabled = shuffleEnabled,
            category = category,
            savedAtMs = savedAtMs,
            // An invalid v2 tag never blocks the restore:
            // the queue comes back plain instead.
            queueTag = if (isV2) {
                parts[8].takeIf {
                    TaggedCrossfadePolicy
                        .taggedSeconds(it) != null
                }
            } else {
                null
            },
        )
    }

    /**
     * Plan a restore against the library as it is now.
     *
     * Safety rules, in order:
     * - nothing saved -> [PlaybackRestoreStatus.NO_SESSION] (the
     *   caller may fall back to the legacy last-song resume);
     * - unparsable -> [PlaybackRestoreStatus.CORRUPT];
     * - older than [maxAgeMs] -> [PlaybackRestoreStatus.EXPIRED]
     *   (a saved time in the future — the phone clock moved — is
     *   treated as fresh, never punished);
     * - a saved track is dropped when it was deleted from the
     *   library, its audio file is gone/moved ([isPlayable] false),
     *   or its section changed since the save, so the restored
     *   queue is always exactly the saved section, never mixed;
     * - if the current track was dropped, playback lands on the
     *   next surviving track (or the previous one when none follow)
     *   at position 0 — the saved position belongs to the dropped
     *   track and must not seek whatever replaced it;
     * - a position at/past the track's end (the queue had finished)
     *   advances like normal playback would: repeat-one restarts
     *   the track, repeat-all wraps, repeat-off moves on or, at the
     *   very end, rewinds the last track so pressing play replays
     *   it instead of doing nothing.
     */
    fun planRestore(
        raw: String?,
        library: List<Song>,
        isPlayable: (Song) -> Boolean = { true },
        nowMs: Long,
        maxAgeMs: Long = MAX_AGE_MS,
    ): PlaybackRestorePlan {
        if (raw.isNullOrBlank()) {
            return PlaybackRestorePlan(PlaybackRestoreStatus.NO_SESSION)
        }
        val session = decode(raw)
            ?: return PlaybackRestorePlan(PlaybackRestoreStatus.CORRUPT)
        if (nowMs - session.savedAtMs > maxAgeMs) {
            return PlaybackRestorePlan(
                status = PlaybackRestoreStatus.EXPIRED,
                repeatMode = session.repeatMode,
                shuffleEnabled = session.shuffleEnabled,
                category = session.category,
            )
        }
        val byId = library.associateBy { it.id }
        // Surviving tracks keep their saved order and original
        // index, so the current occurrence (duplicates included)
        // and the next-after-current rule stay exact.
        val surviving = session.queueIds.mapIndexedNotNull { index, id ->
            val song = byId[id] ?: return@mapIndexedNotNull null
            if (song.category != session.category) {
                return@mapIndexedNotNull null
            }
            if (!isPlayable(song)) return@mapIndexedNotNull null
            index to song
        }
        val skipped = session.queueIds.size - surviving.size
        if (surviving.isEmpty()) {
            return PlaybackRestorePlan(
                status = PlaybackRestoreStatus.EMPTY,
                repeatMode = session.repeatMode,
                shuffleEnabled = session.shuffleEnabled,
                category = session.category,
                skippedCount = skipped,
            )
        }
        val queue = surviving.map { it.second }
        val currentSurvivingIndex = surviving.indexOfFirst {
            it.first == session.currentIndex
        }
        if (currentSurvivingIndex < 0) {
            // Current track gone: next surviving after it, else the
            // last surviving before it, always from its start.
            val nextIndex = surviving.indexOfFirst {
                it.first > session.currentIndex
            }
            val startIndex = if (nextIndex >= 0) {
                nextIndex
            } else {
                surviving.lastIndex
            }
            return PlaybackRestorePlan(
                status = PlaybackRestoreStatus.RESTORED,
                queue = queue,
                startIndex = startIndex,
                startPositionMs = 0L,
                repeatMode = session.repeatMode,
                shuffleEnabled = session.shuffleEnabled,
                category = session.category,
                skippedCount = skipped,
                queueTag = session.queueTag,
            )
        }
        val currentSong = queue[currentSurvivingIndex]
        val durationMs = currentSong.durationSec * 1000L
        val positionMs = session.positionMs.coerceAtLeast(0L)
        if (durationMs <= 0L || positionMs < durationMs) {
            return PlaybackRestorePlan(
                status = PlaybackRestoreStatus.RESTORED,
                queue = queue,
                startIndex = currentSurvivingIndex,
                startPositionMs = positionMs,
                repeatMode = session.repeatMode,
                shuffleEnabled = session.shuffleEnabled,
                category = session.category,
                skippedCount = skipped,
                queueTag = session.queueTag,
            )
        }
        // The saved track had already finished when the session was
        // saved (queue ended, then the process died).
        val startIndex = when (session.repeatMode) {
            MODE_ONE -> currentSurvivingIndex
            MODE_ALL ->
                if (currentSurvivingIndex < queue.lastIndex) {
                    currentSurvivingIndex + 1
                } else {
                    0
                }
            else ->
                if (currentSurvivingIndex < queue.lastIndex) {
                    currentSurvivingIndex + 1
                } else {
                    currentSurvivingIndex
                }
        }
        return PlaybackRestorePlan(
            status = PlaybackRestoreStatus.RESTORED,
            queue = queue,
            startIndex = startIndex,
            startPositionMs = 0L,
            repeatMode = session.repeatMode,
            shuffleEnabled = session.shuffleEnabled,
            category = session.category,
            skippedCount = skipped,
            queueTag = session.queueTag,
        )
    }
}
