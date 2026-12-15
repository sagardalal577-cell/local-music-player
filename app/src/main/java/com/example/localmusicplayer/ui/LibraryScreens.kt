package com.example.localmusicplayer.ui

import android.Manifest
import android.app.Activity
import android.os.Build
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.MergeType
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.localmusicplayer.library.LocalPlaylist
import com.example.localmusicplayer.library.MusicTrack
import com.example.localmusicplayer.player.PlayerViewModel
import com.example.localmusicplayer.settings.AppSettings
import com.example.localmusicplayer.settings.DEFAULT_WELCOME_MESSAGE
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.Locale

private enum class LibraryTab(
    val title: String,
    val icon: ImageVector,
) {
    SONGS("Songs", Icons.Filled.MusicNote),
    SINGERS("Singers", Icons.Filled.Person),
    FOLDERS("Folders", Icons.Filled.Folder),
    PLAYLISTS("Playlists", Icons.AutoMirrored.Filled.PlaylistPlay),
    SETTINGS("Settings", Icons.Filled.Settings),
}

private enum class SongQuickFilter(val label: String) {
    ALL("All songs"),
    FAVORITES("Favorites"),
    MOST_PLAYED("Most Played"),
    RECENTLY_ADDED("Recently Added"),
    RECENTLY_PLAYED("Recently Played"),
}

private const val TAG = "LibraryScreens"
private val TRACK_TITLE_ORDER =
    compareBy(String.CASE_INSENSITIVE_ORDER) { track: MusicTrack -> track.title }

@Composable
fun LibraryScreens(viewModel: PlayerViewModel) {
    val tracks by viewModel.tracks.collectAsState()
    val playlists by viewModel.playlists.collectAsState()
    val settings by viewModel.settings.collectAsState()
    val currentTrackId by viewModel.currentTrackId.collectAsState()
    val currentArtworkTrackUri by viewModel.currentArtworkTrackUri.collectAsState()
    val currentArtworkBitmap by viewModel.currentArtworkBitmap.collectAsState()
    val isPlaying by viewModel.isPlaying.collectAsState()
    val shuffleEnabled by viewModel.shuffleEnabled.collectAsState()
    val repeatMode by viewModel.repeatMode.collectAsState()
    val positionMs by viewModel.positionMs.collectAsState()
    val durationMs by viewModel.durationMs.collectAsState()
    val queueSongIds by viewModel.queueSongIds.collectAsState()
    val audioTrackSpec by viewModel.audioTrackSpec.collectAsState()
    val localStats by viewModel.localStats.collectAsState()
    val error by viewModel.error.collectAsState()

    LiquidGlassTheme(
        artworkTrackUri = currentArtworkTrackUri,
        artworkBitmap = currentArtworkBitmap,
    ) {
        LibraryContent(
            viewModel = viewModel,
            tracks = tracks,
            playlists = playlists,
            settings = settings,
            currentTrackId = currentTrackId,
            isPlaying = isPlaying,
            shuffleEnabled = shuffleEnabled,
            repeatMode = repeatMode,
            positionMs = positionMs,
            durationMs = durationMs,
            queueSongIds = queueSongIds,
            audioTrackSpec = audioTrackSpec,
            favoriteIds = localStats.favoriteSongIds,
            playCounts = localStats.playCounts,
            lastPlayedAtMs = localStats.lastPlayedAtMs,
            error = error,
        )
    }
}

@Composable
private fun LibraryContent(
    viewModel: PlayerViewModel,
    tracks: List<MusicTrack>,
    playlists: List<LocalPlaylist>,
    settings: AppSettings,
    currentTrackId: String?,
    isPlaying: Boolean,
    shuffleEnabled: Boolean,
    repeatMode: Int,
    positionMs: Long,
    durationMs: Long,
    queueSongIds: List<String>,
    audioTrackSpec: com.example.localmusicplayer.player.AudioTrackSpec?,
    favoriteIds: Set<String>,
    playCounts: Map<String, Long>,
    lastPlayedAtMs: Map<String, Long>,
    error: String?,
) {
    var selectedTab by rememberSaveable { mutableStateOf(LibraryTab.SONGS) }
    var searchText by rememberSaveable { mutableStateOf("") }
    var selectedFolder by rememberSaveable { mutableStateOf<String?>(null) }
    var mergeSinger by remember { mutableStateOf<String?>(null) }
    var showCreatePlaylist by rememberSaveable { mutableStateOf(false) }
    var showWelcomeMessageDialog by rememberSaveable { mutableStateOf(false) }
    var welcomeMessageDraft by rememberSaveable { mutableStateOf(settings.welcomeMessage) }
    var nowPlayingExpanded by rememberSaveable { mutableStateOf(false) }
    var audioToolsPage by rememberSaveable { mutableStateOf<AudioToolsPage?>(null) }
    var selectedToolTrack by remember { mutableStateOf<MusicTrack?>(null) }
    var actionTrack by remember { mutableStateOf<MusicTrack?>(null) }
    var addToPlaylistTrack by remember { mutableStateOf<MusicTrack?>(null) }
    val visibleTracks = remember(tracks, searchText) { tracks.filterBy(searchText) }
    val deleteLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) viewModel.refreshLibrary()
    }

    fun requestDelete(tracksToDelete: List<MusicTrack>) {
        if (tracksToDelete.isEmpty()) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            viewModel.reportUiError("Android requires Android 11 or later to request safe media deletion.")
            return
        }
        try {
            val request = viewModel.createDeleteRequest(tracksToDelete)
            deleteLauncher.launch(IntentSenderRequest.Builder(request.intentSender).build())
        } catch (exception: Exception) {
            Log.e(TAG, "Unable to start the user-approved media deletion flow.", exception)
            viewModel.reportUiError(exception.message ?: "Unable to request track deletion.")
        }
    }

    fun openWelcomeMessageDialog() {
        welcomeMessageDraft = settings.welcomeMessage
        showWelcomeMessageDialog = true
    }

    Box(Modifier.fillMaxSize()) {
        LiquidGlassBackdrop(
            amoledBlackEnabled = settings.amoledBlackEnabled,
            modifier = Modifier.fillMaxSize(),
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .imePadding()
                .windowInsetsPadding(WindowInsets.statusBars)
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(top = 8.dp),
        ) {
            Header(
                selectedTab = selectedTab,
                onRefresh = viewModel::refreshLibrary,
                searchText = searchText,
                onSearchTextChange = { searchText = it },
                settings = settings,
                onEditWelcomeMessage = ::openWelcomeMessageDialog,
                onDismissWelcomeBanner = {
                    viewModel.updateSettings { it.copy(showWelcomeBanner = false) }
                },
            )
            if (error != null) {
                Text(
                    text = error,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = 22.dp, vertical = 4.dp),
                )
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                val activeToolsPage = audioToolsPage
                if (activeToolsPage != null) {
                    AudioToolsScreens(
                        page = activeToolsPage,
                        tracks = tracks,
                        selectedTrack = selectedToolTrack,
                        viewModel = viewModel,
                        onBack = { audioToolsPage = null },
                        onRequestDelete = ::requestDelete,
                    )
                } else {
                    when (selectedTab) {
                        LibraryTab.SONGS -> SongsScreen(
                            tracks = visibleTracks,
                            favoriteIds = favoriteIds,
                            playCounts = playCounts,
                            lastPlayedAtMs = lastPlayedAtMs,
                            onPlay = { queue, index -> viewModel.playTracks(queue, index) },
                            onFavorite = viewModel::toggleFavorite,
                            onMore = { actionTrack = it },
                        )
                        LibraryTab.SINGERS -> SingersScreen(
                            tracks = tracks,
                            searchText = searchText,
                            onPlay = { queue, index -> viewModel.playTracks(queue, index) },
                            onMerge = { mergeSinger = it },
                        )
                        LibraryTab.FOLDERS -> FoldersScreen(
                            tracks = tracks,
                            searchText = searchText,
                            selectedFolder = selectedFolder,
                            favoriteIds = favoriteIds,
                            onSelectFolder = { selectedFolder = it },
                            onBack = { selectedFolder = null },
                            onPlay = { folderTracks, startIndex, folderPath ->
                                viewModel.playTracks(
                                    folderTracks,
                                    startIndex,
                                    "folder:$folderPath",
                                )
                            },
                            onFavorite = viewModel::toggleFavorite,
                            onMore = { actionTrack = it },
                        )
                        LibraryTab.PLAYLISTS -> PlaylistsScreen(
                            playlists = playlists.filter { it.name.contains(searchText, ignoreCase = true) },
                            onCreate = { showCreatePlaylist = true },
                            onPlay = viewModel::playPlaylist,
                        )
                        LibraryTab.SETTINGS -> SettingsScreen(
                            settings = settings,
                            onUpdate = viewModel::updateSettings,
                            onEditWelcomeMessage = ::openWelcomeMessageDialog,
                            viewModel = viewModel,
                            onOpenTrimmer = {
                                selectedToolTrack = tracks.firstOrNull { it.id == currentTrackId } ?: tracks.firstOrNull()
                                audioToolsPage = AudioToolsPage.TRIMMER
                            },
                            onOpenHealth = {
                                selectedToolTrack = null
                                audioToolsPage = AudioToolsPage.LIBRARY_HEALTH
                            },
                        )
                    }
                }
            }

            MiniPlayer(
                track = tracks.firstOrNull { it.id == currentTrackId },
                isPlaying = isPlaying,
                onPlayPause = { if (isPlaying) viewModel.pause() else viewModel.play() },
                onNext = viewModel::skipToNext,
                onExpand = { nowPlayingExpanded = true },
            )
            FloatingNavigationBar(
                selectedTab = selectedTab,
                onSelect = {
                    selectedTab = it
                    if (it != LibraryTab.FOLDERS) selectedFolder = null
                },
            )
            Spacer(Modifier.height(6.dp))
        }

        AnimatedVisibility(
            visible = nowPlayingExpanded,
            modifier = Modifier.fillMaxSize(),
            enter = slideInVertically(
                initialOffsetY = { it },
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
            ) + fadeIn(),
            exit = slideOutVertically(
                targetOffsetY = { it },
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
            ) + fadeOut(),
        ) {
            NowPlayingSheet(
                viewModel = viewModel,
                track = tracks.firstOrNull { it.id == currentTrackId },
                tracks = tracks,
                playlists = playlists,
                isPlaying = isPlaying,
                shuffleEnabled = shuffleEnabled,
                repeatMode = repeatMode,
                positionMs = positionMs,
                durationMs = durationMs,
                queueSongIds = queueSongIds,
                audioTrackSpec = audioTrackSpec,
                amoledBlackEnabled = settings.amoledBlackEnabled,
                onDismiss = { nowPlayingExpanded = false },
                onOpenTrimmer = { track ->
                    selectedToolTrack = track
                    audioToolsPage = AudioToolsPage.TRIMMER
                    nowPlayingExpanded = false
                },
                onDelete = { track -> requestDelete(listOf(track)) },
            )
        }
    }

    mergeSinger?.let { source ->
        MergeSingerDialog(
            sourceSinger = source,
            onDismiss = { mergeSinger = null },
            onMerge = { alias, canonical ->
                viewModel.mergeSinger(alias, canonical)
                mergeSinger = null
            },
        )
    }
    if (showCreatePlaylist) {
        CreatePlaylistDialog(
            onDismiss = { showCreatePlaylist = false },
            onCreate = { name ->
                viewModel.createPlaylist(name)
                showCreatePlaylist = false
            },
        )
    }
    actionTrack?.let { track ->
        TrackActionsDialog(
            track = track,
            onDismiss = { actionTrack = null },
            onTrim = {
                selectedToolTrack = track
                audioToolsPage = AudioToolsPage.TRIMMER
                actionTrack = null
            },
            onAddToPlaylist = {
                addToPlaylistTrack = track
                actionTrack = null
            },
            onHealth = {
                selectedToolTrack = track
                audioToolsPage = AudioToolsPage.LIBRARY_HEALTH
                actionTrack = null
            },
            onDelete = {
                requestDelete(listOf(track))
                actionTrack = null
            },
        )
    }
    addToPlaylistTrack?.let { track ->
        AddTrackToPlaylistDialog(
            playlists = playlists,
            onDismiss = { addToPlaylistTrack = null },
            onSelect = { playlist ->
                viewModel.addTrackToPlaylist(playlist, track)
                addToPlaylistTrack = null
            },
        )
    }
    if (showWelcomeMessageDialog) {
        AlertDialog(
            onDismissRequest = { showWelcomeMessageDialog = false },
            containerColor = Color.Black,
            title = { Text("Welcome message") },
            text = {
                OutlinedTextField(
                    value = welcomeMessageDraft,
                    onValueChange = { welcomeMessageDraft = it },
                    label = { Text("Message") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                )
            },
            confirmButton = {
                Row {
                    TextButton(onClick = { welcomeMessageDraft = DEFAULT_WELCOME_MESSAGE }) {
                        Text("Reset")
                    }
                    TextButton(
                        onClick = {
                            if (
                                viewModel.updateSettings {
                                    it.copy(welcomeMessage = welcomeMessageDraft)
                                }
                            ) {
                                showWelcomeMessageDialog = false
                            }
                        },
                    ) {
                        Text("Save")
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showWelcomeMessageDialog = false }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun Header(
    selectedTab: LibraryTab,
    onRefresh: () -> Unit,
    searchText: String,
    onSearchTextChange: (String) -> Unit,
    settings: AppSettings,
    onEditWelcomeMessage: () -> Unit,
    onDismissWelcomeBanner: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 22.dp, end = 14.dp, top = 8.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = "MUSIC PLAYER",
                color = MaterialTheme.colorScheme.primary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 2.sp,
            )
            Text(
                text = selectedTab.title,
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
            )
        }
        IconButton(onClick = onRefresh) {
            Icon(Icons.Filled.Refresh, contentDescription = "Refresh library")
        }
    }
    if (selectedTab == LibraryTab.SONGS && settings.showWelcomeBanner) {
        WelcomeMessageBanner(
            message = settings.welcomeMessage,
            onEdit = onEditWelcomeMessage,
            onDismiss = onDismissWelcomeBanner,
        )
    }
    if (selectedTab != LibraryTab.SETTINGS) {
        OutlinedTextField(
            value = searchText,
            onValueChange = onSearchTextChange,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            placeholder = { Text("Search this device") },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            trailingIcon = {
                if (searchText.isNotEmpty()) {
                    IconButton(onClick = { onSearchTextChange("") }) {
                        Icon(Icons.Filled.Close, contentDescription = "Clear search")
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(20.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        )
    }
}

@Composable
private fun WelcomeMessageBanner(
    message: String,
    onEdit: () -> Unit,
    onDismiss: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 2.dp)
            .clip(CircleShape)
            .background(Color.Black)
            .border(1.dp, Color(0x2EFFFFFF), CircleShape)
            .padding(start = 13.dp, top = 8.dp, bottom = 8.dp, end = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Filled.MusicNote,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = message,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .clickable(onClick = onEdit)
                .padding(start = 9.dp),
        )
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(CircleShape)
                .clickable(onClick = onDismiss, role = Role.Button),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Filled.Close,
                contentDescription = "Dismiss welcome message",
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun SongsScreen(
    tracks: List<MusicTrack>,
    favoriteIds: Set<String>,
    playCounts: Map<String, Long>,
    lastPlayedAtMs: Map<String, Long>,
    onPlay: (List<MusicTrack>, Int) -> Unit,
    onFavorite: (String) -> Boolean,
    onMore: (MusicTrack) -> Unit,
) {
    var selectedFilter by rememberSaveable { mutableStateOf(SongQuickFilter.ALL) }
    val alphabeticalTracks = remember(tracks) { tracks.sortedWith(TRACK_TITLE_ORDER) }
    val displayedTracks = remember(tracks, favoriteIds, playCounts, lastPlayedAtMs, selectedFilter) {
        val tracksById = tracks.associateBy(MusicTrack::id)
        when (selectedFilter) {
            SongQuickFilter.ALL -> alphabeticalTracks
            SongQuickFilter.FAVORITES -> alphabeticalTracks.filter { it.id in favoriteIds }
            SongQuickFilter.MOST_PLAYED -> playCounts.entries
                .sortedWith(
                    compareByDescending<Map.Entry<String, Long>> { it.value }
                        .thenByDescending { lastPlayedAtMs[it.key] ?: 0L },
                )
                .mapNotNull { tracksById[it.key] }
            SongQuickFilter.RECENTLY_ADDED -> tracks.sortedWith(
                compareByDescending<MusicTrack> { it.dateAddedSeconds }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title },
            )
            SongQuickFilter.RECENTLY_PLAYED -> lastPlayedAtMs.entries
                .sortedByDescending { it.value }
                .mapNotNull { tracksById[it.key] }
        }
    }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SongQuickFilter.entries.forEach { filter ->
                FilterChip(
                    selected = selectedFilter == filter,
                    onClick = { selectedFilter = filter },
                    label = { Text(filter.label) },
                )
            }
        }
        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(top = 4.dp, bottom = 8.dp),
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    start = 16.dp,
                    end = 8.dp,
                    bottom = 12.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (displayedTracks.isEmpty()) {
                    item {
                        EmptyLibraryMessage(
                            if (tracks.isEmpty()) "No matching songs found on this device."
                            else "No songs in ${selectedFilter.label.lowercase(Locale.ROOT)}.",
                        )
                    }
                }
                items(displayedTracks, key = MusicTrack::id) { track ->
                    SongRow(
                        track = track,
                        isFavorite = track.id in favoriteIds,
                        onClick = {
                            val index = displayedTracks.indexOfFirst { it.id == track.id }
                            if (index >= 0) onPlay(displayedTracks, index)
                        },
                        onFavorite = { onFavorite(track.id) },
                        onMore = { onMore(track) },
                    )
                }
            }
            Column(
                modifier = Modifier
                    .width(28.dp)
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(end = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ('A'..'Z').forEach { letter ->
                    Text(
                        text = letter.toString(),
                        color = MaterialTheme.colorScheme.primary,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clickable {
                                val index = displayedTracks.indexOfFirst { it.title.startsWith(letter, true) }
                                if (index >= 0) scope.launch { listState.animateScrollToItem(index) }
                            }
                            .padding(vertical = 3.dp, horizontal = 5.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SongRow(
    track: MusicTrack,
    isFavorite: Boolean,
    onClick: () -> Unit,
    onFavorite: () -> Unit,
    onMore: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Color.White.copy(alpha = 0.045f))
            .clickable(onClick = onClick)
            .padding(start = 12.dp, top = 9.dp, bottom = 9.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(
                    Brush.linearGradient(
                        listOf(
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.34f),
                            MaterialTheme.colorScheme.secondary.copy(alpha = 0.16f),
                        ),
                    ),
                ),
            contentAlignment = Alignment.Center,
        ) {
            CachedArtworkImage(
                uri = track.uri,
                maxDimension = 160,
                fallbackArtworkUri = track.artworkUri,
                modifier = Modifier.fillMaxSize(),
                contentDescription = track.title,
            ) {
                Icon(Icons.Filled.MusicNote, contentDescription = null)
            }
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 11.dp),
        ) {
            Text(
                text = track.title,
                maxLines = 1,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = listOf(track.artist, track.album)
                    .filter(String::isNotBlank)
                    .joinToString(" • ")
                    .ifBlank { "Unknown artist" },
                maxLines = 1,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
            Row(
                modifier = Modifier.padding(top = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                FormatBadge(audioFormat(track))
                if (track.bitrateBps > 0L) {
                    FormatBadge("${track.bitrateBps / 1_000L} kbps")
                }
            }
        }
        IconButton(onClick = onFavorite) {
            Icon(
                imageVector = if (isFavorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                contentDescription = if (isFavorite) "Remove favorite" else "Add favorite",
                tint = if (isFavorite) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = onMore) {
            Icon(Icons.Filled.MoreHoriz, contentDescription = "Track actions")
        }
    }
}

@Composable
private fun FormatBadge(label: String) {
    Text(
        text = label,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontSize = 10.sp,
        lineHeight = 12.sp,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(Color.White.copy(alpha = 0.09f))
            .padding(horizontal = 6.dp, vertical = 3.dp),
    )
}

@Composable
private fun SingersScreen(
    tracks: List<MusicTrack>,
    searchText: String,
    onPlay: (List<MusicTrack>, Int) -> Unit,
    onMerge: (String) -> Unit,
) {
    val singers = remember(tracks) {
        tracks.groupBy { it.artist.ifBlank { "Unknown singer" } }
            .toSortedMap(String.CASE_INSENSITIVE_ORDER)
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            horizontal = 16.dp,
            vertical = 8.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        val visibleSingers = singers.filterKeys { it.contains(searchText, ignoreCase = true) }
        if (visibleSingers.isEmpty()) item { EmptyLibraryMessage("No singers found.") }
        items(visibleSingers.entries.toList(), key = { it.key }) { (singer, songs) ->
            val orderedSongs = songs.sortedWith(TRACK_TITLE_ORDER)
            LiquidGlassCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        if (orderedSongs.isNotEmpty()) onPlay(orderedSongs, 0)
                    },
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 15.dp, top = 10.dp, bottom = 10.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.Person, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 12.dp),
                    ) {
                        Text(singer, fontWeight = FontWeight.SemiBold)
                        Text(
                            "${songs.size} ${if (songs.size == 1) "song" else "songs"}",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    IconButton(onClick = { onMerge(singer) }) {
                        Icon(Icons.AutoMirrored.Filled.MergeType, contentDescription = "Rename or merge singer")
                    }
                }
            }
        }
    }
}

@Composable
private fun FoldersScreen(
    tracks: List<MusicTrack>,
    searchText: String,
    selectedFolder: String?,
    favoriteIds: Set<String>,
    onSelectFolder: (String) -> Unit,
    onBack: () -> Unit,
    onPlay: (List<MusicTrack>, Int, String) -> Unit,
    onFavorite: (String) -> Boolean,
    onMore: (MusicTrack) -> Unit,
) {
    val folders = remember(tracks) {
        tracks.groupBy { it.folderPath.ifBlank { "Unknown folder" } }
            .toSortedMap(String.CASE_INSENSITIVE_ORDER)
    }
    val currentFolderPath = selectedFolder
    if (currentFolderPath != null) {
        Column(Modifier.fillMaxSize()) {
            TextButtonWithBack(currentFolderPath, onBack)
            SongsList(
                tracks = folders[currentFolderPath].orEmpty()
                    .filter { it.title.contains(searchText, true) || it.artist.contains(searchText, true) },
                favoriteIds = favoriteIds,
                onPlay = { folderTracks, startIndex ->
                    onPlay(folderTracks, startIndex, currentFolderPath)
                },
                onFavorite = onFavorite,
                onMore = onMore,
            )
        }
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                horizontal = 16.dp,
                vertical = 8.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            val visibleFolders = folders.filterKeys { it.contains(searchText, ignoreCase = true) }
            if (visibleFolders.isEmpty()) item { EmptyLibraryMessage("No folders found.") }
            items(visibleFolders.entries.toList(), key = { it.key }) { (folder, songs) ->
                LiquidGlassCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelectFolder(folder) },
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(15.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Filled.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Column(Modifier.padding(start = 12.dp)) {
                            Text(folder.substringAfterLast('/'), fontWeight = FontWeight.Medium)
                            Text(
                                "${songs.size} ${if (songs.size == 1) "song" else "songs"}",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SongsList(
    tracks: List<MusicTrack>,
    favoriteIds: Set<String>,
    onPlay: (List<MusicTrack>, Int) -> Unit,
    onFavorite: (String) -> Boolean,
    onMore: (MusicTrack) -> Unit,
) {
    val displayedTracks = remember(tracks) { tracks.sortedWith(TRACK_TITLE_ORDER) }
    LazyColumn(
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            horizontal = 16.dp,
            vertical = 8.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        items(displayedTracks, key = MusicTrack::id) { track ->
            SongRow(
                track = track,
                isFavorite = track.id in favoriteIds,
                onClick = {
                    val index = displayedTracks.indexOfFirst { it.id == track.id }
                    if (index >= 0) onPlay(displayedTracks, index)
                },
                onFavorite = { onFavorite(track.id) },
                onMore = { onMore(track) },
            )
        }
    }
}

@Composable
private fun TextButtonWithBack(title: String, onBack: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to folders")
        }
        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1)
    }
}

@Composable
private fun PlaylistsScreen(
    playlists: List<LocalPlaylist>,
    onCreate: () -> Unit,
    onPlay: (LocalPlaylist) -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Your playlists",
                modifier = Modifier.weight(1f),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = onCreate) {
                Icon(Icons.Filled.Add, contentDescription = null)
                Text("New")
            }
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                horizontal = 16.dp,
                vertical = 8.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            if (playlists.isEmpty()) item { EmptyLibraryMessage("Create a playlist to organize songs offline.") }
            items(playlists, key = LocalPlaylist::id) { playlist ->
                LiquidGlassCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onPlay(playlist) },
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(15.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.AutoMirrored.Filled.PlaylistPlay, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Column(Modifier.padding(start = 12.dp)) {
                            Text(playlist.name, fontWeight = FontWeight.Medium)
                            Text(
                                "${playlist.songIds.size} ${if (playlist.songIds.size == 1) "song" else "songs"}",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsScreen(
    settings: AppSettings,
    onUpdate: ((AppSettings) -> AppSettings) -> Boolean,
    onEditWelcomeMessage: () -> Unit,
    viewModel: PlayerViewModel,
    onOpenTrimmer: () -> Unit,
    onOpenHealth: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var backupStatus by remember { mutableStateOf<String?>(null) }
    var crossfadeSeconds by remember(settings.crossfadeDurationMs) {
        mutableFloatStateOf(settings.crossfadeDurationMs / 1_000f)
    }
    var playbackSpeed by remember(settings.playbackSpeed) {
        mutableFloatStateOf(settings.playbackSpeed)
    }

    val exportBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri != null) {
            backupStatus = null
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        val json = viewModel.exportLocalStatsJson()
                        val output = context.contentResolver.openOutputStream(uri, "wt")
                            ?: throw IOException("Unable to create the selected backup file.")
                        output.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                    }
                    backupStatus = "Local statistics exported."
                    viewModel.clearError()
                } catch (exception: CancellationException) {
                    throw exception
                } catch (exception: Exception) {
                    Log.e(TAG, "Unable to export the local statistics backup.", exception)
                    viewModel.reportUiError(exception.message ?: "Unable to export the local backup.")
                }
            }
        }
    }
    val importBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            backupStatus = null
            scope.launch {
                try {
                    val imported = withContext(Dispatchers.IO) {
                        val input = context.contentResolver.openInputStream(uri)
                            ?: throw IOException("Unable to open the selected backup file.")
                        val json = input.use { readUtf8Limited(it, MAX_BACKUP_IMPORT_BYTES) }
                        viewModel.importLocalStatsJson(json)
                    }
                    if (imported) {
                        backupStatus = "Local statistics imported."
                        viewModel.clearError()
                    } else {
                        viewModel.reportUiError("Unable to save imported local statistics.")
                    }
                } catch (exception: CancellationException) {
                    throw exception
                } catch (exception: Exception) {
                    Log.e(TAG, "Unable to import the local statistics backup.", exception)
                    viewModel.reportUiError(exception.message ?: "Unable to import the local backup.")
                }
            }
        }
    }
    val skipSilencePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        onUpdate { it.copy(skipSilenceEnabled = true) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Text(
            "Appearance & General",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 4.dp, top = 2.dp),
        )
        SettingToggleCard(
            title = "Show welcome message",
            subtitle = "Show a compact greeting above the Songs search bar.",
            checked = settings.showWelcomeBanner,
            onCheckedChange = { enabled ->
                onUpdate { it.copy(showWelcomeBanner = enabled) }
            },
        )
        LiquidGlassCard(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onEditWelcomeMessage)
                    .padding(horizontal = 15.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text("Welcome message", fontWeight = FontWeight.SemiBold)
                    Text(
                        settings.welcomeMessage,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Icon(Icons.Filled.MusicNote, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            }
        }
        LiquidGlassCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 15.dp, vertical = 11.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Crossfade duration", fontWeight = FontWeight.SemiBold)
                        Text(
                            String.format(Locale.ROOT, "%.1f s", crossfadeSeconds),
                            color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
                Slider(
                    value = crossfadeSeconds,
                    onValueChange = { seconds ->
                        crossfadeSeconds = seconds
                        val durationMs = (seconds * 1_000f).toInt().coerceIn(0, 5_000)
                        if (!onUpdate { it.copy(crossfadeDurationMs = durationMs) }) {
                            crossfadeSeconds = settings.crossfadeDurationMs / 1_000f
                        }
                    },
                    valueRange = 0f..5f,
                    steps = 49,
                )
            }
        }
        LiquidGlassCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 15.dp, vertical = 11.dp)) {
                Text("Playback speed", fontWeight = FontWeight.SemiBold)
                Text(
                    String.format(Locale.ROOT, "%.1fx", playbackSpeed),
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelLarge,
                )
                Slider(
                    value = playbackSpeed,
                    onValueChange = { speed ->
                        playbackSpeed = speed
                        if (!onUpdate { it.copy(playbackSpeed = speed) }) {
                            playbackSpeed = settings.playbackSpeed
                        }
                    },
                    valueRange = 1f..2f,
                    steps = 9,
                )
            }
        }
        SettingToggleCard(
            title = "Skip silence",
            subtitle = "Skip silence; audio analysis can accelerate sustained silence to 2.5x.",
            checked = settings.skipSilenceEnabled,
            onCheckedChange = { enabled ->
                if (
                    !enabled ||
                    context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED
                ) {
                    onUpdate { it.copy(skipSilenceEnabled = enabled) }
                } else {
                    skipSilencePermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            },
        )
        SettingToggleCard(
            title = "Loudness Enhancer",
            subtitle = "Apply Android's audio-session loudness enhancer.",
            checked = settings.loudnessEnhancerEnabled,
            onCheckedChange = { enabled ->
                onUpdate { it.copy(loudnessEnhancerEnabled = enabled) }
            },
        )
        SettingToggleCard(
            title = "Pure AMOLED black",
            subtitle = "Use a true #000000 background and disable artwork glow.",
            checked = settings.amoledBlackEnabled,
            onCheckedChange = { enabled ->
                onUpdate { it.copy(amoledBlackEnabled = enabled) }
            },
        )
        SettingToggleCard(
            title = "Auto-resume on audio connect",
            subtitle = "Resume when wired headphones or Bluetooth audio reconnects.",
            checked = settings.autoResumeOnAudioConnect,
            onCheckedChange = { enabled ->
                onUpdate { it.copy(autoResumeOnAudioConnect = enabled) }
            },
        )
        SettingToggleCard(
            title = "Group artists as singers",
            subtitle = "Use normalized singer names in library views.",
            checked = settings.groupArtistsAsSingers,
            onCheckedChange = { enabled ->
                onUpdate { it.copy(groupArtistsAsSingers = enabled) }
            },
        )
        Button(
            onClick = { exportBackupLauncher.launch("local-music-stats.json") },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Export Local JSON Backup")
        }
        Button(
            onClick = { importBackupLauncher.launch(arrayOf("application/json", "text/plain")) },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Import Local JSON Backup")
        }
        backupStatus?.let { status ->
            Text(
                status,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
        Button(
            onClick = onOpenTrimmer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Song & Ringtone Trimmer")
        }
        Button(
            onClick = onOpenHealth,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Duplicates & Corrupt Scanner")
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Created by Mahakal",
            color = Color.White,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp, bottom = 20.dp),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
}

@Composable
private fun SettingToggleCard(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    LiquidGlassCard(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onCheckedChange(!checked) }
                .padding(horizontal = 15.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text(title, fontWeight = FontWeight.SemiBold)
                Text(
                    subtitle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Switch(checked = checked, onCheckedChange = onCheckedChange)
        }
    }
}

@Composable
private fun MiniPlayer(
    track: MusicTrack?,
    isPlaying: Boolean,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onExpand: () -> Unit,
) {
    LiquidGlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 7.dp)
            .clickable(onClick = onExpand),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 13.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)),
                contentAlignment = Alignment.Center,
            ) {
                CachedArtworkImage(
                    uri = track?.uri,
                    maxDimension = 160,
                    fallbackArtworkUri = track?.artworkUri,
                    modifier = Modifier.fillMaxSize(),
                    contentDescription = track?.title,
                ) {
                    Icon(
                        Icons.Filled.LibraryMusic,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 11.dp),
            ) {
                Text(
                    track?.title ?: "Nothing playing",
                    maxLines = 1,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    track?.artist?.ifBlank { "Local music" } ?: "Choose a song from your library",
                    maxLines = 1,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            IconButton(onClick = onPlayPause) {
                Icon(
                    if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = if (isPlaying) "Pause" else "Play",
                )
            }
            IconButton(onClick = onNext) {
                Icon(Icons.Filled.SkipNext, contentDescription = "Next track")
            }
        }
    }
}

@Composable
private fun FloatingNavigationBar(
    selectedTab: LibraryTab,
    onSelect: (LibraryTab) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .clip(CircleShape)
            .background(
                Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = 0.14f), Color.White.copy(alpha = 0.055f)),
                ),
            )
            .border(
                1.dp,
                Brush.horizontalGradient(
                    listOf(Color.White.copy(alpha = 0.42f), Color.White.copy(alpha = 0.08f)),
                ),
                CircleShape,
            )
            .padding(horizontal = 4.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LibraryTab.entries.forEach { tab ->
            val selected = selectedTab == tab
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(CircleShape)
                    .clickable { onSelect(tab) }
                    .background(
                        if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.20f)
                        else Color.Transparent,
                    )
                    .padding(vertical = 7.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Icon(
                    imageVector = tab.icon,
                    contentDescription = tab.title,
                    tint = if (selected) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(19.dp),
                )
                Text(
                    tab.title,
                    color = if (selected) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 9.sp,
                    lineHeight = 11.sp,
                )
            }
        }
    }
}

@Composable
private fun MergeSingerDialog(
    sourceSinger: String,
    onDismiss: () -> Unit,
    onMerge: (String, String) -> Unit,
) {
    var alias by remember(sourceSinger) { mutableStateOf(sourceSinger) }
    var canonical by remember(sourceSinger) { mutableStateOf(sourceSinger) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename or merge singer") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Map this singer name to a canonical name.")
                OutlinedTextField(
                    value = alias,
                    onValueChange = { alias = it },
                    label = { Text("Existing name") },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = canonical,
                    onValueChange = { canonical = it },
                    label = { Text("New or canonical name") },
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onMerge(alias.trim(), canonical.trim()) },
                enabled = alias.isNotBlank() && canonical.isNotBlank(),
            ) {
                Text("Save")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun CreatePlaylistDialog(
    onDismiss: () -> Unit,
    onCreate: (String) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New playlist") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Playlist name") },
                singleLine = true,
            )
        },
        confirmButton = {
            TextButton(onClick = { onCreate(name.trim()) }, enabled = name.isNotBlank()) {
                Text("Create")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun TrackActionsDialog(
    track: MusicTrack,
    onDismiss: () -> Unit,
    onTrim: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onHealth: () -> Unit,
    onDelete: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(track.title, maxLines = 1) },
        text = {
            Column {
                TextButton(onClick = onTrim, modifier = Modifier.fillMaxWidth()) {
                    Text("Trim / Set as ringtone")
                }
                TextButton(onClick = onAddToPlaylist, modifier = Modifier.fillMaxWidth()) {
                    Text("Add to playlist")
                }
                TextButton(onClick = onHealth, modifier = Modifier.fillMaxWidth()) {
                    Text("Duplicates & Corrupt Scanner")
                }
                TextButton(onClick = onDelete, modifier = Modifier.fillMaxWidth()) {
                    Text("Delete track")
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun AddTrackToPlaylistDialog(
    playlists: List<LocalPlaylist>,
    onDismiss: () -> Unit,
    onSelect: (LocalPlaylist) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add to playlist") },
        text = {
            if (playlists.isEmpty()) {
                Text("Create a playlist first from the Playlists tab.")
            } else {
                Column {
                    playlists.forEach { playlist ->
                        TextButton(
                            onClick = { onSelect(playlist) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(playlist.name, maxLines = 1)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun EmptyLibraryMessage(message: String) {
    Text(
        text = message,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 28.dp),
    )
}

private fun readUtf8Limited(input: InputStream, maxBytes: Int): String {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8 * 1024)
    var bytesReadTotal = 0
    while (true) {
        val bytesRead = input.read(buffer)
        if (bytesRead < 0) break
        if (bytesRead == 0) continue
        if (bytesReadTotal > maxBytes - bytesRead) {
            throw IOException("Backup files must not exceed 5 MB.")
        }
        output.write(buffer, 0, bytesRead)
        bytesReadTotal += bytesRead
    }
    return String(output.toByteArray(), Charsets.UTF_8)
}

private const val MAX_BACKUP_IMPORT_BYTES = 5 * 1024 * 1024
private fun List<MusicTrack>.filterBy(search: String): List<MusicTrack> {
    if (search.isBlank()) return this
    return filter { track ->
        track.title.contains(search, ignoreCase = true) ||
            track.artist.contains(search, ignoreCase = true) ||
            track.album.contains(search, ignoreCase = true) ||
            track.displayName.contains(search, ignoreCase = true)
    }
}

internal fun audioFormat(track: MusicTrack): String {
    val mimeFormat = track.mimeType.substringAfter('/', "").uppercase(Locale.ROOT)
    val extension = track.displayName.substringAfterLast('.', "").uppercase(Locale.ROOT)
    val format = extension.ifBlank { mimeFormat.ifBlank { "AUDIO" } }
    return when (format) {
        "MPEG", "MP3" -> "MP3"
        "X-FLAC", "FLAC" -> "FLAC"
        "WAVE", "WAV", "X-WAV" -> "WAV"
        "MP4", "M4A", "X-M4A" -> "M4A"
        "OGG", "VORBIS" -> "OGG"
        "OPUS" -> "OPUS"
        else -> format.take(5)
    }
}
