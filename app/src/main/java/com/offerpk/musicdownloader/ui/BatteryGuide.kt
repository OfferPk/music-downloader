package com.offerpk.musicdownloader.ui

import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.offerpk.musicdownloader.R

/**
 * Battery-optimisation guide (Gemini P6, v3.33).
 *
 * Many phones quietly stop background downloads and even
 * playback when the app is battery-optimised. The guide is
 * shown exactly once, and only while the phone is actually
 * restricting the app: a phone that already lets the app
 * run never sees it, and dismissing it once means it never
 * nags again. The same guidance stays reachable forever as
 * a card on the Download tab (zero deletion: the one-time
 * dialog is an addition, the card is the permanent door).
 *
 * No new permission: the button opens Android's own battery
 * settings list, where the user chooses. The app never
 * asks for the direct exemption permission.
 */
object BatteryGuidePolicy {

    /** Show the one-time guide only when it can help. */
    fun shouldShowGuide(
        seen: Boolean,
        ignoringOptimizations: Boolean,
    ): Boolean = !seen && !ignoringOptimizations

    /**
     * Already unrestricted: mark the guide seen silently so
     * it never appears later out of nowhere.
     */
    fun shouldMarkSeenSilently(
        seen: Boolean,
        ignoringOptimizations: Boolean,
    ): Boolean = !seen && ignoringOptimizations
}

/** True when Android already lets this app run unrestricted. */
fun isIgnoringBatteryOptimizations(context: Context): Boolean =
    runCatching {
        val power = context.getSystemService(Context.POWER_SERVICE)
            as PowerManager
        power.isIgnoringBatteryOptimizations(context.packageName)
    }.getOrDefault(false)

/**
 * Open Android's battery-optimisation settings list.
 * Returns false (and the caller shows a plain message) when
 * the phone has no such screen — never a crash.
 */
fun openBatterySettings(context: Context): Boolean {
    val intent = Intent(
        Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS,
    )
    if (context !is android.app.Activity) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    return runCatching {
        context.startActivity(intent)
        true
    }.getOrDefault(false)
}

private fun openBatterySettingsOrToast(context: Context) {
    if (!openBatterySettings(context)) {
        Toast.makeText(
            context,
            R.string.battery_guide_open_failed,
            Toast.LENGTH_LONG,
        ).show()
    }
}

/** The one-time guide dialog. Either button ends it forever. */
@Composable
fun BatteryGuideDialog(
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    ResponsiveAlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(R.string.battery_guide_title),
                modifier = Modifier.semantics { heading() },
            )
        },
        text = {
            Text(stringResource(R.string.battery_guide_body))
        },
        confirmButton = {
            TextButton(onClick = onOpenSettings) {
                Text(stringResource(R.string.battery_guide_open))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.battery_guide_dismiss))
            }
        },
    )
}

/**
 * Permanent battery card on the Download tab: live status
 * (restricted / unrestricted, refreshed when the user comes
 * back from settings) plus the same settings button.
 */
@Composable
fun BatteryGuideCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var ignoring by remember {
        mutableStateOf(isIgnoringBatteryOptimizations(context))
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                ignoring = isIgnoringBatteryOptimizations(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }
    Card(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.battery_card_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(
                    if (ignoring) {
                        R.string.battery_card_unrestricted
                    } else {
                        R.string.battery_card_restricted
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(
                onClick = { openBatterySettingsOrToast(context) },
            ) {
                Text(stringResource(R.string.battery_guide_open))
            }
        }
    }
}
