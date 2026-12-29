package com.offerpk.musicdownloader.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.MusicApp
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.download.AudioTrimmer
import com.offerpk.musicdownloader.playback.SkipRangePolicy
import com.offerpk.musicdownloader.playback.VolumeBoostPolicy
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * mm:ss (or bare seconds) with Urdu/Arabic digits folded
 * (v4.04). Null means invalid — the caller must not save,
 * because null used to erase the stored skip range.
 */
internal fun parseMmSs(raw: String): Long? {
    val text = raw.trim().map { ch ->
        when (ch.code) {
            in 0x0660..0x0669 -> '0' + (ch.code - 0x0660)
            in 0x06F0..0x06F9 -> '0' + (ch.code - 0x06F0)
            else -> ch
        }
    }.joinToString("").replace('：', ':')
    if (text.isEmpty()) return null
    val parts = text.split(":")
    return when (parts.size) {
        1 -> parts[0].toLongOrNull()
            ?.takeIf { it in 0..86_400L }?.times(1000L)
        2 -> {
            val m = parts[0].toLongOrNull() ?: return null
            val s = parts[1].toLongOrNull() ?: return null
            if (m !in 0..1_440L || s !in 0..59) {
                null
            } else {
                (m * 60 + s) * 1000L
            }
        }
        else -> null
    }
}

/** True when a non-empty field cannot be parsed (v4.04). */
internal fun skipTimeInvalid(raw: String): Boolean =
    raw.isNotBlank() && parseMmSs(raw) == null

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SkipBoostDialog(
    song: Song,
    positionMs: Long?,
    // 8D Bass toggle (v3.67): Now Playing passes its live state
    // + setter so the switch applies instantly; the song-row
    // menu passes neither and the dialog reads/writes the saved
    // setting itself (the service picks it up on the next track,
    // route change or Now Playing open).
    surround8dEnabled: Boolean? = null,
    onSetSurround8d: ((Boolean) -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val app = context.applicationContext as MusicApp
    val scope = rememberCoroutineScope()
    var startText by remember(song.id) {
        mutableStateOf(song.skipStartMs?.let { formatDurationMillis(it) } ?: "")
    }
    var endText by remember(song.id) {
        mutableStateOf(song.skipEndMs?.let { formatDurationMillis(it) } ?: "")
    }
    var speaker by remember(song.id) { mutableStateOf(song.boostSpeakerDb) }
    var headphone by remember(song.id) { mutableStateOf(song.boostHeadphoneDb) }
    var car by remember(song.id) { mutableStateOf(song.boostCarDb) }
    var messageRes by remember { mutableStateOf<Int?>(null) }
    var startInvalid by remember(song.id) { mutableStateOf(false) }
    var endInvalid by remember(song.id) { mutableStateOf(false) }
    var silenceWorking by remember { mutableStateOf(false) }
    var surround8d by remember {
        mutableStateOf(
            surround8dEnabled ?: app.settings.surround8dEnabled,
        )
    }

    fun save(onDone: () -> Unit = {}) {
        // v4.04 zero-deletion: invalid text keeps the saved
        // range untouched and says so; only an empty field
        // means clear.
        startInvalid = skipTimeInvalid(startText)
        endInvalid = skipTimeInvalid(endText)
        if (startInvalid || endInvalid) {
            messageRes = R.string.v404_skip_time_invalid
            return
        }
        val range = SkipRangePolicy.sanitize(
            parseMmSs(startText), parseMmSs(endText), song.durationSec * 1000L,
        )
        scope.launch {
            withContext(Dispatchers.IO) {
                app.repository.setSkipRange(song.id, range.startMs, range.endMs)
                app.repository.setBoost(song.id, speaker, headphone, car)
            }
            messageRes = R.string.v359_saved
            onDone()
        }
    }

    fun cutSilence() {
        if (silenceWorking) return
        silenceWorking = true
        messageRes = R.string.v359_silence_working
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val source = File(song.filePath)
                    if (!source.isFile) return@runCatching R.string.v359_silence_failed
                    val dir = source.parentFile ?: context.filesDir
                    val range = AudioTrimmer.detectSilenceRange(source, dir)
                        ?: return@runCatching R.string.v359_silence_none
                    val start = range.startMs ?: 0L
                    val end = range.endMs ?: song.durationSec * 1000L
                    // v4.39: Urdu title stem kept; suffix
                    // localized.
                    val suffix = context.getString(
                        R.string.file_suffix_silence_trimmed,
                    )
                    val stem = com.offerpk.musicdownloader
                        .download.PublicFileName.derivedStem(
                            song.title, suffix,
                            context.getString(
                                R.string.file_stem_fallback_song,
                            ),
                        )
                    var output = AudioTrimmer.uniqueClipFile(dir, stem, "m4a")
                    var ok = AudioTrimmer.trimToM4a(source, start, end, output)
                    if (!ok) {
                        output = AudioTrimmer.uniqueClipFile(dir, stem, "wav")
                        ok = AudioTrimmer.trimToWav(source, start, end, output)
                    }
                    if (!ok) return@runCatching R.string.v359_silence_failed
                    app.repository.addSong(
                        song.copy(
                            id = 0,
                            videoId = song.videoId + "-silence-" + System.currentTimeMillis(),
                            title = song.title + " (" + suffix + ")",
                            filePath = output.absolutePath,
                            durationSec = ((end - start) / 1000L).coerceAtLeast(1L),
                            isFavourite = false, favoritedAt = null, sourceHash = null,
                            playCount = 0, lastPlayedAt = null, lastPositionMs = 0,
                            loudnessLufs = null, loudnessPeakDbfs = null,
                            loudnessMeasuredAt = null, loudnessFileSize = null,
                            loudnessFileModifiedAt = null,
                            trashedAt = null, trashOriginalPath = null,
                            skipStartMs = null, skipEndMs = null, skipUpdatedAt = null,
                        ),
                    )
                    R.string.v359_silence_done
                }.getOrDefault(R.string.v359_silence_failed)
            }
            silenceWorking = false
            messageRes = result
        }
    }

    ResponsiveAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.v359_title)) },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 560.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(song.title, style = MaterialTheme.typography.titleSmall)
                // 8D Bass (v3.67): same toggle as the Now Playing
                // chip. Playback-only — file/library untouched,
                // off restores the original sound at once.
                Row(
                    verticalAlignment =
                        androidx.compose.ui.Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.surround_8d_title),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                    val surroundLabel = stringResource(
                        R.string.surround_8d_title,
                    )
                    androidx.compose.material3.Switch(
                        modifier = Modifier.semantics {
                            contentDescription = surroundLabel
                        },
                        checked = surround8d,
                        onCheckedChange = { enabled ->
                            surround8d = enabled
                            if (onSetSurround8d != null) {
                                onSetSurround8d(enabled)
                            } else {
                                app.settings.surround8dEnabled =
                                    enabled
                            }
                        },
                    )
                }
                Text(
                    stringResource(R.string.surround_8d_note),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    stringResource(R.string.surround_8d_mono_note),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(stringResource(R.string.v359_skip_title), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.v359_skip_note), style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = startText,
                        onValueChange = {
                            startText = it; startInvalid = false
                        },
                        label = { Text(stringResource(R.string.v359_start_hint)) },
                        isError = startInvalid,
                        supportingText = if (startInvalid) {
                            { Text(stringResource(R.string.v404_skip_time_invalid)) }
                        } else {
                            null
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                        ),
                        singleLine = true, modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = endText,
                        onValueChange = {
                            endText = it; endInvalid = false
                        },
                        label = { Text(stringResource(R.string.v359_end_hint)) },
                        isError = endInvalid,
                        supportingText = if (endInvalid) {
                            { Text(stringResource(R.string.v404_skip_time_invalid)) }
                        } else {
                            null
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                        ),
                        singleLine = true, modifier = Modifier.weight(1f),
                    )
                }
                if (positionMs != null) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { startText = formatDurationMillis(positionMs) }) {
                            Text(stringResource(R.string.v359_use_current_start))
                        }
                        OutlinedButton(onClick = { endText = formatDurationMillis(positionMs) }) {
                            Text(stringResource(R.string.v359_use_current_end))
                        }
                    }
                }
                OutlinedButton(onClick = { startText = ""; endText = "" }) {
                    Text(stringResource(R.string.v359_reset))
                }
                Button(onClick = ::cutSilence, enabled = !silenceWorking, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.v359_silence))
                }
                if (silenceWorking) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(stringResource(R.string.v359_boost_title), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.v359_boost_note), style = MaterialTheme.typography.bodySmall)
                BoostRow(R.string.v359_boost_speaker, speaker, app.settings.boostSpeakerDb, 6f) { speaker = it }
                BoostRow(R.string.v359_boost_headphone, headphone, app.settings.boostHeadphoneDb, 10f) { headphone = it }
                BoostRow(R.string.v359_boost_car, car, app.settings.boostCarDb, 10f) { car = it }
                if (listOf(speaker, headphone, car).any { it != null && VolumeBoostPolicy.needsWarning(it) }) {
                    Text(
                        stringResource(R.string.v359_boost_warning),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                messageRes?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            Button(onClick = { save { onDismiss() } }) {
                Text(stringResource(R.string.v359_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.library_cancel)) }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BoostRow(
    labelRes: Int,
    value: Float?,
    defaultDb: Float,
    maxDb: Float,
    allowDefault: Boolean = true,
    onChange: (Float?) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            stringResource(labelRes) + "  " +
                stringResource(R.string.v359_boost_value, value ?: defaultDb),
            style = MaterialTheme.typography.bodyMedium,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (allowDefault) {
                FilterChip(
                    selected = value == null,
                    onClick = { onChange(null) },
                    label = { Text(stringResource(R.string.v359_boost_default)) },
                )
            }
            VolumeBoostPolicy.PRESETS.filter { it <= maxDb }.forEach { preset ->
                FilterChip(
                    selected = value == preset,
                    onClick = { onChange(preset) },
                    label = {
                        Text(
                            if (preset == 0f) stringResource(R.string.v359_boost_off)
                            else "+${preset.toInt()}",
                        )
                    },
                )
            }
        }
        val boostLabel = stringResource(labelRes)
        val boostState = stringResource(
            R.string.slider_db_state,
            String.format(
                "+%.1f", (value ?: defaultDb).coerceIn(0f, maxDb),
            ),
        )
        MediaLtr { // v4.25: media slider LTR in Urdu RTL
            Slider(
                value = (value ?: defaultDb).coerceIn(0f, maxDb),
                onValueChange = { onChange((it * 2).toInt() / 2f) },
                valueRange = 0f..maxDb,
                steps = (maxDb * 2).toInt() - 1,
                modifier = Modifier.padding(horizontal = 4.dp)
                    .semantics {
                        contentDescription = boostLabel
                        stateDescription = boostState
                    },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CarAutoSettingsSection() {
    val context = LocalContext.current
    val app = context.applicationContext as MusicApp
    val settings = app.settings
    var deviceName by remember { mutableStateOf(settings.carDeviceName) }
    var source by remember { mutableStateOf(settings.carAutoSource) }
    var idleOnly by remember { mutableStateOf(settings.carAutoIdleOnly) }
    var window by remember { mutableStateOf(settings.carAutoWindowEnabled) }
    var startHour by remember { mutableStateOf((settings.carAutoWindowStartMinute / 60).toString()) }
    var endHour by remember { mutableStateOf((settings.carAutoWindowEndMinute / 60).toString()) }
    var playlists by remember { mutableStateOf<List<com.offerpk.musicdownloader.data.Library>>(emptyList()) }
    var playlistId by remember { mutableStateOf(settings.carAutoPlaylistId) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        playlists = withContext(Dispatchers.IO) { app.libraryRepository.getLibrariesOnce() }
    }
    // Bluetooth permission root fix (v3.87): bonded
    // devices/name/address need BLUETOOTH_CONNECT on
    // Android 12+. Without it the list used to come back
    // silently empty. Check first; ask only on the
    // user's tap here (launch asked-once policy stays).
    var bluetoothGranted by remember {
        mutableStateOf(
            android.os.Build.VERSION.SDK_INT <
                android.os.Build.VERSION_CODES.S ||
                androidx.core.content.ContextCompat
                    .checkSelfPermission(
                        context,
                        android.Manifest.permission
                            .BLUETOOTH_CONNECT,
                    ) == android.content.pm.PackageManager
                    .PERMISSION_GRANTED,
        )
    }
    val bluetoothLauncher =
        androidx.activity.compose.rememberLauncherForActivityResult(
            androidx.activity.result.contract
                .ActivityResultContracts.RequestPermission(),
        ) { granted -> bluetoothGranted = granted }
    val bonded = remember(bluetoothGranted) {
        if (!bluetoothGranted) {
            emptyList()
        } else {
            runCatching {
                val manager = context.getSystemService(
                    android.content.Context.BLUETOOTH_SERVICE,
                ) as? android.bluetooth.BluetoothManager
                manager?.adapter?.bondedDevices?.map {
                    (runCatching { it.name }.getOrNull()
                        ?: it.address) to it.address
                }.orEmpty()
            }.getOrDefault(emptyList())
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.v359_car_title), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.v359_car_device), style = MaterialTheme.typography.bodyMedium)
        if (!bluetoothGranted) {
            Text(
                stringResource(R.string.v359_car_permission_hint),
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedButton(
                onClick = {
                    bluetoothLauncher.launch(
                        android.Manifest.permission
                            .BLUETOOTH_CONNECT,
                    )
                },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(
                    stringResource(
                        R.string.v359_car_permission_button,
                    ),
                )
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(
                selected = settings.carDeviceAddress.isBlank(),
                onClick = {
                    settings.carDeviceAddress = ""; settings.carDeviceName = ""
                    deviceName = ""
                },
                label = { Text(stringResource(R.string.v359_car_any)) },
            )
            bonded.forEach { (name, address) ->
                FilterChip(
                    selected = settings.carDeviceAddress.equals(address, true),
                    onClick = {
                        settings.carDeviceAddress = address
                        settings.carDeviceName = name
                        deviceName = name
                    },
                    label = { Text(name) },
                )
            }
        }
        if (deviceName.isNotBlank()) Text(deviceName, style = MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.v359_car_source), style = MaterialTheme.typography.bodyMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(
                "LAST" to R.string.v359_car_last,
                "FAVOURITES" to R.string.v359_car_favourites,
                "SONGS" to R.string.auto_section_songs,
                "NAAT" to R.string.auto_section_naat,
                "QAWWALI" to R.string.auto_section_qawwali,
                "PLAYLIST" to R.string.v359_car_playlist,
            ).forEach { (value, labelRes) ->
                FilterChip(
                    selected = source == value,
                    onClick = { source = value; settings.carAutoSource = value },
                    label = { Text(stringResource(labelRes)) },
                )
            }
        }
        if (source == "PLAYLIST") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                playlists.forEach { library ->
                    FilterChip(
                        selected = playlistId == library.id,
                        onClick = {
                            playlistId = library.id
                            settings.carAutoPlaylistId = library.id
                            settings.carAutoPlaylistName = library.name
                        },
                        label = { Text(library.name) },
                    )
                }
            }
        }
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text(stringResource(R.string.v359_car_idle), modifier = Modifier.weight(1f))
            val idleLabel = stringResource(R.string.v359_car_idle)
            androidx.compose.material3.Switch(
                modifier = Modifier.semantics {
                    contentDescription = idleLabel
                },
                checked = idleOnly,
                onCheckedChange = { idleOnly = it; settings.carAutoIdleOnly = it },
            )
        }
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text(stringResource(R.string.v359_car_window), modifier = Modifier.weight(1f))
            val windowLabel =
                stringResource(R.string.v359_car_window)
            androidx.compose.material3.Switch(
                modifier = Modifier.semantics {
                    contentDescription = windowLabel
                },
                checked = window,
                onCheckedChange = { window = it; settings.carAutoWindowEnabled = it },
            )
        }
        if (window) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = startHour,
                    onValueChange = {
                        startHour = it.filter { c -> c.isDigit() }.take(2)
                        LibrarySearchText.parseLocalizedInt(startHour)?.coerceIn(0, 23)?.let { h ->
                            settings.carAutoWindowStartMinute = h * 60
                        }
                    },
                    label = { Text(stringResource(R.string.v359_car_window_start)) },
                    singleLine = true, modifier = Modifier.weight(1f),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
                    ),
                )
                OutlinedTextField(
                    value = endHour,
                    onValueChange = {
                        endHour = it.filter { c -> c.isDigit() }.take(2)
                        LibrarySearchText.parseLocalizedInt(endHour)?.coerceIn(0, 23)?.let { h ->
                            settings.carAutoWindowEndMinute = h * 60
                        }
                    },
                    label = { Text(stringResource(R.string.v359_car_window_end)) },
                    singleLine = true, modifier = Modifier.weight(1f),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
                    ),
                )
            }
        }
        val resultRes = when (settings.carAutoLastResult) {
            "started" -> R.string.v359_car_started
            "not_idle" -> R.string.v359_car_not_idle
            "outside_window" -> R.string.v359_car_outside_window
            "empty" -> R.string.v359_car_empty
            "wrong_device" -> R.string.v359_car_wrong_device
            else -> null
        }
        if (resultRes != null) {
            Text(
                stringResource(R.string.v359_car_last_result, stringResource(resultRes)),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
