package com.offerpk.musicdownloader.widget

/**
 * Home-screen Now Playing widget (v2.65): the pure state/action
 * rules, kept free of Android types so they are unit-tested
 * directly (see NowPlayingWidgetStateTest).
 *
 * Hard rules baked in here:
 * - The widget only ever controls the session that already exists.
 *   With no live session every action resolves to
 *   [WidgetCommand.NONE] — a widget tap can never build a queue,
 *   pick a category, or auto-play anything.
 * - There is no queue or category switching from the widget: the
 *   only actions are play/pause, next and previous inside the
 *   current queue, so Songs / Naat / Qawwali isolation is exactly
 *   as the in-app queue left it.
 * - State exists only while the session is live. A stopped/idle
 *   player, an empty queue or a dead process means "no state",
 *   and the widget renders its safe empty face instead of a stale
 *   track.
 * - Remote (http/https) artwork is never fetched for the widget:
 *   only local file/content artwork is shown, everything else
 *   falls back to the placeholder. No network, no wakeups.
 */

/** The three taps the widget offers. Nothing else exists. */
enum class WidgetAction {
    PLAY_PAUSE,
    NEXT,
    PREVIOUS,
}

/** What a tap is allowed to do to the existing session. */
enum class WidgetCommand {
    /** Do nothing — no session, or nowhere to go. Never auto-play. */
    NONE,
    PLAY,
    PAUSE,
    NEXT,

    /**
     * Previous track, or restart the current one when there is no
     * previous (the player's own seek-to-previous behaviour).
     */
    PREVIOUS_OR_RESTART,
}

/**
 * The label shown on the widget. Library tracks carry their real
 * section; streams are labelled as what they are; anything we
 * cannot prove stays [UNKNOWN] instead of guessing a section.
 */
enum class WidgetCategory {
    SONGS,
    NAAT,
    QAWWALI,
    PODCAST,
    PREVIEW,
    UNKNOWN,
}

/** Which truth the widget summary speaks (v4.45). */
enum class WidgetSummaryKind { PLAYING, PAUSED, BUFFERING }

/**
 * One renderable widget face. Null state = the empty face.
 * [isPlaying] is play INTENT (PlayIntentPolicy.showsPause):
 * buffering with playWhenReady is true here, so the face is
 * Pause and a tap pauses — never a Play face over a track
 * that is already on its way. [isBuffering] only refines
 * that intent for the label/summary; it is normalised off
 * whenever intent is paused.
 */
data class NowPlayingWidgetState(
    val mediaId: String,
    val title: String,
    val artist: String,
    val category: WidgetCategory,
    val isPlaying: Boolean,
    val isBuffering: Boolean = false,
    val hasNext: Boolean,
    val hasPrevious: Boolean,
    /** Local artwork (file/content uri string) or null. */
    val artworkUri: String?,
)

object NowPlayingWidgetPolicy {

    /** Media id prefixes for streams (see MediaItemMapper). */
    const val PODCAST_PREFIX = "podcast:"
    const val PREVIEW_PREFIX = "preview:"

    /** Long titles/artists are trimmed before they reach RemoteViews. */
    const val MAX_TEXT_LENGTH = 120

    /**
     * Build the widget state from the live player, or null when
     * there is no session to show: no current item, an empty queue,
     * or a stopped/idle player (e.g. after Stop on a podcast or
     * preview — that track must not linger on the home screen, and
     * Play must not resurrect it).
     */
    fun stateFor(
        mediaId: String?,
        title: String?,
        artist: String?,
        categoryExtra: String?,
        isPlaying: Boolean,
        isBuffering: Boolean = false,
        hasNext: Boolean,
        hasPrevious: Boolean,
        artworkUri: String?,
        queueSize: Int,
        playerIdle: Boolean,
    ): NowPlayingWidgetState? {
        val id = mediaId?.trim().orEmpty()
        if (id.isEmpty() || queueSize <= 0 || playerIdle) return null
        return NowPlayingWidgetState(
            mediaId = id,
            title = cleanText(title),
            artist = cleanText(artist),
            category = categoryFor(id, categoryExtra),
            isPlaying = isPlaying,
            // Buffering only speaks while play intent is on;
            // a paused buffering track reads Paused, face Play.
            isBuffering = isBuffering && isPlaying,
            hasNext = hasNext,
            hasPrevious = hasPrevious,
            artworkUri = localArtworkOrNull(artworkUri),
        )
    }

    /**
     * Category from the media id first (streams are provable from
     * their prefix), then the category extra the mapper stamps on
     * library items. An unrecognised extra is [WidgetCategory.UNKNOWN],
     * never silently Songs.
     */
    fun categoryFor(mediaId: String, categoryExtra: String?): WidgetCategory =
        when {
            mediaId.startsWith(PODCAST_PREFIX) -> WidgetCategory.PODCAST
            mediaId.startsWith(PREVIEW_PREFIX) -> WidgetCategory.PREVIEW
            else -> when (categoryExtra?.trim()?.uppercase()) {
                "SONGS" -> WidgetCategory.SONGS
                "NAAT" -> WidgetCategory.NAAT
                "QAWWALI" -> WidgetCategory.QAWWALI
                // Strict tag (v3.86): PODCAST/PREVIEW are
                // proven by the media-id prefix above only.
                // A library row carrying that extra is
                // corrupt and reads UNKNOWN, never Podcast.
                else -> WidgetCategory.UNKNOWN
            }
        }

    /**
     * Resolve a widget tap against the live session. [state] is the
     * current widget state, or null when no session exists — in
     * which case every tap is [WidgetCommand.NONE]. In particular
     * Play with no session never starts anything: no default queue,
     * no restored session, no category pick.
     */
    fun resolve(action: WidgetAction, state: NowPlayingWidgetState?): WidgetCommand {
        if (state == null) return WidgetCommand.NONE
        return when (action) {
            WidgetAction.PLAY_PAUSE ->
                if (state.isPlaying) WidgetCommand.PAUSE else WidgetCommand.PLAY
            WidgetAction.NEXT ->
                if (state.hasNext) WidgetCommand.NEXT else WidgetCommand.NONE
            WidgetAction.PREVIOUS -> WidgetCommand.PREVIOUS_OR_RESTART
        }
    }

    /**
     * Summary truth (v4.45): playing, paused and buffering
     * are three different sentences. Buffering (play intent
     * on, sound not there yet) never reads "Now playing",
     * and a paused track never does either.
     */
    fun summaryKind(
        state: NowPlayingWidgetState,
    ): WidgetSummaryKind = when {
        state.isBuffering && state.isPlaying ->
            WidgetSummaryKind.BUFFERING
        state.isPlaying -> WidgetSummaryKind.PLAYING
        else -> WidgetSummaryKind.PAUSED
    }

    /**
     * Previous-button truth (v4.43): with no previous track
     * the tap restarts the current one, so the button wears
     * the restart icon/label, never "Previous track".
     */
    fun previousIsRestart(hasPrevious: Boolean): Boolean =
        !hasPrevious

    /**
     * Compact layout threshold (v4.43): at or below this
     * widget width the full layout (56dp artwork + 148dp
     * controls) crushes the title, so the compact layout
     * drops artwork and keeps text + 48dp controls. An
     * unknown width (0, options not reported) keeps the
     * full layout.
     */
    const val COMPACT_MAX_WIDTH_DP = 300

    fun isCompactWidth(minWidthDp: Int): Boolean =
        minWidthDp in 1..COMPACT_MAX_WIDTH_DP

    /**
     * Summary truth (v4.43): a blank artist is omitted from
     * the TalkBack summary instead of leaving an empty
     * "title, , section" gap.
     */
    fun summaryHasArtist(artist: String): Boolean =
        artist.isNotBlank()

    /**
     * Battery guard: the widget is only re-rendered when something
     * visible actually changed. Position ticks, repeat/shuffle
     * flips and other invisible player events never reach the
     * launcher.
     */
    fun shouldUpdate(
        previous: NowPlayingWidgetState?,
        next: NowPlayingWidgetState?,
    ): Boolean = previous != next

    /**
     * Where a widget body tap lands (v4.44): a live track
     * opens Now Playing for that same session; the empty
     * face opens the app only — it must never claim a
     * player exists, and neither tap starts playback.
     */
    fun bodyOpensNowPlaying(
        state: NowPlayingWidgetState?,
    ): Boolean = state != null

    /** Collapse whitespace and cap length; blank becomes "". */
    fun cleanText(raw: String?): String {
        val cleaned = raw.orEmpty().replace(Regex("\\s+"), " ").trim()
        return if (cleaned.length <= MAX_TEXT_LENGTH) {
            cleaned
        } else {
            cleaned.take(MAX_TEXT_LENGTH - 1).trimEnd() + "…"
        }
    }

    /**
     * Only local artwork may be decoded for the widget. A remote
     * thumbnail URL (preview/podcast) returns null so the widget
     * shows the placeholder instead of using the network.
     */
    fun localArtworkOrNull(uri: String?): String? {
        val value = uri?.trim().orEmpty()
        return value.takeIf {
            it.startsWith("file://") || it.startsWith("content://")
        }
    }
}
