package com.offerpk.musicdownloader.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * Restore preview + undo journal (v3.08).
 *
 * Audit that led here: picking a backup file imported it at once —
 * plain backups with no confirmation at all, encrypted ones as soon
 * as the password opened them. The merge itself was safe (add-only,
 * nothing deleted), but the user never saw what was inside the file
 * (how old, how big, how many songs/playlists/settings), could not
 * back out after picking the wrong file, and had no undo when a
 * restore changed settings/favourites/categories they did not want
 * changed. The same audit found whole groups of settings missing
 * from the backup (scheduler, theme, EQ auto-presets, crossfade,
 * loudness, shuffle/repeat, saved searches, smart playlists,
 * listening goals, auto-backup frequency/keep, discover Wi-Fi-only,
 * lyrics alternate language/visibility) — a new phone silently lost
 * them. Those now travel in [BackupSettings]; device/session state
 * (folder URIs, pending/held/failed downloads, playback session,
 * update timestamps, usage ledger, recent searches and listening
 * history) stays on the phone by design.
 *
 * Preview is computed without mutating anything, using the same
 * merge policies the import uses, so the numbers shown are the
 * numbers the restore will produce (bookmarks included: the exact
 * add-only merge is run against the current rows).
 *
 * Undo is a journal of inverse changes recorded during the import,
 * persisted by [RestoreJournalStore] (atomic file in
 * noBackupFilesDir since v3.85; a settings string before that,
 * migrated on first read) so it survives closing the summary and
 * restarting the app. Every inverse is guarded: a field is only
 * put back while it still holds the value the restore applied, so
 * undo can never stomp a change the user made after the restore.
 * A playlist the restore created is only deleted when it still
 * holds nothing beyond the links the restore added; otherwise the
 * playlist stays and only those links are removed. Undo never
 * deletes audio, and a relinked custom cover is only unlinked —
 * the managed copy file is left alone.
 */

/** What a restore would do, shown before anything is applied. */
data class BackupPreview(
    val formatVersion: Int,
    val exportedAt: Long,
    /** Size of the picked file in bytes (envelope size if encrypted). */
    val fileSizeBytes: Long,
    val totalSongs: Int,
    val presentSongs: Int,
    val missingSongs: Int,
    val favouritesToRestore: Int,
    val categoriesToApply: Int,
    val categoryConflictsKept: Int,
    val lyricsToRestore: Int,
    val lyricsKeptExisting: Int,
    val bookmarksToAdd: Int,
    val totalLibraries: Int,
    val librariesToCreate: Int,
    val linksToAdd: Int,
    /** Settings fields the backup carries. */
    val settingsPresent: Int,
    /** Of those, how many differ from this phone and will change. */
    val settingsThatWillChange: Int,
    /** Podcast subscriptions this backup would add (v3.72). */
    val podcastSubscriptionsToAdd: Int = 0,
    /** Of those, how many carry auto-download on (v3.74). */
    val podcastAutoDownloadToAdd: Int = 0,
    /**
     * v4.42: subscriptions already on this phone whose
     * toggles the restrictive merge would tighten
     * (auto-download off and/or Wi-Fi-only on, queued
     * auto episodes dequeued). A restore that only
     * restricts is a real change, never "nothing".
     */
    val podcastSubscriptionsToRestrict: Int = 0,
    /** v3.96: checksum verified, or legacy without one. */
    val integrityVerified: Boolean = false,
    val droppedUnknownCategorySongs: Int = 0,
    val droppedUnknownCategoryBookmarks: Int = 0,
    /** v4.18: radio favourites over cap on restore. */
    val radioFavouritesOverflow: Int = 0,
    /** v4.24 duplicate rows merged / bookmarks over cap. */
    val duplicateSongRowsMerged: Int = 0,
    val duplicateLibraryRowsMerged: Int = 0,
    val duplicateBookmarksOverCap: Int = 0,
    /** v4.24 smart playlists over cap on restore. */
    val smartPlaylistsOverflow: Int = 0,
    /** v4.27 podcast subscriptions over cap on restore. */
    val podcastSubscriptionsOverflow: Int = 0,
    /**
     * v4.36: fill-only song/playlist details the import
     * would restore (duration, quality, album/year/genre,
     * title/uploader blanks, cover relink, play stats, AI
     * tag, skip range, boost, earlier date-added, DJ
     * measurement, favourited-at), counted with the exact
     * import policies — a restore that only fills details
     * is not "changes nothing".
     */
    val metadataToRestore: Int = 0,
    /** Missing songs carrying lyrics, waiting for re-import. */
    val lyricsForMissingSongs: Int = 0,
    /** Missing songs carrying bookmarks, waiting likewise. */
    val bookmarksForMissingSongs: Int = 0,
    /**
     * v4.36: automatic backup will be ON after this restore
     * (the backup's frequency, or this phone's when the
     * backup says nothing). The folder itself never travels
     * in a backup, so the UI pairs this with the phone's
     * folder/permission state and says plainly when a folder
     * still needs choosing on this phone.
     */
    val autoBackupOnAfterRestore: Boolean = false,
) {
    /** True when confirming would change nothing on this phone. */
    val changesNothing: Boolean
        get() = favouritesToRestore == 0 && categoriesToApply == 0 &&
            lyricsToRestore == 0 && bookmarksToAdd == 0 &&
            librariesToCreate == 0 && linksToAdd == 0 &&
            settingsThatWillChange == 0 &&
            podcastSubscriptionsToAdd == 0 &&
            podcastSubscriptionsToRestrict == 0 &&
            metadataToRestore == 0
}

/** The song fields a restore can touch, before and after. */
data class SongRestoreState(
    val songId: Long,
    val isFavourite: Boolean,
    val favoritedAt: Long?,
    val category: String,
    val durationSec: Long,
    val qualityLabel: String?,
    val title: String,
    val uploader: String,
    val album: String?,
    val releaseYear: Int?,
    val genre: String?,
    val customArtworkPath: String?,
    val playCount: Int,
    val lastPlayedAt: Long?,
    val skipStartMs: Long? = null,
    val skipEndMs: Long? = null,
    val skipUpdatedAt: Long? = null,
    val boostSpeakerDb: Float? = null,
    val boostHeadphoneDb: Float? = null,
    val boostCarDb: Float? = null,
    /**
     * v4.36: the restore also touches the AI-download tag,
     * the original date-added and the Auto-DJ measurement;
     * without these in the journal, undo silently left all
     * three behind. Defaults keep old journals readable:
     * absent reads as untagged / unknown / unmeasured on
     * both sides, so no phantom put-back is invented.
     */
    val isAiDownload: Boolean = false,
    val dateAdded: Long = 0L,
    val djBpm: Float? = null,
    val djEnergy: Float? = null,
    val djConfidence: Float? = null,
    val djAnalyzedAt: Long? = null,
    val djFileSize: Long? = null,
    val djFileModifiedAt: Long? = null,
) {
    companion object {
        fun of(song: Song): SongRestoreState = SongRestoreState(
            songId = song.id,
            isFavourite = song.isFavourite,
            favoritedAt = song.favoritedAt,
            category = song.category,
            durationSec = song.durationSec,
            qualityLabel = song.qualityLabel,
            title = song.title,
            uploader = song.uploader,
            album = song.album,
            releaseYear = song.releaseYear,
            genre = song.genre,
            customArtworkPath = song.customArtworkPath,
            playCount = song.playCount,
            lastPlayedAt = song.lastPlayedAt,
            skipStartMs = song.skipStartMs,
            skipEndMs = song.skipEndMs,
            skipUpdatedAt = song.skipUpdatedAt,
            boostSpeakerDb = song.boostSpeakerDb,
            boostHeadphoneDb = song.boostHeadphoneDb,
            boostCarDb = song.boostCarDb,
            isAiDownload = song.isAiDownload,
            dateAdded = song.dateAdded,
            djBpm = song.djBpm,
            djEnergy = song.djEnergy,
            djConfidence = song.djConfidence,
            djAnalyzedAt = song.djAnalyzedAt,
            djFileSize = song.djFileSize,
            djFileModifiedAt = song.djFileModifiedAt,
        )
    }
}

/** One song whose fields the restore changed. */
data class SongUndoEntry(
    val before: SongRestoreState,
    val after: SongRestoreState,
)

/**
 * One guarded undo put-back decision (v4.36): apply only
 * while the row still holds exactly what the restore
 * applied; when the user changed it since, keep theirs and
 * count it kept — undo never stomps a newer choice.
 */
data class GuardedPutBack(
    val apply: Boolean,
    val kept: Boolean,
)

fun guardedPutBack(
    changed: Boolean,
    stillApplied: Boolean,
): GuardedPutBack = GuardedPutBack(
    apply = changed && stillApplied,
    kept = changed && !stillApplied,
)

/** AI-tag put-back: only the tag the restore itself set. */
fun aiTagPutBack(
    before: SongRestoreState,
    after: SongRestoreState,
    now: SongRestoreState,
): GuardedPutBack = guardedPutBack(
    changed = before.isAiDownload != after.isAiDownload,
    stillApplied = now.isAiDownload == after.isAiDownload,
)

/** Date-added put-back: the earlier time the restore set. */
fun dateAddedPutBack(
    before: SongRestoreState,
    after: SongRestoreState,
    now: SongRestoreState,
): GuardedPutBack = guardedPutBack(
    changed = before.dateAdded != after.dateAdded &&
        before.dateAdded > 0L,
    stillApplied = now.dateAdded == after.dateAdded,
)

/**
 * DJ measurement put-back as one unit (all six columns):
 * a re-measurement since the restore is the user's newer
 * truth and stays, counted kept.
 */
fun djPutBack(
    before: SongRestoreState,
    after: SongRestoreState,
    now: SongRestoreState,
): GuardedPutBack {
    fun dj(state: SongRestoreState) = listOf<Any?>(
        state.djBpm, state.djEnergy, state.djConfidence,
        state.djAnalyzedAt, state.djFileSize,
        state.djFileModifiedAt,
    )
    return guardedPutBack(
        changed = dj(before) != dj(after),
        stillApplied = dj(now) == dj(after),
    )
}

/**
 * Undo may delete a playlist the restore itself created
 * (v4.42) only while it is still exactly what the
 * restore left: same name, no songs beyond the links
 * undo already removed, and its cover is either the
 * relinked cover the restore set ([artworkAfter]) or
 * the pre-restore cover the artwork put-back already
 * restored ([artworkBefore]) — the put-back runs first,
 * so accepting only [artworkAfter] kept every created
 * playlist with a relinked cover forever. A cover the
 * user chose since (any third value), a rename, or a
 * song the user added keeps the playlist. Without a
 * journal artwork entry both values are null, so a
 * user-added cover still keeps it.
 */
fun undoCreatedLibraryDeletable(
    nameMatches: Boolean,
    songsEmpty: Boolean,
    currentArtworkPath: String?,
    artworkBefore: String?,
    artworkAfter: String?,
): Boolean =
    nameMatches && songsEmpty &&
        (currentArtworkPath == artworkAfter ||
            currentArtworkPath == artworkBefore)

/**
 * v4.36: automatic backup is on but cannot run on this
 * phone yet — no folder chosen, or the chosen folder's
 * permission was lost. The folder never travels in a
 * backup, so a restored frequency alone must never read
 * as "automatic backup is working".
 */
fun autoBackupFolderPending(
    frequency: String?,
    folderUri: String?,
    permissionLost: Boolean,
): Boolean =
    (frequency == AutoBackupFrequency.DAILY.name ||
        frequency == AutoBackupFrequency.WEEKLY.name) &&
        (folderUri.isNullOrBlank() || permissionLost)

/**
 * One existing podcast subscription whose toggles a
 * restore tightened (v4.43): before and after, so undo
 * can put the toggles back guarded, field by field.
 * Added subscriptions are never journalled — undo
 * never unsubscribes (zero deletion); only the
 * restriction a restore applied to a show already on
 * this phone is undoable.
 */
data class PodcastToggleUndoEntry(
    val url: String,
    val beforeAutoDownload: Boolean,
    val beforeAutoWifiOnly: Boolean,
    val afterAutoDownload: Boolean,
    val afterAutoWifiOnly: Boolean,
    /**
     * Charging-only before/after (v4.58 slice C).
     * Defaults keep an older journal entry reading
     * as no charging change.
     */
    val beforeAutoChargingOnly: Boolean = false,
    val afterAutoChargingOnly: Boolean = false,
    /** Queue choice before/after (v4.58 slice C). */
    val beforeAutoMaxQueue: Int = 3,
    val afterAutoMaxQueue: Int = 3,
)

/**
 * Guarded podcast-toggle put-back (v4.43): each toggle
 * returns to its before value only while it still
 * holds the value the restore applied; a toggle the
 * user changed since stays theirs and counts kept.
 * Null in the pair means "leave this toggle alone".
 */
data class PodcastTogglePutBack(
    val autoDownload: Boolean?,
    val autoWifiOnly: Boolean?,
    val kept: Int,
    val autoChargingOnly: Boolean? = null,
    val autoMaxQueue: Int? = null,
) {
    val applies: Boolean
        get() = autoDownload != null ||
            autoWifiOnly != null ||
            autoChargingOnly != null ||
            autoMaxQueue != null
}

fun podcastTogglePutBack(
    entry: PodcastToggleUndoEntry,
    currentAutoDownload: Boolean,
    currentAutoWifiOnly: Boolean,
    currentAutoChargingOnly: Boolean = false,
    currentAutoMaxQueue: Int = 3,
): PodcastTogglePutBack {
    var kept = 0
    fun <T> decide(
        before: T,
        after: T,
        current: T,
    ): T? = when {
        before == after -> null
        current == after -> before
        current == before -> null
        else -> {
            // The user changed it since the restore;
            // their newer choice stays and counts kept.
            kept++
            null
        }
    }
    val auto = decide(
        entry.beforeAutoDownload,
        entry.afterAutoDownload,
        currentAutoDownload,
    )
    val wifi = decide(
        entry.beforeAutoWifiOnly,
        entry.afterAutoWifiOnly,
        currentAutoWifiOnly,
    )
    val charging = decide(
        entry.beforeAutoChargingOnly,
        entry.afterAutoChargingOnly,
        currentAutoChargingOnly,
    )
    val maxQueue = decide(
        entry.beforeAutoMaxQueue,
        entry.afterAutoMaxQueue,
        currentAutoMaxQueue,
    )
    return PodcastTogglePutBack(
        autoDownload = auto,
        autoWifiOnly = wifi,
        kept = kept,
        autoChargingOnly = charging,
        autoMaxQueue = maxQueue,
    )
}

/** One lyrics row the restore changed (before may be absent). */
data class LyricsUndoEntry(
    val songId: Long,
    val before: TrackLyrics?,
    val after: TrackLyrics,
)

/** Inverse of one restore; empty means there is nothing to undo. */
data class RestoreUndoJournal(
    val restoredAt: Long,
    val songs: List<SongUndoEntry> = emptyList(),
    val lyrics: List<LyricsUndoEntry> = emptyList(),
    val bookmarksAdded: List<TrackBookmark> = emptyList(),
    val librariesCreated: List<Pair<Long, String>> = emptyList(),
    val linksAdded: List<Pair<Long, Long>> = emptyList(),
    /** Existing playlist cover pointers the restore relinked. */
    val libraryArtwork: List<Triple<Long, String?, String?>> = emptyList(),
    val settingsBefore: BackupSettings? = null,
    val settingsApplied: BackupSettings? = null,
    /** Podcast toggles the restore tightened (v4.43). */
    val podcastToggles: List<PodcastToggleUndoEntry> =
        emptyList(),
) {
    val isEmpty: Boolean
        get() = songs.isEmpty() && lyrics.isEmpty() &&
            bookmarksAdded.isEmpty() && librariesCreated.isEmpty() &&
            linksAdded.isEmpty() && libraryArtwork.isEmpty() &&
            podcastToggles.isEmpty() &&
            (settingsBefore == null || settingsApplied == null ||
                countSettingsChanges(settingsApplied, settingsBefore) == 0)

    /** Total recorded inverse changes, for the undo button label. */
    val changeCount: Int
        get() = songs.size + lyrics.size + bookmarksAdded.size +
            librariesCreated.size + linksAdded.size +
            libraryArtwork.size + podcastToggles.size +
            if (settingsBefore != null && settingsApplied != null) {
                countSettingsChanges(settingsApplied, settingsBefore)
            } else {
                0
            }
}

/** What an undo actually put back, for the summary. */
data class UndoResult(
    val songsRestored: Int,
    val lyricsRestored: Int,
    val bookmarksRemoved: Int,
    val librariesRemoved: Int,
    val linksRemoved: Int,
    val settingsRestored: Int,
    /** Changes left alone because the user changed them since. */
    val keptNewerChanges: Int,
    /**
     * v4.36: custom covers actually unlinked by the undo
     * (song covers + playlist covers). Previously this
     * put-back happened silently and was counted nowhere.
     */
    val artworkRestored: Int = 0,
    /** Podcast toggle restrictions put back (v4.43). */
    val podcastTogglesRestored: Int = 0,
)

/**
 * Every [BackupSettings] field as name to value, in one place so
 * preview counting, change counting and tests cannot drift apart
 * when a field is added. Null means "backup says nothing".
 */
fun backupSettingsFields(
    settings: BackupSettings,
): List<Pair<String, Any?>> = listOf(
    "bluetoothAutoplay" to settings.bluetoothAutoplay,
    "carModeOpenOnBluetooth" to settings.carModeOpenOnBluetooth,
    "autoResume" to settings.autoResume,
    "hindiUrduOnly" to settings.hindiUrduOnly,
    "autoStartShareDownloads" to settings.autoStartShareDownloads,
    "downloadQuality" to settings.downloadQuality,
    "songsDownloadQuality" to settings.songsDownloadQuality,
    "naatDownloadQuality" to settings.naatDownloadQuality,
    "qawwaliDownloadQuality" to
        settings.qawwaliDownloadQuality,
    "wifiOnlyDownloads" to settings.wifiOnlyDownloads,
    "maxConcurrentDownloads" to settings.maxConcurrentDownloads,
    "autoRetryDownloads" to settings.autoRetryDownloads,
    "downloadGlobalSpeedLimitKbPerSec" to
        settings.downloadGlobalSpeedLimitKbPerSec,
    "downloadPerDownloadSpeedLimitKbPerSec" to
        settings.downloadPerDownloadSpeedLimitKbPerSec,
    "mobileDailyBudgetMb" to settings.mobileDailyBudgetMb,
    "mobileMonthlyBudgetMb" to settings.mobileMonthlyBudgetMb,
    "budgetAction" to settings.budgetAction,
    "wifiUnlimitedDataSaver" to settings.wifiUnlimitedDataSaver,
    "eqEnabled" to settings.eqEnabled,
    "eqPreset" to settings.eqPreset,
    "eqCustomBands" to settings.eqCustomBands,
    "bassBoost" to settings.bassBoost,
    "surround8dEnabled" to settings.surround8dEnabled,
    "musicSpeed" to settings.musicSpeed,
    "naatSpeed" to settings.naatSpeed,
    "qawwaliSpeed" to settings.qawwaliSpeed,
    "lyricsGlobalOffsetMs" to settings.lyricsGlobalOffsetMs,
    "discoverWifiOnlyRefresh" to settings.discoverWifiOnlyRefresh,
    "lyricsAlternateLanguageTag" to settings.lyricsAlternateLanguageTag,
    "lyricsAlternateVisible" to settings.lyricsAlternateVisible,
    "eqAutoOutput" to settings.eqAutoOutput,
    "eqSpeakerPreset" to settings.eqSpeakerPreset,
    "eqWiredPreset" to settings.eqWiredPreset,
    "eqBluetoothPreset" to settings.eqBluetoothPreset,
    "eqSongsPreset" to settings.eqSongsPreset,
    "eqNaatPreset" to settings.eqNaatPreset,
    "eqQawwaliPreset" to settings.eqQawwaliPreset,
    "transitionMode" to settings.transitionMode,
    "focusDuckMode" to settings.focusDuckMode,
    "crossfadeSeconds" to settings.crossfadeSeconds,
    "crossfadeAllowNaatQawwali" to settings.crossfadeAllowNaatQawwali,
    "loudnessEnabled" to settings.loudnessEnabled,
    "loudnessSongs" to settings.loudnessSongs,
    "loudnessNaat" to settings.loudnessNaat,
    "loudnessQawwali" to settings.loudnessQawwali,
    "shuffleEnabled" to settings.shuffleEnabled,
    "smartShuffleEnabled" to settings.smartShuffleEnabled,
    "smartShuffleFixedSeedEnabled" to
        settings.smartShuffleFixedSeedEnabled,
    "smartShuffleSeed" to settings.smartShuffleSeed,
    "playbackRepeatMode" to settings.playbackRepeatMode,
    "scheduleEnabled" to settings.scheduleEnabled,
    "scheduleWindowStartMinute" to settings.scheduleWindowStartMinute,
    "scheduleWindowEndMinute" to settings.scheduleWindowEndMinute,
    "scheduleQuietEnabled" to settings.scheduleQuietEnabled,
    "scheduleQuietStartMinute" to settings.scheduleQuietStartMinute,
    "scheduleQuietEndMinute" to settings.scheduleQuietEndMinute,
    "scheduleRequireWifi" to settings.scheduleRequireWifi,
    "scheduleRequireCharging" to settings.scheduleRequireCharging,
    "scheduleScope" to settings.scheduleScope,
    "themeStudio" to settings.themeStudio,
    "radioFavourites" to settings.radioFavourites,
    "ambientVolumes" to settings.ambientVolumes,
    "default100HiddenIds" to settings.default100HiddenIds,
    "boostSpeakerDb" to settings.boostSpeakerDb,
    "boostHeadphoneDb" to settings.boostHeadphoneDb,
    "boostCarDb" to settings.boostCarDb,
    "carAutoSource" to settings.carAutoSource,
    "carAutoPlaylistName" to settings.carAutoPlaylistName,
    "carAutoIdleOnly" to settings.carAutoIdleOnly,
    "carAutoWindowEnabled" to settings.carAutoWindowEnabled,
    "carAutoWindowStartMinute" to settings.carAutoWindowStartMinute,
    "carAutoWindowEndMinute" to settings.carAutoWindowEndMinute,
    "autoDjMode" to settings.autoDjMode,
    "autoDjSource" to settings.autoDjSource,
    "autoDjCrossfadeSeconds" to settings.autoDjCrossfadeSeconds,
    "podcastLanguage" to settings.podcastLanguage,
    "podcastUrduOriginalVolume" to settings.podcastUrduOriginalVolume,
    // v4.38: counted in preview/undo like every field;
    // absent (null) never counts and never applies.
    "podcastBacklogPrefetchEnabled" to
        settings.podcastBacklogPrefetchEnabled,
    "aiDailySongsEnabled" to settings.aiDailySongsEnabled,
    "aiDailyWifiOnly" to settings.aiDailyWifiOnly,
    "aiPodcastAutoNetworkEnabled" to
        settings.aiPodcastAutoNetworkEnabled,
    "aiIndexAutoNetworkEnabled" to
        settings.aiIndexAutoNetworkEnabled,
    "aiAutoNetworkWifiOnly" to settings.aiAutoNetworkWifiOnly,
    "autoBackupFrequency" to settings.autoBackupFrequency,
    "autoBackupKeep" to settings.autoBackupKeep,
    "savedSearches" to settings.savedSearches,
    "smartPlaylists" to settings.smartPlaylists,
    "listeningGoals" to settings.listeningGoals,
    "listeningHistory" to settings.listeningHistory,
    // v4.33: counted in preview/undo like every field;
    // absent (null) never counts and never applies.
    "appLanguage" to settings.appLanguage,
    "librarySortName" to settings.librarySortName,
    // v4.36: lyrics size/TalkBack, sleep dim and podcast
    // speed travel too; absent (null) never counts and
    // never applies, so an older backup leaves this
    // phone's choices exactly as they are.
    "lyricsFontSizeSp" to settings.lyricsFontSizeSp,
    "lyricsTalkBackAnnounce" to settings.lyricsTalkBackAnnounce,
    "sleepDimEnabled" to settings.sleepDimEnabled,
    "podcastSpeed" to settings.podcastSpeed,
    // v4.53 Core 4: counted in preview/undo like
    // every field; absent (null) never counts and
    // never applies.
    "facebookMode" to settings.facebookMode,
    "facebookVideoQuality" to
        settings.facebookVideoQuality,
    "sleepTimerFinishTrack" to
        settings.sleepTimerFinishTrack,
)

/** How many fields [backup] carries that differ from [current]. */
fun countSettingsChanges(
    backup: BackupSettings,
    current: BackupSettings,
): Int {
    val currentByName = backupSettingsFields(current).toMap()
    return backupSettingsFields(backup).count { (name, value) ->
        value != null && value != currentByName[name]
    }
}

/** How many fields [backup] carries at all. */
fun countSettingsPresent(backup: BackupSettings): Int =
    backupSettingsFields(backup).count { it.second != null }

/**
 * The settings a restore will REALLY apply (v3.99): privacy
 * fields pass through [BackupPrivacyMerge] against the
 * phone's current values, radio favourites union-merge.
 * Preview counting, the undo journal and applySettings all
 * use this one result, so preview never promises a change
 * the merge will not make and undo can match what landed.
 */
fun effectiveBackupSettings(
    current: BackupSettings,
    backup: BackupSettings,
): BackupSettings {
    fun bool(name: String, cur: Boolean?, inc: Boolean?): Boolean? =
        BackupPrivacyMerge.effective(name, cur, inc) as? Boolean
    return backup.copy(
        wifiOnlyDownloads = bool(
            "wifiOnlyDownloads",
            current.wifiOnlyDownloads, backup.wifiOnlyDownloads,
        ),
        discoverWifiOnlyRefresh = bool(
            "discoverWifiOnlyRefresh",
            current.discoverWifiOnlyRefresh,
            backup.discoverWifiOnlyRefresh,
        ),
        scheduleRequireWifi = bool(
            "scheduleRequireWifi",
            current.scheduleRequireWifi, backup.scheduleRequireWifi,
        ),
        aiDailySongsEnabled = bool(
            "aiDailySongsEnabled",
            current.aiDailySongsEnabled, backup.aiDailySongsEnabled,
        ),
        aiDailyWifiOnly = bool(
            "aiDailyWifiOnly",
            current.aiDailyWifiOnly, backup.aiDailyWifiOnly,
        ),
        aiPodcastAutoNetworkEnabled = bool(
            "aiPodcastAutoNetworkEnabled",
            current.aiPodcastAutoNetworkEnabled,
            backup.aiPodcastAutoNetworkEnabled,
        ),
        aiIndexAutoNetworkEnabled = bool(
            "aiIndexAutoNetworkEnabled",
            current.aiIndexAutoNetworkEnabled,
            backup.aiIndexAutoNetworkEnabled,
        ),
        aiAutoNetworkWifiOnly = bool(
            "aiAutoNetworkWifiOnly",
            current.aiAutoNetworkWifiOnly,
            backup.aiAutoNetworkWifiOnly,
        ),
        // v4.45 (Core 6): prefetch opt-in through the
        // same restrictive merge, so preview, the
        // undo journal and apply all carry one
        // effective value — backup ON never turns
        // this phone's opt-in on.
        podcastBacklogPrefetchEnabled = bool(
            "podcastBacklogPrefetchEnabled",
            current.podcastBacklogPrefetchEnabled,
            backup.podcastBacklogPrefetchEnabled,
        ),
        listeningHistory = BackupPrivacyMerge.effective(
            "listeningHistory",
            current.listeningHistory, backup.listeningHistory,
        ) as? String,
        radioFavourites = BackupPrivacyMerge.effective(
            "radioFavourites",
            current.radioFavourites, backup.radioFavourites,
        ) as? String,
        // v4.12: union fields must pass through effective
        // too — preview/journal used the raw backup while
        // apply union-merged, so preview lied and undo
        // could never match what landed.
        savedSearches = BackupPrivacyMerge.effective(
            "savedSearches",
            current.savedSearches, backup.savedSearches,
        ) as? String,
        smartPlaylists = BackupPrivacyMerge.effective(
            "smartPlaylists",
            current.smartPlaylists, backup.smartPlaylists,
        ) as? String,
        listeningGoals = BackupPrivacyMerge.effective(
            "listeningGoals",
            current.listeningGoals, backup.listeningGoals,
        ) as? String,
        // v4.26 union fields through effective too, so
        // preview/undo match what apply really lands.
        ambientVolumes = BackupPrivacyMerge.effective(
            "ambientVolumes",
            current.ambientVolumes, backup.ambientVolumes,
        ) as? String,
        default100HiddenIds = BackupPrivacyMerge.effective(
            "default100HiddenIds",
            current.default100HiddenIds,
            backup.default100HiddenIds,
        ) as? String,
    )
}

/**
 * Journal encoding (one JSON document, stored by
 * [RestoreJournalStore]). Hand-edited or corrupt journals
 * decode to null — undo simply becomes unavailable, nothing
 * is applied from a document we cannot read.
 */
object RestoreUndoJournalCodec {

    fun encode(journal: RestoreUndoJournal): String {
        val root = JSONObject()
            .put("v", 1)
            .put("restoredAt", journal.restoredAt)
        val songs = JSONArray()
        journal.songs.forEach { entry ->
            songs.put(
                JSONObject()
                    .put("before", songStateJson(entry.before))
                    .put("after", songStateJson(entry.after)),
            )
        }
        root.put("songs", songs)
        val lyrics = JSONArray()
        journal.lyrics.forEach { entry ->
            val obj = JSONObject()
                .put("songId", entry.songId)
                .put("after", lyricsJson(entry.after))
            entry.before?.let { obj.put("before", lyricsJson(it)) }
            lyrics.put(obj)
        }
        root.put("lyrics", lyrics)
        val bookmarks = JSONArray()
        journal.bookmarksAdded.forEach { bookmarks.put(bookmarkJson(it)) }
        root.put("bookmarks", bookmarks)
        val libraries = JSONArray()
        journal.librariesCreated.forEach { (id, name) ->
            libraries.put(JSONObject().put("id", id).put("name", name))
        }
        root.put("libraries", libraries)
        val links = JSONArray()
        journal.linksAdded.forEach { (libraryId, songId) ->
            links.put(
                JSONObject()
                    .put("libraryId", libraryId)
                    .put("songId", songId),
            )
        }
        root.put("links", links)
        val artwork = JSONArray()
        journal.libraryArtwork.forEach { (id, before, after) ->
            val obj = JSONObject().put("id", id)
            before?.let { obj.put("before", it) }
            after?.let { obj.put("after", it) }
            artwork.put(obj)
        }
        root.put("libraryArtwork", artwork)
        val podcastToggles = JSONArray()
        journal.podcastToggles.forEach { entry ->
            podcastToggles.put(
                JSONObject()
                    .put("url", entry.url)
                    .put(
                        "beforeAuto",
                        entry.beforeAutoDownload,
                    )
                    .put(
                        "beforeWifi",
                        entry.beforeAutoWifiOnly,
                    )
                    .put("afterAuto", entry.afterAutoDownload)
                    .put("afterWifi", entry.afterAutoWifiOnly)
                    .put(
                        "beforeCharging",
                        entry.beforeAutoChargingOnly,
                    )
                    .put(
                        "afterCharging",
                        entry.afterAutoChargingOnly,
                    )
                    .put(
                        "beforeMaxQueue",
                        entry.beforeAutoMaxQueue,
                    )
                    .put(
                        "afterMaxQueue",
                        entry.afterAutoMaxQueue,
                    ),
            )
        }
        root.put("podcastToggles", podcastToggles)
        journal.settingsBefore?.let {
            root.put("settingsBefore", BackupFormat.settingsToJson(it))
        }
        journal.settingsApplied?.let {
            root.put("settingsApplied", BackupFormat.settingsToJson(it))
        }
        return root.toString()
    }

    fun decode(raw: String?): RestoreUndoJournal? {
        if (raw.isNullOrBlank()) return null
        return try {
            val root = JSONObject(raw)
            if (root.optInt("v", 0) != 1) return null
            val songs = mutableListOf<SongUndoEntry>()
            val songsArray = root.optJSONArray("songs") ?: JSONArray()
            for (i in 0 until songsArray.length()) {
                val obj = songsArray.optJSONObject(i) ?: continue
                val before = obj.optJSONObject("before")
                    ?.let { parseSongState(it) } ?: continue
                val after = obj.optJSONObject("after")
                    ?.let { parseSongState(it) } ?: continue
                if (before.songId > 0 &&
                    before.songId == after.songId &&
                    songs.none { it.before.songId == before.songId }
                ) {
                    songs += SongUndoEntry(before, after)
                }
            }
            val lyrics = mutableListOf<LyricsUndoEntry>()
            val lyricsArray = root.optJSONArray("lyrics") ?: JSONArray()
            for (i in 0 until lyricsArray.length()) {
                val obj = lyricsArray.optJSONObject(i) ?: continue
                val songId = obj.optLong("songId", 0L)
                val after = obj.optJSONObject("after")
                    ?.let { parseLyrics(songId, it) } ?: continue
                if (songId <= 0 ||
                    lyrics.any { it.songId == songId }
                ) {
                    continue
                }
                lyrics += LyricsUndoEntry(
                    songId = songId,
                    before = obj.optJSONObject("before")
                        ?.let { parseLyrics(songId, it) },
                    after = after,
                )
            }
            val bookmarks = mutableListOf<TrackBookmark>()
            val bookmarksArray =
                root.optJSONArray("bookmarks") ?: JSONArray()
            for (i in 0 until bookmarksArray.length()) {
                val obj = bookmarksArray.optJSONObject(i) ?: continue
                parseBookmark(obj)?.let { parsed ->
                    if (bookmarks.none { it.id == parsed.id }) {
                        bookmarks += parsed
                    }
                }
            }
            val libraries = mutableListOf<Pair<Long, String>>()
            val librariesArray =
                root.optJSONArray("libraries") ?: JSONArray()
            for (i in 0 until librariesArray.length()) {
                val obj = librariesArray.optJSONObject(i) ?: continue
                val id = obj.optLong("id", 0L)
                if (id > 0 && libraries.none { it.first == id }) {
                    libraries += id to
                        obj.optString("name").take(120)
                }
            }
            val links = mutableListOf<Pair<Long, Long>>()
            val linksArray = root.optJSONArray("links") ?: JSONArray()
            for (i in 0 until linksArray.length()) {
                val obj = linksArray.optJSONObject(i) ?: continue
                val libraryId = obj.optLong("libraryId", 0L)
                val songId = obj.optLong("songId", 0L)
                if (libraryId > 0 && songId > 0 &&
                    (libraryId to songId) !in links
                ) {
                    links += libraryId to songId
                }
            }
            val artwork = mutableListOf<Triple<Long, String?, String?>>()
            val artworkArray =
                root.optJSONArray("libraryArtwork") ?: JSONArray()
            for (i in 0 until artworkArray.length()) {
                val obj = artworkArray.optJSONObject(i) ?: continue
                val id = obj.optLong("id", 0L)
                if (id > 0 && artwork.none { it.first == id }) {
                    artwork += Triple(
                        id,
                        obj.optString("before").take(500)
                            .takeIf { it.isNotEmpty() },
                        obj.optString("after").take(500)
                            .takeIf { it.isNotEmpty() },
                    )
                }
            }
            val podcastToggles =
                mutableListOf<PodcastToggleUndoEntry>()
            val togglesArray =
                root.optJSONArray("podcastToggles")
                    ?: JSONArray()
            for (i in 0 until togglesArray.length()) {
                val obj = togglesArray.optJSONObject(i)
                    ?: continue
                val url = obj.optString("url").trim()
                // Strict row shape (v4.43): a real
                // subscription URL, boolean toggles, one
                // entry per show, and a real change —
                // anything else is hand-edited noise and
                // undo must not act on it.
                if (url.isBlank() || url.length > 2048 ||
                    url.any { it.code < 32 || it.code == 127 } ||
                    podcastToggles.any { it.url == url } ||
                    listOf(
                        "beforeAuto", "beforeWifi",
                        "afterAuto", "afterWifi",
                    ).any { obj.opt(it) !is Boolean }
                ) {
                    continue
                }
                // v4.58 slice C keys are optional: an
                // older journal has none and reads as
                // no charging/queue change. A present
                // but wrong-typed value is noise.
                if (listOf(
                        "beforeCharging", "afterCharging",
                    ).any {
                        obj.has(it) && obj.opt(it) !is Boolean
                    } || listOf(
                        "beforeMaxQueue", "afterMaxQueue",
                    ).any {
                        obj.has(it) && obj.opt(it) !is Number
                    }
                ) {
                    continue
                }
                val planner = com.offerpk.musicdownloader
                    .download.PodcastSubscriptionPlanner
                val entry = PodcastToggleUndoEntry(
                    url = url,
                    beforeAutoDownload =
                        obj.optBoolean("beforeAuto"),
                    beforeAutoWifiOnly =
                        obj.optBoolean("beforeWifi"),
                    afterAutoDownload =
                        obj.optBoolean("afterAuto"),
                    afterAutoWifiOnly =
                        obj.optBoolean("afterWifi"),
                    beforeAutoChargingOnly =
                        obj.optBoolean("beforeCharging"),
                    afterAutoChargingOnly =
                        obj.optBoolean("afterCharging"),
                    beforeAutoMaxQueue = planner
                        .normalizedAutoMaxQueue(
                            obj.optInt("beforeMaxQueue", 3),
                        ),
                    afterAutoMaxQueue = planner
                        .normalizedAutoMaxQueue(
                            obj.optInt("afterMaxQueue", 3),
                        ),
                )
                if (entry.beforeAutoDownload !=
                    entry.afterAutoDownload ||
                    entry.beforeAutoWifiOnly !=
                    entry.afterAutoWifiOnly ||
                    entry.beforeAutoChargingOnly !=
                    entry.afterAutoChargingOnly ||
                    entry.beforeAutoMaxQueue !=
                    entry.afterAutoMaxQueue
                ) {
                    podcastToggles += entry
                }
            }
            RestoreUndoJournal(
                restoredAt = root.optLong("restoredAt", 0L),
                songs = songs,
                lyrics = lyrics,
                bookmarksAdded = bookmarks,
                librariesCreated = libraries,
                linksAdded = links,
                libraryArtwork = artwork,
                settingsBefore = root.optJSONObject("settingsBefore")
                    ?.let { BackupFormat.parseSettings(it) },
                settingsApplied = root.optJSONObject("settingsApplied")
                    ?.let { BackupFormat.parseSettings(it) },
                podcastToggles = podcastToggles,
            ).takeIf { !it.isEmpty }
        } catch (e: Exception) {
            null
        }
    }

    private fun songStateJson(state: SongRestoreState): JSONObject {
        val obj = JSONObject()
            .put("songId", state.songId)
            .put("isFavourite", state.isFavourite)
            .put("category", state.category)
            .put("durationSec", state.durationSec)
            .put("title", state.title)
            .put("uploader", state.uploader)
            .put("playCount", state.playCount)
        state.favoritedAt?.let { obj.put("favoritedAt", it) }
        state.qualityLabel?.let { obj.put("qualityLabel", it) }
        state.album?.let { obj.put("album", it) }
        state.releaseYear?.let { obj.put("releaseYear", it) }
        state.genre?.let { obj.put("genre", it) }
        state.customArtworkPath?.let { obj.put("customArtworkPath", it) }
        state.lastPlayedAt?.let { obj.put("lastPlayedAt", it) }
        state.skipStartMs?.let { obj.put("skipStartMs", it) }
        state.skipEndMs?.let { obj.put("skipEndMs", it) }
        state.skipUpdatedAt?.let { obj.put("skipUpdatedAt", it) }
        state.boostSpeakerDb?.let { obj.put("boostSpeakerDb", it.toDouble()) }
        state.boostHeadphoneDb?.let { obj.put("boostHeadphoneDb", it.toDouble()) }
        state.boostCarDb?.let { obj.put("boostCarDb", it.toDouble()) }
        // v4.36: AI tag / date-added / DJ unit. Written only
        // when set, so an old app reading this journal sees
        // exactly the fields it already knows.
        if (state.isAiDownload) obj.put("isAiDownload", true)
        if (state.dateAdded > 0L) {
            obj.put("dateAdded", state.dateAdded)
        }
        state.djBpm?.let { obj.put("djBpm", it.toDouble()) }
        state.djEnergy?.let { obj.put("djEnergy", it.toDouble()) }
        state.djConfidence?.let {
            obj.put("djConfidence", it.toDouble())
        }
        state.djAnalyzedAt?.let { obj.put("djAnalyzedAt", it) }
        state.djFileSize?.let { obj.put("djFileSize", it) }
        state.djFileModifiedAt?.let {
            obj.put("djFileModifiedAt", it)
        }
        return obj
    }

    private fun parseSongState(
        obj: JSONObject,
    ): SongRestoreState? {
        // v4.04: corrupt journal section skips the entry;
        // undo must never restore a track into Songs by
        // invention. A missing legacy category stays blank
        // (category guard then does nothing, other fields
        // can still undo); present-but-corrupt is rejected.
        val rawCategory = obj.optString("category")
        val strictCategory = if (rawCategory.isBlank()) {
            ""
        } else {
            ContentCategory.parseStrict(rawCategory)?.name
                ?: return null
        }
        return SongRestoreState(
            songId = obj.optLong("songId", 0L),
            isFavourite = obj.optBoolean("isFavourite", false),
            favoritedAt = obj.optLong("favoritedAt", 0L)
                .takeIf { it > 0L },
            category = strictCategory,
            durationSec = obj.optLong("durationSec", 0L)
                .coerceAtLeast(0L),
            qualityLabel = obj.optString("qualityLabel")
                .takeIf { it.isNotEmpty() },
            title = obj.optString("title"),
            uploader = obj.optString("uploader"),
            album = obj.optString("album").takeIf { it.isNotEmpty() },
            releaseYear = obj.optInt("releaseYear", 0)
                .takeIf { it > 0 },
            genre = obj.optString("genre").takeIf { it.isNotEmpty() },
            customArtworkPath = obj.optString("customArtworkPath")
                .takeIf { it.isNotEmpty() },
            playCount = obj.optInt("playCount", 0).coerceAtLeast(0),
            lastPlayedAt = obj.optLong("lastPlayedAt", 0L)
                .takeIf { it > 0L },
            skipStartMs = (obj.opt("skipStartMs") as? Number)?.toLong(),
            skipEndMs = (obj.opt("skipEndMs") as? Number)?.toLong(),
            skipUpdatedAt = (obj.opt("skipUpdatedAt") as? Number)?.toLong(),
            boostSpeakerDb = (obj.opt("boostSpeakerDb") as? Number)?.toFloat(),
            boostHeadphoneDb = (obj.opt("boostHeadphoneDb") as? Number)?.toFloat(),
            boostCarDb = (obj.opt("boostCarDb") as? Number)?.toFloat(),
            // v4.36: absent in older journals = untagged /
            // unknown / unmeasured on both sides, so undo
            // invents no put-back for them.
            isAiDownload = obj.optBoolean("isAiDownload", false),
            dateAdded = obj.optLong("dateAdded", 0L)
                .coerceAtLeast(0L),
            djBpm = (obj.opt("djBpm") as? Number)?.toFloat()
                ?.takeIf { it.isFinite() },
            djEnergy = (obj.opt("djEnergy") as? Number)?.toFloat()
                ?.takeIf { it.isFinite() },
            djConfidence = (obj.opt("djConfidence") as? Number)
                ?.toFloat()?.takeIf { it.isFinite() },
            djAnalyzedAt = (obj.opt("djAnalyzedAt") as? Number)
                ?.toLong(),
            djFileSize = (obj.opt("djFileSize") as? Number)
                ?.toLong(),
            djFileModifiedAt =
                (obj.opt("djFileModifiedAt") as? Number)?.toLong(),
        )
    }

    private fun lyricsJson(row: TrackLyrics): JSONObject {
        val obj = JSONObject()
            .put("fetchedAt", row.fetchedAt)
            .put("isCustom", row.isCustom)
            .put("offsetMs", row.offsetMs)
            .put("hasOffsetProfile", row.hasOffsetProfile)
        row.syncedLrc?.let { obj.put("syncedLrc", it) }
        row.plainLyrics?.let { obj.put("plainLyrics", it) }
        row.alternateLyrics?.let { obj.put("alternateLyrics", it) }
        row.alternateKind?.let { obj.put("alternateKind", it) }
        row.alternateLanguage?.let { obj.put("alternateLanguage", it) }
        row.alternateOriginalChecksum?.let {
            obj.put("alternateOriginalChecksum", it)
        }
        return obj
    }

    private fun parseLyrics(
        songId: Long,
        obj: JSONObject,
    ): TrackLyrics = TrackLyrics(
        songId = songId,
        syncedLrc = obj.optString("syncedLrc").takeIf { it.isNotBlank() },
        plainLyrics = obj.optString("plainLyrics")
            .takeIf { it.isNotBlank() },
        fetchedAt = obj.optLong("fetchedAt", 0L),
        isCustom = obj.optBoolean("isCustom", false),
        offsetMs = LyricsOffset.clamp(obj.optLong("offsetMs", 0L)),
        hasOffsetProfile = obj.optBoolean("hasOffsetProfile", false),
        alternateLyrics = obj.optString("alternateLyrics")
            .takeIf { it.isNotBlank() },
        alternateKind = obj.optString("alternateKind")
            .takeIf { it.isNotBlank() },
        alternateLanguage = obj.optString("alternateLanguage")
            .takeIf { it.isNotBlank() },
        alternateOriginalChecksum =
            obj.optString("alternateOriginalChecksum")
                .takeIf { it.isNotBlank() },
    )

    private fun bookmarkJson(mark: TrackBookmark): JSONObject {
        val obj = JSONObject()
            .put("id", mark.id)
            .put("songId", mark.songId)
            .put("positionMs", mark.positionMs)
            .put("title", mark.title)
            .put("note", mark.note)
            .put("kind", mark.kind)
            .put("category", mark.category)
            .put("createdAt", mark.createdAt)
            .put("updatedAt", mark.updatedAt)
        mark.endPositionMs?.let { obj.put("endPositionMs", it) }
        return obj
    }

    private fun parseBookmark(obj: JSONObject): TrackBookmark? {
        val id = obj.optLong("id", 0L)
        val songId = obj.optLong("songId", 0L)
        if (id <= 0 || songId <= 0) return null
        val rawCategory = obj.optString("category")
        val strictCategory = if (rawCategory.isBlank()) {
            ""
        } else {
            ContentCategory.parseStrict(rawCategory)?.name
                ?: return null
        }
        return TrackBookmark(
            id = id,
            songId = songId,
            positionMs = obj.optLong("positionMs", 0L)
                .coerceAtLeast(0L),
            endPositionMs = obj.optLong("endPositionMs", -1L)
                .takeIf { it >= 0L },
            title = obj.optString("title"),
            note = obj.optString("note"),
            kind = BookmarkKind.fromName(obj.optString("kind")).name,
            category = strictCategory,
            createdAt = obj.optLong("createdAt", 0L),
            updatedAt = obj.optLong("updatedAt", 0L),
        )
    }
}
