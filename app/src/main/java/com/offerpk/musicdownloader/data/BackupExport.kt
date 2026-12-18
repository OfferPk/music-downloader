package com.offerpk.musicdownloader.data

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Backup / restore of the user's library structure as one JSON document.
 *
 * Format v2 exports, per song: videoId, title, uploader, favourite flag
 * (+ when it was favourited), content category (SONGS / NAAT / QAWWALI),
 * duration, quality label, editable album/year/genre (v2.69;
 * absent in older backups, fill-only on import like the other
 * metadata), bookmarks/chapters/notes with their timestamps and
 * section snapshot (v2.79; add-only on import, a bookmark whose
 * section does not match the track on this phone is skipped, never
 * imported across Songs/Naat/Qawwali), listening stats (play count + last played,
 * v2.58; older app versions simply ignore the extra keys) and cached lyrics — synced and/or plain,
 * which includes lyrics the user pasted in themselves, since those live
 * in the same track_lyrics table. It also exports every custom library
 * (playlist) with its songs in playlist order, and the user's relevant
 * settings (download, playback, equalizer and discover preferences).
 * Device/session state is deliberately NOT exported: pending download
 * jobs, last-played position, permission-asked flags and update-check
 * timestamps are meaningless or harmful on another phone.
 *
 * What is NOT exported: audio files, thumbnails, custom-cover image
 * bytes and absolute file paths — paths are meaningless on another
 * phone, and the files themselves are re-downloadable by videoId.
 * Custom artwork contributes only its managed file name as metadata
 * (v2.63): on the same phone, if that copy still exists, import can
 * relink a fresh copy; on another phone the original thumbnail is
 * used until the user picks a cover again. A backup therefore stays
 * small enough to share as a plain .json file.
 *
 * Backward compatibility: format v1 documents (songs + libraries only)
 * still parse; every field v1 did not have stays null/absent, and an
 * absent field means "the backup says nothing about this" — import
 * leaves the phone's current value untouched instead of resetting it
 * to a default.
 *
 * Import is a merge, never a wipe, and never silently overwrites:
 *  - favourites are only added, never removed;
 *  - a category is only applied when the phone still has the default
 *    SONGS and the backup carries NAAT/QAWWALI — a differing category
 *    already chosen on this phone is kept and counted, not replaced;
 *  - lyrics only fill in what is missing (a missing synced or plain
 *    half); differing lyrics already on the phone are kept and counted.
 *    Lyrics the user pasted themselves (custom) and their per-track
 *    timing offset travel in the backup: custom lyrics in a backup
 *    replace merely-fetched lyrics on the phone, and fetched lyrics
 *    in a backup never replace custom lyrics already on the phone.
 *    The user's translation/transliteration (v2.83) travels the same
 *    way: the phone's own alternate wins, the backup's only fills a
 *    gap, and one whose checksum no longer matches the merged
 *    original is stripped instead of restored against wrong words;
 *  - bookmarks/chapters/notes are only added, never replaced or
 *    deleted; duplicates and section mismatches are skipped, so
 *    re-importing the same backup adds zero;
 *  - playlist links are added in backup order after any existing
 *    tracks; existing links and their order are untouched;
 *  - settings from the backup are applied (that is what restoring
 *    preferences means) and the number actually changed is reported
 *    in the summary, so the change is never silent;
 *  - nothing is deleted, and no download is started. Songs not on the
 *    phone yet are reported in [ImportResult.missingSongs] (with a
 *    count of how many of them carry lyrics waiting for them).
 */

/** Lyrics as stored in a backup; at least one half is non-blank. */
data class BackupLyrics(
    val syncedLrc: String?,
    val plainLyrics: String?,
    /** True when the user pasted/edited these lyrics themselves. */
    val isCustom: Boolean = false,
    /** Per-track synced-lyrics timing adjustment, milliseconds. */
    val offsetMs: Long = 0L,
    /** True when the user saved this track's own offset profile
     * (an explicit 0 included), so the all-songs default must not
     * override it after a restore. */
    val hasOffsetProfile: Boolean = false,
    /** User's own translation/transliteration (v2.83); absent in
     * older backups. Travels with its kind, language and the
     * checksum of the original it was written for, so a restore can
     * strip it if the restored original is different words. */
    val alternateLyrics: String? = null,
    val alternateKind: String? = null,
    val alternateLanguage: String? = null,
    val alternateOriginalChecksum: String? = null,
) {
    /** The stored alternate, or null when the backup carries none. */
    fun alternate(): LyricsAlternate? = LyricsTranslation.fromStored(
        alternateLyrics, alternateKind, alternateLanguage,
        alternateOriginalChecksum,
    )
}

/** One bookmark/chapter/note as stored in a backup (v2.79). */
data class BackupBookmark(
    val positionMs: Long,
    val endPositionMs: Long? = null,
    val title: String = "",
    val note: String = "",
    /** BOOKMARK / CHAPTER / NOTE. */
    val kind: String = BookmarkKind.BOOKMARK.name,
    /** Section snapshot; import skips it if the track's section differs. */
    val category: String = ContentCategory.SONGS.name,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
)

/** One song as stored in a backup — identity and labels only, no paths. */
data class BackupSong(
    val videoId: String,
    val title: String,
    val uploader: String,
    val isFavourite: Boolean,
    /** SONGS / NAAT / QAWWALI, or null when the backup predates categories. */
    val category: String? = null,
    val favoritedAt: Long? = null,
    val durationSec: Long = 0L,
    val qualityLabel: String? = null,
    val lyrics: BackupLyrics? = null,
    /** Listening stats (v2.58); 0 / null when the backup predates them. */
    val playCount: Int = 0,
    val lastPlayedAt: Long? = null,
    /** Managed custom-cover file name only, never bytes or a path. */
    val customArtworkFileName: String? = null,
    /** Editable metadata (v2.69); null when the backup predates it. */
    val album: String? = null,
    val releaseYear: Int? = null,
    val genre: String? = null,
    /** Bookmarks/chapters/notes (v2.79); empty in older backups. */
    val bookmarks: List<BackupBookmark> = emptyList(),
)

/**
 * Merged listening stats for one track: the higher play count and
 * the later last-played win, so restoring a backup can never erase
 * listening that happened on this phone after the backup was made.
 * Pure, so the rule is unit-tested.
 */
fun mergePlayStats(
    existingCount: Int,
    existingLastPlayedAt: Long?,
    backupCount: Int,
    backupLastPlayedAt: Long?,
): Pair<Int, Long?> {
    val count = maxOf(existingCount, backupCount).coerceAtLeast(0)
    val last = listOfNotNull(existingLastPlayedAt, backupLastPlayedAt)
        .filter { it > 0L }
        .maxOrNull()
    return count to last
}

/** One custom library as stored in a backup, songs in playlist order. */
data class BackupLibrary(
    val name: String,
    val songVideoIds: List<String>,
    /** Managed custom-cover file name only, never bytes or a path. */
    val customArtworkFileName: String? = null,
)

/**
 * Restorable preferences. Every field is nullable: null means the
 * backup does not carry it (older format, or hand-edited away) and
 * import must leave the phone's current value alone.
 */
data class BackupSettings(
    val bluetoothAutoplay: Boolean? = null,
    val carModeOpenOnBluetooth: Boolean? = null,
    val autoResume: Boolean? = null,
    val hindiUrduOnly: Boolean? = null,
    val autoStartShareDownloads: Boolean? = null,
    val downloadQuality: String? = null,
    val wifiOnlyDownloads: Boolean? = null,
    val maxConcurrentDownloads: Int? = null,
    val autoRetryDownloads: Boolean? = null,
    // Download data saver (v2.67) settings; the measured-usage
    // ledger itself is device-local and never backed up.
    val downloadGlobalSpeedLimitKbPerSec: Int? = null,
    val downloadPerDownloadSpeedLimitKbPerSec: Int? = null,
    val mobileDailyBudgetMb: Int? = null,
    val mobileMonthlyBudgetMb: Int? = null,
    val budgetAction: String? = null,
    val wifiUnlimitedDataSaver: Boolean? = null,
    val eqEnabled: Boolean? = null,
    val eqPreset: String? = null,
    val eqCustomBands: String? = null,
    val bassBoost: Int? = null,
    /** Songs speed (legacy field name, kept for old backups). */
    val musicSpeed: Float? = null,
    val naatSpeed: Float? = null,
    val qawwaliSpeed: Float? = null,
    /** All-songs default lyrics timing offset, milliseconds. */
    val lyricsGlobalOffsetMs: Long? = null,
)

/** A whole parsed backup document. */
data class BackupData(
    val version: Int,
    val exportedAt: Long,
    val songs: List<BackupSong>,
    val libraries: List<BackupLibrary>,
    val settings: BackupSettings? = null,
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
    /** Default-SONGS tracks that took the backup's NAAT/QAWWALI. */
    val categoriesRestored: Int = 0,
    /** Tracks whose on-phone category differed and was kept as-is. */
    val categoryConflictsKept: Int = 0,
    /** Tracks whose missing lyrics (or missing half) were filled in. */
    val lyricsRestored: Int = 0,
    /** Tracks whose differing on-phone lyrics were kept, not replaced. */
    val lyricsKeptExisting: Int = 0,
    /** Missing songs that carry lyrics, restored once downloaded + re-imported. */
    val lyricsForMissingSongs: Int = 0,
    /** Preference values actually changed by the restore. */
    val settingsRestored: Int = 0,
    /** Tracks whose missing duration/quality/favourited-at was filled in. */
    val metadataRestored: Int = 0,
    /** Bookmarks/chapters/notes added (add-only; duplicates skipped). */
    val bookmarksRestored: Int = 0,
    /** Missing songs that carry bookmarks, restored on re-import. */
    val bookmarksForMissingSongs: Int = 0,
)

/** How a backup category merges into the category already on the phone. */
enum class CategoryMerge { APPLY, KEEP_EXISTING, NO_CHANGE }

/**
 * Category merge policy (see file header): the backup may only lift a
 * track out of the default SONGS bucket; it never moves a track the
 * user has already categorised on this phone, and an absent category
 * (v1 backup) changes nothing.
 */
fun categoryMerge(existingCategory: String, backupCategory: String?): CategoryMerge =
    when {
        backupCategory == null -> CategoryMerge.NO_CHANGE
        backupCategory == existingCategory -> CategoryMerge.NO_CHANGE
        existingCategory == ContentCategory.SONGS.name -> CategoryMerge.APPLY
        else -> CategoryMerge.KEEP_EXISTING
    }

/** Outcome of merging backup lyrics into lyrics already on the phone. */
data class LyricsMerge(
    val syncedLrc: String?,
    val plainLyrics: String?,
    /** True when the merged result differs from what is on the phone. */
    val changed: Boolean,
    /** True when a differing on-phone half was kept over the backup's. */
    val keptExistingConflict: Boolean,
    val isCustom: Boolean = false,
    val offsetMs: Long = 0L,
    val hasOffsetProfile: Boolean = false,
    /** Merged translation/transliteration (v2.83), already stripped
     * when stale against the merged original. */
    val alternate: LyricsAlternate? = null,
)

/**
 * Lyrics merge policy: fill only the missing half, never replace a
 * half that is already there — with one exception that protects the
 * user's own words across phones: custom (pasted) lyrics in the
 * backup replace merely-fetched lyrics on the phone, while fetched
 * lyrics in a backup never replace custom lyrics on the phone. The
 * timing offset follows whichever side's lyrics win, or fills in
 * when the phone has none set.
 */
fun mergeLyrics(existing: BackupLyrics?, backup: BackupLyrics?): LyricsMerge {
    // Alternate (translation/transliteration) merge: the phone's own
    // alternate always wins; the backup's only fills a gap, and only
    // while its checksum still matches the merged original — a stale
    // alternate is stripped, never shown against different words.
    fun pickAlternate(
        mergedSynced: String?,
        mergedPlain: String?,
        preferred: LyricsAlternate?,
        fallback: LyricsAlternate?,
    ): LyricsAlternate? {
        val original = LyricsTranslation.originalText(mergedSynced, mergedPlain)
        return LyricsTranslation.currentOrNull(preferred, original)
            ?: LyricsTranslation.currentOrNull(fallback, original)
    }
    if (backup == null) {
        return LyricsMerge(
            existing?.syncedLrc, existing?.plainLyrics, false, false,
            existing?.isCustom ?: false, existing?.offsetMs ?: 0L,
            existing?.hasOffsetProfile ?: false,
            alternate = existing?.alternate(),
        )
    }
    if (existing == null) {
        return LyricsMerge(
            backup.syncedLrc, backup.plainLyrics, true, false,
            backup.isCustom, LyricsOffset.clamp(backup.offsetMs),
            backup.hasOffsetProfile,
            alternate = pickAlternate(
                backup.syncedLrc, backup.plainLyrics,
                backup.alternate(), null,
            ),
        )
    }
    if (existing.isCustom && !backup.isCustom) {
        val differs = backup.syncedLrc != null &&
            backup.syncedLrc != existing.syncedLrc ||
            backup.plainLyrics != null &&
            backup.plainLyrics != existing.plainLyrics
        // Still fill a half the custom lyrics do not have.
        val synced = existing.syncedLrc ?: backup.syncedLrc
        val plain = existing.plainLyrics ?: backup.plainLyrics
        val alternate = pickAlternate(
            synced, plain, existing.alternate(), backup.alternate(),
        )
        return LyricsMerge(
            synced, plain,
            changed = synced != existing.syncedLrc ||
                plain != existing.plainLyrics ||
                alternate != existing.alternate(),
            keptExistingConflict = differs,
            isCustom = true,
            offsetMs = existing.offsetMs,
            hasOffsetProfile = existing.hasOffsetProfile,
            alternate = alternate,
        )
    }
    if (backup.isCustom && !existing.isCustom) {
        val synced = backup.syncedLrc ?: existing.syncedLrc
        val plain = backup.plainLyrics ?: existing.plainLyrics
        // The backup's custom original wins, so its alternate is
        // preferred; the phone's alternate survives only if it still
        // matches the merged original.
        val alternate = pickAlternate(
            synced, plain, backup.alternate(), existing.alternate(),
        )
        return LyricsMerge(
            synced, plain,
            changed = synced != existing.syncedLrc ||
                plain != existing.plainLyrics || !existing.isCustom ||
                LyricsOffset.clamp(backup.offsetMs) != existing.offsetMs ||
                backup.hasOffsetProfile != existing.hasOffsetProfile ||
                alternate != existing.alternate(),
            keptExistingConflict = false,
            isCustom = true,
            offsetMs = LyricsOffset.clamp(backup.offsetMs),
            hasOffsetProfile = backup.hasOffsetProfile,
            alternate = alternate,
        )
    }
    var changed = false
    var conflict = false
    val synced = when {
        existing.syncedLrc != null -> {
            if (backup.syncedLrc != null && backup.syncedLrc != existing.syncedLrc) {
                conflict = true
            }
            existing.syncedLrc
        }
        backup.syncedLrc != null -> {
            changed = true
            backup.syncedLrc
        }
        else -> null
    }
    val plain = when {
        existing.plainLyrics != null -> {
            if (backup.plainLyrics != null && backup.plainLyrics != existing.plainLyrics) {
                conflict = true
            }
            existing.plainLyrics
        }
        backup.plainLyrics != null -> {
            changed = true
            backup.plainLyrics
        }
        else -> null
    }
    // A saved per-song profile on the phone wins as-is (explicit 0
    // included); only a track still following the default adopts
    // the backup's profile.
    val offsetMs: Long
    val hasOffsetProfile: Boolean
    if (existing.hasOffsetProfile) {
        offsetMs = existing.offsetMs
        hasOffsetProfile = true
    } else {
        offsetMs = LyricsOffset.clamp(backup.offsetMs)
        hasOffsetProfile = backup.hasOffsetProfile
    }
    if (offsetMs != existing.offsetMs ||
        hasOffsetProfile != existing.hasOffsetProfile
    ) {
        changed = true
    }
    val isCustom = existing.isCustom || backup.isCustom
    if (isCustom != existing.isCustom) changed = true
    val alternate = pickAlternate(
        synced, plain, existing.alternate(), backup.alternate(),
    )
    if (alternate != existing.alternate()) changed = true
    return LyricsMerge(
        synced, plain, changed, conflict, isCustom, offsetMs,
        hasOffsetProfile, alternate,
    )
}

object BackupFormat {
    /** Current format. v1 documents remain readable (see file header). */
    const val VERSION = 2

    private const val KEY_VERSION = "version"
    private const val KEY_EXPORTED_AT = "exportedAt"
    private const val KEY_SONGS = "songs"
    private const val KEY_LIBRARIES = "libraries"
    private const val KEY_SETTINGS = "settings"
    private const val KEY_VIDEO_ID = "videoId"
    private const val KEY_TITLE = "title"
    private const val KEY_UPLOADER = "uploader"
    private const val KEY_FAVOURITE = "favourite"
    private const val KEY_CATEGORY = "category"
    private const val KEY_FAVORITED_AT = "favoritedAt"
    private const val KEY_DURATION_SEC = "durationSec"
    private const val KEY_QUALITY_LABEL = "qualityLabel"
    private const val KEY_LYRICS = "lyrics"
    private const val KEY_PLAY_COUNT = "playCount"
    private const val KEY_LAST_PLAYED_AT = "lastPlayedAt"
    private const val KEY_SYNCED_LRC = "syncedLrc"
    private const val KEY_PLAIN_LYRICS = "plainLyrics"
    private const val KEY_LYRICS_CUSTOM = "isCustom"
    private const val KEY_LYRICS_OFFSET_MS = "offsetMs"
    private const val KEY_LYRICS_OFFSET_PROFILE = "hasOffsetProfile"
    private const val KEY_ALTERNATE_LYRICS = "alternateLyrics"
    private const val KEY_ALTERNATE_KIND = "alternateKind"
    private const val KEY_ALTERNATE_LANGUAGE = "alternateLanguage"
    private const val KEY_ALTERNATE_CHECKSUM = "alternateOriginalChecksum"
    private const val KEY_NAME = "name"
    private const val KEY_SONG_VIDEO_IDS = "songVideoIds"
    private const val KEY_CUSTOM_ARTWORK_FILE = "customArtworkFileName"
    private const val KEY_ALBUM = "album"
    private const val KEY_RELEASE_YEAR = "releaseYear"
    private const val KEY_GENRE = "genre"
    private const val KEY_BOOKMARKS = "bookmarks"
    private const val KEY_POSITION_MS = "positionMs"
    private const val KEY_END_POSITION_MS = "endPositionMs"
    private const val KEY_NOTE = "note"
    private const val KEY_KIND = "kind"
    private const val KEY_CREATED_AT = "createdAt"
    private const val KEY_UPDATED_AT = "updatedAt"

    /** Serializes [data] to pretty-printed JSON, safe to save/share. */
    fun toJson(data: BackupData): String {
        val songs = JSONArray()
        data.songs.forEach { song ->
            val obj = JSONObject()
                .put(KEY_VIDEO_ID, song.videoId)
                .put(KEY_TITLE, song.title)
                .put(KEY_UPLOADER, song.uploader)
                .put(KEY_FAVOURITE, song.isFavourite)
            // Optional fields are omitted, never written as null/default,
            // so "absent" keeps its meaning on the importing phone.
            song.category?.let { obj.put(KEY_CATEGORY, it) }
            song.favoritedAt?.let { obj.put(KEY_FAVORITED_AT, it) }
            if (song.durationSec > 0) obj.put(KEY_DURATION_SEC, song.durationSec)
            if (song.playCount > 0) obj.put(KEY_PLAY_COUNT, song.playCount)
            song.lastPlayedAt?.takeIf { it > 0L }
                ?.let { obj.put(KEY_LAST_PLAYED_AT, it) }
            song.qualityLabel?.takeIf { it.isNotBlank() }
                ?.let { obj.put(KEY_QUALITY_LABEL, it) }
            song.album?.takeIf { it.isNotBlank() }
                ?.let { obj.put(KEY_ALBUM, it) }
            song.releaseYear?.takeIf {
                it in MetadataEditor.MIN_YEAR..MetadataEditor.MAX_YEAR
            }?.let { obj.put(KEY_RELEASE_YEAR, it) }
            song.genre?.takeIf { it.isNotBlank() }
                ?.let { obj.put(KEY_GENRE, it) }
            CustomArtwork.sanitizedBackupFileName(
                song.customArtworkFileName, CustomArtwork.Owner.SONG,
            )?.let { obj.put(KEY_CUSTOM_ARTWORK_FILE, it) }
            song.lyrics?.let { lyrics ->
                val lyricsObj = JSONObject()
                lyrics.syncedLrc?.takeIf { it.isNotBlank() }
                    ?.let { lyricsObj.put(KEY_SYNCED_LRC, it) }
                lyrics.plainLyrics?.takeIf { it.isNotBlank() }
                    ?.let { lyricsObj.put(KEY_PLAIN_LYRICS, it) }
                // Custom flag / offset only when set, so older app
                // versions reading this backup simply ignore them.
                if (lyrics.isCustom) lyricsObj.put(KEY_LYRICS_CUSTOM, true)
                if (lyrics.offsetMs != 0L) {
                    lyricsObj.put(
                        KEY_LYRICS_OFFSET_MS, LyricsOffset.clamp(lyrics.offsetMs),
                    )
                }
                if (lyrics.hasOffsetProfile) {
                    lyricsObj.put(KEY_LYRICS_OFFSET_PROFILE, true)
                }
                // Alternate only as a complete set (text + checksum):
                // a partial alternate could never be trusted against
                // an original, so it is not written at all.
                lyrics.alternate()?.let { alternate ->
                    lyricsObj.put(KEY_ALTERNATE_LYRICS, alternate.text)
                    lyricsObj.put(KEY_ALTERNATE_KIND, alternate.kind.name)
                    lyricsObj.put(
                        KEY_ALTERNATE_LANGUAGE, alternate.language.tag,
                    )
                    lyricsObj.put(
                        KEY_ALTERNATE_CHECKSUM,
                        alternate.originalChecksum,
                    )
                }
                if (lyricsObj.length() > 0) obj.put(KEY_LYRICS, lyricsObj)
            }
            // Bookmarks (v2.79): sanitised on the way out too, so a
            // hand-built BackupData cannot write an impossible row.
            val bookmarks = JSONArray()
            BookmarkPolicy.sorted(
                song.bookmarks.map { mark ->
                    TrackBookmark(
                        songId = 0,
                        positionMs = mark.positionMs,
                        endPositionMs = mark.endPositionMs,
                        title = mark.title,
                        note = mark.note,
                        kind = mark.kind,
                        category = mark.category,
                        createdAt = mark.createdAt,
                        updatedAt = mark.updatedAt,
                    )
                },
            ).take(BookmarkPolicy.MAX_PER_TRACK).forEach { mark ->
                val position = BookmarkPolicy.clampPosition(
                    mark.positionMs, song.durationSec * 1000L,
                )
                val markObj = JSONObject()
                    .put(KEY_POSITION_MS, position)
                    .put(KEY_KIND, mark.bookmarkKind.name)
                    .put(
                        KEY_CATEGORY,
                        ContentCategory.fromName(mark.category).name,
                    )
                BookmarkPolicy.sanitizeEnd(
                    position, mark.endPositionMs,
                    song.durationSec * 1000L,
                )?.let { markObj.put(KEY_END_POSITION_MS, it) }
                BookmarkPolicy.sanitizeTitle(mark.title)
                    .takeIf { it.isNotEmpty() }
                    ?.let { markObj.put(KEY_TITLE, it) }
                BookmarkPolicy.sanitizeNote(mark.note)
                    .takeIf { it.isNotEmpty() }
                    ?.let { markObj.put(KEY_NOTE, it) }
                if (mark.createdAt > 0L) {
                    markObj.put(KEY_CREATED_AT, mark.createdAt)
                }
                if (mark.updatedAt > 0L) {
                    markObj.put(KEY_UPDATED_AT, mark.updatedAt)
                }
                bookmarks.put(markObj)
            }
            if (bookmarks.length() > 0) obj.put(KEY_BOOKMARKS, bookmarks)
            songs.put(obj)
        }
        val libraries = JSONArray()
        data.libraries.forEach { library ->
            val obj = JSONObject()
                .put(KEY_NAME, library.name)
                .put(KEY_SONG_VIDEO_IDS, JSONArray(library.songVideoIds))
            CustomArtwork.sanitizedBackupFileName(
                library.customArtworkFileName, CustomArtwork.Owner.PLAYLIST,
            )?.let { obj.put(KEY_CUSTOM_ARTWORK_FILE, it) }
            libraries.put(obj)
        }
        val root = JSONObject()
            .put(KEY_VERSION, data.version)
            .put(KEY_EXPORTED_AT, data.exportedAt)
            .put(KEY_SONGS, songs)
            .put(KEY_LIBRARIES, libraries)
        data.settings?.let { root.put(KEY_SETTINGS, settingsToJson(it)) }
        return root.toString(2)
    }

    private fun settingsToJson(settings: BackupSettings): JSONObject {
        val obj = JSONObject()
        settings.bluetoothAutoplay?.let { obj.put("bluetoothAutoplay", it) }
        settings.carModeOpenOnBluetooth?.let {
            obj.put("carModeOpenOnBluetooth", it)
        }
        settings.autoResume?.let { obj.put("autoResume", it) }
        settings.hindiUrduOnly?.let { obj.put("hindiUrduOnly", it) }
        settings.autoStartShareDownloads?.let { obj.put("autoStartShareDownloads", it) }
        settings.downloadQuality?.let { obj.put("downloadQuality", it) }
        settings.wifiOnlyDownloads?.let { obj.put("wifiOnlyDownloads", it) }
        settings.maxConcurrentDownloads?.let { obj.put("maxConcurrentDownloads", it) }
        settings.autoRetryDownloads?.let { obj.put("autoRetryDownloads", it) }
        settings.downloadGlobalSpeedLimitKbPerSec?.let {
            obj.put("downloadGlobalSpeedLimitKbPerSec", it)
        }
        settings.downloadPerDownloadSpeedLimitKbPerSec?.let {
            obj.put("downloadPerDownloadSpeedLimitKbPerSec", it)
        }
        settings.mobileDailyBudgetMb?.let {
            obj.put("mobileDailyBudgetMb", it)
        }
        settings.mobileMonthlyBudgetMb?.let {
            obj.put("mobileMonthlyBudgetMb", it)
        }
        settings.budgetAction?.let { obj.put("budgetAction", it) }
        settings.wifiUnlimitedDataSaver?.let {
            obj.put("wifiUnlimitedDataSaver", it)
        }
        settings.eqEnabled?.let { obj.put("eqEnabled", it) }
        settings.eqPreset?.let { obj.put("eqPreset", it) }
        settings.eqCustomBands?.let { obj.put("eqCustomBands", it) }
        settings.bassBoost?.let { obj.put("bassBoost", it) }
        settings.musicSpeed?.let { obj.put("musicSpeed", it.toDouble()) }
        settings.naatSpeed?.let { obj.put("naatSpeed", it.toDouble()) }
        settings.qawwaliSpeed?.let { obj.put("qawwaliSpeed", it.toDouble()) }
        settings.lyricsGlobalOffsetMs?.let {
            obj.put("lyricsGlobalOffsetMs", LyricsOffset.clamp(it))
        }
        return obj
    }

    /**
     * Parses a backup document (v1 or v2). Lenient about missing
     * optional fields and duplicate entries (first one wins), strict
     * about the document being a backup this app understands. Values
     * are validated/clamped here so a hand-edited backup cannot push
     * the app into an impossible state.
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
                // Unknown category names are ignored, not fatal: the
                // rest of the backup is still worth restoring.
                category = obj.optString(KEY_CATEGORY).trim()
                    .takeIf { name ->
                        ContentCategory.entries.any { it.name == name }
                    },
                favoritedAt = obj.optLong(KEY_FAVORITED_AT, 0L)
                    .takeIf { it > 0L },
                durationSec = obj.optLong(KEY_DURATION_SEC, 0L)
                    .coerceAtLeast(0L),
                qualityLabel = obj.optString(KEY_QUALITY_LABEL).trim()
                    .takeIf { it.isNotEmpty() },
                lyrics = parseLyrics(obj.optJSONObject(KEY_LYRICS)),
                playCount = obj.optInt(KEY_PLAY_COUNT, 0).coerceAtLeast(0),
                lastPlayedAt = obj.optLong(KEY_LAST_PLAYED_AT, 0L)
                    .takeIf { it > 0L },
                customArtworkFileName = CustomArtwork.sanitizedBackupFileName(
                    obj.optString(KEY_CUSTOM_ARTWORK_FILE),
                    CustomArtwork.Owner.SONG,
                ),
                // Hand-edited values are validated like editor
                // input: over-long/control-char text and impossible
                // years are dropped, never stored.
                album = obj.optString(KEY_ALBUM).trim()
                    .takeIf {
                        it.isNotEmpty() &&
                            it.length <= MetadataEditor.MAX_TEXT_LENGTH
                    },
                releaseYear = obj.optInt(KEY_RELEASE_YEAR, 0)
                    .takeIf {
                        it in MetadataEditor.MIN_YEAR..MetadataEditor.MAX_YEAR
                    },
                genre = obj.optString(KEY_GENRE).trim()
                    .takeIf {
                        it.isNotEmpty() &&
                            it.length <= MetadataEditor.MAX_TEXT_LENGTH
                    },
                bookmarks = parseBookmarks(
                    obj.optJSONArray(KEY_BOOKMARKS),
                    obj.optLong(KEY_DURATION_SEC, 0L)
                        .coerceAtLeast(0L) * 1000L,
                ),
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
            libraries += BackupLibrary(
                name = name,
                songVideoIds = ids,
                customArtworkFileName = CustomArtwork.sanitizedBackupFileName(
                    obj.optString(KEY_CUSTOM_ARTWORK_FILE),
                    CustomArtwork.Owner.PLAYLIST,
                ),
            )
        }

        return BackupData(
            version = version,
            exportedAt = root.optLong(KEY_EXPORTED_AT, 0L),
            songs = songs,
            libraries = libraries,
            settings = root.optJSONObject(KEY_SETTINGS)?.let { parseSettings(it) },
        )
    }

    /**
     * Bookmarks from a backup (v2.79), validated like editor input:
     * positions clamp into the track, titles/notes are sanitised and
     * capped, unknown kinds/sections normalise, duplicates inside
     * the document collapse, and the per-track cap holds. A bad row
     * is dropped, never fatal to the rest of the backup.
     */
    private fun parseBookmarks(
        array: JSONArray?,
        durationMs: Long,
    ): List<BackupBookmark> {
        if (array == null) return emptyList()
        val parsed = mutableListOf<BackupBookmark>()
        for (i in 0 until array.length()) {
            if (parsed.size >= BookmarkPolicy.MAX_PER_TRACK) break
            val obj = array.optJSONObject(i) ?: continue
            val position = BookmarkPolicy.clampPosition(
                obj.optLong(KEY_POSITION_MS, -1L), durationMs,
            )
            if (obj.optLong(KEY_POSITION_MS, -1L) < 0L) continue
            val candidate = BackupBookmark(
                positionMs = position,
                endPositionMs = BookmarkPolicy.sanitizeEnd(
                    position,
                    obj.optLong(KEY_END_POSITION_MS, -1L)
                        .takeIf { it >= 0L },
                    durationMs,
                ),
                title = BookmarkPolicy.sanitizeTitle(
                    obj.optString(KEY_TITLE),
                ),
                note = BookmarkPolicy.sanitizeNote(
                    obj.optString(KEY_NOTE),
                ),
                kind = BookmarkKind.fromName(
                    obj.optString(KEY_KIND).trim(),
                ).name,
                category = ContentCategory.fromName(
                    obj.optString(KEY_CATEGORY).trim(),
                ).name,
                createdAt = obj.optLong(KEY_CREATED_AT, 0L)
                    .coerceAtLeast(0L),
                updatedAt = obj.optLong(KEY_UPDATED_AT, 0L)
                    .coerceAtLeast(0L),
            )
            val duplicate = parsed.any { existing ->
                existing.kind == candidate.kind &&
                    existing.title.equals(
                        candidate.title, ignoreCase = true,
                    ) &&
                    kotlin.math.abs(
                        existing.positionMs - candidate.positionMs,
                    ) <= BookmarkPolicy.DUPLICATE_WINDOW_MS
            }
            if (!duplicate) parsed += candidate
        }
        return parsed.sortedBy { it.positionMs }
    }

    private fun parseLyrics(obj: JSONObject?): BackupLyrics? {
        if (obj == null) return null
        // Lyrics text is kept verbatim (only blank counts as absent):
        // trimming would eat intentional leading blank lines in LRC.
        val synced = obj.optString(KEY_SYNCED_LRC).takeIf { it.isNotBlank() }
        val plain = obj.optString(KEY_PLAIN_LYRICS).takeIf { it.isNotBlank() }
        return if (synced == null && plain == null) {
            null
        } else {
            BackupLyrics(
                syncedLrc = synced,
                plainLyrics = plain,
                // Absent in older backups = fetched lyrics; a
                // non-zero offset there was user-set, so it counts
                // as a saved profile even without the newer flag.
                isCustom = obj.optBoolean(KEY_LYRICS_CUSTOM, false),
                offsetMs = LyricsOffset.clamp(
                    obj.optLong(KEY_LYRICS_OFFSET_MS, 0L),
                ),
                hasOffsetProfile = obj.optBoolean(
                    KEY_LYRICS_OFFSET_PROFILE, false,
                ) || obj.optLong(KEY_LYRICS_OFFSET_MS, 0L) != 0L,
                // Alternate (v2.83): absent in older backups. A
                // hand-edited partial set is dropped by alternate()
                // rather than trusted without its checksum.
                alternateLyrics = obj.optString(KEY_ALTERNATE_LYRICS)
                    .takeIf { it.isNotBlank() },
                alternateKind = obj.optString(KEY_ALTERNATE_KIND)
                    .takeIf { it.isNotBlank() },
                alternateLanguage = obj.optString(KEY_ALTERNATE_LANGUAGE)
                    .takeIf { it.isNotBlank() },
                alternateOriginalChecksum =
                    obj.optString(KEY_ALTERNATE_CHECKSUM)
                        .takeIf { it.isNotBlank() },
            )
        }
    }

    private fun parseSettings(obj: JSONObject): BackupSettings {
        fun bool(key: String): Boolean? = obj.opt(key) as? Boolean
        fun int(key: String): Int? = (obj.opt(key) as? Number)?.toInt()
        fun string(key: String): String? =
            (obj.opt(key) as? String)?.trim()?.takeIf { it.isNotEmpty() }
        return BackupSettings(
            bluetoothAutoplay = bool("bluetoothAutoplay"),
            carModeOpenOnBluetooth = bool("carModeOpenOnBluetooth"),
            autoResume = bool("autoResume"),
            hindiUrduOnly = bool("hindiUrduOnly"),
            autoStartShareDownloads = bool("autoStartShareDownloads"),
            downloadQuality = string("downloadQuality")?.takeIf {
                it == SettingsStore.QUALITY_MP3_128 ||
                    it == SettingsStore.QUALITY_MP3_320 ||
                    it == SettingsStore.QUALITY_M4A_BEST
            },
            wifiOnlyDownloads = bool("wifiOnlyDownloads"),
            maxConcurrentDownloads = int("maxConcurrentDownloads")
                ?.coerceIn(1, 3),
            autoRetryDownloads = bool("autoRetryDownloads"),
            downloadGlobalSpeedLimitKbPerSec =
                int("downloadGlobalSpeedLimitKbPerSec")?.let {
                    com.offerpk.musicdownloader.download
                        .DownloadDataSaver.sanitizeSpeedKbPerSec(it)
                },
            downloadPerDownloadSpeedLimitKbPerSec =
                int("downloadPerDownloadSpeedLimitKbPerSec")?.let {
                    com.offerpk.musicdownloader.download
                        .DownloadDataSaver.sanitizeSpeedKbPerSec(it)
                },
            mobileDailyBudgetMb = int("mobileDailyBudgetMb")?.let {
                com.offerpk.musicdownloader.download
                    .DownloadDataSaver.sanitizeBudgetMb(it)
            },
            mobileMonthlyBudgetMb = int("mobileMonthlyBudgetMb")?.let {
                com.offerpk.musicdownloader.download
                    .DownloadDataSaver.sanitizeBudgetMb(it)
            },
            budgetAction = string("budgetAction")?.takeIf {
                it == "WARN_ONLY" || it == "PAUSE_AT_LIMIT"
            },
            wifiUnlimitedDataSaver = bool("wifiUnlimitedDataSaver"),
            eqEnabled = bool("eqEnabled"),
            eqPreset = string("eqPreset")?.take(64),
            eqCustomBands = string("eqCustomBands")?.takeIf {
                it.matches(Regex("-?\\d+(,-?\\d+){0,9}"))
            },
            bassBoost = int("bassBoost")?.coerceIn(0, 1000),
            musicSpeed = (obj.opt("musicSpeed") as? Number)?.toFloat()
                ?.takeIf { it.isFinite() }?.coerceIn(0.25f, 3f),
            naatSpeed = (obj.opt("naatSpeed") as? Number)?.toFloat()
                ?.takeIf { it.isFinite() }?.coerceIn(0.25f, 3f),
            qawwaliSpeed = (obj.opt("qawwaliSpeed") as? Number)?.toFloat()
                ?.takeIf { it.isFinite() }?.coerceIn(0.25f, 3f),
            lyricsGlobalOffsetMs = (obj.opt("lyricsGlobalOffsetMs")
                as? Number)?.toLong()?.let { LyricsOffset.clamp(it) },
        )
    }
}

/**
 * Reads/writes backups against the real repositories. The UI only has to
 * hand [exportJson]'s result to a file/share sheet and feed a picked
 * file's text to [importJson], then show the [ImportResult].
 * [lyricsRepository] / [settings] are optional so older call sites keep
 * working; when absent, that part is simply not exported/restored.
 */
class BackupManager(
    private val songRepository: SongRepository,
    private val libraryRepository: LibraryRepository,
    private val lyricsRepository: LyricsRepository? = null,
    private val settings: SettingsStore? = null,
    /** App-private custom_artwork folder, for same-phone relink only. */
    private val artworkDir: java.io.File? = null,
    /** Bookmarks/chapters/notes (v2.79); absent = not exported/restored. */
    private val bookmarkRepository: TrackBookmarkRepository? = null,
) {
    /** Builds the backup JSON for everything currently in the database. */
    suspend fun exportJson(): String {
        val lyricsBySongId = lyricsRepository?.all()
            ?.associateBy { it.songId } ?: emptyMap()
        val bookmarksBySongId = bookmarkRepository?.all()
            ?.groupBy { it.songId } ?: emptyMap()
        val songs = songRepository.getAllSongsOnce().map { song ->
            val lyrics = lyricsBySongId[song.id]?.let { row ->
                val synced = row.syncedLrc?.takeIf { it.isNotBlank() }
                val plain = row.plainLyrics?.takeIf { it.isNotBlank() }
                if (synced == null && plain == null) {
                    null
                } else {
                    BackupLyrics(
                        syncedLrc = synced,
                        plainLyrics = plain,
                        isCustom = row.isCustom,
                        offsetMs = row.offsetMs,
                        hasOffsetProfile = row.hasOffsetProfile,
                        // Only a current alternate is exported; a
                        // stale one is stripped here, not carried
                        // into a backup to mislabel lyrics later.
                        alternateLyrics =
                            row.currentAlternate()?.text,
                        alternateKind =
                            row.currentAlternate()?.kind?.name,
                        alternateLanguage =
                            row.currentAlternate()?.language?.tag,
                        alternateOriginalChecksum =
                            row.currentAlternate()?.originalChecksum,
                    )
                }
            }
            BackupSong(
                videoId = song.videoId,
                title = song.title,
                uploader = song.uploader,
                isFavourite = song.isFavourite,
                category = ContentCategory.fromName(song.category).name,
                favoritedAt = song.favoritedAt,
                durationSec = song.durationSec,
                qualityLabel = song.qualityLabel,
                lyrics = lyrics,
                playCount = song.playCount,
                lastPlayedAt = song.lastPlayedAt,
                customArtworkFileName = CustomArtwork.backupFileName(
                    song.customArtworkPath, CustomArtwork.Owner.SONG,
                ),
                album = song.album,
                releaseYear = song.releaseYear,
                genre = song.genre,
                bookmarks = bookmarksBySongId[song.id].orEmpty().map { mark ->
                    BackupBookmark(
                        positionMs = mark.positionMs,
                        endPositionMs = mark.endPositionMs,
                        title = mark.title,
                        note = mark.note,
                        kind = mark.bookmarkKind.name,
                        category = ContentCategory
                            .fromName(mark.category).name,
                        createdAt = mark.createdAt,
                        updatedAt = mark.updatedAt,
                    )
                },
            )
        }
        val libraries = libraryRepository.getLibrariesOnce().map { library ->
            BackupLibrary(
                name = library.name,
                songVideoIds = libraryRepository
                    .getLibrarySongsOnce(library.id)
                    .map { it.videoId },
                customArtworkFileName = CustomArtwork.backupFileName(
                    library.customArtworkPath, CustomArtwork.Owner.PLAYLIST,
                ),
            )
        }
        return BackupFormat.toJson(
            BackupData(
                version = BackupFormat.VERSION,
                exportedAt = System.currentTimeMillis(),
                songs = songs,
                libraries = libraries,
                settings = settings?.let { snapshotSettings(it) },
            ),
        )
    }

    private fun snapshotSettings(store: SettingsStore): BackupSettings =
        BackupSettings(
            bluetoothAutoplay = store.bluetoothAutoplay,
            carModeOpenOnBluetooth = store.carModeOpenOnBluetooth,
            autoResume = store.autoResume,
            hindiUrduOnly = store.hindiUrduOnly,
            autoStartShareDownloads = store.autoStartShareDownloads,
            downloadQuality = store.downloadQuality,
            wifiOnlyDownloads = store.wifiOnlyDownloads,
            maxConcurrentDownloads = store.maxConcurrentDownloads,
            autoRetryDownloads = store.autoRetryDownloads,
            downloadGlobalSpeedLimitKbPerSec =
                store.downloadGlobalSpeedLimitKbPerSec,
            downloadPerDownloadSpeedLimitKbPerSec =
                store.downloadPerDownloadSpeedLimitKbPerSec,
            mobileDailyBudgetMb = store.mobileDailyBudgetMb,
            mobileMonthlyBudgetMb = store.mobileMonthlyBudgetMb,
            budgetAction = store.budgetAction,
            wifiUnlimitedDataSaver = store.wifiUnlimitedDataSaver,
            eqEnabled = store.eqEnabled,
            eqPreset = store.eqPreset,
            eqCustomBands = store.eqCustomBands,
            bassBoost = store.bassBoost,
            musicSpeed = store.speedForCategory(ContentCategory.SONGS),
            naatSpeed = store.speedForCategory(ContentCategory.NAAT),
            qawwaliSpeed = store.speedForCategory(ContentCategory.QAWWALI),
            lyricsGlobalOffsetMs = store.lyricsGlobalOffsetMs,
        )

    /**
     * The same backup document as [exportJson], wrapped in the
     * password-encrypted envelope (v2.71, see EncryptedBackup.kt).
     * Manual export only: the password is used for this one
     * derivation and never stored, so automatic backup — which runs
     * with nobody present to type it — stays plain by design.
     * CPU-heavy (PBKDF2); call off the main thread. The caller owns
     * [password] and wipes it after the call.
     */
    suspend fun exportEncryptedJson(password: CharArray): String =
        EncryptedBackupCrypto.encrypt(exportJson(), password)

    /**
     * Decrypts an encrypted envelope and merges it exactly like
     * [importJson]. A wrong password or a tampered file throws
     * [EncryptedBackupException] before anything is merged.
     * CPU-heavy (PBKDF2); call off the main thread. The caller owns
     * [password] and wipes it after the call.
     */
    suspend fun importEncryptedJson(
        envelopeText: String,
        password: CharArray,
    ): ImportResult =
        importJson(EncryptedBackupCrypto.decrypt(envelopeText, password))

    /**
     * Merges a backup into the current database (see file header).
     * Idempotent: importing the same backup twice changes nothing the
     * second time, apart from re-reporting still-missing songs and
     * conflicts it kept.
     */
    suspend fun importJson(json: String): ImportResult {
        val backup = BackupFormat.parse(json)

        // Resolve every backup song against what's on the phone.
        val presentByVideoId = mutableMapOf<String, Song>()
        val missingByVideoId = linkedMapOf<String, BackupSong>()
        var favouritesRestored = 0
        var categoriesRestored = 0
        var categoryConflictsKept = 0
        var lyricsRestored = 0
        var lyricsKeptExisting = 0
        var lyricsForMissingSongs = 0
        var metadataRestored = 0
        var bookmarksRestored = 0
        var bookmarksForMissingSongs = 0
        backup.songs.forEach { backupSong ->
            val existing = songRepository.getSongByVideoId(backupSong.videoId)
            if (existing == null) {
                missingByVideoId[backupSong.videoId] = backupSong
                if (backupSong.lyrics != null) lyricsForMissingSongs++
                if (backupSong.bookmarks.isNotEmpty()) {
                    bookmarksForMissingSongs++
                }
                return@forEach
            }
            presentByVideoId[backupSong.videoId] = existing

            if (backupSong.isFavourite && !existing.isFavourite) {
                songRepository.setFavourite(
                    existing.id, true,
                    backupSong.favoritedAt ?: System.currentTimeMillis(),
                )
                favouritesRestored++
            } else if (
                existing.isFavourite && existing.favoritedAt == null &&
                backupSong.favoritedAt != null
            ) {
                songRepository.setFavourite(existing.id, true, backupSong.favoritedAt)
                metadataRestored++
            }

            when (categoryMerge(existing.category, backupSong.category)) {
                CategoryMerge.APPLY -> {
                    songRepository.setCategory(existing.id, backupSong.category!!)
                    categoriesRestored++
                }
                CategoryMerge.KEEP_EXISTING -> categoryConflictsKept++
                CategoryMerge.NO_CHANGE -> Unit
            }

            // Fill-only metadata: an on-phone value is never replaced.
            if (existing.durationSec <= 0L && backupSong.durationSec > 0L) {
                songRepository.setDurationSec(existing.id, backupSong.durationSec)
                metadataRestored++
            }
            if (existing.qualityLabel.isNullOrBlank() &&
                !backupSong.qualityLabel.isNullOrBlank()
            ) {
                songRepository.setQualityLabel(existing.id, backupSong.qualityLabel)
                metadataRestored++
            }
            // Album/year/genre (v2.69), fill-only like the rest:
            // a value edited on this phone is never replaced by a
            // backup, and title/artist stay as they are here.
            val filledAlbum = existing.album ?: backupSong.album
            val filledYear = existing.releaseYear ?: backupSong.releaseYear
            val filledGenre = existing.genre ?: backupSong.genre
            if (filledAlbum != existing.album ||
                filledYear != existing.releaseYear ||
                filledGenre != existing.genre
            ) {
                songRepository.setMetadata(
                    existing.id,
                    TrackMetadata(
                        title = existing.title,
                        artist = existing.uploader,
                        album = filledAlbum,
                        year = filledYear,
                        genre = filledGenre,
                    ),
                )
                metadataRestored++
            }

            // Custom cover metadata: relink only when this phone
            // has no custom cover and the managed copy still exists
            // here. Never overwrite a cover chosen on this phone,
            // and image bytes never travel in the backup.
            if (existing.customArtworkPath.isNullOrBlank() &&
                backupSong.customArtworkFileName != null
            ) {
                val relinked = CustomArtworkStore.copyManagedForBackup(
                    artworkDir, backupSong.customArtworkFileName,
                    CustomArtwork.Owner.SONG, existing.id,
                )
                if (relinked != null) {
                    songRepository.setCustomArtworkPath(existing.id, relinked)
                    metadataRestored++
                }
            }

            // Listening stats merge upward only (see mergePlayStats).
            val (mergedCount, mergedLast) = mergePlayStats(
                existing.playCount,
                existing.lastPlayedAt,
                backupSong.playCount,
                backupSong.lastPlayedAt,
            )
            if (mergedCount != existing.playCount ||
                mergedLast != existing.lastPlayedAt
            ) {
                songRepository.setPlayStats(existing.id, mergedCount, mergedLast)
                metadataRestored++
            }

            if (backupSong.lyrics != null) {
                val repo = lyricsRepository
                if (repo == null) {
                    lyricsKeptExisting++
                } else {
                    val row = repo.cached(existing.id)
                    val existingLyrics = row?.let {
                        val synced = it.syncedLrc?.takeIf { s -> s.isNotBlank() }
                        val plain = it.plainLyrics?.takeIf { s -> s.isNotBlank() }
                        if (synced == null && plain == null) {
                            null
                        } else {
                            BackupLyrics(
                                synced, plain,
                                isCustom = it.isCustom,
                                offsetMs = it.offsetMs,
                                hasOffsetProfile = it.hasOffsetProfile,
                                alternateLyrics = it.alternateLyrics,
                                alternateKind = it.alternateKind,
                                alternateLanguage = it.alternateLanguage,
                                alternateOriginalChecksum =
                                    it.alternateOriginalChecksum,
                            )
                        }
                    }
                    val merged = mergeLyrics(existingLyrics, backupSong.lyrics)
                    if (merged.changed) {
                        repo.save(
                            TrackLyrics(
                                songId = existing.id,
                                syncedLrc = merged.syncedLrc,
                                plainLyrics = merged.plainLyrics,
                                fetchedAt = row?.fetchedAt
                                    ?: System.currentTimeMillis(),
                                isCustom = merged.isCustom,
                                offsetMs = merged.offsetMs,
                                hasOffsetProfile = merged.hasOffsetProfile,
                                alternateLyrics = merged.alternate?.text,
                                alternateKind =
                                    merged.alternate?.kind?.name,
                                alternateLanguage =
                                    merged.alternate?.language?.tag,
                                alternateOriginalChecksum =
                                    merged.alternate?.originalChecksum,
                            ),
                        )
                        lyricsRestored++
                    }
                    if (merged.keptExistingConflict) lyricsKeptExisting++
                }
            }

            // Bookmarks/chapters/notes (v2.79): add-only merge. The
            // repository skips duplicates and any bookmark whose
            // section snapshot does not match this track's section,
            // so a backup can never drag marks across sections and
            // re-importing adds zero. Nothing is deleted.
            if (backupSong.bookmarks.isNotEmpty()) {
                val repo = bookmarkRepository
                if (repo != null) {
                    // A category this same import just restored counts:
                    // the in-memory row still says SONGS, but the
                    // track's section is now the backup's.
                    val effectiveSong = if (
                        categoryMerge(
                            existing.category, backupSong.category,
                        ) == CategoryMerge.APPLY
                    ) {
                        existing.copy(category = backupSong.category!!)
                    } else {
                        existing
                    }
                    bookmarksRestored += repo.importForSong(
                        song = effectiveSong,
                        incoming = backupSong.bookmarks.map { mark ->
                            TrackBookmark(
                                songId = existing.id,
                                positionMs = mark.positionMs,
                                endPositionMs = mark.endPositionMs,
                                title = mark.title,
                                note = mark.note,
                                kind = mark.kind,
                                category = mark.category,
                                createdAt = mark.createdAt
                                    .takeIf { it > 0L }
                                    ?: System.currentTimeMillis(),
                                updatedAt = mark.updatedAt
                                    .takeIf { it > 0L }
                                    ?: System.currentTimeMillis(),
                            )
                        },
                        durationMs = maxOf(
                            existing.durationSec,
                            backupSong.durationSec,
                        ) * 1000L,
                    )
                }
            }
        }

        // Re-link libraries, matching existing ones by name. New links
        // are appended after existing tracks, in backup order, so a
        // restored playlist keeps its order without disturbing tracks
        // already in an on-phone playlist of the same name.
        val existingLibraries = libraryRepository.getLibrariesOnce()
            .associateBy { it.name.trim().lowercase() }
        var librariesCreated = 0
        var songsLinked = 0
        backup.libraries.forEach { backupLibrary ->
            val existingLibrary = existingLibraries[backupLibrary.name.lowercase()]
            val libraryId = existingLibrary?.id
                ?: libraryRepository.createLibrary(backupLibrary.name)
                    .also { librariesCreated++ }
            if (existingLibrary?.customArtworkPath.isNullOrBlank() &&
                backupLibrary.customArtworkFileName != null
            ) {
                val relinked = CustomArtworkStore.copyManagedForBackup(
                    artworkDir, backupLibrary.customArtworkFileName,
                    CustomArtwork.Owner.PLAYLIST, libraryId,
                )
                if (relinked != null) {
                    libraryRepository.setCustomArtworkPath(libraryId, relinked)
                    metadataRestored++
                }
            }
            var nextSortOrder = if (existingLibrary == null) {
                0L
            } else {
                (libraryRepository.maxSortOrder(libraryId) ?: -1L) + 1L
            }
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
                    libraryRepository.addSongToLibrary(
                        libraryId, song.id, nextSortOrder,
                    )
                    songsLinked++
                }
                nextSortOrder++
            }
        }

        val settingsRestored = backup.settings?.let { applySettings(it) } ?: 0

        return ImportResult(
            favouritesRestored = favouritesRestored,
            librariesCreated = librariesCreated,
            songsLinkedToLibraries = songsLinked,
            missingSongs = missingByVideoId.values.toList(),
            categoriesRestored = categoriesRestored,
            categoryConflictsKept = categoryConflictsKept,
            lyricsRestored = lyricsRestored,
            lyricsKeptExisting = lyricsKeptExisting,
            lyricsForMissingSongs = lyricsForMissingSongs,
            settingsRestored = settingsRestored,
            metadataRestored = metadataRestored,
            bookmarksRestored = bookmarksRestored,
            bookmarksForMissingSongs = bookmarksForMissingSongs,
        )
    }

    /**
     * Applies backup preferences, counting only values that actually
     * change so the summary can say exactly what the restore did and a
     * re-import reports zero. Absent (null) fields are left alone.
     */
    private fun applySettings(backup: BackupSettings): Int {
        val store = settings ?: return 0
        var changed = 0
        fun <T> apply(value: T?, current: T, set: (T) -> Unit) {
            if (value != null && value != current) {
                set(value)
                changed++
            }
        }
        apply(backup.bluetoothAutoplay, store.bluetoothAutoplay) {
            store.bluetoothAutoplay = it
        }
        apply(
            backup.carModeOpenOnBluetooth,
            store.carModeOpenOnBluetooth,
        ) { store.carModeOpenOnBluetooth = it }
        apply(backup.autoResume, store.autoResume) { store.autoResume = it }
        apply(backup.hindiUrduOnly, store.hindiUrduOnly) { store.hindiUrduOnly = it }
        apply(backup.autoStartShareDownloads, store.autoStartShareDownloads) {
            store.autoStartShareDownloads = it
        }
        // downloadQuality's setter also keeps audioFormat in step.
        apply(backup.downloadQuality, store.downloadQuality) {
            store.downloadQuality = it
        }
        apply(backup.wifiOnlyDownloads, store.wifiOnlyDownloads) {
            store.wifiOnlyDownloads = it
        }
        apply(backup.maxConcurrentDownloads, store.maxConcurrentDownloads) {
            store.maxConcurrentDownloads = it
        }
        apply(backup.autoRetryDownloads, store.autoRetryDownloads) {
            store.autoRetryDownloads = it
        }
        apply(
            backup.downloadGlobalSpeedLimitKbPerSec,
            store.downloadGlobalSpeedLimitKbPerSec,
        ) { store.downloadGlobalSpeedLimitKbPerSec = it }
        apply(
            backup.downloadPerDownloadSpeedLimitKbPerSec,
            store.downloadPerDownloadSpeedLimitKbPerSec,
        ) { store.downloadPerDownloadSpeedLimitKbPerSec = it }
        apply(backup.mobileDailyBudgetMb, store.mobileDailyBudgetMb) {
            store.mobileDailyBudgetMb = it
        }
        apply(
            backup.mobileMonthlyBudgetMb, store.mobileMonthlyBudgetMb,
        ) { store.mobileMonthlyBudgetMb = it }
        apply(backup.budgetAction, store.budgetAction) {
            store.budgetAction = it
        }
        apply(
            backup.wifiUnlimitedDataSaver, store.wifiUnlimitedDataSaver,
        ) { store.wifiUnlimitedDataSaver = it }
        apply(backup.eqEnabled, store.eqEnabled) { store.eqEnabled = it }
        apply(backup.eqPreset, store.eqPreset) { store.eqPreset = it }
        apply(backup.eqCustomBands, store.eqCustomBands) { store.eqCustomBands = it }
        apply(backup.bassBoost, store.bassBoost) { store.bassBoost = it }
        // Old backups carry only musicSpeed: that is the Songs
        // speed, and must not be spread into Naat/Qawwali.
        apply(
            backup.musicSpeed,
            store.speedForCategory(ContentCategory.SONGS),
        ) { store.setSpeedForCategory(ContentCategory.SONGS, it) }
        apply(
            backup.naatSpeed,
            store.speedForCategory(ContentCategory.NAAT),
        ) { store.setSpeedForCategory(ContentCategory.NAAT, it) }
        apply(
            backup.qawwaliSpeed,
            store.speedForCategory(ContentCategory.QAWWALI),
        ) { store.setSpeedForCategory(ContentCategory.QAWWALI, it) }
        apply(backup.lyricsGlobalOffsetMs, store.lyricsGlobalOffsetMs) {
            store.lyricsGlobalOffsetMs = it
        }
        return changed
    }
}
