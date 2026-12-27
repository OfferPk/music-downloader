package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiCategoryProfile
import com.offerpk.musicdownloader.ai.AiGeminiIdeasPolicy
import com.offerpk.musicdownloader.ai.AiIndexEntry
import com.offerpk.musicdownloader.ai.AiIndexPolicy
import com.offerpk.musicdownloader.ai.AiSongsPolicy
import com.offerpk.musicdownloader.ai.PodcastAiPolicy
import com.offerpk.musicdownloader.ai.PodcastFeedback
import com.offerpk.musicdownloader.ai.PodcastFeedbackAction
import com.offerpk.musicdownloader.data.BackupSettings
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.countSettingsChanges
import com.offerpk.musicdownloader.data.effectiveBackupSettings
import com.offerpk.musicdownloader.download.CookieStore
import com.offerpk.musicdownloader.download.DownloadQueueGuard
import com.offerpk.musicdownloader.playback.PlayIntentPolicy
import com.offerpk.musicdownloader.search.SavedSearch
import com.offerpk.musicdownloader.search.SavedSearchKind
import com.offerpk.musicdownloader.search.SavedSearchPlanner
import com.offerpk.musicdownloader.search.SearchResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v4.12 asal gaps. */
class AsalGapsV412Test {

    @Test fun duplicateCheckPublishGuard() {
        assertTrue(
            DownloadQueueGuard.duplicateCheckMayPublish(
                false, 3, 3,
            ),
        )
        assertFalse(
            DownloadQueueGuard.duplicateCheckMayPublish(
                true, 3, 3,
            ),
        )
        assertFalse(
            DownloadQueueGuard.duplicateCheckMayPublish(
                false, 3, 4,
            ),
        )
        assertFalse(
            DownloadQueueGuard.queuedPlaceholderMayPublish(true),
        )
        assertTrue(
            DownloadQueueGuard.queuedPlaceholderMayPublish(false),
        )
    }

    @Test fun cookieLeaseAgeBounded() {
        assertTrue(CookieStore.LEASE_MAX_AGE_MS <= 30L * 60 * 1000)
    }

    @Test fun backupUnionEffectivePreviewTruth() {
        fun saved(id: String, query: String) = SavedSearch(
            id = id, name = query, query = query,
            category = ContentCategory.SONGS,
            kind = SavedSearchKind.SEARCH, createdAtMs = 1L,
        )
        val current = BackupSettings(
            savedSearches = SavedSearchPlanner.encode(
                listOf(saved("a", "dil"), saved("b", "ishq")),
            ),
        )
        val older = BackupSettings(
            savedSearches = SavedSearchPlanner.encode(
                listOf(saved("old", "dil")),
            ),
        )
        val effective = effectiveBackupSettings(current, older)
        // Union equals current: preview counts no change.
        assertEquals(
            0, countSettingsChanges(effective, current),
        )
        val adding = BackupSettings(
            savedSearches = SavedSearchPlanner.encode(
                listOf(saved("c", "sufi")),
            ),
        )
        val merged = SavedSearchPlanner.decode(
            effectiveBackupSettings(current, adding)
                .savedSearches,
        )
        assertEquals(
            listOf("dil", "ishq", "sufi"),
            merged.map { it.query },
        )
    }

    private fun result(
        id: String,
        title: String,
        artist: String,
        duration: Long = 240L,
    ) = SearchResult(id, title, artist, duration, null)

    @Test fun dislikedArtistTitleEvidenceBlocked() {
        val profile = AiCategoryProfile(
            category = ContentCategory.SONGS,
            weight = 1.0,
            artists = listOf("Atif Aslam" to 10.0),
            genres = emptyList(),
            dislikedArtists = setOf("Blocked Singer"),
        )
        val ranked = AiSongsPolicy.rankCandidates(
            listOf(
                result(
                    "aaaaaaaaaaa",
                    "Blocked Singer - Sad Song Atif Aslam",
                    "XYZ Music",
                ),
                result(
                    "bbbbbbbbbbb",
                    "Atif Aslam Sad Song",
                    "Atif Aslam",
                ),
            ),
            profile,
            excludedIds = emptySet(),
        )
        assertEquals(
            listOf("bbbbbbbbbbb"), ranked.map { it.videoId },
        )
    }

    @Test fun blankArtistNotBlockedByDisliked() {
        val profile = AiCategoryProfile(
            category = ContentCategory.SONGS,
            weight = 1.0,
            artists = listOf("Atif Aslam" to 10.0),
            genres = emptyList(),
            dislikedArtists = setOf("Blocked Singer"),
        )
        val ranked = AiSongsPolicy.rankCandidates(
            listOf(
                result(
                    "ccccccccccc",
                    "Atif Aslam - Dil Song",
                    "",
                ),
            ),
            profile,
            excludedIds = emptySet(),
        )
        assertEquals(1, ranked.size)
    }

    @Test fun mutedArtistTitleBlockedScoped() {
        val keys = setOf("SONGS|blocked singer")
        assertTrue(
            AiGeminiIdeasPolicy.isMutedInTitle(
                "Blocked Singer - New Song",
                ContentCategory.SONGS, keys,
            ),
        )
        assertFalse(
            AiGeminiIdeasPolicy.isMutedInTitle(
                "Blocked Singer - New Song",
                ContentCategory.NAAT, keys,
            ),
        )
        assertEquals(
            AiGeminiIdeasPolicy.GateBlock.MUTED_SOURCE,
            AiGeminiIdeasPolicy.gateBlock(
                "Blocked Singer - Sad Song",
                "XYZ Music", 240L, ContentCategory.SONGS,
                emptyList(), keys,
            ),
        )
    }

    @Test fun podcastSkipReuploadAndChannelPenalty() {
        val profile = PodcastAiPolicy.buildProfile(
            history = emptyList(),
            feedback = listOf(
                PodcastFeedback(
                    id = "old1",
                    title = "History Podcast Episode One",
                    channel = "Skipped Channel",
                    action = PodcastFeedbackAction.SKIP,
                    atMs = 1L,
                ),
            ),
            subscriptionTitles = emptyList(),
        )
        assertTrue(profile.dislikedChannels.isNotEmpty())
        assertEquals(1, profile.skippedEpisodes.size)
        val ranked = PodcastAiPolicy.rankCandidates(
            listOf(
                result(
                    "newupload01",
                    "History Podcast Episode One",
                    "Skipped Channel", 3600L,
                ),
                result(
                    "freshchan01",
                    "History Podcast Episode Two",
                    "Skipped Channel", 3600L,
                ),
                result(
                    "unknownch01",
                    "History Podcast Episode Three",
                    "Unknown Channel", 3600L,
                ),
            ),
            profile,
            excludedIds = emptySet(),
        )
        assertFalse(ranked.any { it.videoId == "newupload01" })
        assertEquals("unknownch01", ranked.first().videoId)
    }

    @Test fun indexMatchIdentity() {
        val entry = AiIndexEntry(
            name = "Pasoori",
            artist = "Ali Sethi",
            source = "Pasoori Ali Sethi",
            category = ContentCategory.SONGS,
            score = 90,
            date = "2026-12-27",
        )
        assertTrue(
            AiIndexPolicy.matchesEntry(
                entry, "Pasoori - Ali Sethi", "Coke Studio",
            ),
        )
        assertFalse(
            AiIndexPolicy.matchesEntry(
                entry, "Totally Other Song", "Ali Sethi",
            ),
        )
        assertFalse(
            AiIndexPolicy.matchesEntry(
                entry, "Pasoori Cover", "Random Singer",
            ),
        )
    }

    @Test fun bufferingShowsPause() {
        assertTrue(PlayIntentPolicy.showsPause(true, 2))
        assertTrue(PlayIntentPolicy.showsPause(true, 3))
        assertFalse(PlayIntentPolicy.showsPause(true, 4))
        assertFalse(PlayIntentPolicy.showsPause(false, 3))
        assertFalse(PlayIntentPolicy.showsPause(true, 1))
    }
}
