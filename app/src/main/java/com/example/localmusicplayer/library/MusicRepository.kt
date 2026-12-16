package com.example.localmusicplayer.library

import android.content.ContentUris
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.AtomicFile
import androidx.annotation.WorkerThread
import com.example.localmusicplayer.settings.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID

data class MusicTrack(
    val id: String,
    val uri: Uri,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: Long,
    val durationMs: Long,
    val sizeBytes: Long,
    val dateAddedSeconds: Long,
    val folderPath: String,
    val displayName: String = "",
    val mimeType: String = "",
    val bitrateBps: Long = 0L,
    val artworkUri: Uri? = null,
)

data class LocalPlaylist(
    val id: String,
    val name: String,
    val songIds: List<String>,
    val createdAtMs: Long,
    val updatedAtMs: Long,
)

internal fun isNumericMediaStoreId(title: String?, mediaId: String?): Boolean {
    val titleNumber = title?.trim()?.toLongOrNull() ?: return false
    val mediaIdNumber = mediaId?.toLongOrNull() ?: return false
    return titleNumber == mediaIdNumber
}

class MusicRepository(context: Context, private val artistGrouper: ArtistGrouper = ArtistGrouper(context)) {
    private val appContext = context.applicationContext
    private val playlistDirectory = File(appContext.filesDir, PLAYLIST_DIRECTORY)

    suspend fun queryTracks(settings: AppSettings = AppSettings()): List<MusicTrack> =
        withContext(Dispatchers.IO) {
            queryTracksOnIo(settings)
        }

    suspend fun loadPlaylists(): List<LocalPlaylist> = withContext(Dispatchers.IO) {
        if (!playlistDirectory.exists()) return@withContext emptyList()
        val files = playlistDirectory.listFiles { file ->
            file.isFile && file.extension.equals(JSON_EXTENSION, ignoreCase = true)
        } ?: throw IOException("Unable to read local playlist directory.")
        files.map(::readPlaylist)
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    }

    suspend fun createPlaylist(name: String, songIds: List<String>): LocalPlaylist =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            LocalPlaylist(
                id = UUID.randomUUID().toString(),
                name = validatePlaylistName(name),
                songIds = songIds.toList(),
                createdAtMs = now,
                updatedAtMs = now,
            ).also(::writePlaylist)
        }

    suspend fun savePlaylist(playlist: LocalPlaylist) = withContext(Dispatchers.IO) {
        writePlaylist(
            playlist.copy(
                name = validatePlaylistName(playlist.name),
                songIds = playlist.songIds.toList(),
                updatedAtMs = System.currentTimeMillis(),
            ),
        )
    }

    suspend fun deletePlaylist(id: String): Boolean = withContext(Dispatchers.IO) {
        val file = playlistFile(id)
        if (!file.exists()) return@withContext false
        AtomicFile(file).delete()
        true
    }

    suspend fun loadPlaylist(id: String): LocalPlaylist = withContext(Dispatchers.IO) {
        readPlaylist(playlistFile(id))
    }

    @WorkerThread
    @Suppress("DEPRECATION")
    private fun queryTracksOnIo(settings: AppSettings): List<MusicTrack> {
        val projection = buildList {
            add(MediaStore.Audio.Media._ID)
            add(MediaStore.Audio.Media.TITLE)
            add(MediaStore.Audio.Media.DISPLAY_NAME)
            add(MediaStore.Audio.Media.ARTIST)
            add(MediaStore.Audio.Media.ALBUM)
            add(MediaStore.Audio.Media.ALBUM_ID)
            add(MediaStore.Audio.Media.DURATION)
            add(MediaStore.Audio.Media.SIZE)
            add(MediaStore.Audio.Media.DATE_ADDED)
            add(MediaStore.Audio.Media.MIME_TYPE)
            add(MediaStore.Audio.Media.DATA)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Audio.Media.RELATIVE_PATH)
            }
        }.toTypedArray()
        val selection = "${MediaStore.Audio.Media.DURATION} >= ? AND ${MediaStore.Audio.Media.SIZE} >= ?"
        val selectionArgs = arrayOf(
            settings.minimumTrackDurationMs.toString(),
            settings.minimumTrackSizeBytes.toString(),
        )
        val sortOrder = "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC"
        val cursor = appContext.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            projection,
            selection,
            selectionArgs,
            sortOrder,
        ) ?: throw IOException("MediaStore returned no cursor for audio query.")

        val tracks = cursor.use { readTracks(it, settings) }
        val comparator = compareBy<MusicTrack> { track ->
            val title = if (settings.cleanBracketTagsForSorting) {
                cleanBracketTags(track.title)
            } else {
                track.title
            }
            when (settings.librarySortOrder) {
                SORT_ARTIST -> if (settings.groupArtistsAsSingers) {
                    artistGrouper.groupingKey(track.artist)
                } else {
                    track.artist
                }
                SORT_ALBUM -> track.album
                SORT_DATE_ADDED -> track.dateAddedSeconds.toString().padStart(DATE_SORT_WIDTH, '0')
                SORT_DURATION -> track.durationMs.toString().padStart(DURATION_SORT_WIDTH, '0')
                else -> title
            }.lowercase(Locale.ROOT)
        }.thenBy { it.title.lowercase(Locale.ROOT) }
        val sorted = tracks.sortedWith(comparator)
        return if (settings.sortAscending) sorted else sorted.asReversed()
    }

    private fun readTracks(cursor: Cursor, settings: AppSettings): List<MusicTrack> {
        val idIndex = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
        val titleIndex = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
        val displayNameIndex = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
        val artistIndex = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
        val albumIndex = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
        val albumIdIndex = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
        val durationIndex = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
        val sizeIndex = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
        val dateAddedIndex = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
        val mimeTypeIndex = cursor.getColumnIndex(MediaStore.Audio.Media.MIME_TYPE)
        val dataIndex = cursor.getColumnIndex(MediaStore.Audio.Media.DATA)
        val relativePathIndex = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            cursor.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)
        } else {
            -1
        }

        return buildList {
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idIndex)
                val displayName = cursor.getString(displayNameIndex).orEmpty()
                val relativePath = relativePathIndex.takeIf { it >= 0 }
                    ?.let(cursor::getString)
                    .orEmpty()
                val absolutePath = dataIndex.takeIf { it >= 0 }
                    ?.let(cursor::getString)
                    .orEmpty()
                val folderPath = resolveFolderPath(relativePath, absolutePath)
                if (!shouldIncludeFolder(folderPath, settings)) continue

                val fallbackTitle = displayName.substringBeforeLast('.', displayName)
                    .takeIf(String::isNotBlank)
                    ?: "Audio file"
                val title = cursor.getString(titleIndex)
                    ?.trim()
                    ?.takeIf { it.isNotBlank() && !isNumericMediaStoreId(it, id.toString()) }
                    ?: fallbackTitle
                val rawArtist = cursor.getString(artistIndex)
                val artist = if (settings.groupArtistsAsSingers) {
                    artistGrouper.singerForTrack(rawArtist, displayName)
                } else {
                    rawArtist.orEmpty()
                }
                if (artist.isBlank() && !settings.includeUnknownArtists) continue
                val durationMs = cursor.getLong(durationIndex)
                val sizeBytes = cursor.getLong(sizeIndex)
                val albumId = cursor.getLong(albumIdIndex)
                val bitrateBps = if (durationMs > 0L && sizeBytes > 0L) {
                    (sizeBytes.toDouble() * 8_000.0 / durationMs).toLong()
                } else {
                    0L
                }

                add(
                    MusicTrack(
                        id = id.toString(),
                        uri = ContentUris.withAppendedId(
                            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                            id,
                        ),
                        title = title,
                        artist = artist,
                        album = cursor.getString(albumIndex).orEmpty(),
                        albumId = albumId,
                        durationMs = durationMs,
                        sizeBytes = sizeBytes,
                        dateAddedSeconds = cursor.getLong(dateAddedIndex),
                        folderPath = folderPath,
                        displayName = displayName,
                        mimeType = mimeTypeIndex.takeIf { it >= 0 }
                            ?.let(cursor::getString)
                            .orEmpty(),
                        bitrateBps = bitrateBps,
                        artworkUri = albumId.takeIf { it >= 0L }?.let {
                            ContentUris.withAppendedId(ALBUM_ART_URI, it)
                        },
                    ),
                )
            }
        }
    }

    private fun shouldIncludeFolder(folderPath: String, settings: AppSettings): Boolean {
        val normalizedPath = normalizePath(folderPath)
        if (settings.hiddenFolders.any { hiddenFolder ->
                val hiddenPath = normalizePath(hiddenFolder)
                hiddenPath.isNotEmpty() &&
                    (normalizedPath == hiddenPath || normalizedPath.startsWith("$hiddenPath/"))
            }
        ) {
            return false
        }
        if (settings.showHiddenFolders) return true
        return normalizedPath.split('/').none { segment -> segment.startsWith('.') }
    }

    private fun resolveFolderPath(relativePath: String, absolutePath: String): String =
        when {
            relativePath.isNotBlank() -> relativePath.trimEnd('/')
            absolutePath.isNotBlank() -> File(absolutePath).parent.orEmpty()
            else -> ""
        }

    private fun normalizePath(path: String): String =
        path.replace('\\', '/').trim().trim('/').lowercase(Locale.ROOT)

    private fun cleanBracketTags(title: String): String =
        BRACKET_TAG.replace(title, " ")
            .replace(WHITESPACE, " ")
            .trim()
            .ifBlank { title.trim() }

    private fun validatePlaylistName(name: String): String =
        name.trim().also {
            require(it.isNotEmpty()) { "Playlist name must not be blank." }
            require(it.length <= MAX_PLAYLIST_NAME_LENGTH) { "Playlist name is too long." }
        }

    private fun playlistFile(id: String): File {
        require(VALID_PLAYLIST_ID.matches(id)) { "Invalid playlist ID." }
        return File(playlistDirectory, "$id.$JSON_EXTENSION")
    }

    private fun readPlaylist(file: File): LocalPlaylist {
        val json = AtomicFile(file).openRead().bufferedReader(Charsets.UTF_8).use { it.readText() }
        val objectValue = JSONObject(json)
        val songIdsJson = objectValue.getJSONArray(JSON_SONG_IDS)
        val songIds = List(songIdsJson.length()) { index -> songIdsJson.getString(index) }
        return LocalPlaylist(
            id = objectValue.getString(JSON_ID),
            name = validatePlaylistName(objectValue.getString(JSON_NAME)),
            songIds = songIds,
            createdAtMs = objectValue.getLong(JSON_CREATED_AT_MS),
            updatedAtMs = objectValue.getLong(JSON_UPDATED_AT_MS),
        ).also { playlist ->
            require(file.name == "${playlist.id}.$JSON_EXTENSION") {
                "Playlist ID does not match its file name."
            }
        }
    }

    private fun writePlaylist(playlist: LocalPlaylist) {
        val file = playlistFile(playlist.id)
        if (!playlistDirectory.exists() && !playlistDirectory.mkdirs()) {
            throw IOException("Unable to create local playlist directory.")
        }
        val songIds = JSONArray()
        playlist.songIds.forEach(songIds::put)
        val json = JSONObject()
            .put(JSON_ID, playlist.id)
            .put(JSON_NAME, playlist.name)
            .put(JSON_SONG_IDS, songIds)
            .put(JSON_CREATED_AT_MS, playlist.createdAtMs)
            .put(JSON_UPDATED_AT_MS, playlist.updatedAtMs)
            .toString(2)
        val atomicFile = AtomicFile(file)
        val output = atomicFile.startWrite()
        try {
            output.write(json.toByteArray(Charsets.UTF_8))
            atomicFile.finishWrite(output)
        } catch (exception: IOException) {
            atomicFile.failWrite(output)
            throw exception
        }
    }

    private companion object {
        const val PLAYLIST_DIRECTORY = "playlists"
        const val JSON_EXTENSION = "json"
        const val JSON_ID = "id"
        const val JSON_NAME = "name"
        const val JSON_SONG_IDS = "songIds"
        const val JSON_CREATED_AT_MS = "createdAtMs"
        const val JSON_UPDATED_AT_MS = "updatedAtMs"
        const val MAX_PLAYLIST_NAME_LENGTH = 100
        const val SORT_ARTIST = "artist"
        const val SORT_ALBUM = "album"
        const val SORT_DATE_ADDED = "dateAdded"
        const val SORT_DURATION = "duration"
        val ALBUM_ART_URI = Uri.parse("content://media/external/audio/albumart")
        const val DATE_SORT_WIDTH = 20
        const val DURATION_SORT_WIDTH = 20
        val VALID_PLAYLIST_ID = Regex("""[A-Za-z0-9_-]{1,80}""")
        val BRACKET_TAG = Regex("""\[[^\]]*]|\([^)]*\)""")
        val WHITESPACE = Regex("""\s+""")
    }
}
