package com.offerpk.musicdownloader.data

/**
 * Duplicate review by audio fingerprint / hash (v2.73).
 *
 * Library Health used to group by title alone and delete every
 * extra copy in one bulk action. A shared title is not proof of a
 * shared recording, and one confirmation for many groups is too
 * easy to tap through. This review is stricter and slower on
 * purpose:
 *
 * - [DuplicateConfidence.EXACT_HASH] groups share the SHA-256 of
 *   the whole audio file (computed on demand, kept in memory
 *   only — no schema change, nothing stored). Byte-identical
 *   audio, whatever the titles say.
 * - [DuplicateConfidence.PROBABLE] groups share a normalised
 *   title and a duration within [PROBABLE_DURATION_TOLERANCE_SEC]
 *   seconds. Probably the same recording at another quality —
 *   but only probably, so the UI says so and preview play is
 *   offered before any decision.
 * - A song appears in at most one group: exact-hash members are
 *   never re-grouped as probable, so no copy can be deleted
 *   twice through two groups.
 * - Groups may span categories (the same file downloaded into
 *   Songs and Naat is exactly the duplicate worth finding), but
 *   [DuplicateGroup.crossCategory] flags it and the UI warns
 *   before confirming: deleting across the section boundary is
 *   the user's explicit choice, never a silent side effect.
 * - Nothing here deletes. [DuplicateMergePlanner.plan] returns
 *   null unless the caller passes the per-group confirmation,
 *   and the ViewModel re-checks the group against the database
 *   (and re-hashes exact groups) before applying a plan.
 *
 * Pure and side-effect free so grouping and merge planning are
 * unit-tested without files, a database or Android.
 */

/** How sure the grouping is that the copies are one recording. */
enum class DuplicateConfidence { EXACT_HASH, PROBABLE }

/**
 * One library song plus its on-demand fingerprint. [audioHash]
 * is the lowercase hex SHA-256 of the audio file, or null when
 * the file is missing/unreadable (such a song can still join a
 * probable group, never an exact one).
 */
data class DuplicateCandidate(
    val song: Song,
    val audioHash: String?,
    val fileSizeBytes: Long?,
)

data class DuplicateGroup(
    /** Stable within one scan: confidence + member ids. */
    val id: String,
    val confidence: DuplicateConfidence,
    /** Copies, suggested-keep first (see [DuplicateReview]). */
    val candidates: List<DuplicateCandidate>,
) {
    val songs: List<Song> get() = candidates.map { it.song }

    /** The copy suggested to keep; the user may pick another. */
    val suggestedKeep: Song get() = songs.first()

    /**
     * Known sections among the copies (v4.51 Core 8):
     * strict parse, so an unknown stored category is
     * never dressed as Songs here. Unknown copies
     * keep their own identity in [hasUnknownCategory]
     * and [crossCategory] instead.
     */
    val categories: Set<ContentCategory>
        get() = songs.mapNotNull {
            ContentCategory.parseStrict(it.category)
        }.toSet()

    /** True when a copy's section is unknown (v4.51). */
    val hasUnknownCategory: Boolean
        get() = songs.any {
            ContentCategory.parseStrict(it.category) == null
        }

    /**
     * True when copies sit in more than one section
     * identity (v4.51 Core 8): two known sections, a
     * known section beside an unknown copy, or two
     * different unknown values. The warning the UI
     * shows from this is therefore truthful for an
     * unknown copy instead of silently calling it
     * Songs and hiding the boundary.
     */
    val crossCategory: Boolean
        get() = songs.map { song ->
            ContentCategory.parseStrict(song.category)
                ?.name ?: "unknown:" + song.category
        }.toSet().size > 1

    /** Shared hash for exact groups, null for probable ones. */
    val audioHash: String?
        get() = if (confidence == DuplicateConfidence.EXACT_HASH) {
            candidates.first().audioHash
        } else {
            null
        }
}

/** Which of the deleted copies' traces move onto the kept copy. */
data class DuplicateMergeOptions(
    val mergeFavourite: Boolean = true,
    val mergePlaylists: Boolean = true,
    val mergePlayCount: Boolean = true,
)

/**
 * Exactly what one confirmed group cleanup will do. Built only
 * from an explicit per-group confirmation; applying it is the
 * ViewModel's job, after re-validating the group.
 */
data class DuplicateMergePlan(
    val groupId: String,
    val confidence: DuplicateConfidence,
    val keepId: Long,
    val deleteIds: List<Long>,
    /**
     * Subset of [deleteIds] whose row points at the very same
     * file as the kept copy: those rows must be removed WITHOUT
     * deleting the file, or the kept copy loses its audio.
     */
    val rowOnlyDeleteIds: List<Long>,
    /** Favourite state of the kept copy after the merge. */
    val favouriteAfter: Boolean,
    val favoritedAtAfter: Long?,
    /** Play count / last-played of the kept copy after the merge. */
    val playCountAfter: Int,
    val lastPlayedAtAfter: Long?,
    /** Playlists the kept copy must join (it is not in them yet). */
    val playlistIdsToAdd: List<Long>,
    val crossCategory: Boolean,
)

object DuplicateReview {

    /**
     * Probable copies must agree on duration within this many
     * seconds of the cluster's shortest copy. Tight on purpose:
     * a live version or a longer edit is a different recording
     * the user may want, and probable must never swallow it.
     */
    const val PROBABLE_DURATION_TOLERANCE_SEC = 3L

    private val SHA256_HEX = Regex("[0-9a-f]{64}")

    /** Normalised hash, or null when absent/malformed. */
    fun cleanHash(raw: String?): String? =
        raw?.trim()?.lowercase()?.takeIf { SHA256_HEX.matches(it) }

    /**
     * Groups [candidates] into exact-hash groups first, then
     * probable title+duration groups from the leftovers. Exact
     * groups sort before probable ones, larger groups first.
     */
    fun group(candidates: List<DuplicateCandidate>): List<DuplicateGroup> {
        val cleaned = candidates.map {
            it.copy(audioHash = cleanHash(it.audioHash))
        }
        val exact = cleaned
            .filter { it.audioHash != null }
            .groupBy { it.audioHash!! }
            .values
            // Same hash but wildly different sizes cannot be the
            // same bytes; a size disagreement means a stale or
            // wrong fingerprint, so only size-agreeing subsets
            // (unknown size counts as agreeing) stay exact.
            .flatMap { sameHash -> sizeAgreeingSubsets(sameHash) }
            .filter { it.size > 1 }
            .map { members ->
                DuplicateGroup(
                    id = groupId(DuplicateConfidence.EXACT_HASH, members),
                    confidence = DuplicateConfidence.EXACT_HASH,
                    candidates = sortCopies(members),
                )
            }
        val exactMemberIds = exact.flatMap { it.songs }.map { it.id }.toSet()

        val probable = cleaned
            .filter { it.song.id !in exactMemberIds }
            .filter { it.song.durationSec > 0L }
            .groupBy { LyricsMatch.normalize(it.song.title) }
            .filterKeys { it.isNotEmpty() }
            .values
            .flatMap { sameTitle -> durationClusters(sameTitle) }
            .filter { it.size > 1 }
            .map { members ->
                DuplicateGroup(
                    id = groupId(DuplicateConfidence.PROBABLE, members),
                    confidence = DuplicateConfidence.PROBABLE,
                    candidates = sortCopies(members),
                )
            }

        return (exact + probable).sortedWith(
            compareBy<DuplicateGroup> { it.confidence.ordinal }
                .thenByDescending { it.songs.size }
                .thenBy { it.suggestedKeep.title.lowercase() }
                .thenBy { it.id },
        )
    }

    /**
     * Splits same-hash candidates so known sizes agree. Unknown
     * size (null / non-positive) joins the largest known-size
     * subset, or forms its own subset when no size is known.
     */
    private fun sizeAgreeingSubsets(
        members: List<DuplicateCandidate>,
    ): List<List<DuplicateCandidate>> {
        val known = members.filter { (it.fileSizeBytes ?: 0L) > 0L }
        val unknown = members.filter { (it.fileSizeBytes ?: 0L) <= 0L }
        if (known.isEmpty()) return listOf(members)
        val bySize = known.groupBy { it.fileSizeBytes!! }.values
            .sortedByDescending { it.size }
        return bySize.mapIndexed { index, subset ->
            if (index == 0) subset + unknown else subset
        }
    }

    /**
     * Clusters same-title copies by duration: sorted shortest
     * first, a copy joins the open cluster only while it is
     * within tolerance of the cluster's shortest copy (anchored,
     * so a chain of small steps cannot drift into a different
     * recording).
     */
    private fun durationClusters(
        members: List<DuplicateCandidate>,
    ): List<List<DuplicateCandidate>> {
        val sorted = members.sortedWith(
            compareBy<DuplicateCandidate> { it.song.durationSec }
                .thenBy { it.song.id },
        )
        val clusters = mutableListOf<MutableList<DuplicateCandidate>>()
        for (candidate in sorted) {
            val open = clusters.lastOrNull()
            if (open != null &&
                candidate.song.durationSec - open.first().song.durationSec <=
                PROBABLE_DURATION_TOLERANCE_SEC
            ) {
                open += candidate
            } else {
                clusters += mutableListOf(candidate)
            }
        }
        return clusters
    }

    /**
     * Suggested-keep order: a copy whose file is really there
     * (it hashed) first, then a favourite, then the most played,
     * then the oldest copy, lowest id last for stability. The
     * suggestion only pre-selects the radio; the user decides.
     */
    private fun sortCopies(
        members: List<DuplicateCandidate>,
    ): List<DuplicateCandidate> = members.sortedWith(
        compareBy<DuplicateCandidate> { it.audioHash == null }
            .thenBy { !it.song.isFavourite }
            .thenByDescending { it.song.playCount }
            .thenBy { it.song.dateAdded }
            .thenBy { it.song.id },
    )

    private fun groupId(
        confidence: DuplicateConfidence,
        members: List<DuplicateCandidate>,
    ): String = confidence.name + ":" +
        members.map { it.song.id }.sorted().joinToString(",")
}

object DuplicateMergePlanner {

    /**
     * Builds the merge plan for one group, or null when the
     * plan must not run: no explicit per-group confirmation, the
     * chosen keep copy is not in the group, or there is nothing
     * to delete. [playlistIdsBySong] is current membership;
     * with playlist merging on, the kept copy joins every
     * playlist a deleted copy was in (never twice).
     */
    fun plan(
        group: DuplicateGroup,
        keepId: Long,
        options: DuplicateMergeOptions,
        playlistIdsBySong: Map<Long, List<Long>>,
        confirmed: Boolean,
    ): DuplicateMergePlan? {
        if (!confirmed) return null
        val keep = group.songs.firstOrNull { it.id == keepId } ?: return null
        val extras = group.songs.filter { it.id != keepId }
        if (extras.isEmpty()) return null

        val favouriteAfter = keep.isFavourite ||
            (options.mergeFavourite && extras.any { it.isFavourite })
        val favoritedAtAfter = when {
            !favouriteAfter -> null
            keep.isFavourite -> keep.favoritedAt
            else -> extras.filter { it.isFavourite }
                .mapNotNull { it.favoritedAt }
                .minOrNull()
        }

        val playCountAfter = if (options.mergePlayCount) {
            // Sum, capped: counts only ever grow, never wrap.
            val total = group.songs.sumOf { it.playCount.toLong() }
            total.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
        } else {
            keep.playCount
        }
        val lastPlayedAtAfter = if (options.mergePlayCount) {
            group.songs.mapNotNull { it.lastPlayedAt }.maxOrNull()
        } else {
            keep.lastPlayedAt
        }

        val playlistIdsToAdd = if (options.mergePlaylists) {
            val keepPlaylists = playlistIdsBySong[keepId].orEmpty().toSet()
            extras.flatMap { playlistIdsBySong[it.id].orEmpty() }
                .distinct()
                .filter { it !in keepPlaylists }
                .sorted()
        } else {
            emptyList()
        }

        return DuplicateMergePlan(
            groupId = group.id,
            confidence = group.confidence,
            keepId = keepId,
            deleteIds = extras.map { it.id },
            rowOnlyDeleteIds = extras
                .filter { it.filePath == keep.filePath }
                .map { it.id },
            favouriteAfter = favouriteAfter,
            favoritedAtAfter = favoritedAtAfter,
            playCountAfter = playCountAfter,
            lastPlayedAtAfter = lastPlayedAtAfter,
            playlistIdsToAdd = playlistIdsToAdd,
            crossCategory = group.crossCategory,
        )
    }
}
