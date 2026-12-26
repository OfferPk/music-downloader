package com.offerpk.musicdownloader.data

import com.offerpk.musicdownloader.ui.Default100ProgressAnnounce
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Backup import bounds + Default100 announce throttle (v3.74):
 * wrong-typed hand-edited values never coerce, impossible
 * timestamps/ids drop or clamp, total size cap holds, and a
 * normal old backup parses exactly as before.
 */
class BackupImportV374Test {

    @Test fun wrongTypesDoNotCoerce() {
        val json = """{"version":2,"exportedAt":"999","songs":[
            {"videoId":123,"title":"Numeric id dropped"},
            {"videoId":"abc12345678","title":42,
             "favourite":"true","category":7,
             "favoritedAt":"5","durationSec":"90",
             "playCount":"3"}
        ],"libraries":[
            {"name":99,"songVideoIds":["abc12345678"]},
            {"name":"Mine","songVideoIds":[123,"abc12345678"]}
        ]}"""
        val parsed = BackupFormat.parse(json)
        assertEquals(0L, parsed.exportedAt)
        assertEquals(1, parsed.songs.size)
        val song = parsed.songs.single()
        assertEquals("", song.title)
        assertFalse(song.isFavourite)
        assertEquals(null, song.category)
        assertEquals(null, song.favoritedAt)
        assertEquals(0L, song.durationSec)
        assertEquals(0, song.playCount)
        assertEquals(1, parsed.libraries.size)
        assertEquals(
            listOf("abc12345678"),
            parsed.libraries.single().songVideoIds,
        )
    }

    @Test fun timestampsAndIdsBounded() {
        val longId = "x".repeat(200)
        val json = """{"version":2,"exportedAt":99999999999999,
            "songs":[{"videoId":"$longId","title":"Too long"},
            {"videoId":"abc12345678","title":"Ok",
             "favoritedAt":99999999999999,
             "lastPlayedAt":-5,"durationSec":999999999}],
            "libraries":[{"name":"${"n".repeat(300)}",
             "songVideoIds":[]}],
            "podcastSubscriptions":[
             {"url":"https://www.youtube.com/@Show/videos",
              "autoDownload":"yes","addedAtMs":99999999999999}]}"""
        val parsed = BackupFormat.parse(json)
        assertEquals(
            BackupImportPolicy.MAX_TIMESTAMP_MS,
            parsed.exportedAt,
        )
        assertEquals(1, parsed.songs.size)
        assertEquals(
            BackupImportPolicy.MAX_TIMESTAMP_MS,
            parsed.songs.single().favoritedAt,
        )
        assertEquals(null, parsed.songs.single().lastPlayedAt)
        assertEquals(
            7L * 24 * 3600,
            parsed.songs.single().durationSec,
        )
        assertTrue(parsed.libraries.isEmpty())
        val sub = parsed.podcastSubscriptions!!.single()
        assertFalse(sub.autoDownload)
        assertEquals(
            BackupImportPolicy.MAX_TIMESTAMP_MS,
            sub.addedAtMs,
        )
    }

    @Test fun totalSizeCapRejects() {
        val huge = " ".repeat(
            BackupImportPolicy.MAX_JSON_CHARS + 1,
        )
        try {
            BackupFormat.parse(huge)
            fail("oversize backup must be rejected")
        } catch (expected: IllegalArgumentException) {
            assertTrue(
                expected.message!!.contains("too large"),
            )
        }
    }

    @Test fun normalBackupUnchanged() {
        val json = """{"version":2,"exportedAt":1700000000000,
            "songs":[{"videoId":"abc12345678","title":"Song",
             "uploader":"Artist","favourite":true,
             "category":"SONGS","durationSec":200,
             "playCount":4}],
            "libraries":[{"name":"Mine",
             "songVideoIds":["abc12345678"]}]}"""
        val parsed = BackupFormat.parse(json)
        assertEquals(1700000000000L, parsed.exportedAt)
        assertEquals("Song", parsed.songs.single().title)
        assertTrue(parsed.songs.single().isFavourite)
        assertEquals(200L, parsed.songs.single().durationSec)
        assertEquals(4, parsed.songs.single().playCount)
        assertEquals("Mine", parsed.libraries.single().name)
    }

    @Test fun progressAnnounceBuckets() {
        assertEquals(0, Default100ProgressAnnounce.announcedDone(0, 100))
        assertEquals(0, Default100ProgressAnnounce.announcedDone(4, 100))
        assertEquals(5, Default100ProgressAnnounce.announcedDone(5, 100))
        assertEquals(95, Default100ProgressAnnounce.announcedDone(99, 100))
        assertEquals(100, Default100ProgressAnnounce.announcedDone(100, 100))
        assertEquals(3, Default100ProgressAnnounce.announcedDone(3, 3))
        assertEquals(0, Default100ProgressAnnounce.announcedDone(3, 0))
    }
}
