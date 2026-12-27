package com.offerpk.musicdownloader.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.ListeningGoalConfig
import com.offerpk.musicdownloader.data.ListeningGoalReminderWork
import com.offerpk.musicdownloader.data.ListeningGoals
import com.offerpk.musicdownloader.data.SettingsStore
import java.util.Calendar

/**
 * Listening goal + streak card for ONE section (v2.87), shown in
 * the Library Smart tab under that section's stats. The goal,
 * the weekly minutes, the streak and the opt-in reminder all
 * belong to [section] alone — switching section shows that
 * section's own numbers, never a mixed total.
 *
 * Minutes are real seconds actually played, recorded from this
 * version on; older play counts are never turned into invented
 * minutes, so the card honestly starts at zero.
 */
@Composable
fun ListeningGoalsCard(section: ContentCategory) {
    val context = LocalContext.current
    val settings = remember { SettingsStore(context) }
    val today = remember {
        val now = Calendar.getInstance()
        ListeningGoals.epochDay(
            now.get(Calendar.YEAR),
            now.get(Calendar.MONTH) + 1,
            now.get(Calendar.DAY_OF_MONTH),
        )
    }
    var configs by remember {
        mutableStateOf(
            ListeningGoals.decodeConfigs(settings.listeningGoals),
        )
    }
    val history = remember(section) {
        ListeningGoals.decodeHistory(settings.listeningHistory, today)
    }
    val config = ListeningGoals.configFor(configs, section)
    val progress = ListeningGoals.progress(history, config, today)

    // Keep the opt-in reminder wake-up in step (also repairs it
    // if the system dropped the scheduled work).
    LaunchedEffect(Unit) {
        ListeningGoalReminderWork.sync(context)
    }

    fun save(updated: ListeningGoalConfig) {
        configs = ListeningGoals.sanitizeConfigs(
            configs.map {
                if (it.category == section) updated else it
            },
        )
        settings.listeningGoals =
            ListeningGoals.encodeConfigs(configs)
        ListeningGoalReminderWork.sync(context)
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
                    R.string.goal_title,
                    stringResource(section.labelRes),
                ),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            if (config.isGoalOn) {
                Text(
                    text = stringResource(
                        R.string.goal_week_progress,
                        progress.weekMinutes,
                        progress.weeklyTargetMinutes,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                LinearProgressIndicator(
                    progress = { progress.percent / 100f },
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics {
                            contentDescription = "${progress.percent}%"
                        },
                )
                Text(
                    text = if (progress.isMet) {
                        stringResource(R.string.goal_met)
                    } else {
                        stringResource(
                            R.string.goal_remaining,
                            progress.remainingMinutes,
                        )
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else {
                Text(
                    text = stringResource(
                        R.string.goal_week_no_target,
                        progress.weekMinutes,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Text(
                text = stringResource(
                    R.string.goal_today_streak,
                    progress.todayMinutes,
                    progress.streakDays,
                    progress.activeDaysThisWeek,
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = stringResource(R.string.goal_target_label),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.horizontalScroll(
                    rememberScrollState(),
                ),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ListeningGoals.TARGET_PRESETS.forEach { preset ->
                    FilterChip(
                        selected =
                            config.weeklyTargetMinutes == preset,
                        onClick = {
                            save(
                                config.copy(
                                    weeklyTargetMinutes = preset,
                                ),
                            )
                        },
                        label = {
                            Text(
                                if (preset == 0) {
                                    stringResource(R.string.goal_off)
                                } else {
                                    stringResource(
                                        R.string.goal_minutes,
                                        preset,
                                    )
                                },
                            )
                        },
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(
                            R.string.goal_reminder_title,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = stringResource(
                            R.string.goal_reminder_desc,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color =
                            MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                val reminderLabel = stringResource(
                    R.string.goal_reminder_title,
                )
                Switch(
                    modifier = Modifier.semantics {
                        contentDescription = reminderLabel
                    },
                    checked = config.reminderEnabled,
                    onCheckedChange = { enabled ->
                        save(config.copy(reminderEnabled = enabled))
                    },
                )
            }
            if (config.reminderEnabled) {
                Row(
                    modifier = Modifier.horizontalScroll(
                        rememberScrollState(),
                    ),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ListeningGoals.REMINDER_PRESETS.forEach { minute ->
                        FilterChip(
                            selected =
                                config.reminderMinuteOfDay == minute,
                            onClick = {
                                save(
                                    config.copy(
                                        reminderMinuteOfDay = minute,
                                    ),
                                )
                            },
                            label = {
                                Text(reminderTimeLabel(minute))
                            },
                        )
                    }
                }
                if (!config.isGoalOn) {
                    Text(
                        text = stringResource(
                            R.string.goal_reminder_needs_target,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color =
                            MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(
                text = stringResource(R.string.goal_honest_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** "9:00 AM" style label for a reminder minute-of-day preset. */
private fun reminderTimeLabel(minuteOfDay: Int): String {
    val hour24 = minuteOfDay / 60
    val minute = minuteOfDay % 60
    val suffix = if (hour24 < 12) "AM" else "PM"
    val hour12 = when {
        hour24 == 0 -> 12
        hour24 > 12 -> hour24 - 12
        else -> hour24
    }
    return "%d:%02d %s".format(hour12, minute, suffix)
}
