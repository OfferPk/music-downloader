package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.JournalSnapshotPolicy
import com.offerpk.musicdownloader.data.QuarantinedCopyRecord
import java.io.File

/**
 * Stale category-copy relocation safety (v2.99).
 *
 * Audit finding: a re-download into the correct category left
 * the earlier copy behind in the wrong category folder. A
 * Naat first downloaded as Songs, then re-downloaded with the
 * Naat chip, ended with the library row pointing at the new
 * Naat copy — but the old public copy still sat in
 * Music/MusicDownloader/Songs (and a private copy could remain
 * in the Songs subfolder when publishing had failed), so car
 * USB / folder browsers still mixed the Naat into Songs.
 * Nothing cleaned it: stale-file cleanup only looked in the
 * download root, and MediaStore duplicate cleanup only looks
 * in the folder being published to.
 *
 * Safe fix chosen: never delete the old copy (no confirmation
 * UI in this background path, and deleting user audio without
 * permission is a hard line). Instead, a proven same-download
 * copy in a *different* category folder is moved — bytes
 * preserved, never overwritten — into a separate
 * [QUARANTINE_FOLDER] folder that is none of the
 * Songs/Naat/Qawwali sections, so section folders stay pure
 * and the user can still recover the file. Identification is
 * by the deterministic id token every engine writes into the
 * file name ("<videoId>.<ext>" for YouTube,
 * "<title>-<videoId>.<ext>" for Facebook/TikTok, plus the
 * " (n)" renamed variants MediaStore creates).
 */
object CategoryCopyGuard {

    /** Folder stale wrong-category copies are moved into. */
    const val QUARANTINE_FOLDER = "MovedDuplicates"

    /**
     * True when [fileName] is a copy this app wrote for the
     * download identified by [idToken]: exact "<id>.<ext>",
     * "<title>-<id>.<ext>", the titled public form
     * "<Title> [<id>].<ext>" (v3.11), or any of those with a
     * MediaStore " (n)" rename suffix. A different download
     * whose title merely contains the token never matches.
     */
    fun matchesDownload(fileName: String, idToken: String): Boolean {
        if (idToken.isBlank()) return false
        val base = fileName.substringBeforeLast('.', fileName)
        val stem = stripRenameSuffix(base)
        return stem == idToken || stem.endsWith("-$idToken") ||
            stem.endsWith("[$idToken]")
    }

    /**
     * Move [source] onto [target] without ever endangering an
     * existing [target] (v3.37). The engines used to copy with
     * overwrite=true straight onto the category file: on a
     * re-download that file is the copy the library row still
     * points at, so a copy that failed halfway (disk full,
     * process killed) truncated the old good song, and the
     * cleanup then deleted the short remains — the song was
     * gone even though the fresh download sat intact beside
     * it. Now the bytes land in a sibling ".moving" temp
     * first, are verified byte-complete, and only then rename
     * over [target] (atomic on the same volume); the source
     * is removed last. Any failure deletes only the temp and
     * returns [source] untouched, old [target] intact.
     */
    fun safeMove(
        source: File,
        target: File,
        freeBytes: (File) -> Long = { it.usableSpace },
    ): File {
        if (source.absolutePath == target.absolutePath) return source
        if (!source.isFile) return source
        val parent = target.parentFile ?: return source
        if (!parent.exists() && !parent.mkdirs()) return source
        // v4.00: do not start a copy the volume cannot hold.
        // Only a measured free value below the source size
        // blocks; unknown/negative readings proceed and the
        // verified temp-copy path still protects both files.
        val measuredFree = runCatching { freeBytes(parent) }
            .getOrDefault(-1L)
        if (measuredFree >= 0L && measuredFree < source.length()) {
            return source
        }
        // Unique temp (v3.99): two engines moving onto the
        // same target at once used to clobber one shared
        // ".moving" file; verify size AND header hash, so a
        // same-length corrupt copy never replaces the song.
        val temp = File(
            parent,
            target.name + ".moving-" +
                java.util.UUID.randomUUID().toString(),
        )
        val moved = runCatching {
            source.copyTo(temp, overwrite = false)
            check(temp.length() == source.length()) {
                "category copy size mismatch"
            }
            check(
                JournalSnapshotPolicy.headerHashOf(temp) ==
                    JournalSnapshotPolicy.headerHashOf(source),
            ) { "category copy hash mismatch" }
            check(temp.renameTo(target)) { "category rename failed" }
            source.delete()
        }.isSuccess
        if (moved) return target
        // Only our own temp is removed; source and any old
        // target stay exactly as they were.
        runCatching { temp.delete() }
        return source
    }

    /** "name (1)" -> "name"; anything else unchanged. */
    private fun stripRenameSuffix(base: String): String {
        val open = base.lastIndexOf(" (")
        if (open <= 0 || !base.endsWith(")")) return base
        val number = base.substring(open + 2, base.length - 1)
        return if (number.isNotEmpty() && number.all { it.isDigit() }) {
            base.substring(0, open)
        } else {
            base
        }
    }

    /**
     * Whether a public MediaStore row is a stale wrong-category
     * copy that may be moved to quarantine. Only rows this app
     * owns, not pending, matching the download id, sitting in
     * one of the *other* category folders — never the correct
     * folder, never quarantine itself, never the copy the
     * library now points at ([keepPath]).
     */
    fun shouldRelocatePublic(
        displayName: String,
        relativePath: String?,
        ownerPackage: String?,
        isPending: Boolean,
        dataPath: String?,
        idToken: String,
        correctRelativePath: String,
        otherCategoryRelativePaths: Collection<String>,
        quarantineRelativePath: String,
        appPackage: String,
        keepPath: String?,
    ): Boolean {
        if (ownerPackage != appPackage || isPending) return false
        val path = relativePath?.trimEnd('/') ?: return false
        if (path == correctRelativePath.trimEnd('/')) return false
        if (path == quarantineRelativePath.trimEnd('/')) return false
        if (otherCategoryRelativePaths.none {
                it.trimEnd('/') == path
            }
        ) {
            return false
        }
        if (keepPath != null && dataPath == keepPath) return false
        return matchesDownload(displayName, idToken)
    }

    /**
     * Move private copies of this download out of the *other*
     * category folders in [categoryDirs] into [quarantineDir].
     * The correct folder and [keepPath] are never touched,
     * nothing is overwritten (a free "name (n).ext" is chosen),
     * and a failed move leaves the file exactly where it was.
     * Returns how many files were moved. No file is deleted:
     * a copy-then-remove fallback only removes the source
     * after the moved copy is verified byte-complete.
     */
    fun relocatePrivateCopies(
        categoryDirs: List<File>,
        correctDir: File,
        quarantineDir: File,
        idToken: String,
        keepPath: String?,
    ): Int = relocatePrivateCopiesRecorded(
        categoryDirs, correctDir, quarantineDir, idToken,
        keepPath,
    ).first.size

    /**
     * Recorded variant (v3.87): every moved copy returns
     * its provenance so undo can restore exactly that
     * copy. When [promoteFirstToCorrect] is true (library
     * file is private, so no public copy sits in the
     * correct folder yet) the first proven stale copy
     * goes to the correct folder instead of quarantine —
     * the public copy follows the category. Second value
     * is true when an eligible copy could not be moved
     * (public-sync failure must surface, never hide).
     */
    fun relocatePrivateCopiesRecorded(
        categoryDirs: List<File>,
        correctDir: File,
        quarantineDir: File,
        idToken: String,
        keepPath: String?,
        promoteFirstToCorrect: Boolean = false,
    ): Pair<List<QuarantinedCopyRecord>, Boolean> {
        val records = mutableListOf<QuarantinedCopyRecord>()
        var failed = false
        var promoted = false
        for (dir in categoryDirs) {
            if (dir.absolutePath == correctDir.absolutePath) continue
            if (dir.absolutePath == quarantineDir.absolutePath) continue
            val stale = dir.listFiles()?.filter { file ->
                file.isFile &&
                    file.absolutePath != keepPath &&
                    matchesDownload(file.name, idToken)
            }.orEmpty()
            for (file in stale) {
                val destDir = if (
                    promoteFirstToCorrect && !promoted
                ) {
                    correctDir
                } else {
                    quarantineDir
                }
                val size = file.length()
                val hash = JournalSnapshotPolicy.headerHashOf(file)
                val destName = movePreservingNamed(file, destDir)
                if (destName == null) {
                    failed = true
                } else {
                    if (destDir == correctDir) promoted = true
                    records += QuarantinedCopyRecord(
                        kind = "PRIVATE",
                        quarantinedName = destName,
                        originFolder = dir.absolutePath,
                        quarantineFolder = destDir.absolutePath,
                        sizeBytes = size,
                        headerHash = hash,
                    )
                }
            }
        }
        return records to failed
    }

    /**
     * Restore one recorded private copy to its origin
     * folder (v3.87 undo). Exact copy only: size and
     * header hash must still match the record. An
     * identical copy already at the origin means skip
     * (success, no duplicate, no delete). Never
     * overwrites; a free name is chosen.
     */
    fun restorePrivateCopy(
        record: QuarantinedCopyRecord,
    ): Boolean {
        if (record.kind != "PRIVATE") return false
        val source = File(
            record.quarantineFolder, record.quarantinedName,
        )
        if (!source.isFile) return false
        if (record.sizeBytes > 0L &&
            source.length() != record.sizeBytes
        ) {
            return false
        }
        if (record.headerHash.isNotBlank() &&
            JournalSnapshotPolicy.headerHashOf(source) !=
            record.headerHash
        ) {
            return false
        }
        val originDir = File(record.originFolder)
        val identical = originDir.listFiles()?.any { file ->
            file.isFile &&
                file.length() == source.length() &&
                JournalSnapshotPolicy.headerHashOf(file) ==
                JournalSnapshotPolicy.headerHashOf(source)
        } == true
        if (identical) return true
        return movePreservingNamed(source, originDir) != null
    }

    /** Move [file] into [targetDir] without ever overwriting. */
    private fun movePreserving(file: File, targetDir: File): Boolean =
        movePreservingNamed(file, targetDir) != null

    /** As [movePreserving], returning the destination name. */
    private fun movePreservingNamed(
        file: File,
        targetDir: File,
    ): String? {
        return try {
            if (!targetDir.exists() && !targetDir.mkdirs()) {
                return null
            }
            // Claim the destination name first (v3.99): a
            // file created between uniqueName and renameTo
            // used to be overwritten by POSIX rename, against
            // the never-overwrite promise. createNewFile is
            // the atomic claim; retry with the next free name.
            var dest: File? = null
            var destName = ""
            repeat(50) {
                if (dest != null) return@repeat
                val candidateName = DuplicateSafety.uniqueName(
                    file.name,
                    targetDir.list()?.toList() ?: emptyList(),
                )
                val candidate = File(targetDir, candidateName)
                if (candidate.createNewFile()) {
                    dest = candidate
                    destName = candidateName
                }
            }
            val claimed = dest ?: return null
            // Rename onto our own empty claim only; if the
            // rename refuses, fall through to verified copy
            // into the claimed file.
            val sourceLength = file.length()
            if (file.renameTo(claimed) &&
                claimed.length() == sourceLength &&
                !file.isFile
            ) {
                return destName
            }
            if (!file.isFile) {
                // Rename landed but reported oddly; the claim
                // now holds the bytes.
                return if (claimed.length() == sourceLength) {
                    destName
                } else {
                    null
                }
            }
            val dest2 = claimed
            // v4.01: measured free-space check before the
            // cross-volume copy; unknown reading proceeds,
            // rename path above never needed extra space.
            val measuredFree = runCatching {
                targetDir.usableSpace
            }.getOrDefault(-1L)
            if (!BulkMoveSpacePolicy.canCopy(
                    file.length(), measuredFree,
                )
            ) {
                dest2.delete()
                return null
            }
            // Cross-filesystem or rename refused: copy, verify
            // byte-complete, only then remove the source. A
            // short copy is removed and the source kept, so
            // the audio is never lost to a half-finished move.
            val copied = file.inputStream().use { input ->
                dest2.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            if (copied == file.length() &&
                dest2.length() == file.length() &&
                JournalSnapshotPolicy.headerHashOf(dest2) ==
                JournalSnapshotPolicy.headerHashOf(file)
            ) {
                file.delete()
                if (dest2.isFile) destName else null
            } else {
                dest2.delete()
                null
            }
        } catch (_: Exception) {
            null
        }
    }
}
