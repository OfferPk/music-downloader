package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiGeminiIdeasPolicy
import com.offerpk.musicdownloader.ai.AiSongEntry
import com.offerpk.musicdownloader.ai.AiSongStatus
import com.offerpk.musicdownloader.ai.AiSongsPolicy
import com.offerpk.musicdownloader.data.BackupData
import com.offerpk.musicdownloader.data.BackupExportSnapshot
import com.offerpk.musicdownloader.data.BackupExportVerifier
import com.offerpk.musicdownloader.data.BackupFormat
import com.offerpk.musicdownloader.data.BackupLibrary
import com.offerpk.musicdownloader.data.BackupSong
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.download.CookiePlatform
import com.offerpk.musicdownloader.download.CookieStore
import com.offerpk.musicdownloader.download.DownloadIntegrity
import com.offerpk.musicdownloader.download.DownloadState
import com.offerpk.musicdownloader.download.downloadStateIsForTrack
import com.offerpk.musicdownloader.download.downloadStateShowsSpinnerFor
import com.offerpk.musicdownloader.download.youtubeVideoIdFromUrl
import com.offerpk.musicdownloader.playback.RadioBrowser
import com.offerpk.musicdownloader.playback.RadioCacheEntry
import com.offerpk.musicdownloader.playback.RadioStation
import com.offerpk.musicdownloader.podcast.PodcastUrduPolicy
import com.offerpk.musicdownloader.ui.RadioPlaybackPolicy
import com.offerpk.musicdownloader.update.UpdateLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v4.10 asal gaps: identity, backup, AI scope, queue, radio. */
class AsalGapsV410Test {

    // Core1: download state identity
    @Test fun spinnerOnlyOnExactTrack() {
        val downloading = DownloadState.Downloading(
            "Song", 50f, 10L, "", videoId = "abc123XYZ",
        )
        assertTrue(
            downloadStateShowsSpinnerFor(downloading, "abc123XYZ"),
        )
        assertFalse(
            downloadStateShowsSpinnerFor(downloading, "other1234"),
        )
        val fetching = DownloadState.FetchingInfo(
            "https://www.youtube.com/watch?v=abc123XYZ",
        )
        assertTrue(
            downloadStateShowsSpinnerFor(fetching, "abc123XYZ"),
        )
        assertFalse(
            downloadStateShowsSpinnerFor(fetching, "other1234"),
        )
    }

    @Test fun doneErrorOnlyForOwnTrack() {
        val done = DownloadState.Done("Song", videoId = "abc123XYZ")
        assertTrue(downloadStateIsForTrack(done, "abc123XYZ"))
        assertFalse(downloadStateIsForTrack(done, "other1234"))
        val error = DownloadState.Error("x", videoId = "abc123XYZ")
        assertFalse(downloadStateIsForTrack(error, "other1234"))
        // Unkeyed summary cannot be proven foreign: still shows.
        assertTrue(
            downloadStateIsForTrack(
                DownloadState.Done("Playlist summary"), "other1234",
            ),
        )
    }

    @Test fun videoIdFromUrls() {
        assertEquals(
            "abc123XYZ_-",
            youtubeVideoIdFromUrl(
                "https://www.youtube.com/watch?v=abc123XYZ_-&t=3",
            ),
        )
        assertEquals(
            "abc123XYZ",
            youtubeVideoIdFromUrl("https://youtu.be/abc123XYZ?si=x"),
        )
        assertEquals(
            "abc123XYZ",
            youtubeVideoIdFromUrl(
                "https://www.youtube.com/shorts/abc123XYZ",
            ),
        )
        assertNull(youtubeVideoIdFromUrl("https://example.com/x"))
        assertNull(youtubeVideoIdFromUrl(null))
    }

    // Core2: backup snapshot odd rows
    @Test fun backupDuplicateAndLongTitleRoundTrip() {
        val longTitle = "T".repeat(900)
        val data = BackupData(
            version = BackupFormat.VERSION,
            exportedAt = 1_700_000_000_000L,
            songs = listOf(
                BackupSong(
                    videoId = "dup1", title = longTitle,
                    uploader = "U".repeat(400),
                    isFavourite = false, category = "SONGS",
                    playCount = 3,
                ),
                BackupSong(
                    videoId = "dup1", title = "Rich row",
                    uploader = "Singer", isFavourite = true,
                    category = "SONGS", album = "Album",
                    genre = "Genre", durationSec = 200L,
                    playCount = 1,
                ),
                // Same id, other category: a different song.
                BackupSong(
                    videoId = "dup1", title = "Naat row",
                    uploader = "Singer", isFavourite = false,
                    category = "NAAT",
                ),
                BackupSong(
                    videoId = "odd1", title = "Odd",
                    uploader = "Singer", isFavourite = false,
                    category = "WHATEVER",
                ),
            ),
            libraries = listOf(
                BackupLibrary("Favourites", listOf("dup1", "dup1")),
                BackupLibrary(
                    "favourites", listOf("odd1"),
                    songKeys = listOf("SONGS:dup1", "junk"),
                ),
            ),
        )
        val clean = BackupExportSnapshot.sanitize(data)
        // v4.44: the WHATEVER row is dropped + counted,
        // never carried as legacy-absent.
        assertEquals(2, clean.songs.size)
        assertEquals(1, clean.droppedUnknownCategorySongs)
        val rich = clean.songs.first {
            it.videoId == "dup1" && it.category == "SONGS"
        }
        assertEquals("Rich row", rich.title)
        assertTrue(rich.isFavourite)
        assertEquals(3, rich.playCount)
        assertEquals(1, clean.libraries.size)
        assertEquals(
            listOf("dup1", "odd1"),
            clean.libraries.single().songVideoIds,
        )
        val parsed = BackupFormat.parse(BackupFormat.toJson(clean))
        assertNull(BackupExportVerifier.mismatchSection(clean, parsed))
        assertTrue(parsed.integrityVerified)
    }

    // Core3: AI excluded scope
    private fun entry(
        id: String,
        status: AiSongStatus,
        category: ContentCategory = ContentCategory.SONGS,
        addedAtMs: Long = 0L,
        removedReason: String = "",
    ) = AiSongEntry(
        videoId = id, title = id, artist = "A",
        category = category, day = "2026-12-27",
        status = status, addedAtMs = addedAtMs,
        removedReason = removedReason,
    )

    @Test fun excludedScopedByCategoryStatusCooldown() {
        val now = 100L * 24 * 60 * 60 * 1000
        val entries = listOf(
            entry("queued", AiSongStatus.QUEUED),
            entry("kept", AiSongStatus.DOWNLOADED),
            entry(
                "removed", AiSongStatus.REMOVED,
                removedReason = AiSongEntry.REASON_USER,
            ),
            entry(
                "cleanup", AiSongStatus.REMOVED,
                removedReason = AiSongEntry.REASON_CLEANUP,
            ),
            entry(
                "failed-old", AiSongStatus.FAILED,
                addedAtMs = now - AiSongsPolicy.FAILED_COOLDOWN_MS - 1,
            ),
            entry(
                "failed-new", AiSongStatus.FAILED,
                addedAtMs = now - 1000L,
            ),
            entry(
                "naat-one", AiSongStatus.DOWNLOADED,
                category = ContentCategory.NAAT,
            ),
        )
        val excluded = AiSongsPolicy.excludedIdsForCategory(
            entries, ContentCategory.SONGS, now,
        )
        assertEquals(
            setOf("queued", "kept", "removed", "failed-new"),
            excluded,
        )
    }

    // Core4: disliked artist threshold
    @Test fun oneDeleteNeverBansWholeArtist() {
        assertFalse(AiSongsPolicy.dislikedArtistBlocked(1, -20.0))
        assertFalse(AiSongsPolicy.dislikedArtistBlocked(2, 5.0))
        assertTrue(AiSongsPolicy.dislikedArtistBlocked(2, -1.0))
        assertTrue(AiSongsPolicy.dislikedArtistBlocked(3, 50.0))
    }

    // Core5: tombstone canonical fingerprint
    @Test fun tombstoneNoisePrefixAndDuration() {
        val stone = AiGeminiIdeasPolicy.tombstoneFor(
            "Dil Diyan Gallan", "Atif Aslam", 240L,
            ContentCategory.SONGS,
        )
        assertTrue(
            AiGeminiIdeasPolicy.isTombstoned(
                "Atif Aslam - Dil Diyan Gallan (Slowed + Reverb)",
                "Atif Aslam", 275L, listOf(stone),
                ContentCategory.SONGS,
            ),
        )
        assertTrue(
            AiGeminiIdeasPolicy.isTombstoned(
                "Dil Diyan Gallan Live Cover",
                "Atif Aslam", 240L, listOf(stone),
                ContentCategory.SONGS,
            ),
        )
        // Other category untouched; different song untouched.
        assertFalse(
            AiGeminiIdeasPolicy.isTombstoned(
                "Dil Diyan Gallan", "Atif Aslam", 240L,
                listOf(stone), ContentCategory.NAAT,
            ),
        )
        assertFalse(
            AiGeminiIdeasPolicy.isTombstoned(
                "Another Song", "Atif Aslam", 240L,
                listOf(stone), ContentCategory.SONGS,
            ),
        )
        // Far duration still not the same recording.
        assertFalse(
            AiGeminiIdeasPolicy.isTombstoned(
                "Dil Diyan Gallan", "Atif Aslam", 600L,
                listOf(stone), ContentCategory.SONGS,
            ),
        )
    }

    // Core7: queue retry classification
    @Test fun queueRetryByKind() {
        assertNull(
            DownloadIntegrity.queueRetryDelayMs(
                "failed", "ERROR: Postprocessing: ffmpeg failed", 1,
            ),
        )
        assertNull(
            DownloadIntegrity.queueRetryDelayMs(
                "failed", "Permission denied writing file", 1,
            ),
        )
        assertNull(
            DownloadIntegrity.queueRetryDelayMs(
                "failed",
                "Sign in to confirm you are not a bot", 1,
            ),
        )
        assertTrue(
            DownloadIntegrity.queueRetryDelayMs(
                "failed", "Connection reset by peer", 1,
            ) != null,
        )
        assertTrue(
            DownloadIntegrity.isRetryableError(
                "failed", "HTTP Error 403: Forbidden",
            ),
        )
    }

    @Test fun rateLimitHonoursRetryAfterOnce() {
        val delay = DownloadIntegrity.queueRetryDelayMs(
            "failed",
            "HTTP Error 429: Too Many Requests Retry-After: 60",
            1,
        )
        assertEquals(60_000L, delay)
        assertNull(
            DownloadIntegrity.queueRetryDelayMs(
                "failed", "HTTP Error 429: Too Many Requests", 2,
            ),
        )
    }

    // Core8: cookie allowlist + expiry
    @Test fun googleCookieNameAllowlist() {
        assertTrue(CookieStore.googleCookieNameAllowed("SID"))
        assertTrue(
            CookieStore.googleCookieNameAllowed("__Secure-3PSID"),
        )
        assertFalse(CookieStore.googleCookieNameAllowed("GMAIL_AT"))
        assertTrue(
            CookieStore.googleCookieNameAllowed("__Secure-1PAPISID"),
        )
        assertFalse(
            CookieStore.googleCookieNameAllowed("__Secure-ENID"),
        )
        val nowSec = 1_800_000_000L
        val text = listOf(
            "# Netscape HTTP Cookie File",
            ".google.com\tTRUE\t/\tTRUE\t${nowSec + 10000}\tSID\tsecret1",
            ".google.com\tTRUE\t/\tTRUE\t${nowSec + 10000}\tGMAIL_AT\tsecret2",
            ".youtube.com\tTRUE\t/\tTRUE\t${nowSec - 10000}\tVISITOR\tsecret3",
            ".youtube.com\tTRUE\t/\tTRUE\t${nowSec + 10000}\tVISITOR\tsecret4",
        ).joinToString("\n")
        val filtered = CookieStore.filterForPlatform(
            text, CookiePlatform.YOUTUBE, nowSec,
        )
        assertTrue("SID" in filtered)
        assertFalse("GMAIL_AT" in filtered)
        assertFalse("secret3" in filtered)
        assertTrue("secret4" in filtered)
    }

    // Core9: radio offset / partial freshness
    private fun station(uuid: String) = RadioStation(
        uuid = uuid, name = uuid, country = "Pakistan",
        tags = "", language = "urdu",
        streamUrl = "https://example.com/$uuid",
        favicon = null, bitrate = 64, codec = "MP3", votes = 1,
    )

    @Test fun radioTruncationOffsetFromKeptCount() {
        val entry = RadioCacheEntry(
            key = "k", savedAtMs = 1L,
            stations = (1..150).map { station("s$it") },
            hasMore = true, nextOffset = 150, pageStep = 30,
        )
        val kept = RadioBrowser.upsertCache(
            emptyList(), entry, maxStations = 60,
        ).single()
        assertEquals(60, kept.stations.size)
        assertEquals(60, kept.nextOffset)
        assertTrue(kept.hasMore)
    }

    @Test fun partialCacheNeverFresh() {
        val now = 1_800_000_000_000L
        assertTrue(RadioPlaybackPolicy.cacheIsFresh(now - 1000, now))
        assertFalse(
            RadioPlaybackPolicy.cacheIsFresh(
                now - 1000, now, partial = true,
            ),
        )
    }

    // Core10: manual Urdu verdict reused
    @Test fun manualUrduVerdictRelaxed() {
        // Mostly Urdu script without the specific letters
        // the strict translated-text guard demands.
        val texts = listOf(
            "یہ ایک اچھی بات ہے اور سب لوگ خوش ہیں",
            "آج کا دن بہت اچھا ہے اور موسم صاف ہے",
        )
        assertTrue(
            PodcastUrduPolicy.captionUsableForAttempt(
                alreadyUrdu = true, texts = texts, manual = true,
            ),
        )
        assertFalse(
            PodcastUrduPolicy.captionUsableForAttempt(
                alreadyUrdu = true,
                texts = listOf("This is plain English text"),
                manual = true,
            ),
        )
    }

    // Enh5: stale release verdicts
    @Test fun staleReleaseVerdicts() {
        fun bad(res: Int) =
            UpdateLogic.ApkVerdict.Bad(LocalizedMessage(res))
        assertTrue(
            UpdateLogic.verdictMeansStaleRelease(
                bad(R.string.err_update_checksum_mismatch),
            ),
        )
        assertTrue(
            UpdateLogic.verdictMeansStaleRelease(
                bad(R.string.err_update_size_mismatch),
            ),
        )
        assertFalse(
            UpdateLogic.verdictMeansStaleRelease(
                bad(R.string.err_update_signed_differently),
            ),
        )
        assertFalse(
            UpdateLogic.verdictMeansStaleRelease(
                UpdateLogic.ApkVerdict.Ok,
            ),
        )
    }
}
