package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.data.AppLanguage
import com.offerpk.musicdownloader.data.BackupCorruptException
import com.offerpk.musicdownloader.data.BackupData
import com.offerpk.musicdownloader.data.BackupErrorCode
import com.offerpk.musicdownloader.data.BackupException
import com.offerpk.musicdownloader.data.BackupFormat
import com.offerpk.musicdownloader.data.BackupSettings
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.data.backupErrorCodeOf
import com.offerpk.musicdownloader.data.countSettingsChanges
import com.offerpk.musicdownloader.data.countSettingsPresent
import com.offerpk.musicdownloader.podcast.CaptionSentence
import com.offerpk.musicdownloader.podcast.PodcastUrduStore
import com.offerpk.musicdownloader.podcast.PodcastUrduStorePolicy
import com.offerpk.musicdownloader.podcast.PodcastUrduWindowPolicy
import com.offerpk.musicdownloader.ui.LibraryBrowseDimension
import com.offerpk.musicdownloader.ui.LibraryBrowseLogic
import com.offerpk.musicdownloader.ui.LibrarySort
import java.io.File
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * v4.33 asal gaps (backup/podcast/genre worker):
 * podcast Urdu persistence, backup language/sort,
 * typed backup errors, genre grouping key.
 */
class AsalGapsV433BackupTest {

    private fun source(path: String): String {
        val candidates = listOf(
            File(path),
            File("app/$path"),
            File("../app/$path"),
        )
        return candidates.firstOrNull { it.exists() }?.readText()
            ?: error("missing source $path")
    }

    private fun mainSource(rel: String): String = source(
        "src/main/java/com/offerpk/musicdownloader/$rel",
    )

    private val sentences = listOf(
        CaptionSentence(0L, 2_000L, "Welcome to the show."),
        CaptionSentence(2_000L, 4_500L, "Today we talk about rain."),
        CaptionSentence(4_500L, 7_000L, "The fields are green again."),
        CaptionSentence(7_000L, 9_500L, "Thank you for listening."),
    )

    private val urdu = listOf(
        "پروگرام میں خوش آمدید۔",
        "آج ہم بارش کی بات کریں گے۔",
        "کھیت پھر سے ہرے ہو گئے ہیں۔",
        "سننے کا شکریہ۔",
    )

    private fun entry(
        videoId: String = "abc123XYZ_-",
        manual: Boolean = false,
        alreadyUrdu: Boolean = false,
        texts: List<String> = urdu,
        savedAtMs: Long = 1_700_000_000_000L,
    ) = PodcastUrduStorePolicy.entry(
        videoId = videoId,
        manual = manual,
        alreadyUrdu = alreadyUrdu,
        sentences = sentences,
        urdu = texts,
        savedAtMs = savedAtMs,
    )

    // 1: encode/decode round-trip keeps captions, Urdu,
    // manual flag and hash exactly.
    @Test
    fun podcastUrduStoreRoundTrip() {
        val original = entry(manual = true)
        val raw = PodcastUrduStorePolicy.encode(original)
        assertTrue(raw != null)
        val decoded = PodcastUrduStorePolicy.decode(
            raw,
            original.videoId,
        )
        assertEquals(original, decoded)
        // Creator-Urdu entry round-trips too.
        val creator = entry(manual = true, alreadyUrdu = true)
        assertEquals(
            creator,
            PodcastUrduStorePolicy.decode(
                PodcastUrduStorePolicy.encode(creator),
                creator.videoId,
            ),
        )
    }

    // 1b: poison never encodes; corrupt/tampered/wrong
    // episode never decodes — clean miss, no crash.
    @Test
    fun podcastUrduStoreRejectsPoisonAndCorrupt() {
        val english = listOf(
            "Welcome to the show.",
            "Today we talk about rain.",
            "The fields are green again.",
            "Thank you for listening.",
        )
        assertNull(
            PodcastUrduStorePolicy.encode(entry(texts = english)),
        )
        val raw = PodcastUrduStorePolicy.encode(entry())!!
        assertNull(PodcastUrduStorePolicy.decode("not json", "x"))
        assertNull(PodcastUrduStorePolicy.decode("", "x"))
        assertNull(PodcastUrduStorePolicy.decode(null, "x"))
        assertNull(
            PodcastUrduStorePolicy.decode(raw, "otherVideo1"),
        )
        // Tampered caption text breaks the content hash.
        val tampered = raw.replace("Welcome", "Goodbye")
        assertNotEquals(raw, tampered)
        assertNull(
            PodcastUrduStorePolicy.decode(tampered, entry().videoId),
        )
        // Oversize input is refused before parsing.
        val oversize = "x".repeat(
            PodcastUrduStorePolicy.MAX_FILE_BYTES + 1,
        )
        assertNull(
            PodcastUrduStorePolicy.decode(oversize, entry().videoId),
        )
    }

    // 1c: hash binds Urdu to its exact caption set.
    @Test
    fun captionHashChangesWithCaptions() {
        val base = PodcastUrduStorePolicy.captionHash(
            sentences,
            manual = false,
        )
        assertEquals(
            base,
            PodcastUrduStorePolicy.captionHash(
                sentences,
                manual = false,
            ),
        )
        assertNotEquals(
            base,
            PodcastUrduStorePolicy.captionHash(
                sentences,
                manual = true,
            ),
        )
        assertNotEquals(
            base,
            PodcastUrduStorePolicy.captionHash(
                sentences.mapIndexed { i, s ->
                    if (i == 0) s.copy(text = "Changed line.") else s
                },
                manual = false,
            ),
        )
        assertNotEquals(
            base,
            PodcastUrduStorePolicy.captionHash(
                sentences.mapIndexed { i, s ->
                    if (i == 1) s.copy(startMs = s.startMs + 1) else s
                },
                manual = false,
            ),
        )
        assertTrue(base.matches(Regex("[0-9a-f]{64}")))
    }

    // 1d: eviction is bounded (episodes + bytes), LRU,
    // keep-protected, and foreign files are never touched.
    @Test
    fun podcastUrduEvictionPolicy() {
        fun meta(name: String, modified: Long, size: Long = 100L) =
            PodcastUrduStorePolicy.StoredFileMeta(name, modified, size)
        val many = (1..25).map {
            meta("urdu-video$it.json", it.toLong())
        }
        val evict = PodcastUrduStorePolicy.filesToEvict(many, null)
        assertEquals(5, evict.size)
        // Oldest five go; newest twenty stay.
        assertEquals(
            (1..5).map { "urdu-video$it.json" }.toSet(),
            evict.toSet(),
        )
        // The just-saved episode is never evicted, even
        // when it is somehow the oldest file.
        val protected = PodcastUrduStorePolicy.filesToEvict(
            many,
            keepName = "urdu-video1.json",
        )
        assertFalse("urdu-video1.json" in protected)
        assertEquals(5, protected.size)
        // Byte cap evicts past the folder limit.
        val big = (1..10).map {
            meta(
                "urdu-big$it.json",
                it.toLong(),
                PodcastUrduStorePolicy.MAX_TOTAL_BYTES / 4,
            )
        }
        assertEquals(
            6,
            PodcastUrduStorePolicy.filesToEvict(big, null).size,
        )
        // Foreign files are invisible to eviction.
        val mixed = many + meta("library.db", 0L) +
            meta("urdu-notes.txt", 0L) + meta("other.json", 0L)
        val mixedEvict =
            PodcastUrduStorePolicy.filesToEvict(mixed, null)
        assertTrue(mixedEvict.all { it.startsWith("urdu-video") })
        assertFalse(PodcastUrduStorePolicy.isStoreFile("library.db"))
        assertTrue(
            PodcastUrduStorePolicy.isStoreFile("urdu-abc.json"),
        )
    }

    // 1e: file names can never escape the store folder.
    @Test
    fun podcastUrduFileNamesAreSafe() {
        assertEquals(
            "urdu-abc123XYZ_-.json",
            PodcastUrduStorePolicy.fileNameFor("abc123XYZ_-"),
        )
        val hostile = PodcastUrduStorePolicy.fileNameFor(
            "../../etc/passwd",
        )
        assertFalse(hostile.contains("/"))
        assertFalse(hostile.contains(".."))
        assertTrue(PodcastUrduStorePolicy.isStoreFile(hostile))
        // Freshness window.
        val now = 1_800_000_000_000L
        assertTrue(PodcastUrduStorePolicy.isFresh(now, now))
        assertFalse(
            PodcastUrduStorePolicy.isFresh(
                now - PodcastUrduStorePolicy.MAX_AGE_MS - 1,
                now,
            ),
        )
        assertFalse(PodcastUrduStorePolicy.isFresh(0L, now))
    }

    // 1f: progressive order — window around the clock
    // first, then forward; a seek
    // re-prioritises what remains. Always a permutation.
    @Test
    fun podcastUrduWindowOrder() {
        val order = PodcastUrduWindowPolicy.translationOrder(
            total = 100,
            center = 50,
        )
        assertEquals((0 until 100).toList(), order.sorted())
        assertEquals(
            (48 until 72).toList(),
            order.take(PodcastUrduWindowPolicy.WINDOW_SIZE),
        )
        // After the window, forward sentences come before
        // the part of the episode behind the window.
        assertEquals(72, order[PodcastUrduWindowPolicy.WINDOW_SIZE])
        assertEquals(99, order[PodcastUrduWindowPolicy.WINDOW_SIZE + 27])
        assertEquals(47, order[PodcastUrduWindowPolicy.WINDOW_SIZE + 28])
        // Start of episode: window from zero.
        assertEquals(
            (0 until PodcastUrduWindowPolicy.WINDOW_SIZE).toList(),
            PodcastUrduWindowPolicy.translationOrder(100, 0)
                .take(PodcastUrduWindowPolicy.WINDOW_SIZE),
        )
        // End of episode: full window, still includes center.
        val endWindow = PodcastUrduWindowPolicy.windowIndices(100, 99)
        assertEquals(
            PodcastUrduWindowPolicy.WINDOW_SIZE,
            endWindow.size,
        )
        assertTrue(99 in endWindow)
        // Short episode: everything, in order.
        assertEquals(
            listOf(0, 1, 2),
            PodcastUrduWindowPolicy.translationOrder(3, 1),
        )
        assertEquals(
            emptyList<Int>(),
            PodcastUrduWindowPolicy.translationOrder(0, 0),
        )
        // Seek re-prioritisation: forward from the new
        // position first, then backwards.
        assertEquals(
            listOf(50, 51, 90, 49, 10),
            PodcastUrduWindowPolicy.reorderRemaining(
                listOf(10, 49, 90, 51, 50),
                center = 50,
            ),
        )
    }

    // 1g: real files — save/load round-trip; a corrupt or
    // oversize file is a clean miss and the other episode
    // on disk is untouched.
    @Test
    fun podcastUrduStoreFilesSurviveCorruptNeighbour() {
        val dir = Files.createTempDirectory("urdu-store").toFile()
        try {
            val store = PodcastUrduStore(dir)
            val now = System.currentTimeMillis()
            val first = entry(videoId = "episodeOne1", savedAtMs = now)
            val second = entry(videoId = "episodeTwo2", savedAtMs = now)
            assertTrue(store.save(first))
            assertTrue(store.save(second))
            assertEquals(first, store.load("episodeOne1"))
            // Corrupt the first file by hand.
            File(
                dir,
                PodcastUrduStorePolicy.fileNameFor("episodeOne1"),
            ).writeText("{broken")
            assertNull(store.load("episodeOne1"))
            assertEquals(second, store.load("episodeTwo2"))
            // Oversize file: refused without reading it in.
            File(
                dir,
                PodcastUrduStorePolicy.fileNameFor("episodeOne1"),
            ).writeText(
                "x".repeat(
                    PodcastUrduStorePolicy.MAX_FILE_BYTES + 10,
                ),
            )
            assertNull(store.load("episodeOne1"))
            assertEquals(second, store.load("episodeTwo2"))
            // Poison is refused at save time too.
            assertFalse(
                store.save(
                    entry(
                        videoId = "episodeBad3",
                        texts = listOf("a", "b", "c", "d"),
                        savedAtMs = now,
                    ),
                ),
            )
            assertNull(store.load("episodeBad3"))
        } finally {
            dir.deleteRecursively()
        }
    }

    // 2: language + sort travel in backup and round-trip.
    @Test
    fun backupLanguageAndSortRoundTrip() {
        val data = BackupData(
            version = BackupFormat.VERSION,
            exportedAt = 1_700_000_000_000L,
            songs = emptyList(),
            libraries = emptyList(),
            settings = BackupSettings(
                appLanguage = AppLanguage.URDU.stored,
                librarySortName = LibrarySort.MOST_PLAYED.name,
            ),
        )
        val parsed = BackupFormat.parse(BackupFormat.toJson(data))
        assertEquals("urdu", parsed.settings?.appLanguage)
        assertEquals(
            "MOST_PLAYED",
            parsed.settings?.librarySortName,
        )
        // Every real language/sort value parses back.
        for (language in AppLanguage.entries) {
            val settings = BackupFormat.parseSettings(
                JSONObject().put("appLanguage", language.stored),
            )
            assertEquals(language.stored, settings.appLanguage)
        }
        for (sort in LibrarySort.entries) {
            val settings = BackupFormat.parseSettings(
                JSONObject().put("librarySortName", sort.name),
            )
            assertEquals(sort.name, settings.librarySortName)
        }
        // Export verifier would flag a lost field.
        assertEquals(
            "appSettings",
            com.offerpk.musicdownloader.data.BackupExportVerifier
                .mismatchSection(
                    data,
                    data.copy(
                        settings = BackupSettings(),
                    ),
                ),
        )
    }

    // 2b: absent or invalid language/sort = null, so the
    // phone's value is preserved; preview counts agree.
    @Test
    fun backupAbsentOrInvalidLanguageSortKeepsPhone() {
        // Old backup: fields absent entirely.
        val old = BackupFormat.parse(
            """{"version":2,"exportedAt":1,"songs":[],""" +
                """"libraries":[],"settings":{}}""",
        )
        assertNull(old.settings?.appLanguage)
        assertNull(old.settings?.librarySortName)
        // Hand-edited / future values drop to null.
        val invalid = BackupFormat.parseSettings(
            JSONObject()
                .put("appLanguage", "klingon")
                .put("librarySortName", "SIDEWAYS"),
        )
        assertNull(invalid.appLanguage)
        assertNull(invalid.librarySortName)
        // Absent fields never count as present or changing.
        val phone = BackupSettings(
            appLanguage = "urdu",
            librarySortName = "TITLE",
        )
        assertEquals(
            0,
            countSettingsChanges(BackupSettings(), phone),
        )
        assertEquals(2, countSettingsPresent(phone))
        assertEquals(
            2,
            countSettingsChanges(
                BackupSettings(
                    appLanguage = "english",
                    librarySortName = "ARTIST",
                ),
                phone,
            ),
        )
        // Absent fields are not written into the export.
        val json = BackupFormat.settingsToJson(BackupSettings())
        assertFalse(json.has("appLanguage"))
        assertFalse(json.has("librarySortName"))
    }

    // 3: typed backup errors — codes, not raw messages.
    @Test
    fun backupTypedErrorCodes() {
        fun codeOf(json: String): BackupErrorCode {
            try {
                BackupFormat.parse(json)
                fail("parse should have thrown")
            } catch (e: BackupException) {
                return e.code
            }
            error("unreachable")
        }
        assertEquals(
            BackupErrorCode.INVALID_FILE,
            codeOf("this is not json"),
        )
        assertEquals(
            BackupErrorCode.INVALID_FILE,
            codeOf("""{"version":0,"songs":[],"libraries":[]}"""),
        )
        assertEquals(
            BackupErrorCode.NEWER_VERSION,
            codeOf("""{"version":99,"songs":[],"libraries":[]}"""),
        )
        // Corrupt keeps its class and gains the code.
        assertEquals(
            BackupErrorCode.CORRUPT,
            backupErrorCodeOf(BackupCorruptException()),
        )
        assertTrue(BackupCorruptException() is BackupException)
        // Unknown failures map to GENERIC, never raw text.
        assertEquals(
            BackupErrorCode.GENERIC,
            backupErrorCodeOf(IllegalStateException("boom")),
        )
        assertEquals(
            BackupErrorCode.TOO_LARGE,
            backupErrorCodeOf(
                BackupException(
                    BackupErrorCode.TOO_LARGE,
                    "diagnostics only",
                ),
            ),
        )
        // UI mapping exists and shows no raw message.
        val section = mainSource("ui/NetworkBackupSection.kt")
        assertFalse(section.contains(".message ?:"))
        for (key in listOf(
            "backup_too_large",
            "backup_newer_version",
            "backup_invalid_file",
            "backup_corrupt_toast",
            "backup_verification_failed",
            "backup_failed_plain",
            "backup_export_too_large",
            "backup_export_failed_plain",
        )) {
            assertTrue(key, section.contains("R.string.$key"))
        }
    }

    private fun song(id: Long, genre: String?) = Song(
        id = id,
        videoId = "video$id",
        title = "Song $id",
        uploader = "Artist",
        durationSec = 180,
        filePath = "/tmp/$id.mp3",
        thumbnailPath = null,
        dateAdded = id,
        genre = genre,
    )

    // 4: genre separators and joined aliases share a key.
    @Test
    fun genreSeparatorsAndJoinedAliases() {
        val key = LibraryBrowseLogic::genreKey
        assertEquals("sufi rock", key("Sufi; Rock"))
        assertEquals("sufi rock", key("Sufi/Rock"))
        assertEquals("sufi rock", key("Sufi-Rock"))
        assertEquals("sufi rock", key("Sufi, Rock"))
        assertEquals("sufi rock", key("Sufi Rock"))
        assertEquals("sufi rock", key("SufiRock"))
        assertEquals("hip hop", key("Hip-Hop"))
        assertEquals("hip hop", key("HipHop"))
        assertEquals("r b", key("R&B"))
        assertEquals("r b", key("RnB"))
        assertEquals("rock n roll", key("Rock'n'Roll"))
        assertEquals("rock n roll", key("RockNRoll"))
        assertEquals("", key(null))
        assertEquals("", key("  "))
        // Ordinary genres are untouched by the alias map.
        assertEquals("qawwali", key("Qawwali"))
        assertEquals("naat", key("Naat"))
    }

    // 4b: ID3 numeric genre decodes for grouping/display;
    // stored genre and category never change.
    @Test
    fun genreId3NumericDecodeAndGrouping() {
        assertEquals(
            "Rock",
            LibraryBrowseLogic.genreDisplayLabel("17"),
        )
        assertEquals(
            "Rock",
            LibraryBrowseLogic.genreDisplayLabel("(17)"),
        )
        assertEquals(
            "Rock",
            LibraryBrowseLogic.genreDisplayLabel("(17)Rock"),
        )
        assertEquals(
            "Remix",
            LibraryBrowseLogic.genreDisplayLabel("(RX)"),
        )
        assertNull(LibraryBrowseLogic.genreDisplayLabel("Sufi"))
        assertNull(LibraryBrowseLogic.genreDisplayLabel("999"))
        assertEquals(
            LibraryBrowseLogic.genreKey("Rock"),
            LibraryBrowseLogic.genreKey("17"),
        )
        assertEquals(
            LibraryBrowseLogic.genreKey("Hip Hop"),
            LibraryBrowseLogic.genreKey("7"),
        )
        val songs = listOf(
            song(1, "17"),
            song(2, "Rock"),
            song(3, "(17)"),
            song(4, "SufiRock"),
            song(5, "Sufi; Rock"),
            song(6, null),
        )
        val groups = LibraryBrowseLogic.groups(
            songs,
            LibraryBrowseDimension.GENRE,
        )
        assertEquals(3, groups.size)
        val rock = groups.first { it.key == "rock" }
        assertEquals(3, rock.songCount)
        assertEquals("Rock", rock.label)
        val sufi = groups.first { it.key == "sufi rock" }
        assertEquals(2, sufi.songCount)
        assertTrue(groups.last().isUnknown)
        // Stored values are exactly as they were.
        assertEquals("17", songs[0].genre)
        assertEquals("SufiRock", songs[3].genre)
        assertTrue(songs.all { it.category == "SONGS" })
    }

    // Wiring guards: persistence only after verdict, disk
    // before network, snapshot carries language/sort.
    @Test
    fun v433WiringGuards() {
        val controller = mainSource(
            "podcast/PodcastUrduController.kt",
        )
        assertTrue(controller.contains("urduStore.load(id)"))
        assertTrue(controller.contains("persistUrdu(id"))
        assertTrue(
            controller.contains("PodcastUrduWindowPolicy"),
        )
        // Disk load is attempted before the caption fetch.
        assertTrue(
            controller.indexOf("urduStore.load(id)") <
                controller.indexOf("fetcher.fetch(id)"),
        )
        val backup = mainSource("data/BackupExport.kt")
        assertTrue(
            backup.contains("appLanguage = store.appLanguage.stored"),
        )
        assertTrue(
            backup.contains("librarySortName = store.librarySortName"),
        )
        assertTrue(backup.contains("BackupErrorCode.TOO_LARGE"))
        assertTrue(
            backup.contains("BackupErrorCode.VERIFICATION_FAILED"),
        )
        val restore = mainSource("data/BackupRestore.kt")
        assertTrue(restore.contains("\"appLanguage\" to"))
        assertTrue(restore.contains("\"librarySortName\" to"))
    }
}
