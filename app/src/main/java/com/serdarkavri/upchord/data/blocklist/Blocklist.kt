package com.serdarkavri.upchord.data.blocklist

import android.content.Context
import android.content.SharedPreferences
import com.serdarkavri.upchord.data.model.Song
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Songs and artists the listener asked never to be recommended.
 *
 * Applies to what the app chooses on its own, never to what the listener
 * chose: AutoPlay and station batches ([com.serdarkavri.upchord.playback.loadAutoplayTracks])
 * and the Home feed's cards. A hidden song still plays from a search, an
 * album, a playlist or the library, and a hidden artist's page still opens.
 *
 * Set from a song's menu; listed and undone in Settings › Content
 * Preferences. Kept on the device only.
 */
object Blocklist {

    private const val PREFS = "upchord_blocklist"
    private const val KEY_SONGS = "songs"
    private const val KEY_ARTISTS = "artists"

    private var prefs: SharedPreferences? = null

    private val _rules = MutableStateFlow(BlockRules.EMPTY)

    /** What is hidden now. */
    val rules: StateFlow<BlockRules> = _rules.asStateFlow()

    fun init(context: Context) {
        val store = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = store
        _rules.value = runCatching {
            BlockRules(
                songs = JSONArray(store.getString(KEY_SONGS, "[]")).objects().map {
                    BlockedSong(it.getString("id"), it.optString("title"), it.optString("artist"))
                },
                artists = JSONArray(store.getString(KEY_ARTISTS, "[]")).objects().map {
                    BlockedArtist(it.optString("id").ifEmpty { null }, it.getString("name"))
                },
            )
        }.getOrDefault(BlockRules.EMPTY)
    }

    fun blocks(song: Song): Boolean = _rules.value.blocks(song)

    /** The artist the song's menu offers to hide: the lead credit, by id where the row has one. */
    fun leadArtistOf(song: Song): BlockedArtist? {
        val credit = song.artists.firstOrNull()
        val name = credit?.name?.takeIf { it.isNotBlank() }
            ?: BlockRules.leadName(song.artist)
            ?: return null
        return BlockedArtist(id = song.artistId ?: credit?.browseId, name = name)
    }

    fun setSongBlocked(song: Song, blocked: Boolean) = update { rules ->
        val others = rules.songs.filterNot { it.videoId == song.videoId }
        rules.copy(songs = if (blocked) others + BlockedSong(song.videoId, song.title, song.artist) else others)
    }

    fun setArtistBlocked(artist: BlockedArtist, blocked: Boolean) = update { rules ->
        val key = BlockRules.fold(artist.name)
        val others = rules.artists.filterNot {
            (artist.id != null && it.id == artist.id) || BlockRules.fold(it.name) == key
        }
        rules.copy(artists = if (blocked) others + artist else others)
    }

    private fun update(change: (BlockRules) -> BlockRules) {
        val next = synchronized(this) {
            change(_rules.value).also { _rules.value = it }
        }
        prefs?.edit()
            ?.putString(KEY_SONGS, JSONArray(next.songs.map {
                JSONObject().put("id", it.videoId).put("title", it.title).put("artist", it.artist)
            }).toString())
            ?.putString(KEY_ARTISTS, JSONArray(next.artists.map {
                JSONObject().put("id", it.id ?: "").put("name", it.name)
            }).toString())
            ?.apply()
    }

    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }
}
