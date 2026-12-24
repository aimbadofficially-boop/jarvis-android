package com.jarvis.assistant

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.provider.Settings
import kotlinx.coroutines.delay

/** Bluetooth headsets and speakers: what is paired and connected, and using a headset's microphone. */
object Bluetooth {

    private fun allowed(ctx: Context) = Build.VERSION.SDK_INT < 31 ||
        ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    fun status(ctx: Context): String {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val connected = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .filter { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
            .map { it.productName.toString() }
            .distinct()
        val now = if (connected.isEmpty()) "No Bluetooth audio device is connected."
        else "Connected for audio: " + connected.joinToString(", ") + "."
        if (!allowed(ctx)) return "$now To list paired devices, tap Permissions and allow Nearby devices."
        val adapter = ctx.getSystemService(BluetoothManager::class.java)?.adapter
            ?: return "This phone has no Bluetooth."
        if (!adapter.isEnabled) return "Bluetooth is off."
        val paired = try {
            adapter.bondedDevices.mapNotNull { it.name }
        } catch (e: SecurityException) {
            emptyList<String>()
        }
        return "$now Paired: " + paired.joinToString(", ").ifEmpty { "nothing" } + "."
    }

    fun openSettings(launcher: Context): String {
        launcher.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return "Opened Bluetooth settings."
    }

    /**
     * Runs [block] with a connected Bluetooth headset's microphone, then switches back.
     * Music drops to call quality while this is active, so it is only used while hearing a command.
     */
    @Suppress("DEPRECATION")
    suspend fun <T> withHeadsetMic(ctx: Context, block: suspend () -> T): T {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val headset = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
            .any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
        if (!headset) return block()
        val oldMode = am.mode
        try {
            try {
                am.mode = AudioManager.MODE_IN_COMMUNICATION
                if (Build.VERSION.SDK_INT >= 31) {
                    am.availableCommunicationDevices
                        .firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
                        ?.let { am.setCommunicationDevice(it) }
                } else {
                    am.startBluetoothSco()
                    am.isBluetoothScoOn = true
                }
                delay(800)
            } catch (e: SecurityException) {
                // Fall back to the phone's own microphone.
            }
            return block()
        } finally {
            if (Build.VERSION.SDK_INT >= 31) {
                am.clearCommunicationDevice()
            } else {
                am.isBluetoothScoOn = false
                am.stopBluetoothSco()
            }
            am.mode = oldMode
        }
    }
}
