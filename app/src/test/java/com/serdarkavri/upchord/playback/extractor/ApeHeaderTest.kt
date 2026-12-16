package com.serdarkavri.upchord.playback.extractor

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ApeHeaderTest {

    @Test
    fun `a 3_99 descriptor and header describe the frame layout`() {
        val header = ApeHeader.parse(prefix(), blockHeader())

        assertEquals(3_990, header!!.version)
        assertEquals(44_100, header.sampleRate)
        assertEquals(2, header.channels)
        assertEquals(16, header.bitsPerSample)
        assertEquals(2, header.totalFrames)
        assertEquals(73_728L + 1_000L, header.totalSamples)
        assertEquals(52L + 24L + 400L, header.firstFrame)
        assertArrayEquals(
            byteArrayOf(0x96.toByte(), 0x0F, 0xD0.toByte(), 0x07, 0x01, 0x00),
            header.initializationData,
        )
    }

    @Test
    fun `an older layout is refused instead of guessed at`() {
        val prefix = prefix()
        prefix[4] = (3_950 and 0xFF).toByte()
        prefix[5] = ((3_950 shr 8) and 0xFF).toByte()

        assertNull(ApeHeader.parse(prefix, blockHeader()))
    }

    @Test
    fun `a header with no frames is not usable`() {
        val header = blockHeader()
        le32(header, 12, 0)

        assertNull(ApeHeader.parse(prefix(), header))
    }

    private fun prefix(): ByteArray {
        val bytes = ByteArray(ApeHeader.PREFIX_BYTES)
        "MAC ".toByteArray().copyInto(bytes)
        le16(bytes, 4, 3_990)
        le32(bytes, 8, 52)
        le32(bytes, 12, 24)
        le32(bytes, 16, 400)
        le32(bytes, 20, 0)
        le32(bytes, 24, 0)
        le32(bytes, 28, 0)
        le32(bytes, 32, 0)
        return bytes
    }

    private fun blockHeader(): ByteArray {
        val bytes = ByteArray(ApeHeader.HEADER_BYTES)
        le16(bytes, 0, 2_000)
        le16(bytes, 2, 1)
        le32(bytes, 4, 73_728)
        le32(bytes, 8, 1_000)
        le32(bytes, 12, 2)
        le16(bytes, 16, 16)
        le16(bytes, 18, 2)
        le32(bytes, 20, 44_100)
        return bytes
    }

    private fun le16(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value and 0xFF).toByte()
        bytes[offset + 1] = ((value shr 8) and 0xFF).toByte()
    }

    private fun le32(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value and 0xFF).toByte()
        bytes[offset + 1] = ((value shr 8) and 0xFF).toByte()
        bytes[offset + 2] = ((value shr 16) and 0xFF).toByte()
        bytes[offset + 3] = ((value shr 24) and 0xFF).toByte()
    }
}
