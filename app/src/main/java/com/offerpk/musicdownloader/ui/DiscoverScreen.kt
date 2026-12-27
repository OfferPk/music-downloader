package com.offerpk.musicdownloader.ui

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.ContentCategoryClassifier
import com.offerpk.musicdownloader.download.DownloadState
import com.offerpk.musicdownloader.download.downloadStateShowsSpinnerFor
import com.offerpk.musicdownloader.download.DownloadViewModel
import com.offerpk.musicdownloader.search.DiscoverCachePackInfo
import com.offerpk.musicdownloader.search.DiscoverFreshness
import com.offerpk.musicdownloader.search.DiscoverNetworkState
import com.offerpk.musicdownloader.search.DiscoverRefreshGate
import com.offerpk.musicdownloader.search.DiscoverSection
import com.offerpk.musicdownloader.search.DiscoverSeedKind
import com.offerpk.musicdownloader.search.DiscoverViewModel
import com.offerpk.musicdownloader.search.SavedSearchPlanner
import com.offerpk.musicdownloader.search.SearchResultsPolicy
import com.offerpk.musicdownloader.search.SearchViewModel
import com.offerpk.musicdownloader.search.discoverAgeHours
import com.offerpk.musicdownloader.search.discoverAgeMinutes
import com.offerpk.musicdownloader.search.discoverAgeDays
import com.offerpk.musicdownloader.search.discoverFreshness
import com.offerpk.musicdownloader.search.formatDiscoverCacheSize

/**
 * Recommendations built from the user's own library + YouTube search.
 * Nothing about the music leaves the phone — the header says so
 * plainly. Tap a song to preview it, download it to keep it.
 */
@Composable
fun DiscoverScreen(
    viewModel: DiscoverViewModel,
    searchViewModel: SearchViewModel,
    downloadViewModel: DownloadViewModel,
    downloadedCategoriesByVideoId: Map<String, Set<ContentCategory>>,
    onPlayDownloaded: (String, ContentCategory) -> Unit,
    modifier: Modifier = Modifier,
) {
    val sections by viewModel.sections.collectAsState()
    val isRefreshing by viewModel.isRefreshing.collectAsState()
    val hindiUrduOnly by viewModel.hindiUrduOnly.collectAsState()
    val wifiOnlyRefresh by viewModel.wifiOnlyRefresh.collectAsState()
    val cachePacks by viewModel.cachePacks.collectAsState()
    val refreshGate by viewModel.refreshGate.collectAsState()
    val previewLoadingId by searchViewModel.previewLoadingId.collectAsState()
    val savedSearches by searchViewModel.savedSearches.collectAsState()
    val downloadState by downloadViewModel.state.collectAsState()

    // Real network state from the system connectivity service, kept
    // live with a network callback while this screen is shown.
    // ACCESS_NETWORK_STATE is already in the manifest. The state is
    // handed to every refresh so the Wi-Fi-only gate (v2.78) decides
    // on facts, never on a guess.
    val context = LocalContext.current
    var networkState by remember {
        mutableStateOf(discoverNetworkState(context))
    }
    val isOffline = networkState == DiscoverNetworkState.OFFLINE

    LaunchedEffect(Unit) { viewModel.loadIfNeeded(networkState) }

    DisposableEffect(context) {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                networkState = discoverNetworkState(context)
            }

            override fun onLost(network: Network) {
                networkState = discoverNetworkState(context)
            }

            override fun onCapabilitiesChanged(
                network: Network,
                capabilities: NetworkCapabilities,
            ) {
                networkState = discoverNetworkState(context)
            }
        }
        val registered = runCatching {
            manager?.registerDefaultNetworkCallback(callback)
            manager != null
        }.getOrDefault(false)
        networkState = discoverNetworkState(context)
        onDispose {
            if (registered) {
                runCatching {
                    manager?.unregisterNetworkCallback(callback)
                }
            }
        }
    }

    // Trending keeps its header even when the filter leaves it empty,
    // so its own empty state can explain why and offer the fix. The
    // screen is empty only when every section came back with nothing.
    val visibleSections = sections.filter {
        it.loading || it.items.isNotEmpty() || it.isTrending || it.failed
    }
    val allEmpty = sections.isNotEmpty() && sections.none { it.loading || it.items.isNotEmpty() }

    // v4.10: scroll survives rotation/process death.
    val discoverListState = rememberSaveable(
        saver = LazyListState.Saver,
    ) { LazyListState() }
    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, top = 16.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.discover_title),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            IconButton(
                onClick = { viewModel.refresh(networkState) },
                enabled = !isRefreshing,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Refresh,
                    contentDescription = stringResource(R.string.discover_refresh),
                )
            }
        }

        // Refresh is never silent (v4.10): TalkBack hears
        // it start; the always-composed node announces.
        LiveStatusText(
            text = if (isRefreshing) {
                stringResource(R.string.v410_discover_refreshing)
            } else {
                ""
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
        )

        // Header scrolls with the list (v3.99): at 360x640
        // with large font the fixed how/banner/switch/packs
        // stack left almost no room for the songs.
        val headerContent: @Composable () -> Unit = {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text(
                text = stringResource(R.string.discover_how),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(16.dp),
            )
        }

        // Blocked refresh banner: say plainly why no search ran and
        // that what is on screen is saved, never live results.
        val bannerText = when {
            refreshGate == DiscoverRefreshGate.BLOCKED_WIFI_ONLY ->
                R.string.discover_blocked_wifi
            isOffline && sections.any { it.items.isNotEmpty() } ->
                R.string.discover_blocked_offline
            isOffline -> R.string.discover_offline
            else -> null
        }
        if (bannerText != null) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    // Announced when it appears (v3.99).
                    .semantics {
                        liveRegion = LiveRegionMode.Polite
                    },
            ) {
                Text(
                    text = stringResource(bannerText),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }

        // Hindi/Urdu filter: on by default, applies to "New & trending"
        // only — the artist/liked sections come from the user's own
        // library and are never filtered.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.discover_hindi_urdu_only),
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    text = stringResource(R.string.discover_hindi_urdu_only_sub),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val hindiUrduLabel = stringResource(R.string.discover_hindi_urdu_only)
            Switch(
                checked = hindiUrduOnly,
                onCheckedChange = { viewModel.setHindiUrduOnly(it) },
                modifier = Modifier.semantics {
                    contentDescription = hindiUrduLabel
                },
            )
        }

        // Offline packs (v2.78): what is saved on this phone, by
        // category, with each pack's size and freshness. The Wi-Fi
        // only option and the manual refresh live here too, so the
        // whole offline story is in one honest card.
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = stringResource(
                        R.string.discover_offline_packs_title,
                    ),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = stringResource(
                        R.string.discover_offline_packs_sub,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(8.dp))
                if (cachePacks.isEmpty() ||
                    cachePacks.all { it.itemCount == 0 }
                ) {
                    Text(
                        text = stringResource(R.string.discover_no_packs),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                } else {
                    cachePacks.forEach { pack ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = if (pack.itemCount == 0) {
                                    stringResource(
                                        R.string.discover_pack_empty,
                                        stringResource(pack.category.labelRes),
                                    )
                                } else {
                                    stringResource(
                                        R.string.discover_pack_row,
                                        stringResource(pack.category.labelRes),
                                        pack.itemCount,
                                        formatDiscoverCacheSize(
                                            pack.sizeBytes,
                                        ),
                                    )
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f),
                            )
                            packFreshnessLabel(pack)?.let { label ->
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography
                                        .bodySmall,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(
                                R.string.discover_wifi_only,
                            ),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(
                            text = stringResource(
                                R.string.discover_wifi_only_sub,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                    }
                    val wifiOnlyLabel = stringResource(
                        R.string.discover_wifi_only,
                    )
                    Switch(
                        checked = wifiOnlyRefresh,
                        onCheckedChange = {
                            viewModel.setWifiOnlyRefresh(it)
                        },
                        modifier = Modifier.semantics {
                            contentDescription = wifiOnlyLabel
                        },
                    )
                }
                Button(
                    onClick = { viewModel.refresh(networkState) },
                    enabled = !isRefreshing,
                ) {
                    Text(stringResource(R.string.discover_refresh_manual))
                }
            }
        }

        }

        if ((allEmpty || (sections.isEmpty() && refreshGate != null)) &&
            !isRefreshing
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
            ) {
            headerContent()
            EmptyState(
                icon = Icons.Filled.Explore,
                text = stringResource(
                    when (refreshGate) {
                        DiscoverRefreshGate.BLOCKED_WIFI_ONLY ->
                            R.string.discover_blocked_wifi
                        DiscoverRefreshGate.BLOCKED_OFFLINE ->
                            R.string.discover_no_packs
                        else -> R.string.discover_error
                    },
                ),
                actionLabel = stringResource(R.string.search_retry),
                onAction = { viewModel.refresh(networkState) },
                modifier = Modifier.fillMaxWidth(),
            )
            }
        } else {
            LazyColumn(
                state = discoverListState,
                modifier = Modifier.fillMaxSize(),
            ) {
            item(key = "discover-header") {
                Column { headerContent() }
            }
            visibleSections.forEach { section ->
                item(key = "header-${section.title}") {
                    Column(modifier = Modifier.padding(start = 16.dp, top = 16.dp, end = 16.dp)) {
                        Text(
                            // Only a saved offline pack is headed
                            // "<category> offline pack"; a live
                            // category section (v3.14) keeps its
                            // own title ("More from …",
                            // "New & trending Naat", …).
                            text = when {
                                section.offlinePack ->
                                    section.category?.let { category ->
                                        stringResource(
                                            R.string.discover_pack_section_title,
                                            stringResource(category.labelRes),
                                        )
                                    } ?: section.title
                                section.kind ==
                                    DiscoverSeedKind.ARTIST ->
                                    stringResource(
                                        R.string.discover_more_from,
                                        section.titleArg ?: "",
                                    )
                                section.kind ==
                                    DiscoverSeedKind.FAVOURITE ->
                                    stringResource(
                                        R.string.discover_because_liked,
                                        section.titleArg ?: "",
                                    )
                                section.kind ==
                                    DiscoverSeedKind.TRENDING &&
                                    section.category != null &&
                                    section.category !=
                                    ContentCategory.SONGS ->
                                    stringResource(
                                        R.string.discover_trending_title_category,
                                        stringResource(
                                            section.category.labelRes,
                                        ),
                                    )
                                section.kind ==
                                    DiscoverSeedKind.TRENDING ->
                                    stringResource(
                                        R.string.discover_trending_title,
                                    )
                                else -> section.title
                            },
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.semantics { heading() },
                        )
                        val subtitle = when {
                            // Naat/Qawwali trending rows name their
                            // category; the Songs row keeps its
                            // Hindi/Urdu wording (v3.14).
                            section.isTrending &&
                                section.category != null &&
                                section.category !=
                                ContentCategory.SONGS ->
                                stringResource(
                                    R.string.discover_trending_sub_category,
                                    section.category?.let {
                                        stringResource(it.labelRes)
                                    } ?: "",
                                )
                            section.isTrending -> stringResource(
                                if (hindiUrduOnly) {
                                    R.string.discover_trending_sub_hindi_urdu
                                } else {
                                    R.string.discover_trending_sub
                                },
                            )
                            else -> section.subtitle
                                ?: section.category?.let {
                                    stringResource(it.labelRes)
                                }
                        }
                        subtitle?.let {
                            Text(
                                text = it,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        freshnessLabel(section)?.let { label ->
                            Text(
                                text = label,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                if (section.loading) {
                    item(key = "loading-${section.title}") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(24.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator()
                        }
                    }
                } else if (section.items.isEmpty() && (section.isTrending || section.failed)) {
                    // Empty section, two different reasons: the
                    // search failed (after retries — offer Retry,
                    // never the filter fix), or the Hindi/Urdu
                    // filter left trending empty (offer the one-tap
                    // filter fix). The whole-screen empty state above
                    // only shows when every section is empty.
                    item(key = "empty-${section.title}") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = if (
                                        !section.failed &&
                                        section.category != null &&
                                        section.category !=
                                        ContentCategory.SONGS
                                    ) {
                                        stringResource(
                                            R.string
                                                .discover_category_trending_empty,
                                            section.category?.let {
                                                stringResource(it.labelRes)
                                            } ?: "",
                                        )
                                    } else {
                                        stringResource(
                                            when {
                                                section.failed ->
                                                    R.string.discover_section_failed
                                                hindiUrduOnly ->
                                                    R.string.discover_trending_empty_hindi_urdu
                                                else ->
                                                    R.string.discover_trending_empty
                                            },
                                        )
                                    },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            if (
                                !section.failed && hindiUrduOnly &&
                                    (section.category == null ||
                                        section.category ==
                                        ContentCategory.SONGS)
                                ) {
                                Button(onClick = { viewModel.setHindiUrduOnly(false) }) {
                                    Text(stringResource(R.string.discover_show_all))
                                }
                            } else {
                                Button(onClick = { viewModel.refresh(networkState) }) {
                                    Text(stringResource(R.string.search_retry))
                                }
                            }
                        }
                    }
                } else {
                    section.items.forEach { result ->
                        item(key = "${section.title}-${result.videoId}") {
                            val copyState =
                                SearchResultsPolicy
                                    .downloadedCopyState(
                                        result,
                                        downloadedCategoriesByVideoId,
                                        section.category,
                                    )
                            val downloaded =
                                copyState.isExactDownloaded
                            val resultCategory =
                                copyState.actionCategory
                            Column {
                            SearchResultRow(
                                result = result,
                                isDownloaded = downloaded,
                                isDownloading =
                                    downloadStateShowsSpinnerFor(
                                        downloadState, result.videoId,
                                    ),
                                isPreviewLoading = previewLoadingId == result.videoId,
                                onTap = {
                                    if (downloaded) onPlayDownloaded(
                                        result.videoId,
                                        section.category
                                            ?: resultCategory,
                                    )
                                    else searchViewModel.preview(result)
                                },
                                onPreview = { searchViewModel.preview(result) },
                                // Download into the section's own
                                // category (v3.14), so a Naat-row
                                // suggestion can never land in
                                // Songs on a re-guess.
                                onDownload = {
                                    downloadViewModel.download(
                                        result.watchUrl,
                                        section.category ?: resultCategory,
                                    )
                                },
                                showViews = section.isTrending,
                                // Downloaded badge appears the moment a
                                // suggestion is downloaded (owned songs
                                // are filtered at load, so this covers
                                // in-session downloads); the category
                                // badge shows which isolated library
                                // (Songs / Naat / Qawwali) it belongs to.
                                badges = buildList {
                                    if (downloaded) {
                                        add(stringResource(R.string.discover_badge_downloaded))
                                    }
                                    copyState.ownedCategories
                                        .filter { it != resultCategory }
                                        .forEach { other ->
                                            add(
                                                stringResource(
                                                    R.string
                                                        .downloaded_in_other_category,
                                                    stringResource(
                                                        other.labelRes,
                                                    ),
                                                ),
                                            )
                                        }
                                    add(stringResource(resultCategory.labelRes))
                                },
                            )
                            // Favourite this channel/artist locally,
                            // under its own category (Songs / Naat /
                            // Qawwali stay apart). It appears under
                            // Saved searches on the Search tab; no
                            // account, nothing runs by itself.
                            val isFavourite = SavedSearchPlanner
                                .isFavouriteArtist(
                                    savedSearches, result.artist,
                                    resultCategory,
                                )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 72.dp, end = 8.dp),
                            ) {
                                TextButton(
                                    onClick = {
                                        searchViewModel.saveFavouriteArtist(
                                            result.artist, resultCategory,
                                        )
                                    },
                                    enabled = !isFavourite &&
                                        result.artist.isNotBlank(),
                                ) {
                                    Icon(
                                        imageVector = if (isFavourite) {
                                            Icons.Filled.Favorite
                                        } else {
                                            Icons.Filled.FavoriteBorder
                                        },
                                        contentDescription = null,
                                        modifier = Modifier.size(20.dp),
                                    )
                                    Text(
                                        text = stringResource(
                                            if (isFavourite) {
                                                R.string
                                                    .saved_search_favourite_saved
                                            } else {
                                                R.string
                                                    .saved_search_favourite_artist
                                            },
                                            result.artist,
                                        ),
                                        modifier = Modifier.padding(start = 6.dp),
                                    )
                                }
                            }
                            }
                        }
                    }
                }
            }
            }
        }
    }
}

/**
 * The phone's network right now, for the refresh gate: offline when
 * there is no internet-capable network, Wi-Fi on a Wi-Fi (or wired)
 * transport, mobile/other otherwise. Read fresh at every refresh —
 * never cached from an earlier state.
 */
private fun discoverNetworkState(context: Context): DiscoverNetworkState {
    val manager = context.getSystemService(ConnectivityManager::class.java)
        ?: return DiscoverNetworkState.OFFLINE
    val network = manager.activeNetwork
        ?: return DiscoverNetworkState.OFFLINE
    val capabilities = manager.getNetworkCapabilities(network)
        ?: return DiscoverNetworkState.OFFLINE
    if (!capabilities.hasCapability(
            NetworkCapabilities.NET_CAPABILITY_INTERNET,
        )
    ) {
        return DiscoverNetworkState.OFFLINE
    }
    return if (capabilities.hasTransport(
            NetworkCapabilities.TRANSPORT_WIFI,
        ) || capabilities.hasTransport(
            NetworkCapabilities.TRANSPORT_ETHERNET,
        )
    ) {
        DiscoverNetworkState.WIFI
    } else {
        DiscoverNetworkState.MOBILE_OR_OTHER
    }
}

/**
 * Freshness for one offline pack row: "Fresh • Saved 5 min ago" or
 * "Stale • Saved 3 d ago". Null when nothing is saved — an empty
 * pack has no freshness to claim.
 */
@Composable
private fun packFreshnessLabel(pack: DiscoverCachePackInfo): String? {
    val savedAt = pack.savedAtMs ?: return null
    if (pack.itemCount == 0) return null
    val now = System.currentTimeMillis()
    val age = when {
        now - savedAt >= 86_400_000L -> stringResource(
            R.string.discover_pack_age_days,
            discoverAgeDays(savedAt, now),
        )
        now - savedAt >= 3_600_000L -> stringResource(
            R.string.discover_pack_age_hours,
            discoverAgeHours(savedAt, now),
        )
        else -> stringResource(
            R.string.discover_pack_age_minutes,
            discoverAgeMinutes(savedAt, now),
        )
    }
    val state = stringResource(
        if (pack.stale) {
            R.string.discover_pack_stale
        } else {
            R.string.discover_pack_fresh
        },
    )
    return "$state • $age"
}

/**
 * Cache-freshness label for a section header: "Just updated",
 * "Updated 5m ago", or "Saved suggestions • 2h ago" when the
 * results came from cache and are an hour or more old. Null while
 * loading or after a failure — no fake freshness.
 */
@Composable
private fun freshnessLabel(section: DiscoverSection): String? {
    if (section.loading || section.failed) return null
    val fetchedAt = section.fetchedAtMs ?: return null
    val now = System.currentTimeMillis()
    // Saved packs say "saved" (and "stale" past a day) at every age —
    // a pack is never labelled as if it just came off the network.
    if (section.stale) {
        return stringResource(
            R.string.discover_stale_label,
            discoverAgeDays(fetchedAt, now),
        )
    }
    return when (discoverFreshness(fetchedAt, now)) {
        DiscoverFreshness.JUST_UPDATED -> stringResource(
            if (section.offlinePack) {
                R.string.discover_saved_just_now
            } else {
                R.string.discover_fresh_just_now
            },
        )
        DiscoverFreshness.MINUTES_OLD -> stringResource(
            if (section.offlinePack) {
                R.string.discover_saved_minutes
            } else {
                R.string.discover_fresh_minutes
            },
            discoverAgeMinutes(fetchedAt, now),
        )
        DiscoverFreshness.HOURS_OLD -> stringResource(
            if (section.fromCache) {
                R.string.discover_fresh_saved_hours
            } else {
                R.string.discover_fresh_hours
            },
            discoverAgeHours(fetchedAt, now),
        )
        DiscoverFreshness.UNKNOWN -> null
    }
}
