package com.offerpk.musicdownloader.widget

import com.offerpk.musicdownloader.playback.PlaybackTapDestination
import com.offerpk.musicdownloader.playback.PlaybackTapRoutingPolicy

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

    /** Set-only favourite (v4.51 Extra). */
    FAVOURITE,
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

    /**
     * Set (never clear) the favourite flag on the
     * playing library track (v4.51 Extra). There is
     * deliberately no unfavourite command: a widget
     * tap can only add, exactly like voice.
     */
    SET_FAVOURITE,
}

/** Favourite-button face (v4.51 Extra). */
enum class WidgetFavouriteFace {
    /** Stream / unknown / no session: no button. */
    HIDDEN,

    /** Library track, not yet a favourite: tappable. */
    ADD,

    /** Already a favourite: shown, disabled. */
    ALREADY,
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
    RADIO,
    PREVIEW,
    UNKNOWN,
}

/** Which truth the widget summary speaks (v4.45). */
enum class WidgetSummaryKind { PLAYING, PAUSED, BUFFERING }

/** Play-face name truth (v4.48 Core 9). */
enum class WidgetPlayLabel { PLAY, RESUME }

/** Next-button name truth (v4.48 Core 9). */
enum class WidgetNextLabel { NEXT, NO_NEXT }

/** Previous-button name truth (v4.53 Enh4). */
enum class WidgetPreviousLabel {
    PREVIOUS, RESTART, NO_PREVIOUS,
}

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
    /**
     * Podcast-internal field name (v4.47 Core 8):
     * MUSIC / PODCAST / ISP / BUSINESS / NEWS / OTHERS,
     * only ever set when [category] is
     * [WidgetCategory.PODCAST]. Null = plain Podcast.
     * It labels the pill "Podcast • field" and never
     * changes the playback category or the queue.
     */
    val podcastCategory: String? = null,
    /**
     * Resume-label truth (v4.49 Enh5): the service
     * sends this one boolean — paused at or past one
     * second — never the position itself, so position
     * ticks cannot churn shouldUpdate. Normalised off
     * while playing (that face is Pause). Paused under
     * one second reads Play, never Resume.
     */
    val isResume: Boolean = false,
    /**
     * AI-download mark (v4.50 Core 9): true only on
     * a proven AI library download. The pill and the
     * TalkBack summary read "Naat • AI"; a non-AI
     * track, and every stream, stays unmarked.
     */
    val isAiDownload: Boolean = false,
    /**
     * Favourite truth (v4.51 Extra): true only on a
     * known-section library track the library row
     * calls a favourite. Streams and unknown rows
     * always read false and show no button.
     */
    val isFavourite: Boolean = false,
)

object NowPlayingWidgetPolicy {

    /** Media id prefixes for streams (see MediaItemMapper). */
    const val PODCAST_PREFIX = "podcast:"
    const val RADIO_PREFIX = "radio:"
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
        /**
         * Raw podcast-field extra (v4.47 Core 8), read
         * from EXTRA_PODCAST_CATEGORY by the service.
         * PlaybackService's two stateFor calls pass
         * calls pass
         * `podcastCategoryExtra = extras?.getString(EXTRA_PODCAST_CATEGORY)`;
         * until then it stays null and the pill reads
         * plain Podcast, which is truthful.
         */
        podcastCategoryExtra: String? = null,
        /** Resume boolean from the service (v4.49). */
        isResume: Boolean = false,
        /**
         * Raw AI stamp (v4.50 Core 9), read from
         * EXTRA_AI_DOWNLOAD by the service. Kept
         * only on a library face — a stream carrying
         * it reads unmarked, never AI.
         */
        aiDownloadExtra: Boolean = false,
        /** Favourite stamp / live row truth (v4.51). */
        favouriteExtra: Boolean = false,
    ): NowPlayingWidgetState? {
        val id = mediaId?.trim().orEmpty()
        if (id.isEmpty() || queueSize <= 0 || playerIdle) return null
        val category = categoryFor(id, categoryExtra)
        return NowPlayingWidgetState(
            mediaId = id,
            title = cleanText(title),
            artist = cleanText(artist),
            category = category,
            isPlaying = isPlaying,
            // Buffering only speaks while play intent is on;
            // a paused buffering track reads Paused, face Play.
            isBuffering = isBuffering && isPlaying,
            hasNext = hasNext,
            hasPrevious = hasPrevious,
            artworkUri = localArtworkOrNull(artworkUri),
            podcastCategory = podcastCategoryFor(
                category, podcastCategoryExtra,
            ),
            isResume = isResume && !isPlaying,
            isAiDownload = aiDownloadFor(
                category, aiDownloadExtra,
            ),
            isFavourite = favouriteFor(
                category, favouriteExtra,
            ),
        )
    }

    /**
     * AI-mark guard (v4.50 Core 9): the stamp is
     * kept only on a library face (a known section
     * or the honest unknown), never on a podcast /
     * radio / preview stream. Unknown stays unknown
     * with its AI mark — never dressed as Songs.
     */
    /**
     * Favourite guard (v4.51 Extra): kept only on a
     * known-section library face. A stream or an
     * unknown-section row carrying the stamp reads
     * not-favourite and shows no button, so a
     * favourite can never be set on content whose
     * section is unproven.
     */
    fun favouriteFor(
        category: WidgetCategory,
        favouriteExtra: Boolean,
    ): Boolean = favouriteExtra && when (category) {
        WidgetCategory.SONGS, WidgetCategory.NAAT,
        WidgetCategory.QAWWALI,
        -> true
        WidgetCategory.PODCAST, WidgetCategory.RADIO,
        WidgetCategory.PREVIEW, WidgetCategory.UNKNOWN,
        -> false
    }

    /** Favourite-button face for [state] (v4.51). */
    fun favouriteFace(
        state: NowPlayingWidgetState?,
    ): WidgetFavouriteFace = when {
        state == null -> WidgetFavouriteFace.HIDDEN
        state.category !in setOf(
            WidgetCategory.SONGS, WidgetCategory.NAAT,
            WidgetCategory.QAWWALI,
        ) -> WidgetFavouriteFace.HIDDEN
        state.isFavourite -> WidgetFavouriteFace.ALREADY
        else -> WidgetFavouriteFace.ADD
    }

    /**
     * Favourite-bar visibility (v4.51 Extra): the
     * full-width bar shows on a library face only
     * when the widget is tall enough to hold it
     * without crushing the title / controls. A
     * known short height hides it; an unknown
     * height (0, options not reported) keeps it,
     * as the default face renders.
     */
    const val FAVOURITE_BAR_MIN_HEIGHT_DP = 104

    /** Favourite bar touch height, both layouts. */
    const val FAVOURITE_BAR_HEIGHT_DP = 48

    /**
     * Height the bar needs at [fontScale] (v4.52
     * Extra): the bar text grows with the system
     * font, so a large-font widget needs a taller
     * home before the bar may show — otherwise it
     * crushes the title it sits under. At or
     * below the default font the v4.51 floor
     * stands exactly.
     */
    fun favouriteBarMinHeightDp(
        fontScale: Float,
    ): Int {
        val extra = if (fontScale > 1f) {
            kotlin.math.ceil(
                FAVOURITE_BAR_HEIGHT_DP *
                    (fontScale - 1f),
            ).toInt()
        } else {
            0
        }
        return FAVOURITE_BAR_MIN_HEIGHT_DP + extra
    }

    fun showFavouriteBar(
        state: NowPlayingWidgetState?,
        minHeightDp: Int,
        fontScale: Float = 1f,
    ): Boolean =
        favouriteFace(state) !=
            WidgetFavouriteFace.HIDDEN &&
            (minHeightDp == 0 ||
                minHeightDp >=
                favouriteBarMinHeightDp(fontScale))

    fun aiDownloadFor(
        category: WidgetCategory,
        aiDownloadExtra: Boolean,
    ): Boolean = aiDownloadExtra && when (category) {
        WidgetCategory.SONGS, WidgetCategory.NAAT,
        WidgetCategory.QAWWALI, WidgetCategory.UNKNOWN,
        -> true
        WidgetCategory.PODCAST, WidgetCategory.RADIO,
        WidgetCategory.PREVIEW,
        -> false
    }

    /**
     * Podcast field guard (v4.47 Core 8): the field is
     * kept only on a proven podcast (media-id prefix)
     * and only when it is one of the six known fields.
     * A library track carrying the extra, a SONGS value
     * or any unknown text reads null — the pill then
     * says plain Podcast, never Songs. Kept in step
     * with PodcastCategoryExtra in MediaItemMapper.
     */
    val PODCAST_FIELDS: Set<String> = setOf(
        "MUSIC", "PODCAST", "ISP", "BUSINESS", "NEWS",
        "OTHERS",
    )

    fun podcastCategoryFor(
        category: WidgetCategory,
        podcastCategoryExtra: String?,
    ): String? {
        if (category != WidgetCategory.PODCAST) return null
        return podcastCategoryExtra?.trim()?.uppercase()
            ?.takeIf { it in PODCAST_FIELDS }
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
            // Live radio truth (v4.49 Enh4): proven by
            // the radio: prefix only, like podcast.
            mediaId.startsWith(RADIO_PREFIX) -> WidgetCategory.RADIO
            mediaId.startsWith(PREVIEW_PREFIX) -> WidgetCategory.PREVIEW
            else -> when (categoryExtra?.trim()?.uppercase()) {
                "SONGS" -> WidgetCategory.SONGS
                "NAAT" -> WidgetCategory.NAAT
                "QAWWALI" -> WidgetCategory.QAWWALI
                // Strict tag (v3.86, radio v4.49):
                // PODCAST/RADIO/PREVIEW are proven by
                // the media-id prefix above only. A
                // library row carrying that extra is
                // corrupt and reads UNKNOWN, never
                // Podcast or Live Radio.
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
            // Set-only (v4.51 Extra): only the ADD
            // face acts. ALREADY is a no-op (never
            // an unfavourite), HIDDEN never acts.
            WidgetAction.FAVOURITE ->
                if (favouriteFace(state) ==
                    WidgetFavouriteFace.ADD
                ) {
                    WidgetCommand.SET_FAVOURITE
                } else {
                    WidgetCommand.NONE
                }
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
     * Previous-button name truth (v4.53 Enh4):
     * with a track loaded, no previous means the
     * tap restarts it (RESTART, as before); on
     * the empty face there is no track to
     * restart and no previous either, so the
     * disabled button says No previous track —
     * never "Previous track" for a button that
     * cannot do it, and never Restart for a
     * track that is not there.
     */
    fun previousLabel(
        hasPrevious: Boolean,
        hasTrack: Boolean,
    ): WidgetPreviousLabel = when {
        hasPrevious -> WidgetPreviousLabel.PREVIOUS
        hasTrack -> WidgetPreviousLabel.RESTART
        else -> WidgetPreviousLabel.NO_PREVIOUS
    }

    /**
     * Play-face name truth (v4.48 Core 9, position
     * truth v4.49 Enh5): Resume only when the service
     * says the paused session sits at or past one
     * second ([NowPlayingWidgetState.isResume]);
     * paused at 0:00 is Play, exactly as Now Playing
     * names it, and the empty face keeps plain Play.
     */
    fun playLabel(
        state: NowPlayingWidgetState?,
    ): WidgetPlayLabel =
        if (state != null && !state.isPlaying &&
            state.isResume
        ) {
            WidgetPlayLabel.RESUME
        } else {
            WidgetPlayLabel.PLAY
        }

    /**
     * Next-button name truth (v4.48 Core 9): a disabled
     * Next must say there is no next track, never wear
     * the plain "Next track" name of a button that
     * cannot do it — same truth as Now Playing's
     * stateDescription and Car Mode's disabled Next.
     */
    fun nextLabel(hasNext: Boolean): WidgetNextLabel =
        if (hasNext) {
            WidgetNextLabel.NEXT
        } else {
            WidgetNextLabel.NO_NEXT
        }

    /**
     * Compact layout threshold (v4.43, widened v4.48
     * Enh3): the full layout spends 236dp before the
     * title (20dp padding + 56dp artwork + 12dp margin +
     * 148dp controls), so at 301-355dp the title was a
     * 65-119dp sliver — a few letters and an ellipsis.
     * Compact (158dp of chrome) now covers up to 355dp;
     * at 356dp the full title earns 120dp and artwork
     * returns. An unknown width (0, options not
     * reported) keeps the full layout, as before.
     */
    const val COMPACT_MAX_WIDTH_DP = 355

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

    /**
     * Where a widget body tap lands (v4.49 Core 10):
     * a library song opens Now Playing, a podcast the
     * Podcast tab, live radio the radio section and a
     * preview its own screen — routed by the media id
     * proof, never by the category label. The empty
     * face (and an unprovable id) opens the app only.
     */
    fun bodyDestination(
        state: NowPlayingWidgetState?,
    ): PlaybackTapDestination =
        if (state == null) {
            PlaybackTapDestination.APP
        } else {
            PlaybackTapRoutingPolicy
                .destinationForMediaId(state.mediaId)
        }

    /**
     * Large-font face (v4.47 Enh3): at a big system font
     * the fixed-height widget cannot hold title + artist
     * + pill without cutting text, so the pill drops
     * first (the TalkBack summary still speaks the
     * section in full) and the artist drops only at a
     * very large font. Title and controls never drop.
     * A non-finite or missing scale reads as normal.
     */
    const val PILL_DROP_FONT_SCALE: Float = 1.3f
    const val ARTIST_DROP_FONT_SCALE: Float = 1.6f

    fun showCategoryPill(fontScale: Float): Boolean =
        !fontScale.isFinite() || fontScale < PILL_DROP_FONT_SCALE

    fun showArtist(fontScale: Float): Boolean =
        !fontScale.isFinite() || fontScale < ARTIST_DROP_FONT_SCALE

    /**
     * Title lines (v4.47 Enh3): a vertically resized
     * widget (the provider now allows vertical resize)
     * earns a second title line instead of ellipsising
     * a long title at one line; the short default
     * height keeps one line so nothing is cut. Unknown
     * height (0) keeps one line.
     */
    const val TWO_LINE_TITLE_MIN_HEIGHT_DP: Int = 110

    fun titleMaxLines(minHeightDp: Int): Int =
        if (minHeightDp >= TWO_LINE_TITLE_MIN_HEIGHT_DP) 2 else 1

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
