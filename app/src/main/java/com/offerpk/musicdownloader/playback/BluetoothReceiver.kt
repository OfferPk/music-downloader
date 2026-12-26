package com.offerpk.musicdownloader.playback

import android.bluetooth.BluetoothA2dp
import androidx.media3.common.util.UnstableApi
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import com.offerpk.musicdownloader.data.SettingsStore

/**
 * The car connected: start the music by itself. Registered dynamically
 * from the Application, so it works whenever the app process is alive
 * (open the app once after install — it then stays cached). If the app
 * was force-stopped, the "already connected on open" check in
 * MainActivity covers the same case.
 *
 * Only a car counts: earbuds, headphones and speakers also
 * connect over A2DP, and reacting to those is a surprise nobody
 * asked for. The device is recognised by its Bluetooth class first
 * (car audio), then by its name (brand / "car" / "auto" …). A device
 * that cannot be recognised as a car does nothing — pressing
 * play still works as always.
 *
 * What a car connect may do is decided by the pure
 * [carConnectAction]: opening the car mode dashboard and
 * auto-playing are separate explicit opt-ins, both off by
 * default, so connecting a car by itself neither opens a screen
 * nor starts music. A background activity start can be refused
 * by Android; opening the app while already connected then
 * covers the dashboard case (MainActivity checks on launch).
 *
 * The service is started with a plain startService (not
 * startForegroundService): the service promotes itself to the foreground
 * as soon as playback starts, which keeps this inside Android 12+'s
 * background-start rules.
 */
class BluetoothReceiver : BroadcastReceiver() {
    @androidx.annotation.OptIn(markerClass = [UnstableApi::class])
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED) return
        val state = intent.getIntExtra(
            BluetoothA2dp.EXTRA_STATE,
            BluetoothProfile.STATE_DISCONNECTED,
        )
        if (state != BluetoothProfile.STATE_CONNECTED) return
        val settings = SettingsStore(context)
        val device = deviceFrom(intent)
        val chosen = settings.carDeviceAddress
        val deviceAddress = runCatching { device?.address }.getOrNull().orEmpty()
        if (chosen.isNotBlank() && !chosen.equals(deviceAddress, ignoreCase = true)) {
            if (settings.bluetoothAutoplay) {
                settings.carAutoLastResult = "wrong_device"
            }
            return
        }
        val action = carConnectAction(
            isCar = chosen.isNotBlank() || isCarDevice(device),
            settings = CarConnectSettings(
                openCarModeOnConnect = settings.carModeOpenOnBluetooth,
                autoPlayOnConnect = settings.bluetoothAutoplay,
            ),
        )
        if (action == CarConnectAction.NOTHING) return
        if (action.autoPlays) {
            try {
                val serviceIntent =
                    Intent(context, PlaybackService::class.java)
                        .setAction(PlaybackService.ACTION_AUTOPLAY_BT)
                context.startService(serviceIntent)
            } catch (_: Exception) {
                // Background-start restriction or the app was
                // force-stopped: opening the app while connected
                // covers it instead.
            }
        }
        if (action.opensCarMode) {
            try {
                val activityIntent = Intent()
                    .setClassName(
                        context,
                        "com.offerpk.musicdownloader.MainActivity",
                    )
                    .putExtra(EXTRA_OPEN_CAR_MODE, true)
                    .addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP,
                    )
                context.startActivity(activityIntent)
            } catch (_: Exception) {
                // Background activity start refused: the launch
                // check in MainActivity opens car mode when the
                // user opens the app while still connected.
            }
        }
    }

    companion object {
        fun intentFilter() =
            IntentFilter(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)

        @Suppress("DEPRECATION")
        private fun deviceFrom(intent: Intent): BluetoothDevice? =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(
                    BluetoothDevice.EXTRA_DEVICE,
                    BluetoothDevice::class.java,
                )
            } else {
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
            }

        /**
         * True only when [device] looks like a car. Reading the class /
         * name needs BLUETOOTH_CONNECT on Android 12+; without it the
         * device cannot be verified as a car, so no auto-play.
         */
        fun isCarDevice(device: BluetoothDevice?): Boolean {
            if (device == null) return false
            val deviceClass: Int?
            val name: String?
            try {
                deviceClass = device.bluetoothClass?.deviceClass
                name = device.name
            } catch (_: SecurityException) {
                return false
            }
            return isCar(deviceClass, name)
        }

        /**
         * True when a car-like A2DP output is connected right now (the
         * "opened the app while already connected" case). Only the
         * product name is available here, so this uses the same name
         * check as [isCarDevice]; any other A2DP device (earbuds,
         * speaker) does not count.
         */
        fun isCarAudioConnected(context: Context): Boolean {
            val audioManager =
                context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                    ?: return false
            val settings = SettingsStore(context)
            return audioManager
                .getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                .any { device ->
                    device.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP &&
                        carLaunchMatches(
                            chosenAddress = settings.carDeviceAddress,
                            chosenName = settings.carDeviceName,
                            deviceAddress = if (
                                Build.VERSION.SDK_INT >=
                                Build.VERSION_CODES.P
                            ) {
                                runCatching { device.address }
                                    .getOrNull()
                            } else {
                                null
                            },
                            deviceName = device.productName
                                ?.toString(),
                            nameLooksCar = isCar(
                                deviceClass = null,
                                name = device.productName
                                    ?.toString(),
                            ),
                        )
                }
        }

        private fun isCar(deviceClass: Int?, name: String?): Boolean {
            // The class is the strongest signal when the device reports one.
            if (deviceClass == BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO) return true
            if (deviceClass in NON_CAR_CLASSES) return false
            // Hands-free / uncategorised / unknown class (many car kits
            // report these): fall through to the name.
            return isCarName(name)
        }

        private fun isCarName(name: String?): Boolean {
            val lower = name?.lowercase()?.trim().orEmpty()
            if (lower.isEmpty()) return false
            if (NON_CAR_NAME_HINTS.any { lower.contains(it) }) return false
            if (CAR_NAME_HINTS.any { lower.contains(it) }) return true
            // "CAR_KIT", "MyCar", "CarAudio" … but not "SD Card".
            return lower.contains("car") && !lower.contains("card")
        }

        /** Classes that are definitely not a car, whatever the name says. */
        private val NON_CAR_CLASSES = setOf(
            BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET,
            BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES,
            BluetoothClass.Device.AUDIO_VIDEO_LOUDSPEAKER,
            BluetoothClass.Device.AUDIO_VIDEO_PORTABLE_AUDIO,
            BluetoothClass.Device.AUDIO_VIDEO_HIFI_AUDIO,
            BluetoothClass.Device.AUDIO_VIDEO_MICROPHONE,
            BluetoothClass.Device.AUDIO_VIDEO_SET_TOP_BOX,
        )

        /** Name hints for earbuds / headphones / speakers — never a car. */
        private val NON_CAR_NAME_HINTS = listOf(
            "airpods", "earbuds", "earbud", "buds", "headphone", "headset",
            "neckband", "tws", "speaker", "soundbar", "soundlink",
            "homepod", "echo", "flip", "charge", "pulse", "boom",
        )

        /** Car brands and head-unit names commonly seen as device names. */
        private val CAR_NAME_HINTS = listOf(
            "auto", "android auto", "carplay", "head unit", "uconnect",
            "mylink", "entune", "hondalink", "sync",
            "toyota", "honda", "suzuki", "kia", "hyundai", "nissan",
            "mitsubishi", "mazda", "ford", "chevrolet", "chevy",
            "volkswagen", "bmw", "audi", "mercedes", "benz", "lexus",
            "jeep", "dodge", "gmc", "subaru", "peugeot", "renault",
            "fiat", "skoda", "volvo", "tesla", "changan", "proton",
            "perodua", "daihatsu", "isuzu", "haval", "byd", "chery",
        )
    }
}


/**
 * Launch-time car recognition (v3.79): when the user
 * chose a specific car, only that device counts — by
 * address where Android exposes it, else by the chosen
 * name — so another car-like device cannot open Car
 * Mode/auto-play, and a chosen car whose name carries
 * no car hint is still recognised. With no choice, the
 * old name/class guess stands exactly as before.
 */
fun carLaunchMatches(
    chosenAddress: String,
    chosenName: String,
    deviceAddress: String?,
    deviceName: String?,
    nameLooksCar: Boolean,
): Boolean {
    if (chosenAddress.isBlank() && chosenName.isBlank()) {
        return nameLooksCar
    }
    if (!deviceAddress.isNullOrBlank() &&
        chosenAddress.isNotBlank()
    ) {
        return chosenAddress.equals(deviceAddress, true)
    }
    return chosenName.isNotBlank() &&
        chosenName.equals(deviceName?.trim(), true)
}
