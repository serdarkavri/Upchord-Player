package com.serdarkavri.upchord.data.tags

import com.serdarkavri.upchord.playback.ReplayGainResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream

class ReplayGainTagsTest {

    @Test
    fun `flac reads track gain and peak`() {
        val file = flac(
            "REPLAYGAIN_TRACK_GAIN=-7.32 dB",
            "REPLAYGAIN_TRACK_PEAK=0.987",
        )

        val gain = ReplayGainTags.parse(file)

        assertEquals(-7.32f, gain?.trackGainDb!!, 0.001f)
        assertEquals(0.987f, gain.trackPeak!!, 0.001f)
        assertEquals(-7.32f, gain.gainDb!!, 0.001f)
    }

    @Test
    fun `flac falls back to album gain and converts r128`() {
        val file = flac("R128_TRACK_GAIN=-1280")

        val gain = ReplayGainTags.parse(file)

        assertEquals(-5f, gain?.trackGainDb!!, 0.001f)
        assertEquals(-5f, gain.gainDb!!, 0.001f)
    }

    @Test
    fun `id3 txxx reads the gain and ignores unrelated frames`() {
        val file = id3(
            txxx("REPLAYGAIN_TRACK_GAIN", "-3.21 dB"),
            txxx("REPLAYGAIN_ALBUM_GAIN", "1.50 dB"),
        )

        val gain = ReplayGainTags.parse(file)

        assertEquals(-3.21f, gain?.trackGainDb!!, 0.001f)
        assertEquals(1.5f, gain.albumGainDb!!, 0.001f)
    }

    @Test
    fun `mp4 freeform reads the gain`() {
        val file = mp4("REPLAYGAIN_TRACK_GAIN", "-9.10 dB")

        val gain = ReplayGainTags.parse(file)

        assertEquals(-9.1f, gain?.trackGainDb!!, 0.001f)
    }

    @Test
    fun `opus tags read both track and album gain`() {
        val file = ogg(
            opus = true,
            "REPLAYGAIN_TRACK_GAIN=-4.00 dB",
            "REPLAYGAIN_ALBUM_GAIN=-2.00 dB",
        )

        val gain = ReplayGainTags.parse(file)

        assertEquals(-4f, gain?.trackGainDb!!, 0.001f)
        assertEquals(-2f, gain.albumGainDb!!, 0.001f)
    }

    @Test
    fun `vorbis tags are read from the second packet`() {
        val file = ogg(
            opus = false,
            "REPLAYGAIN_TRACK_GAIN=-5.50 dB",
            "REPLAYGAIN_ALBUM_GAIN=-1.25 dB",
        )

        val gain = ReplayGainTags.parse(file)

        assertEquals(-5.5f, gain?.trackGainDb!!, 0.001f)
        assertEquals(-1.25f, gain.albumGainDb!!, 0.001f)
    }

    @Test
    fun `a file without replaygain has no figure`() {
        assertNull(ReplayGainTags.parse(flac("ARTIST=Someone")))
        assertNull(ReplayGainTags.parse(ByteArray(0)))
        assertNull(ReplayGainTags.parse("not a tagged file".toByteArray()))
    }

    @Test
    fun `a truncated flac block is refused rather than read past its end`() {
        val file = flac("REPLAYGAIN_TRACK_GAIN=-1.00 dB")
        val truncated = file.copyOf(file.size - 4)

        assertNull(ReplayGainTags.parse(truncated))
    }

    @Test
    fun `normalization millibels apply the tag and clamp like youtube`() {
        assertEquals(-732, ReplayGainResolver.normalizationMillibels(-7.32f))
        assertEquals(-1_500, ReplayGainResolver.normalizationMillibels(-40f))
        assertEquals(300, ReplayGainResolver.normalizationMillibels(9f))
    }

    // ---- Fixtures -----------------------------------------------------------

    private fun ogg(opus: Boolean, vararg comments: String): ByteArray {
        val head = if (opus) {
            "OpusHead".toByteArray()
        } else {
            byteArrayOf(1) + "vorbis".toByteArray()
        }
        val prefix = if (opus) {
            "OpusTags".toByteArray()
        } else {
            byteArrayOf(3) + "vorbis".toByteArray()
        }
        val tags = prefix + vorbisPayload(*comments)
        return oggPage(head, sequence = 0) + oggPage(tags, sequence = 1)
    }

    private fun vorbisPayload(vararg comments: String): ByteArray {
        val vendor = "test".toByteArray()
        val body = ByteArrayOutputStream()
        body.write(le32(vendor.size))
        body.write(vendor)
        body.write(le32(comments.size))
        for (comment in comments) {
            val bytes = comment.toByteArray()
            body.write(le32(bytes.size))
            body.write(bytes)
        }
        return body.toByteArray()
    }

    private fun oggPage(packet: ByteArray, sequence: Int): ByteArray {
        val segments = packet.size / 255 + 1
        val out = ByteArrayOutputStream()
        out.write("OggS".toByteArray())
        out.write(0)
        out.write(0)
        out.write(ByteArray(8))
        out.write(le32(1))
        out.write(le32(sequence))
        out.write(ByteArray(4))
        out.write(segments)
        var remaining = packet.size
        while (remaining >= 255) {
            out.write(255)
            remaining -= 255
        }
        out.write(remaining)
        out.write(packet)
        return out.toByteArray()
    }

    private fun flac(vararg comments: String): ByteArray {
        val vendor = "test".toByteArray()
        val body = ByteArrayOutputStream()
        body.write(le32(vendor.size))
        body.write(vendor)
        body.write(le32(comments.size))
        for (comment in comments) {
            val bytes = comment.toByteArray()
            body.write(le32(bytes.size))
            body.write(bytes)
        }
        val payload = body.toByteArray()
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray())
        out.write(4) // VORBIS_COMMENT, last block
        out.write(byteArrayOf(
            ((payload.size shr 16) and 0xFF).toByte(),
            ((payload.size shr 8) and 0xFF).toByte(),
            (payload.size and 0xFF).toByte(),
        ))
        out.write(payload)
        return out.toByteArray()
    }

    private fun id3(vararg frames: ByteArray): ByteArray {
        val body = ByteArrayOutputStream()
        frames.forEach(body::write)
        val tag = body.toByteArray()
        val out = ByteArrayOutputStream()
        out.write("ID3".toByteArray())
        out.write(3)
        out.write(0)
        out.write(0)
        out.write(syncsafe(tag.size))
        out.write(tag)
        return out.toByteArray()
    }

    private fun txxx(name: String, value: String): ByteArray {
        val body = ByteArrayOutputStream()
        body.write(0) // ISO-8859-1
        body.write(name.toByteArray())
        body.write(0)
        body.write(value.toByteArray())
        val payload = body.toByteArray()
        val out = ByteArrayOutputStream()
        out.write("TXXX".toByteArray())
        out.write(byteArrayOf(
            ((payload.size shr 24) and 0xFF).toByte(),
            ((payload.size shr 16) and 0xFF).toByte(),
            ((payload.size shr 8) and 0xFF).toByte(),
            (payload.size and 0xFF).toByte(),
        ))
        out.write(byteArrayOf(0, 0))
        out.write(payload)
        return out.toByteArray()
    }

    private fun mp4(key: String, value: String): ByteArray {
        val name = "com.apple.iTunes:$key".toByteArray()
        val ilstItem = box(
            "----",
            box("mean", "com.apple.iTunes".toByteArray()),
            box("name", name),
            dataBox(value),
        )
        val ilst = box("ilst", ilstItem)
        val meta = box("meta", ilst)
        val udta = box("udta", meta)
        val moov = box("moov", udta)
        val ftyp = box("ftyp", "M4A ".toByteArray())
        return ftyp + moov
    }

    private fun dataBox(value: String): ByteArray {
        val bytes = value.toByteArray()
        val payload = ByteArrayOutputStream()
        payload.write(byteArrayOf(0, 0, 0, 1))
        payload.write(byteArrayOf(0, 0, 0, 0))
        payload.write(bytes)
        return box("data", payload.toByteArray())
    }

    private fun box(type: String, vararg parts: ByteArray): ByteArray {
        val payload = ByteArrayOutputStream().apply { parts.forEach { write(it) } }.toByteArray()
        val size = 8 + payload.size
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(
            ((size shr 24) and 0xFF).toByte(),
            ((size shr 16) and 0xFF).toByte(),
            ((size shr 8) and 0xFF).toByte(),
            (size and 0xFF).toByte(),
        ))
        out.write(type.toByteArray())
        out.write(payload)
        return out.toByteArray()
    }

    private fun le32(value: Int): ByteArray = byteArrayOf(
        (value and 0xFF).toByte(),
        ((value shr 8) and 0xFF).toByte(),
        ((value shr 16) and 0xFF).toByte(),
        ((value shr 24) and 0xFF).toByte(),
    )

    private fun syncsafe(value: Int): ByteArray = byteArrayOf(
        ((value shr 21) and 0x7F).toByte(),
        ((value shr 14) and 0x7F).toByte(),
        ((value shr 7) and 0x7F).toByte(),
        (value and 0x7F).toByte(),
    )
}
