package com.offerpk.musicdownloader.podcast

import android.content.SharedPreferences
import com.offerpk.musicdownloader.data.BackupData
import com.offerpk.musicdownloader.data.BackupFormat
import com.offerpk.musicdownloader.data.BackupSettings
import com.offerpk.musicdownloader.download.SavedPodcast
import com.offerpk.musicdownloader.download.SavedPodcastStore
import com.offerpk.musicdownloader.playback.EqOutputRoute
import com.offerpk.musicdownloader.playback.VolumeBoostPolicy
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.59 slice A: per-show podcast prefs (speed / intro /
 * outro / gain). Policy, keying, store, outro finish and
 * backup-exclusion pins. Phone-only: never backup, never
 * Gemini, never a library section.
 */
class PodcastShowPrefsV459Test {

    private fun source(rel: String): String {
        val candidates = listOf(
            File("src/main/java/com/offerpk/musicdownloader/$rel"),
            File("app/src/main/java/com/offerpk/musicdownloader/$rel"),
        )
        return candidates.firstOrNull { it.exists() }?.readText()
            ?: error("missing source $rel")
    }

    @Test
    fun `keying subscription url wins else normalized show else null`() {
        assertEquals(
            "url:https://www.youtube.com/playlist?list=PLabcDEF",
            PodcastShowPrefPolicy.keyFor(
                " https://www.youtube.com/playlist?list=PLabcDEF/ ",
                "Some Show",
            ),
        )
        // Playlist ids are case-sensitive: never folded.
        assertFalse(
            PodcastShowPrefPolicy.keyFor(
                "https://x/PLabc", null,
            ) == PodcastShowPrefPolicy.keyFor(
                "https://x/plabc", null,
            ),
        )
        assertEquals(
            "show:ilm ki baatein",
            PodcastShowPrefPolicy.keyFor(
                "", "  Ilm   Ki\tBaatein ",
            ),
        )
        assertEquals(
            "show:ilm ki baatein",
            PodcastShowPrefPolicy.keyFor(
                null, "\u2068Ilm Ki Baatein\u2069",
            ),
        )
        assertNull(PodcastShowPrefPolicy.keyFor(null, ""))
        assertNull(PodcastShowPrefPolicy.keyFor(" ", null))
        assertNull(
            PodcastShowPrefPolicy.keyFor(null, "Unknown artist"),
        )
    }

    @Test
    fun `sanitize reuses speeds and caps skip and gain`() {
        val clean = PodcastShowPrefPolicy.sanitize(
            PodcastShowPref(
                speed = 1.4f, introSec = 9_999,
                outroSec = -5, gainDb = 99f,
            ),
        )
        assertTrue(clean.speed in SavedPodcast.SPEEDS)
        assertEquals(1.5f, clean.speed)
        assertEquals(
            PodcastShowPrefPolicy.MAX_SKIP_SEC, clean.introSec,
        )
        assertEquals(0, clean.outroSec)
        assertEquals(VolumeBoostPolicy.MAX_DB, clean.gainDb)
        assertNull(
            PodcastShowPrefPolicy.sanitize(
                PodcastShowPref(speed = Float.NaN),
            ).speed,
        )
        assertEquals(
            VolumeBoostPolicy.PRESETS,
            PodcastShowPrefPolicy.GAIN_CHOICES,
        )
    }

    @Test
    fun `effective speed per-show wins else global fallback`() {
        assertEquals(
            2f,
            PodcastShowPrefPolicy.effectiveSpeed(
                PodcastShowPref(speed = 2f), 1.25f,
            ),
        )
        assertEquals(
            1.25f,
            PodcastShowPrefPolicy.effectiveSpeed(
                PodcastShowPref(), 1.25f,
            ),
        )
        assertEquals(
            1.25f,
            PodcastShowPrefPolicy.effectiveSpeed(null, 1.3f),
        )
        assertEquals(
            1f,
            PodcastShowPrefPolicy.effectiveSpeed(null, Float.NaN),
        )
    }

    @Test
    fun `skip range intro and duration-relative outro`() {
        val pref = PodcastShowPref(introSec = 30, outroSec = 45)
        val range = PodcastShowPrefPolicy.skipRange(
            pref, 3_600_000L,
        )
        assertEquals(30_000L, range.startMs)
        assertEquals(3_600_000L - 45_000L, range.endMs)
        // Same choice, shorter episode: outro follows length.
        assertEquals(
            600_000L - 45_000L,
            PodcastShowPrefPolicy.skipRange(pref, 600_000L).endMs,
        )
        // Unknown duration: intro kept, outro dropped.
        val unknown = PodcastShowPrefPolicy.skipRange(pref, 0L)
        assertEquals(30_000L, unknown.startMs)
        assertNull(unknown.endMs)
        // Short episode swallowed by intro+outro degrades safe.
        val short = PodcastShowPrefPolicy.skipRange(
            PodcastShowPref(introSec = 60, outroSec = 60),
            90_000L,
        )
        assertTrue(
            short.endMs == null ||
                (short.endMs!! - (short.startMs ?: 0L)) >= 1_000L,
        )
        assertFalse(
            PodcastShowPrefPolicy.skipRange(null, 600_000L).isSet,
        )
    }

    @Test
    fun `resume inside wins over intro entry at zero skips`() {
        val pref = PodcastShowPref(introSec = 30)
        assertEquals(
            30_000L,
            PodcastShowPrefPolicy.entryPosition(
                pref, 0L, 3_600_000L,
            ),
        )
        assertEquals(
            900_000L,
            PodcastShowPrefPolicy.entryPosition(
                pref, 900_000L, 3_600_000L,
            ),
        )
    }

    @Test
    fun `outro reached only at duration-relative end`() {
        val pref = PodcastShowPref(outroSec = 60)
        assertFalse(
            PodcastShowPrefPolicy.outroReached(
                pref, 3_539_999L, 3_600_000L,
            ),
        )
        assertTrue(
            PodcastShowPrefPolicy.outroReached(
                pref, 3_540_000L, 3_600_000L,
            ),
        )
        assertFalse(
            PodcastShowPrefPolicy.outroReached(
                pref, 3_600_000L, 0L,
            ),
        )
        assertFalse(
            PodcastShowPrefPolicy.outroReached(
                null, 3_600_000L, 3_600_000L,
            ),
        )
    }

    @Test
    fun `gain route capped and zero is exactly one`() {
        assertEquals(
            1f,
            PodcastShowPrefPolicy.gainLinear(
                null, EqOutputRoute.WIRED,
            ),
            0.0001f,
        )
        val speaker = PodcastShowPrefPolicy.gainLinear(
            PodcastShowPref(gainDb = 9f),
            EqOutputRoute.SPEAKER,
        )
        val wired = PodcastShowPrefPolicy.gainLinear(
            PodcastShowPref(gainDb = 9f),
            EqOutputRoute.WIRED,
        )
        // Speaker cap (6 dB) below wired; combined unmeasured
        // cap also binds, so neither exceeds +6 dB linear.
        assertTrue(speaker <= wired)
        assertTrue(
            wired <= VolumeBoostPolicy.linear(6.0) + 0.0001f,
        )
        assertTrue(wired > 1f)
    }

    @Test
    fun `store round trip default removes unknown show stores nothing`() {
        val prefs = FakePrefs()
        val store = PodcastShowPrefsStore(prefs)
        val pref = PodcastShowPref(
            speed = 1.5f, introSec = 30,
            outroSec = 45, gainDb = 3f,
        )
        assertTrue(
            store.write("https://x/playlist?list=PL1", "Show", pref),
        )
        assertEquals(
            pref, store.read("https://x/playlist?list=PL1", "Other"),
        )
        // Show-name key is separate from the URL key.
        assertNull(store.read(null, "Show"))
        assertTrue(store.write(null, "  My   Show ", pref))
        assertEquals(pref, store.read("", "my show"))
        // Back to defaults: entry removed, no husk.
        assertTrue(
            store.write(
                "https://x/playlist?list=PL1", "Show",
                PodcastShowPref(),
            ),
        )
        assertNull(
            store.read("https://x/playlist?list=PL1", "Show"),
        )
        // No known show: nothing stored.
        assertFalse(store.write(null, "", pref))
        assertFalse(store.write(null, "Unknown artist", pref))
        // Storage keys are hashed: no show name / URL readable.
        assertTrue(
            prefs.map.keys.none {
                it.contains("My") || it.contains("playlist")
            },
        )
    }

    @Test
    fun `codec tolerant of corrupt values`() {
        assertNull(PodcastShowPrefCodec.decode(null))
        assertNull(PodcastShowPrefCodec.decode("junk"))
        val decoded = PodcastShowPrefCodec.decode("9|9999|-1|99")
        assertEquals(2f, decoded?.speed)
        assertEquals(
            PodcastShowPrefPolicy.MAX_SKIP_SEC,
            decoded?.introSec,
        )
        assertEquals(0, decoded?.outroSec)
        assertEquals(
            VolumeBoostPolicy.MAX_DB, decoded?.gainDb,
        )
    }

    @Test
    fun `saved slot write never promotes per-show speed to global`() {
        val prefs = FakePrefs()
        prefs.edit().putFloat(SavedPodcastStore.KEY_SPEED, 1.25f)
            .apply()
        SavedPodcastStore.write(
            prefs,
            SavedPodcast(
                url = "https://www.youtube.com/watch?v=abcDEF123_-",
                title = "Ep", positionMs = 60_000L,
                durationMs = 600_000L, speed = 2f,
            ),
        )
        // Global speed untouched; resume reads the global.
        assertEquals(
            1.25f,
            prefs.getFloat(SavedPodcastStore.KEY_SPEED, 1f),
        )
        assertEquals(1.25f, SavedPodcastStore.read(prefs)?.speed)
    }

    @Test
    fun `backup export never carries show prefs`() {
        val store = PodcastShowPrefsStore(FakePrefs())
        store.write(
            "https://x/playlist?list=PLKHUFIA459", "KHUFIA-SHOW-459",
            PodcastShowPref(speed = 2f, introSec = 30),
        )
        val json = BackupFormat.toJson(
            BackupData(
                version = BackupFormat.VERSION,
                exportedAt = 1_700_000_000_000L,
                songs = emptyList(),
                libraries = emptyList(),
                settings = BackupSettings(
                    aiDailySongsEnabled = true,
                ),
            ),
        )
        assertFalse(json.contains("KHUFIA-SHOW-459"))
        assertFalse(json.contains("PLKHUFIA459"))
        assertFalse(
            json.contains("podcast_show_prefs", ignoreCase = true),
        )
        assertFalse(
            json.contains("showPref", ignoreCase = true),
        )
        val fieldNames = BackupData::class.java
            .declaredFields.map { it.name.lowercase() }
        assertTrue(
            fieldNames.none {
                it.contains("showpref") ||
                    it.contains("podcastshow")
            },
        )
    }

    @Test
    fun `service podcast branch outro finish and leak guard pins`() {
        val svc = source("playback/PlaybackService.kt")
        // Podcast skip range + gain + speed branches.
        assertTrue(svc.contains("podcastShowPrefForItem"))
        assertTrue(svc.contains("PodcastShowPrefPolicy.skipRange"))
        assertTrue(svc.contains("PodcastShowPrefPolicy.gainLinear"))
        assertTrue(svc.contains("podcastShowPrefForItem(item)?.speed"))
        // Outro finish: played + resume clear + pause.
        assertTrue(svc.contains("finishPodcastAtOutro"))
        assertTrue(svc.contains("setEpisodePlayed"))
        assertTrue(
            svc.contains(
                "finishPodcastAtOutro(player.currentMediaItem)",
            ),
        )
        // Saves cannot resurrect an outro finish.
        assertTrue(svc.contains("podcastOutroReached"))
        // Library speed path still owns library transitions.
        assertTrue(svc.contains("applyCategorySettings(songId)"))
    }

    @Test
    fun `ui card chip and dekho per-show pins`() {
        val screen = source("ui/PodcastScreen.kt")
        assertTrue(screen.contains("v459a_show_prefs_title"))
        assertTrue(screen.contains("PodcastShowPrefsStore"))
        assertTrue(screen.contains("playingShowKey"))
        // Dekho same per-show speed as Suno.
        assertTrue(
            screen.contains(
                "Dekho starts at the same per-show speed",
            ),
        )
        // Outro save guard on screen paths.
        assertTrue(screen.contains("outroReached"))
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
            override fun clear(): SharedPreferences.Editor =
                apply { clearAll = true }
            override fun commit(): Boolean {
                applyChanges()
                return true
            }
            override fun apply() = applyChanges()

            private fun applyChanges() {
                if (clearAll) map.clear()
                removals.forEach { map.remove(it) }
                map.putAll(pending)
            }
        }
    }
}
