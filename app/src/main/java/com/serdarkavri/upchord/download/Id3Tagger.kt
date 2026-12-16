package com.serdarkavri.upchord.download

import java.io.ByteArrayOutputStream

/**
 * Writes an ID3v2.3 tag in front of an MP3: title, artist, album, plain
 * lyrics and the cover, as [Mp4Tagger], [FlacTagger] and [WebmTagger] do for
 * their containers.
 *
 * v2.3 rather than v2.4 because it is the version every player reads,
 * including the ones that predate 2.4 or never finished supporting it. Text is
 * UTF-16 with a byte-order mark, the one v2.3 encoding that carries any
 * script. A tag already at the start of the file is replaced, not stacked.
 *
 * Synced word lyrics have no ID3 frame every player agrees on (SYLT is
 * timed per line at best and rarely read), so only the plain lyrics go in.
 */
object Id3Tagger {

    private const val HEADER_SIZE = 10
    private const val FOOTER_FLAG = 0x10
    private const val ENCODING_LATIN1: Byte = 0
    private const val ENCODING_UTF16: Byte = 1
    private const val PICTURE_FRONT_COVER: Byte = 3

    fun tag(
        bytes: ByteArray,
        title: String,
        artist: String,
        album: String?,
        lyrics: String?,
        cover: ByteArray?,
        coverMime: String,
    ): ByteArray {
        val frames = ByteArrayOutputStream()
        textFrame("TIT2", title)?.let { frames.write(it) }
        textFrame("TPE1", artist)?.let { frames.write(it) }
        album?.let { textFrame("TALB", it) }?.let { frames.write(it) }
        lyrics?.takeIf { it.isNotBlank() }?.let { frames.write(lyricsFrame(it)) }
        cover?.takeIf { it.isNotEmpty() }?.let { frames.write(pictureFrame(it, coverMime)) }
        val body = frames.toByteArray()
        val audio = bytes.copyOfRange(existingTagLength(bytes), bytes.size)
        if (body.isEmpty()) return audio

        val out = ByteArrayOutputStream(HEADER_SIZE + body.size + audio.size)
        out.write(byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 3, 0, 0))
        out.write(synchsafe(body.size))
        out.write(body)
        out.write(audio)
        return out.toByteArray()
    }

    /** How many bytes at the start of [bytes] are an ID3v2 tag already, header and footer included. */
    internal fun existingTagLength(bytes: ByteArray): Int {
        if (bytes.size < HEADER_SIZE) return 0
        if (bytes[0] != 'I'.code.toByte() || bytes[1] != 'D'.code.toByte() || bytes[2] != '3'.code.toByte()) return 0
        val size = (0 until 4).fold(0) { acc, i -> (acc shl 7) or (bytes[6 + i].toInt() and 0x7F) }
        val footer = if (bytes[5].toInt() and FOOTER_FLAG != 0) HEADER_SIZE else 0
        return (HEADER_SIZE + size + footer).coerceAtMost(bytes.size)
    }

    private fun textFrame(id: String, value: String): ByteArray? {
        if (value.isBlank()) return null
        return frame(id, byteArrayOf(ENCODING_UTF16) + utf16(value))
    }

    private fun lyricsFrame(text: String): ByteArray {
        val body = ByteArrayOutputStream()
        body.write(ENCODING_UTF16.toInt())
        body.write("eng".toByteArray(Charsets.ISO_8859_1))
        // An empty content descriptor, terminated as UTF-16 strings are.
        body.write(utf16(""))
        body.write(byteArrayOf(0, 0))
        body.write(utf16(text))
        return frame("USLT", body.toByteArray())
    }

    private fun pictureFrame(image: ByteArray, mime: String): ByteArray {
        val body = ByteArrayOutputStream()
        body.write(ENCODING_LATIN1.toInt())
        body.write(mime.toByteArray(Charsets.ISO_8859_1))
        body.write(0)
        body.write(PICTURE_FRONT_COVER.toInt())
        // An empty description.
        body.write(0)
        body.write(image)
        return frame("APIC", body.toByteArray())
    }

    /** v2.3 frame sizes are plain big-endian, unlike the tag's own synchsafe size. */
    private fun frame(id: String, body: ByteArray): ByteArray {
        val size = body.size
        return id.toByteArray(Charsets.ISO_8859_1) +
            byteArrayOf((size ushr 24).toByte(), (size ushr 16).toByte(), (size ushr 8).toByte(), size.toByte(), 0, 0) +
            body
    }

    /** UTF-16, little-endian, behind its byte-order mark. */
    private fun utf16(value: String): ByteArray = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + value.toByteArray(Charsets.UTF_16LE)

    private fun synchsafe(value: Int): ByteArray = byteArrayOf(
        ((value ushr 21) and 0x7F).toByte(),
        ((value ushr 14) and 0x7F).toByte(),
        ((value ushr 7) and 0x7F).toByte(),
        (value and 0x7F).toByte(),
    )
}
