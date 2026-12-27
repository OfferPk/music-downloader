package com.offerpk.musicdownloader.data

/**
 * Playlist M3U export / import (pure, unit-testable).
 *
 * Export writes a standard extended M3U: the playlist name, then
 * per track an #EXTINF line (duration, artist - title) and the
 * audio file path, so other players on this phone can open it and
 * this app can re-import it on another phone by title/artist.
 *
 * Import never creates songs and never touches audio files: an
 * entry only links to a track that already exists in the library,
 * matched safely (exact path, then unique file name whose title
 * agrees, then exact title+artist, then unique title when the
 * entry has no artist). Anything ambiguous or unknown is reported
 * as unmatched instead of guessing. Categories are never changed
 * by import — a matched track keeps its Songs / Naat / Qawwali
 * category, so section playback isolation is exactly as before;
 * the imported playlist itself is the user's intentional list,
 * like any hand-made playlist.
 */
object PlaylistM3u {

    /** Entries kept from one file; extra entries count as unmatched. */
    const val MAX_ENTRIES = 5_000

    /** Unmatched names kept for the import report. */
    const val MAX_REPORTED_UNMATCHED = 5

    /** Largest .m3u text accepted for import. */
    const val MAX_CHARS = 2_000_000

    /**
     * Bounded read (v3.91): at most [maxChars] + 1
     * chars are ever pulled from [reader]; past the
     * cap the result is null and reading stops, so a
     * huge or binary picked file cannot OOM before
     * the size check that used to run after readText.
     */
    fun readBounded(
        reader: java.io.Reader,
        maxChars: Int = MAX_CHARS,
    ): String? {
        val out = StringBuilder()
        val buffer = CharArray(8192)
        while (true) {
            val read = reader.read(buffer)
            if (read <= 0) break
            if (out.length + read > maxChars) return null
            out.append(buffer, 0, read)
        }
        return out.toString()
    }

    data class Entry(
        val title: String,
        val artist: String,
        val durationSec: Long,
        val path: String,
    )

    data class Parsed(
        val playlistName: String?,
        val entries: List<Entry>,
        /** Entries dropped past [MAX_ENTRIES] (reported, not silent). */
        val overflowCount: Int,
    )

    data class MatchResult(
        /** New library tracks to add, in M3U order, de-duplicated. */
        val matched: List<Song>,
        /** Entries matching a track already in the playlist, or repeated in the file. */
        val duplicateCount: Int,
        /** Entries with no safe library match. */
        val unmatchedCount: Int,
        /** Display names of unmatched entries (capped), for the report. */
        val unmatchedTitles: List<String>,
    )

    fun format(playlistName: String, songs: List<Song>): String = buildString {
        appendLine("#EXTM3U")
        val name = clean(playlistName)
        if (name.isNotEmpty()) appendLine("#PLAYLIST:$name")
        songs.forEach { song ->
            val title = clean(song.title).ifBlank { "Unknown title" }
            val artist = clean(song.uploader)
            val label = if (artist.isEmpty()) title else "$artist - $title"
            appendLine("#EXTINF:${song.durationSec.coerceAtLeast(0L)},$label")
            appendLine(clean(song.filePath))
        }
    }

    /** Safe "<name>.m3u" file name for export / share. */
    fun exportFileName(playlistName: String): String {
        val base = clean(playlistName)
            .replace(Regex("[\\\\/:*?\"<>|]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(80)
            .trim()
        return base.ifBlank { "playlist" } + ".m3u"
    }

    fun parse(text: String): Parsed {
        var playlistName: String? = null
        val entries = mutableListOf<Entry>()
        var overflow = 0
        var pending: Entry? = null // #EXTINF waiting for its path line

        fun add(entry: Entry) {
            if (entries.size < MAX_ENTRIES) entries += entry else overflow++
        }
        fun flushPending() {
            pending?.let { add(it) }
            pending = null
        }

        text.removePrefix("\uFEFF").lineSequence().forEach { raw ->
            val line = raw.trim()
            when {
                line.isEmpty() -> Unit
                line.startsWith("#PLAYLIST:", ignoreCase = true) ->
                    playlistName = line.substringAfter(':').trim().ifBlank { null }
                line.startsWith("#EXTINF:", ignoreCase = true) -> {
                    flushPending()
                    pending = parseExtInf(line)
                }
                line.startsWith("#") -> Unit
                else -> {
                    val base = pending
                    pending = null
                    add(
                        if (base != null) {
                            base.copy(path = line)
                        } else {
                            Entry(
                                title = titleFromPath(line),
                                artist = "",
                                durationSec = 0L,
                                path = line,
                            )
                        },
                    )
                }
            }
        }
        flushPending()
        return Parsed(playlistName, entries, overflow)
    }

    private fun parseExtInf(line: String): Entry {
        val body = line.substringAfter(':')
        val duration = body.substringBefore(',').trim()
            .toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        val label = body.substringAfter(',', "").trim()
        val split = label.indexOf(" - ")
        return if (split > 0) {
            Entry(
                title = label.substring(split + 3).trim(),
                artist = label.substring(0, split).trim(),
                durationSec = duration,
                path = "",
            )
        } else {
            Entry(title = label, artist = "", durationSec = duration, path = "")
        }
    }

    /**
     * Matches [entries] against the existing [library] only.
     * [existingIds] are tracks already in the target playlist:
     * matching one counts as a duplicate skip, never a re-add.
     */
    fun match(
        entries: List<Entry>,
        library: List<Song>,
        existingIds: Set<Long> = emptySet(),
    ): MatchResult {
        val byPath = library.groupBy { normalizePath(it.filePath) }
        val byFileName = library.groupBy { fileName(it.filePath) }
        val byTitleArtist = library.groupBy {
            normalize(it.title) to normalize(it.uploader)
        }
        val byTitle = library.groupBy { normalize(it.title) }

        val seen = existingIds.toMutableSet()
        val matched = mutableListOf<Song>()
        var duplicates = 0
        var unmatched = 0
        val unmatchedTitles = mutableListOf<String>()

        entries.forEach { entry ->
            val song = findMatch(entry, byPath, byFileName, byTitleArtist, byTitle)
            when {
                song == null -> {
                    unmatched++
                    if (unmatchedTitles.size < MAX_REPORTED_UNMATCHED) {
                        unmatchedTitles += displayName(entry)
                    }
                }
                !seen.add(song.id) -> duplicates++
                else -> matched += song
            }
        }
        return MatchResult(matched, duplicates, unmatched, unmatchedTitles)
    }

    private fun findMatch(
        entry: Entry,
        byPath: Map<String, List<Song>>,
        byFileName: Map<String, List<Song>>,
        byTitleArtist: Map<Pair<String, String>, List<Song>>,
        byTitle: Map<String, List<Song>>,
    ): Song? {
        if (entry.path.isNotBlank()) {
            // Same phone, same file: the strongest identity there is.
            unique(byPath[normalizePath(entry.path)])?.let { return it }
            // A unique file name only counts when the entry title
            // does not contradict it — "01.mp3" alone proves nothing.
            unique(byFileName[fileName(entry.path)])?.let { candidate ->
                if (entry.title.isBlank() ||
                    normalize(entry.title) == normalize(candidate.title)
                ) {
                    return candidate
                }
            }
        }
        val title = normalize(entry.title)
        if (title.isEmpty()) return null
        val artist = normalize(entry.artist)
        if (artist.isNotEmpty()) {
            // Artist given: never fall back to a same-title track by
            // someone else.
            return unique(byTitleArtist[title to artist])
        }
        return unique(byTitle[title])
    }

    /** The single candidate, or null when there are none or several. */
    private fun unique(candidates: List<Song>?): Song? =
        candidates?.singleOrNull()

    private fun displayName(entry: Entry): String {
        val title = entry.title.trim()
            .ifBlank { titleFromPath(entry.path) }
            .ifBlank { "Unknown" }
        val artist = entry.artist.trim()
        val name =
            if (artist.isEmpty()) title else "$artist - $title"
        // Report cap (v3.91): an unmatched title can be
        // arbitrarily long in a hostile file; the
        // import message must stay readable.
        return if (name.length > 80) {
            name.take(79).trimEnd() + "…"
        } else {
            name
        }
    }

    private fun titleFromPath(path: String): String =
        path.replace('\\', '/').substringAfterLast('/')
            .substringBeforeLast('.')
            .replace('_', ' ')
            .trim()

    private fun fileName(path: String): String =
        path.replace('\\', '/').substringAfterLast('/').trim().lowercase()

    /**
     * Comparison key only (v3.91): file:// strip, safe
     * percent-decode and lexical ./ ../ collapse so
     * another player's M3U still matches this library.
     * The path is never opened or resolved, case is
     * preserved, and a malformed % escape is left as
     * written instead of crashing the import.
     */
    internal fun normalizePath(path: String): String {
        var key = path.trim().replace('\\', '/')
        if (key.startsWith("file://", ignoreCase = true)) {
            key = key.substring(7)
            if (!key.startsWith("/")) {
                // file://host/path -> /path
                val slash = key.indexOf('/')
                key = if (slash >= 0) key.substring(slash) else key
            }
        }
        key = percentDecode(key)
        val absolute = key.startsWith("/")
        val parts = mutableListOf<String>()
        for (part in key.split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> {
                    if (parts.isNotEmpty() &&
                        parts.last() != ".."
                    ) {
                        parts.removeAt(parts.lastIndex)
                    } else if (!absolute) {
                        parts.add(part)
                    }
                }
                else -> parts.add(part)
            }
        }
        val joined = parts.joinToString("/")
        return if (absolute) "/$joined" else joined
    }

    private fun percentDecode(value: String): String {
        if ('%' !in value) return value
        val bytes = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < value.length) {
            val c = value[i]
            val hex = if (c == '%' && i + 2 < value.length) {
                value.substring(i + 1, i + 3)
                    .toIntOrNull(16)
            } else {
                null
            }
            if (hex != null) {
                bytes.write(hex)
                i += 3
            } else {
                bytes.write(
                    c.toString().toByteArray(Charsets.UTF_8),
                )
                i++
            }
        }
        return bytes.toString(Charsets.UTF_8.name())
    }

    /** Case/punctuation-insensitive key for title and artist. */
    private fun normalize(value: String): String =
        value.lowercase()
            .filter { it.isLetterOrDigit() || it.isWhitespace() }
            .replace(Regex("\\s+"), " ")
            .trim()

    /** One line, always: a title can never break the file format. */
    private fun clean(value: String): String =
        value.replace('\r', ' ').replace('\n', ' ').trim()
}

/**
 * Share-cache cleanup (v3.89): a shared playlist M3U in
 * `cacheDir/playlists/` carries titles + file paths and
 * was never age-cleaned. Only regular `*.m3u` files
 * directly inside that one cache folder, older than
 * 24 hours (the share receiver had its day), are
 * removed. Symlinks, subfolders, other extensions and
 * anything outside the folder are never touched; audio
 * can never match. Returns how many files went.
 */
object PlaylistShareCacheCleanup {

    const val MAX_AGE_MS = 24L * 60 * 60 * 1000

    fun clean(cacheDir: java.io.File, nowMs: Long): Int {
        val dir = java.io.File(cacheDir, "playlists")
        val files = runCatching { dir.listFiles() }
            .getOrNull() ?: return 0
        // A symlinked playlists dir must not aim the
        // sweep outside our own cache (v3.90).
        if (runCatching {
                java.nio.file.Files.isSymbolicLink(dir.toPath())
            }.getOrDefault(true)
        ) {
            return 0
        }
        val canonicalDir = runCatching {
            dir.canonicalFile
        }.getOrNull() ?: return 0
        val canonicalCache = runCatching {
            cacheDir.canonicalFile
        }.getOrNull() ?: return 0
        if (canonicalDir.parentFile != canonicalCache) {
            return 0
        }
        var removed = 0
        for (file in files) {
            val stale = runCatching {
                !java.nio.file.Files.isSymbolicLink(
                    file.toPath(),
                ) &&
                    file.isFile &&
                    file.name.endsWith(".m3u", true) &&
                    file.canonicalFile.parentFile ==
                    canonicalDir &&
                    // Older than 24h, or future-dated by
                    // more than a week (clock moved back):
                    // titles/paths must not sit in cache
                    // until the clock catches up (v3.90).
                    (file.lastModified() in
                        1..(nowMs - MAX_AGE_MS) ||
                        file.lastModified() >
                        nowMs + 7L * MAX_AGE_MS)
            }.getOrDefault(false)
            if (stale && runCatching { file.delete() }
                    .getOrDefault(false)
            ) {
                removed++
            }
        }
        return removed
    }
}
