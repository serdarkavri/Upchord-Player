package com.serdarkavri.upchord.download

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Id3TaggerTest {

    /** Two bytes of an MPEG frame sync and some payload: enough to tell audio from tag. */
    private val audio = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x64, 1, 2, 3, 4)

    private fun frames(tagged: ByteArray): Map<String, ByteArray> {
        val end = Id3Tagger.existingTagLength(tagged)
        val found = LinkedHashMap<String, ByteArray>()
        var at = 10
        while (at + 10 <= end) {
            val id = String(tagged, at, 4, Charsets.ISO_8859_1)
            val size = (0 until 4).fold(0) { acc, i -> (acc shl 8) or (tagged[at + 4 + i].toInt() and 0xFF) }
            found[id] = tagged.copyOfRange(at + 10, at + 10 + size)
            at += 10 + size
        }
        return found
    }

    @Test
    fun `the tag goes in front and the audio follows untouched`() {
        val tagged = Id3Tagger.tag(audio, "Şımarık", "Tarkan", "Ölürüm Sana", null, null, "image/jpeg")
        assertEquals("ID3", String(tagged, 0, 3, Charsets.ISO_8859_1))
        assertEquals(3, tagged[3].toInt())
        val length = Id3Tagger.existingTagLength(tagged)
        assertArrayEquals(audio, tagged.copyOfRange(length, tagged.size))
        assertEquals(listOf("TIT2", "TPE1", "TALB"), frames(tagged).keys.toList())
    }

    @Test
    fun `text is UTF-16 behind a byte-order mark`() {
        val title = frames(Id3Tagger.tag(audio, "Şımarık", "Tarkan", null, null, null, "image/jpeg")).getValue("TIT2")
        assertEquals(1, title[0].toInt())
        assertEquals(0xFF, title[1].toInt() and 0xFF)
        assertEquals(0xFE, title[2].toInt() and 0xFF)
        assertEquals("Şımarık", String(title, 3, title.size - 3, Charsets.UTF_16LE))
    }

    @Test
    fun `cover and lyrics get their frames`() {
        val cover = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 9, 9)
        val found = frames(Id3Tagger.tag(audio, "t", "a", null, "la la", cover, "image/jpeg"))
        assertTrue("USLT" in found)
        val picture = found.getValue("APIC")
        val mimeEnd = picture.indexOf(0, 1)
        assertEquals("image/jpeg", String(picture, 1, mimeEnd - 1, Charsets.ISO_8859_1))
        assertEquals(3, picture[mimeEnd + 1].toInt())
        assertArrayEquals(cover, picture.copyOfRange(mimeEnd + 3, picture.size))
    }

    @Test
    fun `tagging twice replaces the first tag`() {
        val once = Id3Tagger.tag(audio, "Old", "Artist", null, null, null, "image/jpeg")
        val twice = Id3Tagger.tag(once, "New", "Artist", null, null, null, "image/jpeg")
        val length = Id3Tagger.existingTagLength(twice)
        assertArrayEquals(audio, twice.copyOfRange(length, twice.size))
        val title = frames(twice).getValue("TIT2")
        assertEquals("New", String(title, 3, title.size - 3, Charsets.UTF_16LE))
    }

    private fun ByteArray.indexOf(value: Int, from: Int): Int =
        (from until size).first { this[it].toInt() == value }
}
