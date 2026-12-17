package com.offerpk.musicdownloader

import android.app.Application
import android.content.Context
import android.os.Build
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.LibraryRepository
import com.offerpk.musicdownloader.data.MusicDatabase
import com.offerpk.musicdownloader.data.SettingsStore
import com.offerpk.musicdownloader.data.SongRepository
import com.offerpk.musicdownloader.download.DownloadEngine
import com.offerpk.musicdownloader.download.DownloadQueue
import com.offerpk.musicdownloader.download.StorageSafety
import com.offerpk.musicdownloader.download.ThumbnailCache
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.offerpk.musicdownloader.download.FacebookVideoEngine
import com.offerpk.musicdownloader.download.TikTokAudioEngine
import com.offerpk.musicdownloader.playback.BluetoothReceiver
import com.offerpk.musicdownloader.search.SearchEngine
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class MusicApp : Application(), ImageLoaderFactory {
    lateinit var database: MusicDatabase
        private set
    lateinit var repository: SongRepository
        private set
    lateinit var libraryRepository: LibraryRepository
        private set
    lateinit var settings: SettingsStore
        private set
    lateinit var downloadEngine: DownloadEngine
        private set
    lateinit var facebookVideoEngine: FacebookVideoEngine
        private set
    lateinit var tiktokAudioEngine: TikTokAudioEngine
        private set
    lateinit var searchEngine: SearchEngine
        private set

    private val bluetoothReceiver = BluetoothReceiver()

    override fun onCreate() {
        super.onCreate()
        database = MusicDatabase.getInstance(this)
        repository = SongRepository(database.songDao())
        libraryRepository = LibraryRepository(database.libraryDao())
        settings = SettingsStore(this)
        downloadEngine = DownloadEngine(this, settings, repository)
        downloadEngine.init()
        facebookVideoEngine = FacebookVideoEngine(this, downloadEngine)
        tiktokAudioEngine = TikTokAudioEngine(this, downloadEngine)
        searchEngine = SearchEngine(this)
        // Sweep only week-old partials (plus week-old quarantined
        // corrupt files and day-old orphan auto-sort/trim temps)
        // from every download folder, category subfolders and the
        // Ringtones clip folder (trim temps land there) included.
        // A fresher .part is kept on purpose:
        // restorePendingDownloads re-enqueues the interrupted job
        // and yt-dlp --continue resumes it instead of restarting
        // from zero. Finished songs/videos/clips never match.
        DownloadQueue.cleanStalePartFiles(
            listOf(
                downloadEngine.musicDir,
                facebookVideoEngine.videoDir,
                tiktokAudioEngine.musicDir,
                File(
                    getExternalFilesDir(
                        android.os.Environment.DIRECTORY_MUSIC,
                    ),
                    "Ringtones",
                ),
            ) + ContentCategory.entries.flatMap { category ->
                listOf(
                    File(downloadEngine.musicDir, category.folder),
                    File(facebookVideoEngine.videoDir, category.folder),
                    File(tiktokAudioEngine.musicDir, category.folder),
                )
            },
        )
        // Cache limit: trim app cache back to the cap, oldest
        // first, off the main thread. Cache roots only — library
        // audio/video is never a cache file and never touched.
        // Then sweep orphan thumbnails: covers no library row
        // references any more, only once they are past the grace
        // period. The referenced set is read fresh here; if that
        // read fails the sweep is skipped entirely — cleanup
        // never runs against an unknown referenced set.
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            runCatching {
                StorageSafety.trimCache(
                    listOfNotNull(cacheDir, externalCacheDir),
                )
            }
            runCatching {
                val referenced = repository.getAllSongsOnce()
                    .mapNotNull { it.thumbnailPath }
                    .toSet()
                ThumbnailCache.cleanOrphans(
                    listOf(downloadEngine.musicDir),
                    referenced,
                )
            }
        }
        DownloadQueue.maxConcurrent = settings.maxConcurrentDownloads
        DownloadQueue.autoRetry = settings.autoRetryDownloads
        restorePendingDownloads()
        registerBluetoothReceiver()
    }

    /**
     * Artwork cache limits (v2.42): remote thumbnails (search /
     * discover) get a bounded Coil disk + memory cache instead
     * of Coil's defaults, so cover art can never quietly grow
     * past its slice of the overall cache cap. The directory is
     * Coil's own default (`image_cache`), so existing cached
     * artwork is reused, not orphaned. Local song covers are
     * files in the music folder and are not part of this cache.
     */
    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(
                        ThumbnailCache.ARTWORK_MEMORY_CACHE_PERCENT,
                    )
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(File(cacheDir, "image_cache"))
                    .maxSizeBytes(
                        ThumbnailCache.ARTWORK_DISK_CACHE_LIMIT_BYTES,
                    )
                    .build()
            }
            .build()

    /**
     * Dynamic receiver (the app process must be alive — open the app once
     * after install; it then stays cached). A manifest receiver cannot
     * receive this broadcast on modern Android.
     */
    /**
     * Queue persistence: active/queued jobs are mirrored to prefs;
     * after process death they are re-enqueued on next launch once
     * the engine is ready (foreground-service rules prevent silent
     * background resume, so this runs when the app opens).
     */
    private fun restorePendingDownloads() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val saved = settings.pendingDownloads
        scope.launch {
            downloadEngine.engineReady.first { it }
            saved.lineSequence().mapNotNull { line ->
                // New format owner|CATEGORY|url (category may be
                // empty); old owner|url lines still restore.
                val parts = line.split("|", limit = 3)
                when {
                    parts.size == 3 &&
                        (parts[1].isEmpty() ||
                            ContentCategory.entries.any {
                                it.name == parts[1]
                            }) &&
                        parts[2].isNotBlank() ->
                        Triple(
                            parts[0], parts[2],
                            ContentCategory.entries
                                .firstOrNull { it.name == parts[1] },
                        )
                    parts.size >= 2 && parts[1].isNotBlank() ->
                        Triple(
                            parts[0],
                            line.substringAfter("|"),
                            null as ContentCategory?,
                        )
                    else -> null
                }
            }.forEach { (owner, url, category) ->
                when (owner) {
                    "facebook" -> facebookVideoEngine.download(url, category)
                    "tiktok" -> tiktokAudioEngine.download(url, category)
                    else -> downloadEngine.download(url, category = category)
                }
            }
            DownloadQueue.snapshots.collect { snapshots ->
                settings.pendingDownloads = snapshots
                    .filter {
                        it.status == DownloadQueue.JobStatus.ACTIVE ||
                            it.status == DownloadQueue.JobStatus.QUEUED
                    }
                    .joinToString("\n") {
                        "${it.owner}|${it.category?.name.orEmpty()}|${it.url}"
                    }
            }
        }
    }

    private fun registerBluetoothReceiver() {
        val filter = BluetoothReceiver.intentFilter()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(bluetoothReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(bluetoothReceiver, filter)
        }
    }
}
