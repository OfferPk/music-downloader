package com.offerpk.musicdownloader.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.MusicApp
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.ai.AiDailySongsManager
import com.offerpk.musicdownloader.ai.AiDailySongsWork
import com.offerpk.musicdownloader.ai.AiGeminiIdeasPolicy
import com.offerpk.musicdownloader.ai.AiGeminiIdeasStore
import com.offerpk.musicdownloader.ai.AiIndexEntry
import com.offerpk.musicdownloader.ai.AiIndexPolicy
import com.offerpk.musicdownloader.ai.AiIndexStore
import com.offerpk.musicdownloader.ai.AiSongEntry
import com.offerpk.musicdownloader.ai.AiRecordPolicy
import com.offerpk.musicdownloader.ai.AiRecordStore
import com.offerpk.musicdownloader.ai.AiSongStatus
import com.offerpk.musicdownloader.ai.AiSongsStore
import com.offerpk.musicdownloader.ai.GeminiKeyStatus
import com.offerpk.musicdownloader.ai.GeminiKeyStore
import com.offerpk.musicdownloader.ai.GeminiPodcastClient
import com.offerpk.musicdownloader.ai.PodcastAiPolicy
import com.offerpk.musicdownloader.ai.PodcastAiStore
import com.offerpk.musicdownloader.ai.PodcastFeedback
import com.offerpk.musicdownloader.ai.PodcastFeedbackAction
import com.offerpk.musicdownloader.ai.PodcastHistoryItem
import com.offerpk.musicdownloader.ai.PodcastRecommendation
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.SettingsStore
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.download.PodcastEpisode
import com.offerpk.musicdownloader.download.PodcastSubscription
import java.util.Locale
import kotlinx.coroutines.launch

/**
 * Settings: the user's own Gemini key + AI daily songs
 * switches (v3.63). The key field is always masked and the
 * saved key is never shown back.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GeminiSettingsSection(settings: SettingsStore) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val keyStore = remember(context) { GeminiKeyStore(context) }
    var hasKey by remember { mutableStateOf(keyStore.hasKey()) }
    var keyText by remember { mutableStateOf("") }
    var statusRes by remember { mutableStateOf<Int?>(null) }
    var testing by remember { mutableStateOf(false) }
    var dailyEnabled by remember {
        mutableStateOf(settings.aiDailySongsEnabled)
    }
    var wifiOnly by remember { mutableStateOf(settings.aiDailyWifiOnly) }
    val todayCount = remember(dailyEnabled) {
        val today = PodcastAiPolicy.today()
        AiSongsStore(context).load().entries.count {
            it.day == today && it.status != AiSongStatus.FAILED &&
                it.status != AiSongStatus.REMOVED
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.ai_settings_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(R.string.ai_settings_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(
                    if (hasKey) {
                        R.string.ai_key_saved
                    } else {
                        R.string.ai_key_not_saved
                    },
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
            OutlinedTextField(
                value = keyText,
                onValueChange = { keyText = it },
                label = { Text(stringResource(R.string.ai_key_label)) },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Button(
                    onClick = {
                        if (keyStore.save(keyText)) {
                            hasKey = true
                            keyText = ""
                            statusRes = R.string.ai_key_saved
                        } else {
                            statusRes = R.string.ai_key_save_failed
                        }
                    },
                    enabled = keyText.isNotBlank() && !testing,
                ) {
                    Text(stringResource(R.string.ai_key_save))
                }
                OutlinedButton(
                    onClick = {
                        val candidate = keyText.ifBlank {
                            keyStore.read().orEmpty()
                        }
                        testing = true
                        statusRes = R.string.ai_key_testing
                        scope.launch {
                            val result =
                                GeminiPodcastClient.testKey(candidate)
                            testing = false
                            statusRes = when (result) {
                                GeminiKeyStatus.OK -> R.string.ai_key_ok
                                GeminiKeyStatus.INVALID ->
                                    R.string.ai_key_invalid
                                GeminiKeyStatus.RATE_LIMITED ->
                                    R.string.ai_key_rate
                                GeminiKeyStatus.NETWORK,
                                GeminiKeyStatus.UNKNOWN,
                                -> R.string.ai_key_network
                            }
                        }
                    },
                    enabled = !testing &&
                        (keyText.isNotBlank() || hasKey),
                ) {
                    Text(stringResource(R.string.ai_key_test))
                }
                if (hasKey) {
                    OutlinedButton(
                        onClick = {
                            keyStore.delete()
                            hasKey = false
                            keyText = ""
                            statusRes = R.string.ai_key_deleted
                        },
                        enabled = !testing,
                    ) {
                        Text(stringResource(R.string.ai_key_delete))
                    }
                }
            }
            statusRes?.let { res ->
                Text(
                    text = stringResource(res),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            AiSwitchRow(
                title = stringResource(R.string.ai_daily_title),
                description = stringResource(R.string.ai_daily_desc),
                checked = dailyEnabled,
                onCheckedChange = {
                    dailyEnabled = it
                    settings.aiDailySongsEnabled = it
                    AiDailySongsWork.sync(context)
                },
            )
            AiSwitchRow(
                title = stringResource(R.string.ai_daily_wifi),
                description = stringResource(R.string.ai_daily_wifi_desc),
                checked = wifiOnly,
                onCheckedChange = {
                    wifiOnly = it
                    settings.aiDailyWifiOnly = it
                    AiDailySongsWork.sync(context)
                },
            )
            Text(
                text = stringResource(
                    R.string.ai_daily_status, todayCount,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(
                onClick = {
                    PodcastAiStore(context).reset()
                    AiSongsStore(context).resetLearning()
                    AiRecordStore(context).reset()
                    statusRes = R.string.ai_reset_done
                },
            ) {
                Text(stringResource(R.string.ai_reset_learning))
            }
        }
    }
}

@Composable
private fun AiSwitchRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

/**
 * Today's AI podcast card (v3.63) at the top of the Podcast
 * tab: one pick a day, Skip learns dislike, Listen plays
 * through the existing podcast player.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PodcastAiCard(
    episodes: List<PodcastEpisode>,
    subscriptions: List<PodcastSubscription>,
    engineReady: Boolean,
    onListen: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember(context) { PodcastAiStore(context) }
    var recommendation by remember {
        mutableStateOf<PodcastRecommendation?>(null)
    }
    var loading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var started by remember { mutableStateOf(false) }

    suspend fun generate() {
        if (loading) return
        loading = true
        failed = false
        try {
            val today = PodcastAiPolicy.today()
            var state = store.load()
            if (PodcastAiPolicy.isForToday(state.today, today)) {
                recommendation = state.today
                return
            }
            val history = episodes.map {
                PodcastHistoryItem(
                    id = it.id,
                    title = it.title,
                    channel = it.show,
                    durationMs = it.durationMs,
                    positionMs = it.positionMs,
                    played = it.played,
                )
            }
            val profile = PodcastAiPolicy.buildProfile(
                history,
                subscriptions.map { it.title },
                state.feedback,
            )
            val excluded = history.map { it.id }.toSet() +
                state.feedback.map { it.id }.toSet()
            val urdu = Locale.getDefault().language == "ur"
            val recordSummary = AiRecordPolicy.summaryForGemini(
                AiRecordPolicy.totals(
                    AiRecordPolicy.rows(
                        AiSongsStore(context).load().entries,
                        emptyList(),
                        AiRecordStore(context).load(),
                    ),
                ),
            )
            val geminiPlan = GeminiKeyStore(context).read()?.let { key ->
                GeminiPodcastClient.plan(key, profile, urdu, recordSummary)
            }
            val app = context.applicationContext as? MusicApp
            val query = geminiPlan?.query
                ?: PodcastAiPolicy.localQuery(profile)
            val candidates = if (engineReady && app != null) {
                app.searchEngine.search(query, maxResults = 20)
                    .getOrDefault(emptyList())
            } else {
                emptyList()
            }
            val best = PodcastAiPolicy.rankCandidates(
                candidates, profile, excluded,
            ).firstOrNull()
            val pick = if (best != null) {
                PodcastRecommendation(
                    videoId = best.videoId,
                    title = best.title,
                    channel = best.artist,
                    durationSec = best.durationSec,
                    thumbnailUrl = best.thumbnailUrl,
                    reason = geminiPlan?.reason?.takeIf {
                        it.isNotBlank()
                    } ?: PodcastAiPolicy.localReason(profile),
                    fromGemini = geminiPlan != null,
                    day = today,
                )
            } else {
                // Offline fallback: an unplayed episode already
                // on the phone, never an invented pick.
                episodes.firstOrNull {
                    !it.played && it.id !in excluded &&
                        it.positionMs == 0L
                }?.let { episode ->
                    PodcastRecommendation(
                        videoId = episode.id,
                        title = episode.title,
                        channel = episode.show,
                        durationSec = episode.durationMs / 1000L,
                        thumbnailUrl = null,
                        reason = PodcastAiPolicy.localReason(profile),
                        fromGemini = false,
                        day = today,
                    )
                }
            }
            if (pick == null) {
                failed = true
                recommendation = null
            } else {
                state = state.copy(today = pick)
                store.save(state)
                recommendation = pick
            }
        } finally {
            loading = false
        }
    }

    LaunchedEffect(engineReady) {
        if (!started) {
            started = true
            generate()
        } else if (engineReady && recommendation == null && failed) {
            generate()
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.pc_ai_title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f)
                        .semantics { heading() },
                )
                AssistChip(
                    onClick = { },
                    label = { Text(stringResource(R.string.ai_badge)) },
                )
            }
            Text(
                text = stringResource(R.string.pc_ai_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val pick = recommendation
            when {
                loading -> Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(22.dp),
                    )
                    Text(stringResource(R.string.pc_ai_loading))
                }
                pick != null -> {
                    Text(
                        text = pick.title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = listOf(
                            pick.channel,
                            if (pick.durationSec > 0) {
                                stringResource(
                                    R.string.pc_ai_minutes,
                                    (pick.durationSec / 60).toInt()
                                        .coerceAtLeast(1),
                                )
                            } else {
                                ""
                            },
                        ).filter { it.isNotBlank() }
                            .joinToString(" • "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (pick.reason.isNotBlank()) {
                        Text(
                            text = pick.reason,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    Text(
                        text = stringResource(
                            if (pick.fromGemini) {
                                R.string.pc_ai_gemini
                            } else {
                                R.string.pc_ai_local
                            },
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    // Big Listen/Skip (v3.68): full-width,
                    // easy one-thumb choice at 360px.
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement =
                        Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            modifier = Modifier.weight(1f)
                                .height(56.dp),
                            onClick = {
                                val state = store.load()
                                store.save(
                                    state.copy(
                                        feedback = state.feedback +
                                            PodcastFeedback(
                                                id = pick.videoId,
                                                title = pick.title,
                                                channel = pick.channel,
                                                action =
                                                PodcastFeedbackAction.LISTEN,
                                                atMs =
                                                System.currentTimeMillis(),
                                            ),
                                    ),
                                )
                                onListen(pick.watchUrl)
                            },
                        ) {
                            Text(stringResource(R.string.pc_ai_listen))
                        }
                        OutlinedButton(
                            modifier = Modifier.weight(1f)
                                .height(56.dp),
                            onClick = {
                                val today = PodcastAiPolicy.today()
                                var state = store.load()
                                val skips = if (state.skipsDay == today) {
                                    state.skipsToday + 1
                                } else {
                                    1
                                }
                                state = state.copy(
                                    feedback = state.feedback +
                                        PodcastFeedback(
                                            id = pick.videoId,
                                            title = pick.title,
                                            channel = pick.channel,
                                            action =
                                            PodcastFeedbackAction.SKIP,
                                            atMs =
                                            System.currentTimeMillis(),
                                        ),
                                    today = null,
                                    skipsDay = today,
                                    skipsToday = skips,
                                )
                                store.save(state)
                                recommendation = null
                                if (skips <=
                                    PodcastAiPolicy.MAX_SKIPS_PER_DAY
                                ) {
                                    scope.launch { generate() }
                                } else {
                                    failed = true
                                }
                            },
                        ) {
                            Text(stringResource(R.string.pc_ai_skip))
                        }
                    }
                }
                else -> {
                    Text(
                        text = stringResource(R.string.pc_ai_none),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    OutlinedButton(
                        onClick = { scope.launch { generate() } },
                    ) {
                        Text(stringResource(R.string.pc_ai_refresh))
                    }
                }
            }
        }
    }
}

/**
 * AI Downloads section inside the open Library category
 * (v3.63): only that category's AI songs, each with a clear
 * AI badge. Remove hides it here and teaches dislike; the
 * library file is never deleted by this section.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiDownloadsSection(
    songs: List<Song>,
    section: ContentCategory,
    onPlay: (Song, List<Song>) -> Unit,
    onToggleFavourite: (Song) -> Unit = {},
    onDelete: (Song) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableStateOf(0) }
    var moreBusy by remember { mutableStateOf(false) }
    var moreStatus by remember { mutableStateOf<String?>(null) }
    var indexEntries by remember {
        mutableStateOf(AiIndexStore(context).cached())
    }
    var indexDeleted by remember {
        mutableStateOf(AiIndexStore(context).deletedKeys())
    }
    LaunchedEffect(section) {
        indexEntries = AiIndexStore(context).fetchOrCache()
    }
    val entries = remember(songs, section, refresh) {
        AiSongsStore(context).load().entries
            .filter {
                it.category == section &&
                    it.status != AiSongStatus.REMOVED &&
                    it.status != AiSongStatus.FAILED
            }
            .sortedByDescending { it.addedAtMs }
            .take(20)
    }
    val allEntries = remember(songs, section, refresh) {
        AiSongsStore(context).load().entries
            .filter { it.category == section }
    }
    val recordRows = remember(songs, section, refresh) {
        AiRecordPolicy.rows(
            allEntries, songs, AiRecordStore(context).load(),
        )
    }
    val totals = remember(recordRows) { AiRecordPolicy.totals(recordRows) }
    val rowById = remember(recordRows) {
        recordRows.associateBy { it.entry.videoId }
    }
    val songById = remember(songs) { songs.associateBy { it.videoId } }
    val playable = entries.mapNotNull { songById[it.videoId] }
        .filter { it.category == section.name }
    // Gemini ideas (v3.68): review rows, arc order, source
    // audit, stale cleanup — all phone-only state.
    val ideasState = remember(songs, section, refresh) {
        AiGeminiIdeasStore(context).load()
    }
    val reviewItems = ideasState.review.filter {
        it.wantedCategory == section
    }
    val arc = remember(playable) {
        AiGeminiIdeasPolicy.arcOrder(playable)
    }
    val arcSongs = arc.map { it.first }
    val sourceScores = remember(recordRows, ideasState) {
        AiGeminiIdeasPolicy.sourceScores(
            recordRows, ideasState.muted,
        ).take(5)
    }
    val staleRows = remember(recordRows) {
        AiGeminiIdeasPolicy.staleAiSongs(recordRows)
    }
    var cleanupConfirm by remember { mutableStateOf(false) }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.ai_downloads_title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f)
                        .semantics { heading() },
                )
                AssistChip(
                    onClick = { },
                    label = { Text(stringResource(R.string.ai_badge)) },
                )
            }
            Text(
                text = stringResource(R.string.ai_downloads_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // Clear account (v3.64, hisaab v3.66): downloaded /
            // still in library / liked / kept / plays / full /
            // skipped / removed / deleted.
            Text(
                text = stringResource(
                    R.string.ai_record_totals,
                    totals.total, totals.inLibrary, totals.liked,
                    totals.kept, totals.plays, totals.fullPlays,
                    totals.skips, totals.removed, totals.deleted,
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
            // Anti-Mix Review (v3.68): doubtful category,
            // user decides, never auto-downloaded.
            if (reviewItems.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.ai_review_title),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = stringResource(R.string.ai_review_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
                reviewItems.forEach { item ->
                    Column(
                        verticalArrangement =
                        Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = item.title,
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = stringResource(
                                R.string.ai_review_row,
                                item.detectedCategory.label,
                                item.wantedCategory.label,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                        FlowRow(
                            horizontalArrangement =
                            Arrangement.spacedBy(8.dp),
                            verticalArrangement =
                            Arrangement.spacedBy(4.dp),
                        ) {
                            ContentCategory.entries.forEach { cat ->
                                OutlinedButton(
                                    onClick = {
                                        scope.launch {
                                            val app = context
                                                .applicationContext
                                                as? MusicApp
                                                ?: return@launch
                                            val store =
                                                AiSongsStore(context)
                                            val state = store.load()
                                            if (state.entries.none {
                                                    it.videoId ==
                                                        item.videoId
                                                }
                                            ) {
                                                store.save(
                                                    state.copy(
                                                        entries =
                                                        state.entries +
                                                            AiSongEntry(
                                                                videoId =
                                                                item.videoId,
                                                                title =
                                                                item.title,
                                                                artist =
                                                                item.artist,
                                                                category =
                                                                cat,
                                                                day =
                                                                PodcastAiPolicy
                                                                    .today(),
                                                                attempts = 1,
                                                                sourceQuery =
                                                                item.sourceQuery,
                                                                durationSec =
                                                                item.durationSec,
                                                            ),
                                                    ),
                                                )
                                            }
                                            app.downloadEngine
                                                .download(
                                                    "https://www.youtube.com/watch?v=${item.videoId}",
                                                    category = cat,
                                                )
                                            AiGeminiIdeasStore(
                                                context,
                                            ).removeReview(
                                                item.videoId,
                                            )
                                            refresh++
                                        }
                                    },
                                ) {
                                    Text(cat.label)
                                }
                            }
                            OutlinedButton(
                                onClick = {
                                    AiGeminiIdeasStore(context)
                                        .removeReview(item.videoId)
                                    refresh++
                                },
                            ) {
                                Text(
                                    stringResource(
                                        R.string.ai_review_dismiss,
                                    ),
                                )
                            }
                        }
                    }
                }
            }
            // Mini Radio Arc (v3.68).
            if (arcSongs.size >= 2) {
                Text(
                    text = stringResource(R.string.ai_arc_title),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = stringResource(R.string.ai_arc_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
                Text(
                    text = arc.joinToString(" → ") { (song, slot) ->
                        stringResource(
                            when (slot) {
                                AiGeminiIdeasPolicy.ArcSlot
                                    .WARM_UP -> R.string.ai_arc_warm
                                AiGeminiIdeasPolicy.ArcSlot
                                    .HIGH_ENERGY ->
                                    R.string.ai_arc_high
                                AiGeminiIdeasPolicy.ArcSlot
                                    .CLASSIC ->
                                    R.string.ai_arc_classic
                                AiGeminiIdeasPolicy.ArcSlot
                                    .COOL_DOWN ->
                                    R.string.ai_arc_cool
                            },
                        ) + ": " + song.title
                    },
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                Button(
                    onClick = {
                        onPlay(arcSongs.first(), arcSongs)
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.ai_arc_play))
                }
            }
            // Source Audit (v3.68) + tombstone count.
            if (sourceScores.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.ai_source_title),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.semantics { heading() },
                )
                sourceScores.forEach { score ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement =
                        Arrangement.spacedBy(8.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(
                                    R.string.ai_source_row,
                                    score.sourceKey, score.brought,
                                    score.liked, score.deleted,
                                    score.score,
                                ),
                                style = MaterialTheme.typography
                                    .bodySmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (score.muted) {
                                Text(
                                    text = stringResource(
                                        R.string.ai_source_muted,
                                    ),
                                    style = MaterialTheme.typography
                                        .bodySmall,
                                    color = MaterialTheme.colorScheme
                                        .error,
                                )
                            }
                        }
                        if (score.muted) {
                            OutlinedButton(
                                onClick = {
                                    AiGeminiIdeasStore(context)
                                        .unmute(score.sourceKey)
                                    refresh++
                                },
                            ) {
                                Text(
                                    stringResource(
                                        R.string.ai_source_unmute,
                                    ),
                                )
                            }
                        }
                    }
                }
                Text(
                    text = stringResource(
                        R.string.ai_tombstone_count,
                        ideasState.tombstones.size,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
            }
            // 14-day cleanup (v3.68): confirm first, files
            // stay unless deleted in Library by the user.
            if (staleRows.isNotEmpty()) {
                OutlinedButton(
                    onClick = { cleanupConfirm = true },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        stringResource(
                            R.string.ai_cleanup_button,
                            staleRows.size,
                        ),
                    )
                }
            }
            if (cleanupConfirm) {
                androidx.compose.material3.AlertDialog(
                    onDismissRequest = { cleanupConfirm = false },
                    title = {
                        Text(
                            stringResource(
                                R.string.ai_cleanup_title,
                            ),
                        )
                    },
                    text = {
                        Text(
                            stringResource(
                                R.string.ai_cleanup_desc,
                                staleRows.size,
                            ),
                        )
                    },
                    confirmButton = {
                        Button(
                            onClick = {
                                val store = AiSongsStore(context)
                                staleRows.forEach { row ->
                                    store.remove(row.entry.videoId)
                                }
                                cleanupConfirm = false
                                refresh++
                            },
                        ) {
                            Text(
                                stringResource(
                                    R.string.ai_cleanup_confirm,
                                ),
                            )
                        }
                    },
                    dismissButton = {
                        OutlinedButton(
                            onClick = { cleanupConfirm = false },
                        ) {
                            Text(
                                stringResource(
                                    R.string.ai_cleanup_cancel,
                                ),
                            )
                        }
                    },
                )
            }
            // One place (v3.66): like these? Download five
            // more, same playlist-mood rules, learning from
            // every like/skip/delete so far.
            Text(
                text = stringResource(R.string.ai_like_these),
                style = MaterialTheme.typography.bodyMedium,
            )
            Button(
                onClick = {
                    if (moreBusy) return@Button
                    moreBusy = true
                    moreStatus = null
                    scope.launch {
                        val app = context.applicationContext
                            as? MusicApp
                        moreStatus = if (app == null) {
                            "engine_not_ready"
                        } else {
                            runCatching {
                                AiDailySongsManager.runMore(
                                    app, section,
                                )
                            }.getOrDefault("no_candidates")
                        }
                        moreBusy = false
                        refresh++
                    }
                },
                enabled = !moreBusy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    stringResource(
                        if (moreBusy) {
                            R.string.ai_more_busy
                        } else {
                            R.string.ai_try_more
                        },
                    ),
                )
            }
            moreStatus?.let { status ->
                Text(
                    text = stringResource(
                        when {
                            status.startsWith("added_") ->
                                R.string.ai_more_added
                            status == "waiting_wifi" ->
                                R.string.ai_more_wifi
                            status == "off" -> R.string.ai_more_off
                            status == "low_storage" ->
                                R.string.ai_more_storage
                            else -> R.string.ai_more_none
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
            }
            if (entries.isEmpty()) {
                Text(
                    text = stringResource(R.string.ai_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                entries.forEach { entry ->
                    val song = songById[entry.videoId]
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            // Clear AI tag on every AI song here
                            // too (v3.65): a pill, not only the
                            // small "• AI" in the line below.
                            Row(
                                verticalAlignment =
                                Alignment.CenterVertically,
                                horizontalArrangement =
                                Arrangement.spacedBy(6.dp),
                            ) {
                                val aiLabel = stringResource(
                                    R.string.ai_download_tag,
                                )
                                Text(
                                    text = stringResource(
                                        R.string.ai_badge,
                                    ),
                                    style = MaterialTheme.typography
                                        .labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme
                                        .onSecondaryContainer,
                                    maxLines = 1,
                                    modifier = Modifier
                                        .background(
                                            color = MaterialTheme
                                                .colorScheme
                                                .secondaryContainer,
                                            shape =
                                            RoundedCornerShape(50),
                                        )
                                        .padding(
                                            horizontal = 7.dp,
                                            vertical = 1.dp,
                                        )
                                        .semantics {
                                            contentDescription =
                                                aiLabel
                                        },
                                )
                                Text(
                                    text = song?.title ?: entry.title,
                                    style = MaterialTheme.typography
                                        .bodyLarge,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            val row = rowById[entry.videoId]
                            Text(
                                text = listOf(
                                    song?.uploader ?: entry.artist,
                                    if (song == null) {
                                        stringResource(R.string.ai_queued)
                                    } else {
                                        stringResource(R.string.ai_badge)
                                    },
                                ).filter { it.isNotBlank() }
                                    .joinToString(" • "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (row != null) {
                                Text(
                                    text = stringResource(
                                        R.string.ai_record_row,
                                        entry.sourceQuery.ifBlank {
                                            stringResource(
                                                R.string.ai_badge,
                                            )
                                        },
                                        row.plays, row.fullPlays,
                                        row.skips,
                                    ) + listOfNotNull(
                                        if (row.liked) {
                                            stringResource(
                                                R.string.ai_liked,
                                            )
                                        } else {
                                            null
                                        },
                                        if (row.kept) {
                                            stringResource(
                                                R.string.ai_kept,
                                            )
                                        } else {
                                            null
                                        },
                                    ).joinToString("") { " • $it" },
                                    style = MaterialTheme.typography
                                        .bodySmall,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (entry.reason.isNotBlank()) {
                                Text(
                                    text = entry.reason,
                                    style = MaterialTheme.typography
                                        .bodySmall,
                                    color = MaterialTheme.colorScheme
                                        .primary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        Column(
                            verticalArrangement =
                            Arrangement.spacedBy(4.dp),
                        ) {
                            if (song != null) {
                                Button(
                                    onClick = { onPlay(song, arcSongs) },
                                ) {
                                    Text(stringResource(R.string.pc_play))
                                }
                                OutlinedButton(
                                    onClick = {
                                        onToggleFavourite(song)
                                        refresh++
                                    },
                                ) {
                                    Text(
                                        stringResource(
                                            if (song.isFavourite) {
                                                R.string.ai_liked
                                            } else {
                                                R.string.ai_like
                                            },
                                        ),
                                    )
                                }
                                OutlinedButton(
                                    onClick = {
                                        val kept = rowById[entry.videoId]
                                            ?.kept == true
                                        AiRecordStore(context)
                                            .setKept(entry.videoId, !kept)
                                        refresh++
                                    },
                                ) {
                                    Text(stringResource(R.string.ai_keep))
                                }
                            }
                            OutlinedButton(
                                onClick = {
                                    AiSongsStore(context)
                                        .remove(entry.videoId)
                                    refresh++
                                },
                            ) {
                                Text(stringResource(R.string.ai_remove))
                            }
                            if (song != null) {
                                OutlinedButton(
                                    onClick = { onDelete(song) },
                                ) {
                                    Text(
                                        stringResource(R.string.ai_delete),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            // GitHub AI index (v3.64): metadata only, cached
            // for offline; audio downloads on this phone.
            val visibleIndex = AiIndexPolicy.visible(
                indexEntries, section, indexDeleted,
            ).take(10)
            Text(
                text = stringResource(R.string.ai_index_title),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(R.string.ai_index_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (visibleIndex.isEmpty()) {
                Text(
                    text = stringResource(R.string.ai_index_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                visibleIndex.forEach { item ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement =
                        Arrangement.spacedBy(8.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = item.name,
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = stringResource(
                                    R.string.ai_index_row,
                                    item.artist, item.score, item.date,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Column(
                            verticalArrangement =
                            Arrangement.spacedBy(4.dp),
                        ) {
                            Button(
                                onClick = {
                                    scope.launch {
                                        val app = context
                                            .applicationContext
                                            as? MusicApp
                                            ?: return@launch
                                        val results = app.searchEngine
                                            .search(
                                                item.source,
                                                maxResults = 10,
                                            ).getOrDefault(emptyList())
                                        val best = results.firstOrNull {
                                            com.offerpk.musicdownloader
                                                .data
                                                .ContentCategoryClassifier
                                                .classify(
                                                    it.title, it.artist,
                                                ) == section
                                        } ?: return@launch
                                        val store = AiSongsStore(context)
                                        val state = store.load()
                                        if (state.entries.none {
                                                it.videoId ==
                                                    best.videoId
                                            }
                                        ) {
                                            store.save(
                                                state.copy(
                                                    entries =
                                                    state.entries +
                                                        AiSongEntry(
                                                            videoId =
                                                            best.videoId,
                                                            title =
                                                            best.title,
                                                            artist =
                                                            best.artist,
                                                            category =
                                                            section,
                                                            day =
                                                            PodcastAiPolicy
                                                                .today(),
                                                            attempts = 1,
                                                            sourceQuery =
                                                            item.source,
                                                        ),
                                                ),
                                            )
                                        }
                                        app.downloadEngine.download(
                                            best.watchUrl,
                                            category = section,
                                        )
                                        refresh++
                                    }
                                },
                            ) {
                                Text(
                                    stringResource(
                                        R.string.ai_index_download,
                                    ),
                                )
                            }
                            OutlinedButton(
                                onClick = {
                                    AiIndexStore(context).delete(item)
                                    indexDeleted =
                                        AiIndexStore(context)
                                            .deletedKeys()
                                },
                            ) {
                                Text(stringResource(R.string.ai_delete))
                            }
                        }
                    }
                }
            }
        }
    }
}
