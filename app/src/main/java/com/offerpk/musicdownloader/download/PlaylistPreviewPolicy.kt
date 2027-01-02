package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategory
import java.util.Locale
import kotlin.math.roundToLong

/**
 * Playlist batch-preview truth (v4.59 slice B).
 *
 * Before this, the preview dialog selected every song
 * blind: a song already in the chosen section looked
 * new, a song already queued looked new, the size
 * estimate counted songs already on the phone, there
 * was no storage verdict, the section was whatever
 * the batch card happened to hold (Auto could mix
 * Songs/Naat/Qawwali per title), a failed or slow
 * preview showed nothing at all, and confirming more
 * than 200 songs re-parsed the chosen links through
 * the paste intake whose 200-link cap silently
 * dropped the rest.
 *
 * This object is the pure decision layer. Marking is
 * exact-section only: a Naat copy never marks a Songs
 * preview owned, and a queued Naat job never marks
 * it queued — sections never mix. Owned and queued
 * songs start deselected but may be reselected by
 * hand; nothing here deletes, blocks or rewrites a
 * library row. The storage verdict warns, it never
 * blocks the confirm button.
 */
object PlaylistPreviewPolicy {

    /** How one preview entry stands in one section. */
    enum class Mark { OWNED, QUEUED, NEW }

    /**
     * Mark for [videoId] in the chosen section.
     * Owned wins over queued: the file is already on
     * the phone, so that is the stronger truth.
     */
    fun mark(
        videoId: String,
        ownedIds: Set<String>,
        queuedIds: Set<String>,
    ): Mark = when {
        videoId in ownedIds -> Mark.OWNED
        videoId in queuedIds -> Mark.QUEUED
        else -> Mark.NEW
    }

    /** Counts for the dialog summary line. */
    data class MarkCounts(
        val owned: Int,
        val queued: Int,
        val new: Int,
    ) {
        val total: Int get() = owned + queued + new
    }

    fun counts(
        videoIds: List<String>,
        ownedIds: Set<String>,
        queuedIds: Set<String>,
    ): MarkCounts {
        var owned = 0
        var queued = 0
        var new = 0
        for (id in videoIds.distinct()) {
            when (mark(id, ownedIds, queuedIds)) {
                Mark.OWNED -> owned++
                Mark.QUEUED -> queued++
                Mark.NEW -> new++
            }
        }
        return MarkCounts(owned, queued, new)
    }

    /**
     * Default selection: only NEW songs. Owned songs
     * are already on the phone in this section and
     * queued songs are already coming, so neither is
     * asked for again by default. Reselecting either
     * by hand stays allowed ([toggle] never refuses
     * a mark); the queue then answers honestly
     * (already-queued / duplicate check) instead of
     * the dialog guessing.
     */
    fun defaultSelected(
        videoIds: List<String>,
        ownedIds: Set<String>,
        queuedIds: Set<String>,
    ): Set<String> = videoIds.distinct()
        .filter { mark(it, ownedIds, queuedIds) == Mark.NEW }
        .toSet()

    /** One checkbox tap; every mark may be reselected. */
    fun toggle(
        selected: Set<String>,
        videoId: String,
        checked: Boolean,
    ): Set<String> = if (checked) {
        selected + videoId
    } else {
        selected - videoId
    }

    /**
     * Size estimate for the selection with owned (and
     * already-queued) songs excluded: their bytes are
     * already on the phone or already on the way, so
     * counting them would inflate both the estimate
     * and the storage verdict. Songs with no known
     * length are counted unknown, never guessed —
     * the same honesty as the v4.58 estimate.
     */
    fun estimate(
        quality: String?,
        entries: List<Pair<String, Long>>,
        selected: Set<String>,
        ownedIds: Set<String>,
        queuedIds: Set<String>,
    ): DownloadQualityPolicy.PlaylistEstimate =
        DownloadQualityPolicy.playlistEstimate(
            quality,
            entries
                .filter { (id, _) ->
                    id in selected &&
                        mark(id, ownedIds, queuedIds) ==
                        Mark.NEW
                }
                .map { it.second },
        )

    /** Storage verdict for the preview; warn, never block. */
    enum class StorageVerdict {
        /** Counted estimate fits with room to spare. */
        FITS,

        /** Fits on counted songs, but tight/uncertain. */
        TIGHT,

        /** Counted estimate alone exceeds free space. */
        NOT_ENOUGH,

        /** Free space or every length is unknown. */
        UNKNOWN,
    }

    data class StorageAssessment(
        val verdict: StorageVerdict,
        /** Bytes the counted estimate needs (0 if none). */
        val estimatedBytes: Long,
        /** Measured free bytes, -1 when unmeasurable. */
        val freeBytes: Long,
        /** Selected songs whose length is unknown. */
        val unknownCount: Int,
    ) {
        /**
         * Warn-not-block: even NOT_ENOUGH leaves the
         * confirm usable — the estimate is nominal,
         * the save-folder rescue and the per-song
         * preflight still decide at download time,
         * and the user may free space meanwhile.
         */
        val confirmAllowed: Boolean get() = true
    }

    /**
     * Verdict from the counted [estimate] and the
     * measured [freeBytes] in the save folder.
     * FITS needs the estimate plus the app's own
     * free-space floor ([SaveFolderPolicy
     * .MIN_FREE_BYTES], the same 50 MB the download
     * preflight keeps) and no unknown lengths.
     * Unknown lengths or a breached floor read TIGHT,
     * never a false FITS. Unmeasurable free space
     * reads UNKNOWN, never a guessed full/empty.
     */
    fun storageAssessment(
        estimate: DownloadQualityPolicy.PlaylistEstimate,
        freeBytes: Long,
    ): StorageAssessment {
        // Decimal MB, matching the estimate's own
        // kbps/8/1000 arithmetic (DownloadQualityPolicy).
        val estimatedBytes = if (
            estimate.totalMb.isFinite() &&
            estimate.totalMb > 0.0
        ) {
            (estimate.totalMb * 1_000_000.0).roundToLong()
        } else {
            0L
        }
        val verdict = when {
            freeBytes < 0L -> StorageVerdict.UNKNOWN
            estimate.knownCount == 0 &&
                estimate.unknownCount > 0 ->
                StorageVerdict.UNKNOWN
            estimatedBytes > freeBytes ->
                StorageVerdict.NOT_ENOUGH
            estimate.unknownCount > 0 ->
                StorageVerdict.TIGHT
            freeBytes - estimatedBytes <
                SaveFolderPolicy.MIN_FREE_BYTES ->
                StorageVerdict.TIGHT
            else -> StorageVerdict.FITS
        }
        return StorageAssessment(
            verdict = verdict,
            estimatedBytes = estimatedBytes,
            freeBytes = freeBytes,
            unknownCount = estimate.unknownCount,
        )
    }

    /**
     * Free/needed space for the storage line: MB
     * below 1 GB, GB above, US digits in both
     * languages (the v4.58 estimate convention).
     * Negative/unknown reads "0 MB" only as a
     * formatting guard — callers show the UNKNOWN
     * wording instead of a number then.
     */
    fun formatSpace(bytes: Long): String {
        if (bytes <= 0L) return "0 MB"
        val mb = bytes / 1_000_000.0
        return if (mb < 1000.0) {
            "${DownloadQualityPolicy.formatMb(mb)} MB"
        } else {
            val gb = "%.1f".format(Locale.US, mb / 1000.0)
                .trimEnd('0').trimEnd('.')
            "$gb GB"
        }
    }

    /**
     * Cap honesty for the dialog: how many distinct
     * songs the playlist really had, how many the
     * preview shows, and how many past the playlist
     * cap were refused — named, never silently cut.
     * Inconsistent inputs are clamped to a truthful
     * shape instead of printing negative counts.
     */
    data class CapHonesty(
        val totalDistinct: Int,
        val shown: Int,
        val refusedBeyondCap: Int,
    ) {
        val hasRefused: Boolean get() = refusedBeyondCap > 0
    }

    fun capHonesty(
        totalDistinct: Int,
        shown: Int,
        refusedBeyondCap: Int,
    ): CapHonesty {
        val safeShown = shown.coerceAtLeast(0)
        val safeRefused = refusedBeyondCap.coerceAtLeast(0)
        return CapHonesty(
            totalDistinct = maxOf(
                totalDistinct, safeShown + safeRefused,
            ),
            shown = safeShown,
            refusedBeyondCap = safeRefused,
        )
    }

    /**
     * Confirm queueing chunk size. Chosen songs queue
     * straight through the engine in chunks of this
     * many — never re-parsed as pasted text, so the
     * paste intake's 200-link cap cannot silently
     * drop song 201 onwards. Chunking also yields
     * between batches so a 2,000-song confirm cannot
     * freeze the dialog.
     */
    const val QUEUE_CHUNK_SIZE = 50

    /** Order-preserving chunks; nothing is dropped. */
    fun <T> queueChunks(
        items: List<T>,
        chunkSize: Int = QUEUE_CHUNK_SIZE,
    ): List<List<T>> =
        items.chunked(chunkSize.coerceAtLeast(1))

    /**
     * Honest tally of one confirm run. Every chosen
     * song lands in exactly one bucket, so the
     * buckets always sum to [total] — a refusal
     * (held store full, paused-not-saved, engine
     * refused) is counted and shown, never lost.
     */
    data class QueueTally(
        /** Queued now, or in the duplicate check. */
        val accepted: Int = 0,
        /** Already active/queued; nothing added. */
        val alreadyQueued: Int = 0,
        /** Held by a Wi-Fi/budget/schedule gate. */
        val waiting: Int = 0,
        /** Saved in the held store behind other jobs. */
        val heldSaved: Int = 0,
        /** Not saved at all; the count is the warning. */
        val refused: Int = 0,
    ) {
        val total: Int
            get() = accepted + alreadyQueued + waiting +
                heldSaved + refused

        operator fun plus(
            outcome: ShareDownloadOutcome,
        ): QueueTally = when (outcome) {
            ShareDownloadOutcome.QUEUED,
            ShareDownloadOutcome.CHECKING_DUPLICATE,
            -> copy(accepted = accepted + 1)
            ShareDownloadOutcome.ALREADY_QUEUED ->
                copy(alreadyQueued = alreadyQueued + 1)
            ShareDownloadOutcome.WAITING_WIFI,
            ShareDownloadOutcome.WAITING_BUDGET,
            ShareDownloadOutcome.WAITING_SCHEDULE,
            -> copy(waiting = waiting + 1)
            ShareDownloadOutcome.HELD_SAVED ->
                copy(heldSaved = heldSaved + 1)
            ShareDownloadOutcome.HELD_REFUSED_FULL,
            ShareDownloadOutcome.PAUSED_NOT_SAVED,
            ShareDownloadOutcome.NOT_STARTED,
            -> copy(refused = refused + 1)
        }
    }

    fun tally(
        outcomes: List<ShareDownloadOutcome>,
    ): QueueTally = outcomes.fold(QueueTally()) { acc, o ->
        acc + o
    }

    /**
     * The one section a preview confirm may use.
     * A batch-card choice is honoured; Auto (null)
     * locks to Songs for a playlist preview instead
     * of classifying each title into a different
     * section — the dialog selector can still move
     * the whole batch to Naat or Qawwali, but one
     * confirm always lands in exactly one section.
     */
    fun lockedSection(
        batchCategory: ContentCategory?,
    ): ContentCategory = batchCategory ?: ContentCategory.SONGS
}
