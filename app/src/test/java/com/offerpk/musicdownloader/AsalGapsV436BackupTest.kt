package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.data.BackupBookmark
import com.offerpk.musicdownloader.data.BackupData
import com.offerpk.musicdownloader.data.BackupErrorCode
import com.offerpk.musicdownloader.data.BackupException
import com.offerpk.musicdownloader.data.BackupExportVerifier
import com.offerpk.musicdownloader.data.BackupFormat
import com.offerpk.musicdownloader.data.BackupLyrics
import com.offerpk.musicdownloader.data.BackupPreview
import com.offerpk.musicdownloader.data.BackupSettings
import com.offerpk.musicdownloader.data.BackupSong
import com.offerpk.musicdownloader.data.MAX_BACKUP_PODCAST_SUBSCRIPTIONS
import com.offerpk.musicdownloader.data.RestoreUndoJournal
import com.offerpk.musicdownloader.data.RestoreUndoJournalCodec
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.data.SongRestoreState
import com.offerpk.musicdownloader.data.SongUndoEntry
import com.offerpk.musicdownloader.data.UndoResult
import com.offerpk.musicdownloader.data.aiTagPutBack
import com.offerpk.musicdownloader.data.autoBackupFolderPending
import com.offerpk.musicdownloader.data.backupSettingsFields
import com.offerpk.musicdownloader.data.canonicalBackupSettings
import com.offerpk.musicdownloader.data.countSettingsChanges
import com.offerpk.musicdownloader.data.countSettingsPresent
import com.offerpk.musicdownloader.data.dateAddedPutBack
import com.offerpk.musicdownloader.data.djPutBack
import com.offerpk.musicdownloader.data.metadataRestoreCount
import com.offerpk.musicdownloader.data.podcastSubscriptionsOverflow
import com.offerpk.musicdownloader.download.PodcastSubscribeOutcome
import com.offerpk.musicdownloader.download.PodcastSubscription
import com.offerpk.musicdownloader.download.PodcastSubscriptionPlanner
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.36 asal gaps (backup sachai): preview metadata +
 * present/total, undo journal AI/date/DJ + artwork count,
 * settings travel (lyrics size/TalkBack, sleep dim,
 * podcast speed) with a verifier that compares every
 * field, auto-backup folder-pending truth, and the
 * 500 podcast-subscription cap. Pure only — no Gradle
 * device, no real user data, no tombstone/key/taste.
 */
class AsalGapsV436BackupTest {

    private fun source(rel: String): String {
        val candidates = listOf(
            File("src/main/java/com/offerpk/musicdownloader/$rel"),
            File("app/src/main/java/com/offerpk/musicdownloader/$rel"),
            File("../app/src/main/java/com/offerpk/musicdownloader/$rel"),
        )
        return candidates.firstOrNull { it.exists() }?.readText()
            ?: error("missing source $rel")
    }

    private fun phoneSong() = Song(
        id = 7L,
        videoId = "abc123XYZ_-",
        title = "",
        uploader = "",
        durationSec = 0L,
        filePath = "/music/abc.mp3",
        thumbnailPath = null,
        isFavourite = true,
        favoritedAt = null,
        dateAdded = 5_000L,
    )

    private fun backupSong() = BackupSong(
        videoId = "abc123XYZ_-",
        title = "Dil",
        uploader = "Singer",
        isFavourite = true,
        category = "SONGS",
        favoritedAt = 1_000L,
        durationSec = 200L,
        qualityLabel = "320k MP3",
        playCount = 9,
        lastPlayedAt = 9_000L,
        customArtworkFileName = "song-7-123-abc123.jpg",
        album = "Album",
        releaseYear = 2020,
        genre = "Ghazal",
        skipStartMs = 1_000L,
        skipEndMs = 2_000L,
        skipUpdatedAt = 8_000L,
        boostSpeakerDb = 2f,
        djBpm = 120f,
        djEnergy = 0.5f,
        djConfidence = 0.9f,
        djAnalyzedAt = 7_000L,
        dateAddedMs = 2_000L,
        isAiDownload = true,
    )

    // 1: every fill-only group counts once, exactly like
    // the import's metadataRestored increments.
    @Test
    fun metadataCountAllFillOnlyGroups() {
        // favourited-at, duration, quality, album group,
        // artwork, play stats, AI tag, skip, boost,
        // date-added = 10 groups. DJ does not count here:
        // import judges it against the row's current
        // duration (0 = unknown), exactly as this does.
        assertEquals(
            10,
            metadataRestoreCount(
                phoneSong(), backupSong(),
                artworkRelinkable = true,
            ),
        )
        // No managed cover copy on this phone: no relink,
        // so the preview must not promise it.
        assertEquals(
            9,
            metadataRestoreCount(
                phoneSong(), backupSong(),
                artworkRelinkable = false,
            ),
        )
    }

    // 2: fill-only means fill-only — a phone value is
    // never replaced, so nothing counts.
    @Test
    fun metadataCountNeverReplacesPhoneValues() {
        val existing = phoneSong().copy(
            title = "Mine", uploader = "Me",
            durationSec = 201L, qualityLabel = "M4A",
            favoritedAt = 500L, album = "Mine",
            releaseYear = 1999, genre = "Mine",
            customArtworkPath = "/art/song-7-1-a.jpg",
            playCount = 20, lastPlayedAt = 20_000L,
            skipStartMs = 0L, skipEndMs = 0L,
            skipUpdatedAt = 90_000L,
            boostSpeakerDb = 1f, boostHeadphoneDb = 1f,
            boostCarDb = 1f, djBpm = 90f,
            dateAdded = 1_000L, isAiDownload = true,
        )
        assertEquals(
            0,
            metadataRestoreCount(
                existing, backupSong(),
                artworkRelinkable = true,
            ),
        )
    }

    // 3: groups, not fields — album+title+genre is one,
    // one boost fill is one.
    @Test
    fun metadataCountIsPerGroup() {
        val existing = phoneSong().copy(
            isFavourite = false, durationSec = 200L,
            qualityLabel = "320k MP3", title = "Dil",
            uploader = "Singer", dateAdded = 1_000L,
        )
        val backup = backupSong().copy(
            isFavourite = false, favoritedAt = null,
            playCount = 0, lastPlayedAt = null,
            customArtworkFileName = null,
            skipStartMs = null, skipEndMs = null,
            skipUpdatedAt = null, djBpm = null,
            dateAddedMs = null, isAiDownload = false,
            boostSpeakerDb = null, boostHeadphoneDb = 3f,
        )
        // Album group + boost group only.
        assertEquals(
            2,
            metadataRestoreCount(
                existing, backup, artworkRelinkable = false,
            ),
        )
    }

    // 4: DJ judged like import — duration must prove the
    // same recording, energy/confidence must be real.
    @Test
    fun metadataDjNeedsSameRecordingProof() {
        val existing = phoneSong().copy(
            isFavourite = false, title = "Dil",
            uploader = "Singer", durationSec = 100L,
            qualityLabel = "320k MP3", dateAdded = 1_000L,
        )
        val base = backupSong().copy(
            isFavourite = false, favoritedAt = null,
            album = null, releaseYear = null, genre = null,
            customArtworkFileName = null, playCount = 0,
            lastPlayedAt = null, skipUpdatedAt = null,
            boostSpeakerDb = null, dateAddedMs = null,
            isAiDownload = false,
        )
        // Backup duration 200 vs phone 100: not provably
        // the same recording, DJ does not count.
        assertEquals(
            0,
            metadataRestoreCount(
                existing, base, artworkRelinkable = false,
            ),
        )
        assertEquals(
            1,
            metadataRestoreCount(
                existing, base.copy(durationSec = 102L),
                artworkRelinkable = false,
            ),
        )
        assertEquals(
            0,
            metadataRestoreCount(
                existing,
                base.copy(durationSec = 102L, djEnergy = null),
                artworkRelinkable = false,
            ),
        )
    }

    // 5: preview arithmetic + changesNothing includes
    // metadata; missing lyrics/bookmarks ride along.
    @Test
    fun previewMetadataAndTotals() {
        val preview = BackupPreview(
            formatVersion = 2, exportedAt = 1L,
            fileSizeBytes = 10L,
            totalSongs = 5, presentSongs = 3, missingSongs = 2,
            favouritesToRestore = 0, categoriesToApply = 0,
            categoryConflictsKept = 0, lyricsToRestore = 0,
            lyricsKeptExisting = 0, bookmarksToAdd = 0,
            totalLibraries = 0, librariesToCreate = 0,
            linksToAdd = 0, settingsPresent = 0,
            settingsThatWillChange = 0,
            metadataToRestore = 4,
            lyricsForMissingSongs = 1,
            bookmarksForMissingSongs = 2,
        )
        assertEquals(
            preview.presentSongs + preview.missingSongs,
            preview.totalSongs,
        )
        assertFalse(preview.changesNothing)
        assertTrue(
            preview.copy(metadataToRestore = 0).changesNothing,
        )
    }

    private fun state(
        ai: Boolean = false,
        date: Long = 5_000L,
        bpm: Float? = null,
    ) = SongRestoreState(
        songId = 7L, isFavourite = false, favoritedAt = null,
        category = "SONGS", durationSec = 200L,
        qualityLabel = null, title = "Dil",
        uploader = "Singer", album = null,
        releaseYear = null, genre = null,
        customArtworkPath = null, playCount = 0,
        lastPlayedAt = null,
        isAiDownload = ai, dateAdded = date,
        djBpm = bpm,
        djEnergy = bpm?.let { 0.5f },
        djConfidence = bpm?.let { 0.9f },
        djAnalyzedAt = bpm?.let { 7_000L },
        djFileSize = bpm?.let { 123L },
        djFileModifiedAt = bpm?.let { 456L },
    )

    // 6: journal codec round-trips AI/date/DJ exactly.
    @Test
    fun journalCodecRoundTripsAiDateDj() {
        val journal = RestoreUndoJournal(
            restoredAt = 10L,
            songs = listOf(
                SongUndoEntry(
                    before = state(),
                    after = state(
                        ai = true, date = 2_000L, bpm = 120f,
                    ),
                ),
            ),
        )
        val decoded = RestoreUndoJournalCodec.decode(
            RestoreUndoJournalCodec.encode(journal),
        )
        assertEquals(journal.songs, decoded?.songs)
    }

    // 7: an old journal without the new keys decodes to
    // defaults and invents no put-back.
    @Test
    fun legacyJournalInventsNoPutBack() {
        val raw = """
            {"v":1,"restoredAt":10,"songs":[
              {"before":{"songId":7,"isFavourite":false,
                "category":"SONGS","durationSec":200,
                "title":"Dil","uploader":"Singer",
                "playCount":0},
               "after":{"songId":7,"isFavourite":true,
                "category":"SONGS","durationSec":200,
                "title":"Dil","uploader":"Singer",
                "playCount":0}}],
             "lyrics":[],"bookmarks":[],"libraries":[],
             "links":[],"libraryArtwork":[]}
        """.trimIndent()
        val decoded = RestoreUndoJournalCodec.decode(raw)
        val entry = decoded!!.songs.single()
        assertFalse(entry.before.isAiDownload)
        assertEquals(0L, entry.before.dateAdded)
        assertNull(entry.before.djBpm)
        assertFalse(
            aiTagPutBack(
                entry.before, entry.after, entry.after,
            ).apply,
        )
        assertFalse(
            dateAddedPutBack(
                entry.before, entry.after, entry.after,
            ).kept,
        )
        assertFalse(
            djPutBack(entry.before, entry.after, entry.after)
                .apply,
        )
    }

    // 8: guarded put-backs — apply while still applied,
    // kept when the user changed it since.
    @Test
    fun guardedPutBacksKeepUserChanges() {
        val before = state()
        val after = state(ai = true, date = 2_000L, bpm = 120f)
        assertTrue(aiTagPutBack(before, after, after).apply)
        assertTrue(dateAddedPutBack(before, after, after).apply)
        assertTrue(djPutBack(before, after, after).apply)
        // User re-measured / another restore moved the
        // date earlier still: kept, never stomped.
        val userChanged = after.copy(
            djBpm = 98f, djAnalyzedAt = 99_000L,
            dateAdded = 1_000L,
        )
        assertTrue(djPutBack(before, after, userChanged).kept)
        assertFalse(djPutBack(before, after, userChanged).apply)
        assertTrue(
            dateAddedPutBack(before, after, userChanged).kept,
        )
        // Nothing changed by the restore: no apply, no kept.
        assertFalse(aiTagPutBack(before, before, before).apply)
        assertFalse(aiTagPutBack(before, before, before).kept)
    }

    // 9: artwork count lives in the undo result.
    @Test
    fun undoResultCarriesArtworkCount() {
        val result = UndoResult(
            songsRestored = 1, lyricsRestored = 0,
            bookmarksRemoved = 0, librariesRemoved = 0,
            linksRemoved = 0, settingsRestored = 0,
            keptNewerChanges = 0, artworkRestored = 2,
        )
        assertEquals(2, result.artworkRestored)
        assertEquals(
            0,
            result.copy(artworkRestored = 0).artworkRestored,
        )
    }

    private fun travelledSettings() = BackupSettings(
        lyricsFontSizeSp = 20,
        lyricsTalkBackAnnounce = true,
        sleepDimEnabled = true,
        podcastSpeed = 1.5f,
    )

    // 10: the four settings travel and count like every
    // field; absent stays absent.
    @Test
    fun newSettingsTravelAndCount() {
        val data = BackupData(
            version = BackupFormat.VERSION, exportedAt = 1L,
            songs = emptyList(), libraries = emptyList(),
            settings = travelledSettings(),
        )
        val parsed = BackupFormat.parse(BackupFormat.toJson(data))
        assertEquals(travelledSettings(), parsed.settings)
        val names = backupSettingsFields(parsed.settings!!)
            .map { it.first }
        assertTrue(
            names.containsAll(
                listOf(
                    "lyricsFontSizeSp", "lyricsTalkBackAnnounce",
                    "sleepDimEnabled", "podcastSpeed",
                ),
            ),
        )
        assertEquals(4, countSettingsPresent(parsed.settings!!))
        assertEquals(
            4,
            countSettingsChanges(
                parsed.settings!!, BackupSettings(),
            ),
        )
        // Older backup says nothing: phone values preserved
        // because every field reads back null.
        val absent = BackupFormat.parseSettings(
            org.json.JSONObject(),
        )
        assertNull(absent.lyricsFontSizeSp)
        assertNull(absent.lyricsTalkBackAnnounce)
        assertNull(absent.sleepDimEnabled)
        assertNull(absent.podcastSpeed)
    }

    // 11: only offered values may travel; invalid reads
    // as absent, in parse and canonical form alike.
    @Test
    fun newSettingsRejectUnofferedValues() {
        val parsed = BackupFormat.parseSettings(
            org.json.JSONObject()
                .put("lyricsFontSizeSp", 18)
                .put("podcastSpeed", 1.3)
                .put("sleepDimEnabled", "yes"),
        )
        assertNull(parsed.lyricsFontSizeSp)
        assertNull(parsed.podcastSpeed)
        assertNull(parsed.sleepDimEnabled)
        val canonical = canonicalBackupSettings(
            BackupSettings(
                lyricsFontSizeSp = 18, podcastSpeed = 3f,
            ),
        )
        assertNull(canonical.lyricsFontSizeSp)
        assertNull(canonical.podcastSpeed)
        for (size in listOf(14, 16, 20, 24)) {
            assertEquals(
                size,
                BackupFormat.parseSettings(
                    org.json.JSONObject()
                        .put("lyricsFontSizeSp", size),
                ).lyricsFontSizeSp,
            )
        }
        for (speed in listOf(0.75f, 1f, 1.25f, 1.5f, 2f)) {
            assertEquals(
                speed,
                BackupFormat.parseSettings(
                    org.json.JSONObject()
                        .put("podcastSpeed", speed.toDouble()),
                ).podcastSpeed,
            )
        }
    }

    private fun fullSettings() = BackupSettings(
        bluetoothAutoplay = true,
        carModeOpenOnBluetooth = false,
        autoResume = true,
        hindiUrduOnly = false,
        autoStartShareDownloads = true,
        downloadQuality = "mp3_320",
        wifiOnlyDownloads = true,
        maxConcurrentDownloads = 2,
        autoRetryDownloads = true,
        downloadGlobalSpeedLimitKbPerSec = 500,
        downloadPerDownloadSpeedLimitKbPerSec = 250,
        mobileDailyBudgetMb = 100,
        mobileMonthlyBudgetMb = 1000,
        budgetAction = "WARN_ONLY",
        wifiUnlimitedDataSaver = true,
        eqEnabled = true,
        eqPreset = "Vocal",
        eqCustomBands = "1,2,3,4,5",
        bassBoost = 300,
        surround8dEnabled = true,
        musicSpeed = 1.25f,
        naatSpeed = 1f,
        qawwaliSpeed = 0.75f,
        lyricsGlobalOffsetMs = 250L,
        discoverWifiOnlyRefresh = true,
        lyricsAlternateLanguageTag = "ur-Latn",
        lyricsAlternateVisible = false,
        eqAutoOutput = true,
        eqSpeakerPreset = "Vocal",
        eqWiredPreset = "Pop",
        eqBluetoothPreset = "Vocal",
        eqSongsPreset = "Pop",
        transitionMode = "CROSSFADE",
        focusDuckMode = "DUCK",
        crossfadeSeconds = 4,
        crossfadeAllowNaatQawwali = false,
        loudnessEnabled = true,
        loudnessSongs = true,
        loudnessNaat = false,
        loudnessQawwali = true,
        shuffleEnabled = true,
        smartShuffleEnabled = false,
        smartShuffleFixedSeedEnabled = true,
        smartShuffleSeed = 42L,
        playbackRepeatMode = 1,
        scheduleEnabled = true,
        scheduleWindowStartMinute = 60,
        scheduleWindowEndMinute = 120,
        scheduleQuietEnabled = false,
        scheduleQuietStartMinute = 1320,
        scheduleQuietEndMinute = 360,
        scheduleRequireWifi = true,
        scheduleRequireCharging = false,
        scheduleScope = "BOTH",
        themeStudio = "",
        radioFavourites = "",
        ambientVolumes = "",
        default100HiddenIds = "",
        autoBackupFrequency = "DAILY",
        autoBackupKeep = 5,
        savedSearches = "",
        smartPlaylists = "",
        listeningGoals = "",
        listeningHistory = "",
        boostSpeakerDb = 2f,
        boostHeadphoneDb = 3f,
        boostCarDb = 4f,
        carAutoSource = "FAVOURITES",
        carAutoPlaylistName = "Drive",
        carAutoIdleOnly = true,
        carAutoWindowEnabled = false,
        carAutoWindowStartMinute = 360,
        carAutoWindowEndMinute = 1320,
        autoDjMode = "LONG_DRIVE",
        autoDjSource = "SONGS",
        autoDjCrossfadeSeconds = 5,
        podcastLanguage = "urdu",
        podcastUrduOriginalVolume = "low",
        aiDailySongsEnabled = false,
        aiDailyWifiOnly = true,
        aiPodcastAutoNetworkEnabled = false,
        aiIndexAutoNetworkEnabled = true,
        aiAutoNetworkWifiOnly = true,
        appLanguage = "urdu",
        librarySortName = "MOST_PLAYED",
        lyricsFontSizeSp = 20,
        lyricsTalkBackAnnounce = true,
        sleepDimEnabled = true,
        podcastSpeed = 1.5f,
    )

    // 12: canonical form is exactly what parse produces —
    // the pair cannot drift without this failing.
    @Test
    fun canonicalSettingsMatchesParse() {
        val full = fullSettings()
        val parsed = BackupFormat.parseSettings(
            BackupFormat.settingsToJson(full),
        )
        assertEquals(canonicalBackupSettings(full), parsed)
    }

    // 13: verifier compares EVERY settings field — a drop
    // anywhere fails by name.
    @Test
    fun verifierCatchesAnySettingsDrop() {
        val data = BackupData(
            version = BackupFormat.VERSION, exportedAt = 1L,
            songs = emptyList(), libraries = emptyList(),
            settings = fullSettings(),
        )
        val parsed = BackupFormat.parse(BackupFormat.toJson(data))
        assertNull(
            BackupExportVerifier.mismatchSection(data, parsed),
        )
        fun dropped(
            change: (BackupSettings) -> BackupSettings,
        ): String? = BackupExportVerifier.mismatchSection(
            data,
            parsed.copy(
                settings = change(parsed.settings!!),
            ),
        )
        assertEquals(
            "settings.lyricsFontSizeSp",
            dropped { it.copy(lyricsFontSizeSp = null) },
        )
        assertEquals(
            "settings.podcastSpeed",
            dropped { it.copy(podcastSpeed = null) },
        )
        assertEquals(
            "settings.sleepDimEnabled",
            dropped { it.copy(sleepDimEnabled = null) },
        )
        assertEquals(
            "settings.lyricsTalkBackAnnounce",
            dropped { it.copy(lyricsTalkBackAnnounce = false) },
        )
        assertEquals(
            "settings.shuffleEnabled",
            dropped { it.copy(shuffleEnabled = null) },
        )
        assertEquals(
            "settings.autoBackupFrequency",
            dropped { it.copy(autoBackupFrequency = null) },
        )
        assertEquals(
            "settings.eqPreset",
            dropped { it.copy(eqPreset = null) },
        )
    }

    private fun fullSong() = backupSong().copy(
        lyrics = BackupLyrics(
            syncedLrc = "[00:01] Dil",
            plainLyrics = "Dil",
            isCustom = true,
            offsetMs = 500L,
            hasOffsetProfile = true,
        ),
        bookmarks = listOf(
            BackupBookmark(
                positionMs = 10_000L,
                endPositionMs = 20_000L,
                title = "Chorus",
                note = "note",
                kind = "CHAPTER",
                category = "SONGS",
                createdAt = 1_000L,
                updatedAt = 2_000L,
            ),
        ),
    )

    // 14: verifier compares every canonical song field.
    @Test
    fun verifierCatchesAnySongFieldDrop() {
        val data = BackupData(
            version = BackupFormat.VERSION, exportedAt = 1L,
            songs = listOf(fullSong()),
            libraries = emptyList(),
        )
        val parsed = BackupFormat.parse(BackupFormat.toJson(data))
        assertNull(
            BackupExportVerifier.mismatchSection(data, parsed),
        )
        fun dropped(
            change: (BackupSong) -> BackupSong,
        ): String? = BackupExportVerifier.mismatchSection(
            data,
            parsed.copy(
                songs = listOf(change(parsed.songs.single())),
            ),
        )
        assertEquals(
            "songs.djBpm",
            dropped { it.copy(djBpm = null) },
        )
        assertEquals(
            "songs.isAiDownload",
            dropped { it.copy(isAiDownload = false) },
        )
        assertEquals(
            "songs.dateAddedMs",
            dropped { it.copy(dateAddedMs = null) },
        )
        assertEquals(
            "songs.playCount",
            dropped { it.copy(playCount = 0) },
        )
        assertEquals(
            "songs.customArtworkFileName",
            dropped { it.copy(customArtworkFileName = null) },
        )
        assertEquals(
            "songs.lyrics",
            dropped {
                it.copy(
                    lyrics = it.lyrics!!.copy(offsetMs = 0L),
                )
            },
        )
        assertEquals(
            "songs.bookmarks",
            dropped {
                it.copy(
                    bookmarks = listOf(
                        it.bookmarks.single()
                            .copy(title = "Other"),
                    ),
                )
            },
        )
    }

    // 15: auto-backup folder-pending truth matrix.
    @Test
    fun autoBackupFolderPendingMatrix() {
        assertTrue(
            autoBackupFolderPending("DAILY", "", false),
        )
        assertTrue(
            autoBackupFolderPending("WEEKLY", null, false),
        )
        assertTrue(
            autoBackupFolderPending(
                "DAILY", "content://tree/x", true,
            ),
        )
        assertFalse(
            autoBackupFolderPending(
                "DAILY", "content://tree/x", false,
            ),
        )
        assertFalse(autoBackupFolderPending("OFF", "", false))
        assertFalse(autoBackupFolderPending(null, "", true))
    }

    private fun subscriptions(count: Int) =
        (1..count).map {
            PodcastSubscription(
                url = "https://www.youtube.com/@show$it/videos",
                addedAtMs = it.toLong(),
            )
        }

    // 16: cap refuses only the new show; existing are
    // never deleted, duplicate at cap is not a refusal.
    @Test
    fun podcastCapRefusesNewNeverDeletes() {
        val full = subscriptions(500)
        val refused = PodcastSubscriptionPlanner
            .subscribeOutcome(
                full, "@brandnewshow", nowMs = 1L,
            )
        assertEquals(
            PodcastSubscribeOutcome.CAP_REACHED,
            refused.outcome,
        )
        assertEquals(full, refused.subscriptions)
        val duplicate = PodcastSubscriptionPlanner
            .subscribeOutcome(full, "@show1", nowMs = 1L)
        assertEquals(
            PodcastSubscribeOutcome.ALREADY_SUBSCRIBED,
            duplicate.outcome,
        )
        assertEquals(full, duplicate.subscriptions)
        val added = PodcastSubscriptionPlanner
            .subscribeOutcome(
                subscriptions(499), "@brandnewshow", nowMs = 1L,
            )
        assertEquals(
            PodcastSubscribeOutcome.ADDED, added.outcome,
        )
        assertEquals(500, added.subscriptions.size)
        // Legacy over-cap list: still nothing deleted.
        val legacy = subscriptions(501)
        val legacyRefused = PodcastSubscriptionPlanner
            .subscribeOutcome(legacy, "@anotherone", nowMs = 1L)
        assertEquals(
            PodcastSubscribeOutcome.CAP_REACHED,
            legacyRefused.outcome,
        )
        assertEquals(501, legacyRefused.subscriptions.size)
        assertEquals(legacy, legacyRefused.subscriptions)
        // Invalid link changes nothing.
        val invalid = PodcastSubscriptionPlanner
            .subscribeOutcome(full, "not a link", nowMs = 1L)
        assertEquals(
            PodcastSubscribeOutcome.INVALID_LINK,
            invalid.outcome,
        )
        assertEquals(full, invalid.subscriptions)
        // The list-only subscribe is cap-safe too.
        assertEquals(
            full,
            PodcastSubscriptionPlanner.subscribe(
                full, "@brandnewshow", nowMs = 1L,
            ),
        )
    }

    // 17: one cap constant everywhere; export refusal
    // carries the exact count and typed reason.
    @Test
    fun podcastCapOneConstantAndTypedExportError() {
        assertEquals(
            500, PodcastSubscriptionPlanner.MAX_SUBSCRIPTIONS,
        )
        assertEquals(
            PodcastSubscriptionPlanner.MAX_SUBSCRIPTIONS,
            MAX_BACKUP_PODCAST_SUBSCRIPTIONS,
        )
        val carried = subscriptions(501).map {
            com.offerpk.musicdownloader.data
                .BackupPodcastSubscription(url = it.url)
        }
        assertEquals(
            1, podcastSubscriptionsOverflow(emptySet(), carried),
        )
        val error = BackupException(
            BackupErrorCode.PODCAST_SUBSCRIPTIONS_OVER_CAP,
            "over",
            detailCount = 501,
        )
        assertEquals(501, error.detailCount)
        assertEquals(
            BackupErrorCode.PODCAST_SUBSCRIPTIONS_OVER_CAP,
            com.offerpk.musicdownloader.data
                .backupErrorCodeOf(error),
        )
    }

    // 18: wiring guards — preview/summary/undo lines and
    // the manager paths really use the new truth; no
    // tombstone/key/taste ever enters backup settings.
    @Test
    fun v436WiringGuards() {
        val section = source("ui/NetworkBackupSection.kt")
        assertTrue(section.contains("backup_preview_metadata"))
        assertTrue(
            section.contains("backup_preview_missing_lyrics"),
        )
        assertTrue(
            section.contains("backup_preview_missing_bookmarks"),
        )
        assertTrue(
            section.contains("backup_auto_backup_folder_pending"),
        )
        assertTrue(section.contains("backup_summary_metadata"))
        assertTrue(
            section.contains("backup_summary_missing_bookmarks"),
        )
        assertTrue(
            section.contains("backup_undo_summary_artwork"),
        )
        assertTrue(
            section.contains(
                "backup_podcast_subscriptions_over_cap",
            ),
        )
        val export = source("data/BackupExport.kt")
        assertTrue(
            export.contains(
                "totalSongs = resolvedSongs + missingIds.size",
            ),
        )
        assertTrue(export.contains("metadataRestoreCount("))
        assertTrue(export.contains("podcastSpeedProvider"))
        assertTrue(export.contains("podcastSpeedRestorer"))
        assertTrue(export.contains("artworkRestored++"))
        val names = backupSettingsFields(fullSettings())
            .map { it.first.lowercase() }
        assertTrue(
            names.none {
                it.contains("tombstone") ||
                    it.contains("gemini") ||
                    it.contains("apikey") ||
                    it.contains("taste") ||
                    it.contains("password")
            },
        )
    }
}
