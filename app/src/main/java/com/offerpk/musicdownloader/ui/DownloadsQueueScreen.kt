package com.offerpk.musicdownloader.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.EffectiveAppLanguage
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.data.ContentCategory
import androidx.compose.material3.AlertDialog
import com.offerpk.musicdownloader.download.DownloadQueue
import com.offerpk.musicdownloader.download.DownloadQueueUx
import com.offerpk.musicdownloader.download.HeldJobLabel
import com.offerpk.musicdownloader.download.HeldStoreNotices
import com.offerpk.musicdownloader.download.PendingPublish
import com.offerpk.musicdownloader.download.NetworkBadge
import com.offerpk.musicdownloader.download.NetworkBadgeStore
import com.offerpk.musicdownloader.download.DownloadRepair
import com.offerpk.musicdownloader.download.DownloadState
import com.offerpk.musicdownloader.download.PodcastQueueJobs
import com.offerpk.musicdownloader.download.PodcastSubscriptionPlanner
import com.offerpk.musicdownloader.download.QueueAnnouncementPolicy
import com.offerpk.musicdownloader.download.QueueCardLabel
import com.offerpk.musicdownloader.download.ScheduleWaitReason
import com.offerpk.musicdownloader.download.SongsFailedRecovery
import com.offerpk.musicdownloader.download.WaitingJobs

/**
 * Downloads / Queue screen (v2.49): a summary with the estimated
 * total size, a clear Wi-Fi-waiting card, Active / Queued sections,
 * Failed jobs grouped by source with per-group retry and
 * clear-failed, then Completed / Cancelled. Grouping, de-duping
 * and size estimates live in [DownloadQueueUx] so they are tested;
 * this screen only renders and forwards taps. Retry keeps each
 * job's category chip choice via the snapshot it hands back.
 * Failed cards carry the v2.80 Repair Center: the diagnosed cause
 * and fix in plain words, and only the safe retry variants
 * [DownloadRepair] allows (never for private/login/geo/removed
 * links — no bypass, no wasted data).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DownloadsQueueScreen(
    onRetry: (DownloadQueue.Snapshot) -> Unit,
    // v4.43: the active card names its exact job
    // (owner + pair + generation), never owner alone.
    onCancelOwner: (DownloadQueue.Snapshot) -> Unit,
    modifier: Modifier = Modifier,
    waitingJobs: List<WaitingJobs.Job> = emptyList(),
    onDownloadWaitingNow: (WaitingJobs.Job) -> Unit = {},
    onCancelWaiting: (WaitingJobs.Job) -> Unit = {},
    // Saved held-overflow links (v3.44): shown with count,
    // each startable/cancellable on its own pair.
    heldJobs: List<DownloadQueueUx.PendingJob> = emptyList(),
    onStartHeld: (DownloadQueueUx.PendingJob) -> Unit = {},
    onCancelHeld: (DownloadQueueUx.PendingJob) -> Unit = {},
    // Bulk held cancel (v4.37): held store only,
    // returns how many saved links were removed.
    onCancelAllHeld: () -> Int = { 0 },
    // Podcast queue work (v3.45): queued / held / downloading /
    // failed episodes, each action on its own episode id.
    podcastJobs: List<PodcastQueueJobs.Job> = emptyList(),
    onPodcastDownloadNowAnyway: (String) -> Unit = {},
    onPodcastCancel: (String) -> Unit = {},
    onPodcastRetry: (String) -> Unit = {},
    // Cap-held cancel clears only the marker (v4.36);
    // failed dismiss keeps the partial file, one or all.
    onPodcastCancelCapHeld: (String) -> Unit = {},
    onPodcastDismissFailed: (String) -> Unit = {},
    onPodcastDismissAllFailed: () -> Unit = {},
    // Subscription check truth (v3.46): counts + next check,
    // with a manual check from here too.
    subscriptionSummary: PodcastSubscriptionPlanner.CheckSummary =
        PodcastSubscriptionPlanner.CheckSummary(),
    subscriptionChecking: Boolean = false,
    subscriptionCheckingLabel: String? = null,
    onCheckSubscriptions: () -> Unit = {},
    // v4.62 slice B: confirmed delete of ONE failed Songs
    // job's incomplete file; returns how many partials went.
    onDeleteSongsPartial: (DownloadQueue.Snapshot) -> Int = { 0 },
) {
    val snapshots by DownloadQueue.snapshots.collectAsState()
    val failedDroppedCount by DownloadQueue
        .failedDroppedCount.collectAsState()
    // Held-store notices (v4.37): corrupt saved lines
    // and held-cap refusals, dismissible like the
    // failed-dropped notice.
    val corruptLineCount by HeldStoreNotices
        .corruptLineCount.collectAsState()
    val heldRefusedCount by HeldStoreNotices
        .heldRefusedCount.collectAsState()
    // Pending-publish overflow (v4.50 Enh 4): failed
    // public copies retained past one retry batch,
    // counted visibly instead of silently evicted.
    val pendingPublishOverflow by PendingPublish
        .overflowCount.collectAsState()
    // v4.34 truthful network badge for the summary card.
    val networkBadge by NetworkBadgeStore.badge.collectAsState()
    // v4.34: podcast auto-download low-storage banner,
    // non-null only when auto work is truly storage-held.
    val podcastStorageBanner by com.offerpk.musicdownloader
        .download.PodcastDownloadManager.storageBanner
        .collectAsState()
    var showCancelQueuedConfirm by remember {
        mutableStateOf(false)
    }
    var showCancelHeldConfirm by remember {
        mutableStateOf(false)
    }
    val active = snapshots.filter { it.status == DownloadQueue.JobStatus.ACTIVE }
    val queued = snapshots.filter { it.status == DownloadQueue.JobStatus.QUEUED }
    val failed = snapshots.filter { it.status == DownloadQueue.JobStatus.FAILED }
    val finished = snapshots.filter {
        it.status == DownloadQueue.JobStatus.DONE ||
            it.status == DownloadQueue.JobStatus.CANCELLED
    }
    val jobs = snapshots.map { job ->
        val downloading = job.state as? DownloadState.Downloading
        DownloadQueueUx.Job(
            owner = job.owner,
            url = job.url,
            status = job.status,
            category = job.category,
            options = job.options,
            percent = downloading?.percent ?: -1f,
            downloadedBytes = downloading?.downloadedBytes ?: 0L,
            gateOverride = job.gateOverride,
            gateOverrideAtMs = job.gateOverrideAtMs,
            retryWaiting = job.retryWaiting,
        )
    }
    val summary = DownloadQueueUx.summarize(jobs)
    // Queue position per pending card (v4.37): only
    // jobs really in line are numbered; a retry-backoff
    // card shows its countdown instead of a place.
    val queuePositions = DownloadQueueUx.queuePositions(jobs)
    val positionByPair = snapshots.indices.mapNotNull { i ->
        val position = queuePositions.getOrNull(i)
            ?: return@mapNotNull null
        val job = snapshots[i]
        listOf(
            job.owner, job.url, job.category?.name,
            job.options,
        ) to position
    }.toMap()
    // Stable card keys (v4.45): owner+URL+category+options
    // +occurrence over the WHOLE snapshot list, so a card
    // keeps its key across status/section/title changes and
    // exact duplicates in different sections never collide.
    // IdentityHashMap: two equal-looking duplicate snapshots
    // are still two cards.
    val cardKeyBySnapshot =
        java.util.IdentityHashMap<DownloadQueue.Snapshot, String>()
    QueueCardIdentity.keys(
        snapshots.map { job ->
            QueueCardIdentity.Identity(
                owner = job.owner,
                url = job.url,
                categoryName = job.category?.name,
                options = job.options,
            )
        },
    ).forEachIndexed { index, key ->
        cardKeyBySnapshot[snapshots[index]] = key
    }
    var nowMs by remember {
        mutableLongStateOf(System.currentTimeMillis())
    }
    val anyRetryCountdown = queued.any {
        it.retryWaiting && it.retryAtMs > 0L
    }
    LaunchedEffect(anyRetryCountdown) {
        while (anyRetryCountdown) {
            nowMs = System.currentTimeMillis()
            kotlinx.coroutines.delay(1000L)
        }
    }
    val podcastCounts = PodcastQueueJobs.counts(podcastJobs)
    // Category filter (v4.38), display-only: chips hide
    // cards, never jobs. Every bulk button below (cancel
    // all queued / held, retry all, clear) and its count
    // stays on the TOTAL list whatever chip is picked.
    // v4.39: filter + scroll survive rotation and tab
    // switches (saveable). Display only, as before:
    // bulk actions and counts stay on the total list.
    var categoryFilter by rememberSaveable {
        mutableStateOf(DownloadQueueUx.CategoryFilter.ALL)
    }
    val queueListState = rememberSaveable(
        saver = LazyListState.Saver,
    ) { LazyListState() }
    val filterCounts = DownloadQueueUx.filterCounts(
        categories = snapshots.map { it.category } +
            waitingJobs.map { it.category } +
            heldJobs.map { it.category },
        podcastCount = podcastJobs.size,
    )
    val visibleWaiting = waitingJobs.filter {
        DownloadQueueUx.matchesFilter(categoryFilter, it.category)
    }
    // Held numbering is the saved-list place, so the
    // original index rides along through the filter.
    val visibleHeld = heldJobs.withIndex().filter {
        DownloadQueueUx.matchesFilter(
            categoryFilter, it.value.category,
        )
    }
    val visiblePodcast = podcastJobs.filter {
        DownloadQueueUx.matchesPodcastFilter(categoryFilter)
    }
    fun visibleSnapshots(
        list: List<DownloadQueue.Snapshot>,
    ): List<DownloadQueue.Snapshot> = list.filter {
        DownloadQueueUx.matchesFilter(categoryFilter, it.category)
    }
    // Waiting/held/podcast card keys (v4.45): same identity
    // rule — gate/kind (status) and index stay out, exact
    // duplicates get an occurrence, computed over the full
    // lists so the category filter never renumbers a card.
    val waitingKeyByJob =
        java.util.IdentityHashMap<WaitingJobs.Job, String>()
    QueueCardIdentity.keys(
        waitingJobs.map { job ->
            QueueCardIdentity.Identity(
                job.owner, job.url, job.category?.name,
                job.options,
            )
        },
    ).forEachIndexed { index, key ->
        waitingKeyByJob[waitingJobs[index]] = "waiting-$key"
    }
    val heldKeyByJob = java.util.IdentityHashMap<
        DownloadQueueUx.PendingJob, String>()
    QueueCardIdentity.keys(
        heldJobs.map { job ->
            QueueCardIdentity.Identity(
                job.owner, job.url, job.category?.name,
                job.options,
            )
        },
    ).forEachIndexed { index, key ->
        heldKeyByJob[heldJobs[index]] = "held-$key"
    }
    val podcastKeyByJob =
        java.util.IdentityHashMap<PodcastQueueJobs.Job, String>()
    QueueCardIdentity.keys(
        podcastJobs.map { job ->
            QueueCardIdentity.Identity(
                "podcast", job.id, null, null,
            )
        },
    ).forEachIndexed { index, key ->
        podcastKeyByJob[podcastJobs[index]] = "podcast-$key"
    }
    val visibleCardCount = visibleWaiting.size +
        visibleHeld.size + visiblePodcast.size +
        visibleSnapshots(snapshots).size
    val failedGroups = DownloadQueueUx.failedGroups(jobs)
    val failedByCategory = DownloadQueueUx.failedByCategory(jobs)
    val clipboard = LocalClipboardManager.current
    var queueFeedback by remember { mutableStateOf<String?>(null) }
    // v4.62 slice B confirmations: duplicate retry and
    // incomplete-file delete each wait for the user's yes.
    var pendingDuplicateRetry by remember {
        mutableStateOf<Pair<DownloadQueue.Snapshot, String>?>(null)
    }
    var pendingPartialDelete by remember {
        mutableStateOf<DownloadQueue.Snapshot?>(null)
    }
    var politeAnnouncement by remember { mutableStateOf("") }
    var assertiveAnnouncement by remember { mutableStateOf("") }
    var previousJobs by remember {
        mutableStateOf<List<DownloadQueueUx.Job>?>(null)
    }
    val categoryLabels = mapOf<ContentCategory?, String>(
        ContentCategory.SONGS to
            stringResource(R.string.category_songs),
        ContentCategory.NAAT to
            stringResource(R.string.category_naat),
        ContentCategory.QAWWALI to
            stringResource(R.string.category_qawwali),
        null to stringResource(R.string.downloads_category_auto),
    )
    val announceDoneTemplate =
        stringResource(R.string.downloads_announce_done, 0, "")
    val announceFailedTemplate =
        stringResource(R.string.downloads_announce_failed, 0, "")
    fun announceText(
        template: String,
        counts: Map<ContentCategory?, Int>,
    ): String {
        val detail = counts.entries.joinToString(", ") { (cat, n) ->
            "${categoryLabels[cat]} $n"
        }
        return template
            .replaceFirst("0", counts.values.sum().toString())
            .replace(Regex(":\\s*$"), ": $detail")
    }
    LaunchedEffect(jobs) {
        val event = QueueAnnouncementPolicy.diff(previousJobs, jobs)
        if (event.doneByCategory.isNotEmpty()) {
            politeAnnouncement = announceText(
                announceDoneTemplate, event.doneByCategory,
            )
        }
        if (event.failedByCategory.isNotEmpty()) {
            assertiveAnnouncement = announceText(
                announceFailedTemplate, event.failedByCategory,
            )
        }
        previousJobs = jobs
    }

    fun diagnosisFor(job: DownloadQueue.Snapshot): DownloadRepair.Diagnosis {
        val error = job.state as? DownloadState.Error
        return DownloadRepair.diagnose(
            owner = job.owner,
            url = job.url,
            category = job.category,
            message = error?.message,
            details = error?.details,
        )
    }

    // v4.62 slice B: Songs-only recovery plan for a failed
    // card (quality/section, duplicate, resume, partial).
    fun recoveryPlanFor(
        job: DownloadQueue.Snapshot,
    ): SongsFailedRecovery.Plan? =
        SongsFailedRecovery.plan(
            owner = job.owner,
            url = job.url,
            category = job.category,
            options = job.options,
            retryable = diagnosisFor(job).retryable,
            others = snapshots.filter { it !== job }.map {
                SongsFailedRecovery.OtherJob(
                    it.owner, it.url, it.category, it.status,
                )
            },
        )

    // Grouped retry only enqueues jobs the Repair Center calls
    // retryable; private/geo/removed links are never re-queued.
    // A Songs job whose duplicate check needs confirmation is
    // also held out of every bulk retry: it stays on its card
    // for the user's own yes, never queued silently.
    fun retryableIn(
        group: List<DownloadQueueUx.Job>,
    ): List<DownloadQueue.Snapshot> =
        group.mapNotNull { wanted ->
            // Pair identity (v3.39): same link, different
            // category/options is a different job.
            failed.firstOrNull {
                it.owner == wanted.owner && it.url == wanted.url &&
                    it.category == wanted.category &&
                    it.options == wanted.options
            }
        }.filter {
            diagnosisFor(it).retryable &&
                recoveryPlanFor(it)
                    ?.needsDuplicateConfirm != true
        }

    // Honest retry counts (v3.44): only the variant that can
    // enqueue now counts; the other pair row stays for later.
    fun retryNowCount(
        group: List<DownloadQueueUx.Job>,
    ): Int = DownloadQueueUx.retryNowSelection(
        retryableIn(group).map {
            DownloadQueueUx.Job(
                it.owner, it.url, it.status, it.category, it.options,
            )
        },
        emptySet(),
    ).size

    val retryableCount = failedGroups.values.sumOf { retryNowCount(it) }

    // Section titles / labels are read here (composable scope); the
    // local section() below runs in LazyListScope, not composable.
    val activeTitle = stringResource(R.string.downloads_active)
    val queuedTitle = stringResource(R.string.downloads_queued)
    val failedTitle = stringResource(R.string.downloads_failed)
    val finishedTitle = stringResource(R.string.downloads_finished)
    val ownerLabels = mapOf(
        "youtube" to stringResource(R.string.downloads_owner_youtube),
        "facebook" to stringResource(R.string.downloads_owner_facebook),
        "tiktok" to stringResource(R.string.downloads_owner_tiktok),
    )
    val statusLabels = mapOf(
        DownloadQueue.JobStatus.ACTIVE to activeTitle,
        DownloadQueue.JobStatus.QUEUED to queuedTitle,
        DownloadQueue.JobStatus.FAILED to failedTitle,
        DownloadQueue.JobStatus.DONE to
            stringResource(R.string.downloads_done),
        DownloadQueue.JobStatus.CANCELLED to
            stringResource(R.string.downloads_cancelled),
    )

    fun retrySnapshots(targets: List<DownloadQueue.Snapshot>) {
        if (targets.isEmpty()) return
        // Only jobs that can really enqueue now (v3.44):
        // enqueue refuses a second live copy of one link, so
        // submitting both pair variants — or a link already
        // active/queued — used to drop the refused row from
        // history and lose that retry. Unselected rows stay.
        // v4.28: busy is exact pair identity.
        val busyPairs = snapshots.filter {
            it.status == DownloadQueue.JobStatus.ACTIVE ||
                it.status == DownloadQueue.JobStatus.QUEUED
        }.map {
            listOf(it.owner, it.url, it.category?.name, it.options)
        }.toSet()
        val selected = DownloadQueueUx.retryNowSelection(
            targets.filter {
                listOf(
                    it.owner, it.url,
                    it.category?.name, it.options,
                ) !in busyPairs
            }.map {
                DownloadQueueUx.Job(
                    it.owner, it.url, it.status,
                    it.category, it.options,
                )
            },
            emptySet(),
        )
        val chosen = targets.filter { target ->
            selected.any {
                it.owner == target.owner && it.url == target.url &&
                    it.category == target.category &&
                    it.options == target.options
            }
        }
        if (chosen.isEmpty()) return
        queueFeedback = "retrying:${chosen.size}"
        // Drop the stale failed rows first so a second tap (or the
        // same link in two groups) can never enqueue it twice.
        DownloadQueue.removeHistoryForRetry(chosen)
        chosen.forEach(onRetry)
    }

    /**
     * One Repair Center variant: the history row is dropped by the
     * ORIGINAL owner+URL, then the same snapshot is retried with
     * the variant URL — category, options and owner ride along
     * unchanged (identity preserved). v4.49 Enh 2: when the exact
     * variant pair is already active/queued the submit would be
     * refused as already-queued, so the failed row stays exactly
     * as it is and the feedback says why — the retry is never
     * lost with its history. Otherwise submit once, as before.
     */
    fun retryVariant(job: DownloadQueue.Snapshot, variantUrl: String) {
        if (DownloadQueueUx.variantRetryBusy(
                jobs, job.owner, variantUrl,
                job.category, job.options,
            )
        ) {
            queueFeedback = "variantbusy:1"
            return
        }
        DownloadQueue.removeHistoryForRetry(listOf(job))
        onRetry(job.copy(url = variantUrl))
    }

    // Read here (composable scope); section() below runs in
    // LazyListScope and cannot read composition locals.
    val queueColumns = ResponsiveLayout.gridColumns(
        LocalConfiguration.current.screenWidthDp,
    )
    LazyColumn(
        state = queueListState,
        modifier = modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(R.string.downloads_title),
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.semantics { heading() },
                )
                // Always-composed live hosts (v4.00).
                LiveStatusText(politeAnnouncement)
                LiveStatusText(assertiveAnnouncement, assertive = true)
                queueFeedback?.let { feedback ->
                    val count = feedback.substringAfter(':')
                        .toIntOrNull() ?: 0
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .background(
                                MaterialTheme.colorScheme.inverseSurface,
                            )
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement =
                            Arrangement.SpaceBetween,
                    ) {
                        Text(
                            if (feedback.startsWith("movedfront:")) {
                                stringResource(
                                    R.string
                                        .downloads_feedback_moved_front,
                                )
                            } else if (
                                feedback.startsWith(
                                    "partialdeleted:",
                                )
                            ) {
                                stringResource(
                                    R.string
                                        .songs_recovery_partial_deleted,
                                    count,
                                )
                            } else if (
                                feedback.startsWith("partialnone:")
                            ) {
                                stringResource(
                                    R.string
                                        .songs_recovery_partial_none,
                                )
                            } else if (
                                feedback.startsWith("variantbusy:")
                            ) {
                                // v4.49 Enh 2: variant pair
                                // already busy; the failed
                                // copy stayed, say so.
                                stringResource(
                                    R.string
                                        .downloads_feedback_variant_busy,
                                )
                            } else {
                                stringResource(
                                    when {
                                        feedback.startsWith(
                                            "cancelled:",
                                        ) -> R.string
                                            .downloads_feedback_cancelled_queued
                                        feedback.startsWith(
                                            "heldcancelled:",
                                        ) -> R.string
                                            .downloads_feedback_held_cancelled
                                        else -> R.string
                                            .downloads_feedback_retrying
                                    },
                                    count,
                                )
                            },
                            color = MaterialTheme.colorScheme
                                .inverseOnSurface,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { queueFeedback = null }) {
                            Text(
                                stringResource(
                                    R.string.downloads_feedback_dismiss,
                                ),
                                color = MaterialTheme.colorScheme
                                    .inverseOnSurface,
                            )
                        }
                    }
                }
            }
        }
        if (snapshots.isEmpty() && waitingJobs.isEmpty() &&
            heldJobs.isEmpty() && podcastJobs.isEmpty() &&
            subscriptionSummary.total == 0 &&
            corruptLineCount == 0 && heldRefusedCount == 0 &&
            pendingPublishOverflow == 0
        ) {
            item { Text(stringResource(R.string.downloads_empty)) }
        }
        if (active.isNotEmpty() || queued.isNotEmpty() ||
            waitingJobs.isNotEmpty() || heldJobs.isNotEmpty() ||
            podcastJobs.isNotEmpty()
        ) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            stringResource(
                                R.string.downloads_summary_counts,
                                summary.activeCount,
                                summary.queuedCount,
                            ),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        // v4.34 network badge chip: the real
                        // connection, so a Wi-Fi/budget wait
                        // explains itself. Offline is never
                        // labelled mobile.
                        val badgeLabel = stringResource(
                            when (networkBadge) {
                                NetworkBadge.OFFLINE -> R.string
                                    .downloads_network_offline
                                NetworkBadge.LIMITED -> R.string
                                    .downloads_network_limited
                                NetworkBadge.WIFI_UNMETERED ->
                                    R.string
                                        .downloads_network_wifi_unmetered
                                NetworkBadge.WIFI_METERED ->
                                    R.string
                                        .downloads_network_wifi_metered
                                NetworkBadge.MOBILE_METERED ->
                                    R.string
                                        .downloads_network_mobile_metered
                                NetworkBadge.MOBILE_UNMETERED ->
                                    R.string
                                        .downloads_network_mobile_unmetered
                                NetworkBadge.ETHERNET -> R.string
                                    .downloads_network_ethernet
                                NetworkBadge.UNKNOWN -> R.string
                                    .downloads_network_unknown
                            },
                        )
                        Row(
                            modifier = Modifier
                                .background(
                                    MaterialTheme.colorScheme
                                        .primaryContainer,
                                    MaterialTheme.shapes.small,
                                )
                                .padding(
                                    horizontal = 10.dp,
                                    vertical = 4.dp,
                                )
                                .semantics {
                                    stateDescription = badgeLabel
                                },
                        ) {
                            Text(
                                badgeLabel,
                                style = MaterialTheme.typography
                                    .labelMedium,
                                color = MaterialTheme.colorScheme
                                    .onPrimaryContainer,
                            )
                        }
                        // v4.34 cancel all queued only; the
                        // running download keeps going.
                        if (queued.isNotEmpty()) {
                            OutlinedButton(
                                onClick = {
                                    showCancelQueuedConfirm = true
                                },
                            ) {
                                Text(
                                    stringResource(
                                        R.string
                                            .downloads_cancel_all_queued,
                                        queued.size,
                                    ),
                                )
                            }
                        }
                        if (waitingJobs.isNotEmpty()) {
                            Text(
                                stringResource(
                                    R.string.downloads_waiting_count,
                                    waitingJobs.size,
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        if (heldJobs.isNotEmpty()) {
                            // Bulk held cancel (v4.37):
                            // saved held links only; the
                            // waiting/active/queued jobs
                            // are untouched.
                            OutlinedButton(
                                onClick = {
                                    showCancelHeldConfirm = true
                                },
                            ) {
                                Text(
                                    stringResource(
                                        R.string
                                            .downloads_cancel_all_held,
                                        heldJobs.size,
                                    ),
                                )
                            }
                            Text(
                                stringResource(
                                    R.string.downloads_held_saved_count,
                                    heldJobs.size,
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        if (podcastJobs.isNotEmpty()) {
                            Text(
                                stringResource(
                                    R.string.downloads_podcast_counts,
                                    podcastCounts.downloading,
                                    podcastCounts.queued,
                                    podcastCounts.waiting,
                                    podcastCounts.failed,
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            // Cap-held is inside waiting
                            // (v4.36); name its share so the
                            // waiting count never hides it.
                            if (podcastCounts.capHeld > 0) {
                                Text(
                                    stringResource(
                                        R.string
                                            .downloads_podcast_cap_held_count,
                                        podcastCounts.capHeld,
                                    ),
                                    style = MaterialTheme
                                        .typography.bodySmall,
                                    color = MaterialTheme
                                        .colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        val estimated = summary.estimatedTotalBytes
                        if (estimated != null) {
                            Text(
                                stringResource(
                                    R.string.downloads_estimated_total,
                                    formatFileSize(estimated),
                                    formatFileSize(summary.downloadedBytes),
                                    formatFileSize(
                                        summary.estimatedRemainingBytes ?: 0L,
                                    ),
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        // Waiting + held-saved sizes are unknown
                        // too (v3.44), and so are podcast episode
                        // sizes (v3.45); count them honestly.
                        val unknownSizes = summary.unknownSizeCount +
                            waitingJobs.size + heldJobs.size +
                            podcastCounts.unknownSize
                        if (unknownSizes > 0) {
                            Text(
                                stringResource(
                                    R.string.downloads_estimated_unknown,
                                    unknownSizes,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
        // Category filter chips (v4.38): shown only when
        // more than one bucket really has cards, so a
        // single-section queue stays uncluttered. Counts
        // are cards each chip would show; bulk counts in
        // the summary above stay total (display-only).
        val nonEmptyBuckets = filterCounts.count {
            (filter, count) ->
            filter != DownloadQueueUx.CategoryFilter.ALL &&
                count > 0
        }
        if (nonEmptyBuckets > 1) {
            item(key = "queue-category-filter") {
                val allLabel = stringResource(
                    R.string.downloads_filter_all,
                )
                val podcastLabel = stringResource(
                    R.string.tab_podcast,
                )
                val themeConfig = LocalThemeStudioConfig.current
                val themeDark = LocalThemeDark.current
                // Selected category chip visible (v4.45):
                // shared row over the chips actually shown
                // (empty buckets stay hidden, as before);
                // the queue list already pads 16dp, so the
                // row adds no horizontal padding of its own.
                val visibleFilters = DownloadQueueUx
                    .CategoryFilter.entries.filter { filter ->
                        filter == DownloadQueueUx
                            .CategoryFilter.ALL ||
                            (filterCounts[filter] ?: 0) > 0
                    }
                SelectedChipScrollRow(
                    selectedIndex = visibleFilters
                        .indexOf(categoryFilter)
                        .coerceAtLeast(0),
                    topPadding = 0.dp,
                    bottomPadding = 0.dp,
                    horizontalPadding = 0.dp,
                ) { chipModifier ->
                    visibleFilters.forEachIndexed {
                            index, filter ->
                            val count = filterCounts[filter] ?: 0
                            val label = when (filter) {
                                DownloadQueueUx
                                    .CategoryFilter.ALL -> allLabel
                                DownloadQueueUx
                                    .CategoryFilter.SONGS ->
                                    categoryLabels[
                                        ContentCategory.SONGS
                                    ] ?: allLabel
                                DownloadQueueUx
                                    .CategoryFilter.NAAT ->
                                    categoryLabels[
                                        ContentCategory.NAAT
                                    ] ?: allLabel
                                DownloadQueueUx
                                    .CategoryFilter.QAWWALI ->
                                    categoryLabels[
                                        ContentCategory.QAWWALI
                                    ] ?: allLabel
                                DownloadQueueUx
                                    .CategoryFilter.AUTO ->
                                    categoryLabels[null]
                                        ?: allLabel
                                DownloadQueueUx
                                    .CategoryFilter.PODCAST ->
                                    podcastLabel
                            }
                            val sectionCategory = when (filter) {
                                DownloadQueueUx
                                    .CategoryFilter.SONGS ->
                                    ContentCategory.SONGS
                                DownloadQueueUx
                                    .CategoryFilter.NAAT ->
                                    ContentCategory.NAAT
                                DownloadQueueUx
                                    .CategoryFilter.QAWWALI ->
                                    ContentCategory.QAWWALI
                                else -> null
                            }
                            val chipColors = sectionCategory
                                ?.let { cat ->
                                    val (container, onContainer, _) =
                                        ThemeStudio.sectionColors(
                                            themeConfig,
                                            cat,
                                            systemDark = themeDark,
                                        )
                                    FilterChipDefaults
                                        .filterChipColors(
                                            selectedContainerColor =
                                                Color(container),
                                            selectedLabelColor =
                                                Color(onContainer),
                                        )
                                } ?: FilterChipDefaults
                                .filterChipColors()
                            FilterChip(
                                selected =
                                    categoryFilter == filter,
                                onClick = {
                                    categoryFilter = filter
                                },
                                label = {
                                    Text("$label ($count)")
                                },
                                colors = chipColors,
                                modifier = chipModifier(index),
                            )
                    }
                }
            }
            if (categoryFilter !=
                DownloadQueueUx.CategoryFilter.ALL &&
                visibleCardCount == 0
            ) {
                item(key = "queue-category-filter-empty") {
                    Text(
                        stringResource(
                            R.string.downloads_filter_empty,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
            }
        }
        podcastStorageBanner?.let { banner ->
            item(key = "podcast-storage-banner") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement =
                            Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            stringResource(
                                R.string
                                    .pc_storage_auto_paused_title,
                            ),
                            style = MaterialTheme.typography
                                .titleMedium,
                            modifier = Modifier.semantics {
                                heading()
                            },
                        )
                        Text(
                            stringResource(
                                R.string
                                    .pc_storage_auto_paused_body,
                                banner.freeMb,
                                banner.haltedAutoCount,
                            ),
                            style = MaterialTheme.typography
                                .bodyMedium,
                        )
                    }
                }
            }
        }
        if (subscriptionSummary.total > 0) {
            item(key = "podcast-subscription-checks") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement =
                            Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            stringResource(
                                R.string.downloads_subs_title,
                            ),
                            style = MaterialTheme.typography
                                .titleMedium,
                            modifier = Modifier.semantics {
                                heading()
                            },
                        )
                        Text(
                            stringResource(
                                R.string.downloads_subs_counts,
                                subscriptionSummary.total,
                                subscriptionSummary.failed,
                                subscriptionSummary.due,
                                subscriptionSummary.never,
                            ),
                            style = MaterialTheme.typography
                                .bodyMedium,
                        )
                        Text(
                            text = when {
                                subscriptionChecking ->
                                    subscriptionCheckingLabel
                                        ?: stringResource(
                                            R.string.pc_subs_checking,
                                        )
                                subscriptionSummary.due > 0 ->
                                    stringResource(
                                        R.string.pc_subs_check_due,
                                    )
                                subscriptionSummary.nextCheckMs > 0 ->
                                    stringResource(
                                        R.string.pc_subs_next_check,
                                        java.text.DateFormat
                                            .getDateTimeInstance(
                                                java.text.DateFormat
                                                    .SHORT,
                                                java.text.DateFormat
                                                    .SHORT,
                                                EffectiveAppLanguage
                                                    .locale(),
                                            ).format(
                                                java.util.Date(
                                                    subscriptionSummary
                                                        .nextCheckMs,
                                                ),
                                            ),
                                    )
                                else -> stringResource(
                                    R.string.pc_subs_check_due,
                                )
                            },
                            style = MaterialTheme.typography
                                .bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        OutlinedButton(
                            onClick = onCheckSubscriptions,
                            enabled = !subscriptionChecking,
                        ) {
                            Text(
                                stringResource(
                                    if (subscriptionChecking) {
                                        R.string.pc_subs_checking
                                    } else {
                                        R.string.pc_subs_check_now
                                    },
                                ),
                            )
                        }
                    }
                }
            }
        }
        // Gate-held jobs from EVERY engine (v3.43): a held
        // Facebook/TikTok job used to be invisible here.
        visibleWaiting.forEach { waiting ->
            item(
                key = waitingKeyByJob[waiting]
                    ?: "waiting-${waiting.url}",
            ) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        // Card title (v4.57): the known
                        // Search title big, URL small
                        // under it; no known title falls
                        // back to the URL as the title —
                        // a name is never guessed. The
                        // gate truth stays as the small
                        // overline + body below.
                        val waitingLabel = HeldJobLabel
                            .clean(waiting.heldLabel)
                        val waitingCardTitle = HeldJobLabel
                            .displayTitle(
                                waiting.heldLabel,
                                waiting.url,
                            )
                        // Merged TalkBack label (v4.45):
                        // title + gate + section. A known
                        // song title is spoken; the URL
                        // fallback is not spelled out —
                        // Copy link names it instead.
                        val waitingTitle = stringResource(
                            when (waiting.gate) {
                                WaitingJobs.Gate.WIFI ->
                                    R.string.queued_wifi_title
                                WaitingJobs.Gate.BUDGET ->
                                    R.string.queued_budget_title
                                WaitingJobs.Gate.SCHEDULE ->
                                    R.string.queued_schedule_title
                            },
                        )
                        val waitingTalkBack = QueueCardIdentity
                            .talkBackLabel(
                                title = waitingLabel?.let {
                                    LibrarySearchText
                                        .bidiIsolate(it)
                                } ?: waitingTitle,
                                statusLabel = listOfNotNull(
                                    // Gate truth rides here
                                    // only when the song
                                    // title took the title
                                    // slot; otherwise it IS
                                    // the title, spoken once.
                                    waitingTitle.takeIf {
                                        waitingLabel != null
                                    },
                                    ownerLabels[waiting.owner],
                                ).filter { it.isNotBlank() }
                                    .joinToString(". "),
                                sectionLabel = categoryLabels[
                                    waiting.category
                                ].orEmpty(),
                            )
                        Column(
                            verticalArrangement =
                                Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .clearAndSetSemantics {
                                    contentDescription =
                                        waitingTalkBack
                                    heading()
                                },
                        ) {
                            Text(
                                waitingTitle,
                                style = MaterialTheme.typography
                                    .labelMedium,
                                color = MaterialTheme.colorScheme
                                    .primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                waitingCardTitle,
                                style = MaterialTheme.typography
                                    .titleMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (waitingLabel != null) {
                                Text(
                                    waiting.url,
                                    style = MaterialTheme
                                        .typography.bodySmall,
                                    color = MaterialTheme
                                        .colorScheme
                                        .onSurfaceVariant,
                                    maxLines = 1,
                                    overflow =
                                        TextOverflow.Ellipsis,
                                )
                            }
                        }
                        QueueCardLabelText(
                            owner = waiting.owner,
                            options = waiting.options,
                            category = waiting.category,
                        )
                        Text(
                            stringResource(
                                when (waiting.gate) {
                                    WaitingJobs.Gate.WIFI -> R.string
                                        .downloads_wifi_waiting_body
                                    WaitingJobs.Gate.BUDGET -> R.string
                                        .downloads_budget_waiting_body
                                    WaitingJobs.Gate.SCHEDULE ->
                                        if (waiting.scheduleReason ==
                                            ScheduleWaitReason
                                                .NEVER_ALLOWED
                                        ) {
                                            R.string
                                                .queued_schedule_reason_never
                                        } else {
                                            R.string
                                                .downloads_schedule_waiting_body
                                        }
                                },
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        FlowRow(
                            horizontalArrangement =
                                Arrangement.spacedBy(8.dp),
                            verticalArrangement =
                                Arrangement.spacedBy(8.dp),
                        ) {
                            // Named by owner + section (v4.45),
                            // never the full URL.
                            val waitingName =
                                LibrarySearchText.bidiIsolate(
                                    waitingTalkBack,
                                )
                            val waitingCopyName =
                                stringResource(
                                    R.string
                                        .downloads_a11y_copy_link,
                                    waitingName,
                                )
                            val waitingDownloadName =
                                stringResource(
                                    R.string
                                        .downloads_a11y_download_now,
                                    waitingName,
                                )
                            val waitingCancelName =
                                stringResource(
                                    R.string
                                        .downloads_a11y_cancel,
                                    waitingName,
                                )
                            Button(
                                onClick = {
                                    onDownloadWaitingNow(waiting)
                                },
                                modifier = Modifier.semantics {
                                    contentDescription =
                                        waitingDownloadName
                                },
                            ) {
                                Text(
                                    stringResource(
                                        R.string.download_now_anyway,
                                    ),
                                )
                            }
                            OutlinedButton(
                                onClick = {
                                    onCancelWaiting(waiting)
                                },
                                modifier = Modifier.semantics {
                                    contentDescription =
                                        waitingCancelName
                                },
                            ) {
                                Text(
                                    stringResource(
                                        R.string.downloads_wifi_cancel,
                                    ),
                                )
                            }
                            // Copy link (v4.45): every card,
                            // 48dp, named without the URL.
                            OutlinedButton(
                                onClick = {
                                    clipboard.setText(
                                        AnnotatedString(waiting.url),
                                    )
                                },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .semantics {
                                        contentDescription =
                                            waitingCopyName
                                    },
                            ) {
                                Text(
                                    stringResource(
                                        R.string.repair_copy_link,
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        }
        // Saved held-overflow links (v3.44): behind a held or
        // running job, previously invisible here. Each card
        // carries its own category + snapshot label, and its
        // buttons act on exactly that pair.
        visibleHeld.forEach { (heldIndex, held) ->
            item(
                key = heldKeyByJob[held] ?: "held-${held.url}",
            ) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        // Card title (v4.57): known title
                        // big, URL small and selectable
                        // under it; an old saved line
                        // with no label falls back to
                        // the URL as its title. Saved
                        // truth + held number stay as
                        // the small overline lines.
                        val heldLabel = HeldJobLabel
                            .clean(held.heldLabel)
                        val heldCardTitle = HeldJobLabel
                            .displayTitle(
                                held.heldLabel, held.url,
                            )
                        // Merged TalkBack label (v4.45):
                        // known title (or saved title)
                        // + held number + section, never
                        // the full URL spelled out. The
                        // number also names this card's
                        // buttons uniquely.
                        val heldTitle = stringResource(
                            R.string.downloads_held_saved_title,
                        )
                        val heldNumberText = stringResource(
                            R.string.downloads_held_number,
                            heldIndex + 1,
                            heldJobs.size,
                        )
                        val heldTalkBack = QueueCardIdentity
                            .talkBackLabel(
                                title = heldLabel?.let {
                                    LibrarySearchText
                                        .bidiIsolate(it)
                                } ?: heldTitle,
                                statusLabel = listOfNotNull(
                                    heldTitle.takeIf {
                                        heldLabel != null
                                    },
                                    heldNumberText,
                                ).joinToString(". "),
                                sectionLabel = categoryLabels[
                                    held.category
                                ].orEmpty(),
                            )
                        Column(
                            verticalArrangement =
                                Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .clearAndSetSemantics {
                                    contentDescription =
                                        heldTalkBack
                                    heading()
                                },
                        ) {
                            Text(
                                heldTitle,
                                style = MaterialTheme.typography
                                    .labelMedium,
                                color = MaterialTheme.colorScheme
                                    .primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                heldCardTitle,
                                style = MaterialTheme.typography
                                    .titleMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            // Held number (v4.38): this link's
                            // place in the whole saved list —
                            // the filter never renumbers it.
                            Text(
                                heldNumberText,
                                style = MaterialTheme.typography
                                    .bodySmall,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                            )
                        }
                        // Selectable URL (v4.38): long-press
                        // selects; Copy below gives the
                        // whole link even when it ellipsises.
                        // With no known label the URL is
                        // already the card title above, so
                        // it is not repeated small.
                        if (heldLabel != null) {
                            SelectionContainer {
                                Text(
                                    held.url,
                                    style = MaterialTheme
                                        .typography.bodySmall,
                                    color = MaterialTheme
                                        .colorScheme
                                        .onSurfaceVariant,
                                    maxLines = 2,
                                    overflow =
                                        TextOverflow.Ellipsis,
                                )
                            }
                        }
                        QueueCardLabelText(
                            owner = held.owner,
                            options = held.options,
                            category = held.category,
                        )
                        Text(
                            stringResource(
                                R.string.downloads_held_saved_body,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        // Held reason + waiting age (v4.36):
                        // why it waits and how long so far.
                        // No ETA is promised — gates open
                        // when they open. An old saved line
                        // with no reason/age shows neither,
                        // never an invented one.
                        val heldReason = held.heldGate?.let { gate ->
                            stringResource(
                                when (gate) {
                                    DownloadQueueUx.HeldGate.WIFI ->
                                        R.string
                                            .downloads_held_reason_wifi
                                    DownloadQueueUx.HeldGate.BUDGET ->
                                        R.string
                                            .downloads_held_reason_budget
                                    DownloadQueueUx.HeldGate.SCHEDULE ->
                                        R.string
                                            .downloads_held_reason_schedule
                                },
                            )
                        }
                        val heldAgeText = DownloadQueueUx.heldAge(
                            System.currentTimeMillis(),
                            held.heldAtMs,
                        )?.let { age ->
                            when (age) {
                                DownloadQueueUx.HeldAge.JustNow ->
                                    stringResource(
                                        R.string
                                            .downloads_held_age_just_now,
                                    )
                                is DownloadQueueUx.HeldAge.Minutes ->
                                    stringResource(
                                        R.string
                                            .downloads_held_age_minutes,
                                        age.minutes,
                                    )
                                is DownloadQueueUx.HeldAge
                                    .HoursMinutes ->
                                    stringResource(
                                        R.string
                                            .downloads_held_age_hours_minutes,
                                        age.hours, age.minutes,
                                    )
                                is DownloadQueueUx.HeldAge.DaysHours ->
                                    stringResource(
                                        R.string
                                            .downloads_held_age_days_hours,
                                        age.days, age.hours,
                                    )
                            }
                        }
                        val heldReasonAge = listOfNotNull(
                            heldReason, heldAgeText,
                        ).joinToString(" · ")
                        if (heldReasonAge.isNotEmpty()) {
                            Text(
                                heldReasonAge,
                                style = MaterialTheme
                                    .typography.bodySmall,
                                color = MaterialTheme
                                    .colorScheme.onSurfaceVariant,
                            )
                        }
                        FlowRow(
                            horizontalArrangement =
                                Arrangement.spacedBy(8.dp),
                            verticalArrangement =
                                Arrangement.spacedBy(8.dp),
                        ) {
                            val heldName =
                                LibrarySearchText.bidiIsolate(
                                    heldTalkBack,
                                )
                            val heldStartName = stringResource(
                                R.string
                                    .downloads_a11y_start_saved,
                                heldName,
                            )
                            val heldCopyName = stringResource(
                                R.string
                                    .downloads_a11y_copy_link,
                                heldName,
                            )
                            val heldCancelName = stringResource(
                                R.string
                                    .downloads_a11y_cancel_saved,
                                heldName,
                            )
                            Button(
                                onClick = { onStartHeld(held) },
                                modifier = Modifier.semantics {
                                    contentDescription =
                                        heldStartName
                                },
                            ) {
                                Text(
                                    stringResource(
                                        R.string.download_now_anyway,
                                    ),
                                )
                            }
                            OutlinedButton(
                                onClick = {
                                    clipboard.setText(
                                        AnnotatedString(held.url),
                                    )
                                },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .semantics {
                                        contentDescription =
                                            heldCopyName
                                    },
                            ) {
                                Text(
                                    stringResource(
                                        R.string.repair_copy_link,
                                    ),
                                )
                            }
                            OutlinedButton(
                                onClick = { onCancelHeld(held) },
                                modifier = Modifier.semantics {
                                    contentDescription =
                                        heldCancelName
                                },
                            ) {
                                Text(
                                    stringResource(
                                        R.string.downloads_wifi_cancel,
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        }
        // Podcast queue work (v3.45): episodes were invisible
        // here, so this screen could say "empty" while an
        // episode waited for Wi-Fi / budget / schedule, was
        // queued behind another episode, was downloading, or
        // had failed. Each card names its own episode and gate;
        // Download Now Anyway exists only for schedule-held
        // episodes, exactly like the podcast tab, so Wi-Fi and
        // budget rules are never bypassed from here.
        if (visiblePodcast.isNotEmpty()) {
            item {
                Column(
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        stringResource(R.string.downloads_podcast_title),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.semantics { heading() },
                    )
                    // Dismiss every failed podcast card at
                    // once (v4.36); each episode returns to
                    // not-downloaded and its partial file
                    // stays for a later resume.
                    if (podcastCounts.failed > 1) {
                        OutlinedButton(
                            onClick = onPodcastDismissAllFailed,
                        ) {
                            Text(
                                stringResource(
                                    R.string
                                        .downloads_podcast_dismiss_all_failed,
                                    podcastCounts.failed,
                                ),
                            )
                        }
                    }
                }
            }
        }
        visiblePodcast.forEach { job ->
            item(
                key = podcastKeyByJob[job]
                    ?: "podcast-${job.id}",
            ) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        // Merged TalkBack label (v4.45): episode
                        // title + show + Podcast, never the URL
                        // shown under it.
                        val podcastTalkBack = QueueCardIdentity
                            .talkBackLabel(
                                title = LibrarySearchText
                                    .bidiIsolate(job.title),
                                statusLabel = job.show.ifBlank {
                                    stringResource(
                                        R.string
                                            .pc_episode_unknown_show,
                                    )
                                },
                                sectionLabel = stringResource(
                                    R.string.tab_podcast,
                                ),
                            )
                        Column(
                            verticalArrangement =
                                Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .clearAndSetSemantics {
                                    contentDescription =
                                        podcastTalkBack
                                },
                        ) {
                        Text(
                            job.title,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        // Podcast pill (v4.38): its own pill,
                        // never a Songs/Naat/Qawwali section.
                        Row(
                            horizontalArrangement =
                                Arrangement.spacedBy(8.dp),
                        ) {
                            CategoryPill(
                                QueueCardLabel.podcastPill(),
                            )
                            Text(
                                text = job.show.ifBlank {
                                    stringResource(
                                        R.string
                                            .pc_episode_unknown_show,
                                    )
                                },
                                style = MaterialTheme
                                    .typography.labelMedium,
                                color = MaterialTheme
                                    .colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = when (job.kind) {
                                PodcastQueueJobs.Kind.DOWNLOADING ->
                                    if (job.progressPercent >= 0) {
                                        stringResource(
                                            R.string.pc_status_downloading,
                                            job.progressPercent,
                                        )
                                    } else {
                                        stringResource(
                                            R.string
                                                .pc_status_downloading_unknown,
                                        )
                                    }
                                PodcastQueueJobs.Kind.QUEUED ->
                                    stringResource(
                                        R.string.pc_status_queued,
                                    )
                                PodcastQueueJobs.Kind.WAITING_WIFI ->
                                    stringResource(
                                        R.string.pc_status_waiting_wifi,
                                    )
                                PodcastQueueJobs.Kind.WAITING_BUDGET ->
                                    stringResource(
                                        R.string.pc_status_waiting_budget,
                                    )
                                PodcastQueueJobs.Kind.WAITING_SCHEDULE ->
                                    stringResource(
                                        R.string.pc_status_waiting_schedule,
                                    )
                                PodcastQueueJobs.Kind.CAP_HELD ->
                                    stringResource(
                                        R.string.podcast_cap_held,
                                    )
                                PodcastQueueJobs.Kind.FAILED ->
                                    stringResource(
                                        R.string.pc_status_failed,
                                    )
                            },
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        if (job.url.isNotBlank() &&
                            job.url != job.title
                        ) {
                            Text(
                                job.url,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        }
                        job.position?.let { position ->
                            Text(
                                stringResource(
                                    R.string.downloads_podcast_position,
                                    position,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                            )
                        }
                        // Priority Wi-Fi queue (v4.63 slice
                        // C): say why this card's number is
                        // where it is. Plain wrapping text,
                        // 360px-safe, no fixed width.
                        if (job.pinned) {
                            Text(
                                stringResource(
                                    R.string
                                        .v463c_wifi_queue_pinned,
                                ),
                                style = MaterialTheme.typography
                                    .bodySmall,
                                color = MaterialTheme.colorScheme
                                    .primary,
                            )
                        } else if (job.wifiPriority) {
                            Text(
                                stringResource(
                                    R.string
                                        .v463c_wifi_queue_priority,
                                ),
                                style = MaterialTheme.typography
                                    .bodySmall,
                                color = MaterialTheme.colorScheme
                                    .primary,
                            )
                        }
                        if (job.autoWifiOnly &&
                            job.kind ==
                            PodcastQueueJobs.Kind.WAITING_WIFI
                        ) {
                            Text(
                                stringResource(
                                    R.string.downloads_podcast_auto_wifi,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                            )
                        }
                        val bodyRes = when (job.kind) {
                            PodcastQueueJobs.Kind.QUEUED ->
                                R.string.downloads_podcast_queued_body
                            PodcastQueueJobs.Kind.WAITING_WIFI ->
                                R.string.downloads_podcast_wifi_body
                            PodcastQueueJobs.Kind.WAITING_BUDGET ->
                                R.string.downloads_podcast_budget_body
                            PodcastQueueJobs.Kind.WAITING_SCHEDULE ->
                                if (job.scheduleReason ==
                                    ScheduleWaitReason
                                        .NEVER_ALLOWED
                                ) {
                                    R.string
                                        .queued_schedule_reason_never
                                } else {
                                    R.string
                                        .downloads_podcast_schedule_body
                                }
                            PodcastQueueJobs.Kind.CAP_HELD ->
                                R.string
                                    .downloads_podcast_cap_held_body
                            PodcastQueueJobs.Kind.FAILED ->
                                R.string.downloads_podcast_failed_body
                            PodcastQueueJobs.Kind.DOWNLOADING -> null
                        }
                        bodyRes?.let { res ->
                            Text(
                                stringResource(res),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        if (job.kind ==
                            PodcastQueueJobs.Kind.DOWNLOADING
                        ) {
                            if (job.progressPercent >= 0) {
                                LinearProgressIndicator(
                                    progress = {
                                        job.progressPercent / 100f
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            } else {
                                LinearProgressIndicator(
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                        FlowRow(
                            horizontalArrangement =
                                Arrangement.spacedBy(8.dp),
                            verticalArrangement =
                                Arrangement.spacedBy(8.dp),
                        ) {
                            val episodeName =
                                LibrarySearchText.bidiIsolate(
                                    job.title,
                                )
                            val podcastDownloadName =
                                stringResource(
                                    R.string
                                        .downloads_a11y_download_now,
                                    episodeName,
                                )
                            val podcastRetryName =
                                stringResource(
                                    R.string
                                        .downloads_a11y_retry,
                                    episodeName,
                                )
                            val podcastMoveName =
                                stringResource(
                                    R.string
                                        .downloads_a11y_move_front,
                                    episodeName,
                                )
                            val podcastCapName =
                                stringResource(
                                    R.string
                                        .downloads_a11y_podcast_cap_cancel,
                                    episodeName,
                                )
                            val podcastCancelName =
                                stringResource(
                                    R.string
                                        .downloads_a11y_podcast_cancel,
                                    episodeName,
                                )
                            val podcastDismissName =
                                stringResource(
                                    R.string
                                        .downloads_a11y_podcast_dismiss,
                                    episodeName,
                                )
                            if (job.canDownloadNowAnyway) {
                                Button(
                                    onClick = {
                                        onPodcastDownloadNowAnyway(
                                            job.id,
                                        )
                                    },
                                    modifier = Modifier.semantics {
                                        contentDescription =
                                            podcastDownloadName
                                    },
                                ) {
                                    Text(
                                        stringResource(
                                            R.string.download_now_anyway,
                                        ),
                                    )
                                }
                            }
                            if (job.canRetry) {
                                Button(
                                    onClick = {
                                        onPodcastRetry(job.id)
                                    },
                                    modifier = Modifier.semantics {
                                        contentDescription =
                                            podcastRetryName
                                    },
                                ) {
                                    Text(
                                        stringResource(
                                            R.string.downloads_retry,
                                        ),
                                    )
                                }
                            }
                            // Move to front (v4.38): a queued
                            // episode that is not already the
                            // first queued one. Gates and
                            // status are the manager's rules,
                            // unchanged by this tap.
                            val queuedIndex = podcastJobs
                                .filter {
                                    it.kind ==
                                        PodcastQueueJobs.Kind.QUEUED
                                }
                                .indexOfFirst { it.id == job.id }
                            // v4.63 slice C: no move-to-front
                            // promise the priority order
                            // would not keep — pinned rows
                            // follow pin tartib and auto
                            // Wi-Fi rows follow zyada-suna
                            // show; already-first hides too.
                            if (!job.pinned &&
                                !job.wifiPriority &&
                                job.position != 1 &&
                                DownloadQueueUx
                                    .showPodcastMoveToFront(
                                        isQueued = job.kind ==
                                            PodcastQueueJobs
                                                .Kind.QUEUED,
                                        queuedIndex = queuedIndex,
                                    )
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        com.offerpk
                                            .musicdownloader.download
                                            .PodcastDownloadManager
                                            .moveQueuedEpisodeToFront(job.id)
                                        queueFeedback =
                                            "movedfront:0"
                                    },
                                    modifier = Modifier.semantics {
                                        contentDescription =
                                            podcastMoveName
                                    },
                                ) {
                                    Text(
                                        stringResource(
                                            R.string
                                                .downloads_move_to_front,
                                        ),
                                    )
                                }
                            }
                            if (job.cancelClearsMarkerOnly) {
                                // Cap-held: clears only the
                                // auto marker, episode stays.
                                OutlinedButton(
                                    onClick = {
                                        onPodcastCancelCapHeld(
                                            job.id,
                                        )
                                    },
                                    modifier = Modifier.semantics {
                                        contentDescription =
                                            podcastCapName
                                    },
                                ) {
                                    Text(
                                        stringResource(
                                            R.string
                                                .downloads_podcast_cap_held_cancel,
                                        ),
                                    )
                                }
                            } else if (job.canCancel) {
                                OutlinedButton(
                                    onClick = {
                                        onPodcastCancel(job.id)
                                    },
                                    modifier = Modifier.semantics {
                                        contentDescription =
                                            podcastCancelName
                                    },
                                ) {
                                    Text(
                                        stringResource(
                                            R.string.pc_cancel_download,
                                        ),
                                    )
                                }
                            }
                            if (job.canDismissFailed) {
                                OutlinedButton(
                                    onClick = {
                                        onPodcastDismissFailed(
                                            job.id,
                                        )
                                    },
                                    modifier = Modifier.semantics {
                                        contentDescription =
                                            podcastDismissName
                                    },
                                ) {
                                    Text(
                                        stringResource(
                                            R.string
                                                .downloads_podcast_clear_failed,
                                        ),
                                    )
                                }
                            }
                            // Copy link (v4.45): every card with
                            // a link, 48dp, named by episode.
                            if (job.url.isNotBlank()) {
                                val podcastCopyName =
                                    stringResource(
                                        R.string
                                            .downloads_a11y_copy_link,
                                        episodeName,
                                    )
                                OutlinedButton(
                                    onClick = {
                                        clipboard.setText(
                                            AnnotatedString(job.url),
                                        )
                                    },
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .semantics {
                                            contentDescription =
                                                podcastCopyName
                                        },
                                ) {
                                    Text(
                                        stringResource(
                                            R.string.repair_copy_link,
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        fun section(
            title: String,
            sectionJobs: List<DownloadQueue.Snapshot>,
            showTitle: Boolean = true,
        ) {
            if (sectionJobs.isEmpty()) return
            if (showTitle) {
                item {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.semantics { heading() },
                    )
                }
            }
            // v2.66: queue cards form a responsive grid (1 column
            // on a phone, 2-3 on a tablet); section order and
            // TalkBack order are unchanged.
            val rows = ResponsiveLayout.gridRows(sectionJobs, queueColumns)
            itemsIndexed(
                rows,
                // Identity only (v4.45): no section title,
                // no row index, no status in the key.
                key = { _, row ->
                    row.joinToString("|") { job ->
                        cardKeyBySnapshot[job]
                            ?: QueueCardIdentity.key(
                                QueueCardIdentity.Identity(
                                    job.owner, job.url,
                                    job.category?.name,
                                    job.options,
                                ),
                                0,
                            )
                    }
                },
            ) { _, row ->
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
              ) {
               row.forEach { job ->
                Card(modifier = Modifier.weight(1f)) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        // Title capped at 2 lines (v4.45) so a
                        // long title cannot push the actions
                        // off a 360dp card; TalkBack hears one
                        // merged label — title, status, section
                        // — never the full URL spelled out.
                        val cardTitle = when (val s = job.state) {
                            is DownloadState.Downloading -> s.title
                            is DownloadState.Done -> s.title
                            else -> job.label
                        }
                        val cardTalkBack = QueueCardIdentity
                            .talkBackLabel(
                                title = LibrarySearchText
                                    .bidiIsolate(cardTitle),
                                statusLabel =
                                    statusLabels[job.status]
                                        .orEmpty(),
                                sectionLabel =
                                    categoryLabels[job.category]
                                        .orEmpty(),
                            )
                        Column(
                            verticalArrangement =
                                Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .clearAndSetSemantics {
                                    contentDescription = cardTalkBack
                                },
                        ) {
                            Text(
                                text = cardTitle,
                                style = MaterialTheme.typography
                                    .bodyLarge,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${statusLabels[job.status]} · " +
                                    com.offerpk.musicdownloader.playback.BidiTitle.wrap(job.url),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        // Saved choice + category, visible for
                        // every source (v3.41): the label is the
                        // job's own snapshot, never a current
                        // tab/global choice. A job with no valid
                        // snapshot shows owner + category only;
                        // quality is never guessed. Category
                        // shows Auto when none was chosen, so
                        // Songs/Naat/Qawwali routing is clear.
                        QueueCardLabelText(
                            owner = job.owner,
                            options = job.options,
                            category = job.category,
                        )
                        (job.state as? DownloadState.Error)?.let { error ->
                            if (job.status == DownloadQueue.JobStatus.FAILED) {
                                Text(
                                    error.message,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                        if (job.status == DownloadQueue.JobStatus.FAILED) {
                            val diagnosis = diagnosisFor(job)
                            Text(
                                stringResource(R.string.repair_title),
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                repairCauseTitle(diagnosis.cause),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                repairCauseGuidance(diagnosis.cause),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                            )
                            diagnosis.category?.let { category ->
                                Text(
                                    stringResource(
                                        R.string.repair_category_kept,
                                        categoryLabel(category),
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant,
                                )
                            }
                            // v4.62 slice B, Songs only:
                            // quality+section kept, resume
                            // stated, duplicate check shown
                            // before any retry tap.
                            val recovery = recoveryPlanFor(job)
                            if (recovery != null) {
                                Text(
                                    if (recovery.quality ==
                                        SongsFailedRecovery
                                            .QualityKind.UNKNOWN
                                    ) {
                                        stringResource(
                                            R.string
                                                .songs_recovery_quality_unknown,
                                            categoryLabel(
                                                ContentCategory.SONGS,
                                            ),
                                        )
                                    } else {
                                        stringResource(
                                            R.string
                                                .songs_recovery_quality_kept,
                                            songsRecoveryQualityLabel(
                                                recovery.quality,
                                            ),
                                            categoryLabel(
                                                ContentCategory.SONGS,
                                            ),
                                        )
                                    },
                                    style = MaterialTheme
                                        .typography.bodySmall,
                                    color = MaterialTheme
                                        .colorScheme
                                        .onSurfaceVariant,
                                )
                                if (recovery.resumeEligible) {
                                    Text(
                                        stringResource(
                                            R.string
                                                .songs_recovery_resume,
                                        ),
                                        style = MaterialTheme
                                            .typography.bodySmall,
                                        color = MaterialTheme
                                            .colorScheme
                                            .onSurfaceVariant,
                                    )
                                }
                                when (recovery.duplicate) {
                                    SongsFailedRecovery
                                        .Duplicate.DONE_IN_SONGS ->
                                        Text(
                                            stringResource(
                                                R.string
                                                    .songs_recovery_duplicate_done,
                                            ),
                                            style = MaterialTheme
                                                .typography
                                                .bodySmall,
                                            color = MaterialTheme
                                                .colorScheme.error,
                                        )
                                    SongsFailedRecovery
                                        .Duplicate.ALREADY_BUSY ->
                                        Text(
                                            stringResource(
                                                R.string
                                                    .songs_recovery_duplicate_busy,
                                            ),
                                            style = MaterialTheme
                                                .typography
                                                .bodySmall,
                                            color = MaterialTheme
                                                .colorScheme.error,
                                        )
                                    SongsFailedRecovery
                                        .Duplicate
                                        .DONE_OTHER_SECTION ->
                                        Text(
                                            stringResource(
                                                R.string
                                                    .songs_recovery_duplicate_other,
                                                categoryLabel(
                                                    recovery
                                                        .duplicateSection
                                                        ?: ContentCategory
                                                            .SONGS,
                                                ),
                                            ),
                                            style = MaterialTheme
                                                .typography
                                                .bodySmall,
                                            color = MaterialTheme
                                                .colorScheme.error,
                                        )
                                    SongsFailedRecovery
                                        .Duplicate.NONE -> Unit
                                }
                            }
                            FlowRow(
                                horizontalArrangement =
                                    Arrangement.spacedBy(8.dp),
                                verticalArrangement =
                                    Arrangement.spacedBy(8.dp),
                            ) {
                                diagnosis.variants.forEach { variant ->
                                    val variantName =
                                        repairVariantLabel(
                                            variant.kind,
                                        ) + ": " +
                                        LibrarySearchText
                                            .bidiIsolate(job.label)
                                    Button(
                                        onClick = {
                                            if (recovery
                                                    ?.needsDuplicateConfirm
                                                == true
                                            ) {
                                                pendingDuplicateRetry =
                                                    job to variant.url
                                            } else {
                                                retryVariant(
                                                    job, variant.url,
                                                )
                                            }
                                        },
                                        modifier = Modifier
                                            .semantics {
                                                contentDescription =
                                                    variantName
                                            },
                                    ) {
                                        Text(repairVariantLabel(variant.kind))
                                    }
                                }
                                val repairCopyName =
                                    stringResource(
                                        R.string
                                            .downloads_a11y_copy_link,
                                        LibrarySearchText
                                            .bidiIsolate(job.label),
                                    )
                                OutlinedButton(
                                    onClick = {
                                        clipboard.setText(
                                            AnnotatedString(job.url),
                                        )
                                    },
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .semantics {
                                            contentDescription =
                                                repairCopyName
                                        },
                                ) {
                                    Text(
                                        stringResource(
                                            R.string.repair_copy_link,
                                        ),
                                    )
                                }
                                // v4.62 slice B: incomplete
                                // file delete, Songs only,
                                // provable identity only,
                                // confirmation first — never
                                // automatic, never a song.
                                if (recovery?.partialIdentity !=
                                    null &&
                                    recovery.duplicate !=
                                    SongsFailedRecovery
                                        .Duplicate.ALREADY_BUSY
                                ) {
                                    OutlinedButton(
                                        onClick = {
                                            pendingPartialDelete =
                                                job
                                        },
                                        modifier = Modifier
                                            .heightIn(min = 48.dp),
                                    ) {
                                        Text(
                                            stringResource(
                                                R.string
                                                    .songs_recovery_delete_partial,
                                            ),
                                        )
                                    }
                                }
                            }
                        }
                        val downloading = job.state as? DownloadState.Downloading
                        if (job.status == DownloadQueue.JobStatus.ACTIVE &&
                            downloading != null
                        ) {
                            if (DownloadQueueUx.activeProgress(
                                    downloading.percent,
                                ) == DownloadQueueUx
                                    .ActiveProgress.DETERMINATE
                            ) {
                                // v4.01: one semantics node,
                                // quantized to 25% steps on
                                // focus only; live progress
                                // never speaks (v4.00 policy).
                                val quantized =
                                    (downloading.percent.toInt() / 25) * 25
                                LinearProgressIndicator(
                                    progress = {
                                        (downloading.percent / 100f)
                                            .coerceIn(0f, 1f)
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .semantics {
                                            stateDescription =
                                                "$quantized%"
                                        },
                                )
                                Text(
                                    "${downloading.percent.toInt()}%",
                                    modifier = Modifier
                                        .clearAndSetSemantics { },
                                )
                            } else {
                                // Unknown percent (v4.38): an
                                // indeterminate bar, never a
                                // frozen 0% that looks stuck
                                // and never a made-up number.
                                LinearProgressIndicator(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clearAndSetSemantics { },
                                )
                            }
                            val estimated = DownloadQueueUx.estimateTotalBytes(
                                downloading.downloadedBytes,
                                downloading.percent,
                            )
                            Text(
                                text = when {
                                    estimated != null -> stringResource(
                                        R.string.downloads_downloaded_of,
                                        formatFileSize(
                                            downloading.downloadedBytes,
                                        ),
                                        formatFileSize(estimated),
                                    )
                                    downloading.downloadedBytes > 0 -> stringResource(
                                        R.string.downloads_downloaded_so_far,
                                        formatFileSize(
                                            downloading.downloadedBytes,
                                        ),
                                    )
                                    else -> stringResource(
                                        R.string.downloads_size_unknown,
                                    )
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (job.status == DownloadQueue.JobStatus.QUEUED) {
                            Text(
                                stringResource(R.string.downloads_size_unknown),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            // Place in line (v4.37): only a
                            // job really queued is numbered.
                            positionByPair[
                                listOf(
                                    job.owner, job.url,
                                    job.category?.name,
                                    job.options,
                                ),
                            ]?.let { position ->
                                Text(
                                    stringResource(
                                        R.string
                                            .downloads_queue_position,
                                        position,
                                    ),
                                    style = MaterialTheme
                                        .typography.bodySmall,
                                    color = MaterialTheme
                                        .colorScheme.onSurfaceVariant,
                                )
                            }
                            // Backoff truth (v4.36/v4.37):
                            // this card is waiting out a
                            // retry timer, not holding a
                            // place in line; the countdown
                            // shows only when the retry
                            // time is really known.
                            if (job.retryWaiting) {
                                val countdown =
                                    DownloadQueueUx
                                        .retryCountdown(
                                            nowMs, job.retryAtMs,
                                        )
                                Text(
                                    text = when (countdown) {
                                        null -> stringResource(
                                            R.string
                                                .downloads_retry_waiting,
                                        )
                                        DownloadQueueUx
                                            .RetryCountdown
                                            .DueNow ->
                                            stringResource(
                                                R.string
                                                    .downloads_retry_due_now,
                                            )
                                        is DownloadQueueUx
                                            .RetryCountdown
                                            .Seconds ->
                                            stringResource(
                                                R.string
                                                    .downloads_retry_countdown_seconds,
                                                countdown.seconds,
                                            )
                                        is DownloadQueueUx
                                            .RetryCountdown
                                            .MinutesSeconds ->
                                            stringResource(
                                                R.string
                                                    .downloads_retry_countdown_minutes,
                                                countdown.minutes,
                                                countdown.seconds,
                                            )
                                    },
                                    style = MaterialTheme
                                        .typography.bodySmall,
                                    color = MaterialTheme
                                        .colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            val jobName =
                                LibrarySearchText.bidiIsolate(
                                    job.label,
                                )
                            val moveFrontName = stringResource(
                                R.string
                                    .downloads_a11y_move_front,
                                jobName,
                            )
                            val cancelName = stringResource(
                                R.string.downloads_a11y_cancel,
                                jobName,
                            )
                            val retryName = stringResource(
                                R.string.downloads_a11y_retry,
                                jobName,
                            )
                            // Move to front (v4.36): pair-exact,
                            // in-line jobs only — a retry-backoff
                            // card has no place to move from.
                            // v4.38: the card already first in
                            // line hides the button (no no-op
                            // tap), and a real move confirms.
                            val jobPosition = positionByPair[
                                listOf(
                                    job.owner, job.url,
                                    job.category?.name,
                                    job.options,
                                ),
                            ]
                            if (DownloadQueueUx.showMoveToFront(
                                    DownloadQueueUx.Job(
                                        owner = job.owner,
                                        url = job.url,
                                        status = job.status,
                                        category = job.category,
                                        options = job.options,
                                        retryWaiting =
                                            job.retryWaiting,
                                    ),
                                    jobPosition,
                                )
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        DownloadQueue
                                            .moveQueuedToFront(
                                                job.owner, job.url,
                                                job.category,
                                                job.options,
                                            )
                                        queueFeedback =
                                            "movedfront:0"
                                    },
                                    modifier = Modifier.semantics {
                                        contentDescription =
                                            moveFrontName
                                    },
                                ) {
                                    Text(
                                        stringResource(
                                            R.string
                                                .downloads_move_to_front,
                                        ),
                                    )
                                }
                            }
                            if (job.status == DownloadQueue.JobStatus.ACTIVE ||
                                job.status == DownloadQueue.JobStatus.QUEUED
                            ) {
                                // Label truth (v4.36): this tap
                                // cancels; nothing here pauses,
                                // so the button says only Cancel.
                                OutlinedButton(
                                    onClick = {
                                        if (job.status == DownloadQueue.JobStatus.QUEUED) {
                                            DownloadQueue.removeQueued(
                                                job.owner, job.url,
                                                job.category, job.options,
                                            )
                                        } else {
                                            onCancelOwner(job)
                                        }
                                    },
                                    modifier = Modifier.semantics {
                                        contentDescription =
                                            cancelName
                                    },
                                ) { Text(stringResource(R.string.library_cancel)) }
                            }
                            if (job.status ==
                                DownloadQueue.JobStatus.CANCELLED
                            ) {
                                Button(
                                    onClick = {
                                        retrySnapshots(listOf(job))
                                    },
                                    modifier = Modifier.semantics {
                                        contentDescription =
                                            retryName
                                    },
                                ) {
                                    Text(stringResource(R.string.downloads_retry))
                                }
                            }
                            // Copy link on every card (v4.45):
                            // 48dp, named for this job (never
                            // the raw URL). Failed cards carry
                            // the same button in the repair row
                            // above, so they do not get two.
                            if (job.status !=
                                DownloadQueue.JobStatus.FAILED
                            ) {
                                val copyName = stringResource(
                                    R.string
                                        .downloads_a11y_copy_link,
                                    jobName,
                                )
                                OutlinedButton(
                                    onClick = {
                                        clipboard.setText(
                                            AnnotatedString(job.url),
                                        )
                                    },
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .semantics {
                                            contentDescription =
                                                copyName
                                        },
                                ) {
                                    Text(
                                        stringResource(
                                            R.string.repair_copy_link,
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }
               }
               repeat(queueColumns - row.size) {
                   Spacer(modifier = Modifier.weight(1f))
               }
              }
            }
        }
        // Held-store notices (v4.37): corrupt saved
        // lines and held-cap refusals, each dismissible.
        // Valid saved links were never dropped by the
        // corrupt counting, and refused asks never
        // evicted a saved link — the cards say so.
        if (corruptLineCount > 0) {
            item(key = "corrupt-lines-notice") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement =
                            Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            stringResource(
                                R.string
                                    .downloads_corrupt_notice,
                                corruptLineCount,
                            ),
                            style = MaterialTheme
                                .typography.bodyMedium,
                        )
                        TextButton(
                            onClick = {
                                HeldStoreNotices
                                    .dismissCorruptNotice()
                            },
                        ) {
                            Text(
                                stringResource(
                                    R.string
                                        .downloads_feedback_dismiss,
                                ),
                            )
                        }
                    }
                }
            }
        }
        if (heldRefusedCount > 0) {
            item(key = "held-refused-notice") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement =
                            Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            stringResource(
                                R.string
                                    .downloads_held_refused_notice,
                                heldRefusedCount,
                                DownloadQueueUx.MAX_HELD,
                            ),
                            style = MaterialTheme
                                .typography.bodyMedium,
                        )
                        TextButton(
                            onClick = {
                                HeldStoreNotices
                                    .dismissHeldRefusedNotice()
                            },
                        ) {
                            Text(
                                stringResource(
                                    R.string
                                        .downloads_feedback_dismiss,
                                ),
                            )
                        }
                    }
                }
            }
        }
        // Pending-publish overflow (v4.50 Enh 4): the
        // retained count is the notice — no dismiss,
        // because the entries are still waiting and
        // the card clears itself as retries land.
        if (pendingPublishOverflow > 0) {
            item(key = "pending-publish-overflow-notice") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement =
                            Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            stringResource(
                                R.string
                                    .downloads_pending_publish_overflow_notice,
                                pendingPublishOverflow,
                            ),
                            style = MaterialTheme
                                .typography.bodyMedium,
                        )
                    }
                }
            }
        }
        if (failedDroppedCount > 0) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement =
                            Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            stringResource(
                                R.string
                                    .downloads_failed_dropped_notice,
                                failedDroppedCount,
                            ),
                            style = MaterialTheme
                                .typography.bodyMedium,
                        )
                        TextButton(
                            onClick = {
                                DownloadQueue
                                    .dismissFailedDroppedNotice()
                            },
                        ) {
                            Text(
                                stringResource(
                                    R.string.library_cancel,
                                ),
                            )
                        }
                    }
                }
            }
        }
        section(activeTitle, visibleSnapshots(active))
        section(queuedTitle, visibleSnapshots(queued))
        if (failed.isNotEmpty()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        failedTitle,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.semantics { heading() },
                    )
                    // Grouped retry: one row per source, plus
                    // retry-all and clear-failed for the whole list.
                    failedGroups.forEach { (owner, group) ->
                        val groupRetryable = retryableIn(group)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                stringResource(
                                    R.string.downloads_failed_group,
                                    ownerLabels[owner] ?: owner,
                                    group.size,
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            if (groupRetryable.isNotEmpty()) {
                                OutlinedButton(onClick = {
                                    retrySnapshots(groupRetryable)
                                }) {
                                    Text(
                                        stringResource(
                                            R.string.downloads_retry_group,
                                            ownerLabels[owner] ?: owner,
                                            retryNowCount(group),
                                        ),
                                    )
                                }
                            }
                            TextButton(onClick = {
                                DownloadQueue.clearFailed(owner)
                            }) {
                                Text(
                                    stringResource(
                                        R.string.downloads_clear_group,
                                        // True row count (v3.44),
                                        // not the de-duplicated
                                        // group size: Clear
                                        // removes every failed
                                        // row of this owner.
                                        failed.count { it.owner == owner },
                                    ),
                                )
                            }
                        }
                    }
                    // Retry by category (v4.00): Naat-only
                    // retry never touches Songs/Qawwali rows.
                    failedByCategory.forEach { (category, group) ->
                        val groupRetryable = retryableIn(group)
                        if (groupRetryable.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement =
                                    Arrangement.spacedBy(8.dp),
                                verticalArrangement =
                                    Arrangement.spacedBy(8.dp),
                            ) {
                                OutlinedButton(onClick = {
                                    retrySnapshots(groupRetryable)
                                }) {
                                    Text(
                                        stringResource(
                                            R.string
                                                .downloads_retry_category,
                                            categoryLabels[category]
                                                ?: "",
                                            retryNowCount(group),
                                        ),
                                    )
                                }
                            }
                        }
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (retryableCount > 0) {
                            Button(onClick = {
                                retrySnapshots(
                                    failedGroups.values
                                        .flatMap { retryableIn(it) },
                                )
                            }) {
                                Text(
                                    stringResource(
                                        R.string.downloads_retry_all_failed,
                                        retryableCount,
                                    ),
                                )
                            }
                        }
                        TextButton(onClick = { DownloadQueue.clearFailed() }) {
                            Text(
                                stringResource(
                                    R.string.downloads_clear_failed,
                                    failed.size,
                                ),
                            )
                        }
                    }
                }
            }
        }
        section(
            failedTitle, visibleSnapshots(failed),
            showTitle = false,
        )
        section(finishedTitle, visibleSnapshots(finished))
        if (finished.any { it.status == DownloadQueue.JobStatus.DONE }) {
            item {
                TextButton(onClick = { DownloadQueue.clearCompleted() }) {
                    Text(
                        stringResource(
                            R.string.downloads_clear_completed,
                            finished.count {
                                it.status == DownloadQueue.JobStatus.DONE
                            },
                        ),
                    )
                }
            }
        }
    }
    // v4.37 bulk held cancel confirm: count named,
    // held store only — waiting/active/queued jobs
    // and every file stay exactly as they are.
    if (showCancelHeldConfirm) {
        AlertDialog(
            onDismissRequest = {
                showCancelHeldConfirm = false
            },
            title = {
                Text(
                    stringResource(
                        R.string
                            .downloads_cancel_all_held_title,
                    ),
                )
            },
            text = {
                Text(
                    stringResource(
                        R.string
                            .downloads_cancel_all_held_body,
                        heldJobs.size,
                    ),
                )
            },
            confirmButton = {
                Button(onClick = {
                    showCancelHeldConfirm = false
                    val removed = onCancelAllHeld()
                    queueFeedback = "heldcancelled:$removed"
                }) {
                    Text(
                        stringResource(
                            R.string
                                .downloads_cancel_all_held_confirm,
                        ),
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    showCancelHeldConfirm = false
                }) {
                    Text(
                        stringResource(
                            R.string.downloads_feedback_dismiss,
                        ),
                    )
                }
            },
        )
    }
    // v4.34 cancel-all-queued confirm: count named, the
    // running download and every file/partial stay safe.
    if (showCancelQueuedConfirm) {
        AlertDialog(
            onDismissRequest = {
                showCancelQueuedConfirm = false
            },
            title = {
                Text(
                    stringResource(
                        R.string
                            .downloads_cancel_all_queued_title,
                    ),
                )
            },
            text = {
                Text(
                    stringResource(
                        R.string
                            .downloads_cancel_all_queued_body,
                        queued.size,
                    ),
                )
            },
            confirmButton = {
                Button(onClick = {
                    showCancelQueuedConfirm = false
                    val removed = DownloadQueue.cancelQueued()
                    queueFeedback = "cancelled:$removed"
                }) {
                    Text(
                        stringResource(
                            R.string
                                .downloads_cancel_all_queued_confirm,
                        ),
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    showCancelQueuedConfirm = false
                }) {
                    Text(
                        stringResource(
                            R.string.downloads_feedback_dismiss,
                        ),
                    )
                }
            },
        )
    }
    // v4.62 slice B: duplicate retry waits for the user's
    // yes; dismissing keeps the failed card exactly as is.
    pendingDuplicateRetry?.let { (job, variantUrl) ->
        AlertDialog(
            onDismissRequest = { pendingDuplicateRetry = null },
            title = {
                Text(
                    stringResource(
                        R.string
                            .songs_recovery_duplicate_confirm_title,
                    ),
                )
            },
            text = {
                Text(
                    stringResource(
                        R.string
                            .songs_recovery_duplicate_confirm_body,
                    ),
                )
            },
            confirmButton = {
                Button(onClick = {
                    pendingDuplicateRetry = null
                    retryVariant(job, variantUrl)
                }) {
                    Text(
                        stringResource(
                            R.string
                                .songs_recovery_duplicate_confirm_yes,
                        ),
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    pendingDuplicateRetry = null
                }) {
                    Text(
                        stringResource(R.string.library_cancel),
                    )
                }
            },
        )
    }
    // v4.62 slice B: the incomplete file goes only on this
    // confirmation; dismissing deletes nothing.
    pendingPartialDelete?.let { job ->
        AlertDialog(
            onDismissRequest = { pendingPartialDelete = null },
            title = {
                Text(
                    stringResource(
                        R.string
                            .songs_recovery_delete_partial_title,
                    ),
                )
            },
            text = {
                Text(
                    stringResource(
                        R.string
                            .songs_recovery_delete_partial_body,
                    ),
                )
            },
            confirmButton = {
                Button(onClick = {
                    pendingPartialDelete = null
                    val removed = onDeleteSongsPartial(job)
                    queueFeedback = if (removed > 0) {
                        "partialdeleted:$removed"
                    } else {
                        "partialnone:0"
                    }
                }) {
                    Text(
                        stringResource(
                            R.string
                                .songs_recovery_delete_partial_yes,
                        ),
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    pendingPartialDelete = null
                }) {
                    Text(
                        stringResource(R.string.library_cancel),
                    )
                }
            },
        )
    }
}

/** Saved quality label for a Songs recovery line (v4.62). */
@Composable
private fun songsRecoveryQualityLabel(
    kind: SongsFailedRecovery.QualityKind,
): String = stringResource(
    when (kind) {
        SongsFailedRecovery.QualityKind.MP3_128 ->
            R.string.downloads_shared_mp3_128
        SongsFailedRecovery.QualityKind.MP3_320 ->
            R.string.downloads_shared_mp3_320
        SongsFailedRecovery.QualityKind.M4A_BEST ->
            R.string.downloads_shared_m4a_best
        SongsFailedRecovery.QualityKind.FB_AUDIO_128 ->
            R.string.downloads_fb_audio
        SongsFailedRecovery.QualityKind.FB_VIDEO_BEST ->
            R.string.downloads_fb_video_best
        SongsFailedRecovery.QualityKind.FB_VIDEO_720 ->
            R.string.downloads_fb_video_720
        SongsFailedRecovery.QualityKind.FB_VIDEO_480 ->
            R.string.downloads_fb_video_480
        SongsFailedRecovery.QualityKind.UNKNOWN ->
            R.string.downloads_owner_youtube
    },
)

/** Repair Center cause title, in the phone language. */
@Composable
private fun repairCauseTitle(cause: DownloadRepair.Cause): String =
    stringResource(
        when (cause) {
            DownloadRepair.Cause.INVALID_LINK ->
                R.string.repair_cause_invalid_link
            DownloadRepair.Cause.PRIVATE_OR_LOGIN ->
                R.string.repair_cause_private
            DownloadRepair.Cause.GEO_RESTRICTED ->
                R.string.repair_cause_geo
            DownloadRepair.Cause.REMOVED ->
                R.string.repair_cause_removed
            DownloadRepair.Cause.FORMAT_UNAVAILABLE ->
                R.string.repair_cause_format
            DownloadRepair.Cause.FORBIDDEN ->
                R.string.repair_cause_forbidden
            DownloadRepair.Cause.STORAGE_FULL ->
                R.string.repair_cause_storage
            DownloadRepair.Cause.RATE_LIMITED ->
                R.string.repair_cause_rate
            DownloadRepair.Cause.NETWORK ->
                R.string.repair_cause_network
            DownloadRepair.Cause.UNKNOWN ->
                R.string.repair_cause_unknown
        },
    )

/** Repair Center fix guidance, in the phone language. */
@Composable
private fun repairCauseGuidance(cause: DownloadRepair.Cause): String =
    stringResource(
        when (cause) {
            DownloadRepair.Cause.INVALID_LINK ->
                R.string.repair_guide_invalid_link
            DownloadRepair.Cause.PRIVATE_OR_LOGIN ->
                R.string.repair_guide_private
            DownloadRepair.Cause.GEO_RESTRICTED ->
                R.string.repair_guide_geo
            DownloadRepair.Cause.REMOVED ->
                R.string.repair_guide_removed
            DownloadRepair.Cause.FORMAT_UNAVAILABLE ->
                R.string.repair_guide_format
            DownloadRepair.Cause.FORBIDDEN ->
                R.string.repair_guide_forbidden
            DownloadRepair.Cause.STORAGE_FULL ->
                R.string.repair_guide_storage
            DownloadRepair.Cause.RATE_LIMITED ->
                R.string.repair_guide_rate
            DownloadRepair.Cause.NETWORK ->
                R.string.repair_guide_network
            DownloadRepair.Cause.UNKNOWN ->
                R.string.repair_guide_unknown
        },
    )

/** Safe retry variant button label, in the phone language. */
@Composable
private fun repairVariantLabel(kind: DownloadRepair.VariantKind): String =
    stringResource(
        when (kind) {
            DownloadRepair.VariantKind.AS_IS ->
                R.string.repair_variant_as_is
            DownloadRepair.VariantKind.SINGLE_VIDEO ->
                R.string.repair_variant_single
            DownloadRepair.VariantKind.NORMALIZED_LINK ->
                R.string.repair_variant_normalized
            DownloadRepair.VariantKind.CLEANED_LINK ->
                R.string.repair_variant_cleaned
        },
    )

/** Songs / Naat / Qawwali label, in the phone language. */
@Composable
private fun categoryLabel(category: ContentCategory): String =
    stringResource(
        when (category) {
            ContentCategory.SONGS -> R.string.auto_section_songs
            ContentCategory.NAAT -> R.string.auto_section_naat
            ContentCategory.QAWWALI -> R.string.auto_section_qawwali
        },
    )

/**
 * Queue-card / waiting-card label (v3.41): saved quality when
 * the job has a valid snapshot, owner only when it does not,
 * always with the job's category (Auto when none chosen).
 */
@Composable
private fun QueueCardLabelText(
    owner: String,
    options: String?,
    category: ContentCategory?,
) {
    val label = QueueCardLabel.label(owner, options, category)
        ?: return
    val qualityText = stringResource(
        when (label.kind) {
            QueueCardLabel.Kind.FACEBOOK_AUDIO ->
                R.string.downloads_fb_audio
            QueueCardLabel.Kind.FACEBOOK_VIDEO_BEST ->
                R.string.downloads_fb_video_best
            QueueCardLabel.Kind.FACEBOOK_VIDEO_720 ->
                R.string.downloads_fb_video_720
            QueueCardLabel.Kind.FACEBOOK_VIDEO_480 ->
                R.string.downloads_fb_video_480
            QueueCardLabel.Kind.YOUTUBE_MP3_128 ->
                R.string.downloads_yt_mp3_128
            QueueCardLabel.Kind.YOUTUBE_MP3_320 ->
                R.string.downloads_yt_mp3_320
            QueueCardLabel.Kind.YOUTUBE_M4A_BEST ->
                R.string.downloads_yt_m4a_best
            QueueCardLabel.Kind.SHARED_MP3_128 ->
                R.string.downloads_shared_mp3_128
            QueueCardLabel.Kind.SHARED_MP3_320 ->
                R.string.downloads_shared_mp3_320
            QueueCardLabel.Kind.SHARED_M4A_BEST ->
                R.string.downloads_shared_m4a_best
            QueueCardLabel.Kind.TIKTOK_MP3_128 ->
                R.string.downloads_tt_mp3_128
            QueueCardLabel.Kind.OWNER_ONLY -> when (owner) {
                "facebook" -> R.string.downloads_owner_facebook
                "tiktok" -> R.string.downloads_owner_tiktok
                else -> R.string.downloads_owner_youtube
            }
        },
    )
    // Category pill (v4.38) beside the saved quality:
    // section colour from Theme Studio, Auto neutral,
    // unknown owner already returned above (no pill).
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        QueueCardLabel.pill(owner, label.category)?.let { pill ->
            CategoryPill(pill)
        }
        Text(
            text = qualityText,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

/**
 * One category pill (v4.38): Songs / Naat / Qawwali wear
 * their Theme Studio section colours (labelSmall, never
 * hardcoded), Auto is neutral surfaceVariant, Podcast is
 * primaryContainer — its own pill, never a song section.
 * The text label always rides along, so colour is never
 * the only signal.
 */
@Composable
private fun CategoryPill(pill: QueueCardLabel.Pill) {
    val themeConfig = LocalThemeStudioConfig.current
    val themeDark = LocalThemeDark.current
    val sectionCategory = when (pill) {
        QueueCardLabel.Pill.SONGS -> ContentCategory.SONGS
        QueueCardLabel.Pill.NAAT -> ContentCategory.NAAT
        QueueCardLabel.Pill.QAWWALI -> ContentCategory.QAWWALI
        QueueCardLabel.Pill.AUTO,
        QueueCardLabel.Pill.PODCAST -> null
    }
    val (container, onContainer) = sectionCategory?.let { cat ->
        val (c, on, _) = ThemeStudio.sectionColors(
            themeConfig, cat, systemDark = themeDark,
        )
        Color(c) to Color(on)
    } ?: when (pill) {
        QueueCardLabel.Pill.PODCAST ->
            MaterialTheme.colorScheme.primaryContainer to
                MaterialTheme.colorScheme.onPrimaryContainer
        else ->
            MaterialTheme.colorScheme.surfaceVariant to
                MaterialTheme.colorScheme.onSurfaceVariant
    }
    val label = when (pill) {
        QueueCardLabel.Pill.SONGS ->
            stringResource(R.string.category_songs)
        QueueCardLabel.Pill.NAAT ->
            stringResource(R.string.category_naat)
        QueueCardLabel.Pill.QAWWALI ->
            stringResource(R.string.category_qawwali)
        QueueCardLabel.Pill.AUTO ->
            stringResource(R.string.batch_category_auto)
        QueueCardLabel.Pill.PODCAST ->
            stringResource(R.string.tab_podcast)
    }
    Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
        color = onContainer,
        maxLines = 1,
        modifier = Modifier
            .background(container, MaterialTheme.shapes.small)
            .padding(horizontal = 8.dp, vertical = 2.dp),
    )
}
