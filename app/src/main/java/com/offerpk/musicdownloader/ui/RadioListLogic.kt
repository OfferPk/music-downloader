package com.offerpk.musicdownloader.ui

import com.offerpk.musicdownloader.playback.RadioBrowser
import com.offerpk.musicdownloader.playback.RadioStation

/**
 * World Live Radio list truth (v3.71 enhancement): favourite
 * de-duplication and search scope for the radio screen.
 *
 * Before this, the favourites block always showed every saved
 * station — even while a search was applied — and a favourite
 * that also matched the browse results appeared twice on the
 * same screen (once under Favourites, once in the results).
 * Saved favourites could also hold the same station twice
 * when the directory gave it a different uuid for the same
 * stream URL, because identity keyed on uuid alone.
 *
 * Rules here (display + toggle only; nothing is deleted from
 * the phone beyond the duplicate copy of the same station):
 *  - Two stations are the same when their identity (uuid, or
 *    stream URL when uuid-less) matches OR their stream URL
 *    matches. First copy wins, order is preserved.
 *  - Favourites follow the applied search scope: with a
 *    search applied, only favourites matching it (name,
 *    country, language, tags) show; a half-typed query that
 *    was never applied changes nothing, exactly like results.
 *  - Browse results never repeat a favourite already shown
 *    above them.
 */
object RadioListLogic {

    /**
     * Display-safe station title (v4.00). Directory data can
     * carry control characters or replacement glyphs; strip
     * them, and fall back to the station name when the raw
     * title is blank or mostly unreadable. Urdu text is
     * never transliterated or re-encoded here.
     */
    fun displayTitle(raw: String?, fallbackStationName: String): String {
        fun clean(value: String): String = value
            .filter { !it.isISOControl() && it != '\uFFFD' }
            .replace(Regex("""\s+"""), " ")
            .trim()
        val cleaned = clean(raw.orEmpty())
        val rawVisible = raw.orEmpty().count { !it.isWhitespace() }
        val bad = raw.orEmpty().count {
            it.isISOControl() || it == '\uFFFD'
        }
        if (cleaned.isNotBlank() &&
            (rawVisible == 0 || bad * 2 < rawVisible)
        ) {
            return cleaned
        }
        return clean(fallbackStationName).ifBlank { cleaned }
    }


    /** Same station? Identity match or same stream URL. */
    fun isSameStation(a: RadioStation, b: RadioStation): Boolean =
        RadioBrowser.identity(a) == RadioBrowser.identity(b) ||
            (a.streamUrl.isNotBlank() && a.streamUrl == b.streamUrl)

    /** [stations] with duplicate copies removed, first wins. */
    fun dedupe(stations: List<RadioStation>): List<RadioStation> {
        val kept = ArrayList<RadioStation>(stations.size)
        for (station in stations) {
            if (kept.none { isSameStation(it, station) }) {
                kept += station
            }
        }
        return kept
    }

    /** URL-aware favourite check (uuid or stream URL). */
    fun isFavourite(
        favourites: List<RadioStation>,
        station: RadioStation,
    ): Boolean = favourites.any { isSameStation(it, station) }

    /**
     * Add [station] to favourites, or remove every copy of it
     * when it is already there. The result is always deduped,
     * so toggling can never create a second copy.
     */
    fun toggleFavourite(
        favourites: List<RadioStation>,
        station: RadioStation,
    ): List<RadioStation> =
        if (isFavourite(favourites, station)) {
            dedupe(favourites.filterNot { isSameStation(it, station) })
        } else {
            dedupe(favourites + station)
        }

    /**
     * Does [station] fall inside the applied search scope?
     * Blank search = everything. Every search word must appear
     * in name / country / language / tags, matching the fields
     * the radio search box promises, with the same EN/Roman
     * Urdu/Urdu-script normalization as library search.
     */
    fun matchesSearchScope(
        station: RadioStation,
        appliedSearch: String,
    ): Boolean {
        val tokens = LibrarySearchText.tokens(appliedSearch)
        if (tokens.isEmpty()) return true
        val haystack = LibrarySearchText.normalize(
            listOf(
                station.name, station.country,
                station.language, station.tags,
            ).joinToString(" "),
        )
        // v4.24: alias word-prefix + boundary compact,
        // same truth as library search.
        val words = haystack.split(' ')
            .filter { it.isNotEmpty() }
        return tokens.all { tok ->
            LibrarySearchText.matchesToken(tok, words)
        } || LibrarySearchText.compactMatches(tokens, words)
    }

    /** Favourites to show for this applied search, deduped. */
    fun visibleFavourites(
        favourites: List<RadioStation>,
        appliedSearch: String,
    ): List<RadioStation> = dedupe(favourites)
        .filter { matchesSearchScope(it, appliedSearch) }

    /**
     * Browse results to show under the favourites block:
     * deduped, and never repeating a favourite already shown.
     */
    fun visibleStations(
        stations: List<RadioStation>,
        shownFavourites: List<RadioStation>,
    ): List<RadioStation> = dedupe(stations).filter { station ->
        shownFavourites.none { isSameStation(it, station) }
    }
}

/** What the radio row/card must say right now (v3.82). */
enum class RadioPlaybackUiState {
    NONE, LOADING, BUFFERING, PLAYING, PAUSED, FAILED,
}

object RadioPlaybackPolicy {
    // Media3 Player states, kept as ints so this stays pure.
    const val STATE_IDLE = 1
    const val STATE_BUFFERING = 2
    const val STATE_READY = 3
    const val STATE_ENDED = 4

    /**
     * Buffering truth (v4.38): [isPlaying] here is the
     * controller's play-intent face (playWhenReady while
     * buffering/ready), so BUFFERING without it is a
     * station the user paused mid-buffer — that reads
     * Paused, never "Connecting…" forever. BUFFERING
     * with play intent after this station already
     * reached READY once ([everReady]) is a rebuffer
     * and says Buffering; before first READY it is the
     * honest first Connecting. No state ever invents a
     * percent — a live stream has no truthful one.
     */
    fun state(
        hasStation: Boolean,
        playbackState: Int,
        isPlaying: Boolean,
        hasError: Boolean,
        everReady: Boolean = false,
    ): RadioPlaybackUiState = when {
        !hasStation -> RadioPlaybackUiState.NONE
        hasError -> RadioPlaybackUiState.FAILED
        isPlaying && playbackState == STATE_READY ->
            RadioPlaybackUiState.PLAYING
        playbackState == STATE_ENDED ->
            RadioPlaybackUiState.FAILED
        // Paused/idle truth (v3.91): a station paused
        // from notification/mini-player, or dropped to
        // IDLE, is not "Connecting…" forever.
        playbackState == STATE_READY ||
            playbackState == STATE_IDLE ->
            RadioPlaybackUiState.PAUSED
        playbackState == STATE_BUFFERING && !isPlaying ->
            RadioPlaybackUiState.PAUSED
        playbackState == STATE_BUFFERING && everReady ->
            RadioPlaybackUiState.BUFFERING
        else -> RadioPlaybackUiState.LOADING
    }

    /** Cache younger than this reopens with no fetch at all. */
    const val CACHE_FRESH_MS = 30L * 60L * 1000L

    fun cacheIsFresh(
        savedAtMs: Long,
        nowMs: Long,
        partial: Boolean = false,
    ): Boolean =
        // v4.10: a partial list is never "fresh" — reopen
        // refetches instead of serving the incomplete page
        // for the whole freshness window.
        !partial && savedAtMs > 0L && nowMs >= savedAtMs &&
            nowMs - savedAtMs < CACHE_FRESH_MS
}
