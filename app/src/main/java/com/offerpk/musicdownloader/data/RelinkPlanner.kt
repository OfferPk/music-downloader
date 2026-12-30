package com.offerpk.musicdownloader.data

/**
 * Relink missing songs / orphan files (v3.10).
 *
 * A song goes "missing" when its audio file is moved or renamed
 * outside the app, or when the public copy survives but the row
 * points at a private path that is gone (or the other way round).
 * The row — favourite, playlists, bookmarks, lyrics, play count —
 * is all still there; only the path is wrong. An "orphan" is the
 * mirror image: an audio file sitting in one of the app's own
 * folders that no library row (trashed rows included) points at.
 *
 * This planner pairs the two, read-only. It never moves, renames
 * or deletes a file and never writes a row: the screen shows the
 * exact pairs, the user confirms, and only then does the caller
 * update the stored path of each confirmed song. A file that is
 * not paired stays exactly where it is.
 *
 * Pairing rules, strongest first:
 *  1. Exact id: the file name carries the song's videoId — the
 *     legacy "<videoId>.mp3", MediaStore's "<videoId> (1).mp3"
 *     rename, or the titled "Title [videoId].mp3" form.
 *  2. Unique title: the file name (id token and "(n)" suffix
 *     stripped) normalises to the song's title, and that title
 *     is unique among the missing songs of the section AND the
 *     candidate files. An ambiguous title pairs nothing — a
 *     wrong guess would play a different recording under this
 *     row's favourite/playlists, so ambiguity is reported, not
 *     resolved by guessing.
 *
 * Section isolation is a hard rule, not a preference: a file in
 * the Naat folder never relinks a Songs row (or any cross-section
 * pair), because the library would then play a Naat-folder file
 * inside Songs and folder browsers would mix sections. A file in
 * the neutral MusicDownloader root (no section folder) may
 * relink any section — it sits in no section — but a same-section
 * copy is always preferred when both exist.
 *
 * One file relinks at most one song and one song takes at most
 * one file. Extra copies (private + public) stay orphaned and
 * listed; nothing is deleted to tidy up.
 */

/** One audio file found in an app folder, referenced by no row. */
data class OrphanFile(
    val path: String,
    val displayName: String,
    val sizeBytes: Long,
    /**
     * Section of the folder it sits in, or null for the neutral
     * MusicDownloader root. Null-section orphans can relink a
     * missing song but are never imported as new songs: their
     * section is unknown and guessing it could mix sections.
     */
    val folderCategory: ContentCategory?,
) {
    /** Video id carried by the file name, if it carries one. */
    val fileVideoId: String?
        get() = RelinkPlanner.videoIdInName(displayName)

    /** Human title from the file name (id token stripped). */
    val fileTitle: String
        get() = RelinkPlanner.titleInName(displayName)
}

enum class RelinkReason {
    /** File name carries the song's exact videoId. */
    EXACT_ID,

    /** File name is the song's unique title in its section. */
    UNIQUE_TITLE,
}

/** One proposed pair: point [song]'s row at [orphan]'s file. */
data class RelinkMatch(
    val song: Song,
    val orphan: OrphanFile,
    val reason: RelinkReason,
)

data class RelinkPlan(
    /** Proposed pairs, exact-id first, then title order. */
    val matches: List<RelinkMatch>,
    /** Missing songs no file could be paired with. */
    val unmatchedMissing: List<Song>,
    /** Orphan files not paired with any missing song. */
    val unmatchedOrphans: List<OrphanFile>,
    /**
     * Unmatched orphans that may be imported as new songs: they
     * sit in a section folder (so their section is known, never
     * guessed) and their file-name id is not already a library
     * song. A spare copy of a present song stays listed in
     * [unmatchedOrphans] but is never importable — importing it
     * would duplicate the row. The import action re-checks
     * against a fresh scan before adding anything.
     */
    val importableOrphans: List<OrphanFile> = emptyList(),
) {

    val totalMatchBytes: Long
        get() = matches.sumOf { it.orphan.sizeBytes }
}

object RelinkPlanner {

    private val AUDIO_EXTENSIONS = setOf(
        "mp3", "m4a", "aac", "ogg", "opus", "flac", "wav",
    )

    /** "[dQw4w9WgXcQ]" at the end of a titled file name. */
    private val BRACKET_ID = Regex("""\[([A-Za-z0-9_-]{11})]\s*$""")

    /** MediaStore collision rename: "name (1)", "name (12)". */
    private val COPY_SUFFIX = Regex("""\s*\(\d+\)\s*$""")

    /** A bare YouTube-style id: exactly 11 id characters. */
    private val BARE_ID = Regex("""^[A-Za-z0-9_-]{11}$""")

    fun isAudioName(displayName: String): Boolean =
        displayName.substringAfterLast('.', "").lowercase() in
            AUDIO_EXTENSIONS

    /** File name without its extension. */
    fun baseName(displayName: String): String =
        displayName.substringBeforeLast('.', displayName)

    /**
     * The video id a file name carries, or null: the bracket
     * form "Title [id]", the legacy bare "id", or either with a
     * MediaStore " (n)" collision suffix. A title that merely
     * contains an 11-character word carries no id.
     */
    fun videoIdInName(displayName: String): String? {
        val base = COPY_SUFFIX.replace(baseName(displayName), "")
            .trim()
        BRACKET_ID.find(base)?.let { return it.groupValues[1] }
        return base.takeIf { BARE_ID.matches(it) }
    }

    /**
     * Human title in a file name: bracket id and "(n)" suffix
     * stripped. A bare-id name has no title and returns "".
     */
    fun titleInName(displayName: String): String {
        var base = COPY_SUFFIX.replace(baseName(displayName), "")
            .trim()
        base = BRACKET_ID.replace(base, "").trim()
        base = COPY_SUFFIX.replace(base, "").trim()
        if (BARE_ID.matches(base)) return ""
        return base
    }

    /**
     * Builds the read-only plan.
     *
     * [missingSongs] are library rows whose file is gone;
     * [orphans] are audio files in the app's folders;
     * [referencedPaths] is every path any row (trashed included)
     * points at, re-checked here so a stale scan can never pair
     * a file that is back in use; [libraryVideoIds] keeps an
     * orphan whose id already has a (present) row out of the
     * importable list.
     */
    fun plan(
        missingSongs: List<Song>,
        orphans: List<OrphanFile>,
        referencedPaths: Set<String>,
        libraryVideoIds: Set<String> = emptySet(),
    ): RelinkPlan {
        val candidates = orphans.filter { orphan ->
            orphan.sizeBytes > 0L &&
                isAudioName(orphan.displayName) &&
                orphan.path !in referencedPaths
        }.distinctBy { it.path }

        val missing = missingSongs
            .filter { it.trashedAt == null }
            .distinctBy { it.id }

        val usedPaths = HashSet<String>()
        val matchedSongIds = HashSet<Long>()
        val matches = mutableListOf<RelinkMatch>()

        fun sectionAllows(song: Song, orphan: OrphanFile): Boolean {
            // Unknown section (v4.51 Core 8): never
            // relinked. Reading it as Songs could pair
            // a Songs-folder (or neutral-root) file
            // onto a row whose real section is not
            // known, mixing sections by guesswork. The
            // row stays listed as unmatched instead.
            val section =
                ContentCategory.parseStrict(song.category)
                    ?: return false
            val folder = orphan.folderCategory ?: return true
            return folder == section
        }

        // Pass 1: exact videoId in the file name. Same-section
        // folder beats the neutral root; path order breaks ties
        // so the plan is deterministic.
        for (song in missing.sortedBy { it.title.lowercase() }) {
            if (song.videoId.isBlank()) continue
            val pick = candidates
                .filter { orphan ->
                    orphan.path !in usedPaths &&
                        orphan.fileVideoId == song.videoId &&
                        sectionAllows(song, orphan)
                }
                .sortedWith(
                    compareBy<OrphanFile>(
                        { it.folderCategory == null },
                        { it.path },
                    ),
                )
                .firstOrNull() ?: continue
            usedPaths += pick.path
            matchedSongIds += song.id
            matches += RelinkMatch(song, pick, RelinkReason.EXACT_ID)
        }

        // Pass 2: unique title within the section. The title
        // must be unique among still-unmatched missing songs of
        // that section and among still-unused candidate files
        // that could serve it; otherwise nothing is paired.
        val remaining = missing.filter { it.id !in matchedSongIds }
        val titleCounts = remaining.groupingBy { song ->
            ContentCategory.parseStrict(song.category) to
                LibraryImportPlanner.normalize(song.title)
        }.eachCount()
        for (song in remaining.sortedBy { it.title.lowercase() }) {
            // Unknown section skips title relink too
            // (v4.51 Core 8), same rule as exact id.
            val category =
                ContentCategory.parseStrict(song.category)
                    ?: continue
            val wanted = LibraryImportPlanner.normalize(song.title)
            if (wanted.isEmpty()) continue
            if ((titleCounts[category to wanted] ?: 0) != 1) continue
            val options = candidates.filter { orphan ->
                orphan.path !in usedPaths &&
                    sectionAllows(song, orphan) &&
                    LibraryImportPlanner.normalize(orphan.fileTitle) ==
                    wanted
            }
            if (options.size != 1) continue
            val pick = options.single()
            usedPaths += pick.path
            matchedSongIds += song.id
            matches += RelinkMatch(
                song, pick, RelinkReason.UNIQUE_TITLE,
            )
        }

        val unmatchedOrphans = candidates
            .filter { it.path !in usedPaths }
            .sortedWith(
                compareBy<OrphanFile>(
                    { it.folderCategory?.ordinal ?: Int.MAX_VALUE },
                    { it.displayName.lowercase() },
                ),
            )

        return RelinkPlan(
            matches = matches.sortedWith(
                compareBy<RelinkMatch>(
                    { it.reason.ordinal },
                    { it.song.title.lowercase() },
                ),
            ),
            unmatchedMissing = missing
                .filter { it.id !in matchedSongIds }
                .sortedBy { it.title.lowercase() },
            unmatchedOrphans = unmatchedOrphans,
            importableOrphans = unmatchedOrphans.filter { orphan ->
                orphan.folderCategory != null &&
                    (orphan.fileVideoId == null ||
                        orphan.fileVideoId !in libraryVideoIds)
            },
        )
    }
}
