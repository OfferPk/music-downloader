package com.offerpk.musicdownloader.data

import java.security.MessageDigest

/**
 * Pure planning for "Import existing audio folder" (v2.76).
 *
 * The Android side (LibraryImportEngine) only scans a SAF folder and
 * reads metadata/artwork into [ImportCandidate]s; every decision the
 * preview shows — category guess, manual assignment, duplicate
 * skipping, counts — is made here, with no Android types, so it is
 * unit-tested on the JVM.
 *
 * Safety rules baked into the plan:
 * - a candidate that duplicates a library track (same normalised
 *   title + artist + duration, same SAF uri, or same import hash)
 *   is skipped, never imported twice;
 * - a candidate that duplicates an earlier candidate in the same
 *   scan is skipped the same way;
 * - empty files and non-audio files are skipped with a reason the
 *   preview can count;
 * - the plan never says "move" or "delete": importing either copies
 *   the audio into the app's own Music/MusicDownloader/<section>
 *   folder or references the original in place. The original file
 *   is never moved, renamed or deleted by an import.
 */

/** How an imported track's audio is kept. */
enum class ImportMode {
    /**
     * Copy the audio into Music/MusicDownloader/<section>. Uses
     * extra storage, but the track keeps playing even if the
     * original folder is later moved or deleted.
     */
    COPY,

    /**
     * Keep the original file where it is and store only its SAF
     * uri. Uses no extra storage, but the track stops playing if
     * the original is moved/deleted or folder access is revoked.
     */
    REFERENCE,
}

/** Why a scanned file will not be imported. */
enum class ImportSkipReason {
    DUPLICATE_EXISTING,
    DUPLICATE_IN_SCAN,
    UNSUPPORTED,
    EMPTY,
}

/** One audio file found by the folder scan, metadata already read. */
data class ImportCandidate(
    /** SAF document uri string; also the stored path in REFERENCE mode. */
    val uri: String,
    val displayName: String,
    /** Path inside the chosen folder, e.g. "Naat/track.mp3". */
    val relativePath: String,
    val mimeType: String?,
    val sizeBytes: Long,
    /** Tag title, or the file name without extension when untagged. */
    val title: String,
    /** Tag artist/album-artist, or "" when untagged. */
    val artist: String,
    val album: String? = null,
    val genre: String? = null,
    val releaseYear: Int? = null,
    /** Tag duration in seconds; 0 when the tag carried none. */
    val durationSec: Long = 0L,
    /** True when embedded cover art was found during the scan. */
    val hasArtwork: Boolean = false,
    /** False when the metadata reader could not open the file. */
    val metadataReadable: Boolean = true,
) {
    /** Category the classifier guesses from title/artist/folder path. */
    val guessedCategory: ContentCategory
        get() = ContentCategoryClassifier.classify(
            title,
            artist,
            // v4.05: genre/album are explicit evidence; a
            // generic title tagged Naat/Qawwali must not
            // fall into Songs.
            listOfNotNull(genre, album, relativePath)
                .joinToString(" "),
        )
}

/** One candidate that will be imported, with its final section. */
data class PlannedImport(
    val candidate: ImportCandidate,
    val category: ContentCategory,
    /** True when the user assigned [category] by hand. */
    val manualCategory: Boolean,
)

/** One candidate that will be skipped, and why. */
data class SkippedImport(
    val candidate: ImportCandidate,
    val reason: ImportSkipReason,
)

/** The full preview: what imports, what is skipped, exact counts. */
data class ImportPlan(
    val importable: List<PlannedImport>,
    val skipped: List<SkippedImport>,
) {
    val importCount: Int get() = importable.size
    val totalBytes: Long get() = importable.sumOf { it.candidate.sizeBytes }
    val artworkCount: Int
        get() = importable.count { it.candidate.hasArtwork }

    fun countFor(category: ContentCategory): Int =
        importable.count { it.category == category }

    fun countSkipped(reason: ImportSkipReason): Int =
        skipped.count { it.reason == reason }

    val duplicateCount: Int
        get() = countSkipped(ImportSkipReason.DUPLICATE_EXISTING) +
            countSkipped(ImportSkipReason.DUPLICATE_IN_SCAN)
}

object LibraryImportPlanner {

    /** Extensions ExoPlayer can actually play from a local file. */
    private val SUPPORTED_EXTENSIONS = setOf(
        "mp3", "m4a", "aac", "ogg", "opus", "flac", "wav",
    )

    /**
     * True for a file the app can import: a supported extension, or
     * an audio mime type whose extension is also supported (a
     * renamed video must not slip in on mime alone, and an untagged
     * ".mp3" with a generic mime must not be lost).
     */
    fun isSupportedAudio(displayName: String, mimeType: String?): Boolean {
        val ext = displayName.substringAfterLast('.', "")
            .lowercase()
        if (ext in SUPPORTED_EXTENSIONS) return true
        // No usable extension: trust a clear audio mime type.
        if (ext.isEmpty() || ext == displayName.lowercase()) {
            return mimeType?.startsWith("audio/") == true &&
                mimeType != "audio/x-ms-wma"
        }
        return false
    }

    /** Lowercase, punctuation-free, single-spaced text for matching. */
    fun normalize(text: String): String =
        text.lowercase()
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()
            .replace(Regex("\\s+"), " ")

    /**
     * Duplicate identity of a track: normalised title + artist, plus
     * duration when known (so a 3-minute and a 6-minute recording of
     * the same title are not called duplicates), else file size for
     * candidates / nothing extra for library rows.
     */
    fun trackKey(title: String, artist: String, durationSec: Long): String {
        val base = normalize(title) + "|" + normalize(artist)
        return if (durationSec > 0L) "$base|$durationSec" else base
    }

    fun candidateKey(candidate: ImportCandidate): String =
        trackKey(candidate.title, candidate.artist, candidate.durationSec)

    fun songKey(song: Song): String =
        trackKey(song.title, song.uploader, song.durationSec)

    /** v4.05: duplicate identity includes the section. */
    fun candidateKey(
        candidate: ImportCandidate,
        category: ContentCategory,
    ): String = category.name + "|" + candidateKey(candidate)

    fun songKey(song: Song, category: ContentCategory): String =
        category.name + "|" + songKey(song)

    /** Stable hash stored on imported rows for re-import dedupe. */
    fun importSourceHash(uri: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest("import:$uri".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /** True when a stored path is a SAF reference, not a real file. */
    fun isReferencePath(filePath: String): Boolean =
        filePath.startsWith("content://")

    /** Next section when the user taps a preview row's category. */
    fun nextCategory(category: ContentCategory): ContentCategory =
        ContentCategory.entries[
            (category.ordinal + 1) % ContentCategory.entries.size
        ]

    /**
     * Builds the preview plan.
     *
     * [manualCategories] maps candidate uri -> hand-assigned section
     * and always wins over the guess. [manualAll] assigns one section
     * to every importable track (the "whole folder is Naat" case);
     * a per-track entry in [manualCategories] still wins over it.
     */
    fun plan(
        candidates: List<ImportCandidate>,
        existing: List<Song>,
        manualCategories: Map<String, ContentCategory> = emptyMap(),
        manualAll: ContentCategory? = null,
    ): ImportPlan {
        val existingKeys = existing.mapNotNullTo(HashSet()) { song ->
            ContentCategory.parseStrict(song.category)
                ?.let { songKey(song, it) }
        }
        // Base (title+artist) keys, for the duration-unknown case:
        // a candidate whose tag carried no duration still duplicates
        // a library track with the same title+artist, and the same
        // holds the other way round. When both durations are known
        // and differ, the full keys differ and nothing is skipped.
        val existingBaseKeys =
            existing.mapNotNullTo(HashSet()) { song ->
                ContentCategory.parseStrict(song.category)
                    ?.let {
                        it.name + "|" + trackKey(
                            song.title, song.uploader, 0L,
                        )
                    }
            }
        val existingZeroDurationBaseKeys = existing
            .filter { it.durationSec <= 0L }
            .mapNotNullTo(HashSet()) { song ->
                ContentCategory.parseStrict(song.category)
                    ?.let {
                        it.name + "|" + trackKey(
                            song.title, song.uploader, 0L,
                        )
                    }
            }
        val existingUris = existing.mapTo(HashSet()) { it.filePath }
        val existingHashes = existing.mapNotNullTo(HashSet()) {
            it.sourceHash
        }
        val seenInScan = HashSet<String>()
        val seenBaseInScan = HashSet<String>()
        val seenZeroDurationBaseInScan = HashSet<String>()
        val seenUrisInScan = HashSet<String>()
        val importable = mutableListOf<PlannedImport>()
        val skipped = mutableListOf<SkippedImport>()

        for (candidate in candidates) {
            val manual = manualCategories[candidate.uri] ?: manualAll
            val targetCategory = manual ?: candidate.guessedCategory
            fun scoped(key: String): String =
                targetCategory.name + "|" + key
            val reason = when {
                !isSupportedAudio(candidate.displayName, candidate.mimeType) ->
                    ImportSkipReason.UNSUPPORTED
                candidate.sizeBytes <= 0L -> ImportSkipReason.EMPTY
                candidate.uri in existingUris ||
                    importSourceHash(candidate.uri) in existingHashes ||
                    candidateKey(candidate, targetCategory) in existingKeys ||
                    (candidate.durationSec <= 0L &&
                        scoped(
                        trackKey(candidate.title, candidate.artist, 0L),
                    ) in existingBaseKeys) ||
                    scoped(
                        trackKey(candidate.title, candidate.artist, 0L),
                    ) in existingZeroDurationBaseKeys ->
                    ImportSkipReason.DUPLICATE_EXISTING
                candidate.uri in seenUrisInScan ||
                    candidateKey(candidate, targetCategory) in seenInScan ||
                    (candidate.durationSec <= 0L &&
                        scoped(
                        trackKey(candidate.title, candidate.artist, 0L),
                    ) in seenBaseInScan) ||
                    scoped(
                        trackKey(candidate.title, candidate.artist, 0L),
                    ) in seenZeroDurationBaseInScan ->
                    ImportSkipReason.DUPLICATE_IN_SCAN
                else -> null
            }
            if (reason != null) {
                skipped += SkippedImport(candidate, reason)
                continue
            }
            seenInScan += candidateKey(candidate, targetCategory)
            seenBaseInScan += scoped(
                trackKey(candidate.title, candidate.artist, 0L),
            )
            if (candidate.durationSec <= 0L) {
                seenZeroDurationBaseInScan += scoped(
                    trackKey(candidate.title, candidate.artist, 0L),
                )
            }
            seenUrisInScan += candidate.uri
            importable += PlannedImport(
                candidate = candidate,
                category = targetCategory,
                manualCategory = manual != null,
            )
        }
        return ImportPlan(importable, skipped)
    }

    /**
     * A display name safe to create inside the app's own folder:
     * path separators and leading dots removed, never blank.
     */
    fun safeDisplayName(displayName: String): String {
        val cleaned = displayName
            .replace('/', '_')
            .replace('\\', '_')
            .trim()
            .trimStart('.')
            .trim()
        return cleaned.ifBlank { "imported-audio.mp3" }
    }

    /** Quality badge for an imported row, e.g. "MP3". */
    fun qualityLabel(displayName: String): String {
        val ext = displayName.substringAfterLast('.', "")
            .uppercase()
        return if (ext.isBlank() || ext.length > 5) "AUDIO" else ext
    }
}
