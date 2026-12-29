package com.offerpk.musicdownloader

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.offerpk.musicdownloader.download.DownloadViewModel
import com.offerpk.musicdownloader.download.FacebookViewModel
import com.offerpk.musicdownloader.download.PodcastViewModel
import com.offerpk.musicdownloader.download.TikTokViewModel
import com.offerpk.musicdownloader.search.DiscoverOfflineCacheStore
import com.offerpk.musicdownloader.search.DiscoverViewModel
import java.io.File
import com.offerpk.musicdownloader.search.SearchViewModel
import com.offerpk.musicdownloader.ui.LibraryViewModel
import com.offerpk.musicdownloader.ui.PlayerViewModel
import com.offerpk.musicdownloader.update.UpdateViewModel

class AppViewModelFactory(private val app: MusicApp) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        return when {
            modelClass.isAssignableFrom(LibraryViewModel::class.java) ->
                LibraryViewModel(
                    app.repository,
                    app.libraryRepository,
                    app.applicationContext,
                ) as T
            modelClass.isAssignableFrom(DownloadViewModel::class.java) ->
                DownloadViewModel(app.downloadEngine, app.settings) as T
            modelClass.isAssignableFrom(FacebookViewModel::class.java) ->
                FacebookViewModel(app.facebookVideoEngine) as T
            modelClass.isAssignableFrom(TikTokViewModel::class.java) ->
                TikTokViewModel(app.tiktokAudioEngine) as T
            modelClass.isAssignableFrom(PodcastViewModel::class.java) ->
                PodcastViewModel(
                    app.applicationContext, app.searchEngine,
                    app.downloadEngine,
                ) as T
            modelClass.isAssignableFrom(PlayerViewModel::class.java) ->
                PlayerViewModel(app) as T
            modelClass.isAssignableFrom(SearchViewModel::class.java) ->
                SearchViewModel(
                    app.applicationContext, app.searchEngine,
                    app.downloadEngine, app.settings,
                ) as T
            modelClass.isAssignableFrom(DiscoverViewModel::class.java) ->
                DiscoverViewModel(
                    app.searchEngine,
                    app.repository,
                    app.settings,
                    // Offline packs live in the app's private folder
                    // only — never in the music/download folders.
                    DiscoverOfflineCacheStore(
                        File(app.filesDir, "discover_offline_cache"),
                    ),
                ) as T
            modelClass.isAssignableFrom(UpdateViewModel::class.java) ->
                // v4.45: adopt the gate-wake instance if
                // the wake created it first (one updater).
                UpdateViewModel.shared(app, app.settings) as T
            else -> throw IllegalArgumentException("Unknown ViewModel: ${modelClass.name}")
        }
    }
}
