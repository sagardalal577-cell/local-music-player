package com.example.localmusicplayer.playback

import android.content.ContentUris
import android.content.Intent
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.audiofx.LoudnessEnhancer
import android.media.audiofx.Visualizer
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.OpenableColumns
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
import com.example.localmusicplayer.library.ArtworkCache
import com.example.localmusicplayer.library.isNumericMediaStoreId
import com.example.localmusicplayer.settings.AppSettingsStore
import com.example.localmusicplayer.widget.MusicWidgetProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.min

class PlaybackService : MediaSessionService() {
    private data class RestoredTrackMetadata(
        val title: String?,
        val displayName: String?,
        val artist: String?,
        val album: String?,
        val albumId: Long?,
        val durationMs: Long?,
    )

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
    private lateinit var audioManager: AudioManager
    private var mediaSession: MediaSession? = null
    private var audioDeviceCallback: AudioDeviceCallback? = null
    private var pendingAutoResume: Runnable? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var silenceVisualizer: Visualizer? = null
    private var loudnessEnhancerEnabled = false
    private var currentAudioSessionId = C.AUDIO_SESSION_ID_UNSET
    private var primaryFadeFactor = 1f
    @Volatile
    private var skipSilenceEnabled = false
    @Volatile
    private var savedPlaybackSpeed = 1f
    @Volatile
    private var playbackActive = false
    private val silenceStateLock = Any()
    private var silentSinceElapsedMs: Long? = null
    private var silenceBoostActive = false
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
            preloadQueueArtwork()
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
            resetSilenceBoost()
            applyPlaybackSpeed(savedPlaybackSpeed)
            if (currentAudioSessionId != C.AUDIO_SESSION_ID_UNSET) {
                attachLoudnessEnhancer(currentAudioSessionId)
            }
            preloadQueueArtwork()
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
            preloadPlayer?.playbackParameters = if (isSilenceBoostActive()) {
                PlaybackParameters(savedPlaybackSpeed)
            } else {
                playbackParameters
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) {
                applyPlaybackSpeed(savedPlaybackSpeed)
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            playbackActive = isPlaying
            savePlaybackState()
            MusicWidgetProvider.refresh(this@PlaybackService, player)
            if (!isPlaying) {
                resetSilenceBoost()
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
            updateSkipSilenceMode(audioSessionId)
        }
    }

    override fun onCreate() {
        super.onCreate()
        stateStore = PlaybackStateStore(this)
        settingsStore = AppSettingsStore(this)
        savedPlaybackSpeed = settingsStore.settings.value.playbackSpeed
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
        audioManager = getSystemService(AudioManager::class.java)
        audioDeviceCallback = object : AudioDeviceCallback() {
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                if (removedDevices.none(::isResumeCapableOutput)) return
                if (hasResumeCapableOutput()) return

                pendingAutoResume?.let(mainHandler::removeCallbacks)
                pendingAutoResume = null
                val wasPlaying = player.isPlaying || player.playWhenReady
                val shouldResume = wasPlaying &&
                    settingsStore.settings.value.autoResumeOnAudioConnect
                if (!stateStore.setRouteResumePending(shouldResume)) {
                    Log.e(TAG, "Unable to persist the pending audio-route resume state.")
                }
                if (wasPlaying) player.pause()
            }

            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                if (addedDevices.none(::isResumeCapableOutput)) return

                if (
                    settingsStore.settings.value.autoResumeOnAudioConnect &&
                    player.mediaItemCount > 0 &&
                    player.playbackState != Player.STATE_ENDED
                ) {
                    scheduleAutoResume()
                } else if (!stateStore.setRouteResumePending(false)) {
                    Log.e(TAG, "Unable to clear the pending audio-route resume state.")
                }
            }
        }.also { callback ->
            audioManager.registerAudioDeviceCallback(callback, mainHandler)
        }
        restorePlaybackState(stateStore.consumeAutoResumeRequest())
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
            } else if (player.mediaItemCount > 0) {
                scheduleAutoResume()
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
        audioDeviceCallback?.let(audioManager::unregisterAudioDeviceCallback)
        audioDeviceCallback = null
        serviceScope.cancel()
        mainHandler.removeCallbacksAndMessages(null)
        pendingAutoResume = null
        clearPreload()
        loudnessEnhancer?.release()
        loudnessEnhancer = null
        silenceVisualizer?.release()
        silenceVisualizer = null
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
            "Playback speed must be between 1.0x and 2.0x."
        }
        savedPlaybackSpeed = speed
        runOnPlayerThread {
            applyPlaybackSpeed(savedPlaybackSpeed)
        }
    }

    fun setSkipSilenceEnabled(enabled: Boolean) {
        runOnPlayerThread {
            skipSilenceEnabled = enabled
            resetSilenceBoost()
            updateSkipSilenceMode(currentAudioSessionId)
            applyPlaybackSpeed(savedPlaybackSpeed)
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
        val activeIndex = queueUris.indexOf(activeUri).takeIf { it >= 0 }
            ?: snapshot.queueIds.indexOf(snapshot.activeSongId).coerceAtLeast(0)
        serviceScope.launch {
            val items = try {
                withContext(Dispatchers.IO) {
                    queueUris.mapIndexed { index, uriText ->
                        cachedMediaItem(
                            uriText = uriText,
                            mediaId = snapshot.queueIds.getOrNull(index) ?: uriText,
                            fastState = fastState,
                            isActive = uriText == activeUri,
                        )
                    }
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                Log.e(TAG, "Unable to rebuild the cached playback queue.", exception)
                if (autoResume && !stateStore.setRouteResumePending(false)) {
                    Log.e(TAG, "Failed to clear the pending audio-route resume state.")
                }
                return@launch
            }
            withContext(Dispatchers.Main.immediate) {
                if (serviceDestroyed) return@withContext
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
                        scheduleAutoResume()
                    }
                } catch (exception: IllegalArgumentException) {
                    Log.e(TAG, "Unable to restore the cached playback queue.", exception)
                    if (autoResume && !stateStore.setRouteResumePending(false)) {
                        Log.e(TAG, "Failed to clear the pending audio-route resume state.")
                    }
                }
            }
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

    private fun preloadQueueArtwork() {
        if (!::player.isInitialized || player.mediaItemCount == 0) return
        val queueIndices = setOf(
            player.currentMediaItemIndex,
            player.nextMediaItemIndex,
            player.previousMediaItemIndex,
        )
        queueIndices.forEach { index ->
            if (index !in 0 until player.mediaItemCount) return@forEach
            val item = player.getMediaItemAt(index)
            val uri = item.localConfiguration?.uri ?: item.mediaMetadata.artworkUri
                ?: return@forEach
            ArtworkCache.preload(
                this,
                uri,
                fallbackArtworkUri = item.mediaMetadata.artworkUri,
            )
        }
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
                playbackParameters = PlaybackParameters(savedPlaybackSpeed)
                setSkipSilenceEnabled(skipSilenceEnabled && silenceVisualizer == null)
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

        val enhancer = try {
            LoudnessEnhancer(audioSessionId)
        } catch (exception: RuntimeException) {
            Log.e(TAG, "Unable to enable LoudnessEnhancer.", exception)
            return
        }
        try {
            enhancer.setTargetGain(800)
            enhancer.enabled = true
            loudnessEnhancer = enhancer
        } catch (exception: RuntimeException) {
            enhancer.release()
            Log.e(TAG, "Unable to enable LoudnessEnhancer.", exception)
        }
    }

    private fun applyPlaybackSpeed(speed: Float) {
        val parameters = PlaybackParameters(
            if (isSilenceBoostActive()) SKIP_SILENCE_SPEED else speed,
        )
        player.playbackParameters = parameters
        preloadPlayer?.playbackParameters = PlaybackParameters(speed)
    }

    private fun updateSkipSilenceMode(audioSessionId: Int) {
        resetSilenceBoost()
        silenceVisualizer?.release()
        silenceVisualizer = null
        synchronized(silenceStateLock) {
            silentSinceElapsedMs = null
        }

        if (
            skipSilenceEnabled &&
            audioSessionId != C.AUDIO_SESSION_ID_UNSET &&
            checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            val visualizer = try {
                Visualizer(audioSessionId)
            } catch (exception: RuntimeException) {
                Log.e(
                    TAG,
                    "Unable to enable silence analysis; using native silence skipping.",
                    exception,
                )
                null
            }
            if (visualizer != null) {
                try {
                    visualizer.captureSize = Visualizer.getCaptureSizeRange()[1]
                    visualizer.setDataCaptureListener(
                        object : Visualizer.OnDataCaptureListener {
                            override fun onWaveFormDataCapture(
                                visualizer: Visualizer,
                                waveform: ByteArray,
                                samplingRate: Int,
                            ) {
                                updateSilenceBoost(isSilentWaveform(waveform))
                            }

                            override fun onFftDataCapture(
                                visualizer: Visualizer,
                                fft: ByteArray,
                                samplingRate: Int,
                            ) = Unit
                        },
                        Visualizer.getMaxCaptureRate() / 2,
                        true,
                        false,
                    )
                    visualizer.enabled = true
                    silenceVisualizer = visualizer
                } catch (exception: RuntimeException) {
                    visualizer.release()
                    Log.e(
                        TAG,
                        "Unable to enable silence analysis; using native silence skipping.",
                        exception,
                    )
                }
            }
        }

        val useNativeSilenceSkipping = skipSilenceEnabled && silenceVisualizer == null
        player.setSkipSilenceEnabled(useNativeSilenceSkipping)
        preloadPlayer?.setSkipSilenceEnabled(useNativeSilenceSkipping)
    }

    private fun updateSilenceBoost(isSilent: Boolean) {
        if (serviceDestroyed || !playbackActive) return
        val now = SystemClock.elapsedRealtime()
        var shouldAccelerate = false
        var shouldRestoreSpeed = false
        synchronized(silenceStateLock) {
            if (!skipSilenceEnabled) return
            if (isSilent) {
                val silentSince = silentSinceElapsedMs ?: now.also {
                    silentSinceElapsedMs = it
                }
                if (!silenceBoostActive && now - silentSince >= SILENCE_BOOST_DELAY_MS) {
                    silenceBoostActive = true
                    shouldAccelerate = true
                }
            } else {
                silentSinceElapsedMs = null
                if (silenceBoostActive) {
                    silenceBoostActive = false
                    shouldRestoreSpeed = true
                }
            }
        }
        if (shouldAccelerate) {
            runOnPlayerThread {
                if (!serviceDestroyed && skipSilenceEnabled && isSilenceBoostActive()) {
                    player.playbackParameters = PlaybackParameters(SKIP_SILENCE_SPEED)
                }
            }
        } else if (shouldRestoreSpeed) {
            runOnPlayerThread {
                if (!serviceDestroyed && skipSilenceEnabled && !isSilenceBoostActive()) {
                    applyPlaybackSpeed(savedPlaybackSpeed)
                }
            }
        }
    }

    private fun resetSilenceBoost() {
        val wasActive = synchronized(silenceStateLock) {
            silentSinceElapsedMs = null
            val wasBoosted = silenceBoostActive
            silenceBoostActive = false
            wasBoosted
        }
        if (wasActive && ::player.isInitialized) {
            player.playbackParameters = PlaybackParameters(savedPlaybackSpeed)
        }
    }

    private fun isSilenceBoostActive(): Boolean =
        synchronized(silenceStateLock) { silenceBoostActive }

    private fun isSilentWaveform(waveform: ByteArray): Boolean {
        if (waveform.isEmpty()) return false
        var sumSquares = 0L
        var peak = 0
        waveform.forEach { sample ->
            val amplitude = kotlin.math.abs((sample.toInt() and 0xFF) - 128)
            sumSquares += amplitude.toLong() * amplitude
            peak = maxOf(peak, amplitude)
        }
        val rms = kotlin.math.sqrt(sumSquares.toDouble() / waveform.size)
        return rms <= SILENCE_RMS_THRESHOLD && peak <= SILENCE_PEAK_THRESHOLD
    }

    private fun scheduleAutoResume() {
        pendingAutoResume?.let(mainHandler::removeCallbacks)
        val resume = Runnable {
            pendingAutoResume = null
            if (
                settingsStore.settings.value.autoResumeOnAudioConnect &&
                player.mediaItemCount > 0 &&
                player.playbackState != Player.STATE_ENDED &&
                hasResumeCapableOutput() &&
                !player.isPlaying
            ) {
                player.play()
            }
            if (!stateStore.setRouteResumePending(false)) {
                Log.e(TAG, "Unable to clear the pending audio-route resume state.")
            }
        }
        pendingAutoResume = resume
        mainHandler.postDelayed(resume, AUTO_RESUME_ROUTE_SETTLE_MS)
    }

    private fun isResumeCapableOutput(device: AudioDeviceInfo): Boolean =
        device.isSink && when (device.type) {
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> true
            else -> false
        }

    private fun hasResumeCapableOutput(): Boolean =
        audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any(::isResumeCapableOutput)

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
        val restoredMetadata = readRestoredTrackMetadata(uri)
        val displayName = restoredMetadata?.displayName ?: resolveDisplayName(uri)
        val fallbackTitle = displayName
            ?.substringBeforeLast('.', displayName)
            ?.takeIf(String::isNotBlank)
            ?: uri.takeIf { it.scheme == "file" }
                ?.path
                ?.let(::File)
                ?.nameWithoutExtension
                ?.takeIf(String::isNotBlank)
            ?: "Audio file"
        val rowId = mediaStoreRowId(uri)
        val mediaStoreTitle = restoredMetadata?.title?.trim()?.takeIf {
            it.isNotBlank() && !isNumericMediaStoreId(it, rowId)
        }
        val savedTitle = fastState.title?.trim()?.takeIf {
            it.isNotBlank() &&
                !isNumericMediaStoreId(it, mediaId) &&
                !isNumericMediaStoreId(it, rowId)
        }
        val metadata = MediaMetadata.Builder()
            .setTitle(
                if (isActive) {
                    savedTitle ?: mediaStoreTitle ?: fallbackTitle
                } else {
                    mediaStoreTitle ?: fallbackTitle
                },
            )
            .apply {
                (if (isActive) fastState.artist else null)
                    ?.takeIf(String::isNotBlank)
                    ?.let(::setArtist)
                    ?: restoredMetadata?.artist
                        ?.trim()
                        ?.takeIf(String::isNotBlank)
                        ?.let(::setArtist)
                restoredMetadata?.album?.takeIf(String::isNotBlank)?.let(::setAlbumTitle)
                restoredMetadata?.durationMs?.let(::setDurationMs)
                restoredMetadata?.albumId
                    ?.takeIf { it >= 0L }
                    ?.let { albumId ->
                        setArtworkUri(
                            ContentUris.withAppendedId(
                                Uri.parse("content://media/external/audio/albumart"),
                                albumId,
                            ),
                        )
                    }
                ArtworkCache.embeddedArtworkData(this@PlaybackService, uri)
                    ?.let(::setArtworkData)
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

    private fun readRestoredTrackMetadata(uri: Uri): RestoredTrackMetadata? {
        if (uri.scheme != "content") return null
        return try {
            contentResolver.query(
                uri,
                arrayOf(
                    MediaStore.Audio.Media.TITLE,
                    MediaStore.Audio.Media.DISPLAY_NAME,
                    MediaStore.Audio.Media.ARTIST,
                    MediaStore.Audio.Media.ALBUM,
                    MediaStore.Audio.Media.ALBUM_ID,
                    MediaStore.Audio.Media.DURATION,
                ),
                null,
                null,
                null,
            )?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                fun string(column: String): String? {
                    val index = cursor.getColumnIndex(column)
                    return if (index >= 0) cursor.getString(index) else null
                }
                fun long(column: String): Long? {
                    val index = cursor.getColumnIndex(column)
                    return if (index >= 0) cursor.getLong(index) else null
                }
                RestoredTrackMetadata(
                    title = string(MediaStore.Audio.Media.TITLE),
                    displayName = string(MediaStore.Audio.Media.DISPLAY_NAME),
                    artist = string(MediaStore.Audio.Media.ARTIST),
                    album = string(MediaStore.Audio.Media.ALBUM),
                    albumId = long(MediaStore.Audio.Media.ALBUM_ID),
                    durationMs = long(MediaStore.Audio.Media.DURATION),
                )
            }
        } catch (exception: RuntimeException) {
            Log.w(TAG, "Unable to restore MediaStore metadata for $uri.", exception)
            null
        }
    }

    private fun resolveDisplayName(uri: Uri): String? {
        if (uri.scheme != "content") return null
        return try {
            contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIndex >= 0 && cursor.moveToFirst()) cursor.getString(nameIndex) else null
            }
        } catch (exception: RuntimeException) {
            Log.w(TAG, "Unable to read the display name for $uri.", exception)
            null
        }
    }

    private fun mediaStoreRowId(uri: Uri): String? {
        val segments = uri.pathSegments
        if (
            uri.scheme != "content" ||
            uri.authority != "media" ||
            segments.size < 4 ||
            segments[1] != "audio" ||
            segments[2] != "media"
        ) {
            return null
        }
        return segments.lastOrNull()?.toLongOrNull()?.toString()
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
        private const val AUTO_RESUME_ROUTE_SETTLE_MS = 500L
        private const val SILENCE_BOOST_DELAY_MS = 350L
        private const val SILENCE_RMS_THRESHOLD = 3.0
        private const val SILENCE_PEAK_THRESHOLD = 12
        private const val SKIP_SILENCE_SPEED = 2.5f
        private const val RESUME_FADE_DURATION_MS = 1_500L
        private const val HANDOFF_FADE_DURATION_MS = 250L
        private const val MIN_PLAYBACK_SPEED = 1f
        private const val MAX_PLAYBACK_SPEED = 2f
    }
}
