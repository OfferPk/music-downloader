package com.offerpk.musicdownloader.data

import android.content.Context
import android.content.SharedPreferences

/** Small settings store (SharedPreferences — no account, no cloud, on-device only). */
class SettingsStore(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Start the music by itself when the car Bluetooth connects. Default: on. */
    var bluetoothAutoplay: Boolean
        get() = prefs.getBoolean(KEY_BT_AUTOPLAY, true)
        set(value) = prefs.edit().putBoolean(KEY_BT_AUTOPLAY, value).apply()

    /**
     * BLUETOOTH_CONNECT has been asked for once (granted or denied).
     * After a denial the app must not nag on every launch; the user can
     * still grant it later from system Settings.
     */
    var bluetoothPermissionAsked: Boolean
        get() = prefs.getBoolean(KEY_BT_PERMISSION_ASKED, false)
        set(value) = prefs.edit().putBoolean(KEY_BT_PERMISSION_ASKED, value).apply()

    /**
     * Reopen the app and pick up from the last song and position, playing
     * by itself. Default: off — opening the app must not start the music
     * unasked; the user turns this on in Settings ("Resume where you left
     * off") if they want it. A choice already saved there is kept as-is;
     * only the never-touched default changes.
     */
    var autoResume: Boolean
        get() = prefs.getBoolean(KEY_AUTO_RESUME, false)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_RESUME, value).apply()

    /** Discover: show Hindi/Urdu songs only in "New & trending". Default: on. */
    var hindiUrduOnly: Boolean
        get() = prefs.getBoolean(KEY_HINDI_URDU_ONLY, true)
        set(value) = prefs.edit().putBoolean(KEY_HINDI_URDU_ONLY, value).apply()

    /**
     * Share-to-download: start the download the moment a link is
     * shared into the app, skipping the quick-action sheet.
     * Default: off — the sheet shows the link and format first, so a
     * mistaken share downloads nothing. The user turns this on in
     * Settings ("Auto-start share downloads") for one-tap shares.
     */
    var autoStartShareDownloads: Boolean
        get() = prefs.getBoolean(KEY_AUTO_START_SHARE, false)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_START_SHARE, value).apply()

    /** "mp3" or "m4a" — kept in step with [downloadQuality]. */
    var audioFormat: String
        get() = prefs.getString(KEY_FORMAT, FORMAT_MP3) ?: FORMAT_MP3
        set(value) = prefs.edit().putString(KEY_FORMAT, value).apply()

    /**
     * Default download quality: [QUALITY_MP3_128], [QUALITY_MP3_320]
     * or [QUALITY_M4A_BEST] (original best audio, no re-encode loss
     * beyond the container). Choosing one also sets [audioFormat] so
     * older code paths stay consistent.
     */
    var downloadQuality: String
        get() = prefs.getString(KEY_QUALITY, null)
            ?: if (audioFormat == FORMAT_M4A) QUALITY_M4A_BEST else QUALITY_MP3_320
        set(value) {
            prefs.edit()
                .putString(KEY_QUALITY, value)
                .putString(
                    KEY_FORMAT,
                    if (value == QUALITY_M4A_BEST) FORMAT_M4A else FORMAT_MP3,
                )
                .apply()
        }

    var wifiOnlyDownloads: Boolean
        get() = prefs.getBoolean(KEY_WIFI_ONLY, false)
        set(value) = prefs.edit().putBoolean(KEY_WIFI_ONLY, value).apply()

    var maxConcurrentDownloads: Int
        get() = prefs.getInt(KEY_MAX_CONCURRENT, 2).coerceIn(1, 3)
        set(value) = prefs.edit()
            .putInt(KEY_MAX_CONCURRENT, value.coerceIn(1, 3)).apply()

    var autoRetryDownloads: Boolean
        get() = prefs.getBoolean(KEY_AUTO_RETRY, false)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_RETRY, value).apply()

    var eqEnabled: Boolean
        get() = prefs.getBoolean(KEY_EQ_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_EQ_ENABLED, value).apply()

    var eqPreset: String
        get() = prefs.getString(KEY_EQ_PRESET, "Normal") ?: "Normal"
        set(value) = prefs.edit().putString(KEY_EQ_PRESET, value).apply()

    var eqCustomBands: String
        get() = prefs.getString(KEY_EQ_BANDS, "0,0,0,0,0") ?: "0,0,0,0,0"
        set(value) = prefs.edit().putString(KEY_EQ_BANDS, value).apply()

    /** Bass boost strength 0..1000. */
    var bassBoost: Int
        get() = prefs.getInt(KEY_BASS, 0)
        set(value) = prefs.edit().putInt(KEY_BASS, value.coerceIn(0, 1000)).apply()

    var musicSpeed: Float
        get() = prefs.getFloat(KEY_MUSIC_SPEED, 1f)
        set(value) = prefs.edit().putFloat(KEY_MUSIC_SPEED, value).apply()

    /** Pending download jobs "owner|url" lines, restored on launch. */
    var pendingDownloads: String
        get() = prefs.getString(KEY_PENDING_DOWNLOADS, "") ?: ""
        set(value) = prefs.edit().putString(KEY_PENDING_DOWNLOADS, value).apply()

    /** Last played song, for resume + Bluetooth auto-play. -1 = none yet. */
    var lastSongId: Long
        get() = prefs.getLong(KEY_LAST_SONG_ID, -1L)
        set(value) = prefs.edit().putLong(KEY_LAST_SONG_ID, value).apply()

    var lastPositionMs: Long
        get() = prefs.getLong(KEY_LAST_POSITION_MS, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_POSITION_MS, value).apply()

    /** Last time yt-dlp was checked for an update (epoch ms). */
    var lastYtdlpUpdateCheck: Long
        get() = prefs.getLong(KEY_YTDLP_UPDATE, 0L)
        set(value) = prefs.edit().putLong(KEY_YTDLP_UPDATE, value).apply()

    /** Last time the app itself was checked for a newer version (epoch ms). */
    var lastUpdateCheck: Long
        get() = prefs.getLong(KEY_APP_UPDATE_CHECK, 0L)
        set(value) = prefs.edit().putLong(KEY_APP_UPDATE_CHECK, value).apply()

    /**
     * In-flight app-update download (DownloadManager id + which release
     * it is), so a download started before the app was killed can be
     * resumed/tracked on the next launch instead of starting over.
     * Id -1 = no update download in flight.
     */
    var updateDownloadId: Long
        get() = prefs.getLong(KEY_UPDATE_DOWNLOAD_ID, -1L)
        set(value) = prefs.edit().putLong(KEY_UPDATE_DOWNLOAD_ID, value).apply()

    var updateDownloadVersionCode: Long
        get() = prefs.getLong(KEY_UPDATE_DOWNLOAD_CODE, -1L)
        set(value) = prefs.edit().putLong(KEY_UPDATE_DOWNLOAD_CODE, value).apply()

    var updateDownloadVersionName: String
        get() = prefs.getString(KEY_UPDATE_DOWNLOAD_NAME, "") ?: ""
        set(value) = prefs.edit().putString(KEY_UPDATE_DOWNLOAD_NAME, value).apply()

    var updateDownloadUrl: String
        get() = prefs.getString(KEY_UPDATE_DOWNLOAD_URL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_UPDATE_DOWNLOAD_URL, value).apply()

    companion object {
        const val PREFS_NAME = "music-downloader-prefs"
        const val KEY_BT_AUTOPLAY = "bluetooth_autoplay"
        const val KEY_BT_PERMISSION_ASKED = "bluetooth_permission_asked"
        const val KEY_AUTO_RESUME = "auto_resume"
        const val KEY_HINDI_URDU_ONLY = "hindi_urdu_only"
        const val KEY_AUTO_START_SHARE = "auto_start_share_downloads"
        const val KEY_FORMAT = "audio_format"
        const val KEY_QUALITY = "download_quality"
        const val QUALITY_MP3_128 = "mp3_128"
        const val QUALITY_MP3_320 = "mp3_320"
        const val QUALITY_M4A_BEST = "m4a_best"
        const val KEY_WIFI_ONLY = "wifi_only"
        const val KEY_MAX_CONCURRENT = "max_concurrent"
        const val KEY_AUTO_RETRY = "auto_retry"
        const val KEY_EQ_ENABLED = "eq_enabled"
        const val KEY_EQ_PRESET = "eq_preset"
        const val KEY_EQ_BANDS = "eq_bands"
        const val KEY_BASS = "bass_boost"
        const val KEY_MUSIC_SPEED = "music_speed"
        const val KEY_PENDING_DOWNLOADS = "pending_downloads"
        const val KEY_LAST_SONG_ID = "last_song_id"
        const val KEY_LAST_POSITION_MS = "last_position_ms"
        const val KEY_YTDLP_UPDATE = "last_ytdlp_update_check"
        const val KEY_APP_UPDATE_CHECK = "last_app_update_check"
        const val KEY_UPDATE_DOWNLOAD_ID = "update_download_id"
        const val KEY_UPDATE_DOWNLOAD_CODE = "update_download_version_code"
        const val KEY_UPDATE_DOWNLOAD_NAME = "update_download_version_name"
        const val KEY_UPDATE_DOWNLOAD_URL = "update_download_url"
        const val FORMAT_MP3 = "mp3"
        const val FORMAT_M4A = "m4a"
    }
}
