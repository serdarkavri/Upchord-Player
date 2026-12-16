package com.serdarkavri.upchord.data

/**
 * The songs and videos the listener hearted from the player or a track menu:
 * the Library's Favorites folder. Kept on the device, so it needs no account.
 * See [SongCollection].
 */
object FavoriteSongs : SongCollection("upchord_favorite_songs", "songs_json") {
    /** Under `local:` like the other device folders, in a segment of its own. */
    const val BROWSE_ID = "local:favorites"
}
