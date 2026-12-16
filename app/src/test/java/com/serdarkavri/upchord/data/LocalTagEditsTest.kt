package com.serdarkavri.upchord.data

import com.serdarkavri.upchord.data.model.Song
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** Without [LocalTagEdits.init] nothing is persisted, which is all these need. */
class LocalTagEditsTest {

    private val uri = "content://media/external/audio/media/42"
    private val song = Song(videoId = uri, title = "track01", artist = "Unknown Artist", thumbnailUrl = null, albumName = "Music", localUri = uri)

    @After
    fun clear() = LocalTagEdits.set(uri, LocalTagEdits.Edit(null, null, null))

    @Test
    fun `a song with no corrections comes back as it was`() {
        assertSame(song, LocalTagEdits.apply(song))
        val streamed = song.copy(localUri = null)
        assertSame(streamed, LocalTagEdits.apply(streamed))
    }

    @Test
    fun `corrected fields replace the file's and the rest stay`() {
        LocalTagEdits.set(uri, LocalTagEdits.Edit(title = "Real Title", artist = null, album = "Real Album"))
        val shown = LocalTagEdits.apply(song)
        assertEquals("Real Title", shown.title)
        assertEquals("Unknown Artist", shown.artist)
        assertEquals("Real Album", shown.albumName)
    }

    @Test
    fun `an empty edit is a reset`() {
        LocalTagEdits.set(uri, LocalTagEdits.Edit(title = "X", artist = null, album = null))
        LocalTagEdits.set(uri, LocalTagEdits.Edit(null, null, null))
        assertSame(song, LocalTagEdits.apply(song))
    }
}
