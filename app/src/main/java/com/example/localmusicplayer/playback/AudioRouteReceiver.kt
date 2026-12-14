package com.example.localmusicplayer.playback

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.util.Log
import androidx.media3.common.Player
import com.example.localmusicplayer.settings.AppSettingsStore

class AudioRouteReceiver(
    context: Context,
    private val player: Player,
    private val settingsStore: AppSettingsStore,
    private val stateStore: PlaybackStateStore,
) : AudioDeviceCallback() {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private var resumeAfterRouteConnect = false

    fun register(handler: Handler) {
        audioManager.registerAudioDeviceCallback(this, handler)
    }

    fun unregister() {
        audioManager.unregisterAudioDeviceCallback(this)
    }

    override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
        if (removedDevices.none(::isResumeCapableOutput)) return

        val wasPlaying = player.isPlaying || player.playWhenReady
        resumeAfterRouteConnect = wasPlaying &&
            settingsStore.settings.value.autoResumeOnAudioConnect
        if (!stateStore.setRouteResumePending(resumeAfterRouteConnect)) {
            Log.e(TAG, "Unable to persist the pending audio-route resume state.")
        }
        if (wasPlaying) player.pause()
    }

    override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
        if (addedDevices.none(::isResumeCapableOutput)) return

        val resumeWasPending = resumeAfterRouteConnect ||
            stateStore.loadFastPlaybackState().routeResumePending
        resumeAfterRouteConnect = false
        if (!resumeWasPending) return

        if (settingsStore.settings.value.autoResumeOnAudioConnect && !player.isPlaying) {
            player.play()
        }
        if (!stateStore.setRouteResumePending(false)) {
            Log.e(TAG, "Unable to clear the pending audio-route resume state.")
        }
    }

    private fun isResumeCapableOutput(device: AudioDeviceInfo): Boolean {
        if (!device.isSink) return false
        return when (device.type) {
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> true
            AudioDeviceInfo.TYPE_HEARING_AID ->
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER ->
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
            else -> false
        }
    }

    private companion object {
        const val TAG = "AudioRouteReceiver"
    }
}
