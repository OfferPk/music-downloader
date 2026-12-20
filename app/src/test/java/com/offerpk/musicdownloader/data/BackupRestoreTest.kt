package com.offerpk.musicdownloader.data

import com.offerpk.musicdownloader.search.SavedSearch
import com.offerpk.musicdownloader.search.SavedSearchKind
import com.offerpk.musicdownloader.search.SavedSearchPlanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Restore preview / undo / missing-settings audit (v3.08): the
 * settings groups that used to stay behind now round-trip, bad
 * hand-edited values are dropped or clamped, preview change
 * counting matches the field list, and the undo journal survives
 * encode/decode exactly.
 */
class BackupRestoreTest {

    private fun fullSettings(): BackupSettings = BackupSettings(
        discoverWifiOnlyRefresh = true,
        lyricsAlternateLanguageTag = "ur-Latn",
        lyricsAlternateVisible = false,
        eqAutoOutput = true,
        eqSpeakerPreset = "Vocal",
        eqWiredPreset = "Pop",
        eqBluetoothPreset = "Club / Desi Beat",
        eqSongsPreset = "Bass Boost",
        eqNaatPreset = "Vocal",
        eqQawwaliPreset = "Pop",
        transitionMode = "CROSSFADE",
        crossfadeSeconds = 8,
        crossfadeAllowNaatQawwali = true,
        loudnessEnabled = true,
        loudnessSongs = true,
        loudnessNaat = false,
        loudnessQawwali = true,
        shuffleEnabled = false,
        smartShuffleEnabled = false,
        smartShuffleFixedSeedEnabled = true,
        smartShuffleSeed = 424242L,
        playbackRepeatMode = 1,
        scheduleEnabled = true,
        scheduleWindowStartMinute = 22 * 60 + 30,
        scheduleWindowEndMinute = 5 * 60,
        scheduleQuietEnabled = true,
        scheduleQuietStartMinute = 23 * 60,
        scheduleQuietEndMinute = 7 * 60,
        scheduleRequireWifi = true,
        scheduleRequireCharging = true,
        scheduleScope = "SONGS",
        themeStudio = "v1|DARK|1|0|GREEN|GREEN|TEAL|PURPLE",
        autoBackupFrequency = "WEEKLY",
        autoBackupKeep = 10,
        savedSearches = SavedSearchPlanner.encode(
            listOf(
                SavedSearch(
                    id = "s1",
                    name = "Nusrat",
                    query = "nusrat fateh ali khan",
                    category = ContentCategory.QAWWALI,
                    kind = SavedSearchKind.SEARCH,
                    createdAtMs = 100L,
                ),
            ),
        ),
        smartPlaylists = SmartPlaylistRules.encode(
            listOf(
                SmartPlaylist(
                    id = "smart-1",
                    name = "Favourites",
                    rules = SmartPlaylistRuleSet(
                        favourite = SmartFavouriteRule.FAVOURITES_ONLY,
                    ),
                    createdAtMs = 1L,
                    updatedAtMs = 2L,
                ),
            ),
        ),
        listeningGoals = ListeningGoals.encodeConfigs(
            listOf(
                ListeningGoalConfig(
                    category = ContentCategory.NAAT,
                    weeklyTargetMinutes = 120,
                    reminderEnabled = true,
                ),
            ),
        ),
    )

    @Test fun missingSettingsRoundTrip() {
        val settings = fullSettings()
        val parsed = BackupFormat.parse(
            BackupFormat.toJson(
                BackupData(
                    version = BackupFormat.VERSION,
                    exportedAt = 789L,
                    songs = emptyList(),
                    libraries = emptyList(),
                    settings = settings,
                ),
            ),
        )
        assertEquals(settings, parsed.settings)
    }

    @Test fun oldBackupWithoutNewFieldsLeavesThemAbsent() {
        val parsed = BackupFormat.parse(
            """{"version":2,"exportedAt":1,"songs":[],"libraries":[],
               "settings":{"wifiOnlyDownloads":true}}""",
        )
        assertEquals(true, parsed.settings?.wifiOnlyDownloads)
        assertNull(parsed.settings?.scheduleEnabled)
        assertNull(parsed.settings?.themeStudio)
        assertNull(parsed.settings?.savedSearches)
        assertNull(parsed.settings?.eqAutoOutput)
    }

    @Test fun handEditedSettingsAreValidated() {
        val parsed = BackupFormat.parse(
            """{"version":2,"exportedAt":1,"songs":[],"libraries":[],
               "settings":{
                 "transitionMode":"SIDEWAYS",
                 "crossfadeSeconds":99,
                 "playbackRepeatMode":7,
                 "scheduleScope":"EVERYTHING",
                 "scheduleWindowStartMinute":99999,
                 "autoBackupFrequency":"HOURLY",
                 "autoBackupKeep":999,
                 "lyricsAlternateLanguageTag":"fr",
                 "eqSongsPreset":"No Such Preset",
                 "themeStudio":"v1|DARK<script>",
                 "savedSearches":"garbage||row",
                 "smartPlaylists":"garbage",
                 "listeningGoals":"garbage"
               }}""",
        )
        val settings = parsed.settings!!
        assertNull(settings.transitionMode)
        assertEquals(12, settings.crossfadeSeconds)
        assertNull(settings.playbackRepeatMode)
        assertNull(settings.scheduleScope)
        // Minutes wrap into the day, never out of range.
        assertTrue(settings.scheduleWindowStartMinute!! in 0..1439)
        assertNull(settings.autoBackupFrequency)
        assertEquals(30, settings.autoBackupKeep)
        assertNull(settings.lyricsAlternateLanguageTag)
        assertNull(settings.eqSongsPreset)
        assertNull(settings.themeStudio)
        // Encoded user data is re-encoded from accepted rows only:
        // garbage rows never survive into a restore.
        assertEquals("", settings.savedSearches)
        assertEquals("", settings.smartPlaylists)
        // Goals always encode one row per section; garbage becomes
        // the three default (off) goals, never an invented target.
        assertTrue(
            ListeningGoals.decodeConfigs(settings.listeningGoals)
                .all { it.weeklyTargetMinutes == 0 },
        )
    }

    @Test fun settingsChangeCountingMatchesFieldList() {
        val backup = fullSettings()
        val same = fullSettings()
        assertEquals(0, countSettingsChanges(backup, same))
        assertEquals(
            backupSettingsFields(backup).count { it.second != null },
            countSettingsPresent(backup),
        )
        val different = same.copy(
            scheduleEnabled = false,
            themeStudio = "",
            eqNaatPreset = null,
        )
        // schedule + theme differ, and the backup's Naat EQ preset
        // would fill the phone's missing override: 3 changes.
        assertEquals(3, countSettingsChanges(backup, different))
        assertEquals(
            0,
            countSettingsChanges(BackupSettings(), different),
        )
    }

    @Test fun previewChangesNothingOnlyWhenAllZero() {
        val empty = BackupPreview(
            formatVersion = 2,
            exportedAt = 1L,
            fileSizeBytes = 10L,
            totalSongs = 3,
            presentSongs = 3,
            missingSongs = 0,
            favouritesToRestore = 0,
            categoriesToApply = 0,
            categoryConflictsKept = 1,
            lyricsToRestore = 0,
            lyricsKeptExisting = 2,
            bookmarksToAdd = 0,
            totalLibraries = 1,
            librariesToCreate = 0,
            linksToAdd = 0,
            settingsPresent = 5,
            settingsThatWillChange = 0,
        )
        assertTrue(empty.changesNothing)
        assertFalse(
            empty.copy(settingsThatWillChange = 1).changesNothing,
        )
        assertFalse(empty.copy(bookmarksToAdd = 1).changesNothing)
    }

    @Test fun undoJournalCodecRoundTrip() {
        val before = SongRestoreState(
            songId = 7L,
            isFavourite = false,
            favoritedAt = null,
            category = "SONGS",
            durationSec = 0L,
            qualityLabel = null,
            title = "Title",
            uploader = "Artist",
            album = null,
            releaseYear = null,
            genre = null,
            customArtworkPath = null,
            playCount = 1,
            lastPlayedAt = null,
        )
        val after = before.copy(
            isFavourite = true,
            favoritedAt = 555L,
            category = "NAAT",
            durationSec = 200L,
            qualityLabel = "320k MP3",
            album = "Album",
            playCount = 9,
            lastPlayedAt = 999L,
        )
        val journal = RestoreUndoJournal(
            restoredAt = 1234L,
            songs = listOf(SongUndoEntry(before, after)),
            lyrics = listOf(
                LyricsUndoEntry(
                    songId = 7L,
                    before = null,
                    after = TrackLyrics(
                        songId = 7L,
                        syncedLrc = "[00:01.00]line",
                        plainLyrics = "line",
                        fetchedAt = 42L,
                        isCustom = true,
                    ),
                ),
            ),
            bookmarksAdded = listOf(
                TrackBookmark(
                    id = 3L,
                    songId = 7L,
                    positionMs = 1000L,
                    title = "Start",
                    kind = "CHAPTER",
                    category = "NAAT",
                    createdAt = 10L,
                    updatedAt = 10L,
                ),
            ),
            librariesCreated = listOf(9L to "New Playlist"),
            linksAdded = listOf(9L to 7L, 4L to 7L),
            libraryArtwork = listOf(Triple(4L, null, "/art/4.jpg")),
            settingsBefore = BackupSettings(wifiOnlyDownloads = false),
            settingsApplied = BackupSettings(wifiOnlyDownloads = true),
        )
        val decoded = RestoreUndoJournalCodec.decode(
            RestoreUndoJournalCodec.encode(journal),
        )
        assertEquals(journal, decoded)
        assertFalse(journal.isEmpty)
        assertTrue(journal.changeCount > 0)
    }

    @Test fun undoJournalCodecRejectsGarbage() {
        assertNull(RestoreUndoJournalCodec.decode(null))
        assertNull(RestoreUndoJournalCodec.decode(""))
        assertNull(RestoreUndoJournalCodec.decode("not json"))
        assertNull(RestoreUndoJournalCodec.decode("""{"v":99}"""))
        // An empty journal is no undo at all.
        assertNull(
            RestoreUndoJournalCodec.decode(
                RestoreUndoJournalCodec.encode(
                    RestoreUndoJournal(restoredAt = 1L),
                ),
            ),
        )
    }
}
