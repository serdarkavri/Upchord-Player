package com.serdarkavri.upchord.playback.dsd

/**
 * DSD bits as DoP (DSD over PCM) frames.
 *
 * DoP hides a 1-bit stream in ordinary 24-bit PCM: the top byte of each sample
 * is a marker, alternating 0x05 and 0xFA, and the sixteen bits below it are two
 * DSD bytes for that channel. A DAC that understands DoP strips the marker and
 * feeds the bits to its DSD stage; one that does not hears a very quiet noise
 * floor, which is why [DsdOutputPolicy] only chooses this when bit-perfect
 * output is genuinely available.
 *
 * [DsdRawSource] hands over interleaved, MSB-first channels, so one output
 * frame consumes two bytes from each of the two channels. A trailing partial
 * pair is dropped: DoP has no way to carry half a word.
 */
class DopPacker {

    private var marker = MARKER_A

    fun reset() {
        marker = MARKER_A
    }

    /** Packs the whole frames in [block] into [output] and returns the byte count. */
    fun pack(block: DsdRawBlock, output: ByteArray): Int {
        val frames = block.size / (CHANNELS * DSD_BYTES_PER_FRAME)
        var out = 0
        for (frame in 0 until frames) {
            val at = frame * CHANNELS * DSD_BYTES_PER_FRAME
            val leftHigh = block.bytes[at]
            val leftLow = block.bytes[at + 1]
            val rightHigh = block.bytes[at + 2]
            val rightLow = block.bytes[at + 3]
            // 24-bit little-endian: the two DSD bytes low, the marker in the
            // byte the DAC reads as the sample's top eight bits.
            output[out++] = leftLow
            output[out++] = leftHigh
            output[out++] = marker
            output[out++] = rightLow
            output[out++] = rightHigh
            output[out++] = marker
            marker = if (marker == MARKER_A) MARKER_B else MARKER_A
        }
        return out
    }

    companion object {
        /** The container MIME the DSD extractor uses for this format. */
        const val CONTAINER_MIME = "audio/x-dop"

        /** 24-bit samples: two channels of three bytes each. */
        const val BYTES_PER_FRAME = 6

        /** Bytes of 1-bit DSD per channel in one output frame. */
        const val DSD_BYTES_PER_FRAME = 2

        const val CHANNELS = 2

        private const val MARKER_A = 0x05.toByte()
        private const val MARKER_B = 0xFA.toByte()
    }
}
