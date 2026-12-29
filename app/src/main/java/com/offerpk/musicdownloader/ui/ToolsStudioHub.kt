package com.offerpk.musicdownloader.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.R

/**
 * Tools & Studio hub + Settings search (v3.32, Gemini P5).
 *
 * Zero deletion: this hub is one more door, never a replacement.
 * Every tool and setting below still lives exactly where it
 * always did (Download tab cards, Library buttons, Now Playing,
 * the equalizer overlay, ...) and those entry points are
 * untouched. The hub only gathers them in one searchable list
 * and routes a tap to the existing screen — it owns no state,
 * stores nothing, and changes no setting by itself.
 *
 * Search is the Settings search: one box over every entry,
 * matching English, Roman Urdu and Urdu-script words through
 * the same normalization as library search
 * ([LibrarySearchText]), so "wifi", "وائی فائی" and "data
 * budget" all find their setting. Songs / Naat / Qawwali
 * isolation is not involved: routing never starts, stops or
 * switches playback.
 */

/** Where a hub row leads — always an existing screen. */
enum class ToolsDestination {
    EQUALIZER,
    DOWNLOADS_QUEUE,
    DIAGNOSTICS,
    LIBRARY_HEALTH,
    STORAGE_ANALYZER,
    CAR_MODE,
    DOWNLOAD_TAB,
    LIBRARY_TAB,
    NOW_PLAYING_OR_LIBRARY,
    REMIX_LAB,
    LIVE_RADIO,
    AMBIENT_MIXER,
    AUTO_DJ,
    AI_HOME,
    PODCAST_TAB,
    // v3.70: Default 100 exact landing (Songs + segment),
    // not just the Library tab.
    DEFAULT100,
    // v3.71: missing search doors. Naat/Qawwali land on
    // exactly that section, Favourites/Playlists on their
    // Library segment, 8D on Now Playing (its toggle), and
    // Podcast on the plain Podcast tab (no language forced;
    // PODCAST_TAB above remains the Urdu landing).
    LIBRARY_NAAT,
    LIBRARY_QAWWALI,
    LIBRARY_FAVOURITES,
    LIBRARY_PLAYLISTS,
    NOW_PLAYING_8D,
    PODCAST_PLAIN,
}

enum class ToolsGroup { STUDIO, TOOLS, SETTINGS }

/**
 * Exact Download-tab anchors (v3.84): every DOWNLOAD_TAB
 * hub entry lands on its own card, not just the tab.
 * Navigation only; landing changes no setting.
 */
enum class DownloadAnchor {
    THEME, BACKUP, WIFI, DATA_SAVER, SCHEDULE, COOKIES,
    QUALITY, AUTO_BACKUP, ENCRYPTED_BACKUP, UPDATE, BATTERY,
    // v4.36: exact landings for the new settings doors.
    LANGUAGE, SMART_SHUFFLE, AUTO_RESUME,
    // v4.37: auto-start share downloads landing.
    AUTO_START_SHARE,
    // v4.39: settings reset hub landing.
    SETTINGS_RESET,
}

object DownloadAnchors {
    private val byEntryId = mapOf(
        "theme" to DownloadAnchor.THEME,
        "backup" to DownloadAnchor.BACKUP,
        "wifi" to DownloadAnchor.WIFI,
        "data_saver" to DownloadAnchor.DATA_SAVER,
        "schedule" to DownloadAnchor.SCHEDULE,
        "cookies" to DownloadAnchor.COOKIES,
        "quality" to DownloadAnchor.QUALITY,
        "auto_backup" to DownloadAnchor.AUTO_BACKUP,
        "encrypted_backup" to DownloadAnchor.ENCRYPTED_BACKUP,
        "update" to DownloadAnchor.UPDATE,
        "battery" to DownloadAnchor.BATTERY,
        "language" to DownloadAnchor.LANGUAGE,
        "smart_shuffle" to DownloadAnchor.SMART_SHUFFLE,
        "auto_resume" to DownloadAnchor.AUTO_RESUME,
        "auto_start_share" to DownloadAnchor.AUTO_START_SHARE,
        "settings_reset" to DownloadAnchor.SETTINGS_RESET,
    )

    fun forEntry(entry: ToolsEntry): DownloadAnchor? =
        if (entry.destination == ToolsDestination.DOWNLOAD_TAB) {
            byEntryId[entry.id]
        } else {
            null
        }
}

data class ToolsEntry(
    val id: String,
    val group: ToolsGroup,
    val destination: ToolsDestination,
    /** Search words: English + Roman Urdu + Urdu script. */
    val keywords: String,
)

object ToolsCatalog {

    val entries: List<ToolsEntry> = listOf(
        // ---- Studio: sound and look ----
        ToolsEntry(
            "equalizer", ToolsGroup.STUDIO,
            ToolsDestination.EQUALIZER,
            "equalizer eq bass treble sound awaz آواز باس",
        ),
        ToolsEntry(
            "remix", ToolsGroup.STUDIO,
            ToolsDestination.REMIX_LAB,
            "remix lab slowed reverb 8d bass lofi nightcore ریمکس",
        ),
        ToolsEntry(
            "radio", ToolsGroup.STUDIO,
            ToolsDestination.LIVE_RADIO,
            "radio live station fm pakistan country world news sports islamic naat punjabi urdu hindi lofi jazz rock pop ریڈیو",
        ),
        ToolsEntry(
            "ambient", ToolsGroup.STUDIO,
            ToolsDestination.AMBIENT_MIXER,
            "ambient rain thunder wind fire noise baarish بارش",
        ),
        ToolsEntry(
            "autodj", ToolsGroup.STUDIO,
            ToolsDestination.AUTO_DJ,
            "auto dj mix bpm tempo crossfade drive party chill raftaar ڈی جے",
        ),
        ToolsEntry(
            "trimmer", ToolsGroup.STUDIO,
            ToolsDestination.LIBRARY_TAB,
            "trim trimmer ringtone cut clip katai کاٹنا رنگ ٹون",
        ),
        ToolsEntry(
            "theme", ToolsGroup.STUDIO,
            ToolsDestination.DOWNLOAD_TAB,
            "theme studio color colour dark light rang rangat تھیم رنگ",
        ),
        ToolsEntry(
            "artwork", ToolsGroup.STUDIO,
            ToolsDestination.LIBRARY_TAB,
            "cover artwork picture image photo tasveer کور تصویر",
        ),
        ToolsEntry(
            "lyrics", ToolsGroup.STUDIO,
            ToolsDestination.NOW_PLAYING_OR_LIBRARY,
            "lyrics words bol alfaaz بول الفاظ",
        ),
        ToolsEntry(
            "bookmarks", ToolsGroup.STUDIO,
            ToolsDestination.NOW_PLAYING_OR_LIBRARY,
            "bookmark bookmarks chapters notes nishan نشان باب",
        ),
        ToolsEntry(
            "sleep", ToolsGroup.STUDIO,
            ToolsDestination.NOW_PLAYING_OR_LIBRARY,
            "sleep timer fade band neend نیند ٹائمر",
        ),
        ToolsEntry(
            "car", ToolsGroup.STUDIO,
            ToolsDestination.CAR_MODE,
            "car mode drive bluetooth gari گاڑی بلوٹوتھ",
        ),
        // ---- Tools: library and downloads care ----
        ToolsEntry(
            "queue", ToolsGroup.TOOLS,
            ToolsDestination.DOWNLOADS_QUEUE,
            "downloads queue waiting failed retry qatar قطار ناکام",
        ),
        ToolsEntry(
            "health", ToolsGroup.TOOLS,
            ToolsDestination.LIBRARY_HEALTH,
            "library health missing duplicate trash sehat صحت کوڑا",
        ),
        ToolsEntry(
            "storage", ToolsGroup.TOOLS,
            ToolsDestination.STORAGE_ANALYZER,
            "storage space cache size jagah جگہ کیش",
        ),
        ToolsEntry(
            "diagnostics", ToolsGroup.TOOLS,
            ToolsDestination.DIAGNOSTICS,
            "diagnostics errors report health score ghalti رپورٹ غلطی",
        ),
        ToolsEntry(
            "backup", ToolsGroup.TOOLS,
            ToolsDestination.DOWNLOAD_TAB,
            "backup restore export import mehfooz بیک اپ بحال",
        ),
        ToolsEntry(
            "smart", ToolsGroup.TOOLS,
            ToolsDestination.LIBRARY_TAB,
            "smart playlist collections goals stats fehrist فہرست ہدف",
        ),
        ToolsEntry(
            "voice", ToolsGroup.TOOLS,
            ToolsDestination.LIBRARY_TAB,
            "voice control speak mic bolna آواز سے بولیں",
        ),
        // ---- Settings: find any setting by name ----
        ToolsEntry(
            "wifi", ToolsGroup.SETTINGS,
            ToolsDestination.DOWNLOAD_TAB,
            "wifi wi fi only mobile data وائی فائی موبائل ڈیٹا",
        ),
        ToolsEntry(
            "data_saver", ToolsGroup.SETTINGS,
            ToolsDestination.DOWNLOAD_TAB,
            "data saver budget limit speed cap bachat بجٹ حد رفتار",
        ),
        ToolsEntry(
            "schedule", ToolsGroup.SETTINGS,
            ToolsDestination.DOWNLOAD_TAB,
            "schedule time window night raat waqt شیڈول وقت رات",
        ),
        ToolsEntry(
            "cookies", ToolsGroup.SETTINGS,
            ToolsDestination.DOWNLOAD_TAB,
            "cookies login sign in age bot کوکیز لاگ ان",
        ),
        ToolsEntry(
            "quality", ToolsGroup.SETTINGS,
            ToolsDestination.DOWNLOAD_TAB,
            "quality bitrate kbps audio mayar معیار",
        ),
        ToolsEntry(
            "auto_backup", ToolsGroup.SETTINGS,
            ToolsDestination.DOWNLOAD_TAB,
            "auto backup automatic daily weekly khudkar خودکار بیک اپ",
        ),
        ToolsEntry(
            "encrypted_backup", ToolsGroup.SETTINGS,
            ToolsDestination.DOWNLOAD_TAB,
            "encrypted backup password lock mehfooz پاس ورڈ خفیہ",
        ),
        ToolsEntry(
            "update", ToolsGroup.SETTINGS,
            ToolsDestination.DOWNLOAD_TAB,
            "update version new check taza اپ ڈیٹ نیا ورژن",
        ),
        ToolsEntry(
            "bluetooth", ToolsGroup.SETTINGS,
            ToolsDestination.CAR_MODE,
            "bluetooth autoplay car connect khud chale بلوٹوتھ خود چلے",
        ),
        ToolsEntry(
            "crossfade", ToolsGroup.SETTINGS,
            ToolsDestination.EQUALIZER,
            "crossfade gapless transition loudness speed raftaar رفتار",
        ),
        // Gemini P6 (v3.33): doors to the new settings; each
        // still lives on its existing screen.
        ToolsEntry(
            "audio_focus", ToolsGroup.SETTINGS,
            ToolsDestination.EQUALIZER,
            "audio focus duck pause call prompt navigation awaz halki کال آواز",
        ),
        ToolsEntry(
            "battery", ToolsGroup.SETTINGS,
            ToolsDestination.DOWNLOAD_TAB,
            "battery optimization background download stop band بیٹری",
        ),
        ToolsEntry(
            "whatsapp_clip", ToolsGroup.STUDIO,
            ToolsDestination.LIBRARY_TAB,
            "whatsapp clip share trim send bhejen واٹس ایپ کلپ",
        ),
        // AI discoverability (v3.69): AI/Gemini/Default 100/
        // Podcast Urdu findable from the hub search.
        ToolsEntry(
            "ai", ToolsGroup.TOOLS,
            ToolsDestination.AI_HOME,
            "ai gemini daily songs daily5 daily 5 key chabi chaabi settings setting review arc source audit tombstone rozana گانے جیمنی چابی سیٹنگز",
        ),
        ToolsEntry(
            "default100", ToolsGroup.TOOLS,
            ToolsDestination.DEFAULT100,
            "default 100 default100 sidhu moose wala gurinder gill urdu indian list fehrist فہرست",
        ),
        ToolsEntry(
            "podcast_urdu", ToolsGroup.TOOLS,
            ToolsDestination.PODCAST_TAB,
            "podcast urdu english listen tarjuma پوڈکاسٹ اردو ترجمہ",
        ),
        // v3.71: Naat / Qawwali / Favourites / Playlists /
        // 8D / Podcast were unfindable from hub search.
        ToolsEntry(
            "naat", ToolsGroup.TOOLS,
            ToolsDestination.LIBRARY_NAAT,
            "naat naats hamd islamic section library نعت حمد",
        ),
        ToolsEntry(
            "qawwali", ToolsGroup.TOOLS,
            ToolsDestination.LIBRARY_QAWWALI,
            "qawwali qawali sufi section library قوالی صوفی",
        ),
        ToolsEntry(
            "favourites", ToolsGroup.TOOLS,
            ToolsDestination.LIBRARY_FAVOURITES,
            "favourites favorites liked pasandeeda dil پسندیدہ",
        ),
        ToolsEntry(
            "playlists", ToolsGroup.TOOLS,
            ToolsDestination.LIBRARY_PLAYLISTS,
            "playlists playlist my libraries fehrist پلے لسٹ فہرست",
        ),
        ToolsEntry(
            "8d", ToolsGroup.STUDIO,
            ToolsDestination.NOW_PLAYING_8D,
            "8d 8 d bass surround headphone headphones spatial آٹھ ڈی",
        ),
        ToolsEntry(
            "podcast", ToolsGroup.TOOLS,
            ToolsDestination.PODCAST_PLAIN,
            "podcast episode episodes subscription subscriptions listen auto download wifi wi-fi cap queue schedule خودکار ڈاؤن لوڈ وائی فائی قطار پوڈکاسٹ قسط",
        ),
        // v4.36: settings doors that search could not
        // find — app language, smart shuffle and
        // auto-resume all live on the Download tab's
        // Settings card, each with its own anchor.
        // English + Roman Urdu + Urdu script keywords,
        // so "language", "zuban" and "زبان" all land.
        ToolsEntry(
            "language", ToolsGroup.SETTINGS,
            ToolsDestination.DOWNLOAD_TAB,
            "language app language english urdu roman phone zuban zabaan زبان اردو انگریزی",
        ),
        ToolsEntry(
            "smart_shuffle", ToolsGroup.SETTINGS,
            ToolsDestination.DOWNLOAD_TAB,
            "smart shuffle seed fixed order artist spread tartib بیج ترتیب شفل",
        ),
        ToolsEntry(
            "auto_resume", ToolsGroup.SETTINGS,
            ToolsDestination.DOWNLOAD_TAB,
            "auto resume session restore last queue position reopen wapas jahan chora بحال آخری قطار",
        ),
        // v4.37: the last settings search could not find —
        // auto-start share (exact anchor on the Download
        // tab), sleep dim and the lyrics TalkBack/size
        // choices (Now Playing / lyrics sheet, as always).
        // English + Roman Urdu + Urdu script keywords.
        ToolsEntry(
            "auto_start_share", ToolsGroup.SETTINGS,
            ToolsDestination.DOWNLOAD_TAB,
            "auto start share shared link download automatically khud shuru share karein شیئر خود شروع لنک ڈاؤن لوڈ",
        ),
        ToolsEntry(
            "sleep_dim", ToolsGroup.SETTINGS,
            ToolsDestination.NOW_PLAYING_OR_LIBRARY,
            "sleep dim screen dark brightness night neend andhera roshni مدھم اسکرین نیند روشنی",
        ),
        ToolsEntry(
            "lyrics_talkback", ToolsGroup.SETTINGS,
            ToolsDestination.NOW_PLAYING_OR_LIBRARY,
            "lyrics talkback read aloud accessibility bol sunayen ٹاک بیک بول سنائیں",
        ),
        // v4.39: settings reset was unfindable from hub
        // search; exact anchor on the reset hub.
        ToolsEntry(
            "settings_reset", ToolsGroup.SETTINGS,
            ToolsDestination.DOWNLOAD_TAB,
            "reset settings undo default first time restore group wapas pehli halat ترتیبات دوبارہ مقرر واپس پہلی حالت",
        ),
        ToolsEntry(
            "lyrics_size", ToolsGroup.SETTINGS,
            ToolsDestination.NOW_PLAYING_OR_LIBRARY,
            "lyrics text size font big small bol size bara chhota سائز بڑا چھوٹا متن بول",
        ),
    )

    /**
     * Entries matching [query] in catalog order. A blank query
     * returns everything (the full hub). Every query word must
     * appear in the entry's keywords or id — any order — or the
     * whole query typed without spaces must appear joined,
     * mirroring library search. Matching only; nothing is
     * stored or changed.
     */
    fun search(query: String): List<ToolsEntry> =
        search(query, emptyMap())

    /**
     * As [search], plus each entry's shown title/subtitle
     * text (resolved by the UI from strings.xml, EN or UR as
     * the phone is set) so searching the exact words on a
     * row finds that row. [titleSubtitleById] is display
     * text only; matching never stores or changes anything.
     */
    fun search(
        query: String,
        titleSubtitleById: Map<String, String>,
    ): List<ToolsEntry> {
        val tokens = LibrarySearchText.tokens(query)
        if (tokens.isEmpty()) return entries
        return entries.filter { entry ->
            val haystack = LibrarySearchText.normalize(
                entry.id.replace('_', ' ') + " " +
                    entry.keywords + " " +
                    titleSubtitleById[entry.id].orEmpty(),
            )
            tokens.all { it in haystack } ||
                tokens.joinToString("") in haystack.replace(" ", "")
        }
    }

    /** Matched entries grouped for display, empty groups dropped. */
    fun grouped(query: String): List<Pair<ToolsGroup, List<ToolsEntry>>> =
        grouped(query, emptyMap())

    fun grouped(
        query: String,
        titleSubtitleById: Map<String, String>,
    ): List<Pair<ToolsGroup, List<ToolsEntry>>> {
        val matched = search(query, titleSubtitleById)
        return ToolsGroup.entries.mapNotNull { group ->
            matched.filter { it.group == group }
                .takeIf { it.isNotEmpty() }
                ?.let { group to it }
        }
    }
}

private fun titleRes(id: String): Int = when (id) {
    "equalizer" -> R.string.tools_equalizer_title
    "remix" -> R.string.tools_remix_title
    "radio" -> R.string.tools_radio_title
    "ambient" -> R.string.tools_ambient_title
    "autodj" -> R.string.tools_autodj_title
    "trimmer" -> R.string.tools_trimmer_title
    "theme" -> R.string.tools_theme_title
    "artwork" -> R.string.tools_artwork_title
    "lyrics" -> R.string.tools_lyrics_title
    "bookmarks" -> R.string.tools_bookmarks_title
    "sleep" -> R.string.tools_sleep_title
    "car" -> R.string.tools_car_title
    "queue" -> R.string.tools_queue_title
    "health" -> R.string.tools_health_title
    "storage" -> R.string.tools_storage_title
    "diagnostics" -> R.string.tools_diagnostics_title
    "backup" -> R.string.tools_backup_title
    "smart" -> R.string.tools_smart_title
    "voice" -> R.string.tools_voice_title
    "wifi" -> R.string.tools_wifi_title
    "data_saver" -> R.string.tools_data_saver_title
    "schedule" -> R.string.tools_schedule_title
    "cookies" -> R.string.tools_cookies_title
    "quality" -> R.string.tools_quality_title
    "auto_backup" -> R.string.tools_auto_backup_title
    "encrypted_backup" -> R.string.tools_encrypted_backup_title
    "update" -> R.string.tools_update_title
    "bluetooth" -> R.string.tools_bluetooth_title
    "crossfade" -> R.string.tools_crossfade_title
    "audio_focus" -> R.string.tools_audio_focus_title
    "battery" -> R.string.tools_battery_title
    "whatsapp_clip" -> R.string.tools_whatsapp_clip_title
    "ai" -> R.string.tools_ai_title
    "default100" -> R.string.tools_default100_title
    "podcast_urdu" -> R.string.tools_podcast_urdu_title
    "naat" -> R.string.tools_naat_title
    "qawwali" -> R.string.tools_qawwali_title
    "favourites" -> R.string.tools_favourites_title
    "playlists" -> R.string.tools_playlists_title
    "8d" -> R.string.tools_8d_title
    "podcast" -> R.string.tools_podcast_title
    // v4.36: the setting's own title, already EN + UR.
    "language" -> R.string.settings_app_language
    "smart_shuffle" -> R.string.settings_smart_shuffle
    "auto_resume" -> R.string.settings_auto_resume
    // v4.37: each setting's own title, already EN + UR.
    "auto_start_share" -> R.string.settings_auto_start_share
    "sleep_dim" -> R.string.sleep_dim_label
    "lyrics_talkback" -> R.string.lyrics_talkback_label
    "lyrics_size" -> R.string.tools_lyrics_size_title
    "settings_reset" -> R.string.settings_reset_title
    else -> R.string.tools_hub_title
}

private fun subtitleRes(id: String): Int = when (id) {
    "equalizer" -> R.string.tools_equalizer_sub
    "remix" -> R.string.tools_remix_sub
    "radio" -> R.string.tools_radio_sub
    "ambient" -> R.string.tools_ambient_sub
    "autodj" -> R.string.tools_autodj_sub
    "trimmer" -> R.string.tools_trimmer_sub
    "theme" -> R.string.tools_theme_sub
    "artwork" -> R.string.tools_artwork_sub
    "lyrics" -> R.string.tools_lyrics_sub
    "bookmarks" -> R.string.tools_bookmarks_sub
    "sleep" -> R.string.tools_sleep_sub
    "car" -> R.string.tools_car_sub
    "queue" -> R.string.tools_queue_sub
    "health" -> R.string.tools_health_sub
    "storage" -> R.string.tools_storage_sub
    "diagnostics" -> R.string.tools_diagnostics_sub
    "backup" -> R.string.tools_backup_sub
    "smart" -> R.string.tools_smart_sub
    "voice" -> R.string.tools_voice_sub
    "wifi" -> R.string.tools_wifi_sub
    "data_saver" -> R.string.tools_data_saver_sub
    "schedule" -> R.string.tools_schedule_sub
    "cookies" -> R.string.tools_cookies_sub
    "quality" -> R.string.tools_quality_sub
    "auto_backup" -> R.string.tools_auto_backup_sub
    "encrypted_backup" -> R.string.tools_encrypted_backup_sub
    "update" -> R.string.tools_update_sub
    "bluetooth" -> R.string.tools_bluetooth_sub
    "crossfade" -> R.string.tools_crossfade_sub
    "audio_focus" -> R.string.tools_audio_focus_sub
    "battery" -> R.string.tools_battery_sub
    "whatsapp_clip" -> R.string.tools_whatsapp_clip_sub
    "ai" -> R.string.tools_ai_sub
    "default100" -> R.string.tools_default100_sub
    "podcast_urdu" -> R.string.tools_podcast_urdu_sub
    "naat" -> R.string.tools_naat_sub
    "qawwali" -> R.string.tools_qawwali_sub
    "favourites" -> R.string.tools_favourites_sub
    "playlists" -> R.string.tools_playlists_sub
    "8d" -> R.string.tools_8d_sub
    "podcast" -> R.string.tools_podcast_sub
    "language" -> R.string.settings_app_language_desc
    "smart_shuffle" -> R.string.settings_smart_shuffle_desc
    "auto_resume" -> R.string.settings_auto_resume_desc
    "auto_start_share" ->
        R.string.settings_auto_start_share_desc
    "sleep_dim" -> R.string.sleep_dim_note
    "lyrics_talkback" -> R.string.lyrics_talkback_note
    "lyrics_size" -> R.string.tools_lyrics_size_sub
    "settings_reset" -> R.string.tools_settings_reset_sub
    else -> R.string.tools_hub_sub
}

private fun groupTitleRes(group: ToolsGroup): Int = when (group) {
    ToolsGroup.STUDIO -> R.string.tools_group_studio
    ToolsGroup.TOOLS -> R.string.tools_group_tools
    ToolsGroup.SETTINGS -> R.string.tools_group_settings
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ToolsStudioScreen(
    onOpen: (ToolsEntry) -> Unit,
    /** False = Now Playing rows explain instead of dumping. */
    hasCurrentSong: Boolean = true,
    modifier: Modifier = Modifier,
    /**
     * Live AI status line for the AI row (on/off, today
     * count, key), computed fresh by the caller each time
     * the hub opens. Null keeps the plain subtitle.
     */
    aiStatusText: String? = null,
    /** Hoisted by caller (v3.85) so hub state survives. */
    hoistedQuery: androidx.compose.runtime.MutableState<String>? =
        null,
    hoistedListState: LazyListState? = null,
    /**
     * Back-to-hub focus restoration (v3.86): entry id to
     * focus on this hub entry, only after an explicit
     * return-to-hub transition. Fresh hub opens pass null
     * so focus never jumps unasked.
     */
    focusEntryId: String? = null,
    focusNonce: Int = 0,
    onFocusConsumed: () -> Unit = {},
) {
    val queryState = hoistedQuery
        ?: rememberSaveable { mutableStateOf("") }
    var query by queryState
    // Transient: a stale assertive message must not replay
    // after process-death restore (v3.85).
    var landingMessage by androidx.compose.runtime.remember {
        mutableStateOf<String?>(null)
    }
    val playSongFirst = stringResource(
        R.string.tools_play_song_first,
    )
    // Scroll position survives rotation / process death
    // (v3.76), like the search text already did.
    val listState = hoistedListState ?: rememberSaveable(
        saver = LazyListState.Saver,
    ) { LazyListState() }
    // Shown title/subtitle of every row, in the phone's
    // language, so search matches the words on the row too.
    val titleSubtitleById = ToolsCatalog.entries.associate { entry ->
        entry.id to stringResource(titleRes(entry.id)) + " " +
            stringResource(subtitleRes(entry.id))
    }
    val groups = ToolsCatalog.grouped(query, titleSubtitleById)
    val cardFocus = remember {
        ToolsCatalog.entries.associate {
            it.id to FocusRequester()
        }
    }
    LaunchedEffect(focusNonce, focusEntryId) {
        if (focusNonce > 0 && focusEntryId != null) {
            // Let the returning list compose first; if the
            // card is filtered out, focus simply stays put.
            kotlinx.coroutines.delay(60)
            runCatching {
                cardFocus[focusEntryId]?.requestFocus()
            }
            onFocusConsumed()
        }
    }
    val matchCount = groups.sumOf { it.second.size }
    val clearLabel = stringResource(R.string.tools_search_clear)
    val configuration = LocalConfiguration.current

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .widthIn(
                    max = (
                        ResponsiveLayout.contentMaxWidthDp(
                            configuration.screenWidthDp,
                        ) ?: Int.MAX_VALUE
                        ).dp,
                ),
            contentPadding = androidx.compose.foundation.layout
                .PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "header") {
                Column(
                    verticalArrangement =
                        Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = stringResource(
                            R.string.tools_hub_title,
                        ),
                        style = MaterialTheme.typography
                            .headlineSmall,
                        modifier = Modifier.semantics {
                            heading()
                        },
                    )
                    Text(
                        text = stringResource(
                            R.string.tools_hub_sub,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = {
                            Text(
                                stringResource(
                                    R.string.tools_search_hint,
                                ),
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Filled.Search,
                                contentDescription = null,
                            )
                        },
                        trailingIcon = if (query.isNotEmpty()) {
                            {
                                IconButton(
                                    onClick = { query = "" },
                                ) {
                                    Icon(
                                        imageVector =
                                            Icons.Filled.Close,
                                        contentDescription =
                                            clearLabel,
                                    )
                                }
                            }
                        } else {
                            null
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            // Always-present polite status node (v3.76): the
            // result count (full hub included) or the empty
            // message is announced on every search change.
            item(key = "status") {
                Text(
                    text = if (groups.isEmpty()) {
                        stringResource(
                            R.string.tools_search_none,
                        )
                    } else {
                        stringResource(
                            R.string.tools_search_count,
                            matchCount,
                        )
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                    modifier = Modifier.semantics {
                        liveRegion = LiveRegionMode.Polite
                    },
                )
            }
            item(key = "landing-message") {
                LiveStatusText(
                    text = landingMessage.orEmpty(),
                    assertive = landingMessage != null,
                )
            }
            if (groups.isEmpty()) {
                item(key = "empty") {
                    Column(
                        verticalArrangement =
                            Arrangement.spacedBy(12.dp),
                    ) {
                        // No dead end: clear the search, or
                        // tap a known word and land on that
                        // row at once.
                        OutlinedButton(
                            onClick = { query = "" },
                            modifier = Modifier
                                .heightIn(min = 48.dp),
                        ) {
                            Text(clearLabel)
                        }
                        Text(
                            text = stringResource(
                                R.string.tools_search_try,
                            ),
                            style = MaterialTheme.typography
                                .bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                        FlowRow(
                            horizontalArrangement =
                                Arrangement.spacedBy(8.dp),
                            verticalArrangement =
                                Arrangement.spacedBy(4.dp),
                        ) {
                            listOf(
                                "wifi" to
                                    R.string.tools_wifi_title,
                                "ai" to R.string.tools_ai_title,
                                "default 100" to
                                    R.string
                                        .tools_default100_title,
                                "podcast urdu" to
                                    R.string
                                        .tools_podcast_urdu_title,
                                "backup" to
                                    R.string.tools_backup_title,
                                "naat" to
                                    R.string.tools_naat_title,
                                "qawwali" to
                                    R.string.tools_qawwali_title,
                                "favourites" to
                                    R.string
                                        .tools_favourites_title,
                                "playlists" to
                                    R.string
                                        .tools_playlists_title,
                                "8d" to R.string.tools_8d_title,
                                "podcast" to
                                    R.string.tools_podcast_title,
                            ).forEach { (word, labelRes) ->
                                AssistChip(
                                    onClick = { query = word },
                                    label = {
                                        Text(
                                            stringResource(
                                                labelRes,
                                            ),
                                        )
                                    },
                                    modifier = Modifier
                                        .heightIn(min = 48.dp),
                                )
                            }
                        }
                    }
                }
            }
            groups.forEach { (group, groupEntries) ->
                item(key = "group:${group.name}") {
                    Text(
                        text = stringResource(
                            groupTitleRes(group),
                        ),
                        style = MaterialTheme.typography
                            .titleMedium,
                        modifier = Modifier.semantics {
                            heading()
                        },
                    )
                }
                items(
                    items = groupEntries,
                    key = { entry -> "entry:${entry.id}" },
                ) { entry ->
                    val title = stringResource(
                        titleRes(entry.id),
                    )
                    val subtitle = stringResource(
                        subtitleRes(entry.id),
                    )
                    val aiStatus = aiStatusText
                        ?.takeIf { entry.id == "ai" }
                    // One TalkBack stop per card (v3.76):
                    // title + subtitle + AI status together,
                    // as a button; the visible texts merge
                    // into it instead of three stops.
                    val cardDescription = listOfNotNull(
                        title, subtitle, aiStatus,
                    ).joinToString(". ")
                    Card(
                        onClick = {
                            if (!hasCurrentSong &&
                                (entry.destination ==
                                    ToolsDestination
                                        .NOW_PLAYING_OR_LIBRARY ||
                                    entry.destination ==
                                    ToolsDestination
                                        .NOW_PLAYING_8D)
                            ) {
                                // Honest stay (v3.81): never a
                                // silent dump on Library.
                                landingMessage = playSongFirst
                            } else {
                                landingMessage = null
                                onOpen(entry)
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .then(
                                cardFocus[entry.id]?.let {
                                    Modifier.focusRequester(it)
                                } ?: Modifier,
                            )
                            .semantics(mergeDescendants = true) {
                                contentDescription =
                                    cardDescription
                                role = Role.Button
                            },
                    ) {
                        Row(
                            verticalAlignment =
                                Alignment.CenterVertically,
                            modifier = Modifier.padding(16.dp),
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(
                                    text = title,
                                    style = MaterialTheme
                                        .typography.titleSmall,
                                )
                                Text(
                                    text = subtitle,
                                    style = MaterialTheme
                                        .typography.bodySmall,
                                    color = MaterialTheme
                                        .colorScheme
                                        .onSurfaceVariant,
                                )
                                if (aiStatus != null) {
                                    Text(
                                        text = aiStatus,
                                        style = MaterialTheme
                                            .typography.bodySmall,
                                        color = MaterialTheme
                                            .colorScheme.primary,
                                    )
                                }
                            }
                            Spacer(
                                modifier = Modifier.width(12.dp),
                            )
                            Text(
                                text = stringResource(
                                    R.string.tools_open,
                                ),
                                style = MaterialTheme.typography
                                    .labelLarge,
                                color = MaterialTheme.colorScheme
                                    .primary,
                            )
                        }
                    }
                }
            }
        }
    }
}
