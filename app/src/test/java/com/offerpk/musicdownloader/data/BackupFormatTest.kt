package com.offerpk.musicdownloader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class BackupFormatTest {
    @Test fun roundTrip() {
        val data = BackupData(
            version = BackupFormat.VERSION,
            exportedAt = 123L,
            songs = listOf(BackupSong("abc", "Title", "Artist", true)),
            libraries = listOf(BackupLibrary("Favs", listOf("abc"))),
        )
        val parsed = BackupFormat.parse(BackupFormat.toJson(data))
        assertEquals(data.songs, parsed.songs)
        assertEquals(data.libraries, parsed.libraries)
    }

    @Test fun roundTripV2Complete() {
        val data = BackupData(
            version = BackupFormat.VERSION,
            exportedAt = 456L,
            songs = listOf(
                BackupSong(
                    videoId = "naat1",
                    title = "Naat Title",
                    uploader = "Reciter",
                    isFavourite = true,
                    category = "NAAT",
                    favoritedAt = 999L,
                    durationSec = 321L,
                    qualityLabel = "320k MP3",
                    lyrics = BackupLyrics(
                        syncedLrc = "[00:01.00]line one",
                        plainLyrics = "line one",
                    ),
                ),
                BackupSong(
                    videoId = "qaw1",
                    title = "Qawwali Title",
                    uploader = "Qawwal",
                    isFavourite = false,
                    category = "QAWWALI",
                    lyrics = BackupLyrics(syncedLrc = null, plainLyrics = "custom words"),
                ),
            ),
            libraries = listOf(BackupLibrary("Morning", listOf("qaw1", "naat1"))),
            settings = BackupSettings(
                bluetoothAutoplay = false,
                autoResume = true,
                hindiUrduOnly = false,
                autoStartShareDownloads = true,
                downloadQuality = SettingsStore.QUALITY_M4A_BEST,
                wifiOnlyDownloads = true,
                maxConcurrentDownloads = 3,
                autoRetryDownloads = true,
                eqEnabled = true,
                eqPreset = "Bass",
                eqCustomBands = "1,2,3,4,5",
                bassBoost = 500,
                musicSpeed = 1.25f,
                naatSpeed = 0.75f,
                qawwaliSpeed = 1.5f,
            ),
        )
        val parsed = BackupFormat.parse(BackupFormat.toJson(data))
        assertEquals(2, parsed.version)
        assertEquals(data.songs, parsed.songs)
        // Playlist order survives the round trip.
        assertEquals(listOf("qaw1", "naat1"), parsed.libraries[0].songVideoIds)
        assertEquals(data.settings, parsed.settings)
    }

    @Test fun skipBoostAndCarSettingsRoundTrip() {
        val data = BackupData(
            version = BackupFormat.VERSION,
            exportedAt = 999L,
            songs = listOf(
                BackupSong(
                    videoId = "skip1", title = "T", uploader = "U",
                    isFavourite = false,
                    skipStartMs = 12_000L, skipEndMs = 170_000L,
                    skipUpdatedAt = 123_456L,
                    boostSpeakerDb = 0f, boostHeadphoneDb = 6f,
                    boostCarDb = 9.5f,
                ),
            ),
            libraries = emptyList(),
            settings = BackupSettings(
                boostSpeakerDb = 3f, boostHeadphoneDb = 0f,
                boostCarDb = 9f, carAutoSource = "NAAT",
                carAutoPlaylistName = "Drive", carAutoIdleOnly = true,
                carAutoWindowEnabled = true,
                carAutoWindowStartMinute = 360,
                carAutoWindowEndMinute = 1380,
            ),
        )
        val json = BackupFormat.toJson(data)
        assertFalse(json.contains("carDeviceAddress"))
        val parsed = BackupFormat.parse(json)
        assertEquals(data.songs, parsed.songs)
        assertEquals(data.settings, parsed.settings)
        // Explicit Off (0 dB) must not collapse into "use default".
        assertEquals(0f, parsed.songs[0].boostSpeakerDb)
        assertEquals(0f, parsed.settings?.boostHeadphoneDb)
    }

    @Test fun handEditedSkipBoostValuesAreClamped() {
        val parsed = BackupFormat.parse(
            """{"version":2,"songs":[{"videoId":"x","title":"T",
              "uploader":"U","favourite":false,"skipStartMs":-5,
              "skipEndMs":0,"boostSpeakerDb":99,"boostCarDb":"loud"}],
              "libraries":[],"settings":{"boostSpeakerDb":99,
              "carAutoSource":"EVERYTHING","carAutoWindowStartMinute":9999}}""",
        )
        assertNull(parsed.songs[0].skipStartMs)
        assertNull(parsed.songs[0].skipEndMs)
        assertEquals(6f, parsed.songs[0].boostSpeakerDb)
        assertNull(parsed.songs[0].boostCarDb)
        assertEquals(6f, parsed.settings?.boostSpeakerDb)
        assertNull(parsed.settings?.carAutoSource)
        assertEquals(1439, parsed.settings?.carAutoWindowStartMinute)
    }

    @Test fun v1BackupStillParsesWithAbsentFieldsNull() {
        // A format-v1 document exactly as older app versions wrote it.
        val v1 = """
            {
              "version": 1,
              "exportedAt": 111,
              "songs": [
                {"videoId": "abc", "title": "Old", "uploader": "A", "favourite": true}
              ],
              "libraries": [
                {"name": "Favs", "songVideoIds": ["abc"]}
              ]
            }
        """.trimIndent()
        val parsed = BackupFormat.parse(v1)
        assertEquals(1, parsed.version)
        assertEquals(1, parsed.songs.size)
        assertTrue(parsed.songs[0].isFavourite)
        // Absent in v1 = null, so import leaves on-phone values alone
        // instead of resetting category/lyrics/settings to defaults.
        assertNull(parsed.songs[0].category)
        assertNull(parsed.songs[0].lyrics)
        assertNull(parsed.songs[0].favoritedAt)
        assertNull(parsed.settings)
        assertEquals(listOf("abc"), parsed.libraries[0].songVideoIds)
    }

    @Test fun newerFormatRejected() {
        try {
            BackupFormat.parse("""{"version": 99, "songs": [], "libraries": []}""")
            fail("newer format must be rejected, not half-imported")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
    }

    @Test fun invalidCategoryAndBlankLyricsIgnoredNotFatal() {
        val json = """
            {
              "version": 2,
              "songs": [
                {"videoId": "x", "title": "T", "uploader": "U",
                 "favourite": false, "category": "PODCAST",
                 "lyrics": {"syncedLrc": "  ", "plainLyrics": ""}}
              ],
              "libraries": []
            }
        """.trimIndent()
        val parsed = BackupFormat.parse(json)
        // v4.09: present-but-unknown category is dropped
        // and counted, never filed as Songs.
        assertTrue(parsed.songs.isEmpty())
        assertEquals(1, parsed.droppedUnknownCategorySongs)
    }

    @Test fun settingsValidatedAndClamped() {
        val json = """
            {
              "version": 2, "songs": [], "libraries": [],
              "settings": {
                "downloadQuality": "flac_ultra",
                "maxConcurrentDownloads": 99,
                "bassBoost": -50,
                "musicSpeed": 100.0,
                "eqCustomBands": "loud;drop",
                "wifiOnlyDownloads": true
              }
            }
        """.trimIndent()
        val settings = BackupFormat.parse(json).settings!!
        assertNull(settings.downloadQuality)
        assertEquals(3, settings.maxConcurrentDownloads)
        assertEquals(0, settings.bassBoost)
        assertEquals(3f, settings.musicSpeed)
        assertNull(settings.eqCustomBands)
        assertEquals(true, settings.wifiOnlyDownloads)
        // Fields the backup does not carry stay null (leave phone alone).
        assertNull(settings.autoResume)
    }

    @Test fun playStatsSurviveRoundTripAndMergeUpwardOnly() {
        val data = BackupData(
            version = BackupFormat.VERSION,
            exportedAt = 789L,
            songs = listOf(
                BackupSong(
                    videoId = "abc", title = "T", uploader = "A",
                    isFavourite = false, playCount = 12, lastPlayedAt = 555L,
                ),
                BackupSong("def", "U", "B", false),
            ),
            libraries = emptyList(),
        )
        val parsed = BackupFormat.parse(BackupFormat.toJson(data))
        assertEquals(data.songs, parsed.songs)
        assertEquals(0, parsed.songs[1].playCount)
        assertNull(parsed.songs[1].lastPlayedAt)
        // Higher count and later stamp win; restore never erases.
        assertEquals(12 to 555L, mergePlayStats(3, 100L, 12, 555L))
        assertEquals(20 to 900L, mergePlayStats(20, 900L, 12, 555L))
        assertEquals(0 to null, mergePlayStats(0, null, 0, null))
        assertEquals(5 to 42L, mergePlayStats(-1, null, 5, 42L))
    }

    @Test fun categoryMergePolicy() {
        // Absent (v1) category never touches the phone.
        assertEquals(CategoryMerge.NO_CHANGE, categoryMerge("NAAT", null))
        assertEquals(CategoryMerge.NO_CHANGE, categoryMerge("SONGS", "SONGS"))
        // Backup may lift a default-SONGS track into Naat/Qawwali.
        assertEquals(CategoryMerge.APPLY, categoryMerge("SONGS", "NAAT"))
        assertEquals(CategoryMerge.APPLY, categoryMerge("SONGS", "QAWWALI"))
        // A category already chosen on this phone is never replaced,
        // not even by SONGS from an older backup.
        assertEquals(CategoryMerge.KEEP_EXISTING, categoryMerge("NAAT", "SONGS"))
        assertEquals(CategoryMerge.KEEP_EXISTING, categoryMerge("NAAT", "QAWWALI"))
    }

    @Test fun lyricsMergeFillsOnlyMissingHalf() {
        val backup = BackupLyrics(syncedLrc = "[00:01.00]a", plainLyrics = "a")
        // Nothing on phone: whole backup lands.
        val fresh = mergeLyrics(null, backup)
        assertTrue(fresh.changed)
        assertFalse(fresh.keptExistingConflict)
        assertEquals("[00:01.00]a", fresh.syncedLrc)

        // Phone has custom plain lyrics, backup adds the synced half.
        val filled = mergeLyrics(BackupLyrics(null, "my own words"), backup)
        assertTrue(filled.changed)
        assertEquals("my own words", filled.plainLyrics)
        assertEquals("[00:01.00]a", filled.syncedLrc)
        assertTrue(filled.keptExistingConflict)

        // Identical lyrics: no change, no conflict (idempotent import).
        val same = mergeLyrics(backup, backup)
        assertFalse(same.changed)
        assertFalse(same.keptExistingConflict)

        // Differing lyrics on phone are kept, never overwritten.
        val kept = mergeLyrics(BackupLyrics("[00:02.00]mine", "mine"), backup)
        assertFalse(kept.changed)
        assertTrue(kept.keptExistingConflict)
        assertEquals("mine", kept.plainLyrics)
    }

    @Test fun customLyricsAndOffsetSurviveBackupRoundTrip() {
        val data = BackupData(
            version = BackupFormat.VERSION,
            exportedAt = 789L,
            songs = listOf(
                BackupSong(
                    videoId = "abc", title = "T", uploader = "U",
                    isFavourite = false,
                    lyrics = BackupLyrics(
                        syncedLrc = "[00:01.00]my line",
                        plainLyrics = null,
                        isCustom = true,
                        offsetMs = 1_500L,
                        // A non-zero offset is a saved per-song
                        // profile; it must round-trip as one.
                        hasOffsetProfile = true,
                    ),
                ),
            ),
            libraries = emptyList(),
        )
        val parsed = BackupFormat.parse(BackupFormat.toJson(data))
        assertEquals(data.songs, parsed.songs)
        assertTrue(parsed.songs[0].lyrics!!.isCustom)
        assertEquals(1_500L, parsed.songs[0].lyrics!!.offsetMs)
        assertTrue(parsed.songs[0].lyrics!!.hasOffsetProfile)
    }

    @Test fun oldBackupLyricsDefaultToFetchedNoOffset() {
        val json = """
            {"version": 2, "songs": [
              {"videoId": "x", "title": "T", "uploader": "U",
               "favourite": false,
               "lyrics": {"plainLyrics": "old backup words"}}
            ], "libraries": []}
        """.trimIndent()
        val lyrics = BackupFormat.parse(json).songs[0].lyrics!!
        assertFalse(lyrics.isCustom)
        assertEquals(0L, lyrics.offsetMs)
    }

    @Test fun lyricsAlternateSurvivesBackupRoundTripAndMerge() {
        val original = "asal line ek\nasal line do"
        val alternate = LyricsTranslation.build(
            "roman line ek\nroman line do",
            LyricsAlternateKind.TRANSLITERATION,
            LyricsAlternateLanguage.ROMAN_URDU,
            original,
        )!!
        val withAlternate = BackupLyrics(
            syncedLrc = null,
            plainLyrics = original,
            isCustom = true,
            alternateLyrics = alternate.text,
            alternateKind = alternate.kind.name,
            alternateLanguage = alternate.language.tag,
            alternateOriginalChecksum = alternate.originalChecksum,
        )
        val data = BackupData(
            version = BackupFormat.VERSION,
            exportedAt = 790L,
            songs = listOf(
                BackupSong(
                    videoId = "alt", title = "T", uploader = "U",
                    isFavourite = false, lyrics = withAlternate,
                ),
            ),
            libraries = emptyList(),
        )
        val parsed = BackupFormat.parse(BackupFormat.toJson(data))
        assertEquals(data.songs, parsed.songs)
        assertEquals(alternate, parsed.songs[0].lyrics!!.alternate())

        // Phone has the original but no alternate: backup fills it.
        val filled = mergeLyrics(
            BackupLyrics(null, original, isCustom = true),
            withAlternate,
        )
        assertTrue(filled.changed)
        assertEquals(alternate, filled.alternate)
        assertEquals(original, filled.plainLyrics)

        // Phone's own alternate wins over the backup's.
        val phoneAlternate = LyricsTranslation.build(
            "phone roman ek\nphone roman do",
            LyricsAlternateKind.TRANSLITERATION,
            LyricsAlternateLanguage.ROMAN_URDU,
            original,
        )!!
        val kept = mergeLyrics(
            withAlternate.copy(
                alternateLyrics = phoneAlternate.text,
                alternateOriginalChecksum = phoneAlternate.originalChecksum,
            ),
            withAlternate,
        )
        assertEquals(phoneAlternate, kept.alternate)

        // Stale alternate (checksum for other words) is stripped on
        // merge, never restored against a different original.
        val stale = mergeLyrics(
            null,
            withAlternate.copy(
                plainLyrics = "bilkul mukhtalif alfaaz",
            ),
        )
        assertNull(stale.alternate)
        assertEquals("bilkul mukhtalif alfaaz", stale.plainLyrics)
    }

    @Test fun backupOffsetClampedOnParse() {
        val json = """
            {"version": 2, "songs": [
              {"videoId": "x", "title": "T", "uploader": "U",
               "favourite": false,
               "lyrics": {"plainLyrics": "some words here",
                          "isCustom": true, "offsetMs": 999999}}
            ], "libraries": []}
        """.trimIndent()
        val lyrics = BackupFormat.parse(json).songs[0].lyrics!!
        assertTrue(lyrics.isCustom)
        assertEquals(LyricsOffset.MAX_MS, lyrics.offsetMs)
    }

    @Test fun customLyricsPreservedAcrossMerge() {
        val custom = BackupLyrics(
            syncedLrc = "[00:01.00]mine", plainLyrics = "mine",
            isCustom = true, offsetMs = 1_000L,
        )
        val fetched = BackupLyrics(
            syncedLrc = "[00:02.00]theirs", plainLyrics = "theirs",
        )
        // Fetched backup lyrics never replace custom lyrics on phone.
        val keptCustom = mergeLyrics(custom, fetched)
        assertFalse(keptCustom.changed)
        assertTrue(keptCustom.keptExistingConflict)
        assertEquals("mine", keptCustom.plainLyrics)
        assertTrue(keptCustom.isCustom)
        assertEquals(1_000L, keptCustom.offsetMs)

        // Custom backup lyrics replace merely-fetched lyrics on phone,
        // carrying their timing offset with them.
        val restored = mergeLyrics(fetched, custom)
        assertTrue(restored.changed)
        assertEquals("mine", restored.plainLyrics)
        assertTrue(restored.isCustom)
        assertEquals(1_000L, restored.offsetMs)

        // Offset fills in when the phone has none set (idempotent after).
        val offsetOnly = mergeLyrics(
            fetched, fetched.copy(offsetMs = -500L),
        )
        assertTrue(offsetOnly.changed)
        assertEquals(-500L, offsetOnly.offsetMs)
        val again = mergeLyrics(
            fetched.copy(offsetMs = -500L), fetched.copy(offsetMs = -500L),
        )
        assertFalse(again.changed)
    }

    @Test fun bookmarksSurviveBackupRoundTrip() {
        val marks = listOf(
            BackupBookmark(
                positionMs = 60_000L,
                endPositionMs = 120_000L,
                title = "Chapter one",
                note = "salaam part",
                kind = "CHAPTER",
                category = "NAAT",
                createdAt = 111L,
                updatedAt = 222L,
            ),
            BackupBookmark(
                positionMs = 150_000L,
                title = "Favourite line",
                kind = "NOTE",
                category = "NAAT",
            ),
        )
        val data = BackupData(
            version = BackupFormat.VERSION,
            exportedAt = 789L,
            songs = listOf(
                BackupSong(
                    videoId = "naat1",
                    title = "Naat Title",
                    uploader = "Reciter",
                    isFavourite = false,
                    category = "NAAT",
                    durationSec = 321L,
                    bookmarks = marks,
                ),
            ),
            libraries = emptyList(),
        )
        val parsed = BackupFormat.parse(BackupFormat.toJson(data))
        assertEquals(marks, parsed.songs[0].bookmarks)
    }

    @Test fun oldBackupHasNoBookmarksAndBadRowsAreDropped() {
        // Pre-v2.79 document: no bookmarks key at all.
        val old = """
            {"version":2,"exportedAt":1,"songs":[
              {"videoId":"abc","title":"T","uploader":"U",
               "favourite":false,"durationSec":180}
            ],"libraries":[]}
        """.trimIndent()
        assertTrue(
            BackupFormat.parse(old).songs[0].bookmarks.isEmpty(),
        )
        // Hand-edited rows: negative position dropped, unknown
        // kind/section normalised, position clamped to the track,
        // duplicate collapsed, bad end dropped.
        val edited = """
            {"version":2,"exportedAt":1,"songs":[
              {"videoId":"abc","title":"T","uploader":"U",
               "favourite":false,"durationSec":180,"bookmarks":[
                 {"positionMs":-5,"title":"bad"},
                 {"positionMs":999000,"endPositionMs":10,
                  "title":"  Past end ","kind":"WAT","category":"???"},
                 {"positionMs":180400,"title":"Past end",
                  "kind":"BOOKMARK","category":"SONGS"}
               ]}
            ],"libraries":[]}
        """.trimIndent()
        val marks = BackupFormat.parse(edited).songs[0].bookmarks
        assertEquals(1, marks.size)
        assertEquals(180_000L, marks[0].positionMs)
        assertNull(marks[0].endPositionMs)
        assertEquals("Past end", marks[0].title)
        assertEquals("BOOKMARK", marks[0].kind)
        assertEquals("SONGS", marks[0].category)
    }
}
