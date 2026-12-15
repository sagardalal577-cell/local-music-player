package com.example.localmusicplayer.settings

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

const val DEFAULT_WELCOME_MESSAGE = "Welcome Sagar • Have a good music"

data class AppSettings(
    val crossfadeDurationMs: Int = 0,
    val playbackSpeed: Float = 1f,
    val skipSilenceEnabled: Boolean = false,
    val loudnessEnhancerEnabled: Boolean = false,
    val softFadeInEnabled: Boolean = true,
    val resumePlaybackOnStartup: Boolean = true,
    val rememberQueue: Boolean = true,
    val rememberFolderPositions: Boolean = true,
    val rememberPlaylistPositions: Boolean = true,
    val minimumTrackDurationMs: Long = 30_000L,
    val minimumTrackSizeBytes: Long = 128L * 1024L,
    val hiddenFolders: Set<String> = emptySet(),
    val showHiddenFolders: Boolean = false,
    val cleanBracketTagsForSorting: Boolean = true,
    val librarySortOrder: String = "title",
    val sortAscending: Boolean = true,
    val groupArtistsAsSingers: Boolean = true,
    val includeUnknownArtists: Boolean = true,
    val localJsonPlaylistsEnabled: Boolean = true,
    val trimmerOutputDirectoryUri: String? = null,
    val trimmerOutputFormat: String = "m4a_aac",
    val trimmerFadeInMs: Long = 0L,
    val trimmerFadeOutMs: Long = 0L,
    val rememberTrimmerSelection: Boolean = true,
    val lastTrimStartMs: Long = 0L,
    val lastTrimEndMs: Long = 0L,
    val gesturesEnabled: Boolean = true,
    val swipeToSeekEnabled: Boolean = false,
    val swipeSeekSeconds: Int = 5,
    val doubleTapSeekSeconds: Int = 10,
    val volumeSwipeEnabled: Boolean = false,
    val shakeToChangeTrack: Boolean = false,
    val carModeEnabled: Boolean = false,
    val carModeAutoPlay: Boolean = false,
    val pauseOnCarDisconnect: Boolean = true,
    val autoResumeOnAudioConnect: Boolean = false,
    val amoledBlackEnabled: Boolean = true,
    val showWelcomeBanner: Boolean = true,
    val welcomeMessage: String = DEFAULT_WELCOME_MESSAGE,
)

class AppSettingsStore(context: Context) {
    private val preferences: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    private val mutableSettings = MutableStateFlow(loadSettings())
    val settings: StateFlow<AppSettings> = mutableSettings.asStateFlow()

    @Synchronized
    fun replace(settings: AppSettings): Boolean {
        val safeSettings = settings.copy(hiddenFolders = settings.hiddenFolders.toSet())
        validate(safeSettings)
        if (!preferences.edit().putString(KEY_SETTINGS_JSON, encode(safeSettings)).commit()) {
            return false
        }
        mutableSettings.value = safeSettings
        return true
    }

    @Synchronized
    fun update(transform: (AppSettings) -> AppSettings): Boolean =
        replace(transform(mutableSettings.value))

    fun exportJson(): String = encode(mutableSettings.value)

    @Synchronized
    fun restoreJson(json: String): Boolean =
        replace(decode(json))

    @Synchronized
    fun resetToDefaults(): Boolean =
        replace(AppSettings())

    private fun loadSettings(): AppSettings {
        return try {
            val stored = preferences.getString(KEY_SETTINGS_JSON, null) ?: return AppSettings()
            decode(stored)
        } catch (exception: Exception) {
            Log.w(TAG, "Discarding invalid saved application settings.", exception)
            preferences.edit().remove(KEY_SETTINGS_JSON).apply()
            AppSettings()
        }
    }

    private fun encode(settings: AppSettings): String {
        validate(settings)
        val hiddenFolders = JSONArray()
        settings.hiddenFolders.sorted().forEach(hiddenFolders::put)
        return JSONObject()
            .put(JSON_SCHEMA_VERSION, SCHEMA_VERSION)
            .put(KEY_CROSSFADE_DURATION_MS, settings.crossfadeDurationMs)
            .put(KEY_PLAYBACK_SPEED, settings.playbackSpeed.toDouble())
            .put(KEY_SKIP_SILENCE_ENABLED, settings.skipSilenceEnabled)
            .put(KEY_LOUDNESS_ENHANCER_ENABLED, settings.loudnessEnhancerEnabled)
            .put(KEY_SOFT_FADE_IN_ENABLED, settings.softFadeInEnabled)
            .put(KEY_RESUME_PLAYBACK_ON_STARTUP, settings.resumePlaybackOnStartup)
            .put(KEY_REMEMBER_QUEUE, settings.rememberQueue)
            .put(KEY_REMEMBER_FOLDER_POSITIONS, settings.rememberFolderPositions)
            .put(KEY_REMEMBER_PLAYLIST_POSITIONS, settings.rememberPlaylistPositions)
            .put(KEY_MINIMUM_TRACK_DURATION_MS, settings.minimumTrackDurationMs)
            .put(KEY_MINIMUM_TRACK_SIZE_BYTES, settings.minimumTrackSizeBytes)
            .put(KEY_HIDDEN_FOLDERS, hiddenFolders)
            .put(KEY_SHOW_HIDDEN_FOLDERS, settings.showHiddenFolders)
            .put(KEY_CLEAN_BRACKET_TAGS_FOR_SORTING, settings.cleanBracketTagsForSorting)
            .put(KEY_LIBRARY_SORT_ORDER, settings.librarySortOrder)
            .put(KEY_SORT_ASCENDING, settings.sortAscending)
            .put(KEY_GROUP_ARTISTS_AS_SINGERS, settings.groupArtistsAsSingers)
            .put(KEY_INCLUDE_UNKNOWN_ARTISTS, settings.includeUnknownArtists)
            .put(KEY_LOCAL_JSON_PLAYLISTS_ENABLED, settings.localJsonPlaylistsEnabled)
            .put(KEY_TRIMMER_OUTPUT_DIRECTORY_URI, settings.trimmerOutputDirectoryUri)
            .put(KEY_TRIMMER_OUTPUT_FORMAT, settings.trimmerOutputFormat)
            .put(KEY_TRIMMER_FADE_IN_MS, settings.trimmerFadeInMs)
            .put(KEY_TRIMMER_FADE_OUT_MS, settings.trimmerFadeOutMs)
            .put(KEY_REMEMBER_TRIMMER_SELECTION, settings.rememberTrimmerSelection)
            .put(KEY_LAST_TRIM_START_MS, settings.lastTrimStartMs)
            .put(KEY_LAST_TRIM_END_MS, settings.lastTrimEndMs)
            .put(KEY_GESTURES_ENABLED, settings.gesturesEnabled)
            .put(KEY_SWIPE_TO_SEEK_ENABLED, settings.swipeToSeekEnabled)
            .put(KEY_SWIPE_SEEK_SECONDS, settings.swipeSeekSeconds)
            .put(KEY_DOUBLE_TAP_SEEK_SECONDS, settings.doubleTapSeekSeconds)
            .put(KEY_VOLUME_SWIPE_ENABLED, settings.volumeSwipeEnabled)
            .put(KEY_SHAKE_TO_CHANGE_TRACK, settings.shakeToChangeTrack)
            .put(KEY_CAR_MODE_ENABLED, settings.carModeEnabled)
            .put(KEY_CAR_MODE_AUTO_PLAY, settings.carModeAutoPlay)
            .put(KEY_PAUSE_ON_CAR_DISCONNECT, settings.pauseOnCarDisconnect)
            .put(KEY_AUTO_RESUME_ON_AUDIO_CONNECT, settings.autoResumeOnAudioConnect)
            .put(KEY_AMOLED_BLACK_ENABLED, settings.amoledBlackEnabled)
            .put(KEY_SHOW_WELCOME_BANNER, settings.showWelcomeBanner)
            .put(KEY_WELCOME_MESSAGE, settings.welcomeMessage)
            .toString()
    }

    private fun decode(json: String): AppSettings {
        val objectValue = JSONObject(json)
        val schemaVersion = objectValue.getInt(JSON_SCHEMA_VERSION)
        require(schemaVersion in MIN_SCHEMA_VERSION..SCHEMA_VERSION) {
            "Unsupported settings backup version."
        }
        val hiddenFoldersArray = objectValue.getJSONArray(KEY_HIDDEN_FOLDERS)
        val hiddenFolders = buildSet {
            for (index in 0 until hiddenFoldersArray.length()) {
                add(hiddenFoldersArray.getString(index))
            }
        }
        val directoryUri = objectValue.opt(KEY_TRIMMER_OUTPUT_DIRECTORY_URI)
            .takeUnless { it == null || it == JSONObject.NULL }
            ?.toString()

        return AppSettings(
            crossfadeDurationMs = objectValue.getInt(KEY_CROSSFADE_DURATION_MS),
            playbackSpeed = objectValue.getDouble(KEY_PLAYBACK_SPEED).toFloat()
                .coerceIn(MIN_PLAYBACK_SPEED, MAX_PLAYBACK_SPEED),
            skipSilenceEnabled = objectValue.getBoolean(KEY_SKIP_SILENCE_ENABLED),
            loudnessEnhancerEnabled = objectValue.getBoolean(KEY_LOUDNESS_ENHANCER_ENABLED),
            softFadeInEnabled = objectValue.getBoolean(KEY_SOFT_FADE_IN_ENABLED),
            resumePlaybackOnStartup = objectValue.getBoolean(KEY_RESUME_PLAYBACK_ON_STARTUP),
            rememberQueue = objectValue.getBoolean(KEY_REMEMBER_QUEUE),
            rememberFolderPositions = objectValue.getBoolean(KEY_REMEMBER_FOLDER_POSITIONS),
            rememberPlaylistPositions = objectValue.getBoolean(KEY_REMEMBER_PLAYLIST_POSITIONS),
            minimumTrackDurationMs = objectValue.getLong(KEY_MINIMUM_TRACK_DURATION_MS),
            minimumTrackSizeBytes = objectValue.getLong(KEY_MINIMUM_TRACK_SIZE_BYTES),
            hiddenFolders = hiddenFolders,
            showHiddenFolders = objectValue.getBoolean(KEY_SHOW_HIDDEN_FOLDERS),
            cleanBracketTagsForSorting = objectValue.getBoolean(KEY_CLEAN_BRACKET_TAGS_FOR_SORTING),
            librarySortOrder = objectValue.getString(KEY_LIBRARY_SORT_ORDER),
            sortAscending = objectValue.getBoolean(KEY_SORT_ASCENDING),
            groupArtistsAsSingers = objectValue.getBoolean(KEY_GROUP_ARTISTS_AS_SINGERS),
            includeUnknownArtists = objectValue.getBoolean(KEY_INCLUDE_UNKNOWN_ARTISTS),
            localJsonPlaylistsEnabled = objectValue.getBoolean(KEY_LOCAL_JSON_PLAYLISTS_ENABLED),
            trimmerOutputDirectoryUri = directoryUri,
            trimmerOutputFormat = objectValue.getString(KEY_TRIMMER_OUTPUT_FORMAT),
            trimmerFadeInMs = objectValue.getLong(KEY_TRIMMER_FADE_IN_MS),
            trimmerFadeOutMs = objectValue.getLong(KEY_TRIMMER_FADE_OUT_MS),
            rememberTrimmerSelection = objectValue.getBoolean(KEY_REMEMBER_TRIMMER_SELECTION),
            lastTrimStartMs = objectValue.getLong(KEY_LAST_TRIM_START_MS),
            lastTrimEndMs = objectValue.getLong(KEY_LAST_TRIM_END_MS),
            gesturesEnabled = objectValue.getBoolean(KEY_GESTURES_ENABLED),
            swipeToSeekEnabled = objectValue.getBoolean(KEY_SWIPE_TO_SEEK_ENABLED),
            swipeSeekSeconds = objectValue.getInt(KEY_SWIPE_SEEK_SECONDS),
            doubleTapSeekSeconds = objectValue.getInt(KEY_DOUBLE_TAP_SEEK_SECONDS),
            volumeSwipeEnabled = objectValue.getBoolean(KEY_VOLUME_SWIPE_ENABLED),
            shakeToChangeTrack = objectValue.getBoolean(KEY_SHAKE_TO_CHANGE_TRACK),
            carModeEnabled = objectValue.getBoolean(KEY_CAR_MODE_ENABLED),
            carModeAutoPlay = objectValue.getBoolean(KEY_CAR_MODE_AUTO_PLAY),
            pauseOnCarDisconnect = objectValue.getBoolean(KEY_PAUSE_ON_CAR_DISCONNECT),
            autoResumeOnAudioConnect = if (schemaVersion >= 2) {
                objectValue.getBoolean(KEY_AUTO_RESUME_ON_AUDIO_CONNECT)
            } else {
                false
            },
            amoledBlackEnabled = objectValue.getBoolean(KEY_AMOLED_BLACK_ENABLED),
            showWelcomeBanner = objectValue.optBoolean(KEY_SHOW_WELCOME_BANNER, true),
            welcomeMessage = objectValue.optString(KEY_WELCOME_MESSAGE, DEFAULT_WELCOME_MESSAGE),
        ).also(::validate)
    }

    private fun validate(settings: AppSettings) {
        require(settings.crossfadeDurationMs in 0..5_000)
        require(
            settings.playbackSpeed.isFinite() &&
                settings.playbackSpeed in MIN_PLAYBACK_SPEED..MAX_PLAYBACK_SPEED,
        )
        require(settings.minimumTrackDurationMs >= 0L)
        require(settings.minimumTrackSizeBytes >= 0L)
        require(settings.hiddenFolders.none(String::isBlank))
        require(settings.librarySortOrder in LIBRARY_SORT_ORDERS)
        require(settings.trimmerOutputFormat in TRIM_FORMATS)
        require(settings.trimmerFadeInMs >= 0L && settings.trimmerFadeOutMs >= 0L)
        require(settings.lastTrimStartMs >= 0L && settings.lastTrimEndMs >= settings.lastTrimStartMs)
        require(settings.swipeSeekSeconds in 1..60)
        require(settings.doubleTapSeekSeconds in 1..60)
    }

    private companion object {
        const val TAG = "AppSettingsStore"
        const val PREFERENCES_NAME = "app_settings"
        const val KEY_SETTINGS_JSON = "settings_json"
        const val JSON_SCHEMA_VERSION = "schemaVersion"

        const val KEY_CROSSFADE_DURATION_MS = "crossfadeDurationMs"
        const val KEY_PLAYBACK_SPEED = "playbackSpeed"
        const val KEY_SKIP_SILENCE_ENABLED = "skipSilenceEnabled"
        const val KEY_LOUDNESS_ENHANCER_ENABLED = "loudnessEnhancerEnabled"
        const val KEY_SOFT_FADE_IN_ENABLED = "softFadeInEnabled"
        const val KEY_RESUME_PLAYBACK_ON_STARTUP = "resumePlaybackOnStartup"
        const val KEY_REMEMBER_QUEUE = "rememberQueue"
        const val KEY_REMEMBER_FOLDER_POSITIONS = "rememberFolderPositions"
        const val KEY_REMEMBER_PLAYLIST_POSITIONS = "rememberPlaylistPositions"
        const val KEY_MINIMUM_TRACK_DURATION_MS = "minimumTrackDurationMs"
        const val KEY_MINIMUM_TRACK_SIZE_BYTES = "minimumTrackSizeBytes"
        const val KEY_HIDDEN_FOLDERS = "hiddenFolders"
        const val KEY_SHOW_HIDDEN_FOLDERS = "showHiddenFolders"
        const val KEY_CLEAN_BRACKET_TAGS_FOR_SORTING = "cleanBracketTagsForSorting"
        const val KEY_LIBRARY_SORT_ORDER = "librarySortOrder"
        const val KEY_SORT_ASCENDING = "sortAscending"
        const val KEY_GROUP_ARTISTS_AS_SINGERS = "groupArtistsAsSingers"
        const val KEY_INCLUDE_UNKNOWN_ARTISTS = "includeUnknownArtists"
        const val KEY_LOCAL_JSON_PLAYLISTS_ENABLED = "localJsonPlaylistsEnabled"
        const val KEY_TRIMMER_OUTPUT_DIRECTORY_URI = "trimmerOutputDirectoryUri"
        const val KEY_TRIMMER_OUTPUT_FORMAT = "trimmerOutputFormat"
        const val KEY_TRIMMER_FADE_IN_MS = "trimmerFadeInMs"
        const val KEY_TRIMMER_FADE_OUT_MS = "trimmerFadeOutMs"
        const val KEY_REMEMBER_TRIMMER_SELECTION = "rememberTrimmerSelection"
        const val KEY_LAST_TRIM_START_MS = "lastTrimStartMs"
        const val KEY_LAST_TRIM_END_MS = "lastTrimEndMs"
        const val KEY_GESTURES_ENABLED = "gesturesEnabled"
        const val KEY_SWIPE_TO_SEEK_ENABLED = "swipeToSeekEnabled"
        const val KEY_SWIPE_SEEK_SECONDS = "swipeSeekSeconds"
        const val KEY_DOUBLE_TAP_SEEK_SECONDS = "doubleTapSeekSeconds"
        const val KEY_VOLUME_SWIPE_ENABLED = "volumeSwipeEnabled"
        const val KEY_SHAKE_TO_CHANGE_TRACK = "shakeToChangeTrack"
        const val KEY_CAR_MODE_ENABLED = "carModeEnabled"
        const val KEY_CAR_MODE_AUTO_PLAY = "carModeAutoPlay"
        const val KEY_PAUSE_ON_CAR_DISCONNECT = "pauseOnCarDisconnect"
        const val KEY_AUTO_RESUME_ON_AUDIO_CONNECT = "autoResumeOnAudioConnect"
        const val KEY_AMOLED_BLACK_ENABLED = "amoledBlackEnabled"
        const val KEY_SHOW_WELCOME_BANNER = "showWelcomeBanner"
        const val KEY_WELCOME_MESSAGE = "welcomeMessage"

        const val MIN_SCHEMA_VERSION = 1
        const val SCHEMA_VERSION = 2
        const val MIN_PLAYBACK_SPEED = 1f
        const val MAX_PLAYBACK_SPEED = 2f
        val LIBRARY_SORT_ORDERS = setOf("title", "artist", "album", "dateAdded", "duration")
        val TRIM_FORMATS = setOf("m4a_aac", "mp3")
    }
}
