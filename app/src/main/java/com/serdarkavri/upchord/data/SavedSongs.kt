package com.serdarkavri.upchord.data

/**
 * The songs and videos the listener saved to look at again: the Library's
 * Saved folder. See [SongCollection].
 */
object SavedSongs : SongCollection("upchord_saved_songs", "songs_json") {
    /** Under `local:` like the other device folders, in a segment of its own. */
    const val BROWSE_ID = "local:saved"
}
