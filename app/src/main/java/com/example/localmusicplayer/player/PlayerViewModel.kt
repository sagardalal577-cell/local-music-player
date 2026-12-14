package com.example.localmusicplayer.player

import android.app.Application
import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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
import com.example.localmusicplayer.library.AudioTrimResult
import com.example.localmusicplayer.library.AudioTrimmer
import com.example.localmusicplayer.library.LibraryHealthReport
import com.example.localmusicplayer.library.LibraryHealthScanner
import com.example.localmusicplayer.library.LocalPlaylist
import com.example.localmusicplayer.library.MusicRepository
import com.example.localmusicplayer.library.MusicTrack
import com.example.localmusicplayer.library.TrimOutputFormat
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
import java.io.IOException
import java.util.LinkedHashMap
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
    private val statsStore = LocalStatsStore(application)
    private val healthScanner = LibraryHealthScanner(application)
    private val audioTrimmer = AudioTrimmer(application)
    private val settingsStore = AppSettingsStore(application)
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

    private val artworkCache = object : LinkedHashMap<String, ImageBitmap>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?): Boolean =
            size > MAX_CACHED_ARTWORKS
    }
    private val pendingArtworkUris = mutableSetOf<String>()
    private var lastArtworkData: ByteArray? = null
    private var lastArtworkUri: Uri? = null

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
                val (items, savedPositionMs) = withContext(Dispatchers.IO) {
                    queue.mapIndexed { index, track ->
                        toMediaItem(
                            track,
                            includeArtworkData = index == startIndex,
                            resumeGroupId = resumeGroupId,
                        )
                    } to resumeGroupId?.let(playbackStateStore::loadResumePosition)
                }
                val durationMs = queue[startIndex].durationMs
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
                val item = withContext(Dispatchers.IO) { toMediaItem(track, includeArtworkData = true) }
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

    fun exportLocalStatsJson(): String = statsStore.exportJson()

    fun importLocalStatsJson(json: String): Boolean =
        statsStore.importJson(json).also { imported ->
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
        val fallbackTitle = uri.lastPathSegment
            ?.substringAfterLast('/')
            ?.substringBeforeLast('.')
            ?.takeIf(String::isNotBlank)
            ?: "Audio file"
        var title = fallbackTitle
        var artist: String? = null
        var album: String? = null
        var artwork: ByteArray? = null
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(getApplication(), uri)
            title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                ?.takeIf(String::isNotBlank)
                ?: title
            artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                ?.takeIf(String::isNotBlank)
            album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
                ?.takeIf(String::isNotBlank)
            artwork = retriever.embeddedPicture
        } catch (exception: RuntimeException) {
            Log.w(TAG, "Unable to read embedded metadata for $uri.", exception)
        } finally {
            retriever.release()
        }
        val metadata = MediaMetadata.Builder()
            .setTitle(title)
            .apply {
                artist?.let(::setArtist)
                album?.let(::setAlbumTitle)
                artwork?.let {
                    setArtworkData(it, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                }
            }
            .build()
        return MediaItem.Builder()
            .setMediaId(uri.toString())
            .setUri(uri)
            .setMediaMetadata(metadata)
            .build()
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
        val artworkUri = mediaItem?.mediaMetadata?.artworkUri
        val artworkData = mediaItem?.mediaMetadata?.artworkData
        val trackUri = mediaItem?.localConfiguration?.uri?.toString()
            ?: mediaItem?.mediaId?.takeIf(String::isNotBlank)
        val sourceChanged = artworkData !== lastArtworkData || artworkUri != lastArtworkUri
        if (trackUri != mutableCurrentArtworkTrackUri.value || sourceChanged) {
            mutableCurrentArtworkTrackUri.value = trackUri
            lastArtworkData = artworkData
            lastArtworkUri = artworkUri
            mutableCurrentArtworkBitmap.value = trackUri?.let(artworkCache::get)
            if (trackUri != null && mutableCurrentArtworkBitmap.value == null) {
                loadArtwork(trackUri, artworkUri, artworkData)
            }
        }
    }

    private fun loadArtwork(trackUri: String, artworkUri: Uri?, artworkData: ByteArray?) {
        if (!pendingArtworkUris.add(trackUri)) return
        viewModelScope.launch {
            val image = try {
                withContext(Dispatchers.IO) {
                    decodeArtwork(artworkData, artworkUri)?.asImageBitmap()
                }
            } catch (exception: IOException) {
                Log.w(TAG, "Unable to load artwork for $trackUri.", exception)
                null
            } catch (exception: SecurityException) {
                Log.w(TAG, "Artwork access was denied for $trackUri.", exception)
                null
            } finally {
                pendingArtworkUris.remove(trackUri)
            }
            if (image != null) {
                artworkCache[trackUri] = image
                if (mutableCurrentArtworkTrackUri.value == trackUri) {
                    mutableCurrentArtworkBitmap.value = image
                }
            }
        }
    }

    private fun decodeArtwork(artworkData: ByteArray?, artworkUri: Uri?): Bitmap? =
        artworkData?.let(::decodeArtworkData)
            ?: artworkUri?.let(::decodeArtworkUri)

    private fun decodeArtworkData(data: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = artworkSampleSize(bounds.outWidth, bounds.outHeight)
        }
        return BitmapFactory.decodeByteArray(data, 0, data.size, options)
    }

    private fun decodeArtworkUri(uri: Uri): Bitmap? {
        val context = getApplication<Application>()
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val boundsStream = context.contentResolver.openInputStream(uri) ?: return null
        boundsStream.use {
            BitmapFactory.decodeStream(it, null, bounds)
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val options = BitmapFactory.Options().apply {
            inSampleSize = artworkSampleSize(bounds.outWidth, bounds.outHeight)
        }
        return context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, options)
        }
    }

    private fun artworkSampleSize(width: Int, height: Int): Int {
        val maxDimension = maxOf(width, height)
        if (maxDimension <= ARTWORK_TARGET_MAX_DIMENSION) return 1
        var sampleSize = 1
        while (maxDimension / sampleSize > ARTWORK_TARGET_MAX_DIMENSION) {
            sampleSize *= 2
        }
        return sampleSize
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
        includeArtworkData: Boolean,
        resumeGroupId: String? = null,
    ): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(track.title)
            .setArtist(track.artist)
            .setAlbumTitle(track.album)
            .setArtworkUri(track.artworkUri)
            .apply {
                resumeGroupId?.takeIf(String::isNotBlank)?.let { groupId ->
                    setExtras(Bundle().apply {
                        putString(PlaybackService.EXTRA_RESUME_GROUP_ID, groupId)
                    })
                }
            }
            .apply {
                if (includeArtworkData) {
                    readEmbeddedArtwork(track)?.let { artwork ->
                        setArtworkData(artwork, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                    }
                }
            }
            .build()
        return MediaItem.Builder()
            .setMediaId(track.id)
            .setUri(track.uri)
            .setMediaMetadata(metadata)
            .build()
    }

    private fun readEmbeddedArtwork(track: MusicTrack): ByteArray? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(getApplication(), track.uri)
            retriever.embeddedPicture
        } catch (exception: RuntimeException) {
            Log.w(TAG, "Unable to read embedded artwork for ${track.uri}.", exception)
            null
        } finally {
            retriever.release()
        }
    }

    private fun reportError(message: String) {
        mutableError.value = message
    }

    private companion object {
        const val TAG = "PlayerViewModel"
        const val MAX_CACHED_ARTWORKS = 6
        const val ARTWORK_TARGET_MAX_DIMENSION = 512
        const val PLAYBACK_PROGRESS_INTERVAL_MS = 16L
        const val IDLE_PROGRESS_INTERVAL_MS = 250L
    }
}

private fun MediaFormat.getIntegerOrNull(key: String): Int? =
    if (containsKey(key)) getInteger(key) else null
