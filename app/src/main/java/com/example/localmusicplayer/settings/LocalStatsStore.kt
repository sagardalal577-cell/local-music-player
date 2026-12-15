package com.example.localmusicplayer.settings

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

data class LocalTrackStats(
    val songId: String,
    val isFavorite: Boolean,
    val playCount: Long,
    val lastPlayedAtMs: Long?,
)

data class LocalStatsSnapshot(
    val favoriteSongIds: Set<String> = emptySet(),
    val playCounts: Map<String, Long> = emptyMap(),
    val lastPlayedAtMs: Map<String, Long> = emptyMap(),
)

class LocalStatsStore(context: Context) {
    private val preferences: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    private val mutableStats = MutableStateFlow(loadSnapshot())
    val stats: StateFlow<LocalStatsSnapshot> = mutableStats.asStateFlow()

    @Synchronized
    fun setFavorite(songId: String, isFavorite: Boolean): Boolean {
        require(songId.isNotBlank()) { "Song ID must not be blank." }
        val snapshot = mutableStats.value
        val favorites = snapshot.favoriteSongIds.toMutableSet()
        if (isFavorite) favorites += songId else favorites -= songId
        return replace(snapshot.copy(favoriteSongIds = favorites))
    }

    @Synchronized
    fun recordPlay(songId: String, playedAtMs: Long = System.currentTimeMillis()): Boolean {
        require(songId.isNotBlank()) { "Song ID must not be blank." }
        require(playedAtMs >= 0L) { "Play timestamp cannot be negative." }
        val snapshot = mutableStats.value
        val playCounts = snapshot.playCounts.toMutableMap()
        playCounts[songId] = (playCounts[songId] ?: 0L) + 1L
        val recent = snapshot.lastPlayedAtMs.toMutableMap()
        recent[songId] = playedAtMs
        return replace(snapshot.copy(playCounts = playCounts, lastPlayedAtMs = recent))
    }

    fun isFavorite(songId: String): Boolean =
        songId in mutableStats.value.favoriteSongIds

    fun mostPlayed(limit: Int = DEFAULT_LIST_LIMIT): List<LocalTrackStats> {
        require(limit >= 0) { "Limit cannot be negative." }
        val snapshot = mutableStats.value
        return snapshot.playCounts.entries
            .sortedWith(
                compareByDescending<Map.Entry<String, Long>> { it.value }
                    .thenByDescending { snapshot.lastPlayedAtMs[it.key] ?: 0L },
            )
            .take(limit)
            .map { (songId, count) ->
                LocalTrackStats(
                    songId = songId,
                    isFavorite = songId in snapshot.favoriteSongIds,
                    playCount = count,
                    lastPlayedAtMs = snapshot.lastPlayedAtMs[songId],
                )
            }
    }

    fun recentlyPlayed(limit: Int = DEFAULT_LIST_LIMIT): List<LocalTrackStats> {
        require(limit >= 0) { "Limit cannot be negative." }
        val snapshot = mutableStats.value
        return snapshot.lastPlayedAtMs.entries
            .sortedByDescending { it.value }
            .take(limit)
            .map { (songId, playedAtMs) ->
                LocalTrackStats(
                    songId = songId,
                    isFavorite = songId in snapshot.favoriteSongIds,
                    playCount = snapshot.playCounts[songId] ?: 0L,
                    lastPlayedAtMs = playedAtMs,
                )
            }
    }

    fun favorites(): List<String> =
        mutableStats.value.favoriteSongIds.sorted()

    fun exportJson(settings: AppSettings): String =
        encode(mutableStats.value, settings.showWelcomeBanner, settings.welcomeMessage)

    @Synchronized
    fun importJson(
        json: String,
        restoreWelcomeSettings: (Boolean, String) -> Boolean,
    ): Boolean {
        val backup = decode(json)
        if (!replace(backup.snapshot)) return false
        return restoreWelcomeSettings(backup.showWelcomeBanner, backup.welcomeMessage)
    }

    @Synchronized
    fun clear(): Boolean =
        replace(LocalStatsSnapshot())

    @Synchronized
    private fun replace(snapshot: LocalStatsSnapshot): Boolean {
        validate(snapshot)
        val safeSnapshot = snapshot.copy(
            favoriteSongIds = snapshot.favoriteSongIds.toSet(),
            playCounts = snapshot.playCounts.toMap(),
            lastPlayedAtMs = snapshot.lastPlayedAtMs.toMap(),
        )
        if (!preferences.edit().putString(KEY_STATS_JSON, encode(safeSnapshot)).commit()) {
            return false
        }
        mutableStats.value = safeSnapshot
        return true
    }

    private fun loadSnapshot(): LocalStatsSnapshot {
        return try {
            val json = preferences.getString(KEY_STATS_JSON, null) ?: return LocalStatsSnapshot()
            decode(json).snapshot
        } catch (exception: Exception) {
            Log.w(TAG, "Discarding invalid saved local statistics.", exception)
            preferences.edit().remove(KEY_STATS_JSON).apply()
            LocalStatsSnapshot()
        }
    }

    private fun encode(
        snapshot: LocalStatsSnapshot,
        showWelcomeBanner: Boolean = true,
        welcomeMessage: String = DEFAULT_WELCOME_MESSAGE,
    ): String {
        validate(snapshot)
        val favorites = JSONArray()
        snapshot.favoriteSongIds.sorted().forEach(favorites::put)
        val counts = JSONObject()
        snapshot.playCounts.toSortedMap().forEach { (songId, count) -> counts.put(songId, count) }
        val recent = JSONObject()
        snapshot.lastPlayedAtMs.toSortedMap().forEach { (songId, timestamp) ->
            recent.put(songId, timestamp)
        }
        return JSONObject()
            .put(JSON_SCHEMA_VERSION, SCHEMA_VERSION)
            .put(JSON_FAVORITES, favorites)
            .put(JSON_PLAY_COUNTS, counts)
            .put(JSON_RECENT_TIMESTAMPS, recent)
            .put(JSON_SHOW_WELCOME_BANNER, showWelcomeBanner)
            .put(JSON_WELCOME_MESSAGE, welcomeMessage)
            .toString()
    }

    private fun decode(json: String): LocalStatsBackup {
        val objectValue = JSONObject(json)
        require(objectValue.getInt(JSON_SCHEMA_VERSION) == SCHEMA_VERSION) {
            "Unsupported local statistics backup version."
        }
        val favoritesJson = objectValue.getJSONArray(JSON_FAVORITES)
        val favorites = buildSet {
            for (index in 0 until favoritesJson.length()) {
                add(favoritesJson.getString(index))
            }
        }
        val countsJson = objectValue.getJSONObject(JSON_PLAY_COUNTS)
        val counts = countsJson.keys().asSequence().associateWith(countsJson::getLong)
        val recentJson = objectValue.getJSONObject(JSON_RECENT_TIMESTAMPS)
        val recent = recentJson.keys().asSequence().associateWith(recentJson::getLong)
        val snapshot = LocalStatsSnapshot(favorites, counts, recent).also(::validate)
        return LocalStatsBackup(
            snapshot = snapshot,
            showWelcomeBanner = objectValue.optBoolean(JSON_SHOW_WELCOME_BANNER, true),
            welcomeMessage = objectValue.optString(JSON_WELCOME_MESSAGE, DEFAULT_WELCOME_MESSAGE),
        )
    }

    private fun validate(snapshot: LocalStatsSnapshot) {
        require(snapshot.favoriteSongIds.none(String::isBlank))
        require(snapshot.playCounts.all { (songId, count) -> songId.isNotBlank() && count >= 0L })
        require(snapshot.lastPlayedAtMs.all { (songId, timestamp) ->
            songId.isNotBlank() && timestamp >= 0L
        })
    }

    private companion object {
        const val TAG = "LocalStatsStore"
        const val PREFERENCES_NAME = "local_track_stats"
        const val KEY_STATS_JSON = "stats_json"
        const val JSON_SCHEMA_VERSION = "schemaVersion"
        const val JSON_FAVORITES = "favorites"
        const val JSON_PLAY_COUNTS = "playCounts"
        const val JSON_RECENT_TIMESTAMPS = "lastPlayedAtMs"
        const val JSON_SHOW_WELCOME_BANNER = "showWelcomeBanner"
        const val JSON_WELCOME_MESSAGE = "welcomeMessage"
        const val SCHEMA_VERSION = 1
        const val DEFAULT_LIST_LIMIT = 50
    }

    private data class LocalStatsBackup(
        val snapshot: LocalStatsSnapshot,
        val showWelcomeBanner: Boolean,
        val welcomeMessage: String,
    )
}
