package com.offerpk.musicdownloader.download

import java.io.File

/** Where a moved duplicate copy sits (v3.04 review). */
enum class MovedCopyLocation {
    PRIVATE_MUSIC,
    PRIVATE_VIDEO,
    PUBLIC_MUSIC,
    PUBLIC_VIDEO,
}

/**
 * One copy sitting in a MovedDuplicates folder: an earlier
 * wrong-section copy that v2.99 moved aside instead of
 * deleting. [inLibrary] marks the rare case where the library
 * row itself points into MovedDuplicates — that copy is the
 * song, so it is shown as kept and can never be deleted here.
 */
data class MovedCopy(
    val id: String,
    val displayName: String,
    val sizeBytes: Long,
    val modifiedMs: Long,
    val location: MovedCopyLocation,
    val path: String?,
    val mediaStoreId: Long?,
    val inLibrary: Boolean,
) {
    val isVideo: Boolean
        get() = location == MovedCopyLocation.PRIVATE_VIDEO ||
            location == MovedCopyLocation.PUBLIC_VIDEO

    val deletable: Boolean get() = !inLibrary
}

/**
 * MovedDuplicates review safety (v3.04).
 *
 * v2.99 moves a proven stale wrong-section copy into
 * MovedDuplicates instead of deleting it, because that
 * background path has no confirmation UI and deleting user
 * audio without permission is a hard line. Until now nothing
 * showed those copies, so they piled up invisibly and the
 * user could neither keep them knowingly nor free the space.
 *
 * This is the pure half of the review: listing private
 * folders, planning a deletion, and deleting one private
 * file. The rules never bend:
 * - nothing is planned or deleted without [confirmed] — the
 *   explicit confirmation dialog in Library Health;
 * - only copies the user ticked are planned;
 * - a copy the library points at is never planned or deleted,
 *   even if ticked, and the library paths are re-checked at
 *   delete time, not only at scan time;
 * - a private delete only ever names a file whose parent is
 *   exactly the MovedDuplicates folder it was listed from.
 */
object MovedDuplicates {

    /** Files directly inside [dir], newest first. */
    fun listPrivate(
        dir: File,
        location: MovedCopyLocation,
        libraryPaths: Set<String>,
    ): List<MovedCopy> {
        val files = try {
            dir.listFiles()?.filter { it.isFile }.orEmpty()
        } catch (_: Exception) {
            emptyList()
        }
        return files.map { file ->
            MovedCopy(
                id = "file:${location.name}:${file.absolutePath}",
                displayName = file.name,
                sizeBytes = file.length().coerceAtLeast(0L),
                modifiedMs = file.lastModified(),
                location = location,
                path = file.absolutePath,
                mediaStoreId = null,
                inLibrary = file.absolutePath in libraryPaths,
            )
        }.sortedWith(
            compareByDescending<MovedCopy> { it.modifiedMs }
                .thenBy { it.displayName.lowercase() },
        )
    }

    /** Merge listings, de-duplicated by path/id, newest first. */
    fun merge(lists: List<List<MovedCopy>>): List<MovedCopy> {
        val seen = mutableSetOf<String>()
        return lists.flatten().filter { copy ->
            seen.add(copy.path ?: copy.id)
        }.sortedWith(
            compareByDescending<MovedCopy> { it.modifiedMs }
                .thenBy { it.displayName.lowercase() },
        )
    }

    /**
     * The copies a confirmed deletion may touch: ticked,
     * deletable, and not a library path right now. Without
     * explicit confirmation the plan is always empty.
     */
    fun plan(
        copies: List<MovedCopy>,
        selectedIds: Set<String>,
        libraryPaths: Set<String>,
        confirmed: Boolean,
    ): List<MovedCopy> {
        if (!confirmed) return emptyList()
        return copies.filter { copy ->
            copy.id in selectedIds &&
                copy.deletable &&
                (copy.path == null || copy.path !in libraryPaths)
        }.distinctBy { it.id }
    }

    fun totalBytes(copies: List<MovedCopy>): Long =
        copies.sumOf { it.sizeBytes.coerceAtLeast(0L) }

    /**
     * Delete one private moved copy. Refuses unless confirmed,
     * the copy is not in the library (checked again against
     * [libraryPaths]), and the file's canonical parent is
     * exactly [quarantineDir] — a path that wandered elsewhere
     * is never deleted from this screen.
     */
    fun deletePrivate(
        copy: MovedCopy,
        quarantineDir: File,
        libraryPaths: Set<String>,
        confirmed: Boolean,
    ): Boolean {
        if (!confirmed || !copy.deletable) return false
        val path = copy.path ?: return false
        if (path in libraryPaths) return false
        return try {
            val file = File(path)
            val parent = file.canonicalFile.parentFile ?: return false
            if (parent.path != quarantineDir.canonicalFile.path) {
                return false
            }
            if (parent.name != CategoryCopyGuard.QUARANTINE_FOLDER) {
                return false
            }
            file.isFile && file.delete()
        } catch (_: Exception) {
            false
        }
    }
}
