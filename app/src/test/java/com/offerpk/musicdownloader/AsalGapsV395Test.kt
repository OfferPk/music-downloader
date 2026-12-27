package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.data.BackupData
import com.offerpk.musicdownloader.data.BackupFormat
import com.offerpk.musicdownloader.data.BackupLibrary
import com.offerpk.musicdownloader.data.BackupSong
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.diagnostics.SecretScrub
import com.offerpk.musicdownloader.playback.AutoDjMode
import com.offerpk.musicdownloader.playback.AutoDjPolicy
import com.offerpk.musicdownloader.playback.AutoDjSource
import com.offerpk.musicdownloader.playback.AutoDjTrack
import com.offerpk.musicdownloader.playback.canInsertCategory
import com.offerpk.musicdownloader.playback.canInsertIntoQueue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AsalGapsV395Test {

    private fun song(id: Long, category: String) = Song(
        id = id, videoId = "v$id", title = "T$id",
        uploader = "A", durationSec = 180,
        filePath = "/tmp/$id.mp3", thumbnailPath = null,
        isFavourite = false, category = category,
    )

    @Test fun strictInsertCorruptDoesNotLaunderMixed() {
        assertFalse(
            canInsertIntoQueue(
                listOf(song(1, "SONGS"), song(2, "")),
                song(3, "NAAT"),
            ),
        )
        assertTrue(
            canInsertIntoQueue(
                listOf(song(1, "SONGS"), song(2, "")),
                song(3, "SONGS"),
            ),
        )
        assertFalse(canInsertCategory(listOf("", "PODCAST"), "SONGS"))
        assertTrue(
            canInsertCategory(
                listOf("SONGS", "NAAT", ""), "QAWWALI",
            ),
        )
        assertFalse(canInsertCategory(listOf("SONGS"), "PODCAST"))
    }

    @Test fun autoDjTasteOrdersUnknownAndNeverDrops() {
        val pool = listOf(
            AutoDjTrack(1, ContentCategory.SONGS, tasteScore = -1f),
            AutoDjTrack(2, ContentCategory.SONGS, tasteScore = 1f),
            AutoDjTrack(3, ContentCategory.SONGS, tasteScore = Float.NaN),
        )
        val plan = AutoDjPolicy.plan(
            pool, AutoDjSource.SONGS, AutoDjMode.LONG_DRIVE,
        )
        assertEquals(listOf(2L, 3L, 1L), plan.tracks.map { it.id })
        assertEquals(0f, plan.tracks[1].tasteScore)
    }

    @Test fun backupIntegrityRoundTripAndTamperReject() {
        val data = BackupData(
            version = BackupFormat.VERSION, exportedAt = 1L,
            songs = listOf(
                BackupSong("abc", "عنوان", "Artist", true),
            ),
            libraries = listOf(BackupLibrary("Favs", listOf("abc"))),
        )
        val json = BackupFormat.toJson(data)
        assertTrue(json.contains("integritySha256"))
        assertEquals(data.songs, BackupFormat.parse(json).songs)
        try {
            BackupFormat.parse(json.replace("Favs", "Evil"))
            fail("tampered backup must reject")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("corrupt"))
        }
        // Legacy without checksum still accepted.
        val legacy = org.json.JSONObject(json)
            .also { it.remove("integritySha256") }.toString()
        assertEquals(data.songs, BackupFormat.parse(legacy).songs)
        // Malformed checksum rejects.
        val bad = org.json.JSONObject(json)
            .put("integritySha256", "xyz").toString()
        try {
            BackupFormat.parse(bad)
            fail("malformed checksum must reject")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("corrupt"))
        }
    }

    @Test fun secretScrubLeakShapes() {
        val cases = listOf(
            "#HttpOnly_.youtube.com\tTRUE\t/\tTRUE\t123\tSID\tsecretvalue",
            "https://x.test/cb#access_token=abc123secret",
            "https://user:password123@host.test/path",
            "Bearer abcdefghijklmnop",
            "key AIzaSyA1234567890abcdefghijklmnopqrstuv",
            "ghp_1234567890abcdefghijklmnopqrstuv",
            "--password hunter2secret",
            "--video-password=hunter2secret",
        )
        cases.forEach { raw ->
            val out = SecretScrub.scrub(raw)
            assertFalse(raw, out.contains("secretvalue"))
            assertFalse(raw, out.contains("abc123secret"))
            assertFalse(raw, out.contains("password123"))
            assertFalse(raw, out.contains("abcdefghijklmnop"))
            assertFalse(raw, out.contains("hunter2secret"))
        }
        assertEquals(
            "ERROR: network unreachable",
            SecretScrub.scrub("ERROR: network unreachable"),
        )
    }
}
