package com.example.localmusicplayer.ui

import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.localmusicplayer.library.DuplicateSongGroup
import com.example.localmusicplayer.library.LibraryHealthIssue
import com.example.localmusicplayer.library.LibraryHealthIssueType
import com.example.localmusicplayer.library.LibraryHealthReport
import com.example.localmusicplayer.library.MusicTrack
import com.example.localmusicplayer.library.TrimOutputFormat
import com.example.localmusicplayer.player.PlayerViewModel
import com.example.localmusicplayer.settings.AppSettings
import kotlinx.coroutines.launch
import android.util.Log
import java.util.Locale

enum class AudioToolsPage(val title: String) {
    TRIMMER("Song & Ringtone Trimmer"),
    LIBRARY_HEALTH("Duplicates & Corrupt Scanner"),
}

@Composable
fun AudioToolsScreens(
    page: AudioToolsPage,
    tracks: List<MusicTrack>,
    selectedTrack: MusicTrack?,
    viewModel: PlayerViewModel,
    onBack: () -> Unit,
    onRequestDelete: (List<MusicTrack>) -> Unit,
) {
    BackHandler(onBack = onBack)
    val settings by viewModel.settings.collectAsState()
    val trimResult by viewModel.trimResult.collectAsState()
    val isTrimming by viewModel.isTrimming.collectAsState()
    val report by viewModel.healthReport.collectAsState()
    val error by viewModel.error.collectAsState()

    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, end = 18.dp, top = 5.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to library")
            }
            Text(
                page.title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
        }
        if (error != null) {
            Text(
                error.orEmpty(),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
        }
        when (page) {
            AudioToolsPage.TRIMMER -> TrimmerScreen(
                tracks = tracks,
                initialTrack = selectedTrack,
                settings = settings,
                trimResultUri = trimResult?.uri,
                isTrimming = isTrimming,
                viewModel = viewModel,
            )
            AudioToolsPage.LIBRARY_HEALTH -> LibraryHealthScreen(
                report = report,
                onScan = viewModel::scanLibrary,
                onPreview = { track ->
                    val endMs = track.durationMs.takeIf { it > 0L }
                        ?.coerceAtMost(PREVIEW_DURATION_MS)
                        ?: PREVIEW_DURATION_MS
                    viewModel.previewTrack(track, 0L, endMs)
                },
                onRequestDelete = onRequestDelete,
            )
        }
    }
}

@Composable
private fun TrimmerScreen(
    tracks: List<MusicTrack>,
    initialTrack: MusicTrack?,
    settings: AppSettings,
    trimResultUri: Uri?,
    isTrimming: Boolean,
    viewModel: PlayerViewModel,
) {
    var selectedTrackId by rememberSaveable(initialTrack?.id) {
        mutableStateOf(initialTrack?.id)
    }
    val track = tracks.firstOrNull { it.id == selectedTrackId } ?: initialTrack
    if (track == null) {
        Text(
            "Scan your local music library and select a song to trim.",
            modifier = Modifier.padding(22.dp),
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
        )
        return
    }

    val duration = track.durationMs.coerceAtLeast(1_000L)
    var startMs by rememberSaveable(track.id) { mutableLongStateOf(0L) }
    var endMs by rememberSaveable(track.id) { mutableLongStateOf(duration) }
    val sourceIsMp3 = track.mimeType.equals("audio/mpeg", true) ||
        track.displayName.endsWith(".mp3", ignoreCase = true)
    var outputFormat by rememberSaveable(track.id) {
        mutableStateOf(
            if (settings.trimmerOutputFormat == TRIM_FORMAT_MP3 && sourceIsMp3) {
                TrimOutputFormat.MP3
            } else {
                TrimOutputFormat.M4A_AAC
            },
        )
    }
    var pendingRingtoneUri by remember { mutableStateOf<Uri?>(null) }
    val context = LocalContext.current

    val ringtoneSettingsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        val uri = pendingRingtoneUri
        pendingRingtoneUri = null
        if (uri != null && Settings.System.canWrite(context)) {
            assignRingtone(uri, context, viewModel)
        } else if (uri != null) {
            viewModel.reportUiError("Allow write settings to assign the ringtone.")
        }
    }

    fun requestRingtoneAssignment(uri: Uri) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.System.canWrite(context)) {
            pendingRingtoneUri = uri
            ringtoneSettingsLauncher.launch(
                Intent(
                    Settings.ACTION_MANAGE_WRITE_SETTINGS,
                    Uri.parse("package:${context.packageName}"),
                ),
            )
        } else {
            assignRingtone(uri, context, viewModel)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(androidx.compose.foundation.rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        LiquidGlassCard(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(15.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(42.dp)
                        .clip(RoundedCornerShape(13.dp))
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.Search, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                }
                Column(Modifier.padding(start = 12.dp)) {
                    Text(track.title, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    Text(
                        "${track.artist}  •  ${track.folderPath.substringAfterLast('/')}",
                        maxLines = 1,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.66f),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }

        Text(
            "Select the exact slice",
            fontWeight = FontWeight.SemiBold,
            style = MaterialTheme.typography.titleMedium,
        )
        RangeSlider(
            value = (startMs.toFloat() / duration).coerceIn(0f, 1f)..
                (endMs.toFloat() / duration).coerceIn(0f, 1f),
            onValueChange = { range ->
                val minimumGapMs = 100L.coerceAtMost(duration)
                val newStart = (range.start * duration).toLong().coerceIn(0L, duration - minimumGapMs)
                val newEnd = (range.endInclusive * duration).toLong().coerceIn(newStart + minimumGapMs, duration)
                startMs = newStart
                endMs = newEnd
            },
            valueRange = 0f..1f,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            FineTuneControl(
                label = "Start",
                valueMs = startMs,
                onAdjust = { delta -> startMs = (startMs + delta).coerceIn(0L, endMs - 100L) },
            )
            FineTuneControl(
                label = "End",
                valueMs = endMs,
                onAdjust = { delta -> endMs = (endMs + delta).coerceIn(startMs + 100L, duration) },
            )
        }
        Text(
            "Drag either handle for the main range; use ±0.1 s to fine tune.",
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f),
            style = MaterialTheme.typography.bodySmall,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TextButton(
                onClick = { viewModel.previewTrack(track, startMs, endMs) },
                enabled = endMs > startMs,
            ) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null)
                Text("Preview selection", modifier = Modifier.padding(start = 5.dp))
            }
        }

        Text("Export format", fontWeight = FontWeight.SemiBold)
        OutputFormatOption(
            title = "M4A / AAC",
            subtitle = "Decode and encode the selected range as AAC.",
            selected = outputFormat == TrimOutputFormat.M4A_AAC,
            onClick = {
                outputFormat = TrimOutputFormat.M4A_AAC
                viewModel.updateSettings { it.copy(trimmerOutputFormat = TRIM_FORMAT_M4A) }
            },
        )
        OutputFormatOption(
            title = "MP3 frame copy",
            subtitle = if (sourceIsMp3) "Frame-aligned copy; no re-encoding."
            else "Available only for MP3 source files.",
            selected = outputFormat == TrimOutputFormat.MP3,
            enabled = sourceIsMp3,
            onClick = {
                outputFormat = TrimOutputFormat.MP3
                viewModel.updateSettings { it.copy(trimmerOutputFormat = TRIM_FORMAT_MP3) }
            },
        )

        Button(
            onClick = {
                viewModel.updateSettings {
                    it.copy(
                        lastTrimStartMs = startMs,
                        lastTrimEndMs = endMs,
                        trimmerOutputFormat = if (outputFormat == TrimOutputFormat.MP3) {
                            TRIM_FORMAT_MP3
                        } else {
                            TRIM_FORMAT_M4A
                        },
                    )
                }
                viewModel.trimTrack(track, startMs, endMs, outputFormat)
            },
            enabled = !isTrimming && endMs > startMs,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (isTrimming) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Text("Exporting…", modifier = Modifier.padding(start = 10.dp))
            } else {
                Text("Export trim")
            }
        }
        if (trimResultUri != null) {
            LiquidGlassCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(15.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text("Trim saved", modifier = Modifier.padding(start = 8.dp), fontWeight = FontWeight.SemiBold)
                    }
                    Text(
                        trimResultUri.lastPathSegment.orEmpty(),
                        modifier = Modifier.padding(top = 5.dp),
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.68f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    TextButton(onClick = { requestRingtoneAssignment(trimResultUri) }) {
                        Text("Set as ringtone")
                    }
                }
            }
        }
        Spacer(Modifier.height(15.dp))
    }
}

@Composable
private fun FineTuneControl(
    label: String,
    valueMs: Long,
    onAdjust: (Long) -> Unit,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f))
        Text(formatTime(valueMs), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { onAdjust(-100L) }) { Text("−0.1s") }
            TextButton(onClick = { onAdjust(100L) }) { Text("+0.1s") }
        }
    }
}

@Composable
private fun OutputFormatOption(
    title: String,
    subtitle: String,
    selected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White.copy(alpha = if (enabled) 0.06f else 0.025f))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onClick, enabled = enabled)
        Column {
            Text(title, fontWeight = FontWeight.SemiBold)
            Text(
                subtitle,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun LibraryHealthScreen(
    report: LibraryHealthReport?,
    onScan: () -> Unit,
    onPreview: (MusicTrack) -> Unit,
    onRequestDelete: (List<MusicTrack>) -> Unit,
) {
    var selectedIds by remember(report) {
        mutableStateOf(
            report?.duplicateGroups
                ?.flatMap(DuplicateSongGroup::preselectedDeleteTrackIds)
                ?.toSet()
                .orEmpty(),
        )
    }
    val allTracks = remember(report) {
        report?.let { result ->
            (result.duplicateGroups.flatMap(DuplicateSongGroup::tracks) +
                result.issues.map(LibraryHealthIssue::track))
                .distinctBy(MusicTrack::id)
                .associateBy(MusicTrack::id)
        }.orEmpty()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
    ) {
        Button(onClick = onScan, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Filled.Search, contentDescription = null)
            Text("Scan local library", modifier = Modifier.padding(start = 8.dp))
        }
        if (report == null) {
            Text(
                "Scan audio files for duplicates, truncated data, and corrupt files. Nothing is deleted without your approval.",
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 16.dp),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
            )
            return@Column
        }
        Text(
            "${report.scannedCount} files scanned  •  ${report.duplicateGroups.size} duplicate groups  •  ${report.issues.size} issues",
            modifier = Modifier.padding(vertical = 10.dp),
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f),
            style = MaterialTheme.typography.labelMedium,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Review lower-quality copies", modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
            TextButton(
                onClick = {
                    onRequestDelete(selectedIds.mapNotNull(allTracks::get))
                    selectedIds = emptySet()
                },
                enabled = selectedIds.isNotEmpty(),
            ) {
                Icon(Icons.Filled.Delete, contentDescription = null)
                Text("Delete selected")
            }
        }
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            items(report.duplicateGroups, key = { "duplicate-${it.keepTrackId}" }) { group ->
                DuplicateGroupCard(
                    group = group,
                    selectedIds = selectedIds,
                    onToggle = { id, checked ->
                        selectedIds = if (checked) selectedIds + id else selectedIds - id
                    },
                    onPreview = onPreview,
                )
            }
            items(report.issues, key = { "issue-${it.track.id}-${it.type}" }) { issue ->
                HealthIssueCard(
                    issue = issue,
                    selected = issue.track.id in selectedIds,
                    onToggle = { checked ->
                        selectedIds = if (checked) selectedIds + issue.track.id else selectedIds - issue.track.id
                    },
                    onPreview = { onPreview(issue.track) },
                )
            }
            if (report.duplicateGroups.isEmpty() && report.issues.isEmpty()) {
                item {
                    Text(
                        "No duplicates or audio issues were found.",
                        modifier = Modifier.padding(vertical = 20.dp),
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}

@Composable
private fun DuplicateGroupCard(
    group: DuplicateSongGroup,
    selectedIds: Set<String>,
    onToggle: (String, Boolean) -> Unit,
    onPreview: (MusicTrack) -> Unit,
) {
    LiquidGlassCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(
                "${group.tracks.size} matching tracks",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                if (group.matchedByExactFrameHash) "Matched by audio-frame fingerprint"
                else "Matched by decoded audio profile",
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.60f),
                style = MaterialTheme.typography.labelSmall,
            )
            group.tracks.forEach { track ->
                val isKeep = track.id == group.keepTrackId
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 7.dp),
                    color = Color.White.copy(alpha = 0.10f),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!isKeep) {
                        Checkbox(
                            checked = track.id in selectedIds,
                            onCheckedChange = { onToggle(track.id, it) },
                        )
                    } else {
                        Box(
                            Modifier
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.19f))
                                .padding(horizontal = 9.dp, vertical = 5.dp),
                        ) {
                            Text("Keep", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                        }
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = if (isKeep) 10.dp else 2.dp),
                    ) {
                        Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                "${track.bitrateBps / 1_000L} kbps",
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.64f),
                                style = MaterialTheme.typography.labelSmall,
                            )
                            Text(
                                formatFileSize(track.sizeBytes),
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.64f),
                                style = MaterialTheme.typography.labelSmall,
                            )
                            Text(
                                audioFormat(track),
                                color = MaterialTheme.colorScheme.primary,
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                    IconButton(onClick = { onPreview(track) }) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = "Preview ${track.title}")
                    }
                }
            }
        }
    }
}

@Composable
private fun HealthIssueCard(
    issue: LibraryHealthIssue,
    selected: Boolean,
    onToggle: (Boolean) -> Unit,
    onPreview: () -> Unit,
) {
    LiquidGlassCard(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = selected, onCheckedChange = onToggle)
            Column(Modifier.weight(1f)) {
                Text(
                    "${issue.type.label}: ${issue.track.title}",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    issue.details,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.66f),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            IconButton(onClick = onPreview) {
                Icon(Icons.Filled.PlayArrow, contentDescription = "Preview ${issue.track.title}")
            }
        }
    }
}

private val LibraryHealthIssueType.label: String
    get() = when (this) {
        LibraryHealthIssueType.ZERO_BYTE -> "Empty file"
        LibraryHealthIssueType.CORRUPT -> "Corrupt"
        LibraryHealthIssueType.TRUNCATED -> "Truncated"
    }

private fun assignRingtone(
    uri: Uri,
    context: android.content.Context,
    viewModel: PlayerViewModel,
) {
    try {
        RingtoneManager.setActualDefaultRingtoneUri(
            context,
            RingtoneManager.TYPE_RINGTONE,
            uri,
        )
    } catch (exception: SecurityException) {
        viewModel.reportUiError("Android denied permission to assign this ringtone.")
        Log.e(TAG, "Unable to assign the trimmed audio as ringtone.", exception)
    } catch (exception: IllegalArgumentException) {
        viewModel.reportUiError("This output cannot be used as a ringtone.")
        Log.e(TAG, "Invalid ringtone output URI: $uri", exception)
    }
}

private fun formatTime(milliseconds: Long): String {
    val seconds = milliseconds.coerceAtLeast(0L) / 1_000L
    return String.format(Locale.ROOT, "%d:%02d", seconds / 60L, seconds % 60L)
}

private fun formatFileSize(bytes: Long): String =
    when {
        bytes >= 1_000_000_000L -> String.format(Locale.ROOT, "%.2f GB", bytes / 1_000_000_000.0)
        bytes >= 1_000_000L -> String.format(Locale.ROOT, "%.1f MB", bytes / 1_000_000.0)
        else -> String.format(Locale.ROOT, "%.0f KB", bytes / 1_000.0)
    }

private const val TRIM_FORMAT_M4A = "m4a_aac"
private const val TRIM_FORMAT_MP3 = "mp3"
private const val PREVIEW_DURATION_MS = 30_000L
private const val TAG = "AudioToolsScreens"
