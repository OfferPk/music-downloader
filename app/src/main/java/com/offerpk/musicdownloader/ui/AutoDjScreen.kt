package com.offerpk.musicdownloader.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.ai.AiRecordEvent
import com.offerpk.musicdownloader.ai.AiRecordPolicy
import com.offerpk.musicdownloader.ai.AiRecordStore
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.LibraryRepository
import com.offerpk.musicdownloader.data.LibraryWithCount
import com.offerpk.musicdownloader.data.SettingsStore
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.playback.AutoDjAnalysisManager
import com.offerpk.musicdownloader.playback.AutoDjFreshness
import com.offerpk.musicdownloader.playback.AutoDjMode
import com.offerpk.musicdownloader.playback.AutoDjPlan
import com.offerpk.musicdownloader.playback.AutoDjPolicy
import com.offerpk.musicdownloader.playback.AutoDjSource
import com.offerpk.musicdownloader.playback.AutoDjTrack
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Song row as the Auto-DJ planner sees it (v3.70
 * Boundary): strict category parse — an unknown-category
 * track drops out (null) instead of reading as Songs —
 * and measurements sanitized, so NaN/Infinity BPM or
 * energy reads as unknown, never as known.
 */
fun Song.toAutoDjTrack(
    nowMs: Long = System.currentTimeMillis(),
    recordEvents: List<AiRecordEvent> = emptyList(),
): AutoDjTrack? {
    val parsed = ContentCategory.parseStrict(category)
        ?: return null
    // Taste wiring (v3.95): phone-only record for THIS
    // (videoId, category) plus plays/favourite, bounded.
    // Never drops a track; only a small ordering nudge.
    val event = recordEvents.firstOrNull {
        it.videoId == videoId && it.category == parsed
    }
    val taste = (
        AiRecordPolicy.signalWeight(event) +
            playCount.coerceAtLeast(0) * 0.5 +
            if (isFavourite) 3.0 else 0.0
        ).let { (it / 20.0).coerceIn(-1.0, 1.0).toFloat() }
    // Fingerprint (v3.79): replaced file = unknown tempo.
    if (!com.offerpk.musicdownloader.playback.DjFingerprint
            .matches(this)
    ) {
        return AutoDjPolicy.sanitizeTrack(
            AutoDjTrack(
                id = id, category = parsed, bpm = null,
                energy = null, confidence = null,
                isFavourite = isFavourite, artist = uploader,
                tasteScore = taste,
            ),
        )
    }
    // v3.72: a stale measurement (30+ days, or legacy row
    // with no timestamp) reads as unknown tempo until the
    // scan re-measures it. Nothing is deleted; the stored
    // row simply stops speaking while it is out of date.
    return AutoDjPolicy.sanitizeTrack(
        AutoDjTrack(
            id = id,
            category = parsed,
            bpm = AutoDjFreshness.effectiveBpm(
                djBpm, djAnalyzedAt, nowMs,
            ),
            energy = AutoDjFreshness.effectiveEnergy(
                djBpm, djEnergy, djAnalyzedAt, nowMs,
            ),
            confidence = AutoDjFreshness.effectiveConfidence(
                djBpm, djConfidence, djAnalyzedAt, nowMs,
            ),
            isFavourite = isFavourite,
            // Artist diversity safeguard (v3.72): the
            // planner caps same-artist runs at two.
            artist = uploader,
            tasteScore = taste,
        ),
    )
}

/**
 * Pro Auto-DJ screen (v3.60), inside Tools & Studio. Category
 * first (Songs default), then mode, then crossfade 3/5/8. The
 * preview list is the exact planned order — Play plays that
 * order and Save stores that order. Tempo badges show the
 * measured BPM + energy, or honestly say not measured yet.
 */
@Composable
fun AutoDjSection(
    songs: List<Song>,
    libraries: List<LibraryWithCount>,
    libraryRepository: LibraryRepository,
    settings: SettingsStore,
    analysis: AutoDjAnalysisManager,
    playerViewModel: PlayerViewModel,
    onSavePlaylist: (String, List<Song>) -> Unit,
) {
    var sourceName by remember { mutableStateOf(settings.autoDjSource.name) }
    var modeName by remember { mutableStateOf(settings.autoDjMode.name) }
    var crossfade by remember {
        mutableStateOf(settings.autoDjCrossfadeSeconds)
    }
    // Rotation keeps the chosen playlist (v3.75).
    var playlistId by rememberSaveable { mutableStateOf<Long?>(null) }
    var playlistSongs by remember { mutableStateOf<List<Song>>(emptyList()) }
    var savedName by remember { mutableStateOf<String?>(null) }
    val scan by analysis.state.collectAsStateWithLifecycle()
    val currentSong by playerViewModel.currentSong
        .collectAsStateWithLifecycle()
    val djActive by playerViewModel.autoDjActive
        .collectAsStateWithLifecycle()

    val source = AutoDjSource.fromName(sourceName)
    val mode = AutoDjMode.fromName(modeName)

    LaunchedEffect(playlistId) {
        playlistSongs = playlistId?.let { id ->
            libraryRepository.getLibrarySongsOnce(id)
        } ?: emptyList()
    }

    val pool: List<Song> = when (source) {
        AutoDjSource.SONGS, AutoDjSource.NAAT, AutoDjSource.QAWWALI ->
            songs.filter {
                ContentCategory.parseStrict(it.category) ==
                    source.category
            }
        AutoDjSource.FAVOURITES -> songs.filter {
            it.isFavourite &&
                ContentCategory.parseStrict(it.category) != null
        }
        AutoDjSource.PLAYLIST -> playlistSongs.filter {
            ContentCategory.parseStrict(it.category) != null
        }
    }
    // Playable-only pool (v3.75): preview must equal what
    // Play will queue — missing-file tracks are excluded
    // up front and counted, never silently dropped later.
    val playablePool = remember(pool) {
        pool.filter { song ->
            com.offerpk.musicdownloader.data.LibraryImportPlanner
                .isReferencePath(song.filePath) ||
                java.io.File(song.filePath).let {
                    it.isFile && it.length() > 0L
                }
        }
    }
    val missingExcluded = pool.size - playablePool.size
    val appContext = LocalContext.current
    val recordEvents = remember(playablePool) {
        runCatching { AiRecordStore(appContext).load() }
            .getOrDefault(emptyList())
    }
    val poolTracks = remember(playablePool, recordEvents) {
        playablePool.mapNotNull {
            it.toAutoDjTrack(recordEvents = recordEvents)
        }
    }
    // Planning on Default (v3.73): a whole-library pool
    // must never jank the UI thread. The preview clears
    // while a new plan computes, so Play can never start
    // a stale mix from the previous source/mode.
    var plan by remember {
        mutableStateOf(AutoDjPlan(emptyList(), null, 0, 0))
    }
    // Seed truth (v4.47 Enh5): the playing track may
    // sit outside the chosen pool. Its strict category
    // and measured tempo still guide the plan (section
    // source stays on top inside the planner). An
    // unknown-category current track converts to null
    // here, so it can never be read as Songs.
    val seedTrack = remember(currentSong, recordEvents) {
        currentSong?.toAutoDjTrack(recordEvents = recordEvents)
    }
    LaunchedEffect(
        playablePool, source, mode, currentSong?.id, seedTrack,
    ) {
        plan = AutoDjPlan(emptyList(), source.category, 0, 0)
        plan = withContext(Dispatchers.Default) {
            AutoDjPolicy.plan(
                pool = poolTracks,
                source = source,
                mode = mode,
                seedId = currentSong?.id,
                history = playerViewModel.autoDjHistory(),
                seedCategory = seedTrack?.category,
                seedBpm = seedTrack?.bpm,
                seedEnergy = seedTrack?.energy,
            )
        }
    }
    val byId = remember(playablePool) {
        playablePool.associateBy { it.id }
    }
    val mixSongs = plan.tracks.mapNotNull { byId[it.id] }
    // Honest known count (v3.70): NaN / out-of-range BPM
    // is unknown, not known.
    val knownCount = AutoDjPolicy.knownCount(poolTracks)

    Text(
        text = stringResource(R.string.autodj_title),
        style = MaterialTheme.typography.headlineSmall,
        modifier = Modifier.semantics { heading() },
    )
    Text(
        text = stringResource(R.string.autodj_note),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    Text(
        text = stringResource(R.string.autodj_source),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.semantics { heading() },
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(
            AutoDjSource.SONGS to R.string.autodj_source_songs,
            AutoDjSource.NAAT to R.string.autodj_source_naat,
            AutoDjSource.QAWWALI to R.string.autodj_source_qawwali,
        ).forEach { (value, label) ->
            FilterChip(
                selected = source == value,
                onClick = {
                    sourceName = value.name
                    settings.autoDjSource = value
                    savedName = null
                },
                label = { Text(stringResource(label)) },
            )
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(
            AutoDjSource.FAVOURITES to R.string.autodj_source_favourites,
            AutoDjSource.PLAYLIST to R.string.autodj_source_playlist,
        ).forEach { (value, label) ->
            FilterChip(
                selected = source == value,
                onClick = {
                    sourceName = value.name
                    settings.autoDjSource = value
                    savedName = null
                },
                label = { Text(stringResource(label)) },
            )
        }
    }
    if (source == AutoDjSource.PLAYLIST) {
        Text(
            text = stringResource(R.string.autodj_pick_playlist),
            style = MaterialTheme.typography.titleSmall,
        )
        libraries.forEach { entry ->
            Card(
                modifier = Modifier.fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .selectable(
                        selected = playlistId == entry.library.id,
                        role = Role.RadioButton,
                    ) { playlistId = entry.library.id },
            ) {
                Text(
                    text = (if (playlistId == entry.library.id) {
                        "● "
                    } else {
                        "○ "
                    }) + entry.library.name +
                        " (" + entry.songCount + ")",
                    modifier = Modifier.padding(12.dp),
                )
            }
        }
    }

    Text(
        text = stringResource(R.string.autodj_mode),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.semantics { heading() },
    )
    listOf(
        AutoDjMode.LONG_DRIVE to
            (R.string.autodj_mode_long_drive to
                R.string.autodj_mode_long_drive_sub),
        AutoDjMode.HIGH_ENERGY to
            (R.string.autodj_mode_party to
                R.string.autodj_mode_party_sub),
        AutoDjMode.LATE_NIGHT to
            (R.string.autodj_mode_chill to
                R.string.autodj_mode_chill_sub),
        AutoDjMode.MATCH_CURRENT to
            (R.string.autodj_mode_match to
                R.string.autodj_mode_match_sub),
    ).forEach { (value, labels) ->
        Card(
            modifier = Modifier.fillMaxWidth()
                .heightIn(min = 48.dp)
                .selectable(
                    selected = mode == value,
                    role = Role.RadioButton,
                ) {
                    modeName = value.name
                    settings.autoDjMode = value
                    savedName = null
                },
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text(
                    text = (if (mode == value) "● " else "○ ") +
                        stringResource(labels.first),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = stringResource(labels.second),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    Text(
        text = stringResource(R.string.autodj_crossfade),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.semantics { heading() },
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AutoDjPolicy.CROSSFADE_CHOICES.forEach { seconds ->
            FilterChip(
                selected = crossfade == seconds,
                onClick = {
                    crossfade = seconds
                    settings.autoDjCrossfadeSeconds = seconds
                },
                label = {
                    Text(
                        stringResource(
                            R.string.autodj_crossfade_seconds, seconds,
                        ),
                    )
                },
            )
        }
    }

    Text(
        text = stringResource(
            R.string.autodj_known, knownCount,
            (playablePool.size - knownCount).coerceAtLeast(0),
        ),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    // Read-only freshness diagnostic (v3.72): how many
    // measurements are fresh, stale (ignored until
    // re-measured, never deleted) and still unknown.
    val freshness = remember(pool) {
        AutoDjFreshness.counts(
            pool.map { it.djBpm to it.djAnalyzedAt },
            System.currentTimeMillis(),
        )
    }
    if (freshness.stale > 0) {
        Text(
            text = stringResource(
                R.string.autodj_stale_count, freshness.stale,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (scan.running) {
        LinearProgressIndicator(
            progress = {
                if (scan.total > 0) {
                    scan.done.toFloat() / scan.total
                } else {
                    0f
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = stringResource(
                R.string.autodj_analyzing, scan.done, scan.total,
            ) + (scan.currentTitle?.let { " — $it" } ?: ""),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.semantics {
                liveRegion = LiveRegionMode.Polite
            },
        )
        OutlinedButton(onClick = { analysis.cancelScan() }) {
            Text(stringResource(R.string.autodj_analyze_cancel))
        }
    } else if (pool.isNotEmpty() && knownCount < pool.size) {
        OutlinedButton(onClick = { analysis.requestScan(pool) }) {
            Text(stringResource(R.string.autodj_analyze))
        }
    }

    Text(
        text = stringResource(R.string.autodj_preview),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.semantics { heading() },
    )
    if (mixSongs.isEmpty()) {
        Text(
            text = stringResource(R.string.autodj_empty),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    if (missingExcluded > 0) {
        Text(
            text = stringResource(
                R.string.autodj_missing_excluded, missingExcluded,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (plan.excludedOtherCategory > 0) {
        Text(
            text = stringResource(
                R.string.autodj_excluded, plan.excludedOtherCategory,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    plan.tracks.forEachIndexed { index, track ->
        val song = byId[track.id] ?: return@forEachIndexed
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text(
                    text = "${index + 1}. " +
                        com.offerpk.musicdownloader.playback.BidiTitle.wrap(song.title),
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                )
                val badge = if (track.known) {
                    stringResource(
                        R.string.autodj_bpm,
                        (track.bpm ?: 0f).roundToInt(),
                    ) + " • " + stringResource(
                        when (AutoDjPolicy.energyBucket(track.energy)) {
                            0 -> R.string.autodj_energy_calm
                            1 -> R.string.autodj_energy_medium
                            2 -> R.string.autodj_energy_high
                            // Unknown energy is its own label
                            // (v3.75), never dressed as medium.
                            else -> R.string.autodj_energy_unknown
                        },
                    )
                } else {
                    stringResource(R.string.autodj_unknown_tempo)
                }
                Text(
                    text = badge,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }

    val context = LocalContext.current
    if (mixSongs.isNotEmpty()) {
        Button(
            onClick = {
                if (!playerViewModel.playAutoDj(
                        mixSongs, crossfade,
                        category = plan.category,
                    )
                ) {
                    android.widget.Toast.makeText(
                        context,
                        R.string.queue_category_mismatch,
                        android.widget.Toast.LENGTH_LONG,
                    ).show()
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.autodj_play))
        }
        OutlinedButton(
            onClick = {
                val name = "Auto-DJ " + mode.name.lowercase()
                    .replace('_', ' ') + " " +
                    (plan.category?.name ?: "")
                onSavePlaylist(name.trim(), mixSongs)
                savedName = name.trim()
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.autodj_save_playlist))
        }
    }
    if (djActive) {
        OutlinedButton(
            onClick = { playerViewModel.stopAutoDj() },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.autodj_stop))
        }
    }
    savedName?.let { name ->
        Text(
            text = stringResource(R.string.autodj_saved, name),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.semantics {
                liveRegion = LiveRegionMode.Polite
            },
        )
    }
}
