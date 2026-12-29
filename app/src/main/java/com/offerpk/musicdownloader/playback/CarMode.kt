package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song

/**
 * Pure car-mode dashboard state (v2.75).
 *
 * The phone dashboard mirrors the Android Auto browse tree that
 * already existed (Songs / Naat / Qawwali, each with its own
 * Favourites / Recent / All list), but with controls sized for a
 * glance and a thumb, no typing anywhere, and labels that say the
 * section out loud so a voice assistant or TalkBack can never
 * confuse "play favourites" in one section with another section.
 *
 * Everything here is side-effect free: the screen renders this
 * state, Bluetooth connect decisions come from [carConnectAction],
 * and playback still goes through the existing section-scoped
 * queue builders. Songs / Naat / Qawwali never mix in a car list
 * or a car queue.
 */

/** Intent extra: open straight into the car dashboard. */
const val EXTRA_OPEN_CAR_MODE =
    "com.offerpk.musicdownloader.extra.OPEN_CAR_MODE"

/**
 * Intent extra (v4.44): open straight into Now Playing.
 * Sent only by the media session activity (notification /
 * lock screen tap while a session lives) and by the
 * home-screen widget body while it shows a live track.
 * Navigation only — it never starts, stops or switches
 * playback, and the empty widget never sends it.
 */
const val EXTRA_OPEN_NOW_PLAYING =
    "com.offerpk.musicdownloader.extra.OPEN_NOW_PLAYING"

/** Which list of the selected section the dashboard shows. */
enum class CarListKind { FAVOURITES, RECENT, ALL }

/** Dashboard selection: one section, one list of that section. */
data class CarDashboardState(
    val section: ContentCategory = ContentCategory.SONGS,
    val listKind: CarListKind = CarListKind.FAVOURITES,
) {
    /** Switching section keeps the list kind (Favourites stays). */
    fun selectSection(section: ContentCategory): CarDashboardState =
        copy(section = section)

    fun selectListKind(listKind: CarListKind): CarDashboardState =
        copy(listKind = listKind)
}

/** Counts shown on the big section / list tabs. */
data class CarSectionCounts(
    val favourites: Int,
    val recent: Int,
    val all: Int,
) {
    fun countFor(listKind: CarListKind): Int = when (listKind) {
        CarListKind.FAVOURITES -> favourites
        CarListKind.RECENT -> recent
        CarListKind.ALL -> all
    }
}

fun carSectionCounts(
    songs: List<Song>,
    section: ContentCategory,
): CarSectionCounts {
    val inSection = sectionSongs(songs, section.name)
    return CarSectionCounts(
        favourites = inSection.count { it.isFavourite },
        recent = minOf(inSection.size, CAR_RECENT_LIMIT),
        all = inSection.size,
    )
}

/**
 * Tracks the dashboard shows for [state]: exactly one section,
 * favourites most-recently-favourited first, recent newest first
 * (capped like Android Auto), all in library order.
 */
fun carVisibleSongs(
    songs: List<Song>,
    state: CarDashboardState,
): List<Song> = when (state.listKind) {
    CarListKind.FAVOURITES ->
        favouriteSectionSongs(songs, state.section.name)
    CarListKind.RECENT ->
        recentSectionSongs(songs, state.section.name)
    CarListKind.ALL -> sectionSongs(songs, state.section.name)
}

/**
 * Where the dashboard opens: the section that is already playing
 * when there is one (opening car mode must never suggest a
 * different section than the music), otherwise Songs when it has
 * tracks, otherwise the first section that does. The list kind
 * opens on Favourites when the section has any, else Recent, else
 * All — never on an empty list while another list has tracks.
 */
fun initialCarState(
    songs: List<Song>,
    currentCategory: String?,
): CarDashboardState {
    val playing = ContentCategory.entries
        .firstOrNull { it.name == currentCategory }
    val section = playing
        ?: ContentCategory.entries.firstOrNull { category ->
            songs.any { it.category == category.name }
        }
        ?: ContentCategory.SONGS
    val counts = carSectionCounts(songs, section)
    val listKind = when {
        counts.favourites > 0 -> CarListKind.FAVOURITES
        counts.recent > 0 -> CarListKind.RECENT
        else -> CarListKind.ALL
    }
    return CarDashboardState(section, listKind)
}

/**
 * The queue a dashboard tap builds: the tapped track first, then
 * the rest of the shown list in shown order. The shown list is
 * re-filtered to the dashboard section here as well, so even a
 * caller handing over the whole mixed library can never put
 * another section into the car queue. A tapped track from a
 * different section than the dashboard shows builds no queue at
 * all — the dashboard only ever plays what it displays.
 */
fun carQueueSongs(
    songs: List<Song>,
    state: CarDashboardState,
    tapped: Song,
): List<Song> {
    if (tapped.category != state.section.name) return emptyList()
    val visible = carVisibleSongs(songs, state)
    val rest = visible.filter { it.id != tapped.id }
    return listOf(tapped) + rest
}

/**
 * Big-control sizes (dp) for the dashboard. Every tappable target
 * is at least [MIN_TOUCH_DP] — well above the 48dp accessibility
 * minimum — so it can be hit with a thumb without looking away
 * from the road for a precise tap.
 */
object CarControlSizes {
    const val MIN_TOUCH_DP = 72

    /** Full-width repeat button under the transport (v3.74). */
    const val REPEAT_BUTTON_HEIGHT_DP = 72
    const val SECTION_TAB_HEIGHT_DP = 76
    const val LIST_TAB_HEIGHT_DP = 72
    const val TRACK_ROW_MIN_HEIGHT_DP = 76
    const val TRANSPORT_BUTTON_DP = 88
    const val PLAY_BUTTON_DP = 104
    const val TRANSPORT_ICON_DP = 44
    const val PLAY_ICON_DP = 56
}

/**
 * The two Bluetooth-connect choices. Both default to off: opening
 * car mode on connect is opt-in, and auto-play happens only when
 * the user has explicitly switched it on. Connecting a car, by
 * itself, never starts music and never opens a screen.
 */
data class CarConnectSettings(
    val openCarModeOnConnect: Boolean = false,
    val autoPlayOnConnect: Boolean = false,
)

/** What a Bluetooth connect event may do. */
enum class CarConnectAction {
    NOTHING,
    OPEN_CAR_MODE,
    AUTO_PLAY,
    OPEN_AND_AUTO_PLAY,
    ;

    val opensCarMode: Boolean
        get() = this == OPEN_CAR_MODE || this == OPEN_AND_AUTO_PLAY

    val autoPlays: Boolean
        get() = this == AUTO_PLAY || this == OPEN_AND_AUTO_PLAY
}

/**
 * Decide a connect event. Only a recognised car counts (earbuds
 * and speakers are not cars — see BluetoothReceiver), and each
 * effect needs its own explicit setting.
 */
fun carConnectAction(
    isCar: Boolean,
    settings: CarConnectSettings,
): CarConnectAction {
    if (!isCar) return CarConnectAction.NOTHING
    return when {
        settings.openCarModeOnConnect && settings.autoPlayOnConnect ->
            CarConnectAction.OPEN_AND_AUTO_PLAY
        settings.openCarModeOnConnect -> CarConnectAction.OPEN_CAR_MODE
        settings.autoPlayOnConnect -> CarConnectAction.AUTO_PLAY
        else -> CarConnectAction.NOTHING
    }
}

/**
 * The already-connected case: the app is opened while the car is
 * connected (or a background activity start was refused). Car
 * mode opens once per launch, only with the explicit setting on.
 * This never auto-plays by itself; playback on open still needs
 * the separate auto-play setting (session restore checks it).
 */
fun carOpenOnLaunch(
    settings: CarConnectSettings,
    isCarConnected: Boolean,
    alreadyOpenedThisLaunch: Boolean,
): Boolean =
    settings.openCarModeOnConnect &&
        isCarConnected &&
        !alreadyOpenedThisLaunch

/** One voice-safe label in English, Roman Urdu and Urdu script. */
data class CarLabel(
    val english: String,
    /**
     * Internal voice matching only (v4.39): never shown
     * on screen and never read by TalkBack — the visible
     * and spoken Urdu is [urduScript], salees aap-form.
     */
    val romanUrdu: String,
    /** Visible + TalkBack Urdu, salees script, aap-form. */
    val urduScript: String,
)

/**
 * Voice-safe labels: every action names its section, so "Play
 * Naat favourites" / "Naat pasandeeda chalayein" can never be
 * mistaken for the Songs or Qawwali list, and transport labels
 * are whole words a voice assistant can match unambiguously.
 * Roman Urdu stays inside for voice matching; what the
 * driver sees and TalkBack reads is English or Urdu
 * script (v4.39), following the app language chosen.
 */
object CarLabels {

    val title = CarLabel("Car Mode", "Car Mode", "کار موڈ")
    val exit = CarLabel(
        "Exit Car Mode", "Car Mode band karein",
        "کار موڈ بند کریں",
    )
    val warning = CarLabel(
        "Do not type while driving. Use only the big buttons, " +
            "or stop the car first.",
        "Driving mein type na karein. Sirf bare button use " +
            "karein, ya pehle gaari rok lein.",
        "ڈرائیونگ کے دوران ٹائپ نہ کریں۔ صرف بڑے بٹن " +
            "استعمال کریں، یا پہلے گاڑی روک لیں۔",
    )
    val play = CarLabel("Play", "Chalayein", "چلائیں")
    val pause = CarLabel("Pause", "Rokein", "روکیں")
    val resume = CarLabel(
        "Resume", "Wahin se chalayein", "وہیں سے چلائیں",
    )
    val next = CarLabel("Next track", "Agla track", "اگلا ٹریک")
    val previous = CarLabel(
        "Previous track", "Pichla track", "پچھلا ٹریک",
    )
    val nowPlaying = CarLabel(
        "Now playing", "Ab chal raha hai", "اب چل رہا ہے",
    )
    val nothingPlaying = CarLabel(
        "Nothing is playing yet",
        "Abhi kuch nahi chal raha",
        "ابھی کچھ نہیں چل رہا",
    )
    val openOnConnect = CarLabel(
        "Open Car Mode when the car connects",
        "Gaari connect ho to Car Mode kholein",
        "گاڑی منسلک ہو تو کار موڈ کھولیں",
    )
    val autoPlayOnConnect = CarLabel(
        "Auto-play when the car connects",
        "Gaari connect ho to khud chalayein",
        "گاڑی منسلک ہو تو خود چلائیں",
    )

    /**
     * Repeat button state (v3.74): the same off / all /
     * one cycle as Now Playing, named in full so a glance
     * (or TalkBack) reads the state the tap will leave,
     * never just "Repeat". Unknown mode values read as
     * off, matching the Now Playing button. Modes are
     * plain ints (see [RepeatCounter]).
     */
    fun repeat(repeatMode: Int): CarLabel = when (repeatMode) {
        RepeatCounter.MODE_ALL ->
            CarLabel(
                "Repeat all", "Saaray dohrayein",
                "تمام دہرائیں",
            )
        RepeatCounter.MODE_ONE ->
            CarLabel(
                "Repeat one", "Ek hi dohrayein",
                "ایک ہی دہرائیں",
            )
        else -> CarLabel(
            "Repeat off", "Dohraana band hai",
            "دہرانا بند ہے",
        )
    }

    fun sectionName(section: ContentCategory): CarLabel =
        when (section) {
            ContentCategory.SONGS ->
                CarLabel("Songs", "Songs", "گانے")
            ContentCategory.NAAT ->
                CarLabel("Naat", "Naat", "نعت")
            ContentCategory.QAWWALI ->
                CarLabel("Qawwali", "Qawwali", "قوالی")
        }

    /** "Show Naat" / "Naat dikhayein" — a tab, never a play command. */
    fun sectionTab(section: ContentCategory): CarLabel {
        val name = sectionName(section)
        return CarLabel(
            "Show ${name.english}",
            "${name.romanUrdu} dikhayein",
            "${name.urduScript} دکھائیں",
        )
    }

    /** "Naat favourites" / "Naat pasandeeda", and so on. */
    fun listName(
        section: ContentCategory,
        listKind: CarListKind,
    ): CarLabel {
        val name = sectionName(section)
        return when (listKind) {
            CarListKind.FAVOURITES -> CarLabel(
                "${name.english} favourites",
                "${name.romanUrdu} pasandeeda",
                "${name.urduScript} پسندیدہ",
            )
            CarListKind.RECENT -> CarLabel(
                "Recent ${name.english}",
                "Haaliya ${name.romanUrdu}",
                "حالیہ ${name.urduScript}",
            )
            CarListKind.ALL -> CarLabel(
                "All ${name.english}",
                "Saaray ${name.romanUrdu}",
                "تمام ${name.urduScript}",
            )
        }
    }

    /** "Play Naat favourites" / "Naat pasandeeda chalayein". */
    fun playList(
        section: ContentCategory,
        listKind: CarListKind,
    ): CarLabel {
        val list = listName(section, listKind)
        return CarLabel(
            "Play ${list.english}",
            "${list.romanUrdu} chalayein",
            "${list.urduScript} چلائیں",
        )
    }

    /** "Play Naat: <title>" / "Naat chalayein: <title>". */
    fun playTrack(section: ContentCategory, title: String): CarLabel {
        val name = sectionName(section)
        val cleanTitle = title.trim().ifEmpty { "track" }
        return CarLabel(
            "Play ${name.english}: $cleanTitle",
            "${name.romanUrdu} chalayein: $cleanTitle",
            "${name.urduScript} چلائیں: $cleanTitle",
        )
    }

    /** "Pause Naat: <title>" — the current track, playing. */
    fun pauseTrack(section: ContentCategory, title: String): CarLabel {
        val name = sectionName(section)
        val cleanTitle = title.trim().ifEmpty { "track" }
        return CarLabel(
            "Pause ${name.english}: $cleanTitle",
            "${name.romanUrdu} rokein: $cleanTitle",
            "${name.urduScript} روکیں: $cleanTitle",
        )
    }

    /** "Resume Naat: <title>" — the current track, paused. */
    fun resumeTrack(section: ContentCategory, title: String): CarLabel {
        val name = sectionName(section)
        val cleanTitle = title.trim().ifEmpty { "track" }
        return CarLabel(
            "Resume ${name.english}: $cleanTitle",
            "${name.romanUrdu} wahin se chalayein: $cleanTitle",
            "${name.urduScript} وہیں سے چلائیں: $cleanTitle",
        )
    }
}

/**
 * What tapping a car track row really does (v4.41),
 * so the TalkBack label and the action can never
 * disagree: the current track toggles (Pause while
 * playing, Resume while paused — never a restart
 * dressed as Play), any other track plays its queue.
 */
enum class CarTrackAction { PLAY, PAUSE, RESUME }

object CarTrackActionPolicy {
    fun action(
        isCurrent: Boolean,
        isPlaying: Boolean,
    ): CarTrackAction = when {
        isCurrent && isPlaying -> CarTrackAction.PAUSE
        isCurrent -> CarTrackAction.RESUME
        else -> CarTrackAction.PLAY
    }

    /** Label for [action] on [title] in [section]. */
    fun label(
        action: CarTrackAction,
        section: ContentCategory,
        title: String,
    ): CarLabel = when (action) {
        CarTrackAction.PLAY -> CarLabels.playTrack(section, title)
        CarTrackAction.PAUSE -> CarLabels.pauseTrack(section, title)
        CarTrackAction.RESUME ->
            CarLabels.resumeTrack(section, title)
    }

    /**
     * Now-playing transport button truth (v4.41): a
     * paused current track resumes, it does not
     * "play" from nowhere; nothing current is Play.
     */
    fun transportAction(
        hasCurrent: Boolean,
        isPlaying: Boolean,
    ): CarTrackAction = when {
        hasCurrent && isPlaying -> CarTrackAction.PAUSE
        hasCurrent -> CarTrackAction.RESUME
        else -> CarTrackAction.PLAY
    }
}

/**
 * Car layout for landscape / short-height windows
 * (v4.41): the transport card moves directly under
 * the header so Pause/Next are reachable without
 * scrolling past warning, Auto-DJ, voice and tabs.
 * Portrait (including 360dp) keeps the exact old
 * order. Touch targets never shrink either way —
 * every size stays at or above
 * [CarControlSizes.MIN_TOUCH_DP].
 */
object CarLayoutPolicy {
    /** At/below this height the old order buries transport. */
    const val SHORT_HEIGHT_DP = 480

    fun transportFirst(
        screenWidthDp: Int,
        screenHeightDp: Int,
    ): Boolean =
        screenHeightDp in 1..SHORT_HEIGHT_DP ||
            (screenWidthDp > screenHeightDp &&
                screenHeightDp > 0)
}

/**
 * Car tab fit (v4.40): three tabs across a 360dp
 * phone leave ~104dp each; the default button
 * padding + 20sp bold clipped "Qawwali" and the
 * Urdu labels. Narrow screens (or a large font
 * scale) step the tab fonts down and the content
 * padding in; wide screens keep the big car sizes.
 * Touch heights never shrink.
 */
object CarTabLayoutPolicy {
    data class Sizes(
        val sectionFontSp: Int,
        val sectionCountSp: Int,
        val listFontSp: Int,
        val listCountSp: Int,
        val contentPaddingDp: Int,
    )

    fun sizes(
        screenWidthDp: Int,
        fontScale: Float,
    ): Sizes {
        val tight = screenWidthDp <= 380 ||
            fontScale >= 1.3f
        val veryTight = screenWidthDp <= 340 ||
            fontScale >= 1.6f
        return when {
            veryTight -> Sizes(15, 12, 13, 12, 4)
            tight -> Sizes(17, 13, 15, 13, 8)
            else -> Sizes(20, 14, 17, 14, 16)
        }
    }
}

/**
 * Car one-tap Auto-DJ truth (v4.45): while the playable
 * file check is still running, or the shown section has
 * no playable track, Auto-DJ is disabled WITH its reason
 * — a live-looking button that silently does nothing is
 * the worst answer while driving. The pool is the shown
 * section only; an unknown stored section is never pooled
 * into Songs (or anywhere).
 */
object CarAutoDjPolicy {

    enum class DisabledReason { CHECKING, EMPTY_SECTION }

    /** Strict section pool: unknown stored values stay out. */
    fun pool(
        songs: List<Song>,
        section: ContentCategory,
    ): List<Song> = songs.filter {
        ContentCategory.isInSection(it.category, section)
    }

    /**
     * Why Auto-DJ cannot start right now, or null when it
     * can. Checking wins over empty: before the first file
     * check lands the section is not known empty yet.
     */
    fun disabledReason(
        checkingTracks: Boolean,
        poolSize: Int,
    ): DisabledReason? = when {
        checkingTracks -> DisabledReason.CHECKING
        poolSize <= 0 -> DisabledReason.EMPTY_SECTION
        else -> null
    }
}
