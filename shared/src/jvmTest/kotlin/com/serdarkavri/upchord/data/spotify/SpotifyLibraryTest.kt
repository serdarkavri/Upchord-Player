package com.serdarkavri.upchord.data.spotify

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SpotifyLibraryTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun playlistsIncludeFolderLeaves() {
        val root = json.parseToJsonElement(
            """
            {"data":{"me":{"libraryV3":{"totalCount":1,"items":[
              {"item":{"__typename":"PlaylistResponseWrapper","_uri":"spotify:playlist:abc","data":{
                "__typename":"Playlist","name":"Road","ownerV2":{"data":{"name":"Amit"}},
                "images":{"items":[{"sources":[{"url":"https://i.scdn.co/x"}]}]}
              }}}
            ]}}}}
            """.trimIndent(),
        ).jsonObject
        val (items, total) = parsePlaylistPage(root)
        assertEquals(1, total)
        assertEquals("abc", items.single().id)
        assertEquals("Road", items.single().name)
        assertEquals("Amit", items.single().owner)
        assertEquals("https://i.scdn.co/x", items.single().imageUrl)
    }

    @Test
    fun tracksReadTitleArtistAndDuration() {
        val root = json.parseToJsonElement(
            """
            {"data":{"playlistV2":{"content":{"totalCount":1,"items":[
              {"itemV2":{"data":{
                "name":"Song","uri":"spotify:track:t1",
                "artists":{"items":[{"uri":"spotify:artist:a","profile":{"name":"Artist"}}]},
                "albumOfTrack":{"name":"Album","coverArt":{"sources":[{"url":"https://img"}]}},
                "duration":{"totalMilliseconds":180000}
              }}}
            ]}}}}
            """.trimIndent(),
        ).jsonObject
        val track = parseTrackPage(root).first.single()
        assertEquals("t1", track.id)
        assertEquals("Song", track.title)
        assertEquals("Artist", track.artist)
        assertEquals("Album", track.album)
        assertEquals(180000, track.durationMs)
        assertEquals("https://img", track.imageUrl)
    }

    @Test
    fun playlistIdsComeFromLinksAndUris() {
        val id = "37i9dQZF1DXcBWIGoYBM5M"
        assertEquals(id, SpotifyImporter.extractPlaylistId("https://open.spotify.com/playlist/$id"))
        assertEquals(id, SpotifyImporter.extractPlaylistId("  https://open.spotify.com/playlist/$id?si=abc123  "))
        assertEquals(id, SpotifyImporter.extractPlaylistId("https://open.spotify.com/intl-id/playlist/$id"))
        assertEquals(id, SpotifyImporter.extractPlaylistId("spotify:playlist:$id"))
        assertNull(SpotifyImporter.extractPlaylistId("https://open.spotify.com/album/$id"))
        assertNull(SpotifyImporter.extractPlaylistId("https://notspotify.com/playlist/$id"))
        assertNull(SpotifyImporter.extractPlaylistId("ftp://open.spotify.com/playlist/$id"))
        assertNull(SpotifyImporter.extractPlaylistId("https://open.spotify.com/playlist/short"))
        assertNull(SpotifyImporter.extractPlaylistId(""))
    }

    /**
     * Built to the shape the web player's search route reads
     * (`searchV2.tracksV2.items[].item.data`), not captured from a live answer:
     * searching needs a signed-in session.
     */
    @Test
    fun searchReadsTracksAndSkipsWhatIsNotATrack() {
        val root = json.parseToJsonElement(
            """
            {"data":{"searchV2":{"tracksV2":{"totalCount":3,"items":[
              {"item":{"__typename":"TrackResponseWrapper","data":{
                "__typename":"Track","id":"t1","uri":"spotify:track:t1","name":"Song",
                "artists":{"items":[{"profile":{"name":"One"}},{"profile":{"name":"Two"}}]},
                "albumOfTrack":{"name":"Album","coverArt":{"sources":[
                  {"url":"https://small","width":64},{"url":"https://large","width":640}]}},
                "duration":{"totalMilliseconds":201000}
              }}},
              {"item":{"__typename":"NotFound","data":{"__typename":"NotFound"}}},
              {"item":{"data":{"__typename":"Track","uri":"spotify:track:t3","name":""}}}
            ]}}}}
            """.trimIndent(),
        ).jsonObject
        val track = parseSearchTracks(root).single()
        assertEquals("t1", track.id)
        assertEquals("Song", track.title)
        assertEquals("One, Two", track.artist)
        assertEquals("Album", track.album)
        assertEquals(201000, track.durationMs)
        assertEquals("https://large", track.imageUrl)
    }
}
