package com.serdarkavri.upchord.playback.extractor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WavPackHeaderTest {

    @Test
    fun `a stereo block carries its rate, samples and timestamp`() {
        val flags = (9L shl 23) or 0x800L or 0x1000L
        val header = WavPackHeader.parse(block(flags = flags))

        assertEquals(WavPackHeader.SIZE, header!!.blockBytes)
        assertEquals(44_100, header.sampleRateHz!!)
        assertEquals(1_000L, header.totalSamples)
        assertEquals(882L, header.blockIndex)
        assertEquals(128L, header.blockSamples)
        assertTrue(header.initialBlock)
        assertTrue(header.finalBlock)
        assertEquals(2, if (header.mono) 1 else 2)
    }

    @Test
    fun `mono and unknown rates are reported faithfully`() {
        val header = WavPackHeader.parse(block(flags = 0x4L or (15L shl 23)))

        assertTrue(header!!.mono)
        assertNull(header.sampleRateHz)
    }

    @Test
    fun `an unknown magic or version is not a block`() {
        assertNull(WavPackHeader.parse(ByteArray(32)))
        assertNull(WavPackHeader.parse(block(flags = 0L, version = 0x500)))
        assertNull(WavPackHeader.parse(block(flags = 0L).copyOf(16)))
    }

    private fun block(flags: Long, version: Int = 0x410): ByteArray {
        val bytes = ByteArray(WavPackHeader.SIZE)
        "wvpk".toByteArray().copyInto(bytes)
        le32(bytes, 4, 24)
        le16(bytes, 8, version)
        le32(bytes, 12, 1_000)
        le32(bytes, 16, 882)
        le32(bytes, 20, 128)
        le32(bytes, 24, flags)
        return bytes
    }

    private fun le16(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value and 0xFF).toByte()
        bytes[offset + 1] = ((value shr 8) and 0xFF).toByte()
    }

    private fun le32(bytes: ByteArray, offset: Int, value: Long) {
        bytes[offset] = (value and 0xFF).toByte()
        bytes[offset + 1] = ((value shr 8) and 0xFF).toByte()
        bytes[offset + 2] = ((value shr 16) and 0xFF).toByte()
        bytes[offset + 3] = ((value shr 24) and 0xFF).toByte()
    }
}
