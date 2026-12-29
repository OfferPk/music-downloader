package com.offerpk.musicdownloader.ui

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.offerpk.musicdownloader.R
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.download.AudioTrimmer
import com.offerpk.musicdownloader.download.MetadataCleaner
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Trimmer + ringtone maker. The original track is never modified;
 * clips are new AAC/M4A files under Music/Ringtones (WAV only as a
 * fallback if the phone's AAC encoder refuses), always under a fresh
 * name so an earlier clip is never overwritten.
 */
@Composable
fun TrimmerScreen(song: Song, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val durationMs = song.durationSec * 1000L
    var range by remember(song.id) {
        mutableStateOf(0f..minOf(durationMs, 30_000L).toFloat())
    }
    var playing by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var askWriteSettings by remember { mutableStateOf(false) }
    var pendingRingtoneType by remember { mutableStateOf<Int?>(null) }
    val player = remember(song.id) { MediaPlayer() }

    DisposableEffect(song.id) {
        runCatching {
            player.setDataSource(song.filePath)
            player.prepare()
        }
        onDispose { runCatching { player.release() } }
    }
    // Loop preview inside the selected range.
    LaunchedEffect(playing, range) {
        while (playing) {
            if (player.currentPosition >= range.endInclusive) {
                player.seekTo(range.start.toInt())
            }
            delay(200)
        }
    }

    fun saveClip(): File? {
        val dir = File(
            context.getExternalFilesDir(Environment.DIRECTORY_MUSIC),
            "Ringtones",
        )
        val stem = "${MetadataCleaner.safeFileStem(song.title)} (Clip)"
        val source = File(song.filePath)
        val startMs = range.start.toLong()
        val endMs = range.endInclusive.toLong()
        // M4A first (much smaller); WAV only if the AAC encoder refuses.
        val m4a = AudioTrimmer.uniqueClipFile(dir, stem, "m4a")
        if (AudioTrimmer.trimToM4a(source, startMs, endMs, m4a)) return m4a
        val wav = AudioTrimmer.uniqueClipFile(dir, stem, "wav")
        return if (AudioTrimmer.trimToWav(source, startMs, endMs, wav)) {
            wav
        } else {
            null
        }
    }

    fun assignRingtone(type: Int) {
        if (!Settings.System.canWrite(context)) {
            pendingRingtoneType = type
            askWriteSettings = true
            return
        }
        busy = true
        scope.launch {
            val uri = withContext(Dispatchers.IO) {
                val clip = saveClip() ?: return@withContext null
                publishToMediaStore(context, clip, song.title, type)
            }
            busy = false
            if (uri != null) {
                runCatching {
                    RingtoneManager.setActualDefaultRingtoneUri(context, type, uri)
                }
                Toast.makeText(context, R.string.trim_done, Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, R.string.trim_clip_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    // Scrollable (v4.42): large fonts / landscape keep
    // every action reachable instead of clipped off
    // the bottom. The RangeSlider stays LTR below.
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            stringResource(R.string.trim_title),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            song.title,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            stringResource(R.string.trim_range, AudioTrimmer.formatTimestamp(range.start.toLong()), AudioTrimmer.formatTimestamp(range.endInclusive.toLong()), AudioTrimmer.formatTimestamp((range.endInclusive - range.start).toLong())),
        )
        if (durationMs > 0) {
            val trimRangeLabel = stringResource(R.string.trim_range_slider)
            val trimRangeState = stringResource(
                R.string.slider_time_range_state,
                AudioTrimmer.formatTimestamp(range.start.toLong()),
                AudioTrimmer.formatTimestamp(range.endInclusive.toLong()),
            )
            MediaLtr { // v4.25: media slider LTR in Urdu RTL
                RangeSlider(
                    value = range,
                    onValueChange = { range = it },
                    valueRange = 0f..durationMs.toFloat(),
                    modifier = Modifier.fillMaxWidth().semantics {
                        contentDescription = trimRangeLabel
                        stateDescription = trimRangeState
                    },
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = {
                if (playing) {
                    player.pause()
                    playing = false
                } else {
                    player.seekTo(range.start.toInt())
                    player.start()
                    playing = true
                }
            }) { Text(if (playing) stringResource(R.string.content_pause) else stringResource(R.string.trim_loop_preview)) }
        }
        OutlinedButton(enabled = !busy, onClick = {
            busy = true
            scope.launch {
                val clip = withContext(Dispatchers.IO) { saveClip() }
                busy = false
                Toast.makeText(
                    context,
                    if (clip != null) context.getString(R.string.trim_clip_saved, clip.name)
                    else context.getString(R.string.trim_clip_failed),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }) { Text(stringResource(R.string.trim_save_clip)) }
        // WhatsApp clip share (v3.33, Gemini P6): the clip
        // is a new file; the original track is never touched
        // and the clip stays saved whatever WhatsApp does.
        OutlinedButton(enabled = !busy, onClick = {
            busy = true
            scope.launch {
                val clip = withContext(Dispatchers.IO) { saveClip() }
                busy = false
                if (clip != null) {
                    shareClipToWhatsApp(context, clip, song.title)
                } else {
                    Toast.makeText(
                        context,
                        R.string.trim_clip_failed,
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }) { Text(stringResource(R.string.trim_share_whatsapp)) }
        OutlinedButton(enabled = !busy, onClick = {
            assignRingtone(RingtoneManager.TYPE_RINGTONE)
        }) { Text(stringResource(R.string.trim_set_ringtone)) }
        OutlinedButton(enabled = !busy, onClick = {
            assignRingtone(RingtoneManager.TYPE_NOTIFICATION)
        }) { Text(stringResource(R.string.trim_set_notification)) }
        OutlinedButton(enabled = !busy, onClick = {
            assignRingtone(RingtoneManager.TYPE_ALARM)
        }) { Text(stringResource(R.string.trim_set_alarm)) }
        Text(
            stringResource(R.string.trim_original_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    if (askWriteSettings) {
        ResponsiveAlertDialog(
            onDismissRequest = { askWriteSettings = false },
            title = { Text(stringResource(R.string.trim_permission_title)) },
            text = {
                Text(stringResource(R.string.trim_permission_body))
            },
            confirmButton = {
                TextButton(onClick = {
                    askWriteSettings = false
                    context.startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_WRITE_SETTINGS,
                            Uri.parse("package:${context.packageName}"),
                        ),
                    )
                }) { Text(stringResource(R.string.update_open_settings)) }
            },
            dismissButton = {
                TextButton(onClick = { askWriteSettings = false }) { Text(stringResource(R.string.library_cancel)) }
            },
        )
    }
}

/** Publish the clip to MediaStore so system pickers see it. */
private fun publishToMediaStore(
    context: Context,
    clip: File,
    title: String,
    type: Int,
): Uri? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return Uri.fromFile(clip)
    val values = ContentValues().apply {
        put(MediaStore.Audio.Media.DISPLAY_NAME, clip.name)
        put(MediaStore.Audio.Media.TITLE, "$title (Clip)")
        put(
            MediaStore.Audio.Media.MIME_TYPE,
            AudioTrimmer.clipMimeType(clip.name),
        )
        put(
            MediaStore.Audio.Media.RELATIVE_PATH,
            when (type) {
                RingtoneManager.TYPE_NOTIFICATION -> Environment.DIRECTORY_NOTIFICATIONS
                RingtoneManager.TYPE_ALARM -> Environment.DIRECTORY_ALARMS
                else -> Environment.DIRECTORY_RINGTONES
            },
        )
        put(MediaStore.Audio.Media.IS_RINGTONE, type == RingtoneManager.TYPE_RINGTONE)
        put(
            MediaStore.Audio.Media.IS_NOTIFICATION,
            type == RingtoneManager.TYPE_NOTIFICATION,
        )
        put(MediaStore.Audio.Media.IS_ALARM, type == RingtoneManager.TYPE_ALARM)
        put(MediaStore.Audio.Media.IS_PENDING, 1)
    }
    val resolver = context.contentResolver
    val uri = runCatching {
        resolver.insert(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values,
        )
    }.getOrNull() ?: return null
    // v3.96: prove the copy landed before claiming done.
    // A short copy, a null stream, an exception or a
    // failed unpend removes only this pending row; the
    // clip file and library are never touched.
    val copied = runCatching {
        resolver.openOutputStream(uri)?.use { out ->
            clip.inputStream().use { it.copyTo(out) }
        }
    }.getOrNull()
    if (!TrimPublishPolicy.copyComplete(copied, clip.length())) {
        runCatching { resolver.delete(uri, null, null) }
        return null
    }
    values.clear()
    values.put(MediaStore.Audio.Media.IS_PENDING, 0)
    val updated = runCatching {
        resolver.update(uri, values, null, null)
    }.getOrDefault(0)
    if (!TrimPublishPolicy.unpendComplete(updated)) {
        runCatching { resolver.delete(uri, null, null) }
        return null
    }
    return uri
}

/** Pure publish verdicts (v3.96), unit-tested. */
internal object TrimPublishPolicy {
    fun copyComplete(copied: Long?, expected: Long): Boolean =
        copied != null && expected >= 0L && copied == expected

    fun unpendComplete(updatedRows: Int): Boolean =
        updatedRows > 0
}
