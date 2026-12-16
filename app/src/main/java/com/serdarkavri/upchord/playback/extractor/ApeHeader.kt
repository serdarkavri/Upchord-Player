package com.serdarkavri.upchord.playback.extractor

/**
 * Monkey's Audio's descriptor and header, for versions 3.98 and later.
 *
 * Mirrors `ape_read_header` in FFmpeg's `libavformat/ape.c`: the descriptor
 * says where the seek table and the first frame live, and the header says how
 * the frames are divided into samples. Older versions (3.80–3.97) lay the
 * header out differently and are refused rather than guessed at.
 */
internal class ApeHeader(
    val version: Int,
    val descriptorBytes: Int,
    val headerBytes: Int,
    val seekTableBytes: Int,
    val wavHeaderBytes: Int,
    val wavTailBytes: Int,
    val compressionType: Int,
    val formatFlags: Int,
    val blocksPerFrame: Int,
    val finalFrameBlocks: Int,
    val totalFrames: Int,
    val bitsPerSample: Int,
    val channels: Int,
    val sampleRate: Int,
) {
    val firstFrame: Long
        get() = descriptorBytes.toLong() + headerBytes + seekTableBytes + wavHeaderBytes

    val totalSamples: Long
        get() = if (totalFrames > 1) {
            finalFrameBlocks.toLong() + blocksPerFrame.toLong() * (totalFrames - 1)
        } else {
            finalFrameBlocks.toLong()
        }

    val durationUs: Long
        get() = if (sampleRate > 0) totalSamples * 1_000_000L / sampleRate else 0L

    /** What `ffmpeg_jni` needs as codec extradata: version, compression, flags. */
    val initializationData: ByteArray
        get() = byteArrayOf(
            (version and 0xFF).toByte(),
            ((version shr 8) and 0xFF).toByte(),
            (compressionType and 0xFF).toByte(),
            ((compressionType shr 8) and 0xFF).toByte(),
            (formatFlags and 0xFF).toByte(),
            ((formatFlags shr 8) and 0xFF).toByte(),
        )

    companion object {
        const val MIN_VERSION = 3_980
        const val MAX_VERSION = 3_990
        const val PREFIX_BYTES = 52
        const val HEADER_BYTES = 24

        fun parse(prefix: ByteArray, header: ByteArray): ApeHeader? {
            if (prefix.size < PREFIX_BYTES || header.size < HEADER_BYTES) return null
            if (prefix[0] != 'M'.code.toByte() || prefix[1] != 'A'.code.toByte() ||
                prefix[2] != 'C'.code.toByte() || prefix[3] != ' '.code.toByte()
            ) return null
            val version = le16(prefix, 4)
            if (version !in MIN_VERSION..MAX_VERSION) return null
            val descriptorBytes = le32(prefix, 8)
            val headerBytes = le32(prefix, 12)
            val seekTableBytes = le32(prefix, 16)
            val wavHeaderBytes = le32(prefix, 20)
            val wavTailBytes = le32(prefix, 32)
            val compressionType = le16(header, 0)
            val formatFlags = le16(header, 2)
            val blocksPerFrame = le32(header, 4)
            val finalFrameBlocks = le32(header, 8)
            val totalFrames = le32(header, 12)
            val bitsPerSample = le16(header, 16)
            val channels = le16(header, 18)
            val sampleRate = le32(header, 20)
            if (descriptorBytes < PREFIX_BYTES || headerBytes < HEADER_BYTES) return null
            if (totalFrames <= 0 || sampleRate <= 0 || channels !in 1..8) return null
            if (bitsPerSample !in setOf(8, 16, 24, 32)) return null
            return ApeHeader(
                version = version,
                descriptorBytes = descriptorBytes,
                headerBytes = headerBytes,
                seekTableBytes = seekTableBytes,
                wavHeaderBytes = wavHeaderBytes,
                wavTailBytes = wavTailBytes,
                compressionType = compressionType,
                formatFlags = formatFlags,
                blocksPerFrame = blocksPerFrame,
                finalFrameBlocks = finalFrameBlocks,
                totalFrames = totalFrames,
                bitsPerSample = bitsPerSample,
                channels = channels,
                sampleRate = sampleRate,
            )
        }

        private fun le16(bytes: ByteArray, offset: Int): Int =
            (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

        private fun le32(bytes: ByteArray, offset: Int): Int =
            (bytes[offset].toInt() and 0xFF) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
                ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 3].toInt() and 0xFF) shl 24)
    }
}
