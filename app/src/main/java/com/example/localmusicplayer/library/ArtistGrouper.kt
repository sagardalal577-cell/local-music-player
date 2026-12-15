package com.example.localmusicplayer.library

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import org.json.JSONObject
import java.util.Locale

class ArtistGrouper(context: Context) {
    private val preferences: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun normalizeSinger(name: String?): String {
        val normalized = cleanSingerName(name.orEmpty())
        if (normalized.isEmpty()) return ""
        return resolveAlias(normalized, loadMerges())
    }

    fun singerForTrack(id3Artist: String?, filename: String): String {
        val source = id3Artist?.takeIf(String::isNotBlank)
            ?: singerFromFilename(filename)
        return normalizeSinger(source)
    }

    fun groupingKey(name: String?): String =
        normalizeSinger(name).lowercase(Locale.ROOT)

    @Synchronized
    fun mergeSinger(alias: String, canonicalSinger: String): Boolean {
        val aliasName = cleanSingerName(alias)
        val aliasKey = key(aliasName)
        val canonicalName = resolveAlias(cleanSingerName(canonicalSinger), loadMerges())
        require(aliasKey.isNotEmpty() && canonicalName.isNotEmpty()) {
            "Singer names must not be blank."
        }
        if (aliasKey == key(canonicalName)) return true

        val merges = loadMerges().toMutableMap()
        var target = canonicalName
        val visited = mutableSetOf<String>()
        while (true) {
            val targetKey = key(target)
            require(targetKey != aliasKey) { "Singer merge would create a cycle." }
            require(visited.add(targetKey)) { "Existing singer merges contain a cycle." }
            target = merges[targetKey] ?: break
        }
        merges[aliasKey] = canonicalName
        return preferences.edit().putString(KEY_MERGES, encodeMerges(merges)).commit()
    }

    @Synchronized
    fun removeSingerMerge(alias: String): Boolean {
        val aliasKey = key(cleanSingerName(alias))
        if (aliasKey.isEmpty()) return false
        val merges = loadMerges().toMutableMap()
        if (merges.remove(aliasKey) == null) return true
        return preferences.edit().putString(KEY_MERGES, encodeMerges(merges)).commit()
    }

    @Synchronized
    fun manualSingerMerges(): Map<String, String> =
        loadMerges().toMap()

    private fun resolveAlias(name: String, merges: Map<String, String>): String {
        var current = name
        val visited = mutableSetOf<String>()
        while (true) {
            val currentKey = key(current)
            check(visited.add(currentKey)) { "Singer merge data contains a cycle." }
            current = merges[currentKey] ?: return current
        }
    }

    private fun loadMerges(): Map<String, String> {
        val json = preferences.getString(KEY_MERGES, null) ?: return emptyMap()
        return try {
            val objectValue = JSONObject(json)
            val merges = objectValue.keys().asSequence().associateWith { aliasKey ->
                objectValue.getString(aliasKey)
            }
            require(merges.all { (alias, canonical) ->
                alias.isNotBlank() && cleanSingerName(canonical).isNotBlank()
            })
            merges.keys.forEach { resolveAlias(it, merges) }
            merges
        } catch (exception: Exception) {
            Log.w(TAG, "Discarding invalid saved singer merges.", exception)
            preferences.edit().remove(KEY_MERGES).apply()
            emptyMap()
        }
    }

    private fun encodeMerges(merges: Map<String, String>): String {
        val json = JSONObject()
        merges.forEach { (alias, canonical) -> json.put(alias, canonical) }
        return json.toString()
    }

    private fun singerFromFilename(filename: String): String {
        val nameWithoutExtension = filename.substringBeforeLast('.', filename).trim()
        return nameWithoutExtension.split(FILENAME_ARTIST_SEPARATOR, limit = 2)
            .firstOrNull()
            .orEmpty()
            .trim()
    }

    private fun cleanSingerName(name: String): String {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return ""

        val featureIndex = FEATURE_SEPARATOR.find(trimmed)?.range?.first ?: trimmed.length
        val collaborationIndex = COLLABORATION_SEPARATOR.find(trimmed)?.range?.first ?: trimmed.length
        return trimmed.substring(0, minOf(featureIndex, collaborationIndex))
            .replace(WHITESPACE, " ")
            .trim()
    }

    private fun key(name: String): String =
        name.trim().replace(WHITESPACE, " ").lowercase(Locale.ROOT)

    private companion object {
        const val TAG = "ArtistGrouper"
        const val PREFERENCES_NAME = "artist_singer_merges"
        const val KEY_MERGES = "manual_merges"
        val FEATURE_SEPARATOR = Regex("""\b(?:feat(?:uring)?|ft)\.?\s+""", RegexOption.IGNORE_CASE)
        val COLLABORATION_SEPARATOR = Regex("""\s+(?:&|x)\s+""", RegexOption.IGNORE_CASE)
        val WHITESPACE = Regex("""\s+""")
        val FILENAME_ARTIST_SEPARATOR = Regex("""\s+-\s+""")
    }
}
