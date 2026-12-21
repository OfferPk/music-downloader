package com.offerpk.musicdownloader.download

import java.io.InputStream
import java.security.MessageDigest

/**
 * Decision safety for MediaStore "owned duplicate" cleanup (v2.47 audit).
 *
 * The old cleanup deleted an earlier published copy on name + folder +
 * owner-package match alone. That is NOT proof it is the same song:
 * two different downloads can share a title (so the same file name),
 * the user can replace or edit the file inside Music/MusicDownloader
 * (the row still shows this app as owner), and a re-download at a
 * different quality is a different file the user may want to keep.
 * Publishing runs in the background with no confirmation UI, so a
 * wrong delete there is silent, unrecoverable loss of user audio.
 *
 * Rule enforced here: an existing copy may be deleted without asking
 * ONLY when it is proven byte-identical to the file about to be
 * published — same owner, not pending, same non-zero size, and equal
 * SHA-256 of the full contents. Deleting a byte-identical copy loses
 * nothing, because the identical bytes are being published again.
 * Anything else — different size, different hash, unreadable content,
 * another app's row, a pending row, unknown proof — is KEPT, and the
 * new copy is published alongside it under a renamed display name
 * (MediaStore does this itself on scoped storage; [uniqueName] does
 * it for the legacy public-folder path). Keeping a duplicate is
 * always recoverable by the user; deleting the wrong song is not.
 */
object DuplicateSafety {

    enum class Decision { DELETE_IDENTICAL, KEEP }

    /** One existing MediaStore row that shares the target name/folder. */
    data class Candidate(
        val ownerPackage: String?,
        val isPending: Boolean,
        val sizeBytes: Long,
    )

    /**
     * True when the cheap checks pass and only the content proof is
     * still missing, so the caller knows hashing is worthwhile.
     * Hashing is skipped entirely for rows that can never be deleted.
     */
    fun needsContentProof(
        candidate: Candidate,
        appPackage: String,
        sourceSizeBytes: Long,
    ): Boolean =
        candidate.ownerPackage == appPackage &&
            !candidate.isPending &&
            sourceSizeBytes > 0L &&
            candidate.sizeBytes == sourceSizeBytes

    /**
     * [contentIdentical] is the SHA-256 comparison result, or null
     * when the existing content could not be read/hashed. Null and
     * false both mean KEEP: no proof, no delete.
     */
    fun decide(
        candidate: Candidate,
        appPackage: String,
        sourceSizeBytes: Long,
        contentIdentical: Boolean?,
    ): Decision =
        if (needsContentProof(candidate, appPackage, sourceSizeBytes) &&
            contentIdentical == true
        ) {
            Decision.DELETE_IDENTICAL
        } else {
            Decision.KEEP
        }

    /** Lowercase hex SHA-256 of the whole stream. Caller closes it. */
    fun sha256Hex(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (read > 0) digest.update(buffer, 0, read)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** A pending publish older than this is an orphan. */
    const val STALE_PENDING_AGE_SEC: Long = 60L * 60L

    /**
     * True for a MediaStore row this app left IS_PENDING when
     * the process died mid-publish (v3.37): the row is
     * invisible to other players, holds its bytes forever,
     * and duplicate cleanup always skips pending rows, so
     * every re-download piled another copy beside it. Only
     * our own rows, only inside Music/MusicDownloader or
     * Movies/MusicDownloader (never a user folder), only
     * when pending for over an hour — a publish actually in
     * flight is minutes old at most, and a future timestamp
     * (clock moved) is kept, never deleted on doubt.
     */
    fun isStaleOwnPending(
        ownerPackage: String?,
        appPackage: String,
        isPending: Boolean,
        relativePath: String?,
        dateAddedSec: Long,
        nowSec: Long,
    ): Boolean {
        if (ownerPackage != appPackage || !isPending) return false
        val path = relativePath?.trimEnd('/') ?: return false
        val ours = listOf("Music/MusicDownloader", "Movies/MusicDownloader")
            .any { path == it || path.startsWith("$it/") }
        if (!ours) return false
        if (dateAddedSec <= 0L || nowSec < dateAddedSec) return false
        return nowSec - dateAddedSec > STALE_PENDING_AGE_SEC
    }

    /**
     * First free "name (n).ext" variant of [desired] not present in
     * [existingNames] (compared case-insensitively, matching how
     * MediaStore/display names collide). Returns [desired] itself
     * when it is already free. Used so the legacy path never
     * truncates an existing different file to reuse its name.
     */
    fun uniqueName(desired: String, existingNames: Collection<String>): String {
        val taken = existingNames.mapTo(HashSet()) { it.lowercase() }
        if (desired.lowercase() !in taken) return desired
        val dot = desired.lastIndexOf('.')
        val base = if (dot > 0) desired.substring(0, dot) else desired
        val ext = if (dot > 0) desired.substring(dot) else ""
        var n = 1
        while (true) {
            val candidate = "$base ($n)$ext"
            if (candidate.lowercase() !in taken) return candidate
            n++
        }
    }
}
