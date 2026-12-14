package com.example.localmusicplayer.playback

import android.content.ContentUris
import android.content.Intent
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.example.localmusicplayer.settings.AppSettingsStore
import com.example.localmusicplayer.widget.MusicWidgetProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.min

class PlaybackService : MediaSessionService() {
    inner class LocalBinder : Binder() {
        val service: PlaybackService
            get() = this@PlaybackService
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val localBinder = LocalBinder()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var stateStore: PlaybackStateStore
    private lateinit var settingsStore: AppSettingsStore
    private lateinit var player: ExoPlayer
    private var mediaSession: MediaSession? = null
    private var audioRouteReceiver: AudioRouteReceiver? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var loudnessEnhancerEnabled = false
    private var currentAudioSessionId = C.AUDIO_SESSION_ID_UNSET
    private var primaryFadeFactor = 1f
    private var skipSilenceEnabled = false
    private var preloadPlayer: ExoPlayer? = null
    private var preloadMediaId: String? = null
    private var crossfadeStarted = false
    private var crossfadeStartPositionMs = 0L
    private var handoffPending = false
    private var handoffStartedAtMs = 0L
    private var serviceDestroyed = false

    private val checkpointRunnable = object : Runnable {
        override fun run() {
            savePlaybackState()
            mainHandler.postDelayed(this, CHECKPOINT_INTERVAL_MS)
        }
    }

    private val playbackTicker = object : Runnable {
        override fun run() {
            updateCrossfade()
            mainHandler.postDelayed(this, PLAYBACK_TICK_MS)
        }
    }

    private val fadeInRunnable = object : Runnable {
        override fun run() {
            if (!player.isPlaying || handoffPending) return
            val elapsed = SystemClock.elapsedRealtime() - fadeInStartedAtMs
            primaryFadeFactor = (elapsed.toFloat() / RESUME_FADE_DURATION_MS).coerceIn(0f, 1f)
            applyPrimaryVolume()
            if (primaryFadeFactor < 1f) {
                mainHandler.postDelayed(this, VOLUME_TICK_MS)
            }
        }
    }

    private var fadeInStartedAtMs = 0L

    private val handoffRunnable = object : Runnable {
        override fun run() {
            val nextPlayer = preloadPlayer
            if (!handoffPending || nextPlayer == null || !player.isPlaying) return

            val elapsed = SystemClock.elapsedRealtime() - handoffStartedAtMs
            val progress = (elapsed.toFloat() / HANDOFF_FADE_DURATION_MS).coerceIn(0f, 1f)
            player.volume = progress
            nextPlayer.volume = 1f - progress
            if (progress >= 1f) {
                finishHandoff()
            } else {
                mainHandler.postDelayed(this, VOLUME_TICK_MS)
            }
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
            savePlaybackState()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val nextPlayer = preloadPlayer
            if (
                crossfadeStarted &&
                nextPlayer != null &&
                mediaItemId(mediaItem) == preloadMediaId
            ) {
                beginHandoff(nextPlayer)
            } else {
                clearPreload()
            }
            savePlaybackState()
            MusicWidgetProvider.refresh(this@PlaybackService, player)
        }

        override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
            savePlaybackState()
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            savePlaybackState()
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            savePlaybackState()
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            savePlaybackState()
        }

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            preloadPlayer?.playbackParameters = playbackParameters
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            savePlaybackState()
            MusicWidgetProvider.refresh(this@PlaybackService, player)
            if (!isPlaying) {
                mainHandler.removeCallbacks(fadeInRunnable)
                if (crossfadeStarted || handoffPending) preloadPlayer?.pause()
                return
            }

            if (handoffPending) {
                preloadPlayer?.play()
                startHandoffFade()
            } else {
                startResumeFade()
                preloadPlayer?.takeIf { crossfadeStarted }?.play()
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            savePlaybackState()
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            currentAudioSessionId = audioSessionId
            attachLoudnessEnhancer(audioSessionId)
        }
    }

    override fun onCreate() {
        super.onCreate()
        stateStore = PlaybackStateStore(this)
        settingsStore = AppSettingsStore(this)
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        player = ExoPlayer.Builder(this)
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(false)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
            .apply {
                addListener(playerListener)
            }

        mediaSession = MediaSession.Builder(this, player).build()
        restorePlaybackState(stateStore.consumeAutoResumeRequest())
        audioRouteReceiver = AudioRouteReceiver(this, player, settingsStore, stateStore).also {
            it.register(mainHandler)
        }
        serviceScope.launch(Dispatchers.Main.immediate) {
            settingsStore.settings.collect { settings ->
                setCrossfadeDurationMs(settings.crossfadeDurationMs)
                setPlaybackSpeed(settings.playbackSpeed)
                setSkipSilenceEnabled(settings.skipSilenceEnabled)
                setLoudnessEnhancerEnabled(settings.loudnessEnhancerEnabled)
            }
        }
        mainHandler.postDelayed(checkpointRunnable, CHECKPOINT_INTERVAL_MS)
        mainHandler.postDelayed(playbackTicker, PLAYBACK_TICK_MS)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (
            intent?.action == ACTION_AUTO_RESUME &&
            stateStore.consumeAutoResumeRequest()
        ) {
            if (player.isPlaying || player.playWhenReady) {
                stateStore.setRouteResumePending(false)
            } else {
                restorePlaybackState(autoResume = true)
            }
        }
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        mediaSession

    override fun onBind(intent: Intent?): IBinder? =
        if (intent?.action == ACTION_LOCAL_BIND) localBinder else super.onBind(intent)

    override fun onTaskRemoved(rootIntent: android.content.Intent?) {
        savePlaybackState()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        serviceDestroyed = true
        savePlaybackState()
        audioRouteReceiver?.unregister()
        audioRouteReceiver = null
        serviceScope.cancel()
        mainHandler.removeCallbacksAndMessages(null)
        clearPreload()
        loudnessEnhancer?.release()
        loudnessEnhancer = null
        mediaSession?.release()
        mediaSession = null
        if (::player.isInitialized) {
            player.removeListener(playerListener)
            player.release()
        }
        super.onDestroy()
    }

    fun setCrossfadeDurationMs(durationMs: Int) {
        require(durationMs in MIN_CROSSFADE_MS..MAX_CROSSFADE_MS) {
            "Crossfade duration must be between 0 and 5000 milliseconds."
        }
        if (!stateStore.setCrossfadeDurationMs(durationMs)) {
            Log.e(TAG, "Failed to commit crossfade duration.")
        }
        runOnPlayerThread(::clearPreload)
    }

    fun setPlaybackSpeed(speed: Float) {
        require(speed in MIN_PLAYBACK_SPEED..MAX_PLAYBACK_SPEED) {
            "Playback speed must be between 0.8x and 1.5x."
        }
        runOnPlayerThread {
            val parameters = PlaybackParameters(speed)
            player.playbackParameters = parameters
            preloadPlayer?.playbackParameters = parameters
        }
    }

    fun setSkipSilenceEnabled(enabled: Boolean) {
        runOnPlayerThread {
            skipSilenceEnabled = enabled
            player.setSkipSilenceEnabled(enabled)
            preloadPlayer?.setSkipSilenceEnabled(enabled)
        }
    }

    fun setLoudnessEnhancerEnabled(enabled: Boolean) {
        runOnPlayerThread {
            loudnessEnhancerEnabled = enabled
            if (!enabled) {
                loudnessEnhancer?.release()
                loudnessEnhancer = null
            } else if (currentAudioSessionId != C.AUDIO_SESSION_ID_UNSET) {
                attachLoudnessEnhancer(currentAudioSessionId)
            }
        }
    }

    fun resumePositionForGroup(groupId: String): Long? =
        stateStore.loadResumePosition(groupId)

    private fun restorePlaybackState(autoResume: Boolean = false) {
        val snapshot = stateStore.load()
        val fastState = snapshot.fastPlaybackState
        val activeUri = fastState.activeTrackUri
            ?: snapshot.activeSongId?.let(::uriForStoredMediaId)?.toString()
        val queueUris = fastState.queueUris.ifEmpty {
            snapshot.queueIds.map { id -> uriForStoredMediaId(id).toString() }
        }.ifEmpty {
            listOfNotNull(activeUri)
        }
        if (queueUris.isEmpty()) {
            if (autoResume && !stateStore.setRouteResumePending(false)) {
                Log.e(TAG, "Failed to clear the pending audio-route resume state.")
            }
            return
        }
        if (serviceDestroyed) return

        val activeIndex = queueUris.indexOf(activeUri).takeIf { it >= 0 }
            ?: snapshot.queueIds.indexOf(snapshot.activeSongId).coerceAtLeast(0)
        val items = queueUris.mapIndexed { index, uriText ->
            cachedMediaItem(
                uriText = uriText,
                mediaId = snapshot.queueIds.getOrNull(index) ?: uriText,
                fastState = fastState,
                isActive = uriText == activeUri,
            )
        }
        try {
            player.setMediaItems(
                items,
                activeIndex.coerceIn(items.indices),
                if (fastState.activeTrackUri != null) {
                    fastState.positionMs
                } else {
                    snapshot.positionMs
                }.coerceAtLeast(0L),
            )
            player.shuffleModeEnabled = snapshot.shuffleEnabled
            player.repeatMode = snapshot.repeatMode.coerceIn(
                Player.REPEAT_MODE_OFF,
                Player.REPEAT_MODE_ALL,
            )
            player.prepare()
            if (autoResume && activeUri != null) {
                player.play()
                if (!stateStore.setRouteResumePending(false)) {
                    Log.e(TAG, "Failed to clear the pending audio-route resume state.")
                }
            }
        } catch (exception: IllegalArgumentException) {
            Log.e(TAG, "Unable to restore the cached playback queue.", exception)
            if (autoResume) stateStore.setRouteResumePending(false)
        }
    }

    private fun savePlaybackState() {
        if (!::stateStore.isInitialized || !::player.isInitialized) return

        val activeItem = player.currentMediaItem
        val activeId = mediaItemId(activeItem)
        val queueIds = (0 until player.mediaItemCount)
            .map { index -> mediaItemId(player.getMediaItemAt(index)) }
            .filter(String::isNotBlank)
        val queueUris = (0 until player.mediaItemCount)
            .mapNotNull { index ->
                player.getMediaItemAt(index).localConfiguration?.uri?.toString()
            }
        val groupId = activeItem?.mediaMetadata?.extras?.getString(EXTRA_RESUME_GROUP_ID)
        val positionMs = player.currentPosition.coerceAtLeast(0L)
        val saved = stateStore.saveCurrentPlaybackState(
            PlaybackSnapshot(
                activeSongId = activeId,
                positionMs = positionMs,
                queueIds = queueIds,
                shuffleEnabled = player.shuffleModeEnabled,
                repeatMode = player.repeatMode,
                fastPlaybackState = FastPlaybackState(
                    activeTrackUri = activeItem?.localConfiguration?.uri?.toString(),
                    title = activeItem?.mediaMetadata?.title?.toString(),
                    artist = activeItem?.mediaMetadata?.artist?.toString(),
                    positionMs = positionMs,
                    queueUris = queueUris,
                    wasPlaying = player.playWhenReady &&
                        player.playbackState != Player.STATE_ENDED &&
                        activeItem != null,
                    resumeGroupId = groupId,
                ),
            ),
        )
        if (!saved) Log.e(TAG, "Failed to commit playback state.")
    }

    private fun startResumeFade() {
        mainHandler.removeCallbacks(fadeInRunnable)
        primaryFadeFactor = 0f
        fadeInStartedAtMs = SystemClock.elapsedRealtime()
        applyPrimaryVolume()
        mainHandler.post(fadeInRunnable)
    }

    private fun applyPrimaryVolume() {
        val progress = if (crossfadeStarted && player.duration > 0L) {
            ((player.currentPosition - crossfadeStartPositionMs).toFloat() /
                crossfadeWindowMs().coerceAtLeast(1L)).coerceIn(0f, 1f)
        } else {
            0f
        }
        player.volume = primaryFadeFactor * (1f - progress)
        if (crossfadeStarted) preloadPlayer?.volume = progress
    }

    private fun updateCrossfade() {
        if (!::player.isInitialized || !player.isPlaying || handoffPending) return
        val crossfadeDurationMs = stateStore.getCrossfadeDurationMs().toLong()
        if (crossfadeDurationMs == 0L) {
            clearPreload()
            return
        }
        val nextIndex = player.nextMediaItemIndex
        if (nextIndex == C.INDEX_UNSET || nextIndex == player.currentMediaItemIndex) {
            clearPreload()
            return
        }

        val currentDuration = player.duration
        if (currentDuration <= 0L || currentDuration == C.TIME_UNSET) return
        val nextItem = player.getMediaItemAt(nextIndex)
        if (preloadMediaId != mediaItemId(nextItem)) {
            createPreload(nextItem)
        }

        val nextPlayer = preloadPlayer ?: return
        if (nextPlayer.playbackState != Player.STATE_READY) return
        val windowMs = crossfadeWindowMs()
        if (windowMs <= 0L) return
        val startPositionMs = currentDuration - windowMs
        if (player.currentPosition < startPositionMs) return

        if (!crossfadeStarted) {
            crossfadeStarted = true
            crossfadeStartPositionMs = startPositionMs
            nextPlayer.volume = 0f
            nextPlayer.play()
        }
        applyPrimaryVolume()
    }

    private fun crossfadeWindowMs(): Long {
        val currentDuration = player.duration
        val nextDuration = preloadPlayer?.duration ?: C.TIME_UNSET
        if (currentDuration <= 0L || currentDuration == C.TIME_UNSET) return 0L
        val durationLimit = if (nextDuration > 0L && nextDuration != C.TIME_UNSET) {
            min(currentDuration, nextDuration) / 2L
        } else {
            currentDuration / 2L
        }
        return min(stateStore.getCrossfadeDurationMs().toLong(), durationLimit)
    }

    private fun createPreload(mediaItem: MediaItem) {
        clearPreload()
        preloadMediaId = mediaItemId(mediaItem)
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        preloadPlayer = ExoPlayer.Builder(this)
            .setAudioAttributes(audioAttributes, false)
            .setHandleAudioBecomingNoisy(false)
            .build()
            .apply {
                playbackParameters = player.playbackParameters
                setSkipSilenceEnabled(skipSilenceEnabled)
                volume = 0f
                setMediaItem(mediaItem)
                prepare()
            }
    }

    private fun beginHandoff(nextPlayer: ExoPlayer) {
        val duration = nextPlayer.duration
        val position = nextPlayer.currentPosition.coerceAtLeast(0L)
        val seekPosition = if (duration > 0L && duration != C.TIME_UNSET) {
            position.coerceAtMost(duration)
        } else {
            position
        }
        crossfadeStarted = false
        handoffPending = true
        mainHandler.removeCallbacks(fadeInRunnable)
        player.volume = 0f
        player.pause()
        player.seekTo(seekPosition)
        player.play()
        if (player.isPlaying) startHandoffFade()
    }

    private fun startHandoffFade() {
        if (!handoffPending) return
        handoffStartedAtMs = SystemClock.elapsedRealtime()
        mainHandler.removeCallbacks(handoffRunnable)
        mainHandler.post(handoffRunnable)
    }

    private fun finishHandoff() {
        clearPreload()
        handoffPending = false
        primaryFadeFactor = 1f
        applyPrimaryVolume()
    }

    private fun clearPreload() {
        mainHandler.removeCallbacks(handoffRunnable)
        preloadPlayer?.release()
        preloadPlayer = null
        preloadMediaId = null
        crossfadeStarted = false
        if (!handoffPending && ::player.isInitialized) {
            player.volume = primaryFadeFactor
        }
    }

    private fun attachLoudnessEnhancer(audioSessionId: Int) {
        loudnessEnhancer?.release()
        loudnessEnhancer = null
        if (!loudnessEnhancerEnabled || audioSessionId == C.AUDIO_SESSION_ID_UNSET) return

        try {
            loudnessEnhancer = LoudnessEnhancer(audioSessionId).apply {
                setTargetGain(600)
                setEnabled(true)
            }
        } catch (exception: RuntimeException) {
            Log.e(TAG, "Unable to enable LoudnessEnhancer.", exception)
            loudnessEnhancerEnabled = false
        }
    }

    private fun runOnPlayerThread(action: () -> Unit) {
        check(::player.isInitialized) { "PlaybackService has not been created." }
        if (Looper.myLooper() == player.applicationLooper) {
            action()
        } else {
            mainHandler.post(action)
        }
    }

    private fun uriForStoredMediaId(id: String): Uri {
        val parsedUri = Uri.parse(id)
        return when {
            parsedUri.scheme != null -> parsedUri
            id.toLongOrNull() != null -> ContentUris.withAppendedId(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                id.toLong(),
            )
            else -> Uri.fromFile(File(id))
        }
    }

    private fun cachedMediaItem(
        uriText: String,
        mediaId: String,
        fastState: FastPlaybackState,
        isActive: Boolean,
    ): MediaItem {
        val uri = uriForStoredMediaId(uriText)
        val fallbackTitle = uri.lastPathSegment
            ?.substringAfterLast('/')
            ?.substringBeforeLast('.')
            ?.takeIf(String::isNotBlank)
            ?: "Audio file"
        val metadata = MediaMetadata.Builder()
            .setTitle(
                if (isActive) {
                    fastState.title?.takeIf(String::isNotBlank) ?: fallbackTitle
                } else {
                    fallbackTitle
                },
            )
            .apply {
                if (isActive) {
                    fastState.artist?.takeIf(String::isNotBlank)?.let(::setArtist)
                }
                fastState.resumeGroupId?.takeIf(String::isNotBlank)?.let { groupId ->
                    setExtras(Bundle().apply {
                        putString(EXTRA_RESUME_GROUP_ID, groupId)
                    })
                }
            }
            .build()
        return MediaItem.Builder()
            .setMediaId(mediaId)
            .setUri(uri)
            .setMediaMetadata(metadata)
            .build()
    }

    private fun mediaItemId(mediaItem: MediaItem?): String {
        if (mediaItem == null) return ""
        return mediaItem.mediaId.ifBlank {
            mediaItem.localConfiguration?.uri?.toString().orEmpty()
        }
    }

    companion object {
        const val ACTION_LOCAL_BIND = "com.example.localmusicplayer.action.BIND_PLAYBACK"
        const val ACTION_AUTO_RESUME = "com.example.localmusicplayer.action.AUTO_RESUME"
        const val TAG = "PlaybackService"
        const val EXTRA_RESUME_GROUP_ID = "com.example.localmusicplayer.RESUME_GROUP_ID"
        private const val MIN_CROSSFADE_MS = 0
        private const val MAX_CROSSFADE_MS = 5_000
        private const val CHECKPOINT_INTERVAL_MS = 1_000L
        private const val PLAYBACK_TICK_MS = 50L
        private const val VOLUME_TICK_MS = 50L
        private const val RESUME_FADE_DURATION_MS = 1_500L
        private const val HANDOFF_FADE_DURATION_MS = 250L
        private const val MIN_PLAYBACK_SPEED = 0.8f
        private const val MAX_PLAYBACK_SPEED = 1.5f
    }
}
