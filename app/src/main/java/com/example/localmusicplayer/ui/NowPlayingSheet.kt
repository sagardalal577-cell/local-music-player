package com.example.localmusicplayer.ui

import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.localmusicplayer.library.LocalPlaylist
import com.example.localmusicplayer.library.MusicTrack
import com.example.localmusicplayer.player.AudioTrackSpec
import com.example.localmusicplayer.player.PlayerViewModel
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

@Composable
@OptIn(ExperimentalMaterial3Api::class)
fun NowPlayingSheet(
    viewModel: PlayerViewModel,
    track: MusicTrack?,
    tracks: List<MusicTrack>,
    playlists: List<LocalPlaylist>,
    isPlaying: Boolean,
    shuffleEnabled: Boolean,
    repeatMode: Int,
    positionMs: Long,
    durationMs: Long,
    queueSongIds: List<String>,
    audioTrackSpec: AudioTrackSpec?,
    amoledBlackEnabled: Boolean,
    onDismiss: () -> Unit,
    onOpenTrimmer: (MusicTrack) -> Unit,
    onDelete: (MusicTrack) -> Unit,
) {
    BackHandler(onBack = onDismiss)
    val context = LocalContext.current
    val audioManager = context.getSystemService(AudioManager::class.java)
    val outputName by rememberAudioOutputName(audioManager)
    val streamVolume = rememberSystemMusicVolume(audioManager)
    val streamVolumeMax = remember(audioManager) {
        audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    }
    var seekValue by remember { mutableFloatStateOf(0f) }
    var isSeeking by remember { mutableStateOf(false) }
    var showActions by remember { mutableStateOf(false) }
    var showQueue by remember { mutableStateOf(false) }
    var showTrackDetails by remember { mutableStateOf(false) }
    var showPlaylistPicker by remember { mutableStateOf(false) }
    var selectedForPlaylist by remember { mutableStateOf<MusicTrack?>(null) }

    LaunchedEffect(positionMs, durationMs, isSeeking) {
        if (!isSeeking) {
            seekValue = if (durationMs > 0L) {
                (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
            } else {
                0f
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        LiquidGlassBackdrop(amoledBlackEnabled, Modifier.fillMaxSize())
        if (!amoledBlackEnabled) {
            LiquidGlassArtworkImage(
                modifier = Modifier
                    .fillMaxSize()
                    .blur(36.dp),
                contentDescription = null,
            )
        }
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = if (amoledBlackEnabled) {
                            listOf(Color.Black.copy(alpha = 0.18f), Color.Black)
                        } else {
                            listOf(
                                Color.Black.copy(alpha = 0.28f),
                                MaterialTheme.colorScheme.background.copy(alpha = 0.78f),
                                MaterialTheme.colorScheme.background,
                            )
                        },
                    ),
                ),
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding(),
                    bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
                )
                .padding(horizontal = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(42.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .width(42.dp)
                        .height(5.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.78f)),
                )
                GlassCircleButton(
                    modifier = Modifier.align(Alignment.CenterEnd),
                    icon = Icons.Filled.MoreHoriz,
                    description = "Track actions",
                    onClick = { showActions = true },
                )
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(vertical = 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                LiquidGlassArtworkImage(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(26.dp))
                        .border(
                            1.dp,
                            Color.White.copy(alpha = 0.45f),
                            RoundedCornerShape(26.dp),
                        ),
                    contentDescription = track?.title,
                )
            }

            Column(
                modifier = Modifier
                    .weight(1.35f)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp))
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                MaterialTheme.colorScheme.surface.copy(alpha = 0.62f),
                                MaterialTheme.colorScheme.background.copy(alpha = 0.92f),
                                MaterialTheme.colorScheme.background,
                            ),
                        ),
                    )
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 6.dp, vertical = 17.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = audioSpecLine(track, audioTrackSpec),
                    color = MaterialTheme.colorScheme.primary,
                    fontSize = 11.sp,
                    letterSpacing = 0.35.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = track?.title ?: "Nothing playing",
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 5.dp),
                    fontSize = 27.sp,
                    lineHeight = 32.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = track?.artist?.ifBlank { "Unknown singer" } ?: "Choose a song from your library",
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 16.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                GlassSeekBar(
                    value = seekValue,
                    onValueChange = {
                        isSeeking = true
                        seekValue = it
                    },
                    onValueChangeFinished = {
                        isSeeking = false
                        viewModel.seekTo((seekValue * durationMs).toLong())
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    val displayedPositionMs = if (isSeeking) {
                        (seekValue * durationMs).toLong()
                    } else {
                        positionMs
                    }
                    Text(
                        timeLabel(displayedPositionMs),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelSmall,
                    )
                    Text(
                        remainingLabel(durationMs, displayedPositionMs),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }

                Row(
                    modifier = Modifier.padding(vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        Icons.Filled.Headphones,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        if (isLossless(track, audioTrackSpec)) "Lossless" else "High quality",
                        modifier = Modifier.padding(start = 6.dp),
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TransportButton(Icons.Filled.SkipPrevious, "Previous") { viewModel.skipToPrevious() }
                    TransportButton(
                        if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        if (isPlaying) "Pause" else "Play",
                        prominent = true,
                    ) {
                        if (isPlaying) viewModel.pause() else viewModel.play()
                    }
                    TransportButton(Icons.Filled.SkipNext, "Next") { viewModel.skipToNext() }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Filled.Headphones,
                        contentDescription = "Volume",
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Slider(
                        value = streamVolume.intValue.toFloat(),
                        onValueChange = { value ->
                            audioManager.setStreamVolume(
                                AudioManager.STREAM_MUSIC,
                                value.roundToInt().coerceIn(0, streamVolumeMax),
                                0,
                            )
                            streamVolume.intValue =
                                audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                        },
                        valueRange = 0f..streamVolumeMax.toFloat(),
                        steps = (streamVolumeMax - 1).coerceAtLeast(0),
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 9.dp),
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    IconButton(onClick = viewModel::toggleShuffle) {
                        Icon(
                            Icons.Filled.Shuffle,
                            contentDescription = "Shuffle",
                            tint = if (shuffleEnabled) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clickable { showQueue = true }
                            .padding(vertical = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            outputName,
                            fontWeight = FontWeight.SemiBold,
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "Audio output",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                    IconButton(onClick = viewModel::cycleRepeatMode) {
                        Icon(
                            imageVector = if (repeatMode == androidx.media3.common.Player.REPEAT_MODE_ONE) {
                                Icons.Filled.RepeatOne
                            } else {
                                Icons.Filled.Repeat
                            },
                            contentDescription = if (
                                repeatMode == androidx.media3.common.Player.REPEAT_MODE_ONE
                            ) "Repeat one" else "Repeat",
                            tint = if (repeatMode != androidx.media3.common.Player.REPEAT_MODE_OFF) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }
                TextButton(onClick = { showQueue = true }) {
                    Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = null)
                    Text("Up Next", modifier = Modifier.padding(start = 7.dp))
                }
            }
        }
    }

    if (showActions) {
        ModalBottomSheet(
            onDismissRequest = { showActions = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Text(
                track?.title ?: "Track actions",
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                style = MaterialTheme.typography.titleMedium,
            )
            ActionRow("Trim / Ringtone") {
                showActions = false
                track?.let(onOpenTrimmer)
            }
            ActionRow("Add to Playlist") {
                showActions = false
                if (track != null) {
                    selectedForPlaylist = track
                    showPlaylistPicker = true
                }
            }
            ActionRow("Track Details") {
                showActions = false
                showTrackDetails = true
            }
            ActionRow("Delete") {
                showActions = false
                track?.let(onDelete)
            }
            Spacer(Modifier.height(20.dp))
        }
    }

    if (showQueue) {
        ModalBottomSheet(
            onDismissRequest = { showQueue = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Text(
                "Up Next",
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 10.dp),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
            if (queueSongIds.isEmpty()) {
                Text(
                    "The queue is empty.",
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 20.dp),
                )
            } else {
                androidx.compose.foundation.lazy.LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(360.dp),
                ) {
                    items(queueSongIds.size) { index ->
                        val songId = queueSongIds[index]
                        val queuedTrack = tracks.firstOrNull { it.id == songId }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    viewModel.seekToQueueItem(index)
                                    showQueue = false
                                }
                                .padding(horizontal = 22.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = null)
                            Column(Modifier.padding(start = 14.dp)) {
                                Text(
                                    queuedTrack?.title ?: songId,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    queuedTrack?.artist.orEmpty(),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (showPlaylistPicker) {
        PlaylistPickerDialog(
            playlists = playlists,
            onDismiss = {
                showPlaylistPicker = false
                selectedForPlaylist = null
            },
            onSelect = { playlist ->
                selectedForPlaylist?.let { viewModel.addTrackToPlaylist(playlist, it) }
                showPlaylistPicker = false
                selectedForPlaylist = null
            },
        )
    }
    if (showTrackDetails && track != null) {
        TrackDetailsDialog(
            track = track,
            spec = audioTrackSpec,
            onDismiss = { showTrackDetails = false },
        )
    }
}

@Composable
private fun GlassCircleButton(
    modifier: Modifier,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.13f))
            .border(1.dp, Color.White.copy(alpha = 0.42f), CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = description)
    }
}

@Composable
private fun TransportButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    prominent: Boolean = false,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(if (prominent) 72.dp else 58.dp)
            .clip(CircleShape)
            .background(
                if (prominent) MaterialTheme.colorScheme.primary.copy(alpha = 0.88f)
                else Color.White.copy(alpha = 0.10f),
            )
            .border(
                if (prominent) 0.dp else 1.dp,
                Color.White.copy(alpha = 0.36f),
                CircleShape,
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = description,
            modifier = Modifier.size(if (prominent) 34.dp else 28.dp),
            tint = if (prominent) Color(0xFF101219) else Color.White,
        )
    }
}

@Composable
private fun GlassSeekBar(
    value: Float,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.height(34.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(9.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.20f)),
        )
        Box(
            Modifier
                .fillMaxWidth(value.coerceIn(0f, 1f))
                .height(9.dp)
                .clip(CircleShape)
                .background(
                    Brush.horizontalGradient(
                        listOf(
                            MaterialTheme.colorScheme.primary,
                            MaterialTheme.colorScheme.secondary,
                        ),
                    ),
                )
                .align(Alignment.CenterStart),
        )
        Slider(
            value = value.coerceIn(0f, 1f),
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            modifier = Modifier.fillMaxWidth(),
            colors = SliderDefaults.colors(
                thumbColor = Color.White,
                activeTrackColor = Color.Transparent,
                inactiveTrackColor = Color.Transparent,
                activeTickColor = Color.Transparent,
                inactiveTickColor = Color.Transparent,
            ),
        )
    }
}

@Composable
private fun ActionRow(title: String, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
    ) {
        Text(title, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun PlaylistPickerDialog(
    playlists: List<LocalPlaylist>,
    onDismiss: () -> Unit,
    onSelect: (LocalPlaylist) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add to Playlist") },
        text = {
            if (playlists.isEmpty()) {
                Text("Create a playlist from the Playlists tab first.")
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                ) {
                    playlists.forEach { playlist ->
                        TextButton(
                            onClick = { onSelect(playlist) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(playlist.name, modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun TrackDetailsDialog(
    track: MusicTrack,
    spec: AudioTrackSpec?,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Track Details") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                DetailLine("Title", track.title)
                DetailLine("Singer", track.artist)
                DetailLine("Album", track.album)
                DetailLine("Format", spec?.format ?: track.mimeType.substringAfter('/'))
                spec?.sampleRateHz?.let { DetailLine("Sample rate", "${it / 1_000} kHz") }
                spec?.bitrateBps?.let { DetailLine("Bitrate", "${it / 1_000} kbps") }
                spec?.channelCount?.let { DetailLine("Channels", channelLabel(it)) }
                DetailLine("Duration", timeLabel(track.durationMs))
                DetailLine("File size", fileSizeLabel(track.sizeBytes))
                DetailLine("Folder", track.folderPath)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

@Composable
private fun DetailLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun rememberSystemMusicVolume(audioManager: AudioManager): MutableIntState {
    val context = LocalContext.current
    val volume = remember(audioManager) {
        mutableIntStateOf(audioManager.getStreamVolume(AudioManager.STREAM_MUSIC))
    }
    DisposableEffect(audioManager, context) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                volume.intValue = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            }
        }
        context.contentResolver.registerContentObserver(
            Settings.System.CONTENT_URI,
            true,
            observer,
        )
        onDispose { context.contentResolver.unregisterContentObserver(observer) }
    }
    return volume
}

@Composable
private fun rememberAudioOutputName(audioManager: AudioManager): androidx.compose.runtime.State<String> {
    val outputName = remember(audioManager) { mutableStateOf(resolveOutputName(audioManager)) }
    DisposableEffect(audioManager) {
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                outputName.value = resolveOutputName(audioManager)
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                outputName.value = resolveOutputName(audioManager)
            }
        }
        audioManager.registerAudioDeviceCallback(callback, null)
        onDispose { audioManager.unregisterAudioDeviceCallback(callback) }
    }
    return outputName
}

@Suppress("DEPRECATION")
private fun resolveOutputName(audioManager: AudioManager): String {
    val externalOutput = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        .firstOrNull { device ->
            when (device.type) {
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> true
                AudioDeviceInfo.TYPE_HEARING_AID -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_BLE_SPEAKER -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                else -> false
            }
        }
    return externalOutput?.productName?.toString()?.takeIf(String::isNotBlank)
        ?: if (externalOutput != null) "Headphones" else "This phone"
}

private fun audioSpecLine(track: MusicTrack?, spec: AudioTrackSpec?): String {
    val parts = buildList {
        val format = spec?.format?.takeIf(String::isNotBlank)
            ?: track?.let(::formatName)
        format?.let(::add)
        spec?.sampleRateHz?.let { add("${it / 1_000} kHz") }
        spec?.bitrateBps?.takeIf { it > 0L }?.let { add("${it / 1_000} kbps") }
        spec?.channelCount?.takeIf { it > 0 }?.let { add(channelLabel(it)) }
    }
    return parts.joinToString("  •  ").ifBlank { "LOCAL AUDIO" }
}

private fun isLossless(track: MusicTrack?, spec: AudioTrackSpec?): Boolean {
    val format = spec?.format.orEmpty().ifBlank { track?.let(::formatName).orEmpty() }
    return format.equals("FLAC", true) || format.equals("WAV", true) || format.equals("WAVE", true)
}

private fun formatName(track: MusicTrack): String =
    track.displayName.substringAfterLast('.', "")
        .ifBlank { track.mimeType.substringAfter('/') }
        .uppercase(Locale.ROOT)

private fun channelLabel(channelCount: Int): String =
    when (channelCount) {
        1 -> "Mono"
        2 -> "Stereo"
        else -> "$channelCount channels"
    }

private fun timeLabel(milliseconds: Long): String {
    val totalSeconds = (milliseconds.coerceAtLeast(0L) / 1_000L)
    return String.format(Locale.ROOT, "%d:%02d", totalSeconds / 60L, totalSeconds % 60L)
}

private fun timeLabel(milliseconds: Float): String = timeLabel(milliseconds.toLong())

private fun remainingLabel(durationMs: Long, positionMs: Long): String =
    "-${timeLabel((durationMs - positionMs).coerceAtLeast(0L))}"

private fun fileSizeLabel(bytes: Long): String =
    when {
        bytes >= 1_000_000_000L -> String.format(Locale.ROOT, "%.2f GB", bytes / 1_000_000_000.0)
        bytes >= 1_000_000L -> String.format(Locale.ROOT, "%.1f MB", bytes / 1_000_000.0)
        else -> String.format(Locale.ROOT, "%.0f KB", bytes / 1_000.0)
    }
