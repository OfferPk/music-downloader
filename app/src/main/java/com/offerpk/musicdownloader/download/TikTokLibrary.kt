package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.ContentCategoryClassifier

/**
 * TikTok songs in the main library (v3.12).
 *
 * Until now a TikTok download lived only as a file in the
 * TikTok folder: no library row, so no favourite, playlist,
 * bookmarks, lyrics, resume point, play count, Android Auto
 * or section queue — and the main Library never showed it.
 * The file naming already carries everything a row needs:
 * "<title>-<15-to-20-digit TikTok video id>.mp3", in the
 * TikTok folder or its Songs/Naat/Qawwali subfolder.
 *
 * Pure planning only: which existing files still need a row
 * (one-time backfill), what title/id/section each gets, and
 * which section a fresh download belongs to. The engine does
 * the actual database and file work. Section isolation is
 * hard throughout: a file in the Naat folder is a Naat, an
 * explicit user choice always wins, and a root-folder file
 * is classified from its title — never guessed into a
 * section it does not belong to.
 */
object TikTokLibrary {

    /** Honest quality: TikTok's own audio, never upconverted. */
    const val QUALITY_LABEL = "128k MP3"

    /** Uploader shown when TikTok gives no usable name. */
    const val UPLOADER_FALLBACK = "TikTok"

    /** "<title>-<id>.mp3" or the titled "<Title> [<id>].mp3". */
    private val FILE_ID = Regex(
        """(?:-|\[)(\d{15,20})(?:\])?\.mp3$""",
        RegexOption.IGNORE_CASE,
    )

    /** True for a TikTok video id (15–20 digits, nothing else). */
    fun isTikTokVideoId(id: String?): Boolean =
        id != null && id.length in 15..20 && id.all { it.isDigit() }

    /** The TikTok video id in a downloaded file's name, or null. */
    fun videoIdFromFileName(fileName: String): String? =
        FILE_ID.find(fileName)?.groupValues?.get(1)

    /** Display title: the file name without its "-<id>.mp3" tail. */
    fun titleFromFileName(fileName: String): String {
        val stem = fileName.removeSuffix(".mp3")
            .removeSuffix(".MP3")
        val id = videoIdFromFileName(fileName)
            ?: return stem.trim()
        return stem.removeSuffix("-$id")
            .removeSuffix("[$id]")
            .trim()
            .ifBlank { "TikTok song" }
    }

    /** One mp3 found in the TikTok folder tree. */
    data class Entry(
        val path: String,
        val fileName: String,
        /** Parent folder name: "TikTok", "Songs", "Naat", … */
        val parentFolder: String,
        val sizeBytes: Long,
        val modifiedAt: Long,
    )

    /** One existing file that still needs its library row. */
    data class Planned(
        val entry: Entry,
        val videoId: String,
        val title: String,
        val category: ContentCategory,
    )

    /**
     * Section for an existing file: its subfolder decides
     * (Songs/Naat/Qawwali), a root-folder file is classified
     * from its title. A folder name that is not a section is
     * never treated as one.
     */
    fun categoryForExisting(
        parentFolder: String,
        title: String,
    ): ContentCategory =
        ContentCategory.entries
            .firstOrNull { it.folder == parentFolder }
            ?: ContentCategoryClassifier.classify(title)

    /**
     * Section for a fresh download, same order as the YouTube
     * engine: the user's explicit chip choice wins outright;
     * else an existing row's Naat/Qawwali section is kept (a
     * re-download never pulls it back into Songs); else the
     * title/uploader classifier decides.
     */
    fun resolveCategory(
        explicit: ContentCategory?,
        existingCategoryName: String?,
        title: String,
        uploader: String,
    ): ContentCategory =
        explicit
            // Strict (v4.51 Core 8): only a known
            // Naat/Qawwali row keeps its section; an
            // unknown stored value falls to the
            // classifier instead of reading as Songs
            // through a lenient parse.
            ?: existingCategoryName
                ?.let { ContentCategory.parseStrict(it) }
                ?.takeIf { it != ContentCategory.SONGS }
            ?: ContentCategoryClassifier.classify(title, uploader)

    /**
     * One-time backfill plan for TikTok songs downloaded
     * before v3.12. A file is planned only when it is a
     * non-empty mp3 whose name carries a TikTok id, and no
     * library row (live or trashed) already knows that id or
     * that exact path — so a song the user deleted into
     * trash, or one already imported another way, is never
     * resurrected or duplicated. The same id in several
     * folders plans once: a section-folder copy beats the
     * root copy, then the newest wins. Oldest first, so
     * dateAdded (the file's own modified time) keeps the
     * library order the user already knows.
     */
    fun planBackfill(
        entries: List<Entry>,
        knownVideoIds: Set<String>,
        knownPaths: Set<String>,
    ): List<Planned> {
        val candidates = entries.mapNotNull { entry ->
            if (entry.sizeBytes <= 0L) return@mapNotNull null
            if (!entry.fileName.lowercase().endsWith(".mp3")) {
                return@mapNotNull null
            }
            val videoId = videoIdFromFileName(entry.fileName)
                ?: return@mapNotNull null
            if (videoId in knownVideoIds) return@mapNotNull null
            if (entry.path in knownPaths) return@mapNotNull null
            val title = titleFromFileName(entry.fileName)
            Planned(
                entry = entry,
                videoId = videoId,
                title = title,
                category = categoryForExisting(
                    entry.parentFolder,
                    title,
                ),
            )
        }
        return candidates
            .groupBy { it.videoId }
            .values
            .map { sameSong ->
                sameSong.maxWith(
                    compareBy<Planned> {
                        // Section-folder copy beats root copy.
                        it.entry.parentFolder ==
                            it.category.folder
                    }.thenBy { it.entry.modifiedAt }
                        .thenBy { it.entry.sizeBytes },
                )
            }
            .sortedBy { it.entry.modifiedAt }
    }
}
