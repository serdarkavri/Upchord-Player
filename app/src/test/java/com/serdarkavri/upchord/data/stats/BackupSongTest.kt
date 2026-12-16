package com.serdarkavri.upchord.data.stats

import com.serdarkavri.upchord.data.model.PlaybackSourceType
import com.serdarkavri.upchord.data.model.QueueTier
import com.serdarkavri.upchord.data.model.Song
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The library and queue rows are copied through JSON, not by id, so the fields
 * that make a row playable have to survive the trip exactly. A dropped
 * `localUri` turns a downloaded track back into a stream lookup; a dropped
 * `queueTier` turns autoplay back into a context track.
 */
class BackupSongTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Test
    fun `a downloaded row keeps every field a playlist needs`() {
        val song = Song(
            videoId = "vid-1",
            title = "Title",
            artist = "Artist",
            thumbnailUrl = "https://art/1",
            durationText = "3:21",
            artistId = "artist-id",
            albumId = "album-id",
            albumName = "Album",
            isVideo = true,
            isExplicit = true,
            localUri = "content://music/1",
            localPath = "/storage/music/1.flac",
            localDateAddedSeconds = 1_700_000_000L,
            localDateModifiedSeconds = 1_700_000_100L,
            trackNumber = 4,
        )

        val decoded = roundTrip(song)

        assertEquals(song.videoId, decoded.videoId)
        assertEquals(song.title, decoded.title)
        assertEquals(song.artist, decoded.artist)
        assertEquals(song.thumbnailUrl, decoded.thumbnailUrl)
        assertEquals(song.durationText, decoded.durationText)
        assertEquals(song.artistId, decoded.artistId)
        assertEquals(song.albumId, decoded.albumId)
        assertEquals(song.albumName, decoded.albumName)
        assertEquals(song.isVideo, decoded.isVideo)
        assertEquals(song.isExplicit, decoded.isExplicit)
        assertEquals(song.localUri, decoded.localUri)
        assertEquals(song.localPath, decoded.localPath)
        assertEquals(song.localDateAddedSeconds, decoded.localDateAddedSeconds)
        assertEquals(song.localDateModifiedSeconds, decoded.localDateModifiedSeconds)
        assertEquals(song.trackNumber, decoded.trackNumber)
    }

    @Test
    fun `a queue row keeps the tier and the source it was played from`() {
        val song = Song(
            videoId = "vid-2",
            title = "Title",
            artist = "Artist",
            thumbnailUrl = null,
            queueTier = QueueTier.AUTOPLAY,
            queueEntryId = "entry-2",
            radioName = "Radio",
            playbackSource = "Home",
            playbackSourceType = PlaybackSourceType.HOME,
            playbackSourceId = "source-id",
        )

        val decoded = roundTrip(song)

        assertEquals(QueueTier.AUTOPLAY, decoded.queueTier)
        assertEquals("entry-2", decoded.queueEntryId)
        assertEquals("Radio", decoded.radioName)
        assertEquals("Home", decoded.playbackSource)
        assertEquals(PlaybackSourceType.HOME, decoded.playbackSourceType)
        assertEquals("source-id", decoded.playbackSourceId)
        assertNull(decoded.thumbnailUrl)
    }

    @Test
    fun `an unknown source type is dropped rather than failing the import`() {
        val decoded = Backup.BackupSong(id = "vid-3", sourceType = "SOMETHING_NEW").toSong()

        assertNull(decoded.playbackSourceType)
        assertEquals(QueueTier.CONTEXT, decoded.queueTier)
    }

    private fun roundTrip(song: Song): Song {
        val encoded = json.encodeToString(Backup.BackupSong.serializer(), Backup.BackupSong.of(song))
        val decoded = json.decodeFromString(Backup.BackupSong.serializer(), encoded)
        return decoded.toSong()
    }
}
