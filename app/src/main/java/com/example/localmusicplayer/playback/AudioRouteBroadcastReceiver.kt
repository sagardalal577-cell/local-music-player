package com.example.localmusicplayer.playback

import android.app.ForegroundServiceStartNotAllowedException
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.example.localmusicplayer.settings.AppSettingsStore

class AudioRouteBroadcastReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_ACL_CONNECTED -> Unit
            ACTION_HEADSET_PLUG -> {
                if (intent.getIntExtra(EXTRA_HEADSET_STATE, STATE_HEADSET_UNPLUGGED) != STATE_HEADSET_PLUGGED) {
                    return
                }
            }
            ACTION_A2DP_CONNECTION_STATE_CHANGED -> {
                if (
                    intent.getIntExtra(
                        BluetoothProfile.EXTRA_STATE,
                        BluetoothProfile.STATE_DISCONNECTED,
                    ) != BluetoothProfile.STATE_CONNECTED
                ) {
                    return
                }
            }
            else -> return
        }

        if (!AppSettingsStore(context).settings.value.autoResumeOnAudioConnect) return

        val stateStore = PlaybackStateStore(context)
        val cachedState = stateStore.loadFastPlaybackState()
        if (
            cachedState.activeTrackUri.isNullOrBlank() ||
            (!cachedState.wasPlaying && !cachedState.routeResumePending)
        ) {
            return
        }
        if (!stateStore.requestAutoResume()) return

        val serviceIntent = Intent(context, PlaybackService::class.java)
            .setAction(PlaybackService.ACTION_AUTO_RESUME)
        try {
            context.startForegroundService(serviceIntent)
        } catch (exception: Exception) {
            stateStore.cancelAutoResumeRequest()
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    exception is ForegroundServiceStartNotAllowedException ->
                    Log.w(TAG, "Android denied the background playback service start.", exception)
                exception is SecurityException ->
                    Log.e(TAG, "Missing permission to start playback from an audio-route event.", exception)
                exception is IllegalStateException ->
                    Log.e(TAG, "Unable to start playback from an audio-route event.", exception)
                else ->
                    Log.e(TAG, "Unexpected failure starting playback from an audio-route event.", exception)
            }
        }
    }

    private companion object {
        const val ACTION_ACL_CONNECTED = "android.bluetooth.device.action.ACL_CONNECTED"
        const val ACTION_HEADSET_PLUG = "android.intent.action.HEADSET_PLUG"
        const val ACTION_A2DP_CONNECTION_STATE_CHANGED =
            "android.bluetooth.a2dp.profile.action.CONNECTION_STATE_CHANGED"
        const val EXTRA_HEADSET_STATE = "state"
        const val STATE_HEADSET_UNPLUGGED = 0
        const val STATE_HEADSET_PLUGGED = 1
        const val TAG = "AudioRouteBroadcast"
    }
}
