package com.offerpk.musicdownloader.data

import android.content.Context
import android.content.SharedPreferences

/**
 * Settings group reset + undo (v4.37).
 *
 * Reset removes ONLY the allow-listed preference keys of one
 * group, so every getter falls back to its first-time default.
 * Nothing else in the preferences file is read for writing,
 * removed, or rewritten: the snapshot holds raw values of the
 * allow-listed keys only, and undo puts exactly those back —
 * a key that was absent before the reset is absent again after
 * undo, never materialised with a default.
 *
 * Decisions (documented, deliberate):
 * - App language is NEVER reset: a reset must not strand the
 *   user in a language they cannot read to find Undo.
 * - Pending / held / failed downloads, queue history, the
 *   playback session, radio favourites, the car device
 *   address/name and car auto-start identity, the auto-backup
 *   folder/frequency/keep, searches, smart playlists, goals
 *   and history are user data or identity, not preferences —
 *   never touched.
 * - The measured data-usage ledger is never reset: clearing
 *   it would quietly refill a spent mobile-data budget.
 * - The Gemini rate-limit backoff is never reset: clearing
 *   it would bypass a provider limit, not restore a default.
 * - Per-category playback speed and per-category EQ/loudness
 *   live in the Playback group, enumerated per section
 *   (Songs / Naat / Qawwali stay separate keys, as always).
 * - The Gemini key, AI taste and tombstone never live in this
 *   preferences file at all, so no group can reach them.
 * - The per-song listening ledger (v4.55) likewise lives
 *   outside this file (noBackupFilesDir): a settings group
 *   reset never clears listening history; only the AI
 *   learning reset forgets it, with the rest of taste.
 *
 * The pure policy below works on plain maps (no Android
 * types) so every rule is unit-tested; [SettingsResetStore]
 * is the thin SharedPreferences shell around it. Kept in its
 * own file so SettingsStore itself is untouched.
 */
enum class SettingsResetGroup {
    DOWNLOADS_NETWORK,
    AI,
    PODCAST_UI,
    PLAYBACK,
}

object SettingsResetPolicy {

    /**
     * Undo window (v4.39): 15 seconds, banner hoisted to
     * the top of the Download tab so it is seen wherever
     * the reset was tapped from.
     */
    const val UNDO_WINDOW_MS = 15_000L

    /** Exact allow-list per group. Nothing outside ever resets. */
    fun keysFor(group: SettingsResetGroup): List<String> =
        when (group) {
            SettingsResetGroup.DOWNLOADS_NETWORK -> listOf(
                "wifi_only",
                "max_concurrent",
                "auto_retry",
                "ds_global_speed_kb_s",
                "ds_per_download_speed_kb_s",
                "ds_daily_budget_mb",
                "ds_monthly_budget_mb",
                "ds_budget_action",
                "ds_wifi_unlimited",
                "sched_enabled",
                "sched_window_start_min",
                "sched_window_end_min",
                "sched_quiet_enabled",
                "sched_quiet_start_min",
                "sched_quiet_end_min",
                "sched_require_wifi",
                "sched_require_charging",
                "sched_scope",
                "audio_format",
                "download_quality",
                // Per-section quality (v4.58): reset
                // with downloads; absence (global seed)
                // restores exactly on undo.
                "download_quality_songs",
                "download_quality_naat",
                "download_quality_qawwali",
                "auto_start_share_downloads",
                "discover_wifi_only_refresh",
            )
            SettingsResetGroup.AI -> listOf(
                "ai_daily_songs_enabled",
                "ai_daily_wifi_only",
                "ai_podcast_auto_network_enabled",
                "ai_index_auto_network_enabled",
                "ai_auto_network_wifi_only",
            )
            SettingsResetGroup.PODCAST_UI -> listOf(
                "podcast_language_v1",
                "podcast_urdu_volume_v1",
                "podcast_backlog_prefetch_enabled",
                "lyrics_global_offset_ms",
                "lyrics_alternate_language",
                "lyrics_alternate_visible",
                "lyrics_font_size_sp",
                "lyrics_talkback_announce",
                "sleep_dim_enabled",
                "library_sort",
                "theme_studio_v1",
                "hindi_urdu_only",
            )
            SettingsResetGroup.PLAYBACK -> listOf(
                "eq_enabled",
                "eq_preset",
                "eq_bands",
                "bass_boost",
                "surround_8d_bass",
                "eq_auto_output",
                "eq_route_preset_speaker",
                "eq_route_preset_wired",
                "eq_route_preset_bluetooth_car",
                "eq_category_preset_songs",
                "eq_category_preset_naat",
                "eq_category_preset_qawwali",
                "music_speed",
                "music_speed_songs",
                "music_speed_naat",
                "music_speed_qawwali",
                "auto_dj_mode",
                "auto_dj_source",
                "auto_dj_crossfade_seconds",
                "transition_mode",
                "crossfade_seconds",
                "crossfade_allow_naat_qawwali",
                "loudness_normalization",
                "loudness_category_songs",
                "loudness_category_naat",
                "loudness_category_qawwali",
                "focus_duck_mode",
                "playback_shuffle_enabled",
                "playback_smart_shuffle_enabled",
                "playback_smart_shuffle_fixed_seed",
                "playback_smart_shuffle_seed",
                "playback_repeat_mode",
                "auto_resume",
                "bluetooth_autoplay",
                "car_mode_open_on_bluetooth",
                "ambient_volumes_v1",
                "boost_speaker_db",
                "boost_headphone_db",
                "boost_car_db",
                // Combined sleep finish-track flag
                // (v4.38): a playback preference, reset
                // with this group. The armed deadline /
                // total stay never-reset state below.
                "sleep_timer_finish_track_v1",
            )
        }

    val allKeys: Set<String> =
        SettingsResetGroup.entries.flatMap { keysFor(it) }.toSet()

    /**
     * Keys no group may ever contain (guard for tests and
     * future edits): user data, identity, ledgers and the
     * app language. See the file header for the reasons.
     */
    val neverKeys: Set<String> = setOf(
        "app_language",
        "pending_downloads",
        "held_downloads",
        "failed_downloads",
        "failed_dropped_count",
        "queue_history_v1",
        "playback_session",
        "playback_session_checksum",
        "playback_session_backup",
        "playback_session_backup_checksum",
        "snapshot_recovery_v1",
        "last_song_id",
        "last_position_ms",
        "radio_favourites_v1",
        "radio_cache_v1",
        "radio_recent_v1",
        "car_device_address",
        "car_device_name",
        "car_auto_source",
        "car_auto_playlist_id",
        "car_auto_playlist_name",
        "car_auto_idle_only",
        "car_auto_window_enabled",
        "car_auto_window_start_min",
        "car_auto_window_end_min",
        "car_auto_last_result",
        "auto_backup_frequency",
        "auto_backup_folder_uri",
        "auto_backup_folder_name",
        "auto_backup_keep",
        "auto_backup_last_success",
        "auto_backup_last_attempt",
        "auto_backup_last_status",
        "auto_backup_notified_status",
        "auto_backup_notified_at",
        "ds_usage_day_key",
        "ds_usage_day_bytes",
        "ds_usage_month_key",
        "ds_usage_month_bytes",
        "gemini_rate_limited_until_ms",
        "recent_searches",
        "saved_searches",
        "smart_playlists",
        "listening_goals",
        "listening_history",
        "default100_hidden_ids_v1",
        "restore_undo_journal_v1",
        "battery_guide_seen",
        "bluetooth_permission_asked",
        "sleep_timer_deadline_ms_v1",
        "sleep_timer_total_ms_v1",
        // Later snooze (v4.53 Core 2): armed
        // pause state, like the sleep deadline —
        // a settings reset must never resurrect
        // an auto-start Chief put off.
        "update_later_snooze_version_code",
        "update_later_snooze_version_name",
        "update_later_snooze_until_ms",
    )

    /**
     * Raw snapshot of the group's keys that are present.
     * Absent keys stay absent — undo must restore absence,
     * not invent a stored default.
     */
    fun snapshot(
        prefs: Map<String, Any?>,
        group: SettingsResetGroup,
    ): Map<String, Any?> =
        keysFor(group)
            .filter { prefs.containsKey(it) }
            .associateWith { prefs[it] }

    /** The preferences map after reset: group keys removed. */
    fun resetMap(
        prefs: Map<String, Any?>,
        group: SettingsResetGroup,
    ): Map<String, Any?> = prefs - keysFor(group).toSet()

    /**
     * The preferences map after undo: every group key returns
     * to its snapshot state (present value restored, absent
     * removed again — including any key materialised between
     * reset and undo), and every key outside the group is
     * byte-identical to [current].
     */
    fun restoreMap(
        current: Map<String, Any?>,
        snapshot: Map<String, Any?>,
        group: SettingsResetGroup,
    ): Map<String, Any?> {
        val keys = keysFor(group).toSet()
        return (current - keys) +
            snapshot.filterKeys { it in keys }
    }
}

/**
 * SharedPreferences shell for [SettingsResetPolicy]. Writes
 * are committed (not applied) so the caller can report a
 * failed save honestly instead of claiming a reset that a
 * process death would silently undo.
 */
object SettingsResetStore {

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(
            SettingsStore.PREFS_NAME,
            Context.MODE_PRIVATE,
        )

    /**
     * Snapshot + remove the group's keys in one edit.
     * Returns the snapshot for undo, or null when the save
     * failed (nothing is claimed changed then).
     */
    fun reset(
        context: Context,
        group: SettingsResetGroup,
    ): Map<String, Any?>? {
        val prefs = prefs(context)
        val snapshot = SettingsResetPolicy.snapshot(
            prefs.all,
            group,
        )
        val editor = prefs.edit()
        SettingsResetPolicy.keysFor(group).forEach {
            editor.remove(it)
        }
        return if (editor.commit()) snapshot else null
    }

    /**
     * Put the snapshot back exactly: group keys absent from
     * the snapshot are removed again, present values are
     * written with their original type. Keys outside the
     * group are never written. False = save failed.
     */
    fun undo(
        context: Context,
        group: SettingsResetGroup,
        snapshot: Map<String, Any?>,
    ): Boolean {
        val editor = prefs(context).edit()
        for (key in SettingsResetPolicy.keysFor(group)) {
            if (!snapshot.containsKey(key)) {
                editor.remove(key)
                continue
            }
            when (val value = snapshot[key]) {
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Float -> editor.putFloat(key, value)
                is String -> editor.putString(key, value)
                is Set<*> -> editor.putStringSet(
                    key,
                    value.filterIsInstance<String>().toSet(),
                )
                // Unknown/absent raw value: removal is the
                // honest restore of "no stored preference".
                else -> editor.remove(key)
            }
        }
        return editor.commit()
    }

    /**
     * Remove raw keys without touching anything else. Used
     * after a UI refresh call that materialises a default
     * (quality / theme) so a reset or undo leaves absence
     * exactly as it found it.
     */
    fun removeRaw(context: Context, keys: List<String>) {
        val editor = prefs(context).edit()
        keys.forEach { editor.remove(it) }
        editor.apply()
    }
}
