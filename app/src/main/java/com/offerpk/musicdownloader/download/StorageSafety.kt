package com.offerpk.musicdownloader.download

import java.io.File
import java.nio.file.Files

/**
 * Storage-safety accounting + cache limits (v2.37 audit).
 *
 * Rules this object enforces, in one place:
 * - Every scanned file is counted exactly once, in exactly one
 *   bucket. A partial / quarantined / orphan-temp file is reported
 *   as leftover, never folded into the "Music Library" size, so the
 *   storage manager cannot overstate the library or hide leftovers.
 * - Cache trimming/clearing only ever touches files inside the
 *   cache roots handed in, never follows a symlinked directory out
 *   of the cache, and never deletes the cache root itself.
 * - Nothing here deletes finished user audio/video. The only
 *   deletable things are cache files (trimmed oldest-first past
 *   [CACHE_LIMIT_BYTES], or cleared on the user's tap) and the
 *   leftovers [DownloadIntegrity.shouldSweep] already governs.
 */
object StorageSafety {

    /** App cache is trimmed back to this at start, oldest first. */
    const val CACHE_LIMIT_BYTES = 256L * 1024L * 1024L

    enum class Bucket {
        LIBRARY, TIKTOK, VIDEO, PARTIAL, QUARANTINE, ORPHAN_TEMP,
        CACHE, OTHER,
    }

    /** One scanned file. [bucket] is where it was found. */
    data class Entry(
        val name: String,
        val sizeBytes: Long,
        val lastModifiedMs: Long,
        val bucket: Bucket,
    )

    data class BucketTotal(val count: Int = 0, val bytes: Long = 0L)

    data class Summary(
        val totals: Map<Bucket, BucketTotal>,
    ) {
        fun total(bucket: Bucket): BucketTotal =
            totals[bucket] ?: BucketTotal()

        val totalCount: Int get() = totals.values.sumOf { it.count }
        val totalBytes: Long get() = totals.values.sumOf { it.bytes }
    }

    /**
     * Which bucket a file really belongs to: leftover patterns win
     * over the folder it sits in (a .part inside the music folder is
     * a partial, not library), except inside the cache, where
     * everything is cache however it is named.
     */
    fun classify(name: String, foundIn: Bucket): Bucket = when {
        foundIn == Bucket.CACHE -> Bucket.CACHE
        DownloadIntegrity.isPartFile(name) -> Bucket.PARTIAL
        DownloadIntegrity.isQuarantineFile(name) -> Bucket.QUARANTINE
        DownloadIntegrity.isOrphanTempFile(name) -> Bucket.ORPHAN_TEMP
        isLeftoverReportFile(name) -> Bucket.ORPHAN_TEMP
        else -> foundIn
    }

    /**
     * v4.01 report-only leftover patterns: remix/import/
     * metadata temps left by process death were counted as
     * library. Reporting only — deliberately NOT added to
     * DownloadIntegrity's sweep regex, so nothing new is
     * ever deleted (zero deletion).
     */
    fun isLeftoverReportFile(name: String): Boolean =
        LEFTOVER_REPORT_FILE.matches(name.lowercase())

    private val LEFTOVER_REPORT_FILE = Regex(
        """(remix-pcm-|\.import-|\.metadata-).+\.tmp$""",
    )

    /** Count each entry once, under its classified bucket. */
    fun summarize(entries: List<Entry>): Summary {
        val totals = mutableMapOf<Bucket, BucketTotal>()
        for (entry in entries) {
            val bucket = classify(entry.name, entry.bucket)
            val old = totals[bucket] ?: BucketTotal()
            totals[bucket] = BucketTotal(
                count = old.count + 1,
                bytes = old.bytes + entry.sizeBytes.coerceAtLeast(0L),
            )
        }
        return Summary(totals)
    }

    /**
     * Oldest-first list of cache entries to delete so the cache
     * fits [limitBytes]. Empty when already under the limit.
     * Deterministic: age, then name. Only ever fed cache entries
     * by callers; finished audio is never a cache entry.
     */
    fun cacheTrimPlan(
        cacheEntries: List<Entry>,
        limitBytes: Long = CACHE_LIMIT_BYTES,
    ): List<Entry> {
        var remaining = cacheEntries.sumOf {
            it.sizeBytes.coerceAtLeast(0L)
        }
        if (remaining <= limitBytes) return emptyList()
        val plan = mutableListOf<Entry>()
        val oldestFirst = cacheEntries.sortedWith(
            compareBy<Entry> { it.lastModifiedMs }.thenBy { it.name },
        )
        for (entry in oldestFirst) {
            if (remaining <= limitBytes) break
            plan += entry
            remaining -= entry.sizeBytes.coerceAtLeast(0L)
        }
        return plan
    }

    /**
     * Scan [roots] (folder to bucket) once each. An earlier root
     * claims its subtree: pass the TikTok folder before the music
     * folder and TikTok files are counted as TikTok only, never
     * again as library. Symlinked directories are never followed
     * out of a root. Call off the main thread: this walks the
     * library.
     */
    fun scan(roots: List<Pair<File, Bucket>>): Summary =
        summarize(scanEntries(roots))

    fun scanEntries(roots: List<Pair<File, Bucket>>): List<Entry> {
        val entries = mutableListOf<Entry>()
        val scannedRoots = mutableListOf<String>()
        for ((root, bucket) in roots) {
            val rootPath = runCatching { root.canonicalPath }
                .getOrNull() ?: continue
            if (scannedRoots.any {
                    rootPath == it || rootPath.startsWith("$it/")
                }
            ) {
                continue
            }
            val claimed = scannedRoots.toList()
            scannedRoots += rootPath
            walkFiles(root, claimed) { file ->
                entries += Entry(
                    name = file.name,
                    sizeBytes = file.length(),
                    lastModifiedMs = file.lastModified(),
                    bucket = bucket,
                )
            }
        }
        return entries
    }

    /**
     * Trim the cache roots back to [limitBytes], oldest files
     * first. Returns bytes actually freed (successful deletes
     * only). The roots themselves and anything outside them —
     * including symlink targets — are never touched.
     */
    fun trimCache(
        cacheRoots: List<File>,
        limitBytes: Long = CACHE_LIMIT_BYTES,
    ): Long {
        val files = cacheFiles(cacheRoots)
        val entries = files.map {
            Entry(it.name, it.length(), it.lastModified(), Bucket.CACHE)
        }
        // Plan is by name+age; map back through the same ordering
        // so same-named files in different subfolders stay distinct.
        val plan = cacheTrimPlan(entries, limitBytes)
        if (plan.isEmpty()) return 0L
        val byKey = files.groupBy {
            Triple(it.name, it.length(), it.lastModified())
        }.mapValues { it.value.toMutableList() }
        var freed = 0L
        for (entry in plan) {
            val candidates = byKey[
                Triple(entry.name, entry.sizeBytes, entry.lastModifiedMs)
            ] ?: continue
            val file = candidates.firstOrNull() ?: continue
            candidates.remove(file)
            if (isInsideAny(file, cacheRoots) && file.delete()) {
                freed += entry.sizeBytes.coerceAtLeast(0L)
            }
        }
        return freed
    }

    /**
     * Clear the *contents* of the cache roots (the user's Clear
     * Cache tap). Roots stay in place, symlink targets outside the
     * cache are never followed, and the returned bytes are what
     * was actually deleted — not the pre-clear estimate.
     */
    fun clearCacheContents(cacheRoots: List<File>): Long {
        var freed = 0L
        for (root in cacheRoots) {
            val children = runCatching { root.listFiles() }
                .getOrNull() ?: continue
            for (child in children) {
                freed += deleteInsideCache(child, cacheRoots)
            }
        }
        return freed
    }

    private fun deleteInsideCache(file: File, roots: List<File>): Long {
        if (Files.isSymbolicLink(file.toPath())) {
            // Delete the link itself only, never its target.
            file.delete()
            return 0L
        }
        if (!isInsideAny(file, roots)) return 0L
        if (file.isDirectory) {
            var freed = 0L
            runCatching { file.listFiles() }.getOrNull()
                ?.forEach { freed += deleteInsideCache(it, roots) }
            file.delete()
            return freed
        }
        val size = file.length().coerceAtLeast(0L)
        return if (file.delete()) size else 0L
    }

    private fun cacheFiles(cacheRoots: List<File>): List<File> {
        val files = mutableListOf<File>()
        val seenRoots = mutableListOf<String>()
        for (root in cacheRoots) {
            val rootPath = runCatching { root.canonicalPath }
                .getOrNull() ?: continue
            if (seenRoots.any {
                    rootPath == it || rootPath.startsWith("$it/")
                }
            ) {
                continue
            }
            val claimed = seenRoots.toList()
            seenRoots += rootPath
            walkFiles(root, claimed) { files += it }
        }
        return files
    }

    /**
     * Depth-first file walk that never follows symlinked dirs and
     * prunes subtrees an earlier root already claimed.
     */
    private fun walkFiles(
        root: File,
        claimedRoots: List<String> = emptyList(),
        onFile: (File) -> Unit,
    ) {
        if (!root.exists()) return
        if (root.isFile) {
            if (!Files.isSymbolicLink(root.toPath())) onFile(root)
            return
        }
        fun claimed(file: File): Boolean {
            if (claimedRoots.isEmpty()) return false
            val path = runCatching { file.canonicalPath }
                .getOrNull() ?: return false
            return claimedRoots.any {
                path == it || path.startsWith("$it/")
            }
        }
        val stack = ArrayDeque<File>()
        stack.addLast(root)
        while (stack.isNotEmpty()) {
            val dir = stack.removeLast()
            val children = runCatching { dir.listFiles() }
                .getOrNull() ?: continue
            for (child in children) {
                if (Files.isSymbolicLink(child.toPath())) continue
                if (claimed(child)) continue
                if (child.isDirectory) {
                    stack.addLast(child)
                } else if (child.isFile) {
                    onFile(child)
                }
            }
        }
    }

    private fun isInsideAny(file: File, roots: List<File>): Boolean {
        val path = runCatching { file.canonicalPath }
            .getOrNull() ?: return false
        return roots.any { root ->
            val rootPath = runCatching { root.canonicalPath }
                .getOrNull() ?: return@any false
            path == rootPath || path.startsWith("$rootPath/")
        }
    }
}
