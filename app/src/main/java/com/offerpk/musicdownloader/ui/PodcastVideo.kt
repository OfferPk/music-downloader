package com.offerpk.musicdownloader.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.download.youtubeVideoIdFromUrl

/** Pure policy for the official YouTube IFrame embed (v4.56). */
object PodcastVideoPolicy {
    val SPEEDS = listOf(0.75f, 1f, 1.25f, 1.5f, 2f)
    private val ID = Regex("[A-Za-z0-9_-]{6,20}")

    fun validVideoId(raw: String?): String? =
        raw?.trim()?.takeIf { ID.matches(it) }

    fun videoIdFromLink(link: String?): String? {
        val raw = link?.trim().orEmpty()
        validVideoId(raw)?.let { return it }
        val hostOk = raw.contains("youtube.com/") ||
            raw.contains("youtu.be/") ||
            raw.contains("youtube-nocookie.com/")
        if (!hostOk) return null
        return validVideoId(youtubeVideoIdFromUrl(raw))
    }

    /** t=90 / t=1m30s / t=1h2m3s / start=90, else 0. */
    fun startSecondsFromLink(link: String?): Long {
        val raw = link.orEmpty()
        val value = Regex("[?&#](?:t|start)=([^&#]+)")
            .find(raw)?.groupValues?.get(1) ?: return 0L
        value.toLongOrNull()?.let { return it.coerceIn(0L, 86_400L) }
        var total = 0L
        Regex("(\\d+)h").find(value)?.let {
            total += it.groupValues[1].toLong() * 3600
        }
        Regex("(\\d+)m").find(value)?.let {
            total += it.groupValues[1].toLong() * 60
        }
        Regex("(\\d+)s").find(value)?.let {
            total += it.groupValues[1].toLong()
        }
        return total.coerceIn(0L, 86_400L)
    }

    /** A corrupt saved speed never reaches the player. */
    fun sanitizeSpeed(speed: Float): Float {
        if (!speed.isFinite()) return 1f
        return SPEEDS.minByOrNull {
            kotlin.math.abs(it - speed)
        } ?: 1f
    }

    /** Dekho progress is saved at most this often (v4.57). */
    const val PROGRESS_SAVE_EVERY_SEC = 5L

    /**
     * This close to the end counts as finished, mirroring
     * the episode planner: 10s on a long podcast, a
     * proportional margin on a short clip so it is never
     * "finished" at the very start.
     */
    fun isNearEnd(positionSec: Long, durationSec: Long): Boolean {
        if (durationSec <= 0L || positionSec <= 0L) return false
        val marginSec = minOf(
            10L, maxOf(1L, durationSec / 10L),
        )
        return positionSec >= durationSec - marginSec
    }

    /**
     * Throttle for Dekho progress (v4.57): the bridge
     * ticks every second, the store is written after 5s
     * of movement, at once near the end, and at once on
     * a forced flush (pause / seek / close / ended).
     * A zero tick that is not forced is a player that
     * has not started — it must never erase a resume.
     */
    fun shouldEmitProgress(
        lastEmittedSec: Long?,
        positionSec: Long,
        durationSec: Long,
        force: Boolean = false,
    ): Boolean = when {
        positionSec < 0L -> false
        force -> true
        positionSec == 0L -> false
        isNearEnd(positionSec, durationSec) -> true
        lastEmittedSec == null -> true
        else -> kotlin.math.abs(
            positionSec - lastEmittedSec,
        ) >= PROGRESS_SAVE_EVERY_SEC
    }

    /**
     * Where Dekho starts (v4.57), in order: an explicit
     * t= in the pasted link; the live Suno position when
     * that same podcast is already playing; the episode
     * row's own resume (authoritative even when it is 0
     * for a played episode, so a stale saved slot can
     * never resurrect it); the single saved-podcast
     * resume for this same video; else the beginning.
     */
    fun resolveStartSeconds(
        explicitSec: Long?,
        liveAudioMs: Long?,
        episodeResumeMs: Long?,
        savedResumeMs: Long?,
    ): Long {
        val seconds = when {
            explicitSec != null && explicitSec > 0L ->
                explicitSec
            liveAudioMs != null && liveAudioMs > 0L ->
                liveAudioMs / 1000L
            episodeResumeMs != null ->
                episodeResumeMs.coerceAtLeast(0L) / 1000L
            savedResumeMs != null && savedResumeMs > 0L ->
                savedResumeMs / 1000L
            else -> 0L
        }
        return seconds.coerceIn(0L, 86_400L)
    }

    /** Seek / jump target clamped inside the video. */
    fun clampSeekSeconds(
        targetSec: Long,
        durationSec: Long,
    ): Long = if (durationSec > 0L) {
        targetSec.coerceIn(0L, durationSec)
    } else {
        targetSec.coerceAtLeast(0L)
    }

    /**
     * Single writer (v4.57): while Dekho is open for a
     * podcast the Suno save for that same podcast stays
     * quiet, and if the user restarts Suno for it from
     * the notification Dekho stops writing instead —
     * the two saves never fight over one resume point.
     */
    fun videoMayWrite(audioPlayingSameVideo: Boolean): Boolean =
        !audioPlayingSameVideo

    fun audioMayWrite(videoOpenSameVideo: Boolean): Boolean =
        !videoOpenSameVideo

    fun embedHtml(
        videoId: String,
        startSeconds: Long,
        rate: Float = 1f,
    ): String {
        val id = validVideoId(videoId) ?: return ""
        val start = startSeconds.coerceIn(0L, 86_400L)
        val speed = sanitizeSpeed(rate)
        return """
<!DOCTYPE html><html><head><meta name="viewport"
content="width=device-width,initial-scale=1">
<style>html,body{margin:0;padding:0;background:#000;height:100%}
#player{width:100%;height:100%}</style></head><body>
<div id="player"></div>
<script src="https://www.youtube.com/iframe_api"></script>
<script>
var player;
function onYouTubeIframeAPIReady(){
 player=new YT.Player('player',{videoId:'$id',
  playerVars:{autoplay:1,playsinline:1,rel:0,start:$start},
  events:{onReady:function(e){e.target.setPlaybackRate($speed);
    e.target.playVideo();
    setInterval(function(){try{
      AndroidBridge.onTime(player.getCurrentTime(),
        player.getDuration(),player.getPlayerState());
    }catch(x){}},1000);},
   onStateChange:function(e){AndroidBridge.onState(e.data);},
   onError:function(e){AndroidBridge.onError(e.data);}}});
}
function cmdPlay(){if(player)player.playVideo();}
function cmdPause(){if(player)player.pauseVideo();}
function cmdSeekBy(d){if(player)player.seekTo(
  Math.max(0,player.getCurrentTime()+d),true);}
function cmdSeekTo(s){if(player)player.seekTo(
  Math.max(0,s),true);}
function cmdRate(r){if(player)player.setPlaybackRate(r);}
function cmdFullscreen(){var f=document.querySelector('iframe');
 if(f&&f.requestFullscreen)f.requestFullscreen();}
</script></body></html>
""".trimIndent()
    }
}

private fun Context.findActivity(): Activity? {
    var ctx: Context? = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return ctx as? Activity
}

@OptIn(ExperimentalLayoutApi::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun PodcastVideoCard(
    videoId: String,
    title: String,
    startSeconds: Long,
    onAudioOnly: (positionSeconds: Long) -> Unit,
    onClose: () -> Unit,
    /** Saved podcast speed Dekho starts at (v4.57). */
    initialSpeed: Float = 1f,
    /**
     * Throttled watch progress (v4.57): position and
     * duration in seconds; [force] flushes (pause, seek,
     * close, ended) bypass the 5s throttle. The caller
     * writes the existing episode position store.
     */
    onProgress: (
        positionSec: Long,
        durationSec: Long,
        force: Boolean,
    ) -> Unit = { _, _, _ -> },
    /** Speed pick, so Suno and Dekho share one speed. */
    onSpeedChanged: (Float) -> Unit = {},
) {
    val context = LocalContext.current
    var webView by remember(videoId) { mutableStateOf<WebView?>(null) }
    var playing by remember(videoId) { mutableStateOf(true) }
    var positionSec by remember(videoId) {
        mutableStateOf(startSeconds)
    }
    var durationSec by remember(videoId) { mutableStateOf(0L) }
    var errorCode by remember(videoId) { mutableStateOf<Int?>(null) }
    var speed by remember(videoId) {
        mutableStateOf(
            PodcastVideoPolicy.sanitizeSpeed(initialSpeed),
        )
    }
    var sliderPosition by remember(videoId) {
        mutableStateOf<Float?>(null)
    }
    var lastEmittedSec by remember(videoId) {
        mutableStateOf<Long?>(null)
    }
    // After a seek the bridge can still report the old
    // place for a tick or two; those ticks must not
    // overwrite the seek target in the store.
    var pendingSeekSec by remember(videoId) {
        mutableStateOf<Long?>(null)
    }
    var pendingSeekTicks by remember(videoId) {
        mutableStateOf(0)
    }
    val latestOnProgress by rememberUpdatedState(onProgress)

    fun emitProgress(
        position: Long,
        duration: Long,
        force: Boolean = false,
    ) {
        if (!PodcastVideoPolicy.shouldEmitProgress(
                lastEmittedSec, position, duration, force,
            )
        ) {
            return
        }
        lastEmittedSec = position
        latestOnProgress(position, duration, force)
    }

    fun seekToSeconds(targetSec: Long) {
        val target = PodcastVideoPolicy.clampSeekSeconds(
            targetSec, durationSec,
        )
        positionSec = target
        pendingSeekSec = target
        pendingSeekTicks = 0
        webView?.evaluateJavascript(
            "cmdSeekTo($target);", null,
        )
        emitProgress(target, durationSec, force = true)
    }

    DisposableEffect(videoId) {
        val activity = context.findActivity()
        activity?.window?.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
        )
        onDispose {
            activity?.window?.clearFlags(
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            )
            webView?.let {
                it.evaluateJavascript("cmdPause();", null)
                it.stopLoading()
                it.destroy()
            }
            webView = null
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.v456_video_title),
                style = MaterialTheme.typography.titleMedium,
            )
            if (title.isNotBlank()) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .background(Color.Black)
                    .semantics {
                        contentDescription = title
                    },
            ) {
                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            setBackgroundColor(
                                android.graphics.Color.BLACK,
                            )
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.mediaPlaybackRequiresUserGesture =
                                false
                            settings.cacheMode =
                                WebSettings.LOAD_DEFAULT
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            webViewClient = WebViewClient()
                            webChromeClient =
                                PodcastVideoChromeClient(ctx)
                            addJavascriptInterface(
                                object {
                                    @JavascriptInterface
                                    fun onState(state: Int) {
                                        playing = state == 1
                                        // Paused (2) or ended (0):
                                        // flush the exact place.
                                        if (state == 0 || state == 2) {
                                            emitProgress(
                                                positionSec,
                                                durationSec,
                                                force = true,
                                            )
                                        }
                                    }

                                    @JavascriptInterface
                                    fun onTime(
                                        current: Double,
                                        duration: Double,
                                        state: Int,
                                    ) {
                                        val reported =
                                            current.toLong()
                                                .coerceAtLeast(0L)
                                        durationSec =
                                            duration.toLong()
                                                .coerceAtLeast(0L)
                                        playing = state == 1
                                        val pending = pendingSeekSec
                                        if (pending != null &&
                                            kotlin.math.abs(
                                                reported - pending,
                                            ) > 2L &&
                                            pendingSeekTicks < 3
                                        ) {
                                            pendingSeekTicks++
                                            return
                                        }
                                        pendingSeekSec = null
                                        pendingSeekTicks = 0
                                        positionSec = reported
                                        if (state == 1 &&
                                            sliderPosition == null
                                        ) {
                                            emitProgress(
                                                reported,
                                                durationSec,
                                            )
                                        }
                                    }

                                    @JavascriptInterface
                                    fun onError(code: Int) {
                                        errorCode = code
                                        playing = false
                                    }
                                },
                                "AndroidBridge",
                            )
                            loadDataWithBaseURL(
                                "https://www.youtube.com",
                                PodcastVideoPolicy.embedHtml(
                                    videoId, startSeconds, speed,
                                ),
                                "text/html", "UTF-8", null,
                            )
                            webView = this
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f),
                )
            }
            // Seek slider (v4.57), same SeekBarPolicy
            // truth as Suno: unknown duration pins the
            // thumb at the start and disables seek, the
            // drag label is the clamped drag target, and
            // TalkBack steps 15s at a time.
            val durationMs = durationSec * 1000L
            val positionMs = positionSec * 1000L
            val effectiveMs = sliderPosition?.let {
                SeekBarPolicy.dragTargetMs(it, durationMs)
            } ?: positionMs
            val seekLabel = stringResource(
                R.string.v457_video_seek,
            )
            val seekBackLabel = stringResource(
                R.string.podcast_skip_back_15,
            )
            val seekForwardLabel = stringResource(
                R.string.podcast_skip_forward_15,
            )
            val remainingMs = SeekBarPolicy.remainingMs(
                effectiveMs, durationMs,
            )
            val seekState = if (remainingMs != null) {
                stringResource(
                    R.string.slider_time_remaining_state,
                    formatSpokenDurationMillis(effectiveMs),
                    formatSpokenDurationMillis(durationMs),
                    formatSpokenDurationMillis(remainingMs),
                )
            } else {
                stringResource(
                    R.string.v445c_seek_unknown_duration_state,
                    formatSpokenDurationMillis(positionMs),
                )
            }
            MediaLtr {
                Slider(
                    value = SeekBarPolicy.thumbValue(
                        sliderPosition, positionMs, durationMs,
                    ),
                    onValueChange = { sliderPosition = it },
                    onValueChangeFinished = {
                        sliderPosition?.let {
                            seekToSeconds(
                                SeekBarPolicy.dragTargetMs(
                                    it, durationMs,
                                ) / 1000L,
                            )
                        }
                        sliderPosition = null
                    },
                    valueRange = 0f..
                        SeekBarPolicy.rangeEnd(durationMs),
                    enabled = SeekBarPolicy.seekEnabled(
                        durationMs,
                    ),
                    modifier = Modifier.fillMaxWidth()
                        .semantics {
                            contentDescription = seekLabel
                            stateDescription = seekState
                            setProgress { requested ->
                                seekToSeconds(
                                    SeekBarPolicy
                                        .accessibilityTargetMs(
                                            requested,
                                            positionMs,
                                            durationMs,
                                            stepMs = 15_000L,
                                        ) / 1000L,
                                )
                                true
                            }
                            customActions = listOf(
                                CustomAccessibilityAction(
                                    seekBackLabel,
                                ) {
                                    seekToSeconds(
                                        positionSec - 15L,
                                    )
                                    true
                                },
                                CustomAccessibilityAction(
                                    seekForwardLabel,
                                ) {
                                    seekToSeconds(
                                        positionSec + 15L,
                                    )
                                    true
                                },
                            )
                        },
                )
                Row(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = formatDurationMillis(effectiveMs),
                        style = MaterialTheme.typography
                            .bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    Text(
                        text = SeekBarPolicy.endTimeLabel(
                            effectiveMs, durationMs,
                        ) { formatDurationMillis(it) },
                        style = MaterialTheme.typography
                            .bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
            }
            Text(
                text = if (durationSec > 0) {
                    stringResource(
                        R.string.v456_video_position,
                        formatDurationMillis(effectiveMs),
                        formatDurationMillis(durationMs),
                    )
                } else {
                    stringResource(R.string.v456_video_live_note)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(
                    R.string.v457_video_saved_note,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (errorCode != null) {
                Text(
                    text = stringResource(
                        R.string.v456_video_error,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                // Retry (v4.57): reload the official
                // embed at the exact place and speed —
                // a transient error never loses the spot.
                OutlinedButton(
                    onClick = {
                        emitProgress(
                            positionSec, durationSec,
                            force = true,
                        )
                        errorCode = null
                        playing = true
                        lastEmittedSec = null
                        webView?.loadDataWithBaseURL(
                            "https://www.youtube.com",
                            PodcastVideoPolicy.embedHtml(
                                videoId, positionSec, speed,
                            ),
                            "text/html", "UTF-8", null,
                        )
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        stringResource(R.string.v457_video_retry),
                    )
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Button(
                    onClick = {
                        webView?.evaluateJavascript(
                            if (playing) "cmdPause();" else "cmdPlay();",
                            null,
                        )
                        if (playing) {
                            emitProgress(
                                positionSec, durationSec,
                                force = true,
                            )
                        }
                        playing = !playing
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        stringResource(
                            if (playing) {
                                R.string.v456_video_pause
                            } else {
                                R.string.v456_video_play
                            },
                        ),
                    )
                }
                OutlinedButton(
                    onClick = {
                        seekToSeconds(positionSec + (-30L))
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.v456_video_back30)) }
                OutlinedButton(
                    onClick = {
                        seekToSeconds(positionSec + (-15L))
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.v456_video_back15)) }
                OutlinedButton(
                    onClick = {
                        seekToSeconds(positionSec + (15L))
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.v456_video_fwd15)) }
                OutlinedButton(
                    onClick = {
                        seekToSeconds(positionSec + (30L))
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.v456_video_fwd30)) }
                OutlinedButton(
                    onClick = {
                        webView?.evaluateJavascript(
                            "cmdFullscreen();", null,
                        )
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        stringResource(
                            R.string.v456_video_fullscreen,
                        ),
                    )
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                PodcastVideoPolicy.SPEEDS.forEach { option ->
                    FilterChip(
                        selected = speed == option,
                        onClick = {
                            speed = option
                            webView?.evaluateJavascript(
                                "cmdRate($option);", null,
                            )
                            onSpeedChanged(option)
                        },
                        label = {
                            Text(
                                stringResource(
                                    R.string.v456_video_speed,
                                    option.toString()
                                        .removeSuffix(".0"),
                                ),
                            )
                        },
                    )
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Button(
                    onClick = {
                        emitProgress(
                            positionSec, durationSec,
                            force = true,
                        )
                        onAudioOnly(positionSec)
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        stringResource(
                            R.string.v456_video_audio_only,
                        ),
                    )
                }
                OutlinedButton(
                    onClick = {
                        emitProgress(
                            positionSec, durationSec,
                            force = true,
                        )
                        onClose()
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.v456_video_close))
                }
            }
        }
    }
}

/** Fullscreen custom view: landscape, restore on hide. */
private class PodcastVideoChromeClient(
    private val context: Context,
) : WebChromeClient() {
    private var customView: View? = null
    private var callback: CustomViewCallback? = null
    private var previousOrientation: Int =
        ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

    override fun onShowCustomView(
        view: View,
        callback: CustomViewCallback,
    ) {
        val activity = context.findActivity() ?: return
        if (customView != null) {
            callback.onCustomViewHidden()
            return
        }
        customView = view
        this.callback = callback
        previousOrientation = activity.requestedOrientation
        activity.requestedOrientation =
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        val decor = activity.window.decorView as ViewGroup
        decor.addView(
            view,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
    }

    override fun onHideCustomView() {
        val activity = context.findActivity()
        val view = customView
        if (activity != null && view != null) {
            (activity.window.decorView as ViewGroup)
                .removeView(view)
            activity.requestedOrientation = previousOrientation
        }
        customView = null
        callback?.onCustomViewHidden()
        callback = null
    }
}
