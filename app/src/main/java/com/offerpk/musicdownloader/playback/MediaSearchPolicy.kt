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
     */
    fun queueForSearch(
        songs: List<Song>,
        query: String,
        smartShuffleEnabled: Boolean = true,
        seed: Long? = null,
    ): List<Song> {
        val topHit = searchCarSongs(songs, query).firstOrNull()
            ?: return emptyList()
        return buildLazyQueue(
            songs,
            startSong = topHit,
            smartShuffleEnabled = smartShuffleEnabled,
            seed = seed,
        )
    }
}
