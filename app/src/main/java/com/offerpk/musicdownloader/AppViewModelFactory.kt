package com.offerpk.musicdownloader

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.offerpk.musicdownloader.download.DownloadViewModel
import com.offerpk.musicdownloader.ui.LibraryViewModel
import com.offerpk.musicdownloader.ui.PlayerViewModel

class AppViewModelFactory(private val app: MusicApp) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        return when {
            modelClass.isAssignableFrom(LibraryViewModel::class.java) ->
                LibraryViewModel(app.repository) as T
            modelClass.isAssignableFrom(DownloadViewModel::class.java) ->
                DownloadViewModel(app.downloadEngine, app.settings) as T
            modelClass.isAssignableFrom(PlayerViewModel::class.java) ->
                PlayerViewModel(app) as T
            else -> throw IllegalArgumentException("Unknown ViewModel: ${modelClass.name}")
        }
    }
}
