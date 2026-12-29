package com.offerpk.musicdownloader.data

/**
 * Storage analyzer (v2.85): a read-only breakdown of where the
 * library's bytes sit — by section (Songs / Naat / Qawwali), by
 * file format, by age and by size bucket — plus the largest
 * tracks, a cache-cleanup preview and an explicitly-selected
 * delete plan.
 *
 * Safety rules, in one place:
 * - Building a report changes nothing: no row is removed and no
 *   file is touched. Sizes the caller could not measure (missing
 *   file, reference import) stay unknown and are never folded
 *   into a size total as zero or as a guess.
 * - The cache preview only ever describes entries the caller
 *   scanned inside the app cache roots; finished audio is never
 *   a cache entry and never appears here.
 * - The delete plan contains exactly the tracks the user ticked
 *   — no "delete everything large/old" shortcut exists. A
 *   reference-imported track frees no audio bytes, because its
 *   original file belongs to the user and is never deleted.
 * - Everything here is pure and side-effect free, so the screen
 *   can show exact counts before any confirmation dialog.
 */

/** How long ago a track was added to the library. */
enum class StorageAgeBucket {
    LAST_7_DAYS,
    LAST_30_DAYS,
    LAST_90_DAYS,
    LAST_YEAR,
    OLDER,
    UNKNOWN_DATE,
}

/** Which size band a track's audio file falls in. */
enum class StorageSizeBucket {
    UNDER_5_MB,
    FROM_5_TO_10_MB,
    FROM_10_TO_25_MB,
    FROM_25_TO_50_MB,
    OVER_50_MB,
    UNKNOWN_SIZE,
}

/**
 * One track as the analyzer sees it. [sizeBytes] is null when the
 * size is not known (file missing, or a reference import whose
 * original the app must not probe or delete).
 */
data class StorageTrackInput(
    val songId: Long,
    val title: String,
    /**
     * Strict section (v4.42): null when the stored value
     * is unknown — such a track is counted in the
     * unknown total only, never folded into Songs.
     */
    val category: ContentCategory?,
    val filePath: String,
    val sizeBytes: Long?,
    val dateAddedMs: Long,
    val isFavourite: Boolean = false,
    val isReference: Boolean = false,
) {
    /** Uppercase extension ("MP3", "M4A", ...) or "UNKNOWN". */
    val format: String get() = StorageAnalyzer.formatOf(filePath)

    /** Measured size, or null when unknown/invalid. */
    val knownSizeBytes: Long? get() = sizeBytes?.takeIf { it >= 0L }
}

/** Track count + measured bytes for one group. */
data class StorageTotal(
    val count: Int = 0,
    val bytes: Long = 0L,
)

/** One file format's share of the library. */
data class StorageFormatTotal(
    val format: String,
    val count: Int,
    val bytes: Long,
)

data class StorageReport(
    val totalTracks: Int,
    /** Tracks with a measured size. */
    val knownSizeCount: Int,
    /** Tracks whose size is unknown (never counted as 0). */
    val unknownSizeCount: Int,
    /** Sum of measured sizes only. */
    val totalKnownBytes: Long,
    /** Every section present, zero included. */
    val categoryTotals: Map<ContentCategory, StorageTotal>,
    /** Unknown-section tracks, outside every section. */
    val unknownCategoryTotal: StorageTotal = StorageTotal(),
    /** Largest format first (bytes, then count, then name). */
    val formatTotals: List<StorageFormatTotal>,
    /** Every age bucket present, zero included. */
    val ageTotals: Map<StorageAgeBucket, StorageTotal>,
    /** Every size bucket present, zero included. */
    val sizeTotals: Map<StorageSizeBucket, StorageTotal>,
    /** Biggest measured tracks first; zero/unknown sizes excluded. */
    val largest: List<StorageTrackInput>,
) {
    /** Whole percent of measured bytes, 0 for an empty library. */
    fun sharePercent(bytes: Long): Int =
        if (totalKnownBytes <= 0L || bytes <= 0L) {
            0
        } else {
            (bytes.coerceAtMost(totalKnownBytes) * 100L /
                totalKnownBytes).toInt()
        }
}

/** One file found inside an app cache root. */
data class CacheFileInput(
    val name: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
)

/**
 * Exactly what a confirmed cache clear would remove, shown to
 * the user before anything is deleted.
 */
data class CacheCleanupPreview(
    val count: Int,
    val bytes: Long,
    /** Oldest dated cache file, or null when none is dated. */
    val oldestModifiedMs: Long?,
    /** Newest dated cache file, or null when none is dated. */
    val newestModifiedMs: Long?,
    /** Biggest cache files first (names only, for the preview). */
    val largest: List<CacheFileInput>,
) {
    val isEmpty: Boolean get() = count == 0
}

/**
 * The exact outcome of deleting the ticked tracks, computed
 * before the confirmation dialog so it can state real numbers.
 */
data class SelectedDeletePlan(
    /** Only the explicitly selected tracks, biggest first. */
    val tracks: List<StorageTrackInput>,
    /**
     * Audio bytes actually freed: measured sizes of selected
     * non-reference tracks. Reference originals are kept, so
     * they contribute nothing here.
     */
    val audioBytesToFree: Long,
    /** Selected reference imports (entry removed, file kept). */
    val referenceCount: Int,
    /** Selected favourites, so the dialog can warn about them. */
    val favouriteCount: Int,
    /** Selected tracks whose size is unknown. */
    val unknownSizeCount: Int,
) {
    val count: Int get() = tracks.size

    /** False for an empty selection: nothing may be deleted. */
    val canDelete: Boolean get() = tracks.isNotEmpty()
}

enum class StorageOverviewKind {
    SONGS, NAAT, QAWWALI, UNKNOWN, PODCAST, CACHE,
}

data class StorageOverviewSegment(
    val kind: StorageOverviewKind,
    val bytes: Long,
    val fraction: Float,
)

object StorageAnalyzer {

    /**
     * Stacked overview (v4.00): Songs/Naat/Qawwali measured
     * library bytes + Podcast top-level files + cache.
     * Unknown-size tracks are excluded (never guessed);
     * this never feeds category totals or any delete plan.
     */
    fun overviewSegments(
        report: StorageReport,
        podcastBytes: Long,
        cacheBytes: Long,
    ): List<StorageOverviewSegment> {
        val raw = listOf(
            StorageOverviewKind.SONGS to
                (report.categoryTotals[ContentCategory.SONGS]
                    ?.bytes ?: 0L),
            StorageOverviewKind.NAAT to
                (report.categoryTotals[ContentCategory.NAAT]
                    ?.bytes ?: 0L),
            StorageOverviewKind.QAWWALI to
                (report.categoryTotals[ContentCategory.QAWWALI]
                    ?.bytes ?: 0L),
            // Unknown-section bytes get their own segment
            // (v4.42), never the Songs segment.
            StorageOverviewKind.UNKNOWN to
                report.unknownCategoryTotal.bytes,
            StorageOverviewKind.PODCAST to podcastBytes,
            StorageOverviewKind.CACHE to cacheBytes,
        ).map { (kind, bytes) -> kind to bytes.coerceAtLeast(0L) }
        val total = raw.sumOf { it.second.toDouble() }
        return raw.map { (kind, bytes) ->
            StorageOverviewSegment(
                kind = kind,
                bytes = bytes,
                fraction = if (total <= 0.0) {
                    0f
                } else {
                    (bytes.toDouble() / total).toFloat()
                        .coerceIn(0f, 1f)
                },
            )
        }
    }


    const val MB_BYTES: Long = 1024L * 1024L
    const val DAY_MS: Long = 24L * 60L * 60L * 1000L
    const val DEFAULT_LARGEST_LIMIT: Int = 20

    /**
     * File format from the path's extension, uppercase. Query or
     * fragment tails (content URIs) and extension-less or odd
     * names are "UNKNOWN" rather than a guessed format.
     */
    fun formatOf(filePath: String): String {
        val clean = filePath.trim()
            .substringBefore('?')
            .substringBefore('#')
        val name = clean.substringAfterLast('/')
        val dot = name.lastIndexOf('.')
        if (dot <= 0 || dot == name.lastIndex) return "UNKNOWN"
        val extension = name.substring(dot + 1).lowercase()
        if (extension.length !in 1..5 ||
            !extension.all { it.isLetterOrDigit() }
        ) {
            return "UNKNOWN"
        }
        return extension.uppercase()
    }

    /**
     * Age band for [dateAddedMs]. A missing (<= 0) or future date
     * (clock moved) is UNKNOWN_DATE, never silently "new".
     */
    fun ageBucket(dateAddedMs: Long, nowMs: Long): StorageAgeBucket {
        if (dateAddedMs <= 0L || dateAddedMs > nowMs) {
            return StorageAgeBucket.UNKNOWN_DATE
        }
        val ageMs = nowMs - dateAddedMs
        return when {
            ageMs <= 7L * DAY_MS -> StorageAgeBucket.LAST_7_DAYS
            ageMs <= 30L * DAY_MS -> StorageAgeBucket.LAST_30_DAYS
            ageMs <= 90L * DAY_MS -> StorageAgeBucket.LAST_90_DAYS
            ageMs <= 365L * DAY_MS -> StorageAgeBucket.LAST_YEAR
            else -> StorageAgeBucket.OLDER
        }
    }

    /** Size band for a measured size; null/negative is unknown. */
    fun sizeBucket(sizeBytes: Long?): StorageSizeBucket {
        val size = sizeBytes?.takeIf { it >= 0L }
            ?: return StorageSizeBucket.UNKNOWN_SIZE
        return when {
            size < 5L * MB_BYTES -> StorageSizeBucket.UNDER_5_MB
            size < 10L * MB_BYTES ->
                StorageSizeBucket.FROM_5_TO_10_MB
            size < 25L * MB_BYTES ->
                StorageSizeBucket.FROM_10_TO_25_MB
            size < 50L * MB_BYTES ->
                StorageSizeBucket.FROM_25_TO_50_MB
            else -> StorageSizeBucket.OVER_50_MB
        }
    }

    /**
     * Full breakdown of [tracks] as of [nowMs]. Duplicate song
     * ids are counted once (first row wins), so a doubled input
     * can never double-count storage.
     */
    fun analyze(
        tracks: List<StorageTrackInput>,
        nowMs: Long,
        largestLimit: Int = DEFAULT_LARGEST_LIMIT,
    ): StorageReport {
        val unique = tracks.distinctBy { it.songId }

        fun totalsBy(
            keyOf: (StorageTrackInput) -> Any?,
        ): Map<Any, StorageTotal> {
            val totals = mutableMapOf<Any, StorageTotal>()
            for (track in unique) {
                // A null key (unknown section) belongs to
                // no group here; it is totalled separately.
                val key = keyOf(track) ?: continue
                val old = totals[key] ?: StorageTotal()
                totals[key] = StorageTotal(
                    count = old.count + 1,
                    bytes = old.bytes + (track.knownSizeBytes ?: 0L),
                )
            }
            return totals
        }

        val byCategory = totalsBy { it.category }
        val byAge = totalsBy { ageBucket(it.dateAddedMs, nowMs) }
        val bySize = totalsBy { sizeBucket(it.knownSizeBytes) }
        val byFormat = totalsBy { it.format }

        val known = unique.filter { it.knownSizeBytes != null }
        val largest = known
            .filter { (it.knownSizeBytes ?: 0L) > 0L }
            .sortedWith(
                compareByDescending<StorageTrackInput> {
                    it.knownSizeBytes ?: 0L
                }.thenBy { it.title.lowercase() }
                    .thenBy { it.songId },
            )
            .take(largestLimit.coerceAtLeast(0))

        return StorageReport(
            totalTracks = unique.size,
            knownSizeCount = known.size,
            unknownSizeCount = unique.size - known.size,
            totalKnownBytes = known.sumOf { it.knownSizeBytes ?: 0L },
            categoryTotals = ContentCategory.entries.associateWith {
                byCategory[it] ?: StorageTotal()
            },
            unknownCategoryTotal = StorageTotal(
                count = unique.count { it.category == null },
                bytes = unique
                    .filter { it.category == null }
                    .sumOf { it.knownSizeBytes ?: 0L },
            ),
            formatTotals = byFormat.entries
                .map { (format, total) ->
                    StorageFormatTotal(
                        format = format as String,
                        count = total.count,
                        bytes = total.bytes,
                    )
                }
                .sortedWith(
                    compareByDescending<StorageFormatTotal> { it.bytes }
                        .thenByDescending { it.count }
                        .thenBy { it.format },
                ),
            ageTotals = StorageAgeBucket.entries.associateWith {
                byAge[it] ?: StorageTotal()
            },
            sizeTotals = StorageSizeBucket.entries.associateWith {
                bySize[it] ?: StorageTotal()
            },
            largest = largest,
        )
    }

    /**
     * Preview of clearing the cache entries the caller scanned
     * inside the app cache roots. Negative sizes clamp to 0;
     * undated files (<= 0) do not set the oldest/newest marks.
     */
    fun cachePreview(
        files: List<CacheFileInput>,
        largestLimit: Int = 5,
    ): CacheCleanupPreview {
        val dated = files.map { it.lastModifiedMs }
            .filter { it > 0L }
        return CacheCleanupPreview(
            count = files.size,
            bytes = files.sumOf { it.sizeBytes.coerceAtLeast(0L) },
            oldestModifiedMs = dated.minOrNull(),
            newestModifiedMs = dated.maxOrNull(),
            largest = files
                .sortedWith(
                    compareByDescending<CacheFileInput> {
                        it.sizeBytes.coerceAtLeast(0L)
                    }.thenBy { it.name.lowercase() },
                )
                .take(largestLimit.coerceAtLeast(0)),
        )
    }

    /**
     * Plan for deleting exactly [selectedIds] — nothing else can
     * enter the plan, however large or old an unticked track is.
     * Unknown ids are ignored and duplicates collapse.
     */
    fun planSelectedDelete(
        tracks: List<StorageTrackInput>,
        selectedIds: Set<Long>,
    ): SelectedDeletePlan {
        val selected = tracks
            .distinctBy { it.songId }
            .filter { it.songId in selectedIds }
            .sortedWith(
                compareByDescending<StorageTrackInput> {
                    it.knownSizeBytes ?: 0L
                }.thenBy { it.title.lowercase() }
                    .thenBy { it.songId },
            )
        return SelectedDeletePlan(
            tracks = selected,
            audioBytesToFree = selected
                .filterNot { it.isReference }
                .sumOf { it.knownSizeBytes ?: 0L },
            referenceCount = selected.count { it.isReference },
            favouriteCount = selected.count { it.isFavourite },
            unknownSizeCount = selected.count {
                it.knownSizeBytes == null
            },
        )
    }
}
