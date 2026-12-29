package com.offerpk.musicdownloader.data

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.offerpk.musicdownloader.MainActivity
import com.offerpk.musicdownloader.R
import java.util.Calendar
import java.util.concurrent.TimeUnit

/**
 * Gentle listening-goal reminder (v2.87), strictly opt-in.
 *
 * Nothing is scheduled while every section's reminder is off, so
 * an unused feature costs no wake-ups and sends nothing. When the
 * user switches a section's reminder on, one wake-up is armed for
 * the chosen time; it fires at most one quiet notification per
 * section per day, only while that section's weekly goal is set
 * and not yet met, then re-arms for the next day. Sections are
 * named separately in the notification — minutes are never added
 * across Songs / Naat / Qawwali.
 *
 * Honest limit: WorkManager may defer the wake-up in deep sleep
 * or battery saver, so the reminder can arrive later than the
 * chosen minute; it is never sent early and never repeats the
 * same day.
 */
class ListeningGoalReminderWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        runCatching { checkAndNotify(applicationContext) }
        runCatching { ListeningGoalReminderWork.sync(applicationContext) }
        return Result.success()
    }

    private fun checkAndNotify(context: Context) {
        val settings = SettingsStore(context)
        val now = Calendar.getInstance()
        val today = ListeningGoals.epochDay(
            now.get(Calendar.YEAR),
            now.get(Calendar.MONTH) + 1,
            now.get(Calendar.DAY_OF_MONTH),
        )
        val minuteOfDay = now.get(Calendar.HOUR_OF_DAY) * 60 +
            now.get(Calendar.MINUTE)
        val history = ListeningGoals.decodeHistory(
            settings.listeningHistory,
            today,
        )
        val configs = ListeningGoals.decodeConfigs(
            settings.listeningGoals,
        )
        val due = configs.mapNotNull { config ->
            val progress = ListeningGoals.progress(
                history,
                config,
                today,
            )
            if (ListeningGoals.shouldRemind(
                    config,
                    progress,
                    today,
                    minuteOfDay,
                )
            ) {
                config to progress
            } else {
                null
            }
        }
        if (due.isEmpty()) return

        // Mark first, so a crash after posting can never resend
        // the same day's reminder.
        settings.listeningGoals = ListeningGoals.encodeConfigs(
            configs.map { config ->
                if (due.any { it.first.category == config.category }) {
                    config.copy(lastReminderEpochDay = today)
                } else {
                    config
                }
            },
        )
        postNotification(context, due.map { it.second })
    }

    private fun postNotification(
        context: Context,
        due: List<ListeningGoalProgress>,
    ) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            // The user opted in but notifications are off for the
            // app: stay silent, never nag for the permission here.
            return
        }
        val manager = context.getSystemService(
            Context.NOTIFICATION_SERVICE,
        ) as NotificationManager
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.goal_reminder_channel),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = context.getString(
                        R.string.goal_reminder_channel_desc,
                    )
                },
            )
        }
        val lines = due.map { progress ->
            context.getString(
                R.string.goal_reminder_line,
                context.getString(progress.category.labelRes),
                progress.remainingMinutes,
                progress.weeklyTargetMinutes,
            )
        }
        val openApp = PendingIntent.getActivity(
            context,
            NotificationDestination.LIBRARY_GOALS.requestCode,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
                // Land on the goals card (v4.45).
                putExtra(
                    EXTRA_OPEN_DESTINATION,
                    NotificationDestination.LIBRARY_GOALS.name,
                )
            },
            PendingIntent.FLAG_UPDATE_CURRENT or
                PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(
                context.getString(R.string.goal_reminder_notif_title),
            )
            .setContentText(lines.first())
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText(lines.joinToString("\n")),
            )
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setAutoCancel(true)
            .setContentIntent(openApp)
            .build()
        NotificationManagerCompat.from(context)
            .notify(NOTIFICATION_ID, notification)
    }

    companion object {
        private const val CHANNEL_ID = "listening_goal_reminders"
        private const val NOTIFICATION_ID = 2870
    }
}

/** Keeps the one reminder wake-up in step with the opt-in choices. */
object ListeningGoalReminderWork {

    private const val UNIQUE_WORK = "listening-goal-reminder"

    /**
     * (Re)schedule the wake-up. Called when a goal or reminder
     * choice changes and after each firing. Nothing is scheduled
     * while no section has opted in.
     */
    fun sync(context: Context) {
        val settings = SettingsStore(context)
        val configs = ListeningGoals.decodeConfigs(
            settings.listeningGoals,
        )
        val workManager = WorkManager.getInstance(context)
        val now = Calendar.getInstance()
        val today = ListeningGoals.epochDay(
            now.get(Calendar.YEAR),
            now.get(Calendar.MONTH) + 1,
            now.get(Calendar.DAY_OF_MONTH),
        )
        val minuteOfDay = now.get(Calendar.HOUR_OF_DAY) * 60 +
            now.get(Calendar.MINUTE)
        val waitMinutes = ListeningGoals.minutesUntilNextReminder(
            configs,
            today,
            minuteOfDay,
        )
        if (waitMinutes == null) {
            workManager.cancelUniqueWork(UNIQUE_WORK)
            return
        }
        // Fire a few seconds into the chosen minute, not on its
        // edge, so the decision sees the new minute. If the chosen
        // time already passed today and no reminder fired yet, the
        // wait is until tomorrow by design: a gentle reminder is
        // never a surprise late-night ping for a missed slot.
        val request =
            OneTimeWorkRequestBuilder<ListeningGoalReminderWorker>()
            .setInitialDelay(waitMinutes * 60L + 5L, TimeUnit.SECONDS)
            .build()
        workManager.enqueueUniqueWork(
            UNIQUE_WORK,
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }
}
