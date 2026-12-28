package com.offerpk.musicdownloader.data

/**
 * Smart playlist rules (v2.77).
 *
 * A smart playlist is only a saved rule set — it stores no song
 * rows of its own. Its tracks are worked out from the live library
 * every time the library changes (new download, favourite toggle,
 * metadata edit, play count, section move), so it updates itself
 * and can never disagree with the library. Nothing here writes to
 * the database, touches a manual playlist, or deletes/moves audio:
 * deleting a smart playlist deletes only its rule.
 *
 * Section isolation is part of the rule itself: every smart
 * playlist belongs to exactly one [ContentCategory] and evaluation
 * filters to that section first. Songs, Naat and Qawwali can never
 * mix through a smart playlist, whatever the other rules say —
 * the category is checked before (and outside) the ALL/ANY match,
 * so even an ANY rule cannot pull in another section.
 *
 * Pure and free of Android/UI types so every rule is unit-tested.
 */

/** How the set rules combine. Category always applies on top. */
enum class SmartRuleMatch { ALL, ANY }

/** Favourite condition of a rule set. */
enum class SmartFavouriteRule { ANY, FAVOURITES_ONLY, NOT_FAVOURITE }

/**
 * One rule set. Blank text / null numbers mean "rule not set".
 * Text rules are case-insensitive "contains" on the stored field
 * (artist is [Song.uploader]); a track whose album/genre/year was
 * never set does not match a rule on that field.
 */
data class SmartPlaylistRuleSet(
    val category: ContentCategory = ContentCategory.SONGS,
    val match: SmartRuleMatch = SmartRuleMatch.ALL,
    val artistContains: String = "",
    val albumContains: String = "",
    val genreContains: String = "",
    val yearFrom: Int? = null,
    val yearTo: Int? = null,
    val favourite: SmartFavouriteRule = SmartFavouriteRule.ANY,
    val minPlayCount: Int? = null,
    val maxPlayCount: Int? = null,
    /** v4.32: longest track allowed, seconds. */
    val maxDurationSec: Int? = null,
    /** v4.32: added within the last N days. */
    val addedWithinDays: Int? = null,
    /** v4.32: not played within the last N days. */
    val notPlayedWithinDays: Int? = null,
) {
    /** True when at least one rule beyond the section is set. */
    val hasAnyRule: Boolean
        get() = artistContains.isNotBlank() ||
            albumContains.isNotBlank() ||
            genreContains.isNotBlank() ||
            yearFrom != null || yearTo != null ||
            favourite != SmartFavouriteRule.ANY ||
            minPlayCount != null || maxPlayCount != null ||
            maxDurationSec != null ||
            addedWithinDays != null ||
            notPlayedWithinDays != null
}

/** One saved smart playlist: a name plus its rules. */
data class SmartPlaylist(
    val id: String,
    val name: String,
    val rules: SmartPlaylistRuleSet,
    val createdAtMs: Long,
    val updatedAtMs: Long,
)

/** Live preview of a rule set over the current library. */
data class SmartPlaylistPreview(
    val songs: List<Song>,
) {
    val count: Int get() = songs.size

    /** Sum of track lengths, seconds; bad/unknown lengths count 0. */
    val totalDurationSec: Long
        get() = songs.sumOf { it.durationSec.coerceAtLeast(0L) }
}

object SmartPlaylistRules {

    const val MAX_PLAYLISTS = 50
    private const val MAX_NAME_CHARS = 60
    private const val MAX_TEXT_CHARS = 80
    private const val MIN_YEAR = 1900
    private const val MAX_YEAR = 2100
    private const val MAX_PLAY_COUNT = 1_000_000

    /** Collapse whitespace and cap length; blank stays blank. */
    fun normalizeText(value: String): String =
        value.trim().replace(Regex("\\s+"), " ")
            .take(MAX_TEXT_CHARS).trim()

    fun normalizeName(value: String): String =
        value.trim().replace(Regex("\\s+"), " ")
            .take(MAX_NAME_CHARS).trim()

    /**
     * A safe copy of [rules]: text normalized, years/play counts
     * clamped, and a reversed range swapped so "2020–2010" means
     * the range the user plainly meant instead of matching nothing.
     */
    fun sanitize(rules: SmartPlaylistRuleSet): SmartPlaylistRuleSet {
        var yearFrom = rules.yearFrom?.coerceIn(MIN_YEAR, MAX_YEAR)
        var yearTo = rules.yearTo?.coerceIn(MIN_YEAR, MAX_YEAR)
        if (yearFrom != null && yearTo != null && yearFrom > yearTo) {
            val swap = yearFrom; yearFrom = yearTo; yearTo = swap
        }
        var minPlays = rules.minPlayCount?.coerceIn(0, MAX_PLAY_COUNT)
        var maxPlays = rules.maxPlayCount?.coerceIn(0, MAX_PLAY_COUNT)
        if (minPlays != null && maxPlays != null && minPlays > maxPlays) {
            val swap = minPlays; minPlays = maxPlays; maxPlays = swap
        }
        return rules.copy(
            artistContains = normalizeText(rules.artistContains),
            albumContains = normalizeText(rules.albumContains),
            genreContains = normalizeText(rules.genreContains),
            yearFrom = yearFrom,
            yearTo = yearTo,
            minPlayCount = minPlays,
            maxPlayCount = maxPlays,
            // Non-positive means "not set", never a
            // clamped invented rule (v4.32).
            maxDurationSec = rules.maxDurationSec
                ?.takeIf { it > 0 }?.coerceAtMost(86_400),
            addedWithinDays = rules.addedWithinDays
                ?.takeIf { it > 0 }?.coerceAtMost(3_650),
            notPlayedWithinDays = rules.notPlayedWithinDays
                ?.takeIf { it > 0 }?.coerceAtMost(3_650),
        )
    }

    /** Safe list: named, ruled, de-duplicated by id, capped. */
    fun sanitize(list: List<SmartPlaylist>): List<SmartPlaylist> {
        val seenIds = mutableSetOf<String>()
        return list.mapNotNull { playlist ->
            val name = normalizeName(playlist.name)
            val rules = sanitize(playlist.rules)
            if (playlist.id.isBlank() || name.isEmpty() ||
                !rules.hasAnyRule || !seenIds.add(playlist.id)
            ) {
                null
            } else {
                playlist.copy(name = name, rules = rules)
            }
        }.take(MAX_PLAYLISTS)
    }

    private fun textMatches(field: String?, needle: String): Boolean {
        if (needle.isBlank()) return true
        if (field.isNullOrBlank()) return false
        // v4.23: folded/alias match — a دل rule matches
        // "Dil…", Arabic ي matches Urdu ی. Category is
        // still checked first in matches().
        return com.offerpk.musicdownloader.ui.LibrarySearchText
            .matchesText(field, needle)
    }

    /**
     * Does [song] belong to [rules]? The section is checked first
     * and separately: a track from another section never matches,
     * even under [SmartRuleMatch.ANY]. With no rule set beyond the
     * section, every track of that section matches (the editor
     * still asks for at least one rule before saving).
     */
    fun matches(
        song: Song,
        rawRules: SmartPlaylistRuleSet,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        val rules = sanitize(rawRules)
        if (song.category != rules.category.name) return false
        val checks = mutableListOf<Boolean>()
        if (rules.artistContains.isNotBlank()) {
            checks += textMatches(song.uploader, rules.artistContains)
        }
        if (rules.albumContains.isNotBlank()) {
            checks += textMatches(song.album, rules.albumContains)
        }
        if (rules.genreContains.isNotBlank()) {
            checks += textMatches(song.genre, rules.genreContains)
        }
        if (rules.yearFrom != null || rules.yearTo != null) {
            val year = song.releaseYear
            checks += year != null &&
                (rules.yearFrom == null || year >= rules.yearFrom) &&
                (rules.yearTo == null || year <= rules.yearTo)
        }
        when (rules.favourite) {
            SmartFavouriteRule.ANY -> Unit
            SmartFavouriteRule.FAVOURITES_ONLY ->
                checks += song.isFavourite
            SmartFavouriteRule.NOT_FAVOURITE ->
                checks += !song.isFavourite
        }
        if (rules.minPlayCount != null || rules.maxPlayCount != null) {
            val plays = song.playCount.coerceAtLeast(0)
            checks += (rules.minPlayCount == null ||
                plays >= rules.minPlayCount) &&
                (rules.maxPlayCount == null ||
                    plays <= rules.maxPlayCount)
        }
        // v4.32 time/duration rules. Unknown duration
        // never matches a max; never-played counts as
        // not played within any window.
        rules.maxDurationSec?.let { maxSec ->
            checks += song.durationSec in 1..maxSec.toLong()
        }
        rules.addedWithinDays?.let { days ->
            val since = nowMs - days * 86_400_000L
            checks += song.dateAdded > 0L &&
                song.dateAdded >= since
        }
        rules.notPlayedWithinDays?.let { days ->
            val since = nowMs - days * 86_400_000L
            checks += song.lastPlayedAt == null ||
                song.lastPlayedAt <= since
        }
        if (checks.isEmpty()) return true
        return when (rules.match) {
            SmartRuleMatch.ALL -> checks.all { it }
            SmartRuleMatch.ANY -> checks.any { it }
        }
    }

    /**
     * The playlist's tracks right now, in a stable artist/title
     * order. Recomputed from the live library on every call — that
     * recomputation is the auto-update; there is no stored copy
     * that could go stale.
     */
    fun evaluate(
        songs: List<Song>,
        playlist: SmartPlaylist,
    ): List<Song> = preview(songs, playlist.rules).songs

    /** Preview for the editor: same evaluation, plus totals. */
    fun preview(
        songs: List<Song>,
        rules: SmartPlaylistRuleSet,
        nowMs: Long = System.currentTimeMillis(),
    ): SmartPlaylistPreview {
        val matched = songs
            .filter { matches(it, rules, nowMs) }
            .distinctBy { it.id }
            .sortedWith(
                compareBy<Song> {
                    com.offerpk.musicdownloader.ui
                        .naturalSortKey(it.uploader)
                }.thenBy {
                    com.offerpk.musicdownloader.ui
                        .naturalSortKey(it.title)
                }.thenBy { it.id },
            )
        return SmartPlaylistPreview(matched)
    }

    /** Only [category]'s smart playlists, newest update first. */
    fun inSection(
        list: List<SmartPlaylist>,
        category: ContentCategory,
    ): List<SmartPlaylist> = sanitize(list)
        .filter { it.rules.category == category }
        .sortedWith(
            compareByDescending<SmartPlaylist> { it.updatedAtMs }
                .thenBy {
                    com.offerpk.musicdownloader.ui
                        .naturalSortKey(it.name)
                }
                .thenBy { it.id },
        )

    /** Save outcome: [limitReached] = new one refused. */
    data class SaveResult(
        val playlists: List<SmartPlaylist>,
        val limitReached: Boolean,
    )

    /**
     * Create or update [playlist] in [existing]. An edit keeps its
     * id and creation time; a new playlist is added at the front.
     * At the 50 cap a NEW playlist is refused whole (v4.24)
     * instead of silently evicting the oldest saved rule.
     * Manual playlists are a different store and never touched.
     */
    fun saveResult(
        existing: List<SmartPlaylist>,
        playlist: SmartPlaylist,
    ): SaveResult {
        val clean = sanitize(listOf(playlist)).firstOrNull()
            ?: return SaveResult(sanitize(existing), false)
        val current = sanitize(existing)
        val isEdit = current.any { it.id == clean.id }
        if (!isEdit && current.size >= MAX_PLAYLISTS) {
            return SaveResult(current, limitReached = true)
        }
        val replaced = current.map {
            if (it.id == clean.id) {
                clean.copy(createdAtMs = it.createdAtMs)
            } else {
                it
            }
        }
        val merged = if (isEdit) {
            replaced
        } else {
            listOf(clean) + current
        }
        return SaveResult(sanitize(merged), false)
    }

    fun save(
        existing: List<SmartPlaylist>,
        playlist: SmartPlaylist,
    ): List<SmartPlaylist> =
        saveResult(existing, playlist).playlists

    /** Remove only this rule; songs and manual playlists stay. */
    fun delete(
        existing: List<SmartPlaylist>,
        id: String,
    ): List<SmartPlaylist> =
        sanitize(existing).filterNot { it.id == id }

    /** A fresh id for a playlist created at [nowMs]. */
    fun newId(nowMs: Long, name: String): String =
        "smart-$nowMs-" +
            normalizeName(name).lowercase().hashCode()
                .toUInt().toString(16)

    // ---- Storage encoding (one smart playlist per line) ----
    // Tab-separated escaped fields, like saved searches. A corrupt
    // line is skipped, never guessed at: an unknown category or
    // enum drops the entry instead of broadening it to a section
    // the user never chose.

    fun encode(list: List<SmartPlaylist>): String =
        sanitize(list).joinToString("\n") { playlist ->
            val rules = playlist.rules
            listOf(
                playlist.id,
                playlist.name,
                rules.category.name,
                rules.match.name,
                rules.artistContains,
                rules.albumContains,
                rules.genreContains,
                rules.yearFrom?.toString() ?: "",
                rules.yearTo?.toString() ?: "",
                rules.favourite.name,
                rules.minPlayCount?.toString() ?: "",
                rules.maxPlayCount?.toString() ?: "",
                playlist.createdAtMs.toString(),
                playlist.updatedAtMs.toString(),
                // v4.32 appended fields (17 total);
                // legacy 14-field lines decode null.
                rules.maxDurationSec?.toString() ?: "",
                rules.addedWithinDays?.toString() ?: "",
                rules.notPlayedWithinDays?.toString() ?: "",
            ).joinToString("\t") { escape(it) }
        }

    fun decode(stored: String?): List<SmartPlaylist> {
        if (stored.isNullOrBlank()) return emptyList()
        return sanitize(stored.split("\n").mapNotNull { line ->
            val f = line.split("\t").map { unescape(it) }
            if (f.size != 14 && f.size != 17) {
                return@mapNotNull null
            }
            val category = ContentCategory.entries
                .firstOrNull { it.name == f[2] }
                ?: return@mapNotNull null
            val match = SmartRuleMatch.entries
                .firstOrNull { it.name == f[3] }
                ?: return@mapNotNull null
            val favourite = SmartFavouriteRule.entries
                .firstOrNull { it.name == f[9] }
                ?: return@mapNotNull null
            SmartPlaylist(
                id = f[0],
                name = f[1],
                rules = SmartPlaylistRuleSet(
                    category = category,
                    match = match,
                    artistContains = f[4],
                    albumContains = f[5],
                    genreContains = f[6],
                    yearFrom = f[7].toIntOrNull(),
                    yearTo = f[8].toIntOrNull(),
                    favourite = favourite,
                    minPlayCount = f[10].toIntOrNull(),
                    maxPlayCount = f[11].toIntOrNull(),
                    maxDurationSec = f.getOrNull(14)
                        ?.toIntOrNull(),
                    addedWithinDays = f.getOrNull(15)
                        ?.toIntOrNull(),
                    notPlayedWithinDays = f.getOrNull(16)
                        ?.toIntOrNull(),
                ),
                createdAtMs = f[12].toLongOrNull() ?: 0L,
                updatedAtMs = f[13].toLongOrNull() ?: 0L,
            )
        })
    }

    private fun escape(value: String): String = value
        .replace("%", "%25")
        .replace("\t", "%09")
        .replace("\n", "%0A")
        .replace("\r", "%0D")

    private fun unescape(value: String): String = value
        .replace("%0D", "\r")
        .replace("%0A", "\n")
        .replace("%09", "\t")
        .replace("%25", "%")
}
