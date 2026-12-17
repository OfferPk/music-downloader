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
        assertNull(parsed.songs[0].category)
        assertNull(parsed.songs[0].lyrics)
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
}
