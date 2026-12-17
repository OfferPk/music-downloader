package com.offerpk.musicdownloader.download

import java.io.File
import java.nio.file.Files

/**
 * Thumbnail orphan cleanup + artwork cache limits (v2.42).
 *
 * Downloaded covers live as `<videoId>.jpg` / `.webp` directly in
 * the app music folder and are referenced by `Song.thumbnailPath`.
 * A cover becomes an orphan when its song row goes away without
 * the file (broken-entry cleanup is row-only on purpose, a
 * download can die after writing the cover, a re-download can
 * leave the old `.webp` beside the fresh `.jpg`).
 *
 * Safety rules, in one place:
 * - Only direct children of the thumbnail roots handed in are
 *   ever considered. Category subfolders, the TikTok folder and
 *   everything else are never scanned, so user files placed in
 *   subfolders cannot be mistaken for orphans.
 * - Only image files whose basename is exactly a video id
 *   (11 chars) qualify. Audio/video extensions can never match,
 *   and a user image such as `cover.jpg` never matches either:
 *   finished user audio is unreachable from here.
 * - A cover referenced by any library row is never deleted,
 *   matched by canonical path and, as a second guard, by file
 *   name. Callers must pass a freshly read referenced set; if
 *   reading the library fails they must skip cleanup entirely
 *   rather than pass an empty set.
 * - Automatic cleanup only takes orphans older than
 *   [ORPHAN_AUTO_GRACE_MS], so a download still in flight (cover
 *   written, row not inserted yet) is never touched. Manual
 *   cleanup from Storage needs the user's explicit confirmation
 *   in the dialog and still keeps anything younger than
 *   [ORPHAN_MANUAL_MIN_AGE_MS].
 * - Symlinks are never followed or deleted, and a file whose
 *   timestamp is in the future is kept.
 */
object ThumbnailCache {

    /** Coil disk cache cap for remote artwork (search results). */
    const val ARTWORK_DISK_CACHE_LIMIT_BYTES = 64L * 1024L * 1024L

    /** Coil memory cache cap, as a fraction of available memory. */
    const val ARTWORK_MEMORY_CACHE_PERCENT = 0.15

    /** Automatic orphan cleanup waits this long (matches the
     *  7-day partial/quarantine sweep). */
    const val ORPHAN_AUTO_GRACE_MS = 7L * 24L * 60L * 60L * 1000L

    /** Even a confirmed manual cleanup keeps covers this fresh,
     *  so an in-progress download cannot lose its artwork. */
    const val ORPHAN_MANUAL_MIN_AGE_MS = 60L * 60L * 1000L

    private val THUMBNAIL_EXTENSIONS = setOf("jpg", "jpeg", "webp", "png")

    /** A YouTube video id, as used for cover file basenames. */
    private val VIDEO_ID_BASENAME = Regex("[A-Za-z0-9_-]{11}")

    data class Orphan(
        val file: File,
        val sizeBytes: Long,
        val lastModifiedMs: Long,
    )

    data class Summary(val count: Int = 0, val bytes: Long = 0L)

    /**
     * True only for files this app itself writes as covers:
     * `<11-char video id>.<image extension>`. Everything else —
     * audio, video, partials, user-named images — is false.
     */
    fun isThumbnailFileName(name: String): Boolean {
        val dot = name.lastIndexOf('.')
        if (dot <= 0) return false
        val extension = name.substring(dot + 1).lowercase()
        if (extension !in THUMBNAIL_EXTENSIONS) return false
        return VIDEO_ID_BASENAME.matches(name.substring(0, dot))
    }

    /**
     * Orphan covers in [roots] (direct children only) that are at
     * least [minAgeMs] old and referenced by no library row.
     * Oldest first, then name, so results are deterministic.
     * Call off the main thread.
     */
    fun findOrphans(
        roots: List<File>,
        referencedPaths: Set<String>,
        nowMs: Long = System.currentTimeMillis(),
        minAgeMs: Long = ORPHAN_AUTO_GRACE_MS,
    ): List<Orphan> {
        val referencedCanonical = referencedPaths.mapNotNull {
            canonicalOrNull(File(it))
        }.toSet()
        val referencedNames = referencedPaths.mapNotNull {
            File(it).name.takeIf { name -> name.isNotBlank() }
        }.toSet()
        val orphans = mutableListOf<Orphan>()
        val seenRoots = mutableSetOf<String>()
        for (root in roots) {
            val rootPath = canonicalOrNull(root) ?: continue
            if (!seenRoots.add(rootPath)) continue
            if (!root.isDirectory) continue
            val children = runCatching { root.listFiles() }
                .getOrNull() ?: continue
            for (child in children) {
                if (Files.isSymbolicLink(child.toPath())) continue
                if (!child.isFile) continue
                if (!isThumbnailFileName(child.name)) continue
                if (child.name in referencedNames) continue
                val childPath = canonicalOrNull(child) ?: continue
                if (childPath in referencedCanonical) continue
                // Direct child of the root only: a canonical path
                // that escaped the root (bind mount, odd symlink
                // in the parent chain) is never an orphan here.
                if (!childPath.startsWith("$rootPath/")) continue
                if (childPath.removePrefix("$rootPath/").contains('/')) {
                    continue
                }
                val modified = child.lastModified()
                if (nowMs - modified < minAgeMs) continue
                orphans += Orphan(
                    file = child,
                    sizeBytes = child.length().coerceAtLeast(0L),
                    lastModifiedMs = modified,
                )
            }
        }
        return orphans.sortedWith(
            compareBy<Orphan> { it.lastModifiedMs }
                .thenBy { it.file.name },
        )
    }

    fun summarize(orphans: List<Orphan>): Summary = Summary(
        count = orphans.size,
        bytes = orphans.sumOf { it.sizeBytes.coerceAtLeast(0L) },
    )

    /**
     * Delete orphan covers and return bytes actually freed
     * (successful deletes only). Without [confirmed] this is the
     * automatic path and only grace-expired orphans go; with
     * [confirmed] (the user tapped Delete in the Storage dialog,
     * which showed the count and size first) the floor drops to
     * [ORPHAN_MANUAL_MIN_AGE_MS]. The scan is redone here against
     * the [referencedPaths] handed in, so callers pass a set read
     * at delete time, not the one from when the dialog opened.
     */
    fun cleanOrphans(
        roots: List<File>,
        referencedPaths: Set<String>,
        nowMs: Long = System.currentTimeMillis(),
        confirmed: Boolean = false,
    ): Long {
        val minAgeMs = if (confirmed) {
            ORPHAN_MANUAL_MIN_AGE_MS
        } else {
            ORPHAN_AUTO_GRACE_MS
        }
        var freed = 0L
        for (orphan in findOrphans(roots, referencedPaths, nowMs, minAgeMs)) {
            val file = orphan.file
            // Re-check right before deleting: the file may have
            // been replaced (e.g. by a symlink) since the scan.
            if (Files.isSymbolicLink(file.toPath())) continue
            if (!isThumbnailFileName(file.name)) continue
            if (file.delete()) {
                freed += orphan.sizeBytes.coerceAtLeast(0L)
            }
        }
        return freed
    }

    private fun canonicalOrNull(file: File): String? =
        runCatching { file.canonicalPath }.getOrNull()
}
