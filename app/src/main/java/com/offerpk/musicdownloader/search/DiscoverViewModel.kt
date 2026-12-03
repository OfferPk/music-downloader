package com.offerpk.musicdownloader.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.data.SongRepository
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** One row of suggestions on the Discover tab. */
data class DiscoverSection(
    val title: String,
    val subtitle: String? = null,
    val loading: Boolean,
    val items: List<SearchResult> = emptyList(),
)

/**
 * Recommendations built ONLY from the user's own library + YouTube
 * search. No server, no account, nothing about the music ever leaves
 * the phone — the suggestions are plain YouTube searches for the
 * artists and songs the user already has, plus what is new and
 * trending. With an empty library, only the trending section shows.
 */
class DiscoverViewModel(
    private val engine: SearchEngine,
    private val repository: SongRepository,
) : ViewModel() {
    private val _sections = MutableStateFlow<List<DiscoverSection>>(emptyList())
    val sections: StateFlow<List<DiscoverSection>> = _sections.asStateFlow()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private var loaded = false

    fun loadIfNeeded() {
        if (!loaded) {
            loaded = true
            refresh()
        }
    }

    fun refresh() {
        viewModelScope.launch {
            _isRefreshing.value = true
            val songs = repository.getAllSongsOnce()
            val topArtists = songs.map { it.uploader }
                .filter { it.isNotBlank() && it != UNKNOWN_ARTIST }
                .groupingBy { it }.eachCount()
                .entries.sortedByDescending { it.value }
                .take(MAX_ARTIST_SECTIONS)
                .map { it.key }
            val topFavourites: List<Song> = songs.filter { it.isFavourite }
                .sortedByDescending { it.dateAdded }
                .take(MAX_LIKED_SECTIONS)

            val shells = mutableListOf<DiscoverSection>()
            topArtists.forEach { artist ->
                shells.add(DiscoverSection(title = "More from $artist", loading = true))
            }
            topFavourites.forEach { song ->
                shells.add(
                    DiscoverSection(
                        title = "Because you liked ${song.title}",
                        subtitle = song.uploader,
                        loading = true,
                    ),
                )
            }
            shells.add(
                DiscoverSection(
                    title = "New & trending",
                    subtitle = "Fresh songs, from YouTube search",
                    loading = true,
                ),
            )
            _sections.value = shells

            // Fill every section in parallel; each one lands when ready.
            shells.indices.map { index ->
                async {
                    val query = when {
                        index < topArtists.size -> "${topArtists[index]} songs"
                        index < topArtists.size + topFavourites.size -> {
                            val song = topFavourites[index - topArtists.size]
                            "${song.title} ${song.uploader}"
                        }
                        else -> "trending songs"
                    }
                    val limit = if (index == shells.size - 1) TRENDING_LIMIT else SECTION_LIMIT
                    val items = engine.search(query, limit).getOrNull().orEmpty()
                        // Never suggest a song the user already has.
                        .filter { item ->
                            topFavourites.none { fav -> fav.videoId == item.videoId }
                        }
                    _sections.value = _sections.value.mapIndexed { i, section ->
                        if (i == index) section.copy(loading = false, items = items) else section
                    }
                }
            }.awaitAll()
            _isRefreshing.value = false
        }
    }

    companion object {
        private const val MAX_ARTIST_SECTIONS = 3
        private const val MAX_LIKED_SECTIONS = 2
        private const val SECTION_LIMIT = 6
        private const val TRENDING_LIMIT = 8
        private const val UNKNOWN_ARTIST = "Unknown artist"
    }
}
