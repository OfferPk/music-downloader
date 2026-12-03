package com.offerpk.musicdownloader.playback

import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter

/**
 * The car connected: start the music by itself. Registered dynamically
 * from the Application, so it works whenever the app process is alive
 * (open the app once after install — it then stays cached). If the app
 * was force-stopped, the "already connected on open" check in
 * MainActivity covers the same case.
 *
 * The service is started with a plain startService (not
 * startForegroundService): the service promotes itself to the foreground
 * as soon as playback starts, which keeps this inside Android 12+'s
 * background-start rules.
 */
class BluetoothReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED) return
        val state = intent.getIntExtra(
            BluetoothA2dp.EXTRA_STATE,
            BluetoothProfile.STATE_DISCONNECTED,
        )
        if (state != BluetoothProfile.STATE_CONNECTED) return
        try {
            val serviceIntent = Intent(context, PlaybackService::class.java)
                .setAction(PlaybackService.ACTION_AUTOPLAY_BT)
            context.startService(serviceIntent)
        } catch (_: Exception) {
            // Background-start restriction or the app was force-stopped:
            // opening the app while connected covers it instead.
        }
    }

    companion object {
        fun intentFilter() =
            IntentFilter(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
    }
}
