package com.offerpk.musicdownloader.data

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Backup / restore of the user's library structure as one JSON document.
 *
 * What is exported: every song's videoId, title, uploader and favourite
 * flag, plus every custom library's name and the videoIds of its songs.
 * What is NOT exported: audio files, thumbnails and absolute file paths —
 * paths are meaningless on another phone, and the files themselves are
 * re-downloadable by videoId. A backup is therefore small enough to share
 * as a plain .json file.
 *
 * Import is a merge, never a wipe: songs already on the phone get their
 * favourite flag restored and are re-linked into their libraries (matched
 * by library name, created if absent). Songs that are not on the phone
 * yet are reported back in [ImportResult.missingSongs] so the UI can
 * offer to download them — importing never starts a download by itself,
 * and never un-favourites or deletes anything already present.
 */

/** One song as stored in a backup — identity and labels only, no paths. */
data class BackupSong(
    val videoId: String,
    val title: String,
    val uploader: String,
    val isFavourite: Boolean,
)

/** One custom library as stored in a backup. */
data class BackupLibrary(
    val name: String,
    val songVideoIds: List<String>,
)

/** A whole parsed backup document. */
data class BackupData(
    val version: Int,
    val exportedAt: Long,
    val songs: List<BackupSong>,
    val libraries: List<BackupLibrary>,
)

/** What an import actually did, for showing the user a summary. */
data class ImportResult(
    /** Songs already on the phone whose favourite flag was restored. */
    val favouritesRestored: Int,
    /** Libraries that did not exist yet and were created. */
    val librariesCreated: Int,
    /** Song-to-library links (re)made for songs present on the phone. */
    val songsLinkedToLibraries: Int,
    /**
     * Backup songs not downloaded on this phone yet. Nothing was
     * downloaded for them; the caller decides whether to offer that.
     */
    val missingSongs: List<BackupSong>,
)

object BackupFormat {
    /** Bump when the JSON shape changes incompatibly. */
    const val VERSION = 1

    private const val KEY_VERSION = "version"
    private const val KEY_EXPORTED_AT = "exportedAt"
    private const val KEY_SONGS = "songs"
    private const val KEY_LIBRARIES = "libraries"
    private const val KEY_VIDEO_ID = "videoId"
    private const val KEY_TITLE = "title"
    private const val KEY_UPLOADER = "uploader"
    private const val KEY_FAVOURITE = "favourite"
    private const val KEY_NAME = "name"
    private const val KEY_SONG_VIDEO_IDS = "songVideoIds"

    /** Serializes [data] to pretty-printed JSON, safe to save/share. */
    fun toJson(data: BackupData): String {
        val songs = JSONArray()
        data.songs.forEach { song ->
            songs.put(
                JSONObject()
                    .put(KEY_VIDEO_ID, song.videoId)
                    .put(KEY_TITLE, song.title)
                    .put(KEY_UPLOADER, song.uploader)
                    .put(KEY_FAVOURITE, song.isFavourite),
            )
        }
        val libraries = JSONArray()
        data.libraries.forEach { library ->
            libraries.put(
                JSONObject()
                    .put(KEY_NAME, library.name)
                    .put(KEY_SONG_VIDEO_IDS, JSONArray(library.songVideoIds)),
            )
        }
        return JSONObject()
            .put(KEY_VERSION, data.version)
            .put(KEY_EXPORTED_AT, data.exportedAt)
            .put(KEY_SONGS, songs)
            .put(KEY_LIBRARIES, libraries)
            .toString(2)
    }

    /**
     * Parses a backup document. Lenient about missing optional fields and
     * duplicate entries (first one wins), strict about the document being
     * a backup this app understands.
     *
     * @throws IllegalArgumentException if [json] is not a valid backup or
     * was written by a newer format version.
     */
    fun parse(json: String): BackupData {
        val root = try {
            JSONObject(json)
        } catch (e: JSONException) {
            throw IllegalArgumentException("Not a valid backup file", e)
        }
        val version = root.optInt(KEY_VERSION, 0)
        if (version <= 0) {
            throw IllegalArgumentException("Not a valid backup file")
        }
        if (version > VERSION) {
            throw IllegalArgumentException(
                "Backup was made by a newer app version (format $version)",
            )
        }

        val songs = mutableListOf<BackupSong>()
        val seenVideoIds = mutableSetOf<String>()
        val songsArray = root.optJSONArray(KEY_SONGS) ?: JSONArray()
        for (i in 0 until songsArray.length()) {
            val obj = songsArray.optJSONObject(i) ?: continue
            val videoId = obj.optString(KEY_VIDEO_ID).trim()
            if (videoId.isEmpty() || !seenVideoIds.add(videoId)) continue
            songs += BackupSong(
                videoId = videoId,
                title = obj.optString(KEY_TITLE).trim(),
                uploader = obj.optString(KEY_UPLOADER).trim(),
                isFavourite = obj.optBoolean(KEY_FAVOURITE, false),
            )
        }

        val libraries = mutableListOf<BackupLibrary>()
        val seenNames = mutableSetOf<String>()
        val librariesArray = root.optJSONArray(KEY_LIBRARIES) ?: JSONArray()
        for (i in 0 until librariesArray.length()) {
            val obj = librariesArray.optJSONObject(i) ?: continue
            val name = obj.optString(KEY_NAME).trim()
            if (name.isEmpty() || !seenNames.add(name.lowercase())) continue
            val idsArray = obj.optJSONArray(KEY_SONG_VIDEO_IDS) ?: JSONArray()
            val ids = mutableListOf<String>()
            val seenIds = mutableSetOf<String>()
            for (j in 0 until idsArray.length()) {
                val videoId = idsArray.optString(j).trim()
                if (videoId.isNotEmpty() && seenIds.add(videoId)) ids += videoId
            }
            libraries += BackupLibrary(name = name, songVideoIds = ids)
        }

        return BackupData(
            version = version,
            exportedAt = root.optLong(KEY_EXPORTED_AT, 0L),
            songs = songs,
            libraries = libraries,
        )
    }
}

/**
 * Reads/writes backups against the real repositories. The UI only has to
 * hand [exportJson]'s result to a file/share sheet and feed a picked
 * file's text to [importJson], then show the [ImportResult].
 */
class BackupManager(
    private val songRepository: SongRepository,
    private val libraryRepository: LibraryRepository,
) {
    /** Builds the backup JSON for everything currently in the database. */
    suspend fun exportJson(): String {
        val songs = songRepository.getAllSongsOnce().map { song ->
            BackupSong(
                videoId = song.videoId,
                title = song.title,
                uploader = song.uploader,
                isFavourite = song.isFavourite,
            )
        }
        val libraries = libraryRepository.getLibrariesOnce().map { library ->
            BackupLibrary(
                name = library.name,
                songVideoIds = libraryRepository
                    .getLibrarySongsOnce(library.id)
                    .map { it.videoId },
            )
        }
        return BackupFormat.toJson(
            BackupData(
                version = BackupFormat.VERSION,
                exportedAt = System.currentTimeMillis(),
                songs = songs,
                libraries = libraries,
            ),
        )
    }

    /**
     * Merges a backup into the current database (see file header).
     * Idempotent: importing the same backup twice changes nothing the
     * second time, apart from re-reporting still-missing songs.
     */
    suspend fun importJson(json: String): ImportResult {
        val backup = BackupFormat.parse(json)

        // Resolve every backup song against what's on the phone.
        val presentByVideoId = mutableMapOf<String, Song>()
        val missingByVideoId = linkedMapOf<String, BackupSong>()
        var favouritesRestored = 0
        backup.songs.forEach { backupSong ->
            val existing = songRepository.getSongByVideoId(backupSong.videoId)
            if (existing == null) {
                missingByVideoId[backupSong.videoId] = backupSong
            } else {
                presentByVideoId[backupSong.videoId] = existing
                if (backupSong.isFavourite && !existing.isFavourite) {
                    songRepository.setFavourite(existing.id, true)
                    favouritesRestored++
                }
            }
        }

        // Re-link libraries, matching existing ones by name.
        val existingLibraries = libraryRepository.getLibrariesOnce()
            .associateBy { it.name.trim().lowercase() }
        var librariesCreated = 0
        var songsLinked = 0
        backup.libraries.forEach { backupLibrary ->
            val libraryId = existingLibraries[backupLibrary.name.lowercase()]?.id
                ?: libraryRepository.createLibrary(backupLibrary.name)
                    .also { librariesCreated++ }
            backupLibrary.songVideoIds.forEach { videoId ->
                val song = presentByVideoId[videoId]
                    ?: songRepository.getSongByVideoId(videoId)
                        ?.also { presentByVideoId[videoId] = it }
                if (song == null) {
                    // Referenced by a library but absent on the phone (and
                    // possibly absent from the songs list too) — report it
                    // as missing rather than silently dropping the link.
                    missingByVideoId.getOrPut(videoId) {
                        BackupSong(videoId, title = "", uploader = "", isFavourite = false)
                    }
                } else if (
                    libraryId !in libraryRepository.getLibraryIdsForSong(song.id)
                ) {
                    // INSERT OR IGNORE underneath, but only count new links
                    // so re-importing the same backup reports zero changes.
                    libraryRepository.addSongToLibrary(libraryId, song.id)
                    songsLinked++
                }
            }
        }

        return ImportResult(
            favouritesRestored = favouritesRestored,
            librariesCreated = librariesCreated,
            songsLinkedToLibraries = songsLinked,
            missingSongs = missingByVideoId.values.toList(),
        )
    }
}
