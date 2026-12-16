package com.serdarkavri.upchord.data.sources

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Reading Jellyfin and Subsonic answers, and choosing what to stream.
 *
 * The fixtures are written to the documented shapes — Jellyfin's `/Items` and
 * the Subsonic API's `search3` — with only the fields read here. They are not
 * captured from a server.
 */
class MediaServersTest {

    private fun obj(text: String) = Json.parseToJsonElement(text).jsonObject

    private fun track(codec: String?, kbps: Int?) = ServerTrack(
        id = "1", title = "T", artist = "A", album = null, durationSec = 200,
        codec = codec, kbps = kbps, sampleRateHz = null, bitDepth = null, coverUrl = null,
    )

    @Test
    fun jellyfinItemsReadTheAudioStreamAndTheCover() {
        val root = obj(
            """
            {"Items":[
              {"Id":"a1","Name":"Song One","Artists":["First","Second"],"AlbumArtist":"Ignored",
               "Album":"Record","RunTimeTicks":2000000000,"AlbumId":"al1","AlbumPrimaryImageTag":"tagA",
               "MediaSources":[{"Container":"flac","Bitrate":1411000,"MediaStreams":[
                 {"Type":"Video","Codec":"mjpeg"},
                 {"Type":"Audio","Codec":"flac","BitRate":1411000,"SampleRate":96000,"BitDepth":24}]}]},
              {"Id":"a2","Name":"Song Two","AlbumArtist":"Only Album Artist","RunTimeTicks":1800000000,
               "ImageTags":{"Primary":"tagB"},
               "MediaSources":[{"Container":"wav","MediaStreams":[{"Type":"Audio","Codec":"pcm_s16le"}]}]},
              {"Name":"No id"}
            ]}
            """,
        )
        val tracks = JellyfinSource.parseItems(root, "https://jf.example")
        assertEquals(2, tracks.size)

        val one = tracks[0]
        assertEquals("a1", one.id)
        assertEquals("First, Second", one.artist)
        assertEquals("Record", one.album)
        assertEquals(200, one.durationSec)
        assertEquals("flac", one.codec)
        assertEquals(1411, one.kbps)
        assertEquals(96000, one.sampleRateHz)
        assertEquals(24, one.bitDepth)
        assertEquals("https://jf.example/Items/al1/Images/Primary?maxHeight=544&tag=tagA", one.coverUrl)

        val two = tracks[1]
        assertEquals("Only Album Artist", two.artist)
        // The PCM sample format gives way to the container's name.
        assertEquals("wav", two.codec)
        assertTrue(two.format.isLossless == true)
        assertEquals("https://jf.example/Items/a2/Images/Primary?maxHeight=544&tag=tagB", two.coverUrl)
    }

    @Test
    fun subsonicSongsSkipVideosAndCarryNoCover() {
        val result = obj(
            """
            {"song":[
              {"id":"s1","title":"Track","artist":"Artist","album":"Album","duration":245,
               "suffix":"FLAC","bitRate":980,"samplingRate":44100,"bitDepth":16,"coverArt":"al-1"},
              {"id":"v1","title":"Clip","isVideo":true},
              {"id":"s2","title":"Lossy","suffix":"mp3","bitRate":320}
            ]}
            """,
        )
        val songs = SubsonicSource.parseSongs(result)
        assertEquals(listOf("s1", "s2"), songs.map { it.id })
        assertEquals("flac", songs[0].codec)
        assertEquals(245, songs[0].durationSec)
        assertEquals(44100, songs[0].sampleRateHz)
        assertNull(songs[0].coverUrl)
        assertNull(songs[1].sampleRateHz)
        assertFalse(songs[1].format.isLossless!!)
    }

    @Test
    fun subsonicTokenIsTheMd5OfPasswordAndSalt() {
        // The worked example in the Subsonic API documentation.
        assertEquals("26719a1196d2a940705a59634eb18eab", SubsonicSource.md5("sesame" + "c19b2d"))
    }

    @Test
    fun losslessAlwaysTakesTheOriginal() {
        assertEquals(StreamPlan(original = true), MediaServers.plan(track("flac", 900), StreamRequest.Lossless))
        assertEquals(StreamPlan(original = true), MediaServers.plan(track("mp3", 320), StreamRequest.Lossless))
    }

    @Test
    fun bestTranscodesOnlyALosslessFile() {
        assertEquals(StreamPlan(false, 320), MediaServers.plan(track("flac", 900), StreamRequest.Best))
        assertEquals(StreamPlan(original = true), MediaServers.plan(track("mp3", 320), StreamRequest.Best))
        assertEquals(StreamPlan(original = true), MediaServers.plan(track(null, null), StreamRequest.Best))
    }

    @Test
    fun cappedKeepsALossyFileWithinTheCap() {
        assertEquals(StreamPlan(original = true), MediaServers.plan(track("mp3", 128), StreamRequest.Capped(160)))
        assertEquals(StreamPlan(false, 160), MediaServers.plan(track("mp3", 320), StreamRequest.Capped(160)))
        assertEquals(StreamPlan(false, 160), MediaServers.plan(track("flac", 900), StreamRequest.Capped(160)))
        assertEquals(StreamPlan(false, 160), MediaServers.plan(track("mp3", null), StreamRequest.Capped(160)))
        assertEquals(StreamPlan(false, 320), MediaServers.plan(track("flac", 900), StreamRequest.Capped(512)))
    }

    @Test
    fun addressesGetASchemeAndLoseTheTrailingSlash() {
        assertEquals("https://music.example.com", MediaServers.normalizeBase(" music.example.com/ "))
        assertEquals("http://192.168.1.5:4533", MediaServers.normalizeBase("http://192.168.1.5:4533/"))
        assertEquals("https://example.com/jellyfin", MediaServers.normalizeBase("https://example.com/jellyfin/"))
        assertNull(MediaServers.normalizeBase("   "))
    }
}
