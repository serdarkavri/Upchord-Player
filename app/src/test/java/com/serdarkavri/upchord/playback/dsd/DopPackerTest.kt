package com.serdarkavri.upchord.playback.dsd

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class DopPackerTest {

    @Test
    fun `two channels become one 24-bit DoP frame`() {
        val block = DsdRawBlock(
            bytes = byteArrayOf(0x12, 0x34, 0x56, 0x78),
            size = 4,
            firstSample = 0,
            sampleCount = 32,
        )
        val output = ByteArray(32)
        val packer = DopPacker()

        val bytes = packer.pack(block, output)

        assertEquals(6, bytes)
        assertArrayEquals(
            byteArrayOf(0x34, 0x12, 0x05, 0x78, 0x56, 0x05),
            output.copyOf(bytes),
        )
    }

    @Test
    fun `the marker alternates every sample period`() {
        val block = DsdRawBlock(
            bytes = byteArrayOf(
                0x12, 0x34, 0x56, 0x78,
                0x9A.toByte(), 0xBC.toByte(), 0xDE.toByte(), 0xF0.toByte(),
            ),
            size = 8,
            firstSample = 0,
            sampleCount = 64,
        )
        val output = ByteArray(32)
        val packer = DopPacker()

        val bytes = packer.pack(block, output)

        assertEquals(12, bytes)
        assertArrayEquals(
            byteArrayOf(
                0x34, 0x12, 0x05, 0x78, 0x56, 0x05,
                0xBC.toByte(), 0x9A.toByte(), 0xFA.toByte(),
                0xF0.toByte(), 0xDE.toByte(), 0xFA.toByte(),
            ),
            output.copyOf(bytes),
        )
    }

    @Test
    fun `a trailing partial pair is dropped rather than half-packed`() {
        val block = DsdRawBlock(
            bytes = byteArrayOf(0x12, 0x34, 0x56, 0x78, 0x11),
            size = 5,
            firstSample = 0,
            sampleCount = 40,
        )
        val output = ByteArray(32)

        assertEquals(6, DopPacker().pack(block, output))
    }
}
