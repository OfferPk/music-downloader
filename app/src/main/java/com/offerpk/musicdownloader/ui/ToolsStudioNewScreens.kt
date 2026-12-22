package com.offerpk.musicdownloader.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.SettingsStore
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.data.SongRepository
import com.offerpk.musicdownloader.download.AudioTrimmer
import com.offerpk.musicdownloader.download.RemixParams
import com.offerpk.musicdownloader.download.RemixPreset
import com.offerpk.musicdownloader.playback.AmbientMixer
import com.offerpk.musicdownloader.playback.AmbientSound
import com.offerpk.musicdownloader.playback.RadioBrowser
import com.offerpk.musicdownloader.playback.RadioChip
import com.offerpk.musicdownloader.playback.RadioStation
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** One ambient mixer for the whole app (v3.58). */
object AmbientMixerHolder {
    val mixer = AmbientMixer()
}

enum class ToolsNewTab { REMIX, RADIO, AMBIENT, AUTO_DJ }

@Composable
fun ToolsStudioNewScreen(
    tab: ToolsNewTab,
    songs: List<Song>,
    settings: SettingsStore,
    repository: SongRepository,
    playerViewModel: PlayerViewModel,
    onBack: () -> Unit,
    libraries: List<com.offerpk.musicdownloader.data.LibraryWithCount> =
        emptyList(),
    libraryRepository: com.offerpk.musicdownloader.data
        .LibraryRepository? = null,
    autoDjAnalysis: com.offerpk.musicdownloader.playback
        .AutoDjAnalysisManager? = null,
    onSavePlaylist: (String, List<Song>) -> Unit = { _, _ -> },
) {
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        OutlinedButton(onClick = onBack) {
            Text(stringResource(R.string.common_back_arrow))
        }
        when (tab) {
            ToolsNewTab.REMIX -> RemixLabSection(songs, repository, playerViewModel)
            ToolsNewTab.RADIO -> LiveRadioSection(settings, playerViewModel)
            ToolsNewTab.AMBIENT -> AmbientSection(settings)
            ToolsNewTab.AUTO_DJ -> if (
                libraryRepository != null && autoDjAnalysis != null
            ) {
                AutoDjSection(
                    songs = songs,
                    libraries = libraries,
                    libraryRepository = libraryRepository,
                    settings = settings,
                    analysis = autoDjAnalysis,
                    playerViewModel = playerViewModel,
                    onSavePlaylist = onSavePlaylist,
                )
            }
        }
    }
}

// ---------------- Remix Lab ----------------

@Composable
private fun RemixLabSection(
    songs: List<Song>,
    repository: SongRepository,
    playerViewModel: PlayerViewModel,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selected by remember { mutableStateOf<Song?>(null) }
    var presetName by remember { mutableStateOf("Slowed + Reverb") }
    var params by remember { mutableStateOf(RemixPreset.SLOWED_REVERB.params) }
    var progress by remember { mutableStateOf<Int?>(null) }
    var messageRes by remember { mutableStateOf<Int?>(null) }
    var madeFile by remember { mutableStateOf<File?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var cancelled by remember { mutableStateOf(false) }

    Text(stringResource(R.string.tools_remix_title))
    Text(stringResource(R.string.remix_pick_song))
    songs.take(30).forEach { song ->
        Card(
            modifier = Modifier.fillMaxWidth()
                .clickable { selected = song },
        ) {
            Text(
                text = (if (selected?.id == song.id) "● " else "○ ") +
                    song.title + " — " + song.category,
                modifier = Modifier.padding(12.dp),
            )
        }
    }
    val presets = listOf(
        RemixPreset.SLOWED_REVERB to R.string.remix_preset_slowed,
        RemixPreset.SURROUND_8D to R.string.remix_preset_8d,
        RemixPreset.CAR_BASS to R.string.remix_preset_bass,
        RemixPreset.LOFI_WARM to R.string.remix_preset_lofi,
        RemixPreset.NIGHTCORE to R.string.remix_preset_nightcore,
    )
    presets.forEach { (preset, label) ->
        val name = stringResource(label)
        FilterChip(
            selected = presetName == name,
            onClick = { presetName = name; params = preset.params },
            label = { Text(name) },
        )
    }
    Text(stringResource(R.string.remix_speed, params.speed))
    Slider(
        value = params.speed,
        onValueChange = { params = params.copy(speed = it) },
        valueRange = 0.70f..1.30f,
    )
    Text(stringResource(R.string.remix_reverb, params.reverb))
    Slider(
        value = params.reverb.toFloat(),
        onValueChange = { params = params.copy(reverb = it.toInt()) },
        valueRange = 0f..100f,
    )
    Text(stringResource(R.string.remix_bass, params.bass))
    Slider(
        value = params.bass.toFloat(),
        onValueChange = { params = params.copy(bass = it.toInt()) },
        valueRange = 0f..100f,
    )
    OutlinedButton(onClick = {
        params = RemixParams(); presetName = ""
    }) { Text(stringResource(R.string.remix_reset)) }

    progress?.let { pct ->
        LinearProgressIndicator(progress = { pct / 100f }, modifier = Modifier.fillMaxWidth())
        Text(stringResource(R.string.remix_making, pct))
        OutlinedButton(onClick = { cancelled = true; job?.cancel() }) {
            Text(stringResource(R.string.remix_cancel))
        }
    }
    messageRes?.let { Text(stringResource(it)) }

    fun make(previewOnly: Boolean) {
        val song = selected ?: return
        cancelled = false
        progress = 0
        messageRes = null
        job = scope.launch {
            val result = withContext(Dispatchers.IO) {
                val source = File(song.filePath)
                val dir = source.parentFile ?: context.filesDir
                val stem = song.title.replace(Regex("[^A-Za-z0-9 ]"), "")
                    .trim().ifBlank { "remix" } + " (" +
                    presetName.ifBlank { "Remix" } + ")"
                val output = AudioTrimmer.uniqueClipFile(
                    if (previewOnly) context.cacheDir else dir,
                    if (previewOnly) "$stem preview" else stem,
                    "m4a",
                )
                var ok = AudioTrimmer.remixToM4a(
                    source, output, params.sanitized(),
                    limitMs = if (previewOnly) 15_000L else null,
                    onProgress = { pct -> progress = pct },
                    cancelled = { cancelled },
                )
                var outFile = output
                if (!ok && !cancelled) {
                    val wav = AudioTrimmer.uniqueClipFile(
                        if (previewOnly) context.cacheDir else dir,
                        if (previewOnly) "$stem preview" else stem,
                        "wav",
                    )
                    ok = AudioTrimmer.remixToWav(
                        source, wav, params.sanitized(),
                        limitMs = if (previewOnly) 15_000L else null,
                        onProgress = { pct -> progress = pct },
                        cancelled = { cancelled },
                    )
                    outFile = wav
                }
                if (ok && !previewOnly) {
                    repository.addSong(
                        song.copy(
                            id = 0,
                            videoId = song.videoId + "-remix-" +
                                System.currentTimeMillis(),
                            title = song.title + " (" +
                                presetName.ifBlank { "Remix" } + ")",
                            filePath = outFile.absolutePath,
                            durationSec = (song.durationSec /
                                params.sanitized().speed).toLong(),
                            isFavourite = false,
                            favoritedAt = null,
                            sourceHash = null,
                            playCount = 0,
                            lastPlayedAt = null,
                            lastPositionMs = 0,
                            loudnessLufs = null,
                            loudnessPeakDbfs = null,
                            loudnessMeasuredAt = null,
                            loudnessFileSize = null,
                            loudnessFileModifiedAt = null,
                            trashedAt = null,
                            trashOriginalPath = null,
                        ),
                    )
                }
                if (ok) outFile else null
            }
            progress = null
            if (result != null) {
                madeFile = result
                if (previewOnly) {
                    playerViewModel.playPreviewFile(result, song.title)
                } else {
                    messageRes = R.string.remix_done
                }
            } else if (!cancelled) {
                messageRes = R.string.remix_failed
            }
        }
    }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            onClick = { make(previewOnly = true) },
            enabled = selected != null && progress == null,
        ) { Text(stringResource(R.string.remix_preview)) }
        Button(
            onClick = { make(previewOnly = false) },
            enabled = selected != null && progress == null,
        ) { Text(stringResource(R.string.remix_make)) }
    }
    madeFile?.let { file ->
        OutlinedButton(onClick = {
            shareClipToWhatsApp(context, file, file.nameWithoutExtension)
        }) { Text(stringResource(R.string.remix_share_whatsapp)) }
    }
}

// ---------------- Live Radio ----------------

private fun encodeFavourites(list: List<RadioStation>): String {
    val arr = JSONArray()
    list.forEach { st ->
        arr.put(
            JSONObject()
                .put("uuid", st.uuid).put("name", st.name)
                .put("country", st.country).put("tags", st.tags)
                .put("language", st.language).put("url", st.streamUrl)
                .put("favicon", st.favicon ?: "")
                .put("bitrate", st.bitrate).put("codec", st.codec)
                .put("votes", st.votes),
        )
    }
    return arr.toString()
}

private fun decodeFavourites(raw: String): List<RadioStation> =
    runCatching {
        val arr = JSONArray(raw)
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            RadioStation(
                uuid = o.optString("uuid"),
                name = o.optString("name"),
                country = o.optString("country"),
                tags = o.optString("tags"),
                language = o.optString("language"),
                streamUrl = o.optString("url"),
                favicon = o.optString("favicon").ifBlank { null },
                bitrate = o.optInt("bitrate"),
                codec = o.optString("codec"),
                votes = o.optInt("votes"),
            )
        }.filter { it.streamUrl.startsWith("https://") }
    }.getOrDefault(emptyList())

@Composable
private fun LiveRadioSection(
    settings: SettingsStore,
    playerViewModel: PlayerViewModel,
) {
    val scope = rememberCoroutineScope()
    var chip by remember { mutableStateOf(RadioChip.PAKISTAN) }
    var query by remember { mutableStateOf("") }
    var stations by remember { mutableStateOf<List<RadioStation>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var favourites by remember {
        mutableStateOf(decodeFavourites(settings.radioFavouritesRaw))
    }
    val radio by playerViewModel.radio.collectAsStateWithLifecycle()
    val playerError by playerViewModel.playerError.collectAsStateWithLifecycle()

    fun load() {
        loading = true; failed = false
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { RadioBrowser.fetch(chip, query.trim()) }
            }
            loading = false
            result.onSuccess { stations = it }
                .onFailure { failed = true; stations = emptyList() }
        }
    }
    LaunchedEffect(chip) { load() }

    Text(stringResource(R.string.tools_radio_title))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text(stringResource(R.string.radio_search_hint)) },
            modifier = Modifier.weight(1f),
            singleLine = true,
        )
        Button(onClick = { load() }) { Text("🔍") }
    }
    val chips = listOf(
        RadioChip.PAKISTAN to R.string.radio_chip_pakistan,
        RadioChip.ISLAMIC to R.string.radio_chip_islamic,
        RadioChip.PUNJABI to R.string.radio_chip_punjabi,
        RadioChip.LOFI to R.string.radio_chip_lofi,
        RadioChip.GLOBAL to R.string.radio_chip_global,
    )
    chips.forEach { (c, label) ->
        FilterChip(
            selected = chip == c,
            onClick = { chip = c },
            label = { Text(stringResource(label)) },
        )
    }
    radio?.let { st ->
        Text(stringResource(R.string.radio_now_playing, st.name))
        OutlinedButton(onClick = { playerViewModel.stopRadio() }) {
            Text(stringResource(R.string.radio_stop))
        }
    }
    if (radio != null && playerError != null) {
        Text(stringResource(R.string.radio_station_off))
    }
    if (loading) Text(stringResource(R.string.radio_loading))
    if (failed) Text(stringResource(R.string.radio_failed))
    if (!loading && !failed && stations.isEmpty()) {
        Text(stringResource(R.string.radio_empty))
    }
    if (favourites.isNotEmpty()) {
        Text(stringResource(R.string.radio_favourites))
        favourites.forEach { st ->
            StationRow(st, isFavourite = true,
                onPlay = { playerViewModel.playRadio(st) },
                onToggleFavourite = {
                    favourites = favourites.filter { it.uuid != st.uuid }
                    settings.radioFavouritesRaw =
                        encodeFavourites(favourites)
                })
        }
    }
    stations.forEach { st ->
        StationRow(st, isFavourite = favourites.any { it.uuid == st.uuid },
            onPlay = { playerViewModel.playRadio(st) },
            onToggleFavourite = {
                favourites = if (favourites.any { it.uuid == st.uuid }) {
                    favourites.filter { it.uuid != st.uuid }
                } else {
                    favourites + st
                }
                settings.radioFavouritesRaw = encodeFavourites(favourites)
            })
    }
}

@Composable
private fun StationRow(
    station: RadioStation,
    isFavourite: Boolean,
    onPlay: () -> Unit,
    onToggleFavourite: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth().clickable { onPlay() }) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(station.name)
                Text(
                    listOf(station.country, station.language, station.tags)
                        .filter { it.isNotBlank() }.joinToString(" • "),
                )
            }
            Text(
                text = if (isFavourite) "♥" else "♡",
                modifier = Modifier.clickable { onToggleFavourite() }
                    .padding(8.dp),
            )
        }
    }
}

// ---------------- Ambient Mixer ----------------

@Composable
private fun AmbientSection(settings: SettingsStore) {
    var volumes by remember {
        mutableStateOf(
            settings.ambientVolumesRaw.split(",")
                .mapNotNull { part ->
                    val kv = part.split("=")
                    if (kv.size == 2) {
                        runCatching {
                            AmbientSound.valueOf(kv[0]) to
                                (kv[1].toIntOrNull() ?: 0)
                        }.getOrNull()
                    } else {
                        null
                    }
                }.toMap(),
        )
    }
    fun save(next: Map<AmbientSound, Int>) {
        volumes = next
        settings.ambientVolumesRaw = next.entries
            .filter { it.value > 0 }
            .joinToString(",") { "${it.key.name}=${it.value}" }
    }
    Text(stringResource(R.string.tools_ambient_title))
    Text(stringResource(R.string.ambient_note))
    val labels = listOf(
        AmbientSound.RAIN to R.string.ambient_rain,
        AmbientSound.THUNDER to R.string.ambient_thunder,
        AmbientSound.WIND to R.string.ambient_wind,
        AmbientSound.FIRE to R.string.ambient_fire,
        AmbientSound.WHITE_NOISE to R.string.ambient_white,
        AmbientSound.BROWN_NOISE to R.string.ambient_brown,
    )
    labels.forEach { (sound, label) ->
        val value = volumes[sound] ?: 0
        Text(stringResource(label) + "  $value")
        Slider(
            value = value.toFloat(),
            onValueChange = { v ->
                val next = volumes + (sound to v.toInt())
                save(next)
                AmbientMixerHolder.mixer.setVolume(sound, v / 100f)
            },
            valueRange = 0f..100f,
        )
    }
    OutlinedButton(onClick = {
        AmbientMixerHolder.mixer.stopAll()
        save(emptyMap())
    }) { Text(stringResource(R.string.ambient_stop_all)) }
}
