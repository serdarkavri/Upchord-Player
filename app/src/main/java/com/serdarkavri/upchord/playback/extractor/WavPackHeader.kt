package com.serdarkavri.upchord.playback.extractor

/**
 * The 32 bytes every WavPack block starts with.
 *
 * Mirrors `ff_wv_parse_header`: the block is self-describing, so an extractor
 * only has to hand whole blocks to the decoder, but it needs the header's
 * sample rate, channel count and timestamp to build a [androidx.media3.common.Format]
 * and a seek map.
 */
internal class WavPackHeader(
    val blockBytes: Int,
    val version: Int,
    val totalSamples: Long,
    val blockIndex: Long,
    val blockSamples: Long,
    val flags: Long,
) {
    val finalBlock: Boolean get() = flags and FLAG_FINAL_BLOCK != 0L
    val initialBlock: Boolean get() = flags and FLAG_INITIAL_BLOCK != 0L
    val mono: Boolean get() = flags and FLAG_MONO != 0L
    val dsd: Boolean get() = flags and FLAG_DSD != 0L

    val sampleRateIndex: Int get() = ((flags ushr 23) and 0xF).toInt()
    val sampleRateHz: Int? get() = RATES[sampleRateIndex].takeIf { it > 0 }
    val bitsPerSample: Int get() = (((flags and 3).toInt()) + 1) * 8

    companion object {
        const val SIZE = 32
        private const val FLAG_MONO = 0x4L
        private const val FLAG_DSD = 0x80000000L
        private const val FLAG_INITIAL_BLOCK = 0x800L
        private const val FLAG_FINAL_BLOCK = 0x1000L

        private val RATES = intArrayOf(
            6_000, 8_000, 9_600, 11_025, 12_000, 16_000, 22_050, 24_000,
            32_000, 44_100, 48_000, 64_000, 88_200, 96_000, 192_000, 0,
        )

        fun parse(bytes: ByteArray, offset: Int = 0): WavPackHeader? {
            if (offset < 0 || offset + SIZE > bytes.size) return null
            if (bytes[offset] != 'w'.code.toByte() || bytes[offset + 1] != 'v'.code.toByte() ||
                bytes[offset + 2] != 'p'.code.toByte() || bytes[offset + 3] != 'k'.code.toByte()
            ) return null
            val ckSize = le32(bytes, offset + 4).toInt()
            val version = le16(bytes, offset + 8).toInt()
            if (ckSize < 24 || version !in 0x402..0x410) return null
            return WavPackHeader(
                blockBytes = ckSize + 8,
                version = version,
                totalSamples = le32(bytes, offset + 12),
                blockIndex = le32(bytes, offset + 16),
                blockSamples = le32(bytes, offset + 20),
                flags = le32(bytes, offset + 24),
            )
        }

        private fun le16(bytes: ByteArray, offset: Int): Long =
            (bytes[offset].toLong() and 0xFF) or ((bytes[offset + 1].toLong() and 0xFF) shl 8)

        private fun le32(bytes: ByteArray, offset: Int): Long =
            (bytes[offset].toLong() and 0xFF) or
                ((bytes[offset + 1].toLong() and 0xFF) shl 8) or
                ((bytes[offset + 2].toLong() and 0xFF) shl 16) or
                ((bytes[offset + 3].toLong() and 0xFF) shl 24)
    }
}
