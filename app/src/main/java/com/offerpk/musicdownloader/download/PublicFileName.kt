package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.RelinkPlanner
import com.offerpk.musicdownloader.data.Song

/**
 * Public-folder file names carry the title (v3.11).
 *
 * A YouTube download used to be published to
 * Music/MusicDownloader/<section> as "<videoId>.mp3" — correct
 * for the app, useless in a folder browser, car USB stick or
 * another player, where the whole library read as random ids.
 * New downloads are now published as "<Title> [<videoId>].mp3":
 * the title a human recognises, plus the id in brackets so the
 * file still identifies its download exactly (relink v3.10,
 * stale category-copy relocation v2.99 and duplicate cleanup
 * all key off that id, and two different songs with the same
 * title never collide).
 *
 * The app-private file keeps its deterministic "<videoId>"
 * name: nothing about download, resume or cleanup changes.
 * Only the public copy's display name is titled.
 *
 * Existing public files are renamed only through the Library
 * Health review below: a read-only plan, the exact list, the
 * user's confirmation, one file at a time, the library row
 * updated only after the rename is verified. A file the user
 * renamed by hand (its name carries no id of this song) is
 * never touched, and a file in the wrong section folder is
 * left for the category tools, not renamed into confusion.
 */
object PublicFileName {

    /**
     * Byte budget for the whole display name. Filesystems cap
     * a name at 255 bytes; Urdu/Arabic titles cost 2-3 bytes
     * per character, so the cap is measured in UTF-8 bytes,
     * with room left for MediaStore's " (n)" collision rename.
     */
    const val MAX_NAME_BYTES = 200

    private val ILLEGAL = Regex("""[\\/:*?"<>|\u0000-\u001F\u007F]""")
    private val WHITESPACE = Regex("""\s+""")
    private val SAFE_EXTENSION = Regex("""^[a-z0-9]{1,5}$""")

    /**
     * The public display name for one download: titled with
     * its id in brackets. A blank/id-only title falls back to
     * the legacy "<id>.<ext>"; a blank id gives "<Title>.<ext>".
     * The extension is kept from the source file, sanitised.
     */
    fun displayName(
        title: String,
        idToken: String,
        extension: String,
    ): String {
        val ext = extension.lowercase().trimStart('.')
            .takeIf { SAFE_EXTENSION.matches(it) } ?: "mp3"
        val id = idToken.trim()
        val stem = safeStem(title)
        val base = when {
            stem.isBlank() || stem == id ->
                id.ifBlank { "song" }
            id.isBlank() -> stem
            else -> "$stem [$id]"
        }
        return fitBytes(base, ext)
    }

    /**
     * A title made safe for a file name: illegal and control
     * characters removed, whitespace collapsed, leading dots
     * (hidden-file marker) and trailing dots/spaces (Windows/
     * FAT-hostile on car USB) stripped. Urdu script and other
     * real title characters are kept exactly.
     */
    fun safeStem(title: String): String {
        var stem = ILLEGAL.replace(
            MetadataCleaner.cleanTitle(title), " ",
        )
        stem = WHITESPACE.replace(stem, " ").trim()
        stem = stem.trimStart('.').trim()
        stem = stem.trimEnd('.', ' ')
        return stem
    }

    /**
     * Stem for a derived file (remix / silence-trimmed,
     * v4.39): the title through [safeStem], so an Urdu
     * title keeps its Urdu script instead of being
     * stripped to a blank fallback, plus the localized
     * suffix in brackets. [fallback] is the localized
     * word for a title with nothing file-safe in it.
     * Byte-fitted like every other name here, suffix
     * kept whole.
     */
    fun derivedStem(
        title: String,
        suffix: String,
        fallback: String,
    ): String {
        val cleanSuffix = safeStem(suffix)
        val base = safeStem(title).ifBlank { fallback }
        val full = if (cleanSuffix.isBlank()) {
            base
        } else {
            "$base ($cleanSuffix)"
        }
        if (full.toByteArray(Charsets.UTF_8).size <=
            MAX_NAME_BYTES
        ) {
            return full
        }
        val suffixPart = if (cleanSuffix.isBlank()) {
            ""
        } else {
            " ($cleanSuffix)"
        }
        val budget = MAX_NAME_BYTES -
            suffixPart.toByteArray(Charsets.UTF_8).size
        return truncateUtf8(base, budget)
            .trimEnd('.', ' ') + suffixPart
    }

    /** Truncate [base] so "<base>.<ext>" fits the byte budget. */
    private fun fitBytes(base: String, ext: String): String {
        val suffix = ".$ext"
        val budget = MAX_NAME_BYTES -
            suffix.toByteArray(Charsets.UTF_8).size
        if (base.toByteArray(Charsets.UTF_8).size <= budget) {
            return base + suffix
        }
        // The bracket id is the identity: keep it whole and
        // shorten only the title in front of it.
        val bracket = Regex("""^(.*) \[([^\]]+)]$""").find(base)
        if (bracket != null) {
            val idPart = " [${bracket.groupValues[2]}]"
            val titleBudget = budget -
                idPart.toByteArray(Charsets.UTF_8).size
            if (titleBudget > 0) {
                val title = truncateUtf8(
                    bracket.groupValues[1], titleBudget,
                ).trimEnd('.', ' ')
                if (title.isNotBlank()) {
                    return title + idPart + suffix
                }
            }
            return bracket.groupValues[2] + suffix
        }
        return truncateUtf8(base, budget).trimEnd('.', ' ') +
            suffix
    }

    /**
     * Longest prefix of [text] within [maxBytes] UTF-8 bytes,
     * never splitting a surrogate pair.
     */
    fun truncateUtf8(text: String, maxBytes: Int): String {
        if (maxBytes <= 0) return ""
        var bytes = 0
        var end = 0
        while (end < text.length) {
            val cp = text.codePointAt(end)
            val charCount = Character.charCount(cp)
            val byteCount = String(
                Character.toChars(cp),
            ).toByteArray(Charsets.UTF_8).size
            if (bytes + byteCount > maxBytes) break
            bytes += byteCount
            end += charCount
        }
        return text.substring(0, end)
    }
}

/** One public file proposed for a title rename. */
data class PublicRename(
    val song: Song,
    val currentName: String,
    val desiredName: String,
)

/**
 * Read-only plan for renaming existing public files to their
 * titles (v3.11). Pure: the caller shows the exact list, the
 * user confirms, and only then is any file renamed.
 */
object PublicRenamePlanner {

    /**
     * Songs whose library file sits in the public
     * Music/MusicDownloader/<its own section> folder under a
     * name that carries this song's id (legacy bare id,
     * "(n)" rename, stale bracket title, or "<title>-<id>")
     * but is not already the desired titled name.
     *
     * Skipped, always: trashed songs, reference imports,
     * app-private files, files in another section's folder or
     * the neutral root, files whose name carries no id of
     * this song (renamed by hand — the user's name wins), and
     * files already carrying the desired name. A path more
     * than one row points at (duplicate or trashed, v3.28) is
     * also skipped entirely: renaming it and updating only
     * this row would leave the other row pointing at the old
     * name. Callers pass every row, trashed included.
     */
    fun plan(songs: List<Song>): List<PublicRename> {
        val pathCounts = songs.groupingBy { it.filePath }
            .eachCount()
        val seenPaths = HashSet<String>()
        val renames = mutableListOf<PublicRename>()
        for (song in songs) {
            if (song.trashedAt != null) continue
            if (song.filePath.startsWith("content://")) continue
            if ((pathCounts[song.filePath] ?: 0) > 1) continue
            if (!seenPaths.add(song.filePath)) continue
            // Unknown section (v4.51 Core 8): skipped,
            // never renamed as if it sat in Songs.
            val category =
                ContentCategory.parseStrict(song.category)
                    ?: continue
            if (!isPublicSectionPath(song.filePath, category)) {
                continue
            }
            val currentName = song.filePath
                .substringAfterLast('/')
            if (!carriesSongId(currentName, song.videoId)) {
                continue
            }
            val desired = PublicFileName.displayName(
                title = song.title,
                idToken = song.videoId,
                extension = currentName
                    .substringAfterLast('.', ""),
            )
            if (desired == currentName) continue
            renames += PublicRename(song, currentName, desired)
        }
        return renames.sortedBy { it.song.title.lowercase() }
    }

    /**
     * True for ".../Music/MusicDownloader/<section>/<file>"
     * where <section> is [category]'s folder. The private
     * app folder (Android/data/.../files/Music/...) never
     * matches: its MusicDownloader sits under "files", and
     * renaming private files is not this feature.
     */
    fun isPublicSectionPath(
        path: String,
        category: ContentCategory,
    ): Boolean {
        val parts = path.split('/').filter { it.isNotEmpty() }
        if (parts.size < 4) return false
        val file = parts.last()
        if (file.isBlank()) return false
        if (parts[parts.size - 2] != category.folder) return false
        if (parts[parts.size - 3] != "MusicDownloader") return false
        if (parts[parts.size - 4] != "Music") return false
        // App-private storage: .../Android/data/<pkg>/files/...
        if ("Android" in parts && "data" in parts) return false
        return true
    }

    /**
     * True when [fileName] is a name this app wrote for the
     * download [videoId]: bare id, bracket id, "<title>-<id>",
     * each with an optional MediaStore " (n)" suffix.
     */
    fun carriesSongId(fileName: String, videoId: String): Boolean {
        if (videoId.isBlank()) return false
        if (RelinkPlanner.videoIdInName(fileName) == videoId) {
            return true
        }
        return CategoryCopyGuard.matchesDownload(fileName, videoId)
    }
}
