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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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

    fun sanitizeSpeed(speed: Float): Float =
        SPEEDS.minByOrNull { kotlin.math.abs(it - speed) } ?: 1f

    fun embedHtml(videoId: String, startSeconds: Long): String {
        val id = validVideoId(videoId) ?: return ""
        val start = startSeconds.coerceIn(0L, 86_400L)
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
  events:{onReady:function(e){e.target.playVideo();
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
) {
    val context = LocalContext.current
    var webView by remember(videoId) { mutableStateOf<WebView?>(null) }
    var playing by remember(videoId) { mutableStateOf(true) }
    var positionSec by remember(videoId) {
        mutableStateOf(startSeconds)
    }
    var durationSec by remember(videoId) { mutableStateOf(0L) }
    var errorCode by remember(videoId) { mutableStateOf<Int?>(null) }
    var speed by remember(videoId) { mutableStateOf(1f) }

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
                                    }

                                    @JavascriptInterface
                                    fun onTime(
                                        current: Double,
                                        duration: Double,
                                        state: Int,
                                    ) {
                                        positionSec =
                                            current.toLong()
                                                .coerceAtLeast(0L)
                                        durationSec =
                                            duration.toLong()
                                                .coerceAtLeast(0L)
                                        playing = state == 1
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
                                    videoId, startSeconds,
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
            Text(
                text = if (durationSec > 0) {
                    stringResource(
                        R.string.v456_video_position,
                        formatDurationMillis(positionSec * 1000),
                        formatDurationMillis(durationSec * 1000),
                    )
                } else {
                    stringResource(R.string.v456_video_live_note)
                },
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
                        webView?.evaluateJavascript(
                            "cmdSeekBy(-30);", null,
                        )
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.v456_video_back30)) }
                OutlinedButton(
                    onClick = {
                        webView?.evaluateJavascript(
                            "cmdSeekBy(-15);", null,
                        )
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.v456_video_back15)) }
                OutlinedButton(
                    onClick = {
                        webView?.evaluateJavascript(
                            "cmdSeekBy(15);", null,
                        )
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.v456_video_fwd15)) }
                OutlinedButton(
                    onClick = {
                        webView?.evaluateJavascript(
                            "cmdSeekBy(30);", null,
                        )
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
                    onClick = { onAudioOnly(positionSec) },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        stringResource(
                            R.string.v456_video_audio_only,
                        ),
                    )
                }
                OutlinedButton(
                    onClick = onClose,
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
