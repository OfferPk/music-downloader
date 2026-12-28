package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiGeminiIdeasPolicy
import com.offerpk.musicdownloader.ai.AiRecordEvent
import com.offerpk.musicdownloader.ai.AiSongEntry
import com.offerpk.musicdownloader.ai.AiSongStatus
import com.offerpk.musicdownloader.ai.AiSongsPolicy
import com.offerpk.musicdownloader.data.BackupFormat
import com.offerpk.musicdownloader.data.BackupPrivacyMerge
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.ListeningGoalConfig
import com.offerpk.musicdownloader.data.ListeningGoals
import com.offerpk.musicdownloader.data.SmartPlaylist
import com.offerpk.musicdownloader.data.SmartPlaylistRuleSet
import com.offerpk.musicdownloader.data.SmartFavouriteRule
import com.offerpk.musicdownloader.data.SmartPlaylistRules
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.download.CookiePlatform
import com.offerpk.musicdownloader.download.CookieStore
import com.offerpk.musicdownloader.download.PrivateHostGuard
import com.offerpk.musicdownloader.search.SavedSearch
import com.offerpk.musicdownloader.search.SavedSearchKind
import com.offerpk.musicdownloader.search.SavedSearchPlanner
import com.offerpk.musicdownloader.update.UpdateDownloadPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v4.11 asal gaps: evidence, claim-once, tombstone, union. */
class AsalGapsV411Test {

    // Core1: artist evidence
    @Test fun blankArtistIsNotEvidence() {
        assertFalse(AiGeminiIdeasPolicy.artistEvidenceMatch("ali", ""))
        assertFalse(AiGeminiIdeasPolicy.artistEvidenceMatch("", "ali"))
        assertFalse(AiGeminiIdeasPolicy.artistEvidenceMatch("", ""))
        // Tombstone rule unchanged: unknown artist still
        // matches a deleted title.
        assertTrue(AiGeminiIdeasPolicy.artistKeysMatch("ali", ""))
    }

    @Test fun substringArtistIsNotEvidence() {
        assertFalse(
            AiGeminiIdeasPolicy.artistEvidenceMatch("ali", "khalid"),
        )
        assertTrue(
            AiGeminiIdeasPolicy.artistEvidenceMatch(
                "ali", "ali zafar",
            ),
        )
        assertTrue(
            AiGeminiIdeasPolicy.artistEvidenceMatch(
                "atif aslam", "atif aslam",
            ),
        )
    }

    // Core3: tombstone suffixes
    @Test fun deletedSongVisualizerSuffixBlocked() {
        val stone = AiGeminiIdeasPolicy.tombstoneFor(
            "Dil Diyan Gallan", "Atif Aslam", 240L,
            ContentCategory.SONGS,
        )
        assertTrue(
            AiGeminiIdeasPolicy.isTombstoned(
                "Dil Diyan Gallan (Official Music Video)",
                "Atif Aslam", 241L, listOf(stone),
                ContentCategory.SONGS,
            ),
        )
        assertTrue(
            AiGeminiIdeasPolicy.isTombstoned(
                "Dil Diyan Gallan (Visualizer)",
                "Atif Aslam", 239L, listOf(stone),
                ContentCategory.SONGS,
            ),
        )
        // Visualizer does not shift tempo: far duration is
        // a different recording, tight rule holds.
        assertFalse(
            AiGeminiIdeasPolicy.isTombstoned(
                "Dil Diyan Gallan (Visualizer)",
                "Atif Aslam", 300L, listOf(stone),
                ContentCategory.SONGS,
            ),
        )
    }

    @Test fun musicTitleOtherArtistNotBlocked() {
        val stone = AiGeminiIdeasPolicy.tombstoneFor(
            "Music", "Singer One", 240L, ContentCategory.SONGS,
        )
        assertFalse(
            AiGeminiIdeasPolicy.isTombstoned(
                "Music", "Singer Two", 240L, listOf(stone),
                ContentCategory.SONGS,
            ),
        )
    }

    private fun song(id: Long, videoId: String, category: String) =
        Song(
            id = id, videoId = videoId, title = "T$id",
            uploader = "Artist", durationSec = 240,
            filePath = "/tmp/$id.mp3", thumbnailPath = null,
            category = category,
        )

    // Core2: legacy record claim-once
    @Test fun legacyRecordTeachesOneSectionOnly() {
        val songs = listOf(
            song(1, "same1", "SONGS"),
            song(2, "same1", "NAAT"),
        )
        val records = listOf(
            AiRecordEvent("same1", skips = 3),
        )
        val profiles = AiSongsPolicy.profiles(
            songs, emptyList(), records, emptyMap(),
            1_800_000_000_000L,
        )
        val songsWeight = profiles.first {
            it.category == ContentCategory.SONGS
        }.artists.firstOrNull { it.first == "Artist" }
            ?.second ?: 0.0 // v4.21 skipped taste is negative
        val naatWeight = profiles.first {
            it.category == ContentCategory.NAAT
        }.artists.first { it.first == "Artist" }.second
        // Owner (Songs) feels the skips; Naat stays clean.
        assertTrue(songsWeight < naatWeight)
        assertEquals(1.0, naatWeight, 0.001)
    }

    // Core4: duplicate entries dedupe
    @Test fun duplicateRemovedRowsCountOnce() {
        val removed = AiSongEntry(
            videoId = "dup1", title = "Xyz", artist = "Singer",
            category = ContentCategory.SONGS,
            day = "2026-12-27", status = AiSongStatus.REMOVED,
            addedAtMs = 100L, removedAtMs = 200L,
            removedReason = AiSongEntry.REASON_USER,
        )
        val profiles = AiSongsPolicy.profiles(
            emptyList(), listOf(removed, removed, removed),
            emptyList(), emptyMap(), 1_800_000_000_000L,
        )
        val songs = profiles.first {
            it.category == ContentCategory.SONGS
        }
        assertTrue(songs.dislikedArtists.isEmpty())
    }

    // Core7: cookie shape
    @Test fun secureHostCookieShape() {
        fun fields(
            domain: String, flag: String, path: String,
            secure: String, expiry: String, name: String,
        ) = listOf(domain, flag, path, secure, expiry, name, "v")
        assertTrue(
            CookieStore.lineShapeAllowed(
                fields(
                    ".youtube.com", "TRUE", "/", "TRUE",
                    "1999999999", "__Secure-3PSID",
                ),
            ),
        )
        assertFalse(
            CookieStore.lineShapeAllowed(
                fields(
                    ".youtube.com", "TRUE", "/", "FALSE",
                    "1999999999", "__Secure-3PSID",
                ),
            ),
        )
        assertFalse(
            CookieStore.lineShapeAllowed(
                fields(
                    ".youtube.com", "FALSE", "/", "TRUE",
                    "1999999999", "__Host-SID",
                ),
            ),
        )
        assertFalse(
            CookieStore.lineShapeAllowed(
                fields(
                    "youtube.com", "TRUE", "/", "TRUE",
                    "1999999999", "__Host-SID",
                ),
            ),
        )
        assertFalse(
            CookieStore.lineShapeAllowed(
                fields(
                    "youtube.com", "FALSE", "/x", "TRUE",
                    "1999999999", "__Host-SID",
                ),
            ),
        )
        assertTrue(
            CookieStore.lineShapeAllowed(
                fields(
                    "youtube.com", "FALSE", "/", "TRUE",
                    "1999999999", "__Host-SID",
                ),
            ),
        )
        // v4.19: ordinary login cookie, secure FALSE: dropped.
        assertFalse(
            CookieStore.lineShapeAllowed(
                fields(
                    ".youtube.com", "TRUE", "/", "FALSE",
                    "1999999999", "VISITOR",
                ),
            ),
        )
        // Negative expiry never live.
        assertFalse(
            CookieStore.lineShapeAllowed(
                fields(
                    ".youtube.com", "TRUE", "/", "TRUE",
                    "-5", "VISITOR",
                ),
            ),
        )
    }

    @Test fun insecureSecureCookieDroppedFromLease() {
        val nowSec = 1_800_000_000L
        val text = listOf(
            "# Netscape HTTP Cookie File",
            ".youtube.com\tTRUE\t/\tFALSE\t${nowSec + 10000}\t__Secure-3PSID\tbad",
            ".youtube.com\tTRUE\t/\tTRUE\t${nowSec + 10000}\t__Secure-3PSID\tgood",
        ).joinToString("\n")
        val filtered = CookieStore.filterForPlatform(
            text, CookiePlatform.YOUTUBE, nowSec,
        )
        assertFalse("bad" in filtered)
        assertTrue("good" in filtered)
    }

    // Core8: updater Retry-After
    @Test fun retryAfterParsedAndHonoured() {
        assertEquals(
            60_000L,
            UpdateDownloadPolicy.parseRetryAfterMs("60", 0L),
        )
        assertNull(
            UpdateDownloadPolicy.parseRetryAfterMs(null, 0L),
        )
        assertNull(
            UpdateDownloadPolicy.parseRetryAfterMs("soon", 0L),
        )
        assertNull(
            UpdateDownloadPolicy.parseRetryAfterMs("-5", 0L),
        )
        assertEquals(
            60_000L,
            UpdateDownloadPolicy.retryDelayMs(1, 60_000L),
        )
        assertEquals(
            2_000L,
            UpdateDownloadPolicy.retryDelayMs(1, null),
        )
        assertTrue(
            UpdateDownloadPolicy.retryAfterTooLong(3_600_000L),
        )
        assertFalse(
            UpdateDownloadPolicy.retryAfterTooLong(60_000L),
        )
        // HTTP-date form.
        val now = 1_800_000_000_000L
        val date = java.text.SimpleDateFormat(
            "EEE, dd MMM yyyy HH:mm:ss zzz",
            java.util.Locale.US,
        ).apply {
            timeZone = java.util.TimeZone.getTimeZone("GMT")
        }.format(java.util.Date(now + 45_000L))
        assertEquals(
            45_000L,
            UpdateDownloadPolicy.parseRetryAfterMs(date, now),
        )
    }

    // Core9: backup union merge
    @Test fun savedSearchesUnionPhoneWins() {
        fun saved(id: String, query: String) = SavedSearch(
            id = id, name = query, query = query,
            category = ContentCategory.SONGS,
            kind = SavedSearchKind.SEARCH, createdAtMs = 1L,
        )
        val current = SavedSearchPlanner.encode(
            listOf(saved("phone", "dil"), saved("both", "ishq")),
        )
        val backup = SavedSearchPlanner.encode(
            listOf(saved("old", "ishq"), saved("bk", "sufi")),
        )
        val merged = SavedSearchPlanner.decode(
            BackupPrivacyMerge.effective(
                "savedSearches", current, backup,
            ) as String,
        )
        assertEquals(
            listOf("dil", "ishq", "sufi"),
            merged.map { it.query },
        )
        assertEquals("both", merged[1].id)
    }

    @Test fun smartPlaylistsUnionPhoneWins() {
        fun playlist(id: String, name: String) = SmartPlaylist(
            id = id, name = name,
            rules = SmartPlaylistRuleSet(
                favourite = SmartFavouriteRule.FAVOURITES_ONLY,
            ),
            createdAtMs = 1L, updatedAtMs = 1L,
        )
        val current = SmartPlaylistRules.encode(
            listOf(playlist("phone", "Mehfil")),
        )
        val backup = SmartPlaylistRules.encode(
            listOf(
                playlist("old", "Mehfil"),
                playlist("bk", "Safar"),
            ),
        )
        val merged = SmartPlaylistRules.decode(
            BackupPrivacyMerge.effective(
                "smartPlaylists", current, backup,
            ) as String,
        )
        assertEquals(
            listOf("Mehfil", "Safar"), merged.map { it.name },
        )
        assertEquals("phone", merged[0].id)
    }

    @Test fun listeningGoalsUnionLivePhoneWins() {
        val current = ListeningGoals.encodeConfigs(
            listOf(
                ListeningGoalConfig(
                    ContentCategory.SONGS, 60,
                ),
                ListeningGoalConfig(ContentCategory.NAAT, 0),
            ),
        )
        val backup = ListeningGoals.encodeConfigs(
            listOf(
                ListeningGoalConfig(
                    ContentCategory.SONGS, 300,
                ),
                ListeningGoalConfig(
                    ContentCategory.NAAT, 120,
                ),
                ListeningGoalConfig(
                    ContentCategory.QAWWALI, 90,
                ),
            ),
        )
        val merged = ListeningGoals.decodeConfigs(
            BackupPrivacyMerge.effective(
                "listeningGoals", current, backup,
            ) as String,
        ).associateBy { it.category }
        assertEquals(
            60, merged[ContentCategory.SONGS]!!
                .weeklyTargetMinutes,
        )
        // Phone goal off: backup goal restores.
        assertEquals(
            120, merged[ContentCategory.NAAT]!!
                .weeklyTargetMinutes,
        )
        assertEquals(
            90, merged[ContentCategory.QAWWALI]!!
                .weeklyTargetMinutes,
        )
    }

    // Core10: bookmark category inherit / count
    @Test fun bookmarkAbsentCategoryInheritsSongSection() {
        val json = """
            {"version":2,"libraries":[],"songs":[
              {"videoId":"n1","title":"Naat","uploader":"U",
               "favourite":false,"category":"NAAT",
               "durationSec":300,
               "bookmarks":[
                 {"positionMs":1000,"title":"Start"},
                 {"positionMs":2000,"title":"Bad",
                  "category":"XYZ"},
                 {"positionMs":3000,"title":"Ok",
                  "category":"NAAT"}
               ]}
            ]}
        """.trimIndent()
        val parsed = BackupFormat.parse(json)
        val marks = parsed.songs.single().bookmarks
        assertEquals(2, marks.size)
        assertTrue(marks.all { it.category == "NAAT" })
        assertEquals(1, parsed.droppedUnknownCategoryBookmarks)
    }

    // Enh4: multicast / site-local guard
    @Test fun multicastAndSiteLocalHostsPrivate() {
        assertTrue(PrivateHostGuard.isPrivateOrLocalHost("224.0.0.1"))
        assertTrue(
            PrivateHostGuard.isPrivateOrLocalHost("239.255.255.250"),
        )
        assertTrue(PrivateHostGuard.isPrivateOrLocalHost("fec0::1"))
        assertFalse(
            PrivateHostGuard.isPrivateOrLocalHost("223.255.255.1"),
        )
        assertFalse(
            PrivateHostGuard.isPrivateOrLocalHost("2606:4700::1"),
        )
    }
}
