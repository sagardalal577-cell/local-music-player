package com.example.localmusicplayer.playback

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64

data class FastPlaybackState(
    val activeTrackUri: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val positionMs: Long = 0L,
    val queueUris: List<String> = emptyList(),
    val wasPlaying: Boolean = false,
    val routeResumePending: Boolean = false,
    val autoResumeRequestPending: Boolean = false,
    val resumeGroupId: String? = null,
)

data class PlaybackSnapshot(
    val activeSongId: String? = null,
    val positionMs: Long = 0L,
    val queueIds: List<String> = emptyList(),
    val shuffleEnabled: Boolean = false,
    val repeatMode: Int = 0,
    val resumePositionsMs: Map<String, Long> = emptyMap(),
    val fastPlaybackState: FastPlaybackState = FastPlaybackState(),
)

class PlaybackStateStore(context: Context) {
    private val preferences: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun load(): PlaybackSnapshot {
        val resumePositions = preferences.getString(KEY_RESUME_GROUPS, null)
            ?.let(::decodeIds)
            .orEmpty()
            .mapNotNull { groupId ->
                val position = preferences.getLong(resumePositionKey(groupId), -1L)
                if (position >= 0L) groupId to position else null
            }
            .toMap()

        return PlaybackSnapshot(
            activeSongId = preferences.getString(KEY_ACTIVE_SONG_ID, null),
            positionMs = preferences.getLong(KEY_POSITION_MS, 0L).coerceAtLeast(0L),
            queueIds = preferences.getString(KEY_QUEUE_IDS, null)?.let(::decodeIds).orEmpty(),
            shuffleEnabled = preferences.getBoolean(KEY_SHUFFLE_ENABLED, false),
            repeatMode = preferences.getInt(KEY_REPEAT_MODE, 0),
            resumePositionsMs = resumePositions,
            fastPlaybackState = loadFastPlaybackState(),
        )
    }

    @Synchronized
    fun loadFastPlaybackState(): FastPlaybackState =
        FastPlaybackState(
            activeTrackUri = preferences.getString(KEY_FAST_TRACK_URI, null),
            title = preferences.getString(KEY_FAST_TITLE, null),
            artist = preferences.getString(KEY_FAST_ARTIST, null),
            positionMs = preferences.getLong(KEY_FAST_POSITION_MS, 0L).coerceAtLeast(0L),
            queueUris = preferences.getString(KEY_FAST_QUEUE_URIS, null)
                ?.let(::decodeIds)
                .orEmpty(),
            wasPlaying = preferences.getBoolean(KEY_FAST_WAS_PLAYING, false),
            routeResumePending = preferences.getBoolean(KEY_ROUTE_RESUME_PENDING, false),
            autoResumeRequestPending = preferences.getBoolean(KEY_AUTO_RESUME_REQUEST_PENDING, false),
            resumeGroupId = preferences.getString(KEY_FAST_RESUME_GROUP_ID, null),
        )

    @Synchronized
    fun save(snapshot: PlaybackSnapshot): Boolean {
        val previousGroups = preferences.getString(KEY_RESUME_GROUPS, null)
            ?.let(::decodeIds)
            .orEmpty()
        val validPositions = snapshot.resumePositionsMs
            .filterKeys(String::isNotBlank)
            .mapValues { (_, position) -> position.coerceAtLeast(0L) }

        val editor = preferences.edit()
            .putString(KEY_ACTIVE_SONG_ID, snapshot.activeSongId)
            .putLong(KEY_POSITION_MS, snapshot.positionMs.coerceAtLeast(0L))
            .putString(KEY_QUEUE_IDS, encodeIds(snapshot.queueIds))
            .putBoolean(KEY_SHUFFLE_ENABLED, snapshot.shuffleEnabled)
            .putInt(KEY_REPEAT_MODE, snapshot.repeatMode)
            .putString(KEY_RESUME_GROUPS, encodeIds(validPositions.keys.toList()))
            .putString(KEY_FAST_TRACK_URI, snapshot.fastPlaybackState.activeTrackUri)
            .putString(KEY_FAST_TITLE, snapshot.fastPlaybackState.title)
            .putString(KEY_FAST_ARTIST, snapshot.fastPlaybackState.artist)
            .putLong(KEY_FAST_POSITION_MS, snapshot.fastPlaybackState.positionMs.coerceAtLeast(0L))
            .putString(KEY_FAST_QUEUE_URIS, encodeIds(snapshot.fastPlaybackState.queueUris))
            .putBoolean(KEY_FAST_WAS_PLAYING, snapshot.fastPlaybackState.wasPlaying)
            .putBoolean(KEY_ROUTE_RESUME_PENDING, snapshot.fastPlaybackState.routeResumePending)
            .putBoolean(
                KEY_AUTO_RESUME_REQUEST_PENDING,
                snapshot.fastPlaybackState.autoResumeRequestPending,
            )
            .putString(KEY_FAST_RESUME_GROUP_ID, snapshot.fastPlaybackState.resumeGroupId)

        previousGroups.forEach { groupId ->
            if (groupId !in validPositions) {
                editor.remove(resumePositionKey(groupId))
            }
        }
        validPositions.forEach { (groupId, position) ->
            editor.putLong(resumePositionKey(groupId), position)
        }
        return editor.commit()
    }

    @Synchronized
    fun saveCurrentPlaybackState(snapshot: PlaybackSnapshot): Boolean {
        val fastState = snapshot.fastPlaybackState
        val routeResumePending = preferences.getBoolean(KEY_ROUTE_RESUME_PENDING, false)
        val autoResumeRequestPending =
            preferences.getBoolean(KEY_AUTO_RESUME_REQUEST_PENDING, false)
        val groupId = fastState.resumeGroupId?.takeIf(String::isNotBlank)
        val groups = preferences.getString(KEY_RESUME_GROUPS, null)
            ?.let(::decodeIds)
            .orEmpty()
            .toMutableSet()
        if (groupId != null) groups.add(groupId)

        val editor = preferences.edit()
            .putString(KEY_ACTIVE_SONG_ID, snapshot.activeSongId)
            .putLong(KEY_POSITION_MS, snapshot.positionMs.coerceAtLeast(0L))
            .putString(KEY_QUEUE_IDS, encodeIds(snapshot.queueIds))
            .putBoolean(KEY_SHUFFLE_ENABLED, snapshot.shuffleEnabled)
            .putInt(KEY_REPEAT_MODE, snapshot.repeatMode)
            .putString(KEY_RESUME_GROUPS, encodeIds(groups.toList()))
            .putString(KEY_FAST_TRACK_URI, fastState.activeTrackUri)
            .putString(KEY_FAST_TITLE, fastState.title)
            .putString(KEY_FAST_ARTIST, fastState.artist)
            .putLong(KEY_FAST_POSITION_MS, fastState.positionMs.coerceAtLeast(0L))
            .putString(KEY_FAST_QUEUE_URIS, encodeIds(fastState.queueUris))
            .putBoolean(KEY_FAST_WAS_PLAYING, fastState.wasPlaying)
            .putBoolean(KEY_ROUTE_RESUME_PENDING, routeResumePending)
            .putBoolean(KEY_AUTO_RESUME_REQUEST_PENDING, autoResumeRequestPending)
            .putString(KEY_FAST_RESUME_GROUP_ID, fastState.resumeGroupId)
        if (groupId != null) {
            editor.putLong(resumePositionKey(groupId), snapshot.positionMs.coerceAtLeast(0L))
        }
        return editor.commit()
    }

    @Synchronized
    fun setRouteResumePending(pending: Boolean): Boolean =
        preferences.edit().putBoolean(KEY_ROUTE_RESUME_PENDING, pending).commit()

    @Synchronized
    fun requestAutoResume(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (preferences.getBoolean(KEY_AUTO_RESUME_REQUEST_PENDING, false)) return false
        val lastRequestMs = preferences.getLong(KEY_LAST_AUTO_RESUME_REQUEST_MS, 0L)
        if (nowMs >= lastRequestMs && nowMs - lastRequestMs < AUTO_RESUME_DEBOUNCE_MS) {
            return false
        }
        return preferences.edit()
            .putBoolean(KEY_AUTO_RESUME_REQUEST_PENDING, true)
            .putLong(KEY_LAST_AUTO_RESUME_REQUEST_MS, nowMs)
            .commit()
    }

    @Synchronized
    fun consumeAutoResumeRequest(): Boolean {
        if (!preferences.getBoolean(KEY_AUTO_RESUME_REQUEST_PENDING, false)) return false
        return preferences.edit()
            .putBoolean(KEY_AUTO_RESUME_REQUEST_PENDING, false)
            .commit()
    }

    @Synchronized
    fun cancelAutoResumeRequest(): Boolean =
        preferences.edit()
            .putBoolean(KEY_AUTO_RESUME_REQUEST_PENDING, false)
            .remove(KEY_LAST_AUTO_RESUME_REQUEST_MS)
            .commit()

    @Synchronized
    fun saveResumePosition(groupId: String, positionMs: Long): Boolean {
        if (groupId.isBlank()) return false

        val snapshot = load()
        val positions = snapshot.resumePositionsMs.toMutableMap()
        positions[groupId] = positionMs.coerceAtLeast(0L)
        return save(snapshot.copy(resumePositionsMs = positions))
    }

    fun loadResumePosition(groupId: String): Long? =
        load().resumePositionsMs[groupId]

    @Synchronized
    fun setCrossfadeDurationMs(durationMs: Int): Boolean {
        require(durationMs in MIN_CROSSFADE_MS..MAX_CROSSFADE_MS) {
            "Crossfade duration must be between 0 and 5000 milliseconds."
        }
        return preferences.edit().putInt(KEY_CROSSFADE_DURATION_MS, durationMs).commit()
    }

    fun getCrossfadeDurationMs(): Int =
        preferences.getInt(KEY_CROSSFADE_DURATION_MS, 0)
            .coerceIn(MIN_CROSSFADE_MS, MAX_CROSSFADE_MS)

    private fun resumePositionKey(groupId: String): String =
        "$KEY_RESUME_POSITION_PREFIX${encodeId(groupId)}"

    private fun encodeIds(ids: List<String>): String =
        ids.joinToString(ID_SEPARATOR) { encodeId(it) }

    private fun decodeIds(encoded: String): List<String> =
        encoded.split(ID_SEPARATOR)
            .filter(String::isNotEmpty)
            .mapNotNull { token ->
                runCatching {
                    String(
                        Base64.decode(token, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING),
                        Charsets.UTF_8,
                    )
                }
                    .getOrNull()
            }

    private fun encodeId(id: String): String =
        Base64.encodeToString(
            id.toByteArray(Charsets.UTF_8),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
        )

    private companion object {
        const val PREFERENCES_NAME = "playback_state"
        const val KEY_ACTIVE_SONG_ID = "active_song_id"
        const val KEY_POSITION_MS = "position_ms"
        const val KEY_QUEUE_IDS = "queue_ids"
        const val KEY_SHUFFLE_ENABLED = "shuffle_enabled"
        const val KEY_REPEAT_MODE = "repeat_mode"
        const val KEY_RESUME_GROUPS = "resume_groups"
        const val KEY_RESUME_POSITION_PREFIX = "resume_position."
        const val KEY_FAST_TRACK_URI = "fast_track_uri"
        const val KEY_FAST_TITLE = "fast_title"
        const val KEY_FAST_ARTIST = "fast_artist"
        const val KEY_FAST_POSITION_MS = "fast_position_ms"
        const val KEY_FAST_QUEUE_URIS = "fast_queue_uris"
        const val KEY_FAST_WAS_PLAYING = "fast_was_playing"
        const val KEY_ROUTE_RESUME_PENDING = "route_resume_pending"
        const val KEY_AUTO_RESUME_REQUEST_PENDING = "auto_resume_request_pending"
        const val KEY_LAST_AUTO_RESUME_REQUEST_MS = "last_auto_resume_request_ms"
        const val KEY_FAST_RESUME_GROUP_ID = "fast_resume_group_id"
        const val KEY_CROSSFADE_DURATION_MS = "crossfade_duration_ms"
        const val ID_SEPARATOR = ","
        const val MIN_CROSSFADE_MS = 0
        const val MAX_CROSSFADE_MS = 5_000
        const val AUTO_RESUME_DEBOUNCE_MS = 5_000L
    }
}
