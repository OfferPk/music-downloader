package com.offerpk.musicdownloader.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.MusicApp
import com.offerpk.musicdownloader.data.EffectiveAppLanguage
import com.offerpk.musicdownloader.data.ListeningLedgerStore
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.ai.AiBatchPhase
import com.offerpk.musicdownloader.ai.AiDailySongsManager
import com.offerpk.musicdownloader.ai.GeminiGeneratePolicy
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
import com.offerpk.musicdownloader.ai.AiSongsPolicy
import com.offerpk.musicdownloader.ai.AiSongsStore
import com.offerpk.musicdownloader.ai.AiTombstone
import com.offerpk.musicdownloader.ai.AiVault
import com.offerpk.musicdownloader.download.AiJobOrigin
import com.offerpk.musicdownloader.download.ShareDownloadOutcome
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
import com.offerpk.musicdownloader.ai.PodcastAutoRecheckBus
import com.offerpk.musicdownloader.download.PodcastCategoryPlanner
import com.offerpk.musicdownloader.download.PodcastEpisode
import com.offerpk.musicdownloader.download.PodcastInterestLedgerStore
import com.offerpk.musicdownloader.download.PodcastSubscription
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Tombstone-write cancel (v4.50 Core 4): after a
 * tombstone lands without a videoId of its own
 * (Index delete, orphan backfill), cancel the
 * exact queued/held/waiting/running AI jobs the
 * fresh tombstones now block in [category]. A
 * manual copy stays untouched; an unreadable
 * record cancels nothing here (the publish gate
 * still fails closed for AI jobs).
 */
internal fun cancelAiJobsBlockedByTombstones(
    context: android.content.Context,
    category: ContentCategory,
) {
    val entries = AiSongsStore(context)
        .loadChecked()?.entries ?: return
    val tombstones = AiGeminiIdeasStore(context)
        .loadChecked()?.tombstones ?: return
    val engine = (context.applicationContext
        as? MusicApp)?.downloadEngine ?: return
    AiSongsPolicy.originsBlockedByTombstones(
        entries, tombstones, category,
    ).forEach { origin ->
        engine.cancelAiQueued(origin)
    }
}

/**
 * Pure status -> reason mapping (v3.91): exact
 * matches before prefixes, so waiting_next_batch is
 * reachable, and an unknown status says so honestly
 * instead of posing as "next batch".
 */
internal fun aiReasonRes(status: String): Int = when {
    status == "off" -> R.string.ai_reason_off
    status == "waiting_wifi" -> R.string.ai_reason_wifi
    status == "waiting_next_batch" -> R.string.ai_reason_next
    status == "search_backoff" -> R.string.ai_reason_backoff
    status == "low_storage" -> R.string.ai_reason_storage
    status == "engine_not_ready" -> R.string.ai_reason_engine
    status.startsWith("search_failed") ->
        R.string.ai_reason_search
    status.startsWith("no_candidates") ->
        R.string.ai_reason_none
    status.startsWith("added_") ||
        status.startsWith("mixed_") -> R.string.ai_reason_added
    status.startsWith("partial_") ->
        R.string.ai_reason_partial
    status.startsWith("already_queued") ->
        R.string.ai_reason_already
    // v4.49 Enh 3: queue refused, not "no song".
    status.startsWith("queue_refused") ->
        R.string.ai_reason_queue_refused
    status == "save_failed" -> R.string.ai_reason_save_failed
    status == "store_unreadable" ->
        R.string.ai_reason_store_unreadable
    status.startsWith("waiting_") ||
        status.startsWith("checking_") ->
        R.string.ai_reason_waiting
    else -> R.string.ai_reason_unknown
}

/**
 * Try More status truth (v4.36): every output the batch
 * can return maps to its own prepared string with its
 * real counts — waiting/checking/mixed/already/search
 * failure never collapse into "no song matched" again.
 * Pure: status in, (string res, count args) out; the
 * category suffix a forced run appends (_SONGS etc.)
 * is part of the grammar, never shown raw. An unknown
 * status says so honestly.
 */
internal data class AiMoreStatusText(
    val res: Int,
    val args: List<Int> = emptyList(),
)

internal fun aiMoreStatusText(status: String): AiMoreStatusText {
    val value = status.trim()
    fun counted(
        pattern: Regex,
        res: Int,
    ): AiMoreStatusText? =
        pattern.matchEntire(value)?.let { match ->
            val counts = match.groupValues.drop(1)
                .mapNotNull { it.toIntOrNull() }
            if (counts.size == match.groupValues.size - 1 &&
                counts.all { it > 0 }
            ) {
                AiMoreStatusText(res, counts)
            } else {
                null
            }
        }
    return counted(
        Regex("""added_(\d+)(?:_[A-Z]+)?"""),
        R.string.ai_more_added_count,
    ) ?: counted(
        Regex("""waiting_(\d+)(?:_[A-Z]+)?"""),
        R.string.ai_more_waiting_count,
    ) ?: counted(
        Regex("""checking_(\d+)(?:_[A-Z]+)?"""),
        R.string.ai_more_checking_count,
    ) ?: counted(
        Regex("""mixed_q(\d+)_w(\d+)_c(\d+)(?:_[A-Z]+)?"""),
        R.string.ai_more_mixed_count,
    ) ?: counted(
        // v4.49 Enh 3: exact refused count, category
        // suffix is grammar, never shown raw.
        Regex("""queue_refused_(\d+)(?:_[A-Z]+)?"""),
        R.string.ai_more_queue_refused_count,
    ) ?: when {
        value == "waiting_wifi" ->
            AiMoreStatusText(R.string.ai_more_wifi)
        value == "off" -> AiMoreStatusText(R.string.ai_more_off)
        value == "low_storage" ->
            AiMoreStatusText(R.string.ai_more_storage)
        value.startsWith("already_queued") ->
            AiMoreStatusText(R.string.ai_more_already_queued)
        value.startsWith("no_candidates") ->
            AiMoreStatusText(R.string.ai_more_none)
        value.startsWith("search_failed") ->
            AiMoreStatusText(R.string.ai_reason_search)
        value.startsWith("partial_") ->
            AiMoreStatusText(R.string.ai_reason_partial)
        // Every other known gate/status reuses the exact
        // reason wording Settings already shows.
        value in setOf(
            "engine_not_ready", "search_backoff",
            "waiting_next_batch", "save_failed",
            "store_unreadable",
        ) -> AiMoreStatusText(aiReasonRes(value))
        else -> AiMoreStatusText(R.string.ai_reason_unknown)
    }
}

/**
 * AI row label truth (v4.36): the label follows the
 * entry's own status and whether its song is really in
 * the library — a queued row never claims "Downloading"
 * (it may be waiting/checking), and a downloaded row
 * whose song left the library says so instead of
 * posing as queued.
 */
internal enum class AiRowLabel {
    QUEUED, IN_LIBRARY, MISSING_FROM_LIBRARY, FAILED,
    REMOVED,
}

internal fun aiRowLabel(
    status: AiSongStatus,
    inLibrary: Boolean,
): AiRowLabel = when (status) {
    AiSongStatus.QUEUED -> AiRowLabel.QUEUED
    AiSongStatus.DOWNLOADED -> if (inLibrary) {
        AiRowLabel.IN_LIBRARY
    } else {
        AiRowLabel.MISSING_FROM_LIBRARY
    }
    AiSongStatus.FAILED -> AiRowLabel.FAILED
    AiSongStatus.REMOVED -> AiRowLabel.REMOVED
}

/**
 * FAILED-entry retry truth (v4.36), pure: a failed row
 * may retry only while the fresh deduped verdict for
 * its (videoId, category) is still FAILED. A REMOVED
 * verdict — Chief removed it — never comes back through
 * retry, and neither does a row another run already
 * queued or landed. The tombstone/mute gate itself is
 * AiGeminiIdeasPolicy.gateBlock at tap time, on fresh
 * state, exactly like Review/Index picks.
 */
internal object AiFailedRetryPolicy {

    /** Deduped FAILED rows of one section, newest first. */
    fun failedEntries(
        entries: List<AiSongEntry>,
        section: ContentCategory,
    ): List<AiSongEntry> =
        AiSongsPolicy.dedupeEntries(entries)
            .filter {
                it.category == section &&
                    it.status == AiSongStatus.FAILED
            }
            .sortedByDescending { it.addedAtMs }

    fun mayRetry(
        entry: AiSongEntry,
        freshEntries: List<AiSongEntry>,
    ): Boolean {
        if (entry.status != AiSongStatus.FAILED) return false
        val verdict = AiSongsPolicy
            .dedupeEntries(freshEntries)
            .firstOrNull {
                it.videoId == entry.videoId &&
                    it.category == entry.category
            } ?: return false
        return verdict.status == AiSongStatus.FAILED
    }

    /**
     * The fresh queued row a manual retry saves before
     * any download starts: same song, section, origin
     * and reason; attempts restart at this try and the
     * day is today, so the bounded auto-retry/exhaustion
     * rules treat it as the new attempt it is.
     */
    fun retryEntry(
        entry: AiSongEntry,
        today: String,
    ): AiSongEntry = entry.copy(
        status = AiSongStatus.QUEUED,
        attempts = 1,
        day = today,
        removedReason = "",
        removedAtMs = 0L,
        // Retry clears the failure cause (v4.37): a
        // queued row must not keep claiming why an
        // earlier attempt failed.
        failedReason = "",
    )

    /** FAILED rows per page (v4.37 show-more paging). */
    const val PAGE_SIZE = 20

    /** Rows visible after [pages] show-more taps. */
    fun visibleCount(total: Int, pages: Int): Int =
        minOf(
            total.coerceAtLeast(0),
            PAGE_SIZE * pages.coerceAtLeast(1),
        )

    fun hasMore(total: Int, pages: Int): Boolean =
        visibleCount(total, pages) < total
}

/**
 * FAILED cause label (v4.37): the saved failure code,
 * never the chosen-reason. Unknown/legacy stays honest.
 */
internal fun aiFailedReasonRes(code: String): Int = when (code) {
    AiSongEntry.FAILED_EXHAUSTED ->
        R.string.ai_failed_reason_exhausted
    AiSongEntry.FAILED_QUEUE_REJECTED ->
        R.string.ai_failed_reason_queue_rejected
    AiSongEntry.FAILED_CANCELLED ->
        R.string.v445b_ai_failed_reason_cancelled
    else -> R.string.ai_failed_reason_unknown
}

/** Saaf wajah + dobara try (v3.82): never silent zero. */
@Composable
fun AiStatusReasonRetry() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember {
        mutableStateOf(
            AiSongsStore(context).load().lastStatus,
        )
    }
    var trying by remember { mutableStateOf(false) }
    if (status.isNotBlank()) {
        LiveStatusText(
            text = stringResource(
                R.string.ai_status_reason,
                stringResource(aiReasonRes(status)),
            ),
        )
    }
    OutlinedButton(
        onClick = {
            val app = context.applicationContext as? MusicApp
            if (app != null && !trying) {
                trying = true
                scope.launch {
                    try {
                        status = try {
                            AiDailySongsManager.runIfDue(
                                app, force = true,
                            )
                        } catch (e: CancellationException) {
                            // Not a failed try (v4.41).
                            throw e
                        } catch (_: Exception) {
                            "search_failed"
                        }
                    } finally {
                        trying = false
                    }
                }
            }
        },
        enabled = !trying,
        modifier = Modifier.heightIn(min = 48.dp),
    ) {
        Text(
            stringResource(
                if (trying) {
                    R.string.ai_reason_trying
                } else {
                    R.string.ai_retry_now
                },
            ),
        )
    }
}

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
    // Privacy / auto-network switches (v3.71 core 10): keys
    // and defaults live in AiPrivacySettings; manual taps are
    // never blocked, only automatic fetches are.
    var podcastAuto by remember {
        mutableStateOf(AiPrivacySettings.podcastAiAutoNetwork(context))
    }
    var indexAuto by remember {
        mutableStateOf(AiPrivacySettings.aiIndexAutoNetwork(context))
    }
    var autoWifiOnly by remember {
        mutableStateOf(AiPrivacySettings.autoNetworkWifiOnly(context))
    }
    val todayCount = remember(dailyEnabled) {
        AiSongsPolicy.dailyCountToday(
            AiSongsStore(context).load().entries,
            PodcastAiPolicy.today(),
        )
    }
    // Key result pop-up (v3.93, Chief order): Save/Test
    // outcome is a clear dialog, not only a small line.
    // The pop-up never shows the key itself.
    var keyPopup by remember {
        mutableStateOf<Pair<Boolean, Int>?>(null)
    }
    var confirmReset by remember { mutableStateOf(false) }
    var confirmDeleteKey by remember { mutableStateOf(false) }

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
                    when {
                        !hasKey -> R.string.ai_key_not_saved
                        keyStore.keyState() ==
                            GeminiKeyStore.KeyState.UNREADABLE ->
                            R.string.ai_key_unreadable
                        else -> R.string.ai_key_saved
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
                // v3.98: autocorrect/capitalize must never
                // silently change a pasted key.
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                    keyboardType = androidx.compose.ui.text.input.KeyboardType.Password,
                    autoCorrectEnabled = false,
                    capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.None,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Button(
                    onClick = {
                        if (keyStore.save(keyText)) {
                            // v4.31: new key, fresh quota
                            // window — old 429 backoff ends.
                            GeminiPodcastClient
                                .clearRateLimit()
                            // v4.48 Core 2: a saved key
                            // rechecks auto classify +
                            // daily pick at once; gates
                            // decide exactly as before.
                            PodcastAutoRecheckBus.request()
                            hasKey = true
                            keyText = ""
                            statusRes = R.string.ai_key_saved
                            keyPopup = true to
                                R.string.ai_key_saved_success
                        } else {
                            statusRes =
                                R.string.ai_key_save_failed
                            keyPopup = false to
                                R.string.ai_key_save_failed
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
                            val res = when (result) {
                                GeminiKeyStatus.OK ->
                                    R.string.ai_key_ok
                                GeminiKeyStatus.INVALID ->
                                    R.string.ai_key_invalid
                                // Permission refused
                                // (v4.50 Enh 3): its own
                                // truth, not invalid key.
                                GeminiKeyStatus
                                    .PERMISSION_DENIED ->
                                    R.string
                                        .v450b_ai_key_permission_denied
                                GeminiKeyStatus.RATE_LIMITED ->
                                    R.string.ai_key_rate
                                // Backoff (v4.37): Test made
                                // no network call; say so.
                                GeminiKeyStatus.BACKOFF ->
                                    R.string.ai_key_backoff
                                GeminiKeyStatus.NETWORK ->
                                    R.string.ai_key_network
                                GeminiKeyStatus.UNKNOWN ->
                                    R.string
                                        .v450b_ai_key_unknown
                            }
                            statusRes = res
                            keyPopup =
                                (result ==
                                    GeminiKeyStatus.OK) to res
                        }
                    },
                    enabled = !testing &&
                        (keyText.isNotBlank() || hasKey),
                ) {
                    Text(stringResource(R.string.ai_key_test))
                }
                if (hasKey) {
                    OutlinedButton(
                        onClick = { confirmDeleteKey = true },
                        enabled = !testing,
                    ) {
                        Text(stringResource(R.string.ai_key_delete))
                    }
                }
            }
            keyPopup?.let { (success, res) ->
                androidx.compose.material3.AlertDialog(
                    onDismissRequest = { keyPopup = null },
                    title = {
                        Text(
                            stringResource(
                                if (success) {
                                    R.string.ai_key_popup_ok_title
                                } else {
                                    R.string.ai_key_popup_fail_title
                                },
                            ),
                        )
                    },
                    text = { Text(stringResource(res)) },
                    confirmButton = {
                        Button(
                            onClick = { keyPopup = null },
                        ) {
                            Text(
                                stringResource(
                                    R.string.update_ok,
                                ),
                            )
                        }
                    },
                )
            }
            // v4.31: honest paused label while the 429
            // backoff window runs (about N minutes).
            // v4.38: the label ticks on an open screen —
            // recomputed every 20s until the window ends,
            // then the line disappears by itself instead
            // of going stale. No network call is made.
            val backoffUntilMs = GeminiPodcastClient
                .rateLimitedUntilMs()
            var backoffNowMs by remember(backoffUntilMs) {
                mutableStateOf(System.currentTimeMillis())
            }
            LaunchedEffect(backoffUntilMs) {
                while (backoffUntilMs >
                    System.currentTimeMillis()
                ) {
                    kotlinx.coroutines.delay(20_000L)
                    backoffNowMs = System.currentTimeMillis()
                }
                backoffNowMs = System.currentTimeMillis()
            }
            val backoffMinutes = GeminiGeneratePolicy
                .backoffMinutesLeft(
                    backoffUntilMs, backoffNowMs,
                )
            if (backoffMinutes > 0L) {
                Text(
                    text = stringResource(
                        R.string.ai_rate_paused,
                        backoffMinutes,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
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
                    AiDailySongsWork.sync(context, updateExisting = true)
                    if (!it) {
                        // AI off (v4.43): cancel queued/
                        // waiting/held AI jobs exactly;
                        // manual copies and the running
                        // download stay untouched.
                        (context.applicationContext
                            as? MusicApp)?.downloadEngine
                            ?.cancelAiQueued(null)
                    }
                },
            )
            AiSwitchRow(
                title = stringResource(R.string.ai_daily_wifi),
                description = stringResource(R.string.ai_daily_wifi_desc),
                checked = wifiOnly,
                onCheckedChange = {
                    wifiOnly = it
                    settings.aiDailyWifiOnly = it
                    AiDailySongsWork.sync(context, updateExisting = true)
                    if (it) {
                        // Wi-Fi-only on (v4.43): tighten
                        // live AI jobs retroactively;
                        // manual copies and explicit
                        // grants stay untouched.
                        (context.applicationContext
                            as? MusicApp)?.downloadEngine
                            ?.tightenAiWifiOnly()
                    }
                },
            )
            AiSwitchRow(
                title = stringResource(R.string.ai_podcast_auto_title),
                description = stringResource(
                    R.string.ai_podcast_auto_desc,
                ),
                checked = podcastAuto,
                onCheckedChange = {
                    podcastAuto = it
                    AiPrivacySettings.setPodcastAiAutoNetwork(
                        context, it,
                    )
                    // Switch on (v4.48 Core 2): look
                    // again now instead of waiting for
                    // the next screen open.
                    if (it) PodcastAutoRecheckBus.request()
                },
            )
            AiSwitchRow(
                title = stringResource(R.string.ai_index_auto_title),
                description = stringResource(
                    R.string.ai_index_auto_desc,
                ),
                checked = indexAuto,
                onCheckedChange = {
                    indexAuto = it
                    AiPrivacySettings.setAiIndexAutoNetwork(
                        context, it,
                    )
                },
            )
            AiSwitchRow(
                title = stringResource(R.string.ai_auto_wifi_title),
                description = stringResource(
                    R.string.ai_auto_wifi_desc,
                ),
                checked = autoWifiOnly,
                onCheckedChange = {
                    autoWifiOnly = it
                    AiPrivacySettings.setAutoNetworkWifiOnly(
                        context, it,
                    )
                    // Gate loosened (v4.48 Core 2).
                    if (!it) PodcastAutoRecheckBus.request()
                },
            )
            Text(
                text = stringResource(R.string.ai_privacy_title),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(R.string.ai_privacy_truth),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(
                    R.string.ai_daily_status, todayCount,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            AiStatusReasonRetry()
            Text(
                text = stringResource(R.string.ai_backup_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(
                onClick = { confirmReset = true },
            ) {
                Text(stringResource(R.string.ai_reset_learning))
            }
            if (confirmDeleteKey) {
                androidx.compose.material3.AlertDialog(
                    onDismissRequest = { confirmDeleteKey = false },
                    title = {
                        Text(
                            stringResource(
                                R.string.ai_key_delete_confirm_title,
                            ),
                        )
                    },
                    text = {
                        Text(
                            stringResource(
                                R.string.ai_key_delete_confirm_desc,
                            ),
                        )
                    },
                    confirmButton = {
                        Button(
                            onClick = {
                                // Delete truth (v3.94): only a
                                // verified delete says deleted.
                                if (keyStore.delete()) {
                                    GeminiPodcastClient
                                        .clearRateLimit()
                                    hasKey = false
                                    keyText = ""
                                    statusRes =
                                        R.string.ai_key_deleted
                                    keyPopup = true to
                                        R.string.ai_key_deleted
                                } else {
                                    hasKey = keyStore.hasKey()
                                    statusRes =
                                        R.string.ai_key_delete_failed
                                    keyPopup = false to
                                        R.string.ai_key_delete_failed
                                }
                                confirmDeleteKey = false
                            },
                        ) {
                            Text(
                                stringResource(R.string.ai_confirm_yes),
                            )
                        }
                    },
                    dismissButton = {
                        OutlinedButton(
                            onClick = { confirmDeleteKey = false },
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
            if (confirmReset) {
                androidx.compose.material3.AlertDialog(
                    onDismissRequest = { confirmReset = false },
                    title = {
                        Text(
                            stringResource(
                                R.string.ai_reset_confirm_title,
                            ),
                        )
                    },
                    text = {
                        Text(
                            stringResource(
                                R.string.ai_reset_confirm_desc,
                            ),
                        )
                    },
                    confirmButton = {
                        Button(
                            onClick = {
                                // v4.28: success only when
                                // every store verified.
                                val resetOk =
                                    PodcastAiStore(context)
                                        .reset() &&
                                        AiSongsStore(context)
                                            .resetLearning() &&
                                        AiRecordStore(context)
                                            .reset() &&
                                        AiIndexStore(context)
                                            .resetDeleted().ok &&
                                        // v4.55: the per-song
                                        // listening ledger is
                                        // taste/history too —
                                        // learning reset forgets
                                        // it with the rest. Goal
                                        // seconds and the library
                                        // are not touched.
                                        ListeningLedgerStore(
                                            context,
                                        ).clear()
                                statusRes = if (resetOk) {
                                    R.string.ai_reset_done
                                } else {
                                    R.string.ai_reset_failed
                                }
                                confirmReset = false
                            },
                        ) {
                            Text(
                                stringResource(R.string.ai_confirm_yes),
                            )
                        }
                    },
                    dismissButton = {
                        OutlinedButton(
                            onClick = { confirmReset = false },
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
        }
    }
}

/** Localized section name (v3.83); enum label is English-only. */
@Composable
fun localizedCategoryLabel(
    category: com.offerpk.musicdownloader.data.ContentCategory,
): String = stringResource(
    when (category) {
        com.offerpk.musicdownloader.data.ContentCategory.SONGS ->
            R.string.auto_section_songs
        com.offerpk.musicdownloader.data.ContentCategory.NAAT ->
            R.string.auto_section_naat
        com.offerpk.musicdownloader.data.ContentCategory.QAWWALI ->
            R.string.auto_section_qawwali
    },
)

@Composable
private fun AiSwitchRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .semantics(mergeDescendants = true) {},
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
        Switch(checked = checked, onCheckedChange = null)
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
    /**
     * Downloaded-episode truth + play route (v4.49
     * Core 4): the offline fallback pool is only
     * episodes this says are really downloaded, and
     * Listen on such a pick plays the downloaded
     * file through the episode path. Defaults fail
     * closed: no downloaded claim, no offline pick.
     */
    isDownloadedPlayable: (PodcastEpisode) -> Boolean =
        { false },
    onListenDownloaded: (PodcastEpisode) -> Unit = {},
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
    // Auto fetch held back by the privacy switches / Wi-Fi
    // gate: said plainly, with Try again as the manual door.
    var autoBlocked by remember { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }
    // v4.27: search failure is not "no candidates".
    var searchFailed by remember { mutableStateOf(false) }
    // v4.49 Core 3: last failed pick attempt, so an
    // automatic recheck rests instead of re-running
    // Gemini + searches behind every network ring.
    // The user's own tap always bypasses the rest.
    var lastPickFailureAtMs by remember {
        mutableStateOf(0L)
    }

    suspend fun generate() {
        if (loading) return
        loading = true
        failed = false
        searchFailed = false
        try {
            val today = PodcastAiPolicy.today()
            // Fail-closed (v4.43): unreadable feedback
            // history is not empty history — generating
            // over it could re-offer a skipped pick and
            // the save would erase the record.
            var state = store.loadChecked() ?: run {
                saveFailed = true
                failed = true
                recommendation = null
                return
            }
            if (PodcastAiPolicy.isForToday(state.today, today)) {
                recommendation = state.today
                return
            }
            // Skip-cap gate (v3.75): refresh cannot mint a
            // fresh pick past the daily cap.
            if (!PodcastAiPolicy.generationAllowed(
                    state.skipsDay, state.skipsToday, today,
                    hasTodayPick = false,
                )
            ) {
                failed = true
                recommendation = null
                return
            }
            // v4.48 Core 3: profile from really-played
            // accrued listening + category interest,
            // both phone-only. Buffered accrual flushes
            // first so the pick sees the latest minute
            // too. Weights rank locally; they never
            // enter the Gemini summary/prompt.
            val interestStore =
                PodcastInterestLedgerStore(context)
            runCatching { interestStore.flushPending() }
            val accruedById = runCatching {
                interestStore.accruedEffectiveMsIfPresent()
            }.getOrNull()
            val interestWeights = runCatching {
                interestStore.weightsIfPresent(
                    episodes,
                    System.currentTimeMillis(),
                )
            }.getOrNull().orEmpty()
            val history = episodes.map {
                PodcastHistoryItem(
                    id = it.id,
                    title = it.title,
                    channel = it.show,
                    durationMs = it.durationMs,
                    positionMs = it.positionMs,
                    played = it.played,
                    // Ledger present + no row = zero
                    // accrued: seek/mark-played weigh
                    // nothing. No ledger yet = legacy.
                    accruedMs = accruedById?.let { map ->
                        map[it.id] ?: 0L
                    },
                    category = PodcastCategoryPlanner
                        .displayCategory(it),
                )
            }
            val profile = PodcastAiPolicy.buildProfile(
                history,
                subscriptions.map { it.title },
                state.feedback,
                categoryInterestWeights = interestWeights,
            )
            // Seen/feedback excluded (v3.75); history itself
            // is the offline candidate pool, never excluded
            // wholesale — that made fallback unreachable.
            val excluded = PodcastAiPolicy.seenIds(
                state.feedback, state.seenIds,
            )
            // v4.39: AI prompt/reason follow the app
            // language the user chose, not the phone.
            val urdu = EffectiveAppLanguage.isUrdu(context)
            val app = context.applicationContext as? MusicApp
            // v4.18: podcast prompt carries podcast profile
            // only; AI-song counts are cross-taste noise here.
            val geminiPlan = GeminiKeyStore(context).read()?.let { key ->
                GeminiPodcastClient.plan(key, profile, urdu)
            }
            val query = geminiPlan?.query
                ?: PodcastAiPolicy.localQuery(profile)
            // v4.27: bounded variant queries; a failed
            // search is remembered separately from an
            // empty result, and the next wording is tried
            // before the offline fallback.
            var best: com.offerpk.musicdownloader.search
                .SearchResult? = null
            var anySearchFailed = false
            var anySearchSucceeded = false
            if (engineReady && app != null) {
                for (variant in PodcastAiPolicy
                    .variantQueries(query, profile)) {
                    val result = app.searchEngine.search(
                        variant, maxResults = 20,
                    )
                    if (result.isFailure) {
                        anySearchFailed = true
                        continue
                    }
                    anySearchSucceeded = true
                    best = PodcastAiPolicy.rankCandidates(
                        result.getOrDefault(emptyList()),
                        profile, excluded,
                    ).firstOrNull()
                    if (best != null) break
                }
            }
            searchFailed = anySearchFailed &&
                !anySearchSucceeded
            val pick = if (best != null) {
                PodcastRecommendation(
                    videoId = best.videoId,
                    title = best.title,
                    channel = best.artist,
                    durationSec = best.durationSec,
                    thumbnailUrl = best.thumbnailUrl,
                    reason = geminiPlan?.reason?.takeIf {
                        it.isNotBlank()
                    } ?: PodcastAiPolicy.localReason(
                        profile, urdu,
                    ),
                    fromGemini = geminiPlan != null,
                    day = today,
                )
            } else {
                // Offline fallback (v3.75; v4.49 Core 4
                // sach): ranked unplayed episode REALLY
                // downloaded on the phone — DOWNLOADED
                // status, safe file name, file present.
                // The whole history used to be the pool,
                // so a merely listed episode could pick
                // as "offline" and Listen then streamed
                // it. Now the pool is downloaded-only;
                // none downloaded means no pick (null),
                // never a false offline claim.
                val downloadedIds = episodes
                    .filter { isDownloadedPlayable(it) }
                    .map { it.id }
                    .toSet()
                PodcastAiPolicy.offlineFallback(
                    history.filter {
                        it.id in downloadedIds
                    },
                    profile, excluded,
                )?.let { item ->
                    val episode = episodes.firstOrNull {
                        it.id == item.id &&
                            isDownloadedPlayable(it)
                    } ?: return@let null
                    PodcastRecommendation(
                        videoId = episode.id,
                        title = episode.title,
                        channel = episode.show,
                        durationSec = episode.durationMs / 1000L,
                        thumbnailUrl = null,
                        reason = PodcastAiPolicy.localReason(
                            profile, urdu,
                        ),
                        fromGemini = false,
                        day = today,
                        offlineDownloaded = true,
                    )
                }
            }
            if (pick == null) {
                failed = true
                recommendation = null
            } else {
                // v4.28: merge into FRESH state — a reset,
                // skip or feedback during the long search
                // must not be overwritten by the snapshot.
                val fresh = store.loadChecked() ?: run {
                    saveFailed = true
                    failed = true
                    recommendation = null
                    return
                }
                val freshExcluded = PodcastAiPolicy.seenIds(
                    fresh.feedback, fresh.seenIds,
                )
                if (pick.videoId in freshExcluded &&
                    fresh.today?.videoId != pick.videoId
                ) {
                    failed = true
                    recommendation = fresh.today
                } else {
                    val merged = fresh.copy(
                        today = pick,
                        seenIds = PodcastAiPolicy.appendSeen(
                            fresh.seenIds, pick.videoId,
                        ),
                    )
                    saveFailed = !store.save(merged).ok
                    // Save failed: pick is shown for this
                    // session only, never claimed durable;
                    // saveFailed banner + retry stays.
                    recommendation = pick
                }
            }
        } finally {
            // v4.49 Core 3: a failed attempt starts
            // the automatic-recheck rest; a pick that
            // landed clears it. Manual taps bypass
            // the rest either way.
            if (failed && recommendation == null) {
                lastPickFailureAtMs =
                    System.currentTimeMillis()
            } else if (recommendation != null) {
                lastPickFailureAtMs = 0L
            }
            loading = false
        }
    }

    LaunchedEffect(engineReady) {
        if (!started) {
            started = true
            // Today's saved pick needs no network and always
            // shows. A fresh pick is automatic network use, so
            // the privacy switch + Wi-Fi gate decide (v3.71).
            val saved = store.load().today
            if (saved != null &&
                PodcastAiPolicy.isForToday(
                    saved, PodcastAiPolicy.today(),
                )
            ) {
                recommendation = saved
            } else if (AiPrivacySettings
                    .mayAutoFetchPodcastAi(context)
            ) {
                generate()
            } else {
                autoBlocked = true
            }
        } else if (engineReady && recommendation == null && failed &&
            AiPrivacySettings.mayAutoFetchPodcastAi(context) &&
            // v4.49 Core 3: engine-ready flip is an
            // automatic recheck, so it rests after a
            // failure like every other ring.
            PodcastAiPolicy.dailyPickAutoRecheckAllowed(
                lastPickFailureAtMs,
                System.currentTimeMillis(),
                manual = false,
            )
        ) {
            generate()
        }
    }

    // v4.48 Core 2 daily-pick recheck: key saved /
    // auto switch on / Wi-Fi gate loosened (settings
    // bell) or Wi-Fi coming back re-runs the same
    // gate check, so a blocked or failed pick does
    // not wait for the next screen open. A pick that
    // already exists for today is never regenerated,
    // and mayAutoFetchPodcastAi decides exactly as
    // before — a ring bypasses no gate.
    val recheckState = rememberUpdatedState(
        Triple(recommendation, autoBlocked, failed),
    )
    val recheckLoading = rememberUpdatedState(loading)
    // Fresh episodes/subscriptions on every recheck,
    // never the first composition's snapshot.
    val currentGenerate = rememberUpdatedState {
        scope.launch { generate() }
    }
    fun recheckDailyPick() {
        val (pick, blocked, hasFailed) = recheckState.value
        if (pick != null || recheckLoading.value) return
        if (!blocked && !hasFailed) return
        if (!AiPrivacySettings
                .mayAutoFetchPodcastAi(context)
        ) {
            return
        }
        // v4.49 Core 3: after a failure, automatic
        // rings rest for the cooldown instead of
        // re-spending Gemini/search on every network
        // callback. A merely gate-blocked pick (never
        // attempted, no failure) still rechecks the
        // moment the gate opens. The manual refresh
        // tap below never passes through here, so it
        // always bypasses the rest.
        if (hasFailed &&
            !PodcastAiPolicy.dailyPickAutoRecheckAllowed(
                lastPickFailureAtMs,
                System.currentTimeMillis(),
                manual = false,
            )
        ) {
            return
        }
        autoBlocked = false
        currentGenerate.value()
    }
    LaunchedEffect(Unit) {
        var first = true
        PodcastAutoRecheckBus.requests.collect {
            if (first) {
                first = false
            } else {
                recheckDailyPick()
            }
        }
    }
    DisposableEffect(context) {
        val manager = context.getSystemService(
            android.net.ConnectivityManager::class.java,
        )
        var lastRecheckAtMs = 0L
        val callback = object :
            android.net.ConnectivityManager
                .NetworkCallback() {
            override fun onAvailable(
                network: android.net.Network,
            ) {
                maybeRecheck()
            }

            override fun onCapabilitiesChanged(
                network: android.net.Network,
                capabilities:
                android.net.NetworkCapabilities,
            ) {
                maybeRecheck()
            }

            private fun maybeRecheck() {
                val now = System.currentTimeMillis()
                if (now - lastRecheckAtMs < 3_000L) return
                lastRecheckAtMs = now
                scope.launch { recheckDailyPick() }
            }
        }
        runCatching {
            manager?.registerDefaultNetworkCallback(callback)
        }
        onDispose {
            runCatching {
                manager?.unregisterNetworkCallback(callback)
            }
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
                // Label only, not a dead button (v3.83).
                Text(
                    text = stringResource(R.string.ai_badge),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier
                        .background(
                            MaterialTheme.colorScheme
                                .secondaryContainer,
                            RoundedCornerShape(50),
                        )
                        .padding(
                            horizontal = 10.dp, vertical = 4.dp,
                        ),
                )
            }
            Text(
                text = stringResource(R.string.pc_ai_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (saveFailed) {
                Text(
                    text = stringResource(
                        R.string.pc_ai_save_failed,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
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
                                val state = store.loadChecked()
                                // v4.43: unreadable record
                                // refuses the feedback write;
                                // Listen itself still plays.
                                saveFailed = state == null ||
                                    !store.save(
                                    state!!.copy(
                                        feedback = PodcastAiPolicy.feedbackWith(
                                            state.feedback,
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
                                    ),
                                ).ok
                                // v4.49 Core 4: an offline
                                // downloaded pick Listen
                                // plays the downloaded file
                                // through the episode path
                                // (resume point included),
                                // never a stream. If the
                                // file is gone by tap time,
                                // the stream door is the
                                // honest fallback.
                                val downloadedEpisode =
                                    if (pick.offlineDownloaded) {
                                        episodes.firstOrNull {
                                            it.id == pick.videoId &&
                                                isDownloadedPlayable(
                                                    it,
                                                )
                                        }
                                    } else {
                                        null
                                    }
                                if (downloadedEpisode != null) {
                                    onListenDownloaded(
                                        downloadedEpisode,
                                    )
                                } else {
                                    onListen(pick.watchUrl)
                                }
                            },
                        ) {
                            Text(stringResource(R.string.pc_ai_listen))
                        }
                        OutlinedButton(
                            modifier = Modifier.weight(1f)
                                .height(56.dp),
                            onClick = {
                                val today = PodcastAiPolicy.today()
                                var state = store.loadChecked()
                                    ?: run {
                                        saveFailed = true
                                        return@OutlinedButton
                                    }
                                val decision =
                                    PodcastAiPolicy.skipDecision(
                                        state.skipsDay,
                                        state.skipsToday,
                                        today,
                                    )
                                val skips = decision.skipsToday
                                state = state.copy(
                                    feedback = PodcastAiPolicy
                                        .feedbackWith(
                                            state.feedback,
                                            PodcastFeedback(
                                            id = pick.videoId,
                                            title = pick.title,
                                            channel = pick.channel,
                                            action =
                                            PodcastFeedbackAction.SKIP,
                                            atMs =
                                            System.currentTimeMillis(),
                                            ),
                                        ),
                                    today = null,
                                    skipsDay = today,
                                    skipsToday = skips,
                                )
                                if (!store.save(state).ok) {
                                    // v4.13: never claim Skip
                                    // worked or regenerate the
                                    // same pick from stale state.
                                    saveFailed = true
                                    return@OutlinedButton
                                }
                                saveFailed = false
                                recommendation = null
                                if (decision.mayReplace) {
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
                        text = stringResource(
                            when {
                                autoBlocked ->
                                    R.string.pc_ai_auto_off
                                searchFailed ->
                                    R.string.pc_ai_search_failed
                                else -> R.string.pc_ai_none
                            },
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    OutlinedButton(
                        onClick = {
                            // The user's own tap: never gated.
                            autoBlocked = false
                            scope.launch { generate() }
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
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
    /** Exact-order AI queue (arc / rotated arc), v3.69. */
    onPlayQueue: (List<Song>) -> Unit,
    onToggleFavourite: (Song) -> Unit = {},
    onDelete: (Song) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableStateOf(0) }
    var moreBusy by remember { mutableStateOf(false) }
    // Truthful waiting state (v4.41): queued behind a
    // running batch is not "finding" yet.
    var morePhase by remember {
        mutableStateOf<AiBatchPhase?>(null)
    }
    var moreStatus by remember { mutableStateOf<String?>(null) }
    var indexEntries by remember {
        mutableStateOf(AiIndexStore(context).cached())
    }
    var indexDeleted by remember {
        mutableStateOf(AiIndexStore(context).deletedKeys())
    }
    // Index refresh is automatic network use: the privacy
    // switch + Wi-Fi gate decide (v3.71 core 10). The saved
    // list always shows; Refresh index is the manual door.
    var indexAutoBlocked by remember(section) {
        mutableStateOf(
            !AiPrivacySettings.mayAutoFetchAiIndex(context),
        )
    }
    LaunchedEffect(section) {
        if (AiPrivacySettings.mayAutoFetchAiIndex(context)) {
            indexAutoBlocked = false
            indexEntries = AiIndexStore(context).fetchOrCache()
        } else {
            indexAutoBlocked = true
            indexEntries = AiIndexStore(context).cached()
        }
    }
    val entries = remember(songs, section, refresh) {
        AiSongsStore(context).load().entries
            .filter {
                it.category == section &&
                    it.status != AiSongStatus.REMOVED &&
                    it.status != AiSongStatus.FAILED
            }
            .sortedByDescending { it.addedAtMs }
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
    // (videoId, category) lookup (v3.70 Boundary): the
    // same videoId in another section is a different song
    // and must never stand in for this section's row.
    val rowByKey = remember(recordRows) {
        recordRows.associateBy {
            it.entry.videoId to it.entry.category
        }
    }
    val songByKey = remember(songs) {
        songs.associateBy { it.videoId to it.category }
    }
    // Arc pool is the WHOLE section (v3.70), newest first,
    // not only the newest-20 display page: when the newest
    // twenty are queued/missing, older playable AI songs
    // still make the arc.
    val playable = remember(allEntries, songByKey, section) {
        allEntries
            .filter {
                it.status != AiSongStatus.REMOVED &&
                    it.status != AiSongStatus.FAILED
            }
            .sortedByDescending { it.addedAtMs }
            .mapNotNull {
                songByKey[it.videoId to section.name]
            }
    }
    // Gemini ideas (v3.68): review rows, arc order, source
    // audit, stale cleanup — all phone-only state.
    val ideasState = remember(songs, section, refresh) {
        AiGeminiIdeasStore(context).load()
    }
    val reviewItems = com.offerpk.musicdownloader.ai
        .aiReviewSorted(
            ideasState.review.filter {
                it.wantedCategory == section
            },
        )
    val arc = remember(playable, section) {
        AiGeminiIdeasPolicy.arcOrder(
            playable, section,
        ) { song -> java.io.File(song.filePath).isFile }
    }
    val arcSongs = arc.map { it.first }
    // Every muted source stays reachable for unmute
    // (v3.70), plus the best of the rest.
    val sourceScores = remember(recordRows, ideasState) {
        AiGeminiIdeasPolicy.visibleSourceScores(
            AiGeminiIdeasPolicy.sourceScores(
                recordRows, ideasState.muted,
            ),
        )
    }
    val staleRows = remember(recordRows) {
        AiGeminiIdeasPolicy.staleAiSongs(recordRows)
    }
    var cleanupConfirm by remember { mutableStateOf(false) }
    var gateStatusRes by remember { mutableStateOf<Int?>(null) }
    // FAILED retry (v4.36): one in-flight retry per row,
    // honest status after the gate + queue outcome.
    var failedBusy by remember {
        mutableStateOf<Set<String>>(emptySet())
    }
    var failedStatusRes by remember(section) {
        mutableStateOf<Int?>(null)
    }
    // FAILED show-more paging (v4.37): 20 at a time,
    // reset per section; every row stays reachable.
    var failedPages by remember(section) {
        mutableStateOf(1)
    }
    // Review double-tap guard (v3.83): one in-flight decision
    // per row, so Songs+Naat cannot both be tapped.
    var reviewBusy by remember {
        mutableStateOf<Set<String>>(emptySet())
    }
    var tombstoneClearConfirm by remember { mutableStateOf(false) }
    // Single unblock (v4.34): the exact row tapped, one
    // in-flight write at a time, and an honest status —
    // success only after the multi-store WriteResult.
    var tombstoneUnblockItem by remember(section) {
        mutableStateOf<AiTombstone?>(null)
    }
    var tombstoneBusy by remember { mutableStateOf(false) }
    var tombstoneStatusRes by remember(section) {
        mutableStateOf<Int?>(null)
    }
    var tombstoneErrorRes by remember(section) {
        mutableStateOf<Int?>(null)
    }
    var indexDeleteItem by remember {
        mutableStateOf<AiIndexEntry?>(null)
    }
    // Collapsed summary first (v3.71 core 9): Library songs
    // stay first; expanding shows one page, Show more all.
    var expanded by remember(section) { mutableStateOf(false) }
    var showAllEntries by remember(section) {
        mutableStateOf(false)
    }
    var showAllIndex by remember(section) { mutableStateOf(false) }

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
                // Label only, not a dead button (v3.83).
                Text(
                    text = stringResource(R.string.ai_badge),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier
                        .background(
                            MaterialTheme.colorScheme
                                .secondaryContainer,
                            RoundedCornerShape(50),
                        )
                        .padding(
                            horizontal = 10.dp, vertical = 4.dp,
                        ),
                )
            }
            Text(
                text = stringResource(
                    R.string.ai_downloads_summary,
                    entries.size, totals.inLibrary, totals.liked,
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
            if (reviewItems.isNotEmpty()) {
                Text(
                    text = stringResource(
                        R.string.ai_downloads_review_waiting,
                        reviewItems.size,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            OutlinedButton(
                onClick = { expanded = !expanded },
                modifier = Modifier.fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text(
                    stringResource(
                        if (expanded) {
                            R.string.ai_downloads_collapse
                        } else {
                            R.string.ai_downloads_expand
                        },
                    ),
                )
            }
            if (expanded) {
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
                        val reviewMeta = listOf(
                            item.artist,
                            item.durationSec.takeIf { it > 0 }
                                ?.let {
                                    "%d:%02d".format(
                                        it / 60, it % 60,
                                    )
                                },
                            item.sourceQuery.takeIf {
                                it.isNotBlank()
                            },
                        ).filterNotNull()
                            .filter { it.isNotBlank() }
                            .joinToString(" • ")
                        if (reviewMeta.isNotBlank()) {
                            Text(
                                text = reviewMeta,
                                style = MaterialTheme.typography
                                    .bodySmall,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        // Asal pill (v3.84): detected section
                        // or unclear, plus source when known.
                        // No invented confidence number.
                        FlowRow(
                            horizontalArrangement =
                            Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = if (item.unknownCategory) {
                                    stringResource(
                                        R.string
                                            .ai_review_unknown_pill,
                                    )
                                } else {
                                    stringResource(
                                        R.string
                                            .ai_review_detected_pill,
                                        localizedCategoryLabel(
                                            item.detectedCategory,
                                        ),
                                    )
                                },
                                style = MaterialTheme.typography
                                    .labelMedium,
                                modifier = Modifier
                                    .background(
                                        MaterialTheme.colorScheme
                                            .secondaryContainer,
                                        RoundedCornerShape(50),
                                    )
                                    .padding(
                                        horizontal = 10.dp,
                                        vertical = 4.dp,
                                    )
                                    .semantics {
                                        liveRegion =
                                            LiveRegionMode.Polite
                                    },
                            )
                            if (item.deferredAtMs > 0L) {
                                Text(
                                    text = stringResource(
                                        R.string.ai_review_defer,
                                    ),
                                    style = MaterialTheme
                                        .typography.labelMedium,
                                    modifier = Modifier
                                        .background(
                                            MaterialTheme
                                                .colorScheme
                                                .surfaceVariant,
                                            RoundedCornerShape(50),
                                        )
                                        .padding(
                                            horizontal = 10.dp,
                                            vertical = 4.dp,
                                        ),
                                )
                            }
                        }
                        Text(
                            text = if (item.unknownCategory) {
                                stringResource(
                                    R.string.ai_review_unknown,
                                    localizedCategoryLabel(
                                        item.wantedCategory,
                                    ),
                                )
                            } else {
                                stringResource(
                                    R.string.ai_review_row,
                                    localizedCategoryLabel(
                                        item.detectedCategory,
                                    ),
                                    localizedCategoryLabel(
                                        item.wantedCategory,
                                    ),
                                )
                            },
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
                            val reviewKey = item.videoId + "|" +
                                item.wantedCategory.name
                            ContentCategory.entries.forEach { cat ->
                                OutlinedButton(
                                    enabled = reviewKey !in
                                        reviewBusy,
                                    modifier = Modifier
                                        .heightIn(min = 48.dp),
                                    onClick = {
                                        if (reviewKey in reviewBusy) {
                                            return@OutlinedButton
                                        }
                                        reviewBusy = reviewBusy +
                                            reviewKey
                                        scope.launch {
                                          try {
                                            val app = context
                                                .applicationContext
                                                as? MusicApp
                                                ?: return@launch
                                            // Common gate (v3.69):
                                            // tombstone/mute in the
                                            // chosen category block
                                            // even a manual pick.
                                            val ideas =
                                                AiGeminiIdeasStore(
                                                    context,
                                                ).load()
                                            val block =
                                                AiGeminiIdeasPolicy
                                                    .gateBlock(
                                                        item.title,
                                                        item.artist,
                                                        item.durationSec,
                                                        cat,
                                                        ideas.tombstones,
                                                        AiGeminiIdeasPolicy
                                                            .activeMutedKeys(
                                                                ideas.muted,
                                                            ),
                                                        userChoseCategory =
                                                        true,
                                                    )
                                            if (block != null) {
                                                gateStatusRes =
                                                    R.string
                                                        .ai_gate_blocked
                                                return@launch
                                            }
                                            val store =
                                                AiSongsStore(context)
                                            val entrySaved = store.upsert(
                                                AiSongEntry(
                                                    videoId =
                                                    item.videoId,
                                                    title = item.title,
                                                    artist = item.artist,
                                                    category = cat,
                                                    day = PodcastAiPolicy
                                                        .today(),
                                                    attempts = 1,
                                                    sourceQuery =
                                                    item.sourceQuery,
                                                    durationSec =
                                                    item.durationSec,
                                                    origin = AiSongEntry
                                                        .ORIGIN_REVIEW,
                                                ),
                                            )
                                            // v4.20: entry save fail = no download;
                                            // untagged AI song could return after delete.
                                            if (!AiSongsPolicy.canQueueAfterEntrySave(
                                                    entrySaved.ok,
                                                )
                                            ) {
                                                gateStatusRes =
                                                    R.string.ai_remove_save_failed
                                                return@launch
                                            }
                                            val outcome = app
                                                .downloadEngine
                                                .download(
                                                    "https://www.youtube.com/watch?v=${item.videoId}",
                                                    category = cat,
                                                    wifiOnly = app.settings
                                                        .aiDailyWifiOnly,
                                                    aiOrigin =
                                                    AiJobOrigin.of(
                                                        item.videoId,
                                                        cat,
                                                    ),
                                                )
                                            // Outcome truth
                                            // (v3.83): only a queued
                                            // or gate-waiting
                                            // download removes the
                                            // row. Already/checking/
                                            // not-added keep it with
                                            // a truthful status.
                                            when (
                                                AiSongsPolicy
                                                    .queueTruth(outcome)
                                            ) {
                                                AiSongsPolicy
                                                    .QueueTruth.QUEUED,
                                                AiSongsPolicy
                                                    .QueueTruth.WAITING,
                                                -> {
                                                    AiGeminiIdeasStore(
                                                        context,
                                                    ).removeReview(
                                                        item.videoId,
                                                        item
                                                            .wantedCategory,
                                                    )
                                                    gateStatusRes = null
                                                }
                                                AiSongsPolicy
                                                    .QueueTruth.ALREADY,
                                                -> gateStatusRes =
                                                    R.string
                                                        .ai_review_already
                                                AiSongsPolicy
                                                    .QueueTruth.CHECKING,
                                                -> gateStatusRes =
                                                    R.string
                                                        .ai_review_checking
                                                AiSongsPolicy
                                                    .QueueTruth
                                                    .NOT_ADDED,
                                                -> {
                                                    store.setStatus(
                                                        item.videoId,
                                                        AiSongStatus
                                                            .FAILED,
                                                        cat,
                                                        AiSongEntry
                                                            .FAILED_QUEUE_REJECTED,
                                                    )
                                                    gateStatusRes =
                                                        R.string
                                                            .ai_download_failed_stay
                                                }
                                            }
                                            refresh++
                                          } finally {
                                            reviewBusy =
                                                reviewBusy - reviewKey
                                          }
                                        }
                                    },
                                ) {
                                    Text(
                                        localizedCategoryLabel(cat),
                                    )
                                }
                            }
                            OutlinedButton(
                                enabled = reviewKey !in reviewBusy,
                                modifier = Modifier
                                    .heightIn(min = 48.dp),
                                onClick = {
                                    AiGeminiIdeasStore(context)
                                        .deferReview(
                                            item.videoId,
                                            item.wantedCategory,
                                        )
                                    gateStatusRes =
                                        R.string
                                            .ai_review_deferred
                                    refresh++
                                },
                            ) {
                                Text(
                                    stringResource(
                                        R.string.ai_review_defer,
                                    ),
                                )
                            }
                            OutlinedButton(
                                enabled = reviewKey !in reviewBusy,
                                modifier = Modifier
                                    .heightIn(min = 48.dp),
                                onClick = {
                                    AiGeminiIdeasStore(context)
                                        .dismissReview(
                                            item.videoId,
                                            item.wantedCategory,
                                        )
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
            LiveStatusText(
                text = gateStatusRes?.let { stringResource(it) }
                    .orEmpty(),
                assertive = gateStatusRes != null,
            )
            // Mini Radio Arc (v3.68, Pure Flow v3.69).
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
                val arcLabels = mapOf(
                    AiGeminiIdeasPolicy.ArcSlot.WARM_UP to
                        stringResource(R.string.ai_arc_warm),
                    AiGeminiIdeasPolicy.ArcSlot.HIGH_ENERGY to
                        stringResource(R.string.ai_arc_high),
                    AiGeminiIdeasPolicy.ArcSlot.CLASSIC to
                        stringResource(R.string.ai_arc_classic),
                    AiGeminiIdeasPolicy.ArcSlot.COOL_DOWN to
                        stringResource(R.string.ai_arc_cool),
                )
                // Per-song rows (v3.95): no ellipsis cutting
                // the last songs at 360dp/large font, and
                // TalkBack stops on each song separately.
                arc.forEachIndexed { index, (song, slot) ->
                    val rowLabel = stringResource(
                        R.string.ai_arc_row_label,
                        index + 1, arc.size,
                        arcLabels[slot] ?: "",
                        song.title, song.uploader,
                    )
                    Text(
                        text = (arcLabels[slot] ?: "") +
                            ": " + song.title,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .semantics(mergeDescendants = true) {
                                contentDescription = rowLabel
                            },
                    )
                }
                Button(
                    onClick = { onPlayQueue(arcSongs) },
                    modifier = Modifier.fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Text(
                        stringResource(
                            R.string.ai_arc_play_count,
                            arcSongs.size,
                        ),
                    )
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
                                        .unmute(
                                            score.sourceKey,
                                            score.category ?: section,
                                            score.deleted,
                                        )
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
            }
            // Tombstones (v3.70 Boundary): always reachable,
            // even with no source scores, and scoped vs
            // legacy counted apart. Clearing here clears
            // ONLY this category's scoped tombstones;
            // legacy ones guard every category and are
            // never silently unblocked from one section.
            // Muted sources are untouched either way.
            val tombstoneCounts = AiGeminiIdeasPolicy
                .tombstoneCounts(ideasState.tombstones, section)
            // Outside the blocking check: after the last
            // unblock the list is gone, but the honest
            // "may choose again" status must still show.
            LiveStatusText(
                text = tombstoneStatusRes
                    ?.let { stringResource(it) }.orEmpty(),
            )
            // Orphan deleted keys (v4.35): removed songs
            // blocked only in the AI list, with no
            // tombstone, so AI could pick them again.
            // The keys are never purged (that would open
            // both doors); one tap backfills the missing
            // tombstones, after which each song shows in
            // the list below and can be allowed back one
            // by one. Shown even when no tombstone blocks
            // this section yet.
            val orphanBackfillCount = remember(
                indexDeleted, ideasState.tombstones, section,
            ) {
                AiIndexPolicy.backfillTombstones(
                    indexDeleted,
                    ideasState.tombstones,
                    section,
                ).size
            }
            if (orphanBackfillCount > 0) {
                Text(
                    text = stringResource(
                        R.string.ai_orphan_deleted_count,
                        orphanBackfillCount,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
                OutlinedButton(
                    onClick = {
                        if (tombstoneBusy) {
                            return@OutlinedButton
                        }
                        tombstoneBusy = true
                        tombstoneErrorRes = null
                        tombstoneStatusRes = null
                        scope.launch {
                            val (added, result) =
                                withContext(Dispatchers.IO) {
                                    AiIndexStore(context)
                                        .backfillOrphanTombstones(
                                            section,
                                        )
                                }
                            tombstoneBusy = false
                            if (result.ok && added > 0) {
                                // v4.50 Core 4: backfilled
                                // tombstones cancel the
                                // exact AI jobs they now
                                // block, like any other
                                // tombstone write.
                                cancelAiJobsBlockedByTombstones(
                                    context, section,
                                )
                                tombstoneStatusRes = R.string
                                    .ai_orphan_backfill_done
                                refresh++
                            } else if (!result.ok) {
                                tombstoneErrorRes = R.string
                                    .ai_orphan_backfill_failed
                            }
                        }
                    },
                    enabled = !tombstoneBusy,
                    modifier = Modifier
                        .heightIn(min = 48.dp),
                ) {
                    Text(
                        stringResource(
                            R.string.ai_orphan_backfill,
                        ),
                    )
                }
            }
            tombstoneErrorRes?.let { errorRes ->
                if (!tombstoneClearConfirm &&
                    tombstoneUnblockItem == null
                ) {
                    Text(
                        text = stringResource(errorRes),
                        style = MaterialTheme
                            .typography.bodySmall,
                        color = MaterialTheme
                            .colorScheme.error,
                        modifier = Modifier.semantics {
                            liveRegion =
                                LiveRegionMode.Polite
                        },
                    )
                }
            }
            if (tombstoneCounts.blocking > 0) {
                Text(
                    text = localizedCategoryLabel(section) + ": " +
                        stringResource(
                        R.string.ai_tombstone_count,
                        tombstoneCounts.scoped,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
                if (tombstoneCounts.legacy > 0) {
                    Text(
                        text = stringResource(
                            R.string.ai_tombstone_legacy_count,
                            tombstoneCounts.legacy,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
                // Single unblock list (v4.34): scoped +
                // legacy rows blocking this section, newest
                // first, capped. Keys show exactly as
                // stored; the noise/symbol buckets get a
                // plain label, never the raw bucket key.
                Text(
                    text = stringResource(
                        R.string.ai_tombstone_list_title,
                    ),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.semantics { heading() },
                )
                val visibleTombstones = AiGeminiIdeasPolicy
                    .visibleTombstones(
                        ideasState.tombstones, section,
                    )
                if (visibleTombstones.size <
                    tombstoneCounts.blocking
                ) {
                    Text(
                        text = stringResource(
                            R.string.ai_tombstone_list_showing,
                            visibleTombstones.size,
                            tombstoneCounts.blocking,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
                visibleTombstones.forEach { stone ->
                    val titleText = when (
                        AiGeminiIdeasPolicy
                            .tombstoneLabelKind(stone)
                    ) {
                        AiGeminiIdeasPolicy
                            .TombstoneLabelKind.NOISE_ONLY ->
                            stringResource(
                                R.string
                                    .ai_tombstone_noise_label,
                            )
                        AiGeminiIdeasPolicy
                            .TombstoneLabelKind.SYMBOL_ONLY ->
                            stringResource(
                                R.string
                                    .ai_tombstone_symbol_label,
                            )
                        AiGeminiIdeasPolicy
                            .TombstoneLabelKind.KEY ->
                            stone.titleKey
                    }
                    val artistText = stone.artistKey.ifBlank {
                        stringResource(
                            R.string.library_unknown_artist,
                        )
                    }
                    val durationText = if (stone.durationSec > 0L) {
                        "%d:%02d".format(
                            stone.durationSec / 60,
                            stone.durationSec % 60,
                        )
                    } else {
                        stringResource(
                            R.string
                                .ai_tombstone_duration_unknown,
                        )
                    }
                    val badgeText = stone.category?.let {
                        localizedCategoryLabel(it)
                    } ?: stringResource(
                        R.string.ai_tombstone_badge_legacy,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment =
                        Alignment.CenterVertically,
                        horizontalArrangement =
                        Arrangement.spacedBy(8.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = titleText,
                                style = MaterialTheme.typography
                                    .bodyMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = stringResource(
                                    R.string
                                        .ai_tombstone_row_meta,
                                    artistText,
                                    durationText,
                                    badgeText,
                                ),
                                style = MaterialTheme.typography
                                    .bodySmall,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        val unblockLabel = stringResource(
                            R.string.ai_tombstone_unblock_for,
                            titleText,
                        )
                        OutlinedButton(
                            onClick = {
                                tombstoneErrorRes = null
                                tombstoneStatusRes = null
                                tombstoneUnblockItem = stone
                            },
                            enabled = !tombstoneBusy,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .semantics {
                                    contentDescription =
                                        unblockLabel
                                },
                        ) {
                            Text(
                                stringResource(
                                    R.string.ai_tombstone_unblock,
                                ),
                            )
                        }
                    }
                }
                if (tombstoneCounts.scoped > 0) {
                    OutlinedButton(
                        onClick = {
                            tombstoneErrorRes = null
                            tombstoneStatusRes = null
                            tombstoneClearConfirm = true
                        },
                        enabled = !tombstoneBusy,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(
                            stringResource(
                                R.string.ai_tombstone_clear,
                            ),
                        )
                    }
                }
                if (tombstoneClearConfirm) {
                    androidx.compose.material3.AlertDialog(
                        onDismissRequest = {
                            if (!tombstoneBusy) {
                                tombstoneClearConfirm = false
                                tombstoneErrorRes = null
                            }
                        },
                        title = {
                            Text(
                                stringResource(
                                    R.string
                                        .ai_tombstone_clear_title,
                                ),
                            )
                        },
                        text = {
                            Column(
                                verticalArrangement =
                                Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    stringResource(
                                        R.string
                                            .ai_tombstone_clear_desc,
                                        tombstoneCounts.scoped,
                                    ),
                                )
                                Text(
                                    stringResource(
                                        R.string
                                            .ai_tombstone_muted_note,
                                    ),
                                )
                                tombstoneErrorRes?.let { errorRes ->
                                    Text(
                                        text = stringResource(
                                            errorRes,
                                        ),
                                        color = MaterialTheme
                                            .colorScheme.error,
                                    )
                                }
                            }
                        },
                        confirmButton = {
                            Button(
                                onClick = {
                                    if (tombstoneBusy) {
                                        return@Button
                                    }
                                    tombstoneBusy = true
                                    scope.launch {
                                        // Multi-store clear
                                        // (v4.34): Index
                                        // deleted keys and
                                        // scoped tombstones,
                                        // result checked
                                        // before any success
                                        // is claimed.
                                        val (result, keys) =
                                            withContext(
                                                Dispatchers.IO,
                                            ) {
                                                val store =
                                                    AiIndexStore(
                                                        context,
                                                    )
                                                val cleared = store
                                                    .clearScopedTombstones(
                                                        section,
                                                    )
                                                cleared to
                                                    store
                                                        .deletedKeys()
                                            }
                                        tombstoneBusy = false
                                        indexDeleted = keys
                                        refresh++
                                        if (result.ok) {
                                            tombstoneClearConfirm =
                                                false
                                            tombstoneErrorRes =
                                                null
                                            tombstoneStatusRes =
                                                R.string
                                                    .ai_tombstone_clear_done
                                        } else {
                                            tombstoneErrorRes =
                                                R.string
                                                    .ai_tombstone_clear_failed
                                        }
                                    }
                                },
                                enabled = !tombstoneBusy,
                            ) {
                                Text(
                                    stringResource(
                                        R.string.ai_confirm_yes,
                                    ),
                                )
                            }
                        },
                        dismissButton = {
                            OutlinedButton(
                                onClick = {
                                    tombstoneClearConfirm = false
                                    tombstoneErrorRes = null
                                },
                                enabled = !tombstoneBusy,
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
                // Single unblock confirm (v4.34). Wording
                // stays honest: AI may choose the song
                // again — no guarantee, nothing downloads
                // now, and a muted source can still stop
                // it. A legacy row says plainly that
                // allowing it applies in all categories.
                tombstoneUnblockItem?.let { stone ->
                    androidx.compose.material3.AlertDialog(
                        onDismissRequest = {
                            if (!tombstoneBusy) {
                                tombstoneUnblockItem = null
                                tombstoneErrorRes = null
                            }
                        },
                        title = {
                            Text(
                                stringResource(
                                    R.string
                                        .ai_tombstone_unblock_title,
                                ),
                            )
                        },
                        text = {
                            Column(
                                verticalArrangement =
                                Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    if (stone.category == null) {
                                        stringResource(
                                            R.string
                                                .ai_tombstone_unblock_legacy_desc,
                                        )
                                    } else {
                                        stringResource(
                                            R.string
                                                .ai_tombstone_unblock_desc,
                                            localizedCategoryLabel(
                                                stone.category
                                                    ?: section,
                                            ),
                                        )
                                    },
                                )
                                Text(
                                    stringResource(
                                        R.string
                                            .ai_tombstone_muted_note,
                                    ),
                                )
                                tombstoneErrorRes?.let { errorRes ->
                                    Text(
                                        text = stringResource(
                                            errorRes,
                                        ),
                                        color = MaterialTheme
                                            .colorScheme.error,
                                    )
                                }
                            }
                        },
                        confirmButton = {
                            Button(
                                onClick = {
                                    if (tombstoneBusy) {
                                        return@Button
                                    }
                                    tombstoneBusy = true
                                    scope.launch {
                                        val (result, keys) =
                                            withContext(
                                                Dispatchers.IO,
                                            ) {
                                                val store =
                                                    AiIndexStore(
                                                        context,
                                                    )
                                                val unblocked =
                                                    store
                                                        .unblockTombstone(
                                                            stone,
                                                        )
                                                unblocked to
                                                    store
                                                        .deletedKeys()
                                            }
                                        tombstoneBusy = false
                                        indexDeleted = keys
                                        refresh++
                                        if (result.ok) {
                                            tombstoneUnblockItem =
                                                null
                                            tombstoneErrorRes =
                                                null
                                            tombstoneStatusRes =
                                                R.string
                                                    .ai_tombstone_unblock_done
                                        } else {
                                            // Still blocked:
                                            // dialog stays
                                            // open for retry.
                                            tombstoneErrorRes =
                                                R.string
                                                    .ai_tombstone_unblock_failed
                                        }
                                    }
                                },
                                enabled = !tombstoneBusy,
                            ) {
                                Text(
                                    stringResource(
                                        R.string.ai_confirm_yes,
                                    ),
                                )
                            }
                        },
                        dismissButton = {
                            OutlinedButton(
                                onClick = {
                                    tombstoneUnblockItem = null
                                    tombstoneErrorRes = null
                                },
                                enabled = !tombstoneBusy,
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
                                R.string.ai_cleanup_desc2,
                                staleRows.size,
                            ),
                        )
                    },
                    confirmButton = {
                        Button(
                            onClick = {
                                val store = AiSongsStore(context)
                                // v4.29: close only when every
                                // cleanup truly saved; a
                                // protected user verdict or a
                                // failed save keeps the dialog
                                // honest instead of claiming
                                // success.
                                val cleaned = staleRows.map { row ->
                                    store.removeCleanup(
                                        row.entry.videoId,
                                        row.entry.category,
                                    )
                                }
                                if (cleaned.all { it }) {
                                    cleanupConfirm = false
                                }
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
                    morePhase = null
                    moreStatus = null
                    scope.launch {
                        try {
                            val app = context.applicationContext
                                as? MusicApp
                            moreStatus = if (app == null) {
                                "engine_not_ready"
                            } else {
                                try {
                                    AiDailySongsManager.runMore(
                                        app, section,
                                    ) { phase ->
                                        morePhase = phase
                                    }
                                } catch (e: CancellationException) {
                                    // Cancelled while queued
                                    // or running is not a
                                    // "no candidates" result
                                    // (v4.41): rethrow. The
                                    // running batch, if any,
                                    // is never preempted.
                                    throw e
                                } catch (_: Exception) {
                                    "no_candidates"
                                }
                            }
                            refresh++
                        } finally {
                            moreBusy = false
                            morePhase = null
                        }
                    }
                },
                enabled = !moreBusy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    stringResource(
                        when {
                            // Queued behind the running
                            // batch: say so (v4.41), do
                            // not claim finding already.
                            // Closest existing string;
                            // a dedicated ai_more_queued
                            // is proposed to the
                            // integrator.
                            moreBusy &&
                                morePhase ==
                                AiBatchPhase.QUEUED ->
                                R.string.download_queued_title
                            moreBusy -> R.string.ai_more_busy
                            else -> R.string.ai_try_more
                        },
                    ),
                )
            }
            // Every batch output in its own words (v4.36),
            // always composed so TalkBack announces the
            // result; empty until the first Try More ends.
            val moreText = moreStatus?.let {
                aiMoreStatusText(it)
            }
            LiveStatusText(
                text = moreText?.let { mapped ->
                    when (mapped.args.size) {
                        1 -> stringResource(
                            mapped.res, mapped.args[0],
                        )
                        3 -> stringResource(
                            mapped.res, mapped.args[0],
                            mapped.args[1], mapped.args[2],
                        )
                        else -> stringResource(mapped.res)
                    }
                }.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
            )
            if (entries.isEmpty()) {
                Text(
                    text = stringResource(R.string.ai_empty_cta),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                entries.take(
                    AiDownloadsListPolicy.visibleCount(
                        entries.size, expanded, showAllEntries,
                    ),
                ).forEach { entry ->
                    val song = songByKey[entry.videoId to section.name]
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
                            val row = rowByKey[entry.videoId to section]
                            Text(
                                text = listOf(
                                    song?.uploader ?: entry.artist,
                                    // Status-based label
                                    // (v4.36): queued never
                                    // claims Downloading, a
                                    // landed row whose song
                                    // left the library says so.
                                    stringResource(
                                        when (aiRowLabel(
                                            entry.status,
                                            song != null,
                                        )) {
                                            AiRowLabel.QUEUED ->
                                                R.string
                                                    .ai_row_queued
                                            AiRowLabel
                                                .IN_LIBRARY ->
                                                R.string.ai_badge
                                            AiRowLabel
                                                .MISSING_FROM_LIBRARY ->
                                                R.string
                                                    .ai_row_missing_library
                                            AiRowLabel.FAILED ->
                                                R.string
                                                    .ai_row_failed
                                            AiRowLabel.REMOVED ->
                                                R.string.ai_badge
                                        },
                                    ),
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
                                    onClick = {
                                        // Rotated arc, validated
                                        // (v3.70): stale/wrong-
                                        // section/dead tracks
                                        // never queue.
                                        val queue =
                                            AiGeminiIdeasPolicy
                                                .rotatedArc(
                                                    arcSongs, song,
                                                    section,
                                                ) {
                                                    java.io.File(
                                                        it.filePath,
                                                    ).isFile
                                                }
                                        if (queue.isNotEmpty()) {
                                            onPlayQueue(queue)
                                        }
                                    },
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
                                        val kept =
                                            rowByKey[entry.videoId to section]
                                                ?.kept == true
                                        AiRecordStore(context)
                                            .setKept(
                                                entry.videoId, !kept,
                                                section,
                                            )
                                        refresh++
                                    },
                                ) {
                                    Text(stringResource(R.string.ai_keep))
                                }
                            }
                            OutlinedButton(
                                onClick = {
                                    if (!AiSongsStore(context)
                                            .remove(
                                                entry.videoId, section,
                                            )
                                    ) {
                                        gateStatusRes = R.string
                                            .ai_remove_save_failed
                                    } else {
                                        // Removed (v4.43;
                                        // running too since
                                        // v4.50 Core 4):
                                        // cancel exactly the
                                        // queued/waiting/held/
                                        // running job this
                                        // entry queued; a
                                        // manual copy stays.
                                        // A null origin must
                                        // never read as the
                                        // AI-off bulk cancel.
                                        val origin =
                                            AiJobOrigin.of(
                                                entry.videoId,
                                                section,
                                            )
                                        if (origin != null) {
                                            (context
                                                .applicationContext
                                                as? MusicApp)
                                                ?.downloadEngine
                                                ?.cancelAiQueued(
                                                    origin,
                                                )
                                        }
                                    }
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
            if (AiDownloadsListPolicy.hasMore(
                    entries.size, expanded, showAllEntries,
                )
            ) {
                OutlinedButton(
                    onClick = { showAllEntries = true },
                    modifier = Modifier.fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Text(
                        stringResource(
                            R.string.ai_show_more_all, entries.size,
                        ),
                    )
                }
            } else if (showAllEntries &&
                entries.size > AiDownloadsListPolicy.PAGE_SIZE
            ) {
                OutlinedButton(
                    onClick = { showAllEntries = false },
                    modifier = Modifier.fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.ai_show_less))
                }
            }
            // FAILED entries (v4.36): visible with their
            // reason and attempt count, retryable through
            // the same tombstone/mute gate as every AI
            // download. A removed song never returns here:
            // mayRetry re-reads the fresh verdict, and the
            // gate re-reads fresh tombstones/mutes.
            val failedEntries = remember(allEntries, section) {
                AiFailedRetryPolicy.failedEntries(
                    allEntries, section,
                )
            }
            LiveStatusText(
                text = failedStatusRes
                    ?.let { stringResource(it) }.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
            )
            if (failedEntries.isNotEmpty()) {
                Text(
                    text = stringResource(
                        R.string.ai_failed_title,
                        failedEntries.size,
                    ),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = stringResource(R.string.ai_failed_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
                failedEntries.take(
                    AiFailedRetryPolicy.visibleCount(
                        failedEntries.size, failedPages,
                    ),
                ).forEach { entry ->
                    val failedKey = entry.videoId + "|" +
                        entry.category.name
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement =
                        Arrangement.spacedBy(8.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = entry.title,
                                style = MaterialTheme.typography
                                    .bodyLarge,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = stringResource(
                                    R.string.ai_failed_row,
                                    entry.artist,
                                    entry.attempts,
                                ),
                                style = MaterialTheme.typography
                                    .bodySmall,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                // Failure cause (v4.37),
                                // never the chosen-reason.
                                text = stringResource(
                                    aiFailedReasonRes(
                                        AiSongsPolicy
                                            .failedReasonCode(
                                                entry,
                                            ),
                                    ),
                                ),
                                style = MaterialTheme.typography
                                    .bodySmall,
                                color = MaterialTheme.colorScheme
                                    .error,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        OutlinedButton(
                            enabled = failedKey !in failedBusy,
                            modifier = Modifier
                                .heightIn(min = 48.dp),
                            onClick = {
                                if (failedKey in failedBusy) {
                                    return@OutlinedButton
                                }
                                failedBusy = failedBusy + failedKey
                                scope.launch {
                                    try {
                                        val app = context
                                            .applicationContext
                                            as? MusicApp
                                            ?: return@launch
                                        // Fresh verdict first:
                                        // removed/queued/landed
                                        // rows never retry.
                                        val store =
                                            AiSongsStore(context)
                                        val freshEntries = store
                                            .loadChecked()
                                            ?.entries
                                        if (freshEntries == null ||
                                            !AiFailedRetryPolicy
                                                .mayRetry(
                                                    entry,
                                                    freshEntries,
                                                )
                                        ) {
                                            failedStatusRes =
                                                R.string
                                                    .ai_gate_blocked
                                            return@launch
                                        }
                                        val ideas =
                                            AiGeminiIdeasStore(
                                                context,
                                            ).loadChecked()
                                        if (ideas == null) {
                                            failedStatusRes =
                                                R.string
                                                    .ai_gate_blocked
                                            return@launch
                                        }
                                        val block =
                                            AiGeminiIdeasPolicy
                                                .gateBlock(
                                                    entry.title,
                                                    entry.artist,
                                                    entry.durationSec,
                                                    section,
                                                    ideas.tombstones,
                                                    AiGeminiIdeasPolicy
                                                        .activeMutedKeys(
                                                            ideas.muted,
                                                        ),
                                                    unknownAllowed =
                                                    true,
                                                )
                                        if (block != null) {
                                            failedStatusRes =
                                                R.string
                                                    .ai_gate_blocked
                                            return@launch
                                        }
                                        val saved = store.upsert(
                                            AiFailedRetryPolicy
                                                .retryEntry(
                                                    entry,
                                                    PodcastAiPolicy
                                                        .today(),
                                                ),
                                        )
                                        if (!AiSongsPolicy
                                                .canQueueAfterEntrySave(
                                                    saved.ok,
                                                )
                                        ) {
                                            failedStatusRes =
                                                R.string
                                                    .ai_remove_save_failed
                                            return@launch
                                        }
                                        val outcome = app
                                            .downloadEngine
                                            .download(
                                                "https://www.youtube.com/watch?v=${entry.videoId}",
                                                category = section,
                                                wifiOnly = app.settings
                                                    .aiDailyWifiOnly,
                                                aiOrigin =
                                                AiJobOrigin.of(
                                                    entry.videoId,
                                                    section,
                                                ),
                                            )
                                        when (AiSongsPolicy
                                            .queueTruth(outcome)
                                        ) {
                                            AiSongsPolicy
                                                .QueueTruth.QUEUED,
                                            AiSongsPolicy
                                                .QueueTruth.WAITING,
                                            AiSongsPolicy
                                                .QueueTruth.CHECKING,
                                            AiSongsPolicy
                                                .QueueTruth.ALREADY,
                                            -> failedStatusRes =
                                                R.string
                                                    .ai_failed_retry_queued
                                            AiSongsPolicy
                                                .QueueTruth
                                                .NOT_ADDED -> {
                                                store.setStatus(
                                                    entry.videoId,
                                                    AiSongStatus
                                                        .FAILED,
                                                    section,
                                                    AiSongEntry
                                                        .FAILED_QUEUE_REJECTED,
                                                )
                                                failedStatusRes =
                                                    R.string
                                                        .ai_download_failed_stay
                                            }
                                        }
                                    } finally {
                                        failedBusy =
                                            failedBusy - failedKey
                                        refresh++
                                    }
                                }
                            },
                        ) {
                            Text(
                                stringResource(
                                    R.string.ai_failed_retry,
                                ),
                            )
                        }
                    }
                }
                // Show-more paging beyond 20 (v4.37).
                if (AiFailedRetryPolicy.hasMore(
                        failedEntries.size, failedPages,
                    )
                ) {
                    OutlinedButton(
                        onClick = { failedPages++ },
                        modifier = Modifier.fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text(
                            stringResource(
                                R.string.ai_failed_show_more,
                                failedEntries.size -
                                    AiFailedRetryPolicy
                                        .visibleCount(
                                            failedEntries.size,
                                            failedPages,
                                        ),
                            ),
                        )
                    }
                } else if (failedPages > 1) {
                    OutlinedButton(
                        onClick = { failedPages = 1 },
                        modifier = Modifier.fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text(
                            stringResource(
                                R.string.ai_show_less,
                            ),
                        )
                    }
                }
            }
            // GitHub AI index (v3.64): metadata only, cached
            // for offline; audio downloads on this phone.
            val allVisibleIndex = AiIndexPolicy.visible(
                indexEntries, section, indexDeleted,
                ideasState.tombstones,
            )
            val visibleIndex = allVisibleIndex.take(
                AiDownloadsListPolicy.visibleCount(
                    allVisibleIndex.size, expanded, showAllIndex,
                ),
            )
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
            if (indexAutoBlocked) {
                Text(
                    text = stringResource(R.string.ai_index_auto_off),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
            }
            OutlinedButton(
                onClick = {
                    // The user's own tap: never gated.
                    indexAutoBlocked = false
                    scope.launch {
                        indexEntries =
                            AiIndexStore(context).fetchOrCache(manual = true)
                    }
                },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.ai_index_refresh))
            }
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
                                        val ideas =
                                            AiGeminiIdeasStore(context)
                                                .load()
                                        val mutedKeys =
                                            AiGeminiIdeasPolicy
                                                .activeMutedKeys(
                                                    ideas.muted,
                                                )
                                        // Common gate (v3.69):
                                        // category truth +
                                        // tombstone + mute.
                                        val aiEntries =
                                            AiSongsStore(context)
                                                .load().entries
                                        // v4.19: same excluded
                                        // policy as auto picks;
                                        // cleanup/old FAILED
                                        // may be picked again.
                                        val ownedIds =
                                            AiSongsPolicy
                                                .excludedIdsForCategory(
                                                    aiEntries, section,
                                                    System
                                                        .currentTimeMillis(),
                                                ) + songs.filter {
                                                    it.category ==
                                                        section.name
                                                }.map { it.videoId }
                                        val ownedPrints = songs
                                            .filter {
                                                it.category ==
                                                    section.name
                                            }.map {
                                                AiSongsPolicy
                                                    .OwnedFingerprint(
                                                        it.title,
                                                        it.uploader,
                                                        it.durationSec,
                                                    )
                                            }
                                        val best = results
                                            .firstOrNull { result ->
                                                // v4.12: must BE
                                                // the index song,
                                                // sane length, not
                                                // already owned in
                                                // this section.
                                                AiIndexPolicy
                                                    .matchesEntry(
                                                        item,
                                                        result.title,
                                                        result.artist,
                                                    ) &&
                                                    AiSongsPolicy
                                                        .passesDurationLiveGate(
                                                            result,
                                                            section,
                                                        ) &&
                                                    result.videoId !in
                                                        ownedIds &&
                                                    ownedPrints.none {
                                                        AiGeminiIdeasPolicy
                                                            .sameOwnedVariant(
                                                                result.title,
                                                                result.artist,
                                                                result
                                                                    .durationSec,
                                                                it.title,
                                                                it.artist,
                                                                it.durationSec,
                                                            )
                                                    } &&
                                                    AiGeminiIdeasPolicy
                                                        .gateBlock(
                                                            result.title,
                                                            result.artist,
                                                            result.durationSec,
                                                            section,
                                                            ideas.tombstones,
                                                            mutedKeys,
                                                            // v4.18: visible index
                                                            // entry is category-
                                                            // confirmed; unknown
                                                            // title must not block
                                                            // exact song, explicit
                                                            // wrong category does.
                                                            unknownAllowed = true,
                                                        ) == null
                                            }
                                        if (best == null) {
                                            gateStatusRes =
                                                if (results.isEmpty()) {
                                                    R.string
                                                        .ai_download_failed_stay
                                                } else {
                                                    R.string
                                                        .ai_gate_blocked
                                                }
                                            return@launch
                                        }
                                        val store = AiSongsStore(context)
                                        val entrySaved = store.upsert(
                                            AiSongEntry(
                                                videoId = best.videoId,
                                                title = best.title,
                                                artist = best.artist,
                                                category = section,
                                                day = PodcastAiPolicy
                                                    .today(),
                                                attempts = 1,
                                                sourceQuery = item.source,
                                                durationSec =
                                                best.durationSec,
                                                origin = AiSongEntry
                                                    .ORIGIN_INDEX,
                                            ),
                                        )
                                        // v4.20: entry save fail = no download;
                                        // untagged AI song could return after delete.
                                        if (!AiSongsPolicy.canQueueAfterEntrySave(
                                                entrySaved.ok,
                                            )
                                        ) {
                                            gateStatusRes =
                                                R.string.ai_remove_save_failed
                                            return@launch
                                        }
                                        val outcome = app
                                            .downloadEngine
                                            .download(
                                                best.watchUrl,
                                                category = section,
                                                wifiOnly = app.settings
                                                    .aiDailyWifiOnly,
                                                aiOrigin =
                                                AiJobOrigin.of(
                                                    best.videoId,
                                                    section,
                                                ),
                                            )
                                        if (AiSongsPolicy
                                                .queueTruth(outcome) ==
                                            AiSongsPolicy.QueueTruth
                                                .NOT_ADDED
                                        ) {
                                            store.setStatus(
                                                best.videoId,
                                                AiSongStatus.FAILED,
                                                section,
                                                AiSongEntry
                                                    .FAILED_QUEUE_REJECTED,
                                            )
                                            gateStatusRes = R.string
                                                .ai_download_failed_stay
                                        } else {
                                            gateStatusRes = null
                                        }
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
                                onClick = { indexDeleteItem = item },
                            ) {
                                Text(stringResource(R.string.ai_delete))
                            }
                        }
                    }
                }
            }
            if (AiDownloadsListPolicy.hasMore(
                    allVisibleIndex.size, expanded, showAllIndex,
                )
            ) {
                OutlinedButton(
                    onClick = { showAllIndex = true },
                    modifier = Modifier.fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Text(
                        stringResource(
                            R.string.ai_show_more_all,
                            allVisibleIndex.size,
                        ),
                    )
                }
            } else if (showAllIndex &&
                allVisibleIndex.size >
                AiDownloadsListPolicy.PAGE_SIZE
            ) {
                OutlinedButton(
                    onClick = { showAllIndex = false },
                    modifier = Modifier.fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.ai_show_less))
                }
            }
            indexDeleteItem?.let { item ->
                androidx.compose.material3.AlertDialog(
                    onDismissRequest = { indexDeleteItem = null },
                    title = {
                        Text(
                            stringResource(
                                R.string.ai_index_delete_title,
                            ),
                        )
                    },
                    text = {
                        Text(
                            stringResource(
                                R.string.ai_index_delete_desc,
                            ),
                        )
                    },
                    confirmButton = {
                        Button(
                            onClick = {
                                if (AiIndexStore(context)
                                        .delete(item).ok
                                ) {
                                    // v4.50 Core 4: the
                                    // tombstone write
                                    // cancels its exact
                                    // AI jobs too.
                                    cancelAiJobsBlockedByTombstones(
                                        context, item.category,
                                    )
                                    indexDeleted =
                                        AiIndexStore(context)
                                            .deletedKeys()
                                    indexDeleteItem = null
                                } else {
                                    gateStatusRes = R.string
                                        .ai_remove_save_failed
                                    indexDeleteItem = null
                                }
                            },
                        ) {
                            Text(
                                stringResource(R.string.ai_confirm_yes),
                            )
                        }
                    },
                    dismissButton = {
                        OutlinedButton(
                            onClick = { indexDeleteItem = null },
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
            } // if (expanded)
        }
    }
}

/**
 * AI home (v3.69 discoverability, v3.70 exact landing): one
 * compact card from Tools & Studio gathering the existing AI
 * doors — settings + Gemini key, AI Downloads, Default 100,
 * Podcast Urdu — with a truthful status line (on/off, today
 * count, key, Wi-Fi-only, last pick's reason when one is
 * stored). It owns no state and routes only; every screen
 * still lives where it always did. The primary button goes
 * to AI Downloads only when daily AI is on and a key is
 * saved; otherwise it leads to setup, never a dead end.
 * NOTE (v3.70 NAV slice): this AiHomeSection is the only
 * AiUi edit in that slice — flag on merge if another slice
 * also touched AiUi.
 */
@Composable
fun AiHomeSection(
    settings: SettingsStore,
    onOpenSettings: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenDefault100: () -> Unit,
    onOpenPodcastUrdu: () -> Unit,
) {
    val context = LocalContext.current
    val entries = remember {
        AiSongsStore(context).load().entries
    }
    val todayCount = remember(entries) {
        AiSongsPolicy.dailyCountToday(
            entries,
            PodcastAiPolicy.today(),
        )
    }
    // Last stored "kyun chuna" reason, if any pick has one.
    val lastReason = remember(entries) {
        entries
            .filter { it.reason.isNotBlank() }
            .maxByOrNull { it.addedAtMs }
            ?.reason
            ?.trim()
    }
    val hasKey = remember { GeminiKeyStore(context).hasKey() }
    val primary = AiNavRouting.primaryCta(
        aiDailyEnabled = settings.aiDailySongsEnabled,
        hasGeminiKey = hasKey,
    )
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.ai_home_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(R.string.ai_home_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(
                    R.string.ai_home_status,
                    stringResource(
                        if (settings.aiDailySongsEnabled) {
                            R.string.ai_home_on
                        } else {
                            R.string.ai_home_off
                        },
                    ),
                    todayCount,
                    stringResource(
                        if (hasKey) {
                            R.string.ai_home_key_saved
                        } else {
                            R.string.ai_home_key_none
                        },
                    ),
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = stringResource(
                    R.string.ai_home_wifi_status,
                    stringResource(
                        if (settings.aiDailyWifiOnly) {
                            R.string.ai_home_on
                        } else {
                            R.string.ai_home_off
                        },
                    ),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            AiStatusReasonRetry()
            if (AiVault.lastRecovery != null) {
                Text(
                    text = stringResource(R.string.ai_vault_recovered),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (lastReason != null) {
                Text(
                    text = stringResource(
                        R.string.ai_home_last_reason, lastReason,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
            }
            if (primary == AiHomePrimaryCta.GEMINI_SETTINGS) {
                Text(
                    text = stringResource(
                        R.string.ai_home_setup_needed,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
            }
            Button(
                onClick = {
                    if (primary ==
                        AiHomePrimaryCta.GEMINI_SETTINGS
                    ) {
                        onOpenSettings()
                    } else {
                        onOpenDownloads()
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    stringResource(
                        if (primary ==
                            AiHomePrimaryCta.GEMINI_SETTINGS
                        ) {
                            R.string.ai_home_settings
                        } else {
                            R.string.ai_home_downloads
                        },
                    ),
                )
            }
            if (primary == AiHomePrimaryCta.AI_DOWNLOADS) {
                OutlinedButton(
                    onClick = onOpenSettings,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.ai_home_settings))
                }
            } else {
                OutlinedButton(
                    onClick = onOpenDownloads,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.ai_home_downloads))
                }
            }
            OutlinedButton(
                onClick = onOpenDefault100,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.ai_home_default100))
            }
            OutlinedButton(
                onClick = onOpenPodcastUrdu,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.ai_home_podcast_urdu))
            }
        }
    }
}
