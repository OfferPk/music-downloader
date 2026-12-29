package com.offerpk.musicdownloader.ui

import com.offerpk.musicdownloader.data.SettingsResetGroup
import com.offerpk.musicdownloader.data.SettingsResetPolicy
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.37 slice C: settings group reset + undo (allow-list
 * only, snapshot absence preserved, outside keys
 * byte-identical), EQ/bass TalkBack 0.5dB quantised step,
 * settings-search doors (auto-start share, sleep dim,
 * lyrics TalkBack/size) and Roman-Urdu Batch F spot checks.
 * Pure logic only — Compose wiring sits over these rules.
 */
class AsalGapsV437UiTest {

    // ---- Core: settings group reset + undo ----

    private fun fullPrefs(): Map<String, Any?> = mapOf(
        // Allow-listed, one or more per group.
        "wifi_only" to true,
        "max_concurrent" to 3,
        "download_quality" to "mp3_128",
        "ai_daily_songs_enabled" to false,
        "ai_daily_wifi_only" to false,
        "podcast_language_v1" to "urdu",
        "lyrics_font_size_sp" to 24,
        "theme_studio_v1" to "v1|DARK|0",
        "eq_enabled" to true,
        "music_speed_naat" to 1.25f,
        "playback_smart_shuffle_seed" to 42L,
        // Never touched: user data, identity, ledgers.
        "app_language" to "urdu",
        "pending_downloads" to "pending-raw",
        "held_downloads" to "held-raw",
        "failed_downloads" to "failed-raw",
        "queue_history_v1" to "history-raw",
        "radio_favourites_v1" to "favourites-raw",
        "car_device_address" to "AA:BB:CC",
        "auto_backup_folder_uri" to "content://folder",
        "auto_backup_frequency" to "DAILY",
        "ds_usage_day_bytes" to 123_456L,
        "gemini_rate_limited_until_ms" to 999L,
    )

    @Test
    fun resetRemovesOnlyAllowListedKeysOfTheGroup() {
        val prefs = fullPrefs()
        for (group in SettingsResetGroup.entries) {
            val after = SettingsResetPolicy.resetMap(prefs, group)
            val groupKeys = SettingsResetPolicy.keysFor(group)
            // Every group key is gone, nothing else moved.
            assertTrue(after.keys.none { it in groupKeys })
            assertEquals(
                prefs - groupKeys.toSet(),
                after,
            )
        }
    }

    @Test
    fun resetThenUndoRestoresExactMap() {
        val prefs = fullPrefs()
        for (group in SettingsResetGroup.entries) {
            val snapshot =
                SettingsResetPolicy.snapshot(prefs, group)
            val afterReset =
                SettingsResetPolicy.resetMap(prefs, group)
            val afterUndo = SettingsResetPolicy.restoreMap(
                afterReset, snapshot, group,
            )
            assertEquals(
                "reset+undo must be exact for $group",
                prefs, afterUndo,
            )
        }
    }

    @Test
    fun absentKeysStayAbsentAfterResetAndUndo() {
        // Only one group key present; the rest were never
        // stored, so undo must not materialise defaults.
        val prefs = mapOf<String, Any?>(
            "ai_daily_songs_enabled" to false,
            "pending_downloads" to "pending-raw",
        )
        val group = SettingsResetGroup.AI
        val snapshot = SettingsResetPolicy.snapshot(prefs, group)
        assertEquals(
            mapOf<String, Any?>(
                "ai_daily_songs_enabled" to false,
            ),
            snapshot,
        )
        val afterUndo = SettingsResetPolicy.restoreMap(
            SettingsResetPolicy.resetMap(prefs, group),
            snapshot, group,
        )
        assertEquals(prefs, afterUndo)
        assertFalse("ai_daily_wifi_only" in afterUndo)
    }

    @Test
    fun undoRemovesKeysMaterialisedAfterReset() {
        val prefs = fullPrefs()
        val group = SettingsResetGroup.DOWNLOADS_NETWORK
        val snapshot = SettingsResetPolicy.snapshot(prefs, group)
        // A refresh call materialised a default between
        // reset and undo; undo still restores absence for
        // keys that were absent, and the snapshot value for
        // keys that were present.
        val materialised = SettingsResetPolicy
            .resetMap(prefs, group) +
            ("auto_retry" to false)
        val afterUndo = SettingsResetPolicy.restoreMap(
            materialised, snapshot, group,
        )
        assertEquals(prefs, afterUndo)
        assertFalse("auto_retry" in afterUndo)
    }

    @Test
    fun outsideKeysByteIdenticalAfterResetAndUndo() {
        val prefs = fullPrefs()
        for (group in SettingsResetGroup.entries) {
            val snapshot =
                SettingsResetPolicy.snapshot(prefs, group)
            val afterUndo = SettingsResetPolicy.restoreMap(
                SettingsResetPolicy.resetMap(prefs, group),
                snapshot, group,
            )
            for (key in SettingsResetPolicy.neverKeys) {
                assertEquals(
                    "$key must survive $group reset+undo",
                    prefs[key], afterUndo[key],
                )
            }
        }
    }

    @Test
    fun allowListsAreDisjointAndNeverTouchNeverKeys() {
        val seen = mutableSetOf<String>()
        for (group in SettingsResetGroup.entries) {
            val keys = SettingsResetPolicy.keysFor(group)
            assertEquals(
                "duplicate key inside $group",
                keys.size, keys.toSet().size,
            )
            assertTrue(
                "key in two groups: $group",
                seen.intersect(keys.toSet()).isEmpty(),
            )
            seen += keys
        }
        assertTrue(
            seen.intersect(SettingsResetPolicy.neverKeys)
                .isEmpty(),
        )
        // The hard exclusions, named one by one.
        for (key in listOf(
            "app_language", "pending_downloads",
            "held_downloads", "failed_downloads",
            "queue_history_v1", "radio_favourites_v1",
            "car_device_address", "auto_backup_folder_uri",
            "auto_backup_frequency", "ds_usage_day_bytes",
            "ds_usage_month_bytes",
            "gemini_rate_limited_until_ms",
        )) {
            assertFalse(key in seen)
        }
    }

    @Test
    fun honestDefaultsAreInTheAllowLists() {
        // Confirm text promises: Wi-Fi-only returns OFF and
        // AI daily returns ON, so both keys must reset.
        assertTrue(
            "wifi_only" in SettingsResetPolicy.keysFor(
                SettingsResetGroup.DOWNLOADS_NETWORK,
            ),
        )
        assertTrue(
            "ai_daily_songs_enabled" in
                SettingsResetPolicy.keysFor(
                    SettingsResetGroup.AI,
                ),
        )
        // Per-section speed stays per-section.
        val playback = SettingsResetPolicy.keysFor(
            SettingsResetGroup.PLAYBACK,
        )
        for (key in listOf(
            "music_speed_songs", "music_speed_naat",
            "music_speed_qawwali",
        )) {
            assertTrue(key in playback)
        }
    }

    // ---- Enh4: EQ/bass TalkBack 0.5dB step ----

    @Test
    fun eqTalkBackStepIsHalfDecibel() {
        // Band range -1500..1500 (hundredths of a dB).
        assertEquals(
            50f,
            EqTalkBackPolicy.quantisedStep(
                1400f, 0f, -1500f, 1500f,
            ),
            0f,
        )
        assertEquals(
            -50f,
            EqTalkBackPolicy.quantisedStep(
                -1400f, 0f, -1500f, 1500f,
            ),
            0f,
        )
        // Bass range 0..1000.
        assertEquals(
            250f,
            EqTalkBackPolicy.quantisedStep(
                900f, 200f, 0f, 1000f,
            ),
            0f,
        )
        // No move requested, no move made.
        assertEquals(
            200f,
            EqTalkBackPolicy.quantisedStep(
                200f, 200f, 0f, 1000f,
            ),
            0f,
        )
    }

    @Test
    fun eqTalkBackHonoursEndsAndClamps() {
        assertEquals(
            1500f,
            EqTalkBackPolicy.quantisedStep(
                1500f, 0f, -1500f, 1500f,
            ),
            0f,
        )
        assertEquals(
            -1500f,
            EqTalkBackPolicy.quantisedStep(
                -9999f, 0f, -1500f, 1500f,
            ),
            0f,
        )
        assertEquals(
            0f,
            EqTalkBackPolicy.quantisedStep(
                0f, 400f, 0f, 1000f,
            ),
            0f,
        )
        // A step that would pass the end lands on it.
        assertEquals(
            1000f,
            EqTalkBackPolicy.quantisedStep(
                990f, 980f, 0f, 1000f,
            ),
            0f,
        )
    }

    // ---- Enh5: settings search doors ----

    private fun ids(query: String): List<String> =
        ToolsCatalog.search(query).map { it.id }

    @Test
    fun autoStartShareDoorHasExactAnchor() {
        assertTrue("auto_start_share" in ids("auto start share"))
        assertTrue("auto_start_share" in ids("share link"))
        assertTrue("auto_start_share" in ids("شیئر"))
        val entry = ToolsCatalog.entries
            .first { it.id == "auto_start_share" }
        assertEquals(
            ToolsDestination.DOWNLOAD_TAB, entry.destination,
        )
        assertEquals(
            DownloadAnchor.AUTO_START_SHARE,
            DownloadAnchors.forEntry(entry),
        )
    }

    @Test
    fun sleepDimAndLyricsDoorsAreFindable() {
        assertTrue("sleep_dim" in ids("sleep dim"))
        assertTrue("sleep_dim" in ids("مدھم"))
        assertTrue("sleep_dim" in ids("andhera"))
        assertTrue("lyrics_talkback" in ids("talkback lyrics"))
        assertTrue("lyrics_talkback" in ids("ٹاک بیک"))
        assertTrue("lyrics_size" in ids("lyrics size"))
        assertTrue("lyrics_size" in ids("سائز"))
        assertTrue("lyrics_size" in ids("bara bol"))
        for (id in listOf(
            "sleep_dim", "lyrics_talkback", "lyrics_size",
        )) {
            val entry = ToolsCatalog.entries
                .first { it.id == id }
            assertEquals(
                ToolsDestination.NOW_PLAYING_OR_LIBRARY,
                entry.destination,
            )
        }
    }

    // ---- Core: Roman-Urdu Batch F spot checks ----

    private fun urduStrings(): Map<String, String> {
        var dir: File? = File(".").absoluteFile
        repeat(10) {
            val base = dir ?: return@repeat
            for (candidate in listOf(
                File(base, "src/main/res/values-ur/strings.xml"),
                File(
                    base,
                    "app/src/main/res/values-ur/strings.xml",
                ),
            )) {
                if (candidate.isFile) {
                    val regex = Regex(
                        """<string\s+name="([^"]+)"[^>]*>(.*?)</string>""",
                        RegexOption.DOT_MATCHES_ALL,
                    )
                    return regex.findAll(candidate.readText())
                        .associate {
                            it.groupValues[1] to it.groupValues[2]
                        }
                }
            }
            dir = base.parentFile
        }
        error("values-ur strings.xml not found")
    }

    @Test
    fun batchFConvertedAndGenderFixed() {
        val ur = urduStrings()
        val urduScript = Regex("[\u0600-\u06FF]")
        // Converted clusters now carry Urdu script.
        for (key in listOf(
            "settings_session_restore_desc",
            "network_wifi_only", "data_saver_desc",
            "trim_title", "artwork_note", "transition_note",
            "loudness_note", "settings_smart_shuffle_desc",
            "audio_focus_note", "battery_guide_body",
            "ambient_note", "diagnostics_cache_health",
            "ai_downloads_title", "default100_title",
            "surround_8d_title", "shortcut_songs_long",
        )) {
            assertTrue(
                "$key must be Urdu script",
                urduScript.containsMatchIn(ur[key].orEmpty()),
            )
        }
        // First-person and gendered forms are gone.
        assertFalse(
            ur["fb_delete_video_title"].orEmpty()
                .contains("karoon"),
        )
        assertTrue(
            urduScript.containsMatchIn(
                ur["fb_delete_video_title"].orEmpty(),
            ),
        )
        assertEquals("سمجھ آ گئی", ur["battery_guide_dismiss"])
        // Placeholders survive conversion byte-identical.
        assertTrue(
            ur["diagnostics_cache_health"].orEmpty()
                .contains("%2\$s"),
        )
        assertTrue(
            ur["data_saver_budget_warning"].orEmpty()
                .contains("80%%"),
        )
    }
}
