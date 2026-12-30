package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.data.Song

/**
 * Voice / media-search routing (v3.88, lint
 * MissingIntentFilterForMediaSearch root fix).
 *
 * The browse search (onSearch / onGetSearchResult) already
 * existed for Android Auto's search box. What was missing is
 * the "play X" path: Assistant/Gemini send
 * MEDIA_PLAY_FROM_SEARCH (or a MediaItem whose
 * requestMetadata carries a searchQuery) and expect playback
 * to start. Without handling, such a request resolved to an
 * empty queue and silently played nothing.
 *
 * Category contract (Chief's hard line): search results may
 * span Songs/Naat/Qawwali when no section was spoken, but
 * the results list itself is NEVER the queue — Next would
 * cross sections. Only the top hit is chosen, and the queue
 * is that hit's own section via [buildLazyQueue], exactly
 * like a single-song external pick. A spoken section hint
 * ("play naat …") restricts the search itself through
 * [searchCarSongs]. No match, or a filler-only query
 * ("play music"), yields an empty queue — never a mixed
 * shuffle the user did not ask for.
 */
object MediaSearchPolicy {

    /**
     * The query a MEDIA_PLAY_FROM_SEARCH intent carries:
     * SearchManager.QUERY wins; otherwise the structured
     * title/artist extras join into one spoken-style query
     * ("title artist") the car search already understands.
     * Blank everywhere is null — nothing to search for.
     */
    fun queryFromExtras(
        query: String?,
        title: String?,
        artist: String?,
    ): String? {
        query?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        val joined = listOfNotNull(
            title?.trim()?.takeIf { it.isNotEmpty() },
            artist?.trim()?.takeIf { it.isNotEmpty() },
        ).joinToString(" ")
        return joined.takeIf { it.isNotEmpty() }
    }

    /** Dedupe window for one spoken command (v3.89). */
    const val DEDUPE_WINDOW_MS = 3_000L

    /**
     * Normalized dedupe key (v3.89): case, extra spaces
     * and a leading play/chalao filler do not make the
     * same command a new one. Assistant may deliver it
     * twice — intent plus session item — in either form.
     */
    fun dedupeKey(query: String): String {
        // Same normalization as the search itself
        // (v3.90): NFC/NFD, diacritics, Arabic-script
        // variants and punctuation collapse, filler and
        // the spoken section lift out via parseCarQuery,
        // and the category stays in the key so a Songs
        // command never dedupes a Naat command away.
        val parsed = parseCarQuery(query)
        val section = parsed.category?.name ?: "ANY"
        return section + "|" + parsed.phrase
    }

    /**
     * True when [query] may run now (v3.89): not the same
     * normalized command inside the dedupe window. Both
     * delivery paths (intent + session item) share this
     * one check and stamp, so neither restarts the queue
     * the other just started.
     */
    fun shouldRunSearch(
        lastKey: String?,
        lastAtMs: Long,
        query: String,
        nowMs: Long,
    ): Boolean =
        dedupeKey(query) != lastKey ||
            nowMs - lastAtMs >= DEDUPE_WINDOW_MS

    /**
     * Queue for a voice search over the playable library:
     * top hit first, then only its section. Empty when the
     * query matches nothing playable.
     *
     * Exact-title ambiguity (v4.53 Core 9): when more
     * than one distinct track carries the exact spoken
     * title — across sections, or inside one section —
     * the queue is empty and nothing is guessed. The
     * browse list keeps its old order (score, favourite,
     * newest; Songs group first on a tie) for a driver
     * who can see and pick, but auto-play has no eyes:
     * a favourite flag, a newer date or the Songs-first
     * tie-break must never silently choose a section
     * or a track. A spoken section hint narrows the
     * search first, so a unique exact title inside the
     * named section still plays; unknown-category rows
     * are never candidates. Non-exact top hits keep
     * the old behaviour, and a section-only request
     * ("play naat") still queues that section's recent
     * tracks. The scored search runs uncapped here so
     * an exact rival past the browse limit still
     * blocks the guess.
     */
    fun queueForSearch(
        songs: List<Song>,
        query: String,
        smartShuffleEnabled: Boolean = true,
        seed: Long? = null,
    ): List<Song> {
        val groups = searchCarSongGroupsScored(
            songs, query, Int.MAX_VALUE,
        )
        val exactCandidates = groups
            .flatMap { it.exactTitleSongs }
            .distinctBy { it.id }
        if (exactCandidates.size > 1) {
            return emptyList()
        }
        // A unique exact candidate is the top hit
        // even when browse scoring (favourite,
        // newest) put another row first — the
        // spoken title + artist named this track.
        val topHit = exactCandidates.singleOrNull()
            ?: groups.firstOrNull()?.songs?.firstOrNull()
            ?: return emptyList()
        return buildLazyQueue(
            songs,
            startSong = topHit,
            smartShuffleEnabled = smartShuffleEnabled,
            seed = seed,
        )
    }
}
