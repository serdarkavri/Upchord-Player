package com.serdarkavri.upchord.data

import android.content.Context
import android.content.SharedPreferences
import com.serdarkavri.upchord.data.model.Song
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/**
 * Title, artist and album corrections for files on the device, kept by
 * UpChord rather than written into the files.
 *
 * Deliberately not a tag writer. The taggers in `download/` are built for a
 * fresh download with no tags of its own; run over a file someone ripped or
 * bought, they would drop its track numbers, years and genres, or add a second
 * tag block that half the players ignore. Keeping the correction here leaves
 * every file exactly as it was, makes every edit undoable, and needs no write
 * permission. The cost is that other apps still show the file's own tags.
 *
 * Keyed by the song's local URI, and applied where the library reads a file
 * into a [Song] — see [LocalMediaRepository] — so Local Music, Downloads and a
 * file opened from a file manager all show the same corrected names.
 */
object LocalTagEdits {

    /** One file's corrections; a null field keeps what the file says. */
    data class Edit(val title: String?, val artist: String?, val album: String?) {
        val isEmpty: Boolean get() = title == null && artist == null && album == null
    }

    private const val PREFS = "upchord_local_tag_edits"

    private var prefs: SharedPreferences? = null

    private val _edits = MutableStateFlow<Map<String, Edit>>(emptyMap())

    /** Every correction, by local URI. The library reloads when this changes. */
    val edits: StateFlow<Map<String, Edit>> = _edits.asStateFlow()

    fun init(context: Context) {
        val store = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = store
        _edits.value = store.all.mapNotNull { (uri, raw) ->
            val json = (raw as? String)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return@mapNotNull null
            uri to Edit(json.field("title"), json.field("artist"), json.field("album"))
        }.toMap()
    }

    /** [song] with its file's corrections, or [song] itself when it has none. */
    fun apply(song: Song): Song {
        val uri = song.localUri ?: return song
        val edit = _edits.value[uri] ?: return song
        return song.copy(
            title = edit.title ?: song.title,
            artist = edit.artist ?: song.artist,
            albumName = edit.album ?: song.albumName,
        )
    }

    fun editFor(localUri: String): Edit? = _edits.value[localUri]

    /** Saves [edit] for [localUri]; an empty one removes the entry, which is what Reset is. */
    fun set(localUri: String, edit: Edit) {
        synchronized(this) {
            _edits.value = if (edit.isEmpty) _edits.value - localUri else _edits.value + (localUri to edit)
        }
        prefs?.edit()?.apply {
            if (edit.isEmpty) {
                remove(localUri)
            } else {
                putString(
                    localUri,
                    JSONObject()
                        .put("title", edit.title ?: "")
                        .put("artist", edit.artist ?: "")
                        .put("album", edit.album ?: "")
                        .toString(),
                )
            }
        }?.apply()
    }

    private fun JSONObject.field(name: String): String? = optString(name).trim().ifEmpty { null }
}
