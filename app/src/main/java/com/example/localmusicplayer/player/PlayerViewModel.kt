package com.example.localmusicplayer.player

import android.app.Application
import android.content.ComponentName
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import android.app.PendingIntent
import android.os.Build
import com.example.localmusicplayer.library.ArtistGrouper
import com.example.localmusicplayer.library.ArtworkCache
import com.example.localmusicplayer.library.AudioTrimResult
import com.example.localmusicplayer.library.AudioTrimmer
import com.example.localmusicplayer.library.LibraryHealthReport
import com.example.localmusicplayer.library.LibraryHealthScanner
import com.example.localmusicplayer.library.LocalPlaylist
import com.example.localmusicplayer.library.MusicRepository
import com.example.localmusicplayer.library.MusicTrack
import com.example.localmusicplayer.library.TrimOutputFormat
import com.example.localmusicplayer.library.isNumericMediaStoreId
import com.example.localmusicplayer.playback.PlaybackService
import com.example.localmusicplayer.playback.PlaybackStateStore
import com.example.localmusicplayer.settings.AppSettings
import com.example.localmusicplayer.settings.AppSettingsStore
import com.example.localmusicplayer.settings.LocalStatsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import java.io.File
import java.io.IOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.UUID

data class AudioTrackSpec(
    val format: String,
    val sampleRateHz: Int?,
    val bitrateBps: Long?,
    val channelCount: Int?,
)

class PlayerViewModel(application: Application) : AndroidViewModel(application) {
    private val artistGrouper = ArtistGrouper(application)
    private val repository = MusicRepository(application, artistGrouper)
    private val settingsStore = AppSettingsStore(application)
    private val statsStore = LocalStatsStore(application)
    private val healthScanner = LibraryHealthScanner(application)
    private val audioTrimmer = AudioTrimmer(application)
    private val playbackStateStore = PlaybackStateStore(application)

    private val mutableTracks = MutableStateFlow<List<MusicTrack>>(emptyList())
    val tracks: StateFlow<List<MusicTrack>> = mutableTracks.asStateFlow()

    private val mutablePlaylists = MutableStateFlow<List<LocalPlaylist>>(emptyList())
    val playlists: StateFlow<List<LocalPlaylist>> = mutablePlaylists.asStateFlow()

    private val mutableHealthReport = MutableStateFlow<LibraryHealthReport?>(null)
    val healthReport: StateFlow<LibraryHealthReport?> = mutableHealthReport.asStateFlow()

    private val mutableTrimResult = MutableStateFlow<AudioTrimResult?>(null)
    val trimResult: StateFlow<AudioTrimResult?> = mutableTrimResult.asStateFlow()

    private val mutableCurrentTrackId = MutableStateFlow<String?>(null)
    val currentTrackId: StateFlow<String?> = mutableCurrentTrackId.asStateFlow()

    private val mutableIsPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = mutableIsPlaying.asStateFlow()

    private val mutableCurrentArtworkTrackUri = MutableStateFlow<String?>(null)
    val currentArtworkTrackUri: StateFlow<String?> = mutableCurrentArtworkTrackUri.asStateFlow()

    private val mutableCurrentArtworkBitmap = MutableStateFlow<ImageBitmap?>(null)
    val currentArtworkBitmap: StateFlow<ImageBitmap?> = mutableCurrentArtworkBitmap.asStateFlow()
    private var currentArtworkFallbackUri: Uri? = null

    private val mutablePositionMs = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = mutablePositionMs.asStateFlow()

    private val mutableDurationMs = MutableStateFlow(0L)
    val durationMs: StateFlow<Long> = mutableDurationMs.asStateFlow()

    private val mutableVolume = MutableStateFlow(1f)
    val volume: StateFlow<Float> = mutableVolume.asStateFlow()

    private val mutableShuffleEnabled = MutableStateFlow(false)
    val shuffleEnabled: StateFlow<Boolean> = mutableShuffleEnabled.asStateFlow()

    private val mutableRepeatMode = MutableStateFlow(Player.REPEAT_MODE_OFF)
    val repeatMode: StateFlow<Int> = mutableRepeatMode.asStateFlow()

    private val mutableQueueSongIds = MutableStateFlow<List<String>>(emptyList())
    val queueSongIds: StateFlow<List<String>> = mutableQueueSongIds.asStateFlow()

    private val mutableAudioTrackSpec = MutableStateFlow<AudioTrackSpec?>(null)
    val audioTrackSpec: StateFlow<AudioTrackSpec?> = mutableAudioTrackSpec.asStateFlow()

    private val mutableError = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = mutableError.asStateFlow()

    private val mutableIsTrimming = MutableStateFlow(false)
    val isTrimming: StateFlow<Boolean> = mutableIsTrimming.asStateFlow()

    val settings: StateFlow<AppSettings> = settingsStore.settings
    val localStats = statsStore.stats
    val manualSingerMerges: Map<String, String>
        get() = artistGrouper.manualSingerMerges()

    private val mainHandler = Handler(Looper.getMainLooper())
    private val mainExecutor = Executor { command -> mainHandler.post(command) }
    private var controllerFuture: com.google.common.util.concurrent.ListenableFuture<MediaController>? =
        null
    private var controller: MediaController? = null
    private var pendingExternalUri: Uri? = null
    private var cleared = false
    private var specTrackId: String? = null
    private var previewToken: String? = null

    private val playerListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            updateCurrentMediaItem(mediaItem)
            updateAudioTrackSpec(mediaItem?.mediaId)
            refreshQueue()
            val id = mediaItem?.mediaId?.takeIf(String::isNotBlank)
            if (id != null && !statsStore.recordPlay(id)) {
                reportError("Unable to save the play count for this track.")
            }
        }

        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
            refreshQueue()
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            refreshPlaybackState()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            mutableIsPlaying.value = isPlaying
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.e(TAG, "Playback failed.", error)
            reportError(error.message ?: "Unable to play the selected audio.")
        }

        override fun onVolumeChanged(volume: Float) {
            mutableVolume.value = volume
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            mutableShuffleEnabled.value = shuffleModeEnabled
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            mutableRepeatMode.value = repeatMode
        }
    }

    fun addTrackToPlaylist(playlist: LocalPlaylist, track: MusicTrack) {
        viewModelScope.launch {
            try {
                repository.savePlaylist(
                    playlist.copy(songIds = (playlist.songIds + track.id).distinct()),
                )
                refreshPlaylists()
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                Log.e(TAG, "Unable to add a track to the playlist.", exception)
                reportError(exception.message ?: "Unable to update the playlist.")
            }
        }
    }

    init {
        connectController()
        refreshLibrary()
        viewModelScope.launch {
            while (true) {
                refreshPlaybackState()
                delay(if (controller?.isPlaying == true) PLAYBACK_PROGRESS_INTERVAL_MS else IDLE_PROGRESS_INTERVAL_MS)
            }
        }
    }

    fun refreshLibrary() {
        viewModelScope.launch {
            try {
                val currentSettings = settingsStore.settings.value
                mutableTracks.value = repository.queryTracks(currentSettings)
                mutablePlaylists.value = if (currentSettings.localJsonPlaylistsEnabled) {
                    repository.loadPlaylists()
                } else {
                    emptyList()
                }
                mutableError.value = null
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                Log.e(TAG, "Unable to refresh the local music library.", exception)
                reportError(exception.message ?: "Unable to refresh the music library.")
            }
        }
    }

    fun refreshPlaylists() {
        viewModelScope.launch {
            try {
                mutablePlaylists.value = if (settingsStore.settings.value.localJsonPlaylistsEnabled) {
                    repository.loadPlaylists()
                } else {
                    emptyList()
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                Log.e(TAG, "Unable to load local playlists.", exception)
                reportError(exception.message ?: "Unable to load playlists.")
            }
        }
    }

    fun createPlaylist(name: String) {
        viewModelScope.launch {
            try {
                repository.createPlaylist(name, emptyList())
                refreshPlaylists()
                mutableError.value = null
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                Log.e(TAG, "Unable to create the local playlist.", exception)
                reportError(exception.message ?: "Unable to create the playlist.")
            }
        }
    }

    fun playPlaylist(playlist: LocalPlaylist) {
        val tracksById = mutableTracks.value.associateBy(MusicTrack::id)
        val queue = playlist.songIds.mapNotNull(tracksById::get)
        if (queue.isEmpty()) {
            reportError("This playlist has no tracks in the current library.")
            return
        }
        playTracks(queue, resumeGroupId = "playlist:${playlist.id}")
    }

    fun playTrack(track: MusicTrack) {
        playTracks(listOf(track), 0)
    }

    fun playUri(uri: Uri) {
        if (uri.scheme != "content" && uri.scheme != "file") {
            reportError("The selected audio URI is not a readable content or file URI.")
            return
        }
        mutableError.value = null
        val connectedController = controller
        if (connectedController == null) {
            pendingExternalUri = uri
        } else {
            pendingExternalUri = null
            startExternalPlayback(uri, connectedController)
        }
    }

    fun playTracks(
        queue: List<MusicTrack>,
        startIndex: Int = 0,
        resumeGroupId: String? = null,
    ) {
        require(queue.isNotEmpty()) { "The playback queue cannot be empty." }
        require(startIndex in queue.indices) { "The starting track is outside the queue." }
        previewToken = null
        viewModelScope.launch {
            val connectedController = controller
            if (connectedController == null) {
                reportError("The playback service is not connected yet.")
                return@launch
            }
            try {
                val playbackQueue = queue.toList()
                val (items, savedPositionMs) = withContext(Dispatchers.IO) {
                    playbackQueue.map { track ->
                        toMediaItem(
                            track,
                            resumeGroupId = resumeGroupId,
                        )
                    } to resumeGroupId?.let(playbackStateStore::loadResumePosition)
                }
                val durationMs = playbackQueue[startIndex].durationMs
                val startPositionMs = savedPositionMs
                    ?.coerceAtLeast(0L)
                    ?.let { position ->
                        if (durationMs > 0L) position.coerceAtMost((durationMs - 1L).coerceAtLeast(0L))
                        else position
                    }
                    ?: 0L
                connectedController.setMediaItems(items, startIndex, startPositionMs)
                connectedController.prepare()
                connectedController.play()
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                Log.e(TAG, "Unable to start playback.", exception)
                reportError(exception.message ?: "Unable to start playback.")
            }
        }
    }

    fun play() {
        controller?.play() ?: reportError("The playback service is not connected.")
    }

    fun pause() {
        controller?.pause() ?: reportError("The playback service is not connected.")
    }

    fun skipToNext() {
        controller?.seekToNext() ?: reportError("The playback service is not connected.")
    }

    fun skipToPrevious() {
        controller?.seekToPrevious() ?: reportError("The playback service is not connected.")
    }

    fun seekTo(positionMs: Long) {
        val currentController = controller ?: run {
            reportError("The playback service is not connected.")
            return
        }
        val duration = currentController.duration
        val target = if (duration != C.TIME_UNSET && duration >= 0L) {
            positionMs.coerceIn(0L, duration)
        } else {
            positionMs.coerceAtLeast(0L)
        }
        currentController.seekTo(target)
    }

    fun seekToQueueItem(index: Int) {
        val currentController = controller ?: run {
            reportError("The playback service is not connected.")
            return
        }
        if (index !in 0 until currentController.mediaItemCount) {
            reportError("The selected queue item is no longer available.")
            return
        }
        currentController.seekTo(index, C.TIME_UNSET)
    }

    fun toggleShuffle() {
        controller?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled }
            ?: reportError("The playback service is not connected.")
    }

    fun cycleRepeatMode() {
        val currentController = controller ?: run {
            reportError("The playback service is not connected.")
            return
        }
        currentController.repeatMode = when (currentController.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ONE
            Player.REPEAT_MODE_ONE -> Player.REPEAT_MODE_ALL
            else -> Player.REPEAT_MODE_OFF
        }
    }

    fun setVolume(volume: Float) {
        val currentController = controller ?: run {
            reportError("The playback service is not connected.")
            return
        }
        currentController.volume = volume.coerceIn(0f, 1f)
    }

    fun previewTrack(track: MusicTrack, startMs: Long, endMs: Long) {
        require(startMs >= 0L && endMs > startMs) { "Preview range is invalid." }
        val token = UUID.randomUUID().toString()
        previewToken = token
        viewModelScope.launch {
            val currentController = controller
            if (currentController == null) {
                reportError("The playback service is not connected.")
                return@launch
            }
            try {
                val item = withContext(Dispatchers.IO) { toMediaItem(track) }
                currentController.setMediaItem(item, startMs)
                currentController.prepare()
                currentController.play()
                delay(endMs - startMs)
                if (
                    previewToken == token &&
                    currentController.currentMediaItem?.mediaId == track.id &&
                    currentController.currentPosition >= endMs
                ) {
                    currentController.pause()
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                Log.e(TAG, "Unable to preview the selected trim range.", exception)
                reportError(exception.message ?: "Unable to preview this range.")
            }
        }
    }

    fun toggleFavorite(songId: String): Boolean {
        val favorite = !statsStore.isFavorite(songId)
        return statsStore.setFavorite(songId, favorite).also { saved ->
            if (!saved) reportError("Unable to save the favorite state.")
        }
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings): Boolean {
        val previous = settingsStore.settings.value
        return settingsStore.update(transform).also { saved ->
            if (!saved) reportError("Unable to save application settings.")
            else if (librarySettingsChanged(previous, settingsStore.settings.value)) refreshLibrary()
        }
    }

    fun exportSettingsJson(): String = settingsStore.exportJson()

    fun restoreSettingsJson(json: String): Boolean =
        settingsStore.restoreJson(json).also { restored ->
            if (!restored) reportError("Unable to save restored application settings.")
            else refreshLibrary()
        }

    fun exportLocalStatsJson(): String = statsStore.exportJson(settingsStore.settings.value)

    fun importLocalStatsJson(json: String): Boolean =
        statsStore.importJson(json) { showWelcomeBanner, welcomeMessage ->
            settingsStore.update {
                it.copy(
                    showWelcomeBanner = showWelcomeBanner,
                    welcomeMessage = welcomeMessage,
                )
            }
        }.also { imported ->
            if (!imported) reportError("Unable to save imported local statistics.")
        }

    fun mergeSinger(alias: String, canonicalSinger: String): Boolean =
        artistGrouper.mergeSinger(alias, canonicalSinger).also { saved ->
            if (!saved) reportError("Unable to save the singer merge.")
            else refreshLibrary()
        }

    fun removeSingerMerge(alias: String): Boolean =
        artistGrouper.removeSingerMerge(alias).also { saved ->
            if (!saved) reportError("Unable to save the singer merge.")
            else refreshLibrary()
        }

    fun scanLibrary() {
        viewModelScope.launch {
            try {
                mutableHealthReport.value = healthScanner.scan(mutableTracks.value)
                mutableError.value = null
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                Log.e(TAG, "Unable to scan the music library.", exception)
                reportError(exception.message ?: "Unable to scan the music library.")
            }
        }
    }

    fun trimTrack(
        track: MusicTrack,
        startMs: Long,
        endMs: Long,
        outputFormat: TrimOutputFormat,
    ) {
        viewModelScope.launch {
            mutableIsTrimming.value = true
            try {
                mutableTrimResult.value = audioTrimmer.trim(track, startMs, endMs, outputFormat)
                mutableError.value = null
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                Log.e(TAG, "Unable to trim the selected track.", exception)
                reportError(exception.message ?: "Unable to trim the selected track.")
            } finally {
                mutableIsTrimming.value = false
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    fun createDeleteRequest(tracksToDelete: Collection<MusicTrack>): PendingIntent =
        healthScanner.createDeleteRequest(tracksToDelete.map(MusicTrack::uri))

    fun reportUiError(message: String) {
        reportError(message)
    }

    fun clearError() {
        mutableError.value = null
    }

    override fun onCleared() {
        cleared = true
        controller?.removeListener(playerListener)
        controller = null
        controllerFuture?.let(MediaController::releaseFuture)
        controllerFuture = null
        super.onCleared()
    }

    private fun connectController() {
        val context = getApplication<Application>()
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        controllerFuture = future
        future.addListener(
            {
                try {
                    val connected = future.get()
                    if (cleared) {
                        MediaController.releaseFuture(future)
                    } else {
                        controller = connected
                        connected.addListener(playerListener)
                        refreshPlayerState()
                        pendingExternalUri?.let { uri ->
                            pendingExternalUri = null
                            startExternalPlayback(uri, connected)
                        }
                    }
                } catch (exception: ExecutionException) {
                    Log.e(TAG, "Unable to connect to the playback service.", exception)
                    reportError(exception.cause?.message ?: "Unable to connect to playback.")
                } catch (exception: InterruptedException) {
                    Thread.currentThread().interrupt()
                    Log.e(TAG, "Interrupted while connecting to the playback service.", exception)
                    reportError("Interrupted while connecting to playback.")
                } catch (exception: CancellationException) {
                    if (!cleared) {
                        Log.e(TAG, "Playback service connection was cancelled.", exception)
                        reportError("The playback service connection was cancelled.")
                    }
                }
            },
            mainExecutor,
        )
    }

    private fun startExternalPlayback(uri: Uri, connectedController: MediaController) {
        viewModelScope.launch {
            try {
                val item = withContext(Dispatchers.IO) { externalMediaItem(uri) }
                connectedController.setMediaItem(item)
                connectedController.prepare()
                connectedController.play()
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                Log.e(TAG, "Unable to play the audio URI $uri.", exception)
                reportError(exception.message ?: "Unable to play the selected audio.")
            }
        }
    }

    private fun externalMediaItem(uri: Uri): MediaItem {
        val fallbackTitle = fallbackTitle(uri)
        val mediaStoreId = mediaStoreRowId(uri)
        var title = fallbackTitle
        var artist: String? = null
        var album: String? = null
        var artworkData: ByteArray? = null
        var durationMs: Long? = null
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(getApplication(), uri)
            title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                ?.trim()
                ?.takeIf { it.isNotBlank() && !isNumericMediaStoreId(it, mediaStoreId) }
                ?: title
            artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                ?.trim()
                ?.takeIf(String::isNotBlank)
            album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
                ?.trim()
                ?.takeIf(String::isNotBlank)
            artworkData = retriever.embeddedPicture?.let(ArtworkCache::encodeArtworkData)
            durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
        } catch (exception: RuntimeException) {
            Log.w(TAG, "Unable to read embedded metadata for $uri.", exception)
        } finally {
            try {
                retriever.release()
            } catch (exception: RuntimeException) {
                Log.w(TAG, "Unable to release metadata retriever for $uri.", exception)
            }
        }
        val metadata = MediaMetadata.Builder()
            .setTitle(title)
            .apply {
                artist?.let(::setArtist)
                album?.let(::setAlbumTitle)
                durationMs?.let(::setDurationMs)
                artworkData?.let(::setArtworkData)
            }
            .build()
        return MediaItem.Builder()
            .setMediaId(uri.toString())
            .setUri(uri)
            .setMediaMetadata(metadata)
            .build()
    }

    private fun fallbackTitle(uri: Uri): String {
        val context = getApplication<Application>()
        val displayName = if (uri.scheme == "content") {
            try {
                context.contentResolver.query(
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
        } else if (uri.scheme == "file") {
            uri.path?.let(::File)?.name
        } else {
            null
        }
        return displayName
            ?.substringBeforeLast('.', displayName)
            ?.trim()
            ?.takeIf(String::isNotBlank)
            ?: "Audio file"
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

    private fun refreshPlayerState() {
        val currentController = controller ?: return
        updateCurrentMediaItem(currentController.currentMediaItem)
        mutableIsPlaying.value = currentController.isPlaying
        refreshPlaybackState()
        refreshQueue()
        mutableShuffleEnabled.value = currentController.shuffleModeEnabled
        mutableRepeatMode.value = currentController.repeatMode
        mutableVolume.value = currentController.volume
    }

    private fun refreshPlaybackState() {
        val currentController = controller ?: return
        mutablePositionMs.value = currentController.currentPosition.coerceAtLeast(0L)
        mutableDurationMs.value = currentController.duration
            .takeIf { it != C.TIME_UNSET && it >= 0L }
            ?: 0L
    }

    private fun refreshQueue() {
        val currentController = controller ?: return
        mutableQueueSongIds.value = (0 until currentController.mediaItemCount)
            .map { index ->
                currentController.getMediaItemAt(index).mediaId
                    .ifBlank { currentController.getMediaItemAt(index).localConfiguration?.uri?.toString().orEmpty() }
            }
    }

    private fun updateCurrentMediaItem(mediaItem: MediaItem?) {
        mutableCurrentTrackId.value = mediaItem?.mediaId?.takeIf(String::isNotBlank)
        val trackUri = mediaItem?.localConfiguration?.uri?.toString()
            ?: mediaItem?.mediaId?.takeIf(String::isNotBlank)
        val fallbackArtworkUri = mediaItem?.mediaMetadata?.artworkUri
        if (
            trackUri != mutableCurrentArtworkTrackUri.value ||
            fallbackArtworkUri != currentArtworkFallbackUri
        ) {
            mutableCurrentArtworkTrackUri.value = trackUri
            currentArtworkFallbackUri = fallbackArtworkUri
            val artworkUri = trackUri?.let(Uri::parse)
            mutableCurrentArtworkBitmap.value = artworkUri
                ?.let {
                    ArtworkCache.getCached(it, NOW_PLAYING_ARTWORK_SIZE, fallbackArtworkUri)
                }
                ?.asImageBitmap()
            if (trackUri != null && mutableCurrentArtworkBitmap.value == null) {
                loadArtwork(trackUri, fallbackArtworkUri)
            }
        }
    }

    private fun loadArtwork(trackUri: String, fallbackArtworkUri: Uri?) {
        viewModelScope.launch {
            val image = try {
                ArtworkCache.load(
                    getApplication<Application>(),
                    Uri.parse(trackUri),
                    NOW_PLAYING_ARTWORK_SIZE,
                    fallbackArtworkUri,
                )?.asImageBitmap()
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                Log.w(TAG, "Unable to load artwork for $trackUri.", exception)
                null
            }
            if (
                image != null &&
                mutableCurrentArtworkTrackUri.value == trackUri &&
                currentArtworkFallbackUri == fallbackArtworkUri
            ) {
                mutableCurrentArtworkBitmap.value = image
            }
        }
    }

    private fun updateAudioTrackSpec(mediaId: String?) {
        if (mediaId == null || mediaId == specTrackId) return
        specTrackId = mediaId
        val track = mutableTracks.value.firstOrNull { it.id == mediaId }
        if (track == null) {
            mutableAudioTrackSpec.value = null
            return
        }
        viewModelScope.launch {
            val spec = withContext(Dispatchers.IO) { readAudioTrackSpec(track) }
            if (mutableCurrentTrackId.value == mediaId) mutableAudioTrackSpec.value = spec
        }
    }

    private fun readAudioTrackSpec(track: MusicTrack): AudioTrackSpec {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(getApplication(), track.uri, null)
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (!mime.startsWith("audio/")) continue
                return AudioTrackSpec(
                    format = track.displayName.substringAfterLast('.', "")
                        .ifBlank { mime.substringAfter('/') }
                        .uppercase(),
                    sampleRateHz = format.getIntegerOrNull(MediaFormat.KEY_SAMPLE_RATE),
                    bitrateBps = format.getIntegerOrNull(MediaFormat.KEY_BIT_RATE)
                        ?.takeIf { it > 0 }
                        ?.toLong()
                        ?: track.bitrateBps.takeIf { it > 0L },
                    channelCount = format.getIntegerOrNull(MediaFormat.KEY_CHANNEL_COUNT),
                )
            }
            throw IOException("The selected file has no audio track.")
        } catch (exception: IOException) {
            Log.w(TAG, "Unable to inspect audio properties for ${track.uri}.", exception)
        } catch (exception: RuntimeException) {
            Log.w(TAG, "Unable to inspect audio properties for ${track.uri}.", exception)
        } finally {
            extractor.release()
        }
        return AudioTrackSpec(
            format = track.mimeType.substringAfter('/').uppercase(),
            sampleRateHz = null,
            bitrateBps = track.bitrateBps.takeIf { it > 0L },
            channelCount = null,
        )
    }

    private fun librarySettingsChanged(before: AppSettings, after: AppSettings): Boolean =
        before.minimumTrackDurationMs != after.minimumTrackDurationMs ||
            before.minimumTrackSizeBytes != after.minimumTrackSizeBytes ||
            before.hiddenFolders != after.hiddenFolders ||
            before.showHiddenFolders != after.showHiddenFolders ||
            before.cleanBracketTagsForSorting != after.cleanBracketTagsForSorting ||
            before.librarySortOrder != after.librarySortOrder ||
            before.sortAscending != after.sortAscending ||
            before.groupArtistsAsSingers != after.groupArtistsAsSingers ||
            before.includeUnknownArtists != after.includeUnknownArtists ||
            before.localJsonPlaylistsEnabled != after.localJsonPlaylistsEnabled

    private fun toMediaItem(
        track: MusicTrack,
        resumeGroupId: String? = null,
    ): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(track.title)
            .setArtist(track.artist)
            .setAlbumTitle(track.album)
            .setDurationMs(track.durationMs)
            .setArtworkUri(track.artworkUri)
            .apply {
                ArtworkCache.embeddedArtworkData(getApplication(), track.uri)
                    ?.let(::setArtworkData)
                resumeGroupId?.takeIf(String::isNotBlank)?.let { groupId ->
                    setExtras(Bundle().apply {
                        putString(PlaybackService.EXTRA_RESUME_GROUP_ID, groupId)
                    })
                }
            }
            .build()
        return MediaItem.Builder()
            .setMediaId(track.id)
            .setUri(track.uri)
            .setMediaMetadata(metadata)
            .build()
    }

    private fun reportError(message: String) {
        mutableError.value = message
    }

    private companion object {
        const val TAG = "PlayerViewModel"
        const val NOW_PLAYING_ARTWORK_SIZE = 720
        const val PLAYBACK_PROGRESS_INTERVAL_MS = 16L
        const val IDLE_PROGRESS_INTERVAL_MS = 250L
    }
}

private fun MediaFormat.getIntegerOrNull(key: String): Int? =
    if (containsKey(key)) getInteger(key) else null
