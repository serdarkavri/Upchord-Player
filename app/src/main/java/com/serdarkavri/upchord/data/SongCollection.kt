package com.serdarkavri.upchord.data

import android.content.Context
import android.content.SharedPreferences
import com.serdarkavri.upchord.data.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * A list of songs and videos the listener keeps by hand, with the newest first:
 * the machinery behind the Library's Saved and Favorites folders.
 *
 * Nothing is downloaded. A record is only what is needed to draw the row and
 * play the track again, so an entry costs a few hundred bytes. In memory it is a
 * [StateFlow]; on disk it is one JSON document, written off the main thread.
 */
open class SongCollection(
    private val prefName: String,
    private val prefKey: String,
) {
    private lateinit var prefs: SharedPreferences
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()

    private val _songs = MutableStateFlow<List<Song>>(emptyList())
    val songs: StateFlow<List<Song>> = _songs.asStateFlow()

    private val _ids = MutableStateFlow<Set<String>>(emptySet())

    /** The [Song.videoId]s in the list, for a heart or bookmark to be drawn without a scan. */
    val ids: StateFlow<Set<String>> = _ids.asStateFlow()

    fun init(context: Context) {
        if (this::prefs.isInitialized) return
        prefs = context.applicationContext.getSharedPreferences(prefName, Context.MODE_PRIVATE)
        publish(read(prefs.getString(prefKey, null)))
    }

    operator fun contains(videoId: String): Boolean = videoId in _ids.value

    /** Adds [song] when it is not in the list yet, removes it when it is. Returns whether it is in the list now. */
    fun toggle(song: Song): Boolean = synchronized(lock) {
        val current = _songs.value
        val added = current.none { it.videoId == song.videoId }
        publish(if (added) listOf(song) + current else current.filterNot { it.videoId == song.videoId })
        persist()
        added
    }

    fun remove(videoId: String) = synchronized(lock) {
        publish(_songs.value.filterNot { it.videoId == videoId })
        persist()
    }

    private fun publish(songs: List<Song>) {
        _songs.value = songs
        _ids.value = songs.mapTo(HashSet()) { it.videoId }
    }

    private fun persist() {
        if (!this::prefs.isInitialized) return
        val json = write(_songs.value)
        io.launch { prefs.edit().putString(prefKey, json).apply() }
    }

    internal fun write(songs: List<Song>): String {
        val array = JSONArray()
        for (song in songs) {
            array.put(
                JSONObject()
                    .put("id", song.videoId)
                    .put("title", song.title)
                    .put("artist", song.artist)
                    .put("thumb", song.thumbnailUrl ?: JSONObject.NULL)
                    .put("duration", song.durationText ?: JSONObject.NULL)
                    .put("artistId", song.artistId ?: JSONObject.NULL)
                    .put("albumId", song.albumId ?: JSONObject.NULL)
                    .put("albumName", song.albumName ?: JSONObject.NULL)
                    // A file on the device is played from where it is, so the
                    // place is kept; a catalogue track is found again by its id.
                    .put("localUri", song.localUri ?: JSONObject.NULL)
                    .put("localPath", song.localPath ?: JSONObject.NULL)
                    .put("video", song.isVideo),
            )
        }
        return array.toString()
    }

    internal fun read(json: String?): List<Song> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(json)
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val id = item.optString("id").ifEmpty { return@mapNotNull null }
                Song(
                    videoId = id,
                    title = item.optString("title"),
                    artist = item.optString("artist"),
                    thumbnailUrl = item.optStringOrNull("thumb"),
                    durationText = item.optStringOrNull("duration"),
                    artistId = item.optStringOrNull("artistId"),
                    albumId = item.optStringOrNull("albumId"),
                    albumName = item.optStringOrNull("albumName"),
                    isVideo = item.optBoolean("video", false),
                    localUri = item.optStringOrNull("localUri"),
                    localPath = item.optStringOrNull("localPath"),
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun JSONObject.optStringOrNull(name: String): String? =
        if (isNull(name)) null else optString(name).ifEmpty { null }
}
