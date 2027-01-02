package com.offerpk.musicdownloader.data

import android.content.Context
import android.content.SharedPreferences
import com.offerpk.musicdownloader.playback.AudioFxPolicy
import com.offerpk.musicdownloader.playback.PlaybackSessionPolicy
import com.offerpk.musicdownloader.playback.QueueHistoryEntry
import com.offerpk.musicdownloader.playback.QueueHistoryPolicy
import com.offerpk.musicdownloader.playback.SavedPlaybackSession
import com.offerpk.musicdownloader.playback.EqOutputPolicy
import com.offerpk.musicdownloader.playback.EqOutputRoute
import com.offerpk.musicdownloader.download.DownloadDataSaver
import com.offerpk.musicdownloader.download.DownloadQualityPolicy
import com.offerpk.musicdownloader.download.DownloadScheduler
import com.offerpk.musicdownloader.download.GateWakePolicy
import com.offerpk.musicdownloader.download.PendingUsageRegistry
import com.offerpk.musicdownloader.download.ScheduleConfig
import com.offerpk.musicdownloader.download.UsageBucket
import com.offerpk.musicdownloader.download.UsageLedger
import java.io.File
import java.util.Calendar
import com.offerpk.musicdownloader.playback.AutoDjMode
import com.offerpk.musicdownloader.playback.AutoDjPolicy
import com.offerpk.musicdownloader.playback.AutoDjSource
import com.offerpk.musicdownloader.playback.CrossfadePolicy
import com.offerpk.musicdownloader.playback.FocusDuckMode
import com.offerpk.musicdownloader.playback.TransitionMode
import com.offerpk.musicdownloader.podcast.PodcastLanguage
import com.offerpk.musicdownloader.podcast.PodcastOriginalVolume

/** Small settings store (SharedPreferences — no account, no cloud, on-device only). */
class SettingsStore(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Phone-only files root (v3.85 journal/marker); see below. */
    private val noBackupDir: File = context.noBackupFilesDir

    /**
     * Start the music by itself when the car Bluetooth connects.
     * Default: off (v2.75) — auto-play happens only when the user
     * has explicitly switched this on. A choice already saved in
     * Settings is kept as-is; only the never-touched default
     * changes, so connecting a car never starts music unasked.
     */
    /**
     * In-app language (v4.32): Phone default. Commit,
     * not apply, so the immediate recreate and a
     * process death both read the new choice.
     */
    var appLanguage: AppLanguage
        get() = AppLanguage.parse(
            prefs.getString(KEY_APP_LANGUAGE, null),
        )
        set(value) {
            prefs.edit()
                .putString(KEY_APP_LANGUAGE, value.stored)
                .commit()
            EffectiveAppLanguage.noteChosen(value)
        }

    /** Library sort choice (v4.32), persisted by name. */
    var librarySortName: String?
        get() = prefs.getString(KEY_LIBRARY_SORT, null)
        set(value) = prefs.edit()
            .putString(KEY_LIBRARY_SORT, value).apply()

    var bluetoothAutoplay: Boolean
        get() = prefs.getBoolean(KEY_BT_AUTOPLAY, false)
        set(value) = prefs.edit().putBoolean(KEY_BT_AUTOPLAY, value).apply()

    /**
     * Open the car mode dashboard when the car Bluetooth connects
     * (or when the app is opened already connected). Default:
     * off — an explicit opt-in, separate from auto-play: opening
     * the dashboard never starts the music by itself.
     */
    var carModeOpenOnBluetooth: Boolean
        get() = prefs.getBoolean(KEY_CAR_OPEN_ON_BT, false)
        set(value) = prefs.edit()
            .putBoolean(KEY_CAR_OPEN_ON_BT, value).apply()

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
     * Discover: refresh suggestions only on Wi-Fi (v2.78). Default:
     * off. While on, a refresh on mobile data runs no search and
     * shows the saved offline packs instead, labelled as saved.
     */
    var discoverWifiOnlyRefresh: Boolean
        get() = prefs.getBoolean(KEY_DISCOVER_WIFI_ONLY_REFRESH, false)
        set(value) = prefs.edit()
            .putBoolean(KEY_DISCOVER_WIFI_ONLY_REFRESH, value).apply()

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

    /**
     * Per-section download quality (v4.58 slice B):
     * Songs / Naat / Qawwali each keep their own key, so
     * setting one section never changes another. A
     * section never set reads SEEDED from the global
     * [downloadQuality] (the old single choice), so the
     * upgrade alone changes no download. The seed is
     * read-only — absence stays absence for backup,
     * reset and undo. Only a new job whose section is
     * known at submit time snapshots this; queued jobs
     * keep the quality they were submitted with.
     */
    fun qualityForCategory(category: ContentCategory): String =
        DownloadQualityPolicy.resolveSectionQuality(
            prefs.getString(qualityKeyFor(category), null),
            downloadQuality,
        )

    /**
     * The section's own stored quality, or null when it
     * was never set (still seeded from global on read).
     * Backup carries exactly this: null = the backup
     * says nothing about the section, so an older
     * backup restores without touching section choices.
     */
    fun rawQualityForCategory(
        category: ContentCategory,
    ): String? = DownloadQualityPolicy.normalize(
        prefs.getString(qualityKeyFor(category), null),
    )

    /**
     * Set one section's quality; null (or an invalid
     * value) removes its key, returning the section to
     * the global seed — the restore-undo path. The
     * global quality and [audioFormat] are untouched:
     * each job's snapshot carries its own format.
     */
    fun setQualityForCategory(
        category: ContentCategory,
        value: String?,
    ) {
        val editor = prefs.edit()
        val normalized = DownloadQualityPolicy.normalize(value)
        if (normalized == null) {
            editor.remove(qualityKeyFor(category))
        } else {
            editor.putString(qualityKeyFor(category), normalized)
        }
        editor.apply()
    }

    private fun qualityKeyFor(
        category: ContentCategory,
    ): String = when (category) {
        ContentCategory.SONGS -> KEY_QUALITY_SONGS
        ContentCategory.NAAT -> KEY_QUALITY_NAAT
        ContentCategory.QAWWALI -> KEY_QUALITY_QAWWALI
    }

    /**
     * All-songs default synced-lyrics timing offset. A track with its
     * own saved profile ignores this; every other track follows it.
     * Clamped on read and write (see [LyricsOffset]).
     */
    var lyricsGlobalOffsetMs: Long
        get() = LyricsOffset.clamp(
            prefs.getLong(KEY_LYRICS_GLOBAL_OFFSET_MS, 0L),
        )
        set(value) = prefs.edit()
            .putLong(KEY_LYRICS_GLOBAL_OFFSET_MS, LyricsOffset.clamp(value))
            .apply()

    /**
     * Language the user wants lyrics translations/transliterations
     * in (v2.83): "en" or "ur-Latn" (Roman Urdu). Null until the user
     * chooses, so the sheet can default from the app language instead
     * of forcing English on a Roman Urdu user. On-device only.
     */
    var lyricsAlternateLanguageTag: String?
        get() = prefs.getString(KEY_LYRICS_ALTERNATE_LANGUAGE, null)
            ?.takeIf { it.isNotBlank() }
        set(value) = prefs.edit()
            .putString(KEY_LYRICS_ALTERNATE_LANGUAGE, value)
            .apply()

    /**
     * Show the saved translation/transliteration under the original
     * lyrics lines. Default on (it only exists where the user pasted
     * one); turning it off hides the alternate, never deletes it and
     * never touches the original.
     */
    var lyricsAlternateVisible: Boolean
        get() = prefs.getBoolean(KEY_LYRICS_ALTERNATE_VISIBLE, true)
        set(value) = prefs.edit()
            .putBoolean(KEY_LYRICS_ALTERNATE_VISIBLE, value)
            .apply()

    /**
     * Lyrics text size (v4.30): 14/16/20 sp, remembered
     * across tracks and restarts instead of resetting
     * to medium every time the sheet reopened.
     */
    var lyricsFontSizeSp: Int
        get() = prefs.getInt(KEY_LYRICS_FONT_SIZE_SP, 16)
            .let {
                if (it in intArrayOf(14, 16, 20, 24)) it else 16
            }
        set(value) = prefs.edit().putInt(
            KEY_LYRICS_FONT_SIZE_SP,
            if (value in intArrayOf(14, 16, 20, 24)) value else 16,
        ).apply()

    /**
     * TalkBack announces each synced lyrics line politely
     * as it becomes active (v4.35). Default off — an
     * explicit opt-in, because a line-by-line voice over
     * the music is a surprise nobody asked for. Turning
     * it off only stops the announcements; the lyrics,
     * highlight and tap-to-seek are untouched.
     */
    var lyricsTalkBackAnnounce: Boolean
        get() = prefs.getBoolean(
            KEY_LYRICS_TALKBACK_ANNOUNCE, false,
        )
        set(value) = prefs.edit()
            .putBoolean(KEY_LYRICS_TALKBACK_ANNOUNCE, value)
            .apply()

    /**
     * Dim the Now Playing window while a sleep timer is
     * armed and the screen has not been touched for
     * 30 seconds (v4.35). Default off — an explicit
     * opt-in. Window brightness only: the screen is
     * never kept on for this, and any touch, leaving
     * Now Playing or the timer ending restores the
     * brightness that was there before.
     */
    var sleepDimEnabled: Boolean
        get() = prefs.getBoolean(KEY_SLEEP_DIM_ENABLED, false)
        set(value) = prefs.edit()
            .putBoolean(KEY_SLEEP_DIM_ENABLED, value)
            .apply()

    /**
     * Gemini 429 backoff deadline (v4.31): timestamp
     * only — never the key, taste or prompt. Persisted
     * so process death does not restart hammering a
     * rate-limited key; cleared when a new key saves.
     */
    var geminiRateLimitedUntilMs: Long
        get() = prefs.getLong(KEY_GEMINI_RATE_LIMITED_UNTIL, 0L)
        set(value) = prefs.edit()
            .putLong(KEY_GEMINI_RATE_LIMITED_UNTIL, value)
            .apply()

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

    // ---- Download data saver (v2.67) --------------------------------
    // Speed caps (KB/s, 0 = unlimited), mobile-data budgets (MB,
    // 0 = unlimited) and the measured-usage ledger. Rules live in
    // DownloadDataSaver (pure, unit-tested); this store only keeps
    // the values on-device. Usage is measured from yt-dlp progress
    // bytes, never simulated, and is not part of a backup document.

    /** Global speed cap shared by active downloads; 0 = unlimited. */
    var downloadGlobalSpeedLimitKbPerSec: Int
        get() = DownloadDataSaver.sanitizeSpeedKbPerSec(
            prefs.getInt(KEY_DS_GLOBAL_SPEED, 0),
        )
        set(value) = prefs.edit().putInt(
            KEY_DS_GLOBAL_SPEED,
            DownloadDataSaver.sanitizeSpeedKbPerSec(value),
        ).apply()

    /** Cap for each single download; 0 = unlimited. */
    var downloadPerDownloadSpeedLimitKbPerSec: Int
        get() = DownloadDataSaver.sanitizeSpeedKbPerSec(
            prefs.getInt(KEY_DS_PER_DOWNLOAD_SPEED, 0),
        )
        set(value) = prefs.edit().putInt(
            KEY_DS_PER_DOWNLOAD_SPEED,
            DownloadDataSaver.sanitizeSpeedKbPerSec(value),
        ).apply()

    /** Daily mobile-data budget in MB; 0 = unlimited. */
    var mobileDailyBudgetMb: Int
        get() = DownloadDataSaver.sanitizeBudgetMb(
            prefs.getInt(KEY_DS_DAILY_BUDGET_MB, 0),
        )
        set(value) = prefs.edit().putInt(
            KEY_DS_DAILY_BUDGET_MB,
            DownloadDataSaver.sanitizeBudgetMb(value),
        ).apply()

    /** Monthly mobile-data budget in MB; 0 = unlimited. */
    var mobileMonthlyBudgetMb: Int
        get() = DownloadDataSaver.sanitizeBudgetMb(
            prefs.getInt(KEY_DS_MONTHLY_BUDGET_MB, 0),
        )
        set(value) = prefs.edit().putInt(
            KEY_DS_MONTHLY_BUDGET_MB,
            DownloadDataSaver.sanitizeBudgetMb(value),
        ).apply()

    /** WARN_ONLY / PAUSE_AT_LIMIT (see BudgetAction). Default: pause. */
    var budgetAction: String
        get() = DownloadDataSaver.parseBudgetAction(
            prefs.getString(KEY_DS_BUDGET_ACTION, null),
        ).name
        set(value) = prefs.edit().putString(
            KEY_DS_BUDGET_ACTION,
            DownloadDataSaver.parseBudgetAction(value).name,
        ).apply()

    /**
     * On unmetered Wi-Fi the caps and budgets do not apply and
     * usage is not counted. Default on; turning it off makes the
     * caps/budgets cover Wi-Fi downloads too.
     */
    var wifiUnlimitedDataSaver: Boolean
        get() = prefs.getBoolean(KEY_DS_WIFI_UNLIMITED, true)
        set(value) = prefs.edit()
            .putBoolean(KEY_DS_WIFI_UNLIMITED, value).apply()

    private fun todayKeys(): Pair<String, String> {
        val cal = Calendar.getInstance()
        val year = cal.get(Calendar.YEAR)
        val month = cal.get(Calendar.MONTH) + 1
        return DownloadDataSaver.dayKey(
            year, month, cal.get(Calendar.DAY_OF_MONTH),
        ) to DownloadDataSaver.monthKey(year, month)
    }

    private fun storedUsageLedger(): UsageLedger = UsageLedger(
        dayKey = prefs.getString(KEY_DS_USAGE_DAY_KEY, "") ?: "",
        dayBytes = prefs.getLong(KEY_DS_USAGE_DAY_BYTES, 0L),
        monthKey = prefs.getString(KEY_DS_USAGE_MONTH_KEY, "") ?: "",
        monthBytes = prefs.getLong(KEY_DS_USAGE_MONTH_BYTES, 0L),
    )

    /** Measured usage for today / this month (rolled over). */
    fun dataUsageLedger(): UsageLedger {
        val (today, month) = todayKeys()
        return DownloadDataSaver.rollover(
            storedUsageLedger(), today, month,
        )
    }

    /** Today's day/month ledger keys (v4.51). */
    fun usageKeysNow(): Pair<String, String> = todayKeys()

    /**
     * Ledger plus every engine's still-buffered
     * measured bytes (v4.51 Core 3): the budget gate
     * reads this, so bytes measured but not yet
     * written already count. Attribution is the
     * registry's day/month truth — yesterday's
     * buffered tail never inflates today.
     */
    fun dataUsageLedgerWithPending(): UsageLedger {
        val (today, month) = todayKeys()
        val (pendingDay, pendingMonth) =
            PendingUsageRegistry.pendingFor(today, month)
        return DownloadDataSaver.withPending(
            DownloadDataSaver.rollover(
                storedUsageLedger(), today, month,
            ),
            pendingDayBytes = pendingDay,
            pendingMonthBytes = pendingMonth,
        )
    }

    /**
     * Add one day-attributed bucket of measured bytes
     * to the ledger (v4.51 Core 3). Progress ticks
     * arrive on background threads from several
     * engines, so the read-add-write is one
     * synchronized step on this store. [commit] is
     * the terminal flush (finish/park/cancel/error):
     * the process may be killed next, so the tail
     * lands on disk now instead of queueing behind
     * apply() — a killed process used to lose it and
     * the budget under-counted. Batched mid-transfer
     * writes keep apply().
     */
    fun recordDownloadUsage(
        bucket: UsageBucket,
        commit: Boolean = false,
    ) {
        if (bucket.bytes <= 0L) return
        synchronized(this) {
            val (today, month) = todayKeys()
            val updated = DownloadDataSaver
                .addUsageAttributed(
                    storedUsageLedger(), bucket.bytes,
                    bucketDayKey = bucket.dayKey,
                    bucketMonthKey = bucket.monthKey,
                    todayKey = today,
                    thisMonthKey = month,
                )
            val editor = prefs.edit()
                .putString(KEY_DS_USAGE_DAY_KEY, updated.dayKey)
                .putLong(KEY_DS_USAGE_DAY_BYTES, updated.dayBytes)
                .putString(KEY_DS_USAGE_MONTH_KEY, updated.monthKey)
                .putLong(KEY_DS_USAGE_MONTH_BYTES, updated.monthBytes)
            if (commit) editor.commit() else editor.apply()
        }
    }

    var eqEnabled: Boolean
        get() = prefs.getBoolean(KEY_EQ_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_EQ_ENABLED, value).apply()

    /** Always a preset the UI knows; an unknown saved name is Normal. */
    var eqPreset: String
        get() = AudioFxPolicy.normalizePreset(
            prefs.getString(KEY_EQ_PRESET, "Normal"),
        )
        set(value) = prefs.edit()
            .putString(KEY_EQ_PRESET, AudioFxPolicy.normalizePreset(value))
            .apply()

    /** The user's own Custom curve, always five clamped bands. */
    var eqCustomBands: String
        get() = AudioFxPolicy.encodeBands(
            AudioFxPolicy.parseCustomBands(
                prefs.getString(KEY_EQ_BANDS, null),
            ),
        )
        set(value) = prefs.edit()
            .putString(
                KEY_EQ_BANDS,
                AudioFxPolicy.encodeBands(
                    AudioFxPolicy.parseCustomBands(value),
                ),
            )
            .apply()

    /** Bass boost strength 0..1000. */
    var bassBoost: Int
        get() = AudioFxPolicy.sanitizeBassStrength(prefs.getInt(KEY_BASS, 0))
        set(value) = prefs.edit()
            .putInt(KEY_BASS, AudioFxPolicy.sanitizeBassStrength(value))
            .apply()

    /**
     * 8D Bass player toggle (v3.67): slow stereo auto-pan, deep
     * bass and light reverb applied live in the player chain.
     * Default off — playback is bit-exact untouched until the
     * user turns it on. Playback-only: the file, library record
     * and downloads never change. Travels in backups.
     */
    var surround8dEnabled: Boolean
        get() = prefs.getBoolean(KEY_SURROUND_8D, false)
        set(value) = prefs.edit()
            .putBoolean(KEY_SURROUND_8D, value).apply()

    /**
     * Save the whole equalizer state in one synchronous edit. The
     * screen used to write four separate apply() calls and then
     * tell the service to re-read them; if the process died before
     * the async flush, the last change was lost and the saved
     * values could be a mix of old and new. commit() on this one
     * small user action is cheap and makes the snapshot atomic.
     * [customBands] is the user's Custom curve and is stored as
     * given — choosing a named preset must never overwrite it.
     */
    fun saveEqualizer(
        enabled: Boolean,
        preset: String,
        customBands: List<Int>,
        bassStrength: Int,
    ) {
        prefs.edit()
            .putBoolean(KEY_EQ_ENABLED, enabled)
            .putString(KEY_EQ_PRESET, AudioFxPolicy.normalizePreset(preset))
            .putString(KEY_EQ_BANDS, AudioFxPolicy.encodeBands(customBands))
            .putInt(KEY_BASS, AudioFxPolicy.sanitizeBassStrength(bassStrength))
            .commit()
    }

    /**
     * Automatic EQ preset per output (speaker / wired / Bluetooth-car),
     * with an optional per-category override (v2.60). Default off:
     * the manual preset / Custom curve above plays exactly as before
     * until the user turns this on, and turning it off again brings
     * the manual curve back — it is never overwritten either way.
     */
    var eqAutoOutput: Boolean
        get() = prefs.getBoolean(KEY_EQ_AUTO_OUTPUT, false)
        set(value) = prefs.edit().putBoolean(KEY_EQ_AUTO_OUTPUT, value).apply()

    /** Preset chosen for one output; unknown/missing is its default. */
    fun eqRoutePreset(route: EqOutputRoute): String =
        EqOutputPolicy.normalizeRoutePreset(
            route,
            prefs.getString(KEY_EQ_ROUTE_PREFIX + route.name.lowercase(), null),
        )

    /**
     * Optional preset override for one category, or null for none.
     * Stored per category so a Naat override can never apply to
     * Songs/Qawwali (or the reverse).
     */
    fun eqCategoryPreset(category: ContentCategory): String? =
        EqOutputPolicy.normalizeCategoryPreset(
            prefs.getString(
                KEY_EQ_CATEGORY_PREFIX + category.name.lowercase(),
                null,
            ),
        )

    /** Save the whole automatic-EQ choice in one synchronous edit. */
    fun saveEqOutputPresets(
        autoOutput: Boolean,
        routePresets: Map<EqOutputRoute, String?>,
        categoryPresets: Map<ContentCategory, String?>,
    ) {
        val editor = prefs.edit().putBoolean(KEY_EQ_AUTO_OUTPUT, autoOutput)
        EqOutputRoute.entries.forEach { route ->
            editor.putString(
                KEY_EQ_ROUTE_PREFIX + route.name.lowercase(),
                EqOutputPolicy.normalizeRoutePreset(route, routePresets[route]),
            )
        }
        ContentCategory.entries.forEach { category ->
            val key = KEY_EQ_CATEGORY_PREFIX + category.name.lowercase()
            val preset = EqOutputPolicy.normalizeCategoryPreset(
                categoryPresets[category],
            )
            if (preset == null) editor.remove(key) else editor.putString(key, preset)
        }
        editor.commit()
    }

    /**
     * Legacy single music speed. Kept in step with the Songs speed
     * so older backups / downgrades still see it; new code should
     * use [speedForCategory].
     */
    var musicSpeed: Float
        get() = speedForCategory(ContentCategory.SONGS)
        set(value) = setSpeedForCategory(ContentCategory.SONGS, value)

    /**
     * Playback speed remembered per content category. The legacy
     * single speed seeds Songs only — Naat/Qawwali stay at 1x
     * until set, so one section's speed never leaks into another.
     */
    fun speedForCategory(category: ContentCategory): Float {
        val key = speedKey(category)
        return AudioFxPolicy.storedSpeedFor(
            category,
            perCategorySpeed = if (prefs.contains(key)) {
                prefs.getFloat(key, 1f)
            } else {
                null
            },
            legacyMusicSpeed = if (prefs.contains(KEY_MUSIC_SPEED)) {
                prefs.getFloat(KEY_MUSIC_SPEED, 1f)
            } else {
                null
            },
        )
    }

    fun setSpeedForCategory(category: ContentCategory, speed: Float) {
        val sanitized = AudioFxPolicy.sanitizeMusicSpeed(speed)
        val editor = prefs.edit().putFloat(speedKey(category), sanitized)
        if (category == ContentCategory.SONGS) {
            editor.putFloat(KEY_MUSIC_SPEED, sanitized)
        }
        editor.apply()
    }

    private fun speedKey(category: ContentCategory): String =
        KEY_SPEED_PREFIX + category.name.lowercase()

    /**
     * Track hand-over (v2.70): off / gapless / crossfade, the
     * crossfade length (2-12 s), and whether crossfade may run
     * inside Naat/Qawwali. Defaults are respectful: off, and
     * Naat/Qawwali never overlap unless the user allows it here.
     * Saved in one synchronous edit, like the equalizer, so the
     * service never re-reads a half-written mix.
     */
    val transitionMode: TransitionMode
        get() = TransitionMode.fromName(
            prefs.getString(KEY_TRANSITION_MODE, null),
        )

    val crossfadeSeconds: Int
        get() = CrossfadePolicy.sanitizeSeconds(
            prefs.getInt(
                KEY_CROSSFADE_SECONDS,
                CrossfadePolicy.DEFAULT_CROSSFADE_SECONDS,
            ),
        )

    val crossfadeAllowNaatQawwali: Boolean
        get() = prefs.getBoolean(KEY_CROSSFADE_ALLOW_NAAT_QAWWALI, false)

    /**
     * Auto-DJ choices (v3.60): mode, source and crossfade
     * length (3/5/8, default 5). These are only the DJ screen's
     * remembered choices — the saved transition setting above
     * is never rewritten by Auto-DJ, so stopping the DJ brings
     * the old hand-over back by itself.
     */
    var autoDjMode: AutoDjMode
        get() = AutoDjMode.fromName(prefs.getString(KEY_AUTO_DJ_MODE, null))
        set(value) {
            prefs.edit().putString(KEY_AUTO_DJ_MODE, value.name).commit()
        }

    var autoDjSource: AutoDjSource
        get() = AutoDjSource.fromName(
            prefs.getString(KEY_AUTO_DJ_SOURCE, null),
        )
        set(value) {
            prefs.edit().putString(KEY_AUTO_DJ_SOURCE, value.name).commit()
        }

    var autoDjCrossfadeSeconds: Int
        get() = AutoDjPolicy.sanitizeCrossfadeSeconds(
            prefs.getInt(
                KEY_AUTO_DJ_CROSSFADE,
                AutoDjPolicy.DEFAULT_CROSSFADE_SECONDS,
            ),
        )
        set(value) {
            prefs.edit().putInt(
                KEY_AUTO_DJ_CROSSFADE,
                AutoDjPolicy.sanitizeCrossfadeSeconds(value),
            ).commit()
        }

    fun saveTransitionSettings(
        mode: TransitionMode,
        crossfadeSeconds: Int,
        allowNaatQawwali: Boolean,
    ) {
        prefs.edit()
            .putString(KEY_TRANSITION_MODE, mode.name)
            .putInt(
                KEY_CROSSFADE_SECONDS,
                CrossfadePolicy.sanitizeSeconds(crossfadeSeconds),
            )
            .putBoolean(KEY_CROSSFADE_ALLOW_NAAT_QAWWALI, allowNaatQawwali)
            .commit()
    }

    /**
     * Audio focus (v3.33, Gemini P6): when another app needs
     * the sound for a moment (navigation prompt, voice note),
     * duck the music to 20% (the behaviour the app always
     * had, and the default) or pause it and resume after.
     * A phone call always pauses either way. Saved
     * synchronously so the service never re-reads a
     * half-written choice.
     */
    val focusDuckMode: FocusDuckMode
        get() = FocusDuckMode.fromName(
            prefs.getString(KEY_FOCUS_DUCK_MODE, null),
        )

    fun saveFocusDuckMode(mode: FocusDuckMode) {
        prefs.edit().putString(KEY_FOCUS_DUCK_MODE, mode.name)
            .commit()
    }

    /**
     * The one-time battery-optimisation guide (v3.33) has
     * been shown and dismissed, or the phone already lets
     * the app run unrestricted. Either way it never shows
     * again; the Download-tab card stays as the permanent
     * door. Device-local on purpose: a new phone gets its
     * own one-time guide, so this never travels in a backup.
     */
    var batteryGuideSeen: Boolean
        get() = prefs.getBoolean(KEY_BATTERY_GUIDE_SEEN, false)
        set(value) = prefs.edit()
            .putBoolean(KEY_BATTERY_GUIDE_SEEN, value).apply()

    /**
     * Loudness normalisation (v2.72): one global switch plus a
     * switch per section, so Naat/Qawwali can stay exactly as
     * recorded while Songs are levelled (or the reverse). Global
     * defaults off — playback is untouched until the user opts
     * in; each section defaults on, so turning the global switch
     * on levels everything until a section is exempted. Saved in
     * one synchronous edit, like the equalizer/transition, so
     * the service never re-reads a half-written mix.
     */
    val loudnessNormalizationEnabled: Boolean
        get() = prefs.getBoolean(KEY_LOUDNESS_GLOBAL, false)

    fun loudnessEnabledForCategory(category: ContentCategory): Boolean =
        prefs.getBoolean(
            KEY_LOUDNESS_CATEGORY_PREFIX + category.name.lowercase(),
            true,
        )

    fun saveLoudnessSettings(
        globalEnabled: Boolean,
        categoryEnabled: Map<ContentCategory, Boolean>,
    ) {
        val editor = prefs.edit()
            .putBoolean(KEY_LOUDNESS_GLOBAL, globalEnabled)
        ContentCategory.entries.forEach { category ->
            editor.putBoolean(
                KEY_LOUDNESS_CATEGORY_PREFIX +
                    category.name.lowercase(),
                categoryEnabled[category] ?: true,
            )
        }
        editor.commit()
    }

    /**
     * Recent Search-tab queries, one per line, most recent first
     * (see RecentSearches for the encoding rules). On-device only.
     */
    var recentSearches: String
        get() = prefs.getString(KEY_RECENT_SEARCHES, "") ?: ""
        set(value) = prefs.edit().putString(KEY_RECENT_SEARCHES, value).apply()

    /**
     * Saved searches + favourite artists, one per line (see
     * SavedSearchPlanner for the encoding). On-device only:
     * no account, no server, no notifications.
     */
    var savedSearches: String
        get() = prefs.getString(KEY_SAVED_SEARCHES, "") ?: ""
        set(value) = prefs.edit().putString(KEY_SAVED_SEARCHES, value).apply()

    /**
     * Smart playlist rules (v2.77), one per line (see
     * [SmartPlaylistRules] for the encoding). Only the rules are
     * stored — never song rows — so a smart playlist always
     * reflects the live library. Manual playlists live in the
     * database and are never touched by this. On-device only.
     */
    var smartPlaylists: String
        get() = prefs.getString(KEY_SMART_PLAYLISTS, "") ?: ""
        set(value) = prefs.edit()
            .putString(KEY_SMART_PLAYLISTS, value).apply()

    /**
     * Listening goals per section (v2.87), one per line (see
     * [ListeningGoals] for the encoding). Only the goal, the
     * opt-in reminder choice and the last-reminded day are stored.
     * On-device only; no account, no server.
     */
    var listeningGoals: String
        get() = prefs.getString(KEY_LISTENING_GOALS, "") ?: ""
        set(value) = prefs.edit()
            .putString(KEY_LISTENING_GOALS, value).apply()

    /**
     * Real listening history (v2.87): seconds actually played per
     * section per day, one row per line (see [ListeningGoals]).
     * Recording starts with this version — older play counts are
     * never turned into invented minutes. On-device only.
     */
    var listeningHistory: String
        get() = prefs.getString(KEY_LISTENING_HISTORY, "") ?: ""
        set(value) = prefs.edit()
            .putString(KEY_LISTENING_HISTORY, value).apply()

    // ---- Download scheduler (v2.74) --------------------------------
    // Time window + quiet hours + Wi-Fi/charging conditions. Rules
    // live in DownloadScheduler (pure, unit-tested); this store
    // only keeps the values on-device. Default off, so an upgrade
    // changes nothing until the user turns it on.

    /** The whole scheduler config, sanitized on read. */
    fun downloadScheduleConfig(): ScheduleConfig = ScheduleConfig(
        enabled = prefs.getBoolean(KEY_SCHED_ENABLED, false),
        windowStartMinute = prefs.getInt(
            KEY_SCHED_WINDOW_START, 22 * 60,
        ),
        windowEndMinute = prefs.getInt(KEY_SCHED_WINDOW_END, 6 * 60),
        quietEnabled = prefs.getBoolean(KEY_SCHED_QUIET_ENABLED, false),
        quietStartMinute = prefs.getInt(
            KEY_SCHED_QUIET_START, 23 * 60,
        ),
        quietEndMinute = prefs.getInt(KEY_SCHED_QUIET_END, 7 * 60),
        requireWifi = prefs.getBoolean(KEY_SCHED_REQUIRE_WIFI, false),
        requireCharging = prefs.getBoolean(
            KEY_SCHED_REQUIRE_CHARGING, false,
        ),
        scope = DownloadScheduler.parseScope(
            prefs.getString(KEY_SCHED_SCOPE, null),
        ),
    ).sanitized()

    /** Save the whole scheduler config in one edit. */
    fun saveDownloadScheduleConfig(config: ScheduleConfig) {
        val c = config.sanitized()
        prefs.edit()
            .putBoolean(KEY_SCHED_ENABLED, c.enabled)
            .putInt(KEY_SCHED_WINDOW_START, c.windowStartMinute)
            .putInt(KEY_SCHED_WINDOW_END, c.windowEndMinute)
            .putBoolean(KEY_SCHED_QUIET_ENABLED, c.quietEnabled)
            .putInt(KEY_SCHED_QUIET_START, c.quietStartMinute)
            .putInt(KEY_SCHED_QUIET_END, c.quietEndMinute)
            .putBoolean(KEY_SCHED_REQUIRE_WIFI, c.requireWifi)
            .putBoolean(KEY_SCHED_REQUIRE_CHARGING, c.requireCharging)
            .putString(KEY_SCHED_SCOPE, c.scope.name)
            .apply()
    }

    /**
     * Pending download jobs "owner|CATEGORY|url" lines, restored
     * on launch. Written with commit() (v2.95), not apply():
     * these lines are the only record of queued/held links, and
     * an async apply() could still be unwritten when the process
     * dies right after enqueue — losing the link silently.
     */
    var pendingDownloads: String
        get() = prefs.getString(KEY_PENDING_DOWNLOADS, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_PENDING_DOWNLOADS, value).commit()
        }

    /**
     * Gate-held overflow links (v2.95): links that arrived while
     * their engine already held one job (or was busy) and would
     * previously have been silently dropped. Same line format
     * as [pendingDownloads]; drained when the gates open and
     * restored on launch. commit() for the same reason.
     */
    var heldDownloads: String
        get() = prefs.getString(KEY_HELD_DOWNLOADS, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_HELD_DOWNLOADS, value).commit()
        }

    /**
     * Failed download jobs (v2.95), so a failed link can still
     * be retried after the app/process restarts instead of the
     * history vanishing with the process. Format lives in
     * DownloadQueueUx. commit() for the same reason.
     */
    var failedDownloads: String
        get() = prefs.getString(KEY_FAILED_DOWNLOADS, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_FAILED_DOWNLOADS, value).commit()
        }

    /**
     * Pre-download edited metadata (v4.63 slice B): title /
     * artist / album the user confirmed in the preview before
     * the download started, keyed by videoId + exact section
     * so a held/failed/retried job still lands with the edit
     * and another section's copy never receives it. Format
     * lives in SongsMetadataPreview. commit() so the edit is
     * on disk before the job is submitted.
     */
    var pendingEditedMetadata: String
        get() = prefs.getString(KEY_PENDING_EDITED_METADATA, "") ?: ""
        set(value) {
            prefs.edit()
                .putString(KEY_PENDING_EDITED_METADATA, value)
                .commit()
        }

    /**
     * Failed rows evicted by the history cap (v4.24), so
     * the queue screen can say exactly how many oldest
     * retry links were removed instead of losing them
     * silently. Phone-local UI truth; never backed up.
     */
    var failedDroppedCount: Int
        get() = prefs.getInt(KEY_FAILED_DROPPED_COUNT, 0)
            .coerceAtLeast(0)
        set(value) {
            prefs.edit()
                .putInt(
                    KEY_FAILED_DROPPED_COUNT,
                    value.coerceAtLeast(0),
                )
                .commit()
        }

    /** Last played song, for resume + Bluetooth auto-play. -1 = none yet. */
    var lastSongId: Long
        get() = prefs.getLong(KEY_LAST_SONG_ID, -1L)
        set(value) = prefs.edit().putLong(KEY_LAST_SONG_ID, value).apply()

    var lastPositionMs: Long
        get() = prefs.getLong(KEY_LAST_POSITION_MS, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_POSITION_MS, value).apply()

    /**
     * Shuffle choice, remembered across process death (v2.57). The
     * queue order itself carries the shuffle; this flag is what the
     * shuffle button shows and what a restored session re-applies.
     * Default on, matching the player's long-standing default.
     */
    var shuffleEnabled: Boolean
        get() = prefs.getBoolean(KEY_SHUFFLE_ENABLED, true)
        set(value) = prefs.edit()
            .putBoolean(KEY_SHUFFLE_ENABLED, value).apply()

    /**
     * Smart Shuffle (v2.82): shuffled queues spread artists (no
     * back-to-back repeat while another artist remains) and balance
     * categories in mixed playlists. On by default; off restores
     * the plain shuffle. Ordering only — library and audio files
     * are never touched, and section isolation is unchanged.
     */
    var smartShuffleEnabled: Boolean
        get() = prefs.getBoolean(KEY_SMART_SHUFFLE_ENABLED, true)
        set(value) = prefs.edit()
            .putBoolean(KEY_SMART_SHUFFLE_ENABLED, value).apply()

    /**
     * Fixed-seed option (v2.82): when on, every shuffled queue is
     * built with [smartShuffleSeed], so the same library and start
     * track always produce the same order. Off (default) shuffles
     * freshly each time.
     */
    var smartShuffleFixedSeedEnabled: Boolean
        get() = prefs.getBoolean(KEY_SMART_SHUFFLE_FIXED_SEED, false)
        set(value) = prefs.edit()
            .putBoolean(KEY_SMART_SHUFFLE_FIXED_SEED, value).apply()

    /** The fixed seed; matches DEFAULT_SMART_SHUFFLE_SEED initially. */
    var smartShuffleSeed: Long
        get() = prefs.getLong(KEY_SMART_SHUFFLE_SEED, 20261218L)
        set(value) = prefs.edit()
            .putLong(KEY_SMART_SHUFFLE_SEED, value).apply()

    /** The seed to build queues with right now, or null for fresh. */
    val smartShuffleSeedOrNull: Long?
        get() = if (smartShuffleFixedSeedEnabled) smartShuffleSeed else null

    /**
     * Repeat mode (off / one / all as Player.REPEAT_MODE_* ints),
     * remembered across process death (v2.57). An unknown saved
     * value reads as repeat-all, the player's default.
     */
    var playbackRepeatMode: Int
        get() = PlaybackSessionPolicy.sanitizeRepeatMode(
            prefs.getInt(
                KEY_PLAYBACK_REPEAT_MODE,
                PlaybackSessionPolicy.MODE_ALL,
            ),
        )
        set(value) = prefs.edit().putInt(
            KEY_PLAYBACK_REPEAT_MODE,
            PlaybackSessionPolicy.sanitizeRepeatMode(value),
        ).apply()

    /**
     * The saved playback session (v2.57), encoded by
     * [PlaybackSessionPolicy]: last one-section queue, current
     * track, position, repeat, shuffle and section, so reopening
     * the app after process death / force-stop / reboot restores
     * it paused. Empty = no session saved. On-device only, like
     * everything here; it holds song ids, never audio or paths.
     * Reads through the last-good backup slot when the primary
     * snapshot is damaged (v3.72, see savePlaybackSession).
     */
    val playbackSessionRaw: String
        get() = PlaybackSessionPolicy.chooseSnapshotRaw(
            primary = prefs.getString(KEY_PLAYBACK_SESSION, ""),
            primaryChecksum = prefs.getString(
                KEY_PLAYBACK_SESSION_CHECKSUM, "",
            ),
            backup = prefs.getString(
                KEY_PLAYBACK_SESSION_BACKUP, "",
            ),
            backupChecksum = prefs.getString(
                KEY_PLAYBACK_SESSION_BACKUP_CHECKSUM, "",
            ),
        )

    /**
     * Snapshot choice + recovery record (v3.73): when the
     * backup slot saved the queue, or both slots were
     * unusable, persist only `code@time` so Diagnostics can
     * say what happened. No ids, category, checksum or
     * title; never in backup export; clearPlaybackSession
     * deliberately keeps it (the evidence must survive the
     * corrupt-session clear). Dedupe by code so a damaged
     * primary does not rewrite on every launch.
     */
    fun playbackSessionChoice(
        nowMs: Long = System.currentTimeMillis(),
    ): PlaybackSessionPolicy.SnapshotChoice {
        val choice = PlaybackSessionPolicy.chooseSnapshot(
            primary = prefs.getString(KEY_PLAYBACK_SESSION, ""),
            primaryChecksum = prefs.getString(
                KEY_PLAYBACK_SESSION_CHECKSUM, "",
            ),
            backup = prefs.getString(
                KEY_PLAYBACK_SESSION_BACKUP, "",
            ),
            backupChecksum = prefs.getString(
                KEY_PLAYBACK_SESSION_BACKUP_CHECKSUM, "",
            ),
        )
        val code = choice.recoveryCode
        if (code != null) {
            val previous = lastSnapshotRecovery
            if (previous?.first != code) {
                prefs.edit().putString(
                    KEY_SNAPSHOT_RECOVERY,
                    code + "@" + nowMs.coerceAtLeast(0L),
                ).apply()
            }
        }
        return choice
    }

    /** Last recovery `code to timeMs`, or null. Code only. */
    val lastSnapshotRecovery: Pair<String, Long>?
        get() {
            val raw = prefs.getString(
                KEY_SNAPSHOT_RECOVERY, "",
            ).orEmpty()
            val code = raw.substringBefore("@")
            val at = raw.substringAfter("@", "")
                .toLongOrNull() ?: return null
            return if (code.isBlank()) null else code to at
        }

    /**
     * Save [session] and the legacy last-song point in one edit,
     * so the two can never disagree about where playback left off.
     * [synchronous] commits to disk at once (pause / service
     * destroy, where the process may die next); the periodic save
     * while playing uses apply() and the previous snapshot simply
     * survives if the process is killed mid-flush.
     *
     * Atomic recovery (v3.72): the previous intact snapshot
     * rotates into a last-good backup slot (with checksums for
     * both slots) in the SAME edit as the new primary, so the
     * pair can never be half-written relative to each other. A
     * kill/disk-full that damages the primary therefore falls
     * back to the backup on the next read (see
     * [PlaybackSessionPolicy.chooseSnapshotRaw]) instead of
     * losing the queue. A damaged primary is never rotated
     * over a good backup. Returns the commit result when
     * [synchronous] (false = the disk write failed and the
     * previous on-disk snapshot is what survives); the async
     * path returns true once queued, as apply() always did.
     */
    fun savePlaybackSession(
        session: SavedPlaybackSession,
        synchronous: Boolean = false,
    ): Boolean {
        val encoded = PlaybackSessionPolicy.encode(session)
        val previous = prefs.getString(KEY_PLAYBACK_SESSION, "")
        val previousChecksum = prefs.getString(
            KEY_PLAYBACK_SESSION_CHECKSUM, "",
        )
        val editor = prefs.edit()
            .putString(KEY_PLAYBACK_SESSION, encoded)
            .putString(
                KEY_PLAYBACK_SESSION_CHECKSUM,
                PlaybackSessionPolicy.snapshotChecksum(encoded),
            )
            .putLong(
                KEY_LAST_SONG_ID,
                session.queueIds[session.currentIndex],
            )
            .putLong(KEY_LAST_POSITION_MS, session.positionMs)
        if (previous != encoded &&
            PlaybackSessionPolicy.isIntactSnapshot(
                previous, previousChecksum,
            )
        ) {
            editor
                .putString(KEY_PLAYBACK_SESSION_BACKUP, previous)
                .putString(
                    KEY_PLAYBACK_SESSION_BACKUP_CHECKSUM,
                    PlaybackSessionPolicy
                        .snapshotChecksum(previous!!),
                )
        }
        return if (synchronous) {
            editor.commit()
        } else {
            editor.apply()
            true
        }
    }

    /**
     * Drop the saved session (mixed queue started, session expired,
     * or every saved track gone). Both slots and their checksums
     * go in one edit, so a cleared session can never resurrect
     * from the backup. The legacy last-song point is kept:
     * Bluetooth/car default playback still uses it.
     */
    fun clearPlaybackSession(synchronous: Boolean = false) {
        val editor = prefs.edit()
            .remove(KEY_PLAYBACK_SESSION)
            .remove(KEY_PLAYBACK_SESSION_CHECKSUM)
            .remove(KEY_PLAYBACK_SESSION_BACKUP)
            .remove(KEY_PLAYBACK_SESSION_BACKUP_CHECKSUM)
        if (synchronous) editor.commit() else editor.apply()
    }

    /**
     * Queue history (v2.88): the recently played one-section
     * queues, newest first, encoded by [QueueHistoryPolicy].
     * Song ids only, on-device only. Empty = no history yet.
     */
    val queueHistoryRaw: String
        get() = prefs.getString(KEY_QUEUE_HISTORY, "") ?: ""

    /** Decoded history with corrupt/expired entries dropped. */
    fun queueHistory(nowMs: Long): List<QueueHistoryEntry> =
        QueueHistoryPolicy.decode(queueHistoryRaw, nowMs)

    /**
     * Record a played queue at the front of the history. Called
     * wherever the playback session is saved, so every queue
     * that can be restored can also be found again later. The
     * write is skipped when the policy returns the history
     * unchanged (small position drift while playing).
     * [synchronous] commits at once (service destroy).
     */
    fun recordQueueHistory(
        session: SavedPlaybackSession,
        synchronous: Boolean = false,
    ) {
        val current = queueHistory(session.savedAtMs)
        val updated = QueueHistoryPolicy.record(current, session)
        if (updated == current) return
        saveQueueHistory(updated, synchronous)
    }

    /** Persist [history]; empty history removes the key. */
    fun saveQueueHistory(
        history: List<QueueHistoryEntry>,
        synchronous: Boolean = false,
    ) {
        val encoded = QueueHistoryPolicy.encode(history)
        val editor = prefs.edit()
        if (encoded.isEmpty()) {
            editor.remove(KEY_QUEUE_HISTORY)
        } else {
            editor.putString(KEY_QUEUE_HISTORY, encoded)
        }
        if (synchronous) editor.commit() else editor.apply()
    }

    /**
     * Clear the queue history only (user confirmed in the UI).
     * The library, audio files and the live playback session
     * are untouched.
     */
    fun clearQueueHistory() {
        prefs.edit().remove(KEY_QUEUE_HISTORY).apply()
    }

    /**
     * Last time a yt-dlp update COMPLETED (epoch ms, v3.06).
     * Only success stamps this — before v3.06 the attempt
     * itself stamped it, so one failure blocked retries for
     * 24 hours.
     */
    var lastYtdlpUpdateCheck: Long
        get() = prefs.getLong(KEY_YTDLP_UPDATE, 0L)
        set(value) = prefs.edit().putLong(KEY_YTDLP_UPDATE, value).apply()

    /**
     * Last time a yt-dlp update FAILED (epoch ms, 0 = none
     * since the last success). Drives only the short
     * auto-retry backoff; a manual tap ignores it.
     */
    var lastYtdlpUpdateFailure: Long
        get() = prefs.getLong(KEY_YTDLP_UPDATE_FAILURE, 0L)
        set(value) = prefs.edit()
            .putLong(KEY_YTDLP_UPDATE_FAILURE, value).apply()

    /**
     * Consecutive yt-dlp update failures (v3.31): drives
     * the 1h/2h/4h backoff. Reset on success. Device-local
     * only, like the timestamps — never in backup export.
     */
    var ytdlpUpdateFailureCount: Int
        get() = prefs.getInt(KEY_YTDLP_UPDATE_FAILURE_COUNT, 0)
        set(value) = prefs.edit().putInt(
            KEY_YTDLP_UPDATE_FAILURE_COUNT,
            value.coerceIn(0, 99),
        ).apply()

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

    /**
     * Expected SHA-256 + size of the in-flight update APK (v2.56), so a
     * download resumed after the app was killed is still verified
     * against the published checksum before install. Empty/-1 = none;
     * a pending download without them is not trusted and is dropped.
     */
    var updateDownloadSha256: String
        get() = prefs.getString(KEY_UPDATE_DOWNLOAD_SHA256, "") ?: ""
        set(value) = prefs.edit().putString(KEY_UPDATE_DOWNLOAD_SHA256, value).apply()

    var updateDownloadSizeBytes: Long
        get() = prefs.getLong(KEY_UPDATE_DOWNLOAD_SIZE, -1L)
        set(value) = prefs.edit().putLong(KEY_UPDATE_DOWNLOAD_SIZE, value).apply()

    /** Atomic pending-update record (v4.08): never torn. */
    fun saveUpdateDownload(
        id: Long,
        versionCode: Long,
        versionName: String,
        url: String,
        sha256: String,
        sizeBytes: Long,
    ): Boolean = prefs.edit()
        .putLong(KEY_UPDATE_DOWNLOAD_ID, id)
        .putLong(KEY_UPDATE_DOWNLOAD_CODE, versionCode)
        .putString(KEY_UPDATE_DOWNLOAD_NAME, versionName)
        .putString(KEY_UPDATE_DOWNLOAD_URL, url)
        .putString(KEY_UPDATE_DOWNLOAD_SHA256, sha256)
        .putLong(KEY_UPDATE_DOWNLOAD_SIZE, sizeBytes)
        .commit()

    fun clearUpdateDownload(): Boolean {
        // v4.45: no pending record, no gate park —
        // the Wi-Fi wake must never arm for a
        // transfer that no longer exists.
        updateGateParked = false
        return saveUpdateDownload(
            -1L, -1L, "", "", "", -1L,
        )
    }

    /**
     * v4.45: the updater transfer is parked at the
     * Wi-Fi/budget gate (not Later-dismissed), so a
     * WorkManager wake may resume it after process
     * death. Set only by the gate park, cleared by
     * Later, cancel and download start — clearing the
     * park clears its reason in the same write, so a
     * stale reason can never arm a wake for a later
     * park. Device-local only, never in backup export.
     */
    var updateGateParked: Boolean
        get() = prefs.getBoolean(KEY_UPDATE_GATE_PARKED, false)
        set(value) {
            val edit = prefs.edit()
                .putBoolean(KEY_UPDATE_GATE_PARKED, value)
            if (!value) {
                edit.remove(KEY_UPDATE_GATE_PARK_REASON)
            }
            edit.apply()
        }

    /**
     * v4.50: why the updater is gate-parked (Wi-Fi,
     * budget, or both), persisted additively beside
     * [updateGateParked] so a budget-only park arms
     * the daily/monthly boundary wake after process
     * death instead of looping the UNMETERED 60-second
     * backstop into a still-PAUSE budget. A park saved
     * before this key existed reads UNKNOWN (legacy
     * both-wakes arming). Device-local only, never in
     * backup export.
     */
    var updateGateParkReason: GateWakePolicy.UpdaterParkReason
        get() = GateWakePolicy.UpdaterParkReason.decode(
            prefs.getString(KEY_UPDATE_GATE_PARK_REASON, null),
        )
        set(value) = prefs.edit()
            .putString(
                KEY_UPDATE_GATE_PARK_REASON, value.encode(),
            ).apply()

    /**
     * Later snooze (v4.53 Core 2): the version Chief
     * put off with Later and when that pause ends.
     * While it binds, no relaunch, gate wake or
     * foreground resume auto-starts that version's
     * pending transfer; the pending record and the
     * kept .part stay exactly as they are, and a
     * manual Download tap or a newer version ends
     * it at once. Absent keys (a record saved
     * before this existed) read as no snooze, so
     * older pending downloads behave exactly as
     * before. Device-local only, never in backup
     * export. Written with commit(): Later is the
     * last thing before the app may be killed, and
     * an apply() still in flight would resurrect
     * the auto-start Chief just refused.
     */
    val updateLaterSnoozeVersionCode: Long
        get() = prefs.getLong(
            KEY_UPDATE_LATER_SNOOZE_CODE, -1L,
        )
    val updateLaterSnoozeVersionName: String
        get() = prefs.getString(
            KEY_UPDATE_LATER_SNOOZE_NAME, "",
        ) ?: ""
    val updateLaterSnoozeUntilMs: Long
        get() = prefs.getLong(
            KEY_UPDATE_LATER_SNOOZE_UNTIL_MS, 0L,
        )

    /** Save the snooze atomically, never half a pause. */
    fun saveUpdateLaterSnooze(
        versionCode: Long,
        versionName: String,
        untilMs: Long,
    ) {
        prefs.edit()
            .putLong(KEY_UPDATE_LATER_SNOOZE_CODE, versionCode)
            .putString(KEY_UPDATE_LATER_SNOOZE_NAME, versionName)
            .putLong(KEY_UPDATE_LATER_SNOOZE_UNTIL_MS, untilMs)
            .commit()
    }

    /** End any snooze (manual tap / newer version). */
    fun clearUpdateLaterSnooze() {
        prefs.edit()
            .remove(KEY_UPDATE_LATER_SNOOZE_CODE)
            .remove(KEY_UPDATE_LATER_SNOOZE_NAME)
            .remove(KEY_UPDATE_LATER_SNOOZE_UNTIL_MS)
            .commit()
    }

    /**
     * True while the Later snooze binds
     * [versionCode] at [nowMs] (v4.53 Core 2) —
     * the one reading every auto-start path and
     * wake arming shares.
     */
    fun updateLaterSnoozed(
        versionCode: Long,
        nowMs: Long,
    ): Boolean =
        com.offerpk.musicdownloader.update
            .UpdateDownloadPolicy.laterSnoozeActive(
                snoozeVersionCode =
                    updateLaterSnoozeVersionCode,
                snoozeUntilMs = updateLaterSnoozeUntilMs,
                versionCode = versionCode,
                nowMs = nowMs,
            )

    /**
     * In-flight install attempt (v3.49): which verified APK was
     * handed to the system installer, so a process restart can
     * tell "installed" from "silently never completed" instead
     * of forgetting the attempt entirely (the old handoff had
     * no result and no record, so Chief's update failed with
     * no trace). Device-local only, never in backup export.
     * Written with commit() before the session commits: an
     * apply() could still be in flight when Android kills the
     * process for the update itself.
     */
    fun saveInstallAttempt(
        versionCode: Long,
        versionName: String,
        apkUrl: String,
        apkSha256: String,
        apkSizeBytes: Long,
        fileName: String,
        atMs: Long,
    ) {
        prefs.edit()
            .putLong(KEY_INSTALL_ATTEMPT_CODE, versionCode)
            .putString(KEY_INSTALL_ATTEMPT_NAME, versionName)
            .putString(KEY_INSTALL_ATTEMPT_URL, apkUrl)
            .putString(KEY_INSTALL_ATTEMPT_SHA256, apkSha256)
            .putLong(KEY_INSTALL_ATTEMPT_SIZE, apkSizeBytes)
            .putString(KEY_INSTALL_ATTEMPT_FILE, fileName)
            .putLong(KEY_INSTALL_ATTEMPT_AT, atMs)
            .commit()
    }

    fun clearInstallAttempt() {
        prefs.edit()
            .remove(KEY_INSTALL_ATTEMPT_CODE)
            .remove(KEY_INSTALL_ATTEMPT_NAME)
            .remove(KEY_INSTALL_ATTEMPT_URL)
            .remove(KEY_INSTALL_ATTEMPT_SHA256)
            .remove(KEY_INSTALL_ATTEMPT_SIZE)
            .remove(KEY_INSTALL_ATTEMPT_FILE)
            .remove(KEY_INSTALL_ATTEMPT_AT)
            .commit()
    }

    val installAttemptVersionCode: Long
        get() = prefs.getLong(KEY_INSTALL_ATTEMPT_CODE, -1L)
    val installAttemptVersionName: String
        get() = prefs.getString(KEY_INSTALL_ATTEMPT_NAME, "") ?: ""
    val installAttemptUrl: String
        get() = prefs.getString(KEY_INSTALL_ATTEMPT_URL, "") ?: ""
    val installAttemptSha256: String
        get() = prefs.getString(KEY_INSTALL_ATTEMPT_SHA256, "") ?: ""
    val installAttemptSizeBytes: Long
        get() = prefs.getLong(KEY_INSTALL_ATTEMPT_SIZE, -1L)
    val installAttemptFileName: String
        get() = prefs.getString(KEY_INSTALL_ATTEMPT_FILE, "") ?: ""
    val installAttemptAtMs: Long
        get() = prefs.getLong(KEY_INSTALL_ATTEMPT_AT, 0L)

    /**
     * Last install outcome for Diagnostics (v3.49): version +
     * status + the system's own reason, sanitised by the
     * caller. Device-local only, never in backup export.
     */
    var lastInstallResult: String
        get() = prefs.getString(KEY_LAST_INSTALL_RESULT, "") ?: ""
        set(value) = prefs.edit()
            .putString(KEY_LAST_INSTALL_RESULT, value.take(300))
            .apply()

    /**
     * Last save rescue / publish failure for Diagnostics
     * (R1, v3.52): engine, folder kind, free MB and time
     * only — never a path, title or link. Device-local
     * only, never in backup export.
     */
    var lastSaveRecord: String
        get() = prefs.getString(KEY_LAST_SAVE_RECORD, "") ?: ""
        set(value) = prefs.edit()
            .putString(KEY_LAST_SAVE_RECORD, value.take(300))
            .apply()

    // ---- Scheduled auto-backup (v2.59) -------------------------------
    // Device-local schedule state only. None of this is written into
    // a backup document (BackupManager snapshots an explicit field
    // list), and none of it is a secret: a folder URI the user picked
    // plus timestamps/status.

    /** OFF / DAILY / WEEKLY (see AutoBackupFrequency). Default: off. */
    var autoBackupFrequency: String
        get() = prefs.getString(KEY_AUTO_BACKUP_FREQUENCY, "OFF") ?: "OFF"
        set(value) = prefs.edit()
            .putString(KEY_AUTO_BACKUP_FREQUENCY, value).apply()

    /** SAF tree URI of the user-chosen backup folder; "" = none yet. */
    var autoBackupFolderUri: String
        get() = prefs.getString(KEY_AUTO_BACKUP_FOLDER_URI, "") ?: ""
        set(value) = prefs.edit()
            .putString(KEY_AUTO_BACKUP_FOLDER_URI, value).apply()

    /** Display name of that folder, for Settings. */
    var autoBackupFolderName: String
        get() = prefs.getString(KEY_AUTO_BACKUP_FOLDER_NAME, "") ?: ""
        set(value) = prefs.edit()
            .putString(KEY_AUTO_BACKUP_FOLDER_NAME, value).apply()

    /** How many of the app's own auto-backups to keep (3/5/10). */
    var autoBackupKeep: Int
        get() = AutoBackupPlan.sanitizeKeep(
            prefs.getInt(KEY_AUTO_BACKUP_KEEP, AutoBackupPlan.DEFAULT_KEEP),
        )
        set(value) = prefs.edit()
            .putInt(KEY_AUTO_BACKUP_KEEP, AutoBackupPlan.sanitizeKeep(value))
            .apply()

    /** Last successful auto-backup (epoch ms); 0 = never. */
    var autoBackupLastSuccessAt: Long
        get() = prefs.getLong(KEY_AUTO_BACKUP_LAST_SUCCESS, 0L)
        set(value) = prefs.edit()
            .putLong(KEY_AUTO_BACKUP_LAST_SUCCESS, value).apply()

    /** Last auto-backup attempt, success or not (epoch ms). */
    var autoBackupLastAttemptAt: Long
        get() = prefs.getLong(KEY_AUTO_BACKUP_LAST_ATTEMPT, 0L)
        set(value) = prefs.edit()
            .putLong(KEY_AUTO_BACKUP_LAST_ATTEMPT, value).apply()

    /**
     * Theme Studio choices as one encoded line (v2.81). The format
     * is owned by ui.ThemeStudioConfig.encode/decode; the store
     * keeps the raw string so the data layer stays free of UI
     * types. Empty means the factory theme.
     */
    var themeStudioRaw: String
        get() = prefs.getString(KEY_THEME_STUDIO, "") ?: ""
        set(value) = prefs.edit()
            .putString(KEY_THEME_STUDIO, value).apply()

    /** NEVER / SUCCESS / FAILED / PERMISSION_LOST (AutoBackupStatus). */
    /**
     * Undo journal of the last backup restore (v3.08), encoded by
     * RestoreUndoJournalCodec. Empty = nothing to undo. On-device
     * only; never written into a backup document.
     *
     * Legacy home (pre-v3.85): the journal now lives in an
     * atomic file owned by [restoreJournalStore]; this pref is
     * only read once for migration and cleared after the file
     * lands. Nothing new is written here.
     */
    var restoreUndoJournalRaw: String
        get() = prefs.getString(KEY_RESTORE_UNDO_JOURNAL, "") ?: ""
        set(value) {
            prefs.edit()
                .putString(KEY_RESTORE_UNDO_JOURNAL, value).commit()
        }

    /**
     * Journal file + restore in-progress marker (v3.85), in
     * noBackupFilesDir so neither Android cloud backup nor a
     * backup document ever carries them off the phone.
     */
    val restoreJournalStore: RestoreJournalStore by lazy {
        RestoreJournalStore(
            dir = File(noBackupDir, "backup"),
            legacyRead = { restoreUndoJournalRaw },
            legacyClear = { restoreUndoJournalRaw = "" },
        )
    }

    var autoBackupLastStatus: String
        get() = prefs.getString(KEY_AUTO_BACKUP_LAST_STATUS, "NEVER")
            ?: "NEVER"
        set(value) = prefs.edit()
            .putString(KEY_AUTO_BACKUP_LAST_STATUS, value).apply()

    /** Auto-backup failure notice dedupe (v4.30). */
    var autoBackupLastNotifiedStatus: String
        get() = prefs.getString(
            KEY_AUTO_BACKUP_NOTIFIED_STATUS, "",
        ) ?: ""
        set(value) = prefs.edit().putString(
            KEY_AUTO_BACKUP_NOTIFIED_STATUS, value,
        ).apply()

    var autoBackupLastNotifiedAt: Long
        get() = prefs.getLong(KEY_AUTO_BACKUP_NOTIFIED_AT, 0L)
        set(value) = prefs.edit().putLong(
            KEY_AUTO_BACKUP_NOTIFIED_AT, value,
        ).apply()

    /** Favourite radio stations, encoded by ui layer (v3.58).
     *  Saved + backed up; format unchanged since v3.58. */
    /**
     * Podcast language (v3.67 Hissa 5): original voice or Urdu
     * machine translation read aloud. Default: original — Urdu
     * starts only when the user chooses it. In backup/restore.
     */
    var podcastLanguage: PodcastLanguage
        get() = PodcastLanguage.fromStored(
            prefs.getString(KEY_PODCAST_LANGUAGE, null),
        )
        set(value) = prefs.edit()
            .putString(KEY_PODCAST_LANGUAGE, value.stored).apply()

    /** Original voice under the Urdu: muted or kept low. */
    var podcastUrduOriginalVolume: PodcastOriginalVolume
        get() = PodcastOriginalVolume.fromStored(
            prefs.getString(KEY_PODCAST_URDU_VOLUME, null),
        )
        set(value) = prefs.edit()
            .putString(KEY_PODCAST_URDU_VOLUME, value.stored).apply()

    /**
     * Podcast backlog prefetch (v4.37): opt-in, default
     * OFF. When on, each followed show's oldest unplayed,
     * not-yet-downloaded episode may queue by itself —
     * Wi-Fi-only always, under the existing budget /
     * scheduler / storage / flood-cap gates, podcast
     * queue only. Off (the default) queues nothing.
     */
    var podcastBacklogPrefetchEnabled: Boolean
        get() = prefs.getBoolean(
            KEY_PODCAST_BACKLOG_PREFETCH, false,
        )
        set(value) = prefs.edit()
            .putBoolean(KEY_PODCAST_BACKLOG_PREFETCH, value)
            .apply()

    var radioFavouritesRaw: String
        get() = prefs.getString(KEY_RADIO_FAVOURITES, "") ?: ""
        set(value) = prefs.edit()
            .putString(KEY_RADIO_FAVOURITES, value).apply()

    /**
     * Last radio station lists per browse (v3.67), encoded by
     * RadioBrowser's cache codec. A convenience cache only —
     * shown instantly on reopen and as the offline list — so it
     * is deliberately NOT part of backup/restore; favourites
     * above are the user's own data and stay backed up.
     */
    var radioCacheRaw: String
        get() = prefs.getString(KEY_RADIO_CACHE, "") ?: ""
        set(value) = prefs.edit()
            .putString(KEY_RADIO_CACHE, value).apply()

    /**
     * Recently played radio stations (v4.34), newest first,
     * encoded with the same RadioBrowser station codec as
     * favourites and trimmed to its recent cap before encode.
     * A listening convenience on this phone only: deliberately
     * NOT part of backup/restore, so a restored phone starts
     * with no recent list instead of inheriting one.
     */
    var radioRecentRaw: String
        get() = prefs.getString(KEY_RADIO_RECENT, "") ?: ""
        set(value) = prefs.edit()
            .putString(KEY_RADIO_RECENT, value).apply()

    /**
     * Armed duration sleep timer (v4.34): wall-clock deadline
     * plus the total it was armed/extended with, so a process
     * restart can re-arm only while the deadline is still in
     * the future and a clock jump can never stretch the
     * remainder past the total. Device-local only: never in
     * backup/restore (a restored timer must never pause
     * playback on another phone), and end-of-track sleep is
     * never written here at all.
     */
    val sleepTimerDeadlineMs: Long
        get() = prefs.getLong(KEY_SLEEP_TIMER_DEADLINE_MS, 0L)

    /** Total the armed sleep timer was set/extended with. */
    val sleepTimerTotalMs: Long
        get() = prefs.getLong(KEY_SLEEP_TIMER_TOTAL_MS, 0L)

    /**
     * Combined sleep (v4.38): when the duration runs
     * out, finish the current library track before
     * pausing instead of pausing mid-track. Persisted
     * with the deadline/total in the same edit.
     * The flag alone travels in backup/restore
     * (v4.53 Core 4) so the choice survives a phone
     * change; the deadline and total never do, so a
     * restored flag can never arm a timer by itself
     * — only a still-future deadline re-arms, and
     * arming a timer always writes the flag chosen
     * then. Cleared with the timer, and classified
     * in the Playback settings-reset group (the
     * deadline and total themselves stay never-reset
     * armed state).
     */
    val sleepTimerFinishTrack: Boolean
        get() = prefs.getBoolean(
            KEY_SLEEP_TIMER_FINISH_TRACK, false,
        )

    /**
     * Write only the finish-track flag (v4.53 Core
     * 4 restore/undo): deadline and total are not
     * touched, so restoring the choice never arms,
     * extends or cancels a timer on this phone.
     */
    fun saveSleepTimerFinishTrack(finishTrack: Boolean) {
        prefs.edit()
            .putBoolean(
                KEY_SLEEP_TIMER_FINISH_TRACK, finishTrack,
            )
            .apply()
    }

    /** Save deadline + total + flag in one edit, never half a timer. */
    fun saveSleepTimer(
        deadlineMs: Long,
        totalMs: Long,
        finishTrack: Boolean = false,
    ) {
        prefs.edit()
            .putLong(KEY_SLEEP_TIMER_DEADLINE_MS, deadlineMs)
            .putLong(KEY_SLEEP_TIMER_TOTAL_MS, totalMs)
            .putBoolean(
                KEY_SLEEP_TIMER_FINISH_TRACK, finishTrack,
            )
            .apply()
    }

    /** Forget any armed duration sleep timer (all keys). */
    fun clearSleepTimer() {
        prefs.edit()
            .remove(KEY_SLEEP_TIMER_DEADLINE_MS)
            .remove(KEY_SLEEP_TIMER_TOTAL_MS)
            .remove(KEY_SLEEP_TIMER_FINISH_TRACK)
            .apply()
    }

    /** Ambient mixer volumes, encoded "RAIN=50,WIND=20" (v3.58). */
    var ambientVolumesRaw: String
        get() = prefs.getString(KEY_AMBIENT_VOLUMES, "") ?: ""
        set(value) = prefs.edit()
            .putString(KEY_AMBIENT_VOLUMES, value).apply()

    /**
     * Default 100 entries the user hid from the list (v3.67),
     * encoded by [Default100Policy]. Hiding only hides the list
     * entry; a downloaded song and its file are never touched.
     * Travels in backup/restore; an old backup without this field
     * leaves the phone's hidden set alone.
     */
    var default100HiddenIdsRaw: String
        get() = Default100Policy.encodeHidden(
            Default100Policy.decodeHidden(
                prefs.getString(KEY_DEFAULT100_HIDDEN, ""),
            ),
        )
        set(value) = prefs.edit()
            .putString(
                KEY_DEFAULT100_HIDDEN,
                Default100Policy.encodeHidden(
                    Default100Policy.decodeHidden(value),
                ),
            ).apply()

    /** Typed view of [default100HiddenIdsRaw]. */
    var default100HiddenIds: Set<String>
        get() = Default100Policy.decodeHidden(
            prefs.getString(KEY_DEFAULT100_HIDDEN, ""),
        )
        set(value) {
            default100HiddenIdsRaw =
                Default100Policy.encodeHidden(value)
        }

    // ---- v3.59 safe volume booster route defaults (dB, 0 = off) ----
    var boostSpeakerDb: Float
        get() = prefs.getFloat(KEY_BOOST_SPEAKER, 0f)
        set(value) = prefs.edit().putFloat(KEY_BOOST_SPEAKER, value).apply()
    var boostHeadphoneDb: Float
        get() = prefs.getFloat(KEY_BOOST_HEADPHONE, 0f)
        set(value) = prefs.edit().putFloat(KEY_BOOST_HEADPHONE, value).apply()
    var boostCarDb: Float
        get() = prefs.getFloat(KEY_BOOST_CAR, 0f)
        set(value) = prefs.edit().putFloat(KEY_BOOST_CAR, value).apply()

    // ---- v3.59 smart car Bluetooth auto-start ----
    /** Chosen car device address. Device-local only: never backed up. */
    var carDeviceAddress: String
        get() = prefs.getString(KEY_CAR_DEVICE_ADDRESS, "") ?: ""
        set(value) = prefs.edit().putString(KEY_CAR_DEVICE_ADDRESS, value).apply()
    var carDeviceName: String
        get() = prefs.getString(KEY_CAR_DEVICE_NAME, "") ?: ""
        set(value) = prefs.edit().putString(KEY_CAR_DEVICE_NAME, value).apply()
    /** LAST / FAVOURITES / SONGS / NAAT / QAWWALI / PLAYLIST. */
    var carAutoSource: String
        get() = prefs.getString(KEY_CAR_AUTO_SOURCE, "LAST") ?: "LAST"
        set(value) = prefs.edit().putString(KEY_CAR_AUTO_SOURCE, value).apply()
    var carAutoPlaylistId: Long
        get() = prefs.getLong(KEY_CAR_AUTO_PLAYLIST_ID, -1L)
        set(value) = prefs.edit().putLong(KEY_CAR_AUTO_PLAYLIST_ID, value).apply()
    var carAutoPlaylistName: String
        get() = prefs.getString(KEY_CAR_AUTO_PLAYLIST_NAME, "") ?: ""
        set(value) = prefs.edit().putString(KEY_CAR_AUTO_PLAYLIST_NAME, value).apply()
    /** Only start when nothing is playing/paused in a queue. Default on. */
    var carAutoIdleOnly: Boolean
        get() = prefs.getBoolean(KEY_CAR_AUTO_IDLE_ONLY, true)
        set(value) = prefs.edit().putBoolean(KEY_CAR_AUTO_IDLE_ONLY, value).apply()
    var carAutoWindowEnabled: Boolean
        get() = prefs.getBoolean(KEY_CAR_AUTO_WINDOW, false)
        set(value) = prefs.edit().putBoolean(KEY_CAR_AUTO_WINDOW, value).apply()
    var carAutoWindowStartMinute: Int
        get() = prefs.getInt(KEY_CAR_AUTO_WINDOW_START, 6 * 60)
        set(value) = prefs.edit().putInt(KEY_CAR_AUTO_WINDOW_START, value).apply()
    var carAutoWindowEndMinute: Int
        get() = prefs.getInt(KEY_CAR_AUTO_WINDOW_END, 23 * 60)
        set(value) = prefs.edit().putInt(KEY_CAR_AUTO_WINDOW_END, value).apply()
    /** Last auto-start outcome code, shown in Settings (never a path/address). */
    var carAutoLastResult: String
        get() = prefs.getString(KEY_CAR_AUTO_LAST_RESULT, "") ?: ""
        set(value) = prefs.edit().putString(KEY_CAR_AUTO_LAST_RESULT, value).apply()

    /**
     * AI daily songs (v3.63): five style-matched songs a day.
     * On by Chief's order, with Wi-Fi-only guard below and a
     * Settings switch to stop it any time.
     */
    var aiDailySongsEnabled: Boolean
        get() = prefs.getBoolean(KEY_AI_DAILY_SONGS, true)
        set(value) = prefs.edit()
            .putBoolean(KEY_AI_DAILY_SONGS, value).apply()

    /** AI daily songs only on unmetered Wi-Fi. Default on. */
    var aiDailyWifiOnly: Boolean
        get() = prefs.getBoolean(KEY_AI_DAILY_WIFI_ONLY, true)
        set(value) = prefs.edit()
            .putBoolean(KEY_AI_DAILY_WIFI_ONLY, value).apply()

    /**
     * Podcast AI auto-network (v3.71): the daily podcast
     * card may ask Gemini/search by itself when opened.
     * Default on (existing behaviour); off = only a manual
     * tap reaches the network, the offline pick still works.
     */
    var aiPodcastAutoNetworkEnabled: Boolean
        get() = prefs.getBoolean(KEY_AI_PODCAST_AUTO_NETWORK, true)
        set(value) = prefs.edit()
            .putBoolean(KEY_AI_PODCAST_AUTO_NETWORK, value).apply()

    /**
     * AI index auto-network (v3.71): the public GitHub
     * index list may refresh by itself when AI Downloads
     * opens. Default on; off = cached list only until a
     * manual refresh. Nothing is ever uploaded either way.
     */
    var aiIndexAutoNetworkEnabled: Boolean
        get() = prefs.getBoolean(KEY_AI_INDEX_AUTO_NETWORK, true)
        set(value) = prefs.edit()
            .putBoolean(KEY_AI_INDEX_AUTO_NETWORK, value).apply()

    /**
     * Podcast/index automatic traffic on Wi-Fi only
     * (v3.71). Default on, like AI daily songs: automatic
     * Gemini/search/index traffic never spends mobile
     * data; a manual tap is the user's own choice.
     */
    var aiAutoNetworkWifiOnly: Boolean
        get() = prefs.getBoolean(KEY_AI_AUTO_NETWORK_WIFI_ONLY, true)
        set(value) = prefs.edit()
            .putBoolean(KEY_AI_AUTO_NETWORK_WIFI_ONLY, value).apply()

    companion object {
        const val PREFS_NAME = "music-downloader-prefs"
        const val KEY_APP_LANGUAGE = "app_language"
        const val KEY_LIBRARY_SORT = "library_sort"
        const val KEY_BT_AUTOPLAY = "bluetooth_autoplay"
        const val KEY_CAR_OPEN_ON_BT = "car_mode_open_on_bluetooth"
        const val KEY_BT_PERMISSION_ASKED = "bluetooth_permission_asked"
        const val KEY_AUTO_RESUME = "auto_resume"
        const val KEY_HINDI_URDU_ONLY = "hindi_urdu_only"
        const val KEY_DISCOVER_WIFI_ONLY_REFRESH =
            "discover_wifi_only_refresh"
        const val KEY_AUTO_START_SHARE = "auto_start_share_downloads"
        const val KEY_FORMAT = "audio_format"
        const val KEY_QUALITY = "download_quality"
        const val KEY_QUALITY_SONGS = "download_quality_songs"
        const val KEY_QUALITY_NAAT = "download_quality_naat"
        const val KEY_QUALITY_QAWWALI =
            "download_quality_qawwali"
        const val QUALITY_MP3_128 = "mp3_128"
        const val QUALITY_MP3_320 = "mp3_320"
        const val QUALITY_M4A_BEST = "m4a_best"
        const val KEY_LYRICS_GLOBAL_OFFSET_MS = "lyrics_global_offset_ms"
        const val KEY_LYRICS_ALTERNATE_LANGUAGE =
            "lyrics_alternate_language"
        const val KEY_LYRICS_ALTERNATE_VISIBLE =
            "lyrics_alternate_visible"
        const val KEY_LYRICS_FONT_SIZE_SP =
            "lyrics_font_size_sp"
        const val KEY_LYRICS_TALKBACK_ANNOUNCE =
            "lyrics_talkback_announce"
        const val KEY_SLEEP_DIM_ENABLED =
            "sleep_dim_enabled"
        const val KEY_GEMINI_RATE_LIMITED_UNTIL =
            "gemini_rate_limited_until_ms"
        const val KEY_WIFI_ONLY = "wifi_only"
        const val KEY_MAX_CONCURRENT = "max_concurrent"
        const val KEY_AUTO_RETRY = "auto_retry"
        const val KEY_DS_GLOBAL_SPEED = "ds_global_speed_kb_s"
        const val KEY_DS_PER_DOWNLOAD_SPEED = "ds_per_download_speed_kb_s"
        const val KEY_DS_DAILY_BUDGET_MB = "ds_daily_budget_mb"
        const val KEY_DS_MONTHLY_BUDGET_MB = "ds_monthly_budget_mb"
        const val KEY_DS_BUDGET_ACTION = "ds_budget_action"
        const val KEY_DS_WIFI_UNLIMITED = "ds_wifi_unlimited"
        const val KEY_DS_USAGE_DAY_KEY = "ds_usage_day_key"
        const val KEY_DS_USAGE_DAY_BYTES = "ds_usage_day_bytes"
        const val KEY_DS_USAGE_MONTH_KEY = "ds_usage_month_key"
        const val KEY_DS_USAGE_MONTH_BYTES = "ds_usage_month_bytes"
        const val KEY_EQ_ENABLED = "eq_enabled"
        const val KEY_EQ_PRESET = "eq_preset"
        const val KEY_EQ_BANDS = "eq_bands"
        const val KEY_BASS = "bass_boost"
        const val KEY_SURROUND_8D = "surround_8d_bass"
        const val KEY_EQ_AUTO_OUTPUT = "eq_auto_output"
        const val KEY_EQ_ROUTE_PREFIX = "eq_route_preset_"
        const val KEY_EQ_CATEGORY_PREFIX = "eq_category_preset_"
        const val KEY_MUSIC_SPEED = "music_speed"
        const val KEY_SPEED_PREFIX = "music_speed_"
        const val KEY_AUTO_DJ_MODE = "auto_dj_mode"
        const val KEY_AUTO_DJ_SOURCE = "auto_dj_source"
        const val KEY_AUTO_DJ_CROSSFADE = "auto_dj_crossfade_seconds"
        const val KEY_TRANSITION_MODE = "transition_mode"
        const val KEY_FOCUS_DUCK_MODE = "focus_duck_mode"
        const val KEY_BATTERY_GUIDE_SEEN =
            "battery_guide_seen"
        const val KEY_CROSSFADE_SECONDS = "crossfade_seconds"
        const val KEY_CROSSFADE_ALLOW_NAAT_QAWWALI =
            "crossfade_allow_naat_qawwali"
        const val KEY_LOUDNESS_GLOBAL = "loudness_normalization"
        const val KEY_LOUDNESS_CATEGORY_PREFIX = "loudness_category_"
        const val KEY_SCHED_ENABLED = "sched_enabled"
        const val KEY_SCHED_WINDOW_START = "sched_window_start_min"
        const val KEY_SCHED_WINDOW_END = "sched_window_end_min"
        const val KEY_SCHED_QUIET_ENABLED = "sched_quiet_enabled"
        const val KEY_SCHED_QUIET_START = "sched_quiet_start_min"
        const val KEY_SCHED_QUIET_END = "sched_quiet_end_min"
        const val KEY_SCHED_REQUIRE_WIFI = "sched_require_wifi"
        const val KEY_SCHED_REQUIRE_CHARGING = "sched_require_charging"
        const val KEY_SCHED_SCOPE = "sched_scope"
        const val KEY_PENDING_DOWNLOADS = "pending_downloads"
        const val KEY_HELD_DOWNLOADS = "held_downloads"
        const val KEY_FAILED_DOWNLOADS = "failed_downloads"
        const val KEY_FAILED_DROPPED_COUNT =
            "failed_dropped_count"
        const val KEY_PENDING_EDITED_METADATA =
            "pending_edited_metadata"
        const val KEY_RECENT_SEARCHES = "recent_searches"
        const val KEY_SAVED_SEARCHES = "saved_searches"
        const val KEY_SMART_PLAYLISTS = "smart_playlists"
        const val KEY_LISTENING_GOALS = "listening_goals"
        const val KEY_LISTENING_HISTORY = "listening_history"
        const val KEY_LAST_SONG_ID = "last_song_id"
        const val KEY_LAST_POSITION_MS = "last_position_ms"
        const val KEY_SHUFFLE_ENABLED = "playback_shuffle_enabled"
        const val KEY_SMART_SHUFFLE_ENABLED = "playback_smart_shuffle_enabled"
        const val KEY_SMART_SHUFFLE_FIXED_SEED = "playback_smart_shuffle_fixed_seed"
        const val KEY_SMART_SHUFFLE_SEED = "playback_smart_shuffle_seed"
        const val KEY_PLAYBACK_REPEAT_MODE = "playback_repeat_mode"
        const val KEY_PLAYBACK_SESSION = "playback_session"
        const val KEY_PLAYBACK_SESSION_CHECKSUM =
            "playback_session_checksum"
        const val KEY_PLAYBACK_SESSION_BACKUP =
            "playback_session_backup"
        const val KEY_PLAYBACK_SESSION_BACKUP_CHECKSUM =
            "playback_session_backup_checksum"
        const val KEY_SNAPSHOT_RECOVERY = "snapshot_recovery_v1"
        const val KEY_QUEUE_HISTORY = "queue_history_v1"
        const val KEY_YTDLP_UPDATE = "last_ytdlp_update_check"
        const val KEY_YTDLP_UPDATE_FAILURE =
            "last_ytdlp_update_failure"
        const val KEY_YTDLP_UPDATE_FAILURE_COUNT =
            "ytdlp_update_failure_count"
        const val KEY_APP_UPDATE_CHECK = "last_app_update_check"
        const val KEY_UPDATE_DOWNLOAD_ID = "update_download_id"
        const val KEY_UPDATE_DOWNLOAD_CODE = "update_download_version_code"
        const val KEY_UPDATE_DOWNLOAD_NAME = "update_download_version_name"
        const val KEY_UPDATE_DOWNLOAD_URL = "update_download_url"
        const val KEY_UPDATE_DOWNLOAD_SHA256 = "update_download_sha256"
        const val KEY_UPDATE_DOWNLOAD_SIZE = "update_download_size_bytes"
        const val KEY_UPDATE_GATE_PARKED = "update_gate_parked"
        const val KEY_UPDATE_GATE_PARK_REASON =
            "update_gate_park_reason"
        const val KEY_UPDATE_LATER_SNOOZE_CODE =
            "update_later_snooze_version_code"
        const val KEY_UPDATE_LATER_SNOOZE_NAME =
            "update_later_snooze_version_name"
        const val KEY_UPDATE_LATER_SNOOZE_UNTIL_MS =
            "update_later_snooze_until_ms"
        const val KEY_INSTALL_ATTEMPT_CODE = "install_attempt_version_code"
        const val KEY_INSTALL_ATTEMPT_NAME = "install_attempt_version_name"
        const val KEY_INSTALL_ATTEMPT_URL = "install_attempt_url"
        const val KEY_INSTALL_ATTEMPT_SHA256 = "install_attempt_sha256"
        const val KEY_INSTALL_ATTEMPT_SIZE = "install_attempt_size_bytes"
        const val KEY_INSTALL_ATTEMPT_FILE = "install_attempt_file_name"
        const val KEY_INSTALL_ATTEMPT_AT = "install_attempt_at_ms"
        const val KEY_LAST_INSTALL_RESULT = "last_install_result"
        const val KEY_LAST_SAVE_RECORD = "last_save_record"
        const val KEY_AUTO_BACKUP_FREQUENCY = "auto_backup_frequency"
        const val KEY_AUTO_BACKUP_NOTIFIED_STATUS =
            "auto_backup_notified_status"
        const val KEY_AUTO_BACKUP_NOTIFIED_AT =
            "auto_backup_notified_at"
        const val KEY_AUTO_BACKUP_FOLDER_URI = "auto_backup_folder_uri"
        const val KEY_AUTO_BACKUP_FOLDER_NAME = "auto_backup_folder_name"
        const val KEY_AUTO_BACKUP_KEEP = "auto_backup_keep"
        const val KEY_AUTO_BACKUP_LAST_SUCCESS = "auto_backup_last_success"
        const val KEY_AUTO_BACKUP_LAST_ATTEMPT = "auto_backup_last_attempt"
        const val KEY_AUTO_BACKUP_LAST_STATUS = "auto_backup_last_status"
        const val KEY_THEME_STUDIO = "theme_studio_v1"
        const val KEY_RADIO_FAVOURITES = "radio_favourites_v1"
        const val KEY_RADIO_CACHE = "radio_cache_v1"
        const val KEY_RADIO_RECENT = "radio_recent_v1"
        const val KEY_SLEEP_TIMER_DEADLINE_MS =
            "sleep_timer_deadline_ms_v1"
        const val KEY_SLEEP_TIMER_TOTAL_MS =
            "sleep_timer_total_ms_v1"
        const val KEY_SLEEP_TIMER_FINISH_TRACK =
            "sleep_timer_finish_track_v1"
        const val KEY_PODCAST_LANGUAGE = "podcast_language_v1"
        const val KEY_PODCAST_URDU_VOLUME = "podcast_urdu_volume_v1"
        const val KEY_PODCAST_BACKLOG_PREFETCH =
            "podcast_backlog_prefetch_enabled"
        const val KEY_AMBIENT_VOLUMES = "ambient_volumes_v1"
        const val KEY_DEFAULT100_HIDDEN = "default100_hidden_ids_v1"
        const val KEY_RESTORE_UNDO_JOURNAL = "restore_undo_journal_v1"
        const val KEY_BOOST_SPEAKER = "boost_speaker_db"
        const val KEY_BOOST_HEADPHONE = "boost_headphone_db"
        const val KEY_BOOST_CAR = "boost_car_db"
        const val KEY_CAR_DEVICE_ADDRESS = "car_device_address"
        const val KEY_CAR_DEVICE_NAME = "car_device_name"
        const val KEY_CAR_AUTO_SOURCE = "car_auto_source"
        const val KEY_CAR_AUTO_PLAYLIST_ID = "car_auto_playlist_id"
        const val KEY_CAR_AUTO_PLAYLIST_NAME = "car_auto_playlist_name"
        const val KEY_CAR_AUTO_IDLE_ONLY = "car_auto_idle_only"
        const val KEY_CAR_AUTO_WINDOW = "car_auto_window_enabled"
        const val KEY_CAR_AUTO_WINDOW_START = "car_auto_window_start_min"
        const val KEY_CAR_AUTO_WINDOW_END = "car_auto_window_end_min"
        const val KEY_CAR_AUTO_LAST_RESULT = "car_auto_last_result"
        const val KEY_AI_DAILY_SONGS = "ai_daily_songs_enabled"
        const val KEY_AI_DAILY_WIFI_ONLY = "ai_daily_wifi_only"
        const val KEY_AI_PODCAST_AUTO_NETWORK =
            "ai_podcast_auto_network_enabled"
        const val KEY_AI_INDEX_AUTO_NETWORK =
            "ai_index_auto_network_enabled"
        const val KEY_AI_AUTO_NETWORK_WIFI_ONLY =
            "ai_auto_network_wifi_only"
        const val FORMAT_MP3 = "mp3"
        const val FORMAT_M4A = "m4a"
    }
}
