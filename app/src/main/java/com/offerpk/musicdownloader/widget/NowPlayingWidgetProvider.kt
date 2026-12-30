package com.offerpk.musicdownloader.widget

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.view.View
import android.widget.RemoteViews
import com.offerpk.musicdownloader.MainActivity
import com.offerpk.musicdownloader.data.AppLanguageContext
import com.offerpk.musicdownloader.playback.EXTRA_OPEN_NOW_PLAYING
import com.offerpk.musicdownloader.playback.EXTRA_PLAYBACK_TAP_DESTINATION
import com.offerpk.musicdownloader.playback.PlaybackTapDestination
import com.offerpk.musicdownloader.R
import java.io.File

/**
 * Bridge between the live [com.offerpk.musicdownloader.playback.PlaybackService]
 * session and the home-screen widget (v2.65).
 *
 * The state lives only in memory, in the same process as the
 * playback service. That is deliberate:
 * - A widget tap reaches the existing session directly. It never
 *   binds/starts the service and never goes through a
 *   MediaController, so it cannot trigger the empty-queue default
 *   queue or playback resumption — with no session a tap is a
 *   no-op and the widget shows its empty face.
 * - Nothing is persisted, so a dead process cannot leave a stale
 *   "now playing" behind: the next process start (app open, widget
 *   update, any broadcast) renders the empty face until a real
 *   session publishes state again.
 * - Updates are event-driven only (track change, play/pause,
 *   queue change, service destroy). There is no periodic widget
 *   update (`updatePeriodMillis=0`), no polling and no wake lock,
 *   and unchanged states are dropped before they reach the
 *   launcher (see [NowPlayingWidgetPolicy.shouldUpdate]).
 */
object NowPlayingWidgetBridge {

    @Volatile
    private var handler: ((WidgetAction) -> Unit)? = null

    @Volatile
    private var state: NowPlayingWidgetState? = null

    /** The service registers itself while its session is alive. */
    fun register(actionHandler: (WidgetAction) -> Unit) {
        handler = actionHandler
    }

    /** Service going away: drop the handler and clear the widget. */
    fun unregister(context: Context) {
        handler = null
        publish(context, null)
    }

    fun currentState(): NowPlayingWidgetState? = state

    fun hasLiveSession(): Boolean = handler != null && state != null

    /**
     * Publish a new face. Identical states are ignored so player
     * events that change nothing visible cost no launcher update.
     */
    fun publish(context: Context, next: NowPlayingWidgetState?) {
        if (!NowPlayingWidgetPolicy.shouldUpdate(state, next)) return
        state = next
        NowPlayingWidgetProvider.renderAll(context.applicationContext, next)
    }

    /**
     * Re-render the current face even though the track state
     * did not change (v4.44): the app language was just
     * saved or restored, so every widget string must follow
     * it at once instead of waiting for the next track
     * change. The [NowPlayingWidgetPolicy.shouldUpdate]
     * guard on ordinary publishes stays exactly as it was;
     * this is only for the language-change moment.
     */
    fun forceRender(context: Context) {
        NowPlayingWidgetProvider.renderAll(
            context.applicationContext, state,
        )
    }

    /**
     * Process-start stale sweep: a fresh process has no live
     * session yet, so any face the launcher still shows from a
     * previous process is stale and is cleared. If a session
     * starts right after (e.g. Bluetooth autoplay), it publishes
     * its real state over this.
     */
    fun clearStaleOnProcessStart(context: Context) {
        if (handler == null) publish(context, null)
    }

    /**
     * A widget tap. Returns false when there is no live session —
     * the caller then re-renders the empty face and nothing plays.
     */
    fun handle(action: WidgetAction): Boolean {
        val liveHandler = handler ?: return false
        if (state == null) return false
        liveHandler(action)
        return true
    }
}

/**
 * Home-screen Now Playing widget: current track, artwork, section
 * label (Songs / Naat / Qawwali, or Podcast / Live Radio /
 * Preview for streams) and play-pause / next / previous for the
 * existing session only. Tapping the body opens that session's
 * own face (v4.49: Now Playing / Podcast tab / radio section /
 * preview screen) and the app only on the empty face; there is
 * no queue or category switching here.
 */
class NowPlayingWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        // Render whatever the live session last published. In a
        // fresh process that is null, which clears any stale face
        // the launcher kept from before the process died.
        val state = NowPlayingWidgetBridge.currentState()
        for (id in appWidgetIds) {
            appWidgetManager.updateAppWidget(
                id,
                buildViews(
                    context, state,
                    compact = isCompact(appWidgetManager, id),
                    minHeightDp = minHeightDp(
                        appWidgetManager, id,
                    ),
                ),
            )
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: android.os.Bundle?,
    ) {
        // Resized across the compact threshold (v4.43):
        // re-render this widget in the layout its new
        // width needs, same live state.
        appWidgetManager.updateAppWidget(
            appWidgetId,
            buildViews(
                context,
                NowPlayingWidgetBridge.currentState(),
                compact = isCompact(appWidgetManager, appWidgetId),
                minHeightDp = minHeightDp(
                    appWidgetManager, appWidgetId,
                ),
            ),
        )
    }

    private fun isCompact(
        manager: AppWidgetManager,
        appWidgetId: Int,
    ): Boolean = NowPlayingWidgetPolicy.isCompactWidth(
        manager.getAppWidgetOptions(appWidgetId)
            ?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)
            ?: 0,
    )

    private fun minHeightDp(
        manager: AppWidgetManager,
        appWidgetId: Int,
    ): Int = manager.getAppWidgetOptions(appWidgetId)
        ?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT)
        ?: 0

    override fun onReceive(context: Context, intent: Intent) {
        val action = when (intent.action) {
            ACTION_PLAY_PAUSE -> WidgetAction.PLAY_PAUSE
            ACTION_NEXT -> WidgetAction.NEXT
            ACTION_PREVIOUS -> WidgetAction.PREVIOUS
            ACTION_FAVOURITE -> WidgetAction.FAVOURITE
            else -> null
        }
        if (action == null) {
            super.onReceive(context, intent)
            return
        }
        // Only the existing session is controlled. No session =
        // no-op (never auto-play); re-render the empty face so a
        // stale track cannot sit there looking playable.
        if (!NowPlayingWidgetBridge.handle(action)) {
            renderAll(context, null)
        }
    }

    companion object {
        const val ACTION_PLAY_PAUSE =
            "com.offerpk.musicdownloader.widget.PLAY_PAUSE"
        const val ACTION_NEXT =
            "com.offerpk.musicdownloader.widget.NEXT"
        const val ACTION_PREVIOUS =
            "com.offerpk.musicdownloader.widget.PREVIOUS"
        const val ACTION_FAVOURITE =
            "com.offerpk.musicdownloader.widget.FAVOURITE"

        /** Artwork is decoded down to this size before RemoteViews. */
        private const val ARTWORK_MAX_PX = 192

        fun renderAll(context: Context, state: NowPlayingWidgetState?) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(
                ComponentName(context, NowPlayingWidgetProvider::class.java),
            )
            if (ids.isEmpty()) return
            for (id in ids) {
                val options = manager.getAppWidgetOptions(id)
                val compact = NowPlayingWidgetPolicy.isCompactWidth(
                    options?.getInt(
                        AppWidgetManager
                            .OPTION_APPWIDGET_MIN_WIDTH,
                    ) ?: 0,
                )
                val minHeightDp = options?.getInt(
                    AppWidgetManager
                        .OPTION_APPWIDGET_MIN_HEIGHT,
                ) ?: 0
                manager.updateAppWidget(
                    id,
                    buildViews(
                        context, state, compact, minHeightDp,
                    ),
                )
            }
        }

        private fun buildViews(
            context: Context,
            state: NowPlayingWidgetState?,
            compact: Boolean = false,
            minHeightDp: Int = 0,
        ): RemoteViews {
            // v4.39: the receiver context follows the
            // phone; every widget string follows the app
            // language the user chose instead.
            val localized = AppLanguageContext.wrap(context)
            val views = RemoteViews(
                context.packageName,
                if (compact) {
                    R.layout.widget_now_playing_compact
                } else {
                    R.layout.widget_now_playing
                },
            )

            // Body tap (v4.44, routed v4.49 Core 10):
            // a live session opens its own face — a
            // library song Now Playing, a podcast the
            // Podcast tab, live radio the radio
            // section, a preview its screen — and the
            // empty face opens the app only. Navigation
            // only either way — a body tap never starts
            // playback. Distinct request codes per
            // destination, because PendingIntent
            // identity ignores extras: faces must never
            // overwrite each other's destination.
            val opensPlayer = NowPlayingWidgetPolicy
                .bodyOpensNowPlaying(state)
            val destination = NowPlayingWidgetPolicy
                .bodyDestination(state)
            val openApp = PendingIntent.getActivity(
                context,
                when (destination) {
                    PlaybackTapDestination.APP -> 0
                    PlaybackTapDestination.NOW_PLAYING -> 4
                    PlaybackTapDestination.PODCAST -> 5
                    PlaybackTapDestination.RADIO -> 6
                    PlaybackTapDestination.PREVIEW -> 7
                },
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP
                    if (opensPlayer) {
                        putExtra(EXTRA_OPEN_NOW_PLAYING, true)
                        putExtra(
                            EXTRA_PLAYBACK_TAP_DESTINATION,
                            destination.extraValue,
                        )
                    }
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            views.setOnClickPendingIntent(R.id.widget_root, openApp)

            views.setOnClickPendingIntent(
                R.id.widget_play,
                actionIntent(context, ACTION_PLAY_PAUSE, 1),
            )
            views.setOnClickPendingIntent(
                R.id.widget_pause,
                actionIntent(context, ACTION_PLAY_PAUSE, 1),
            )
            views.setOnClickPendingIntent(
                R.id.widget_next,
                actionIntent(context, ACTION_NEXT, 2),
            )
            views.setOnClickPendingIntent(
                R.id.widget_previous,
                actionIntent(context, ACTION_PREVIOUS, 3),
            )
            // Set-only favourite bar (v4.51 Extra):
            // its own broadcast, distinct request
            // code; visibility / enabled below.
            views.setOnClickPendingIntent(
                R.id.widget_favourite,
                actionIntent(context, ACTION_FAVOURITE, 8),
            )

            if (state == null) {
                // Safe empty state: no track, controls disabled,
                // nothing here can start playback.
                views.setTextViewText(
                    R.id.widget_title,
                    localized.getString(R.string.widget_empty_title),
                )
                views.setTextViewText(
                    R.id.widget_artist,
                    localized.getString(R.string.widget_empty_hint),
                )
                views.setViewVisibility(R.id.widget_category, View.GONE)
                views.setImageViewResource(
                    R.id.widget_artwork,
                    R.mipmap.ic_launcher,
                )
                views.setViewVisibility(R.id.widget_play, View.VISIBLE)
                views.setViewVisibility(R.id.widget_pause, View.GONE)
                // Empty-face names (v4.48 Core 9, v4.53
                // Enh4): plain Play (nothing to
                // resume), No next track on the
                // disabled Next and No previous track
                // on the disabled Previous — a
                // previous live face's Resume / Next /
                // Previous description must never
                // linger here. API 26-30 limit:
                // RemoteViews.setContentDescription
                // needs API 31, so on older versions
                // these buttons keep the layout's
                // static Play / Previous / Next names
                // (disabled state still shows); the
                // summary and title stay truthful.
                setDescription(
                    views, R.id.widget_play,
                    localized.getString(R.string.widget_play),
                )
                setNextFace(views, localized, hasNext = false)
                setPreviousFace(
                    views, localized,
                    hasPrevious = false, hasTrack = false,
                )
                views.setViewVisibility(
                    R.id.widget_favourite, View.GONE,
                )
                setControlEnabled(views, R.id.widget_play, false)
                setControlEnabled(views, R.id.widget_previous, false)
                setControlEnabled(views, R.id.widget_next, false)
                setSummaryDescription(
                    views,
                    localized.getString(R.string.widget_empty_title) + ". " +
                        localized.getString(R.string.widget_empty_hint),
                )
                return views
            }

            views.setTextViewText(
                R.id.widget_title,
                state.title.ifBlank {
                    localized.getString(R.string.widget_unknown_title)
                },
            )
            // Large-font face (v4.47 Enh3): pill drops
            // first, artist only at a very large font, so
            // no text is cut in the fixed height. The
            // TalkBack summary below still speaks title,
            // artist and section in full either way.
            val fontScale = localized.resources
                .configuration.fontScale
            views.setTextViewText(R.id.widget_artist, state.artist)
            views.setViewVisibility(
                R.id.widget_artist,
                if (state.artist.isBlank() ||
                    !NowPlayingWidgetPolicy.showArtist(fontScale)
                ) {
                    View.GONE
                } else {
                    View.VISIBLE
                },
            )
            views.setViewVisibility(
                R.id.widget_category,
                if (NowPlayingWidgetPolicy
                        .showCategoryPill(fontScale)
                ) {
                    View.VISIBLE
                } else {
                    View.GONE
                },
            )
            views.setTextViewText(
                R.id.widget_category,
                categoryLabel(localized, state),
            )
            // Vertically resized widget (v4.47 Enh3): a
            // taller face earns a second title line
            // instead of cutting a long title short.
            views.setInt(
                R.id.widget_title, "setMaxLines",
                NowPlayingWidgetPolicy
                    .titleMaxLines(minHeightDp),
            )

            val artwork = decodeArtwork(context, state.artworkUri)
            if (artwork != null) {
                views.setImageViewBitmap(R.id.widget_artwork, artwork)
            } else {
                views.setImageViewResource(
                    R.id.widget_artwork,
                    R.mipmap.ic_launcher,
                )
            }

            // Separate Play and Pause buttons, each with its own
            // static content description, so TalkBack always names
            // the action correctly on every Android version.
            // Buffering with play intent (v4.45) wears the Pause
            // face — the tap pauses — and its description says
            // buffering out loud instead of pretending sound.
            views.setViewVisibility(
                R.id.widget_play,
                if (state.isPlaying) View.GONE else View.VISIBLE,
            )
            views.setViewVisibility(
                R.id.widget_pause,
                if (state.isPlaying) View.VISIBLE else View.GONE,
            )
            setDescription(
                views,
                R.id.widget_pause,
                localized.getString(
                    if (state.isBuffering) {
                        R.string.v445c_widget_pause_buffering
                    } else {
                        R.string.widget_pause
                    },
                ),
            )
            // Resume truth (v4.48 Core 9, position
            // truth v4.49 Enh5): Resume only when the
            // service's isResume boolean says the paused
            // session sits at or past one second;
            // paused at 0:00 names Play.
            setDescription(
                views,
                R.id.widget_play,
                localized.getString(
                    when (
                        NowPlayingWidgetPolicy
                            .playLabel(state)
                    ) {
                        WidgetPlayLabel.RESUME ->
                            R.string.v448c_widget_resume
                        WidgetPlayLabel.PLAY ->
                            R.string.widget_play
                    },
                ),
            )
            setControlEnabled(views, R.id.widget_play, true)
            setControlEnabled(views, R.id.widget_pause, true)
            // Previous truth (v4.43): always tappable (it
            // restarts when there is no previous), but the
            // icon/label say restart then, never Previous.
            setPreviousFace(views, localized, state.hasPrevious)
            setControlEnabled(views, R.id.widget_previous, true)
            // Disabled Next names itself truthfully
            // (v4.48 Core 9): No next track, never the
            // plain Next track of a dead button.
            setNextFace(views, localized, state.hasNext)
            setControlEnabled(views, R.id.widget_next, state.hasNext)

            // Set-only favourite bar (v4.51 Extra):
            // full-width under the controls on a
            // known-section library track only;
            // stream / unknown / too-short widgets
            // hide it rather than crush the title.
            // Already-favourite shows disabled — a
            // tap can never unfavourite.
            val favouriteFace = NowPlayingWidgetPolicy
                .favouriteFace(state)
            views.setViewVisibility(
                R.id.widget_favourite,
                if (NowPlayingWidgetPolicy
                        .showFavouriteBar(
                            state, minHeightDp,
                            // Large-font truth (v4.52
                            // Extra): the bar needs a
                            // taller widget as its
                            // text grows.
                            localized.resources
                                .configuration.fontScale,
                        )
                ) {
                    View.VISIBLE
                } else {
                    View.GONE
                },
            )
            views.setTextViewText(
                R.id.widget_favourite,
                localized.getString(
                    if (favouriteFace ==
                        WidgetFavouriteFace.ALREADY
                    ) {
                        R.string.v451c_widget_favourite_already
                    } else {
                        R.string.v451c_widget_favourite_add
                    },
                ),
            )
            setDescription(
                views, R.id.widget_favourite,
                localized.getString(
                    if (favouriteFace ==
                        WidgetFavouriteFace.ALREADY
                    ) {
                        R.string
                            .v451c_widget_favourite_already_a11y
                    } else {
                        R.string
                            .v451c_widget_favourite_add_a11y
                    },
                ),
            )
            setControlEnabled(
                views, R.id.widget_favourite,
                favouriteFace == WidgetFavouriteFace.ADD,
            )

            val summaryTitle = state.title.ifBlank {
                localized.getString(R.string.widget_unknown_title)
            }
            val summaryCategory = categoryLabel(localized, state)
            // Three truthful summaries (v4.45): playing,
            // paused and buffering each say what is really
            // happening; blank artist omitted, no empty gap.
            // The tap sentence names the real destination
            // (v4.49 Core 10): Now Playing for a library
            // song, Podcasts / Live Radio / the preview
            // for a stream — TalkBack never promises a
            // screen the tap does not open.
            val summaryKind = NowPlayingWidgetPolicy
                .summaryKind(state)
            val streamTapRes = when (destination) {
                PlaybackTapDestination.PODCAST ->
                    R.string.v449c_widget_tap_podcast
                PlaybackTapDestination.RADIO ->
                    R.string.v449c_widget_tap_radio
                PlaybackTapDestination.PREVIEW ->
                    R.string.v449c_widget_tap_preview
                else -> null
            }
            val summaryBase = if (NowPlayingWidgetPolicy
                    .summaryHasArtist(state.artist)
            ) {
                localized.getString(
                    when (summaryKind) {
                        WidgetSummaryKind.PLAYING ->
                            if (streamTapRes != null) {
                                R.string
                                    .v449c_widget_summary_playing_a11y
                            } else {
                                R.string
                                    .v445c_widget_summary_playing_a11y
                            }
                        WidgetSummaryKind.PAUSED ->
                            if (streamTapRes != null) {
                                R.string
                                    .v449c_widget_summary_paused_a11y
                            } else {
                                R.string
                                    .v445c_widget_summary_paused_a11y
                            }
                        WidgetSummaryKind.BUFFERING ->
                            if (streamTapRes != null) {
                                R.string
                                    .v449c_widget_summary_buffering_a11y
                            } else {
                                R.string
                                    .v445c_widget_summary_buffering_a11y
                            }
                    },
                    summaryTitle,
                    state.artist,
                    summaryCategory,
                )
            } else {
                localized.getString(
                    when (summaryKind) {
                        WidgetSummaryKind.PLAYING ->
                            if (streamTapRes != null) {
                                R.string
                                    .v449c_widget_summary_playing_no_artist_a11y
                            } else {
                                R.string
                                    .v445c_widget_summary_playing_no_artist_a11y
                            }
                        WidgetSummaryKind.PAUSED ->
                            if (streamTapRes != null) {
                                R.string
                                    .v449c_widget_summary_paused_no_artist_a11y
                            } else {
                                R.string
                                    .v445c_widget_summary_paused_no_artist_a11y
                            }
                        WidgetSummaryKind.BUFFERING ->
                            if (streamTapRes != null) {
                                R.string
                                    .v449c_widget_summary_buffering_no_artist_a11y
                            } else {
                                R.string
                                    .v445c_widget_summary_buffering_no_artist_a11y
                            }
                    },
                    summaryTitle,
                    summaryCategory,
                )
            }
            setSummaryDescription(
                views,
                (if (streamTapRes != null) {
                    summaryBase + " " +
                        localized.getString(streamTapRes)
                } else {
                    summaryBase
                }) + if (favouriteFace ==
                    WidgetFavouriteFace.ALREADY
                ) {
                    " " + localized.getString(
                        R.string
                            .v451c_widget_summary_favourite,
                    )
                } else {
                    ""
                },
            )
            return views
        }

        /**
         * Previous button face (v4.43, v4.53 Enh4):
         * previous icon/label only when a previous
         * track exists; with a track loaded and no
         * previous, the restart icon/label, because
         * that is what the tap does; on the empty
         * face ([hasTrack] false) the previous icon
         * with a No previous track name on the
         * disabled button. The icon swap works on
         * every API; the dynamic content
         * description needs API 31
         * (RemoteViews.setContentDescription), so
         * API 26-30 keeps the layout's static
         * "Previous track" label — a platform
         * limit, noted here rather than hidden.
         */
        private fun setPreviousFace(
            views: RemoteViews,
            localized: Context,
            hasPrevious: Boolean,
            hasTrack: Boolean = true,
        ) {
            val label = NowPlayingWidgetPolicy
                .previousLabel(hasPrevious, hasTrack)
            views.setImageViewResource(
                R.id.widget_previous,
                if (label == WidgetPreviousLabel.RESTART) {
                    R.drawable.ic_widget_restart
                } else {
                    R.drawable.ic_widget_previous
                },
            )
            setDescription(
                views,
                R.id.widget_previous,
                localized.getString(
                    when (label) {
                        WidgetPreviousLabel.PREVIOUS ->
                            R.string.widget_previous
                        WidgetPreviousLabel.RESTART ->
                            R.string.widget_restart_track
                        WidgetPreviousLabel.NO_PREVIOUS ->
                            R.string
                                .v453c_widget_no_previous
                    },
                ),
            )
        }

        /**
         * Next button name (v4.48 Core 9): Next track
         * only when a next track exists; otherwise the
         * disabled button says No next track. Dynamic
         * description needs API 31, older versions keep
         * the layout's static label, as with Previous.
         */
        private fun setNextFace(
            views: RemoteViews,
            localized: Context,
            hasNext: Boolean,
        ) {
            setDescription(
                views,
                R.id.widget_next,
                localized.getString(
                    when (
                        NowPlayingWidgetPolicy
                            .nextLabel(hasNext)
                    ) {
                        WidgetNextLabel.NEXT ->
                            R.string.widget_next
                        WidgetNextLabel.NO_NEXT ->
                            R.string.v448c_widget_no_next
                    },
                ),
            )
        }

        private fun categoryLabelRes(category: WidgetCategory): Int =
            when (category) {
                WidgetCategory.SONGS -> R.string.widget_category_songs
                WidgetCategory.NAAT -> R.string.widget_category_naat
                WidgetCategory.QAWWALI -> R.string.widget_category_qawwali
                WidgetCategory.PODCAST -> R.string.widget_category_podcast
                WidgetCategory.RADIO ->
                    R.string.v449c_widget_category_radio
                WidgetCategory.PREVIEW -> R.string.widget_category_preview
                WidgetCategory.UNKNOWN ->
                    R.string.v445c_widget_category_unknown
            }

        /**
         * Pill / summary section label (v4.47 Core 8): a
         * podcast with a known field reads "Podcast •
         * ISP" (field name in the app language); a
         * podcast without one reads plain Podcast, and
         * every other section reads exactly as before.
         * The field can never turn the label into Songs.
         */
        private fun categoryLabel(
            localized: Context,
            state: NowPlayingWidgetState,
        ): String {
            val field = state.podcastCategory
            if (state.category != WidgetCategory.PODCAST ||
                field == null
            ) {
                val base = localized.getString(
                    categoryLabelRes(state.category),
                )
                // AI mark (v4.50 Core 9): pill and
                // TalkBack summary both read this
                // label, so "Naat • AI" is seen and
                // heard; non-AI reads exactly as before.
                return if (state.isAiDownload) {
                    localized.getString(
                        R.string.v450c_ai_section_label,
                        base,
                    )
                } else {
                    base
                }
            }
            val fieldLabel = localized.getString(
                when (field) {
                    "MUSIC" -> R.string.v446c_cat_music
                    "PODCAST" -> R.string.v446c_cat_podcast
                    "ISP" -> R.string.v446c_cat_isp
                    "BUSINESS" -> R.string.v446c_cat_business
                    "NEWS" -> R.string.v446c_cat_news
                    else -> R.string.v446c_cat_others
                },
            )
            return localized.getString(
                R.string.v447c_podcast_category_label,
                fieldLabel,
            )
        }

        private fun actionIntent(
            context: Context,
            action: String,
            requestCode: Int,
        ): PendingIntent = PendingIntent.getBroadcast(
            context,
            requestCode,
            Intent(context, NowPlayingWidgetProvider::class.java)
                .setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        private fun setControlEnabled(
            views: RemoteViews,
            viewId: Int,
            enabled: Boolean,
        ) {
            views.setBoolean(viewId, "setEnabled", enabled)
            views.setFloat(viewId, "setAlpha", if (enabled) 1f else 0.35f)
        }

        /**
         * Dynamic summary for TalkBack. RemoteViews gained
         * setContentDescription in API 31; older versions keep the
         * static descriptions from the layout.
         */
        private fun setSummaryDescription(views: RemoteViews, text: String) {
            setDescription(views, R.id.widget_root, text)
        }

        @SuppressLint("NewApi")
        private fun setDescription(
            views: RemoteViews,
            viewId: Int,
            text: String,
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                views.setContentDescription(viewId, text)
            }
        }

        /**
         * Decode local artwork downsampled to [ARTWORK_MAX_PX] so
         * the RemoteViews parcel stays small. Any failure (file
         * moved, unreadable) falls back to the placeholder — the
         * widget never crashes over artwork and never fetches a
         * remote image.
         */
        private fun decodeArtwork(context: Context, uriString: String?): Bitmap? {
            val local = NowPlayingWidgetPolicy.localArtworkOrNull(uriString)
                ?: return null
            val uri = Uri.parse(local)
            return runCatching {
                val bounds = BitmapFactory.Options().apply {
                    inJustDecodeBounds = true
                }
                openArtworkStream(context, uri)?.use {
                    BitmapFactory.decodeStream(it, null, bounds)
                } ?: return null
                var sample = 1
                while (
                    bounds.outWidth / (sample * 2) >= ARTWORK_MAX_PX &&
                    bounds.outHeight / (sample * 2) >= ARTWORK_MAX_PX
                ) {
                    sample *= 2
                }
                val options = BitmapFactory.Options().apply {
                    inSampleSize = sample
                }
                val decoded = openArtworkStream(context, uri)?.use {
                    BitmapFactory.decodeStream(it, null, options)
                } ?: return null
                if (
                    decoded.width <= ARTWORK_MAX_PX &&
                    decoded.height <= ARTWORK_MAX_PX
                ) {
                    decoded
                } else {
                    val scale = ARTWORK_MAX_PX.toFloat() /
                        maxOf(decoded.width, decoded.height)
                    Bitmap.createScaledBitmap(
                        decoded,
                        (decoded.width * scale).toInt().coerceAtLeast(1),
                        (decoded.height * scale).toInt().coerceAtLeast(1),
                        true,
                    )
                }
            }.getOrNull()
        }

        private fun openArtworkStream(context: Context, uri: Uri) =
            when (uri.scheme) {
                "file" -> uri.path?.let { File(it) }
                    ?.takeIf { it.isFile }
                    ?.inputStream()
                "content" -> context.contentResolver.openInputStream(uri)
                else -> null
            }
    }
}
