package com.offerpk.musicdownloader.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.ListeningDailyRecord
import com.offerpk.musicdownloader.data.ListeningGoals
import com.offerpk.musicdownloader.data.ListeningLedgerPolicy
import com.offerpk.musicdownloader.data.Song
import java.util.Calendar

/** One song's ledger sum inside a report window (v4.55). */
internal data class ListeningTopSong(
    val songId: Long,
    val plays: Long,
    val listenedMs: Long,
)

/**
 * Pure report aggregation (v4.55 slice C) over the
 * shared listening ledger. Every sum is filtered to
 * ONE section first — Songs, Naat and Qawwali never
 * mix in a top list, a row meta or a Song Info total.
 * Negative stored values clamp to zero, never below.
 * The window itself is the ledger policy's own
 * ([ListeningLedgerPolicy.window]); this helper only
 * aggregates what that window already selected.
 */
internal object ListeningHistoryReportPolicy {

    /** Report periods: 1 / 2 / 6 months, in days. */
    val PERIOD_DAYS = listOf(30, 60, 180)

    const val TOP_LIMIT = 5

    /**
     * Per-song sums for [category] only, keyed by
     * songId. A song with no real play and no real
     * listened time is left out entirely.
     */
    fun bySong(
        records: List<ListeningDailyRecord>,
        category: ContentCategory,
    ): Map<Long, ListeningTopSong> {
        val plays = mutableMapOf<Long, Long>()
        val listened = mutableMapOf<Long, Long>()
        for (record in records) {
            if (record.category != category) continue
            plays[record.songId] = (plays[record.songId] ?: 0L) +
                record.plays.toLong().coerceAtLeast(0L)
            listened[record.songId] =
                (listened[record.songId] ?: 0L) +
                record.listenedMs.coerceAtLeast(0L)
        }
        return plays.keys
            .map { songId ->
                ListeningTopSong(
                    songId = songId,
                    plays = plays[songId] ?: 0L,
                    listenedMs = listened[songId] ?: 0L,
                )
            }
            .filter { it.plays > 0L || it.listenedMs > 0L }
            .associateBy { it.songId }
    }

    /**
     * Most-listened songs of [category]: listened
     * time first, then plays, then songId so the
     * order is stable. [limit] caps the list; the
     * card asks for all and keeps the first five
     * whose title is really in the library.
     */
    fun topSongs(
        records: List<ListeningDailyRecord>,
        category: ContentCategory,
        limit: Int = TOP_LIMIT,
    ): List<ListeningTopSong> =
        bySong(records, category).values
            .sortedWith(
                compareByDescending<ListeningTopSong> {
                    it.listenedMs
                }.thenByDescending { it.plays }
                    .thenBy { it.songId },
            )
            .take(limit.coerceAtLeast(0))

    /**
     * One song's own records for Song Info. When the
     * song's section is known, only that section's
     * rows count; an unknown section still shows the
     * song's own rows (one songId, never a mix of
     * other songs).
     */
    fun forSong(
        records: List<ListeningDailyRecord>,
        songId: Long,
        category: ContentCategory?,
    ): List<ListeningDailyRecord> = records.filter {
        it.songId == songId &&
            (category == null || it.category == category)
    }

    /**
     * App / car / unknown shares as fractions of
     * their own sum (the split bar). All zero when
     * nothing was recorded — no invented share.
     */
    fun splitFractions(
        appMs: Long,
        carMs: Long,
        unknownMs: Long,
    ): List<Float> {
        val parts = listOf(appMs, carMs, unknownMs)
            .map { it.coerceAtLeast(0L) }
        val total = parts.sum()
        if (total <= 0L) return listOf(0f, 0f, 0f)
        return parts.map { it.toFloat() / total.toFloat() }
    }

    /**
     * Whole percents for the split labels, largest
     * remainder first, so they always add to 100
     * when anything was recorded.
     */
    fun splitPercents(
        appMs: Long,
        carMs: Long,
        unknownMs: Long,
    ): List<Int> {
        val parts = listOf(appMs, carMs, unknownMs)
            .map { it.coerceAtLeast(0L) }
        val total = parts.sum()
        if (total <= 0L) return listOf(0, 0, 0)
        val exact = parts.map { it * 100.0 / total }
        val result = exact.map { it.toInt() }.toMutableList()
        var left = 100 - result.sum()
        val order = exact.indices.sortedByDescending {
            exact[it] - result[it]
        }
        var index = 0
        while (left > 0 && order.isNotEmpty()) {
            result[order[index % order.size]]++
            left--
            index++
        }
        return result
    }
}

/**
 * Listening history report for ONE section (v4.55),
 * in the Library Smart tab between the stats card
 * and the goals card. Period chips pick the last
 * 30 / 60 / 180 days; the ledger window, the totals
 * and the top songs all belong to [section] alone.
 *
 * Honest by construction: per-song records start
 * with this update, older listening is never turned
 * into a guessed history, a top song whose title is
 * not in the library is hidden (never invented),
 * and everything stays on this phone. [records] is
 * null while the ledger is still loading, so the
 * empty state is never claimed early.
 */
@Composable
fun ListeningHistoryCard(
    section: ContentCategory,
    songs: List<Song>,
    records: List<ListeningDailyRecord>?,
) {
    var selectedDays by rememberSaveable {
        mutableIntStateOf(
            ListeningHistoryReportPolicy.PERIOD_DAYS.first(),
        )
    }
    val todayEpochDay = remember {
        val now = Calendar.getInstance()
        ListeningGoals.epochDay(
            now.get(Calendar.YEAR),
            now.get(Calendar.MONTH) + 1,
            now.get(Calendar.DAY_OF_MONTH),
        )
    }
    val windowed = remember(records, selectedDays, section) {
        records?.let {
            ListeningLedgerPolicy.window(
                it, todayEpochDay, selectedDays, section,
            )
        }
    }
    val totals = remember(windowed) {
        windowed?.let { ListeningLedgerPolicy.totals(it) }
    }
    // Top five whose title is really in this
    // section's library; a deleted song is skipped,
    // never shown with an invented title.
    val topSongs = remember(windowed, songs, section) {
        val byId = songs
            .filter {
                ContentCategory.isInSection(it.category, section)
            }
            .associateBy { it.id }
        windowed?.let {
            ListeningHistoryReportPolicy
                .topSongs(it, section, Int.MAX_VALUE)
                .mapNotNull { top ->
                    byId[top.songId]?.let { song -> top to song }
                }
                .take(ListeningHistoryReportPolicy.TOP_LIMIT)
        } ?: emptyList()
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Column(
            modifier = Modifier.padding(
                horizontal = 16.dp,
                vertical = 12.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = stringResource(
                    R.string.history_title,
                    stringResource(section.labelRes),
                ),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            Row(
                modifier = Modifier.horizontalScroll(
                    rememberScrollState(),
                ),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ListeningHistoryReportPolicy.PERIOD_DAYS
                    .forEach { days ->
                        FilterChip(
                            selected = selectedDays == days,
                            onClick = { selectedDays = days },
                            label = {
                                Text(
                                    stringResource(
                                        when (days) {
                                            60 ->
                                                R.string
                                                    .history_period_2m
                                            180 ->
                                                R.string
                                                    .history_period_6m
                                            else ->
                                                R.string
                                                    .history_period_1m
                                        },
                                    ),
                                )
                            },
                            modifier = Modifier
                                .heightIn(min = 48.dp),
                        )
                    }
            }
            when {
                totals == null -> Text(
                    text = stringResource(
                        R.string.history_loading,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color =
                        MaterialTheme.colorScheme.onSurfaceVariant,
                )
                totals.listenedMs <= 0L &&
                    totals.plays.toLong() <= 0L -> Text(
                    text = stringResource(R.string.history_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color =
                        MaterialTheme.colorScheme.onSurfaceVariant,
                )
                else -> {
                    Text(
                        text = stringResource(
                            R.string.history_total,
                            formatTotalDuration(
                                totals.listenedMs / 1000L,
                            ),
                        ),
                        style =
                            MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = stringResource(
                            R.string.history_plays_days,
                            totals.plays,
                            totals.activeDays,
                        ),
                        style =
                            MaterialTheme.typography.bodyMedium,
                    )
                    if (topSongs.isNotEmpty()) {
                        Text(
                            text = stringResource(
                                R.string.history_top_title,
                            ),
                            style = MaterialTheme.typography
                                .titleSmall,
                            modifier = Modifier.semantics {
                                heading()
                            },
                        )
                        topSongs.forEachIndexed { index, pair ->
                            val (top, song) = pair
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .semantics(
                                        mergeDescendants = true,
                                    ) {},
                                verticalAlignment =
                                    Alignment.Top,
                                horizontalArrangement =
                                    Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = "${index + 1}",
                                    style = MaterialTheme
                                        .typography.bodyMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme
                                        .colorScheme.primary,
                                )
                                Column(
                                    modifier =
                                        Modifier.weight(1f),
                                ) {
                                    Text(
                                        text = song.title,
                                        style = MaterialTheme
                                            .typography.bodyMedium,
                                        maxLines = 2,
                                        overflow =
                                            TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = stringResource(
                                            R.string
                                                .history_top_meta,
                                            top.plays,
                                            formatTotalDuration(
                                                top.listenedMs /
                                                    1000L,
                                            ),
                                        ),
                                        style = MaterialTheme
                                            .typography.bodySmall,
                                        color = MaterialTheme
                                            .colorScheme
                                            .onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                    ListeningSplit(
                        appMs = totals.appMs,
                        carMs = totals.carMs,
                        unknownMs = totals.unknownMs,
                    )
                }
            }
            Text(
                text = stringResource(R.string.history_honest_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * App vs car split (v4.55): one bar, labelled shares
 * underneath at full width so Urdu labels never
 * squeeze at 360dp. The bar itself is decoration —
 * the labels carry the same numbers for TalkBack,
 * percents included. A zero side shows no segment
 * and no label; unknown route appears only when
 * it really happened.
 */
@Composable
private fun ListeningSplit(
    appMs: Long,
    carMs: Long,
    unknownMs: Long,
) {
    val fractions = ListeningHistoryReportPolicy
        .splitFractions(appMs, carMs, unknownMs)
    if (fractions.all { it <= 0f }) return
    val percents = ListeningHistoryReportPolicy
        .splitPercents(appMs, carMs, unknownMs)
    val colors = listOf(
        MaterialTheme.colorScheme.primary,
        MaterialTheme.colorScheme.tertiary,
        MaterialTheme.colorScheme.outline,
    )
    Text(
        text = stringResource(R.string.history_split_title),
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.semantics { heading() },
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(12.dp)
            .clip(RoundedCornerShape(6.dp))
            .clearAndSetSemantics {},
    ) {
        fractions.forEachIndexed { index, fraction ->
            if (fraction > 0f) {
                Box(
                    modifier = Modifier
                        .weight(fraction)
                        .height(12.dp)
                        .background(colors[index]),
                )
            }
        }
    }
    val labels = listOf(
        Triple(appMs, percents[0], R.string.history_app),
        Triple(carMs, percents[1], R.string.history_car),
        Triple(
            unknownMs, percents[2], R.string.history_unknown,
        ),
    )
    labels.forEach { (ms, percent, labelRes) ->
        if (ms > 0L) {
            Text(
                text = stringResource(
                    labelRes,
                    formatTotalDuration(ms / 1000L),
                    percent,
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}
