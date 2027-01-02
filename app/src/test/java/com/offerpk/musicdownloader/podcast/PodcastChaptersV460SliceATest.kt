package com.offerpk.musicdownloader.podcast

import android.content.SharedPreferences
import com.offerpk.musicdownloader.data.BackupData
import com.offerpk.musicdownloader.data.BackupFormat
import com.offerpk.musicdownloader.data.BackupLibrary
import com.offerpk.musicdownloader.data.BackupSettings
import com.offerpk.musicdownloader.data.BackupSong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * v4.60 slice A: podcast chapters + resume recap.
 * Feed chapters only — never invented; resume names
 * the chapter left in and the real remaining time;
 * cache phone-only, never backup, never Gemini.
 */
class PodcastChaptersV460SliceATest {

    private val feedJson = """
        [{"start_time": 0, "end_time": 95, "title": "Intro"},
         {"start_time": 95, "end_time": 1800, "title": "Main baat"},
         {"start_time": 1800, "end_time": 3600, "title": "Sawal jawab"}]
    """.trimIndent()

    private fun chapters() =
        PodcastChapterPolicy.parsePrintedChapters(
            feedJson, durationMs = 3_600_000L,
        )

    @Test
    fun `feed chapters parse in order with real ends`() {
        val list = chapters()
        assertEquals(3, list.size)
        assertEquals(
            listOf(0L, 95_000L, 1_800_000L),
            list.map { it.startMs },
        )
        assertEquals(
            listOf(95_000L, 1_800_000L, 3_600_000L),
            list.map { it.endMs },
        )
        assertEquals("Main baat", list[1].title)
    }

    @Test
    fun `no chapters from maker is honest empty`() {
        for (output in listOf(
            "null", "NA", "", "  ", "[]",
            "[{\"start_time\": 0, \"title\": \"Only\"}]",
            "not json at all",
            "[{\"title\": \"No start\"}," +
                "{\"title\": \"Also none\"}]",
        )) {
            assertTrue(
                "output=$output",
                PodcastChapterPolicy.parsePrintedChapters(
                    output, durationMs = 3_600_000L,
                ).isEmpty(),
            )
        }
    }

    @Test
    fun `sanitize sorts dedupes clamps and caps`() {
        val raw = listOf(
            PodcastChapter(600_000L, null, "  Teesra\n hissa "),
            PodcastChapter(0L, 999_999_999L, "Pehla"),
            PodcastChapter(0L, null, "Duplicate start"),
            PodcastChapter(-5_000L, null, "Negative"),
            PodcastChapter(3_600_000L, null, "At the end"),
            PodcastChapter(7_200_000L, null, "Past the end"),
            PodcastChapter(300_000L, null, "   "),
            PodcastChapter(
                300_000L, 250_000L, "x".repeat(300),
            ),
        )
        val clean = PodcastChapterPolicy.sanitize(
            raw, durationMs = 3_600_000L,
        )
        assertEquals(
            listOf(0L, 300_000L, 600_000L),
            clean.map { it.startMs },
        )
        assertEquals("Pehla", clean[0].title)
        // Feed end past the next chapter is not trusted;
        // the next start is the real end.
        assertEquals(300_000L, clean[0].endMs)
        // End before its own start falls back to next.
        assertEquals(600_000L, clean[1].endMs)
        assertTrue(
            clean[1].title.length <=
                PodcastChapterPolicy.MAX_TITLE_CHARS,
        )
        assertEquals("Teesra hissa", clean[2].title)
        assertEquals(3_600_000L, clean[2].endMs)
    }

    @Test
    fun `chapter cap holds on a bloated feed`() {
        val raw = (0 until 500).map { i ->
            PodcastChapter(i * 60_000L, null, "Chapter $i")
        }
        val clean = PodcastChapterPolicy.sanitize(
            raw, durationMs = 0L,
        )
        assertEquals(
            PodcastChapterPolicy.MAX_CHAPTERS, clean.size,
        )
        // Unknown duration: last end stays unknown,
        // never invented.
        assertNull(clean.last().endMs)
    }

    @Test
    fun `current and next chapter at boundaries`() {
        val list = chapters()
        assertEquals(
            "Intro",
            PodcastChapterPolicy.currentChapter(
                list, 0L,
            )?.title,
        )
        assertEquals(
            "Intro",
            PodcastChapterPolicy.currentChapter(
                list, 94_999L,
            )?.title,
        )
        assertEquals(
            "Main baat",
            PodcastChapterPolicy.currentChapter(
                list, 95_000L,
            )?.title,
        )
        assertEquals(
            "Sawal jawab",
            PodcastChapterPolicy.nextChapter(
                list, 95_000L,
            )?.title,
        )
        assertNull(
            PodcastChapterPolicy.nextChapter(
                list, 3_600_000L,
            ),
        )
        // Before a first chapter that starts late:
        // current is null, never the first chapter.
        val late = PodcastChapterPolicy.sanitize(
            listOf(
                PodcastChapter(60_000L, null, "Pehla"),
                PodcastChapter(600_000L, null, "Doosra"),
            ),
            durationMs = 3_600_000L,
        )
        assertNull(
            PodcastChapterPolicy.currentChapter(
                late, 30_000L,
            ),
        )
        assertEquals(
            "Pehla",
            PodcastChapterPolicy.nextChapter(
                late, 30_000L,
            )?.title,
        )
    }

    @Test
    fun `resume recap names chapter left in and baqi waqt`() {
        val recap = PodcastChapterPolicy.recap(
            chapters(),
            positionMs = 1_200_000L,
            durationMs = 3_600_000L,
        )
        assertEquals("Main baat", recap.chapter?.title)
        assertEquals(2, recap.chapterIndex)
        assertEquals(3, recap.chapterCount)
        assertEquals("Sawal jawab", recap.nextChapter?.title)
        assertEquals(600_000L, recap.remainingChapterMs)
        assertEquals(2_400_000L, recap.remainingEpisodeMs)
    }

    @Test
    fun `recap without chapters still gives remaining time`() {
        val recap = PodcastChapterPolicy.recap(
            emptyList(),
            positionMs = 600_000L,
            durationMs = 3_600_000L,
        )
        assertNull(recap.chapter)
        assertNull(recap.chapterIndex)
        assertEquals(0, recap.chapterCount)
        assertNull(recap.nextChapter)
        assertNull(recap.remainingChapterMs)
        assertEquals(3_000_000L, recap.remainingEpisodeMs)
    }

    @Test
    fun `recap unknown duration and past end stay sach`() {
        val unknown = PodcastChapterPolicy.recap(
            chapters(),
            positionMs = 1_200_000L,
            durationMs = 0L,
        )
        assertEquals("Main baat", unknown.chapter?.title)
        assertNull(unknown.remainingEpisodeMs)
        assertEquals(600_000L, unknown.remainingChapterMs)

        val pastEnd = PodcastChapterPolicy.recap(
            chapters(),
            positionMs = 9_999_999L,
            durationMs = 3_600_000L,
        )
        assertEquals(0L, pastEnd.remainingEpisodeMs)
        assertEquals(0L, pastEnd.remainingChapterMs)
    }

    @Test
    fun `recap before first chapter names next only`() {
        val late = PodcastChapterPolicy.sanitize(
            listOf(
                PodcastChapter(60_000L, null, "Pehla"),
                PodcastChapter(600_000L, null, "Doosra"),
            ),
            durationMs = 3_600_000L,
        )
        val recap = PodcastChapterPolicy.recap(
            late, positionMs = 30_000L,
            durationMs = 3_600_000L,
        )
        assertNull(recap.chapter)
        assertEquals("Pehla", recap.nextChapter?.title)
        assertEquals(3_570_000L, recap.remainingEpisodeMs)
    }

    @Test
    fun `chapter tap guard matches note tap guard`() {
        assertEquals(
            PodcastNoteTapAction.SEEK_ONLY,
            PodcastChapterPolicy.tapAction(
                "abcDEF123_-", "abcDEF123_-", true,
            ),
        )
        assertEquals(
            PodcastNoteTapAction.SEEK_AND_PLAY,
            PodcastChapterPolicy.tapAction(
                "abcDEF123_-", "abcDEF123_-", false,
            ),
        )
        assertEquals(
            PodcastNoteTapAction.PLAY_FROM_NOTE,
            PodcastChapterPolicy.tapAction(
                "abcDEF123_-", "xyzXYZ987_-", true,
            ),
        )
        assertEquals(
            PodcastNoteTapAction.UNAVAILABLE,
            PodcastChapterPolicy.tapAction(
                "bad id!", null, false,
            ),
        )
        // Double-tap on the same chapter is one tap;
        // a different chapter is never blocked.
        assertFalse(
            PodcastChapterPolicy.tapAllowed(
                "id:95000", 1_000L, "id:95000", 1_500L,
            ),
        )
        assertTrue(
            PodcastChapterPolicy.tapAllowed(
                "id:95000", 1_000L, "id:95000", 1_800L,
            ),
        )
        assertTrue(
            PodcastChapterPolicy.tapAllowed(
                "id:95000", 1_000L, "id:1800000", 1_100L,
            ),
        )
    }

    @Test
    fun `codec roundtrip and hostile decode`() {
        val cached = PodcastCachedChapters(
            chapters = chapters(),
            fetchedAtMs = 1_700_000_000_000L,
        )
        val decoded = PodcastChaptersCodec.decode(
            PodcastChaptersCodec.encode(cached),
            durationMs = 3_600_000L,
        )
        assertEquals(cached, decoded)

        // No-chapters record roundtrips as empty.
        val none = PodcastCachedChapters(
            emptyList(), 1_700_000_000_000L,
        )
        assertEquals(
            none,
            PodcastChaptersCodec.decode(
                PodcastChaptersCodec.encode(none),
                durationMs = 0L,
            ),
        )
        // Hostile saves yield nothing or only clean rows.
        assertNull(
            PodcastChaptersCodec.decode(null, 0L),
        )
        assertNull(
            PodcastChaptersCodec.decode("garbage", 0L),
        )
        val hostile = PodcastChaptersCodec.decode(
            "1000\n-5\t\tNegative\n" +
                "0\t\tPehla\n60000\t\tDoosra\n" +
                "99999999\t\tPast end\nbad\t\tBad",
            durationMs = 3_600_000L,
        )
        assertEquals(
            listOf("Pehla", "Doosra"),
            hostile?.chapters?.map { it.title },
        )
    }

    @Test
    fun `cache freshness windows and future stamp`() {
        val now = 1_700_000_000_000L
        val real = PodcastCachedChapters(chapters(), now)
        assertTrue(
            PodcastChapterPolicy.cacheFresh(real, now),
        )
        assertTrue(
            PodcastChapterPolicy.cacheFresh(
                real,
                now + PodcastChapterPolicy.FRESH_MS - 1,
            ),
        )
        assertFalse(
            PodcastChapterPolicy.cacheFresh(
                real, now + PodcastChapterPolicy.FRESH_MS,
            ),
        )
        val none = PodcastCachedChapters(emptyList(), now)
        assertTrue(
            PodcastChapterPolicy.cacheFresh(
                none,
                now +
                    PodcastChapterPolicy
                        .NO_CHAPTERS_FRESH_MS - 1,
            ),
        )
        assertFalse(
            PodcastChapterPolicy.cacheFresh(
                none,
                now +
                    PodcastChapterPolicy
                        .NO_CHAPTERS_FRESH_MS,
            ),
        )
        // Future stamp is never fresh forever.
        assertFalse(
            PodcastChapterPolicy.cacheFresh(
                PodcastCachedChapters(chapters(), now + 1),
                now,
            ),
        )
        assertFalse(
            PodcastChapterPolicy.cacheFresh(null, now),
        )
    }

    @Test
    fun `store keeps episodes apart and bounds cache`() {
        val prefs = FakePrefs()
        val store = PodcastChaptersStore(prefs)
        store.write(
            "abcDEF123_-", chapters(), 3_600_000L,
            nowMs = 1_000L,
        )
        store.write(
            "xyzXYZ987_-", emptyList(), 0L, nowMs = 2_000L,
        )
        assertEquals(
            3,
            store.read("abcDEF123_-", 3_600_000L)
                ?.chapters?.size,
        )
        assertEquals(
            0,
            store.read("xyzXYZ987_-", 0L)?.chapters?.size,
        )
        assertNull(store.read("bad id!", 0L))
        assertNull(
            store.write("bad id!", chapters(), 0L),
        )

        // Eviction names only oldest cache entries,
        // never the episode just written.
        val many = (0..PodcastChapterPolicy
            .MAX_CACHED_EPISODES).associate { i ->
            "video%06d".format(i) to i.toLong()
        }
        val evict = PodcastChapterPolicy.evictions(
            many, keepVideoId = "video000000",
        )
        assertEquals(1, evict.size)
        assertFalse(evict.contains("video000000"))
        assertEquals("video000001", evict.single())
    }

    @Test
    fun `backup export never carries chapters`() {
        val store = PodcastChaptersStore(FakePrefs())
        store.write(
            "abcDEF123_-",
            listOf(
                PodcastChapter(0L, null, "KHUFIA-BAB-460"),
                PodcastChapter(60_000L, null, "Doosra bab"),
            ),
            durationMs = 3_600_000L,
            nowMs = 1_000L,
        )
        val json = BackupFormat.toJson(
            BackupData(
                version = BackupFormat.VERSION,
                exportedAt = 1_700_000_000_000L,
                songs = listOf(
                    BackupSong(
                        videoId = "abc123",
                        title = "Song One",
                        uploader = "Artist",
                        isFavourite = true,
                        category = "SONGS",
                    ),
                ),
                libraries = listOf(
                    BackupLibrary(
                        "Favourites", listOf("abc123"),
                    ),
                ),
                settings = BackupSettings(
                    aiDailySongsEnabled = true,
                ),
            ),
        )
        assertFalse(json.contains("KHUFIA-BAB-460"))
        assertFalse(
            json.contains("podcast_chapters", true),
        )
        assertFalse(json.contains("podcastChapter", true))
        val fieldNames = BackupData::class.java
            .declaredFields.map { it.name.lowercase() }
        assertTrue(
            fieldNames.none { it.contains("chapter") },
        )
    }

    @Test
    fun `chapters never reach gemini or download paths`() {
        // Structural pin: the chapters file knows no AI,
        // backup or download-queue type, and its fetch
        // prints metadata only — no audio download.
        val source = listOf(
            File(
                "src/main/java/com/offerpk/" +
                    "musicdownloader/podcast/" +
                    "PodcastChapters.kt",
            ),
            File(
                "app/src/main/java/com/offerpk/" +
                    "musicdownloader/podcast/" +
                    "PodcastChapters.kt",
            ),
        ).firstOrNull { it.exists() }?.readText()
        assertTrue("source readable", source != null)
        val text = source!!
        for (forbidden in listOf(
            "Gemini", "BackupExport", "AutoBackup",
            "DownloadQueue", "SongRepository",
            "ListeningLedger",
        )) {
            // Mentions in the privacy header are the
            // promise itself; code references would be
            // imports or calls, which must not exist.
            assertFalse(
                forbidden,
                text.contains("import com.offerpk") &&
                    text.lineSequence().any { line ->
                        line.startsWith("import") &&
                            line.contains(forbidden)
                    },
            )
        }
        assertTrue(text.contains("--skip-download"))
        assertTrue(text.contains("%(chapters)j"))
        assertTrue(
            text.contains(
                "const val PREFS = \"podcast_chapters\"",
            ),
        )
    }

    @Test
    fun `en ur strings parity for chapters`() {
        fun names(path: String): Set<String> {
            val file = listOf(
                File(path), File("app/$path"),
            ).firstOrNull { it.exists() }
            assertTrue("readable $path", file != null)
            return Regex("name=\"(v460a_[^\"]+)\"")
                .findAll(file!!.readText())
                .map { it.groupValues[1] }
                .toSet()
        }
        val en = names("src/main/res/values/strings.xml")
        val ur = names("src/main/res/values-ur/strings.xml")
        assertTrue(en.isNotEmpty())
        assertEquals(en, ur)
    }

    /** Minimal in-memory SharedPreferences for the store. */
    private class FakePrefs : SharedPreferences {
        val map = mutableMapOf<String, Any?>()

        override fun getAll(): Map<String, *> = map.toMap()
        override fun getString(
            key: String, defValue: String?,
        ): String? = map[key] as? String ?: defValue
        override fun getStringSet(
            key: String, defValues: Set<String>?,
        ): Set<String>? = defValues
        override fun getInt(key: String, defValue: Int): Int =
            map[key] as? Int ?: defValue
        override fun getLong(
            key: String, defValue: Long,
        ): Long = map[key] as? Long ?: defValue
        override fun getFloat(
            key: String, defValue: Float,
        ): Float = map[key] as? Float ?: defValue
        override fun getBoolean(
            key: String, defValue: Boolean,
        ): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String): Boolean =
            map.containsKey(key)
        override fun edit(): SharedPreferences.Editor =
            FakeEditor()
        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences
                .OnSharedPreferenceChangeListener?,
        ) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences
                .OnSharedPreferenceChangeListener?,
        ) = Unit

        private inner class FakeEditor :
            SharedPreferences.Editor {
            private val pending =
                mutableMapOf<String, Any?>()
            private val removals = mutableSetOf<String>()
            private var clearAll = false

            override fun putString(
                key: String, value: String?,
            ): SharedPreferences.Editor =
                apply { pending[key] = value }
            override fun putStringSet(
                key: String, values: Set<String>?,
            ): SharedPreferences.Editor =
                apply { pending[key] = values }
            override fun putInt(
                key: String, value: Int,
            ): SharedPreferences.Editor =
                apply { pending[key] = value }
            override fun putLong(
                key: String, value: Long,
            ): SharedPreferences.Editor =
                apply { pending[key] = value }
            override fun putFloat(
                key: String, value: Float,
            ): SharedPreferences.Editor =
                apply { pending[key] = value }
            override fun putBoolean(
                key: String, value: Boolean,
            ): SharedPreferences.Editor =
                apply { pending[key] = value }
            override fun remove(
                key: String,
            ): SharedPreferences.Editor =
                apply { removals += key }
            override fun clear():
                SharedPreferences.Editor =
                apply { clearAll = true }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clearAll) map.clear()
                removals.forEach { map.remove(it) }
                map.putAll(pending)
            }
        }
    }
}
