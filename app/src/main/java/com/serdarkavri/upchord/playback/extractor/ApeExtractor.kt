package com.serdarkavri.upchord.playback.extractor

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import java.io.EOFException

/**
 * Monkey's Audio frames as a Media3 track.
 *
 * The FFmpeg APE decoder expects the 8-byte frame prefix the demuxer builds —
 * sample count and skip, both little-endian, then the frame's bytes — so this
 * extractor mirrors `ape_read_packet`: read the seek table once, turn it into
 * frame offsets, and pass each frame on with that prefix.
 *
 * Versions before 3.98 lay the header out differently; they are refused rather
 * than misread. Seeking is offered from the seek table, which every supported
 * version carries.
 */
@UnstableApi
class ApeExtractor : Extractor {

    private lateinit var output: ExtractorOutput
    private var track: TrackOutput? = null
    private var header: ApeHeader? = null
    private var started = false
    private var currentFrame = 0

    private var positions = LongArray(0)
    private var sizes = IntArray(0)
    private var frameSkips = IntArray(0)
    private var sampleRate = 0
    private var blocksPerFrame = 0
    private var finalFrameBlocks = 0

    private val prefix = ByteArray(8)
    private val entry = ByteArray(4)

    override fun sniff(input: ExtractorInput): Boolean {
        val magic = ByteArray(6)
        val read = try {
            input.peekFully(magic, 0, magic.size, true)
        } catch (_: EOFException) {
            false
        } finally {
            input.resetPeekPosition()
        }
        if (!read) return false
        if (magic[0] != 'M'.code.toByte() || magic[1] != 'A'.code.toByte() ||
            magic[2] != 'C'.code.toByte() || magic[3] != ' '.code.toByte()
        ) return false
        val version = (magic[4].toInt() and 0xFF) or ((magic[5].toInt() and 0xFF) shl 8)
        return version in 3_800..ApeHeader.MAX_VERSION
    }

    override fun init(output: ExtractorOutput) {
        this.output = output
    }

    override fun release() = Unit

    override fun seek(position: Long, timeUs: Long) {
        if (positions.isEmpty()) return
        val byPosition = positions.indexOfFirst { it == position }
        currentFrame = if (byPosition >= 0) {
            byPosition
        } else if (timeUs > 0 && sampleRate > 0 && blocksPerFrame > 0) {
            (timeUs * sampleRate / 1_000_000L / blocksPerFrame).toInt()
                .coerceIn(0, positions.lastIndex)
        } else {
            0
        }
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        if (!started) {
            parse(input)
            started = true
        }
        if (currentFrame !in positions.indices) return Extractor.RESULT_END_OF_INPUT
        val target = track ?: return Extractor.RESULT_END_OF_INPUT
        val size = sizes[currentFrame]
        if (size <= 0) {
            currentFrame++
            return Extractor.RESULT_CONTINUE
        }
        if (input.position != positions[currentFrame]) {
            seekPosition.position = positions[currentFrame]
            return Extractor.RESULT_SEEK
        }

        val blocks = if (currentFrame == positions.lastIndex) {
            finalFrameBlocks
        } else {
            blocksPerFrame
        }
        val skip = frameSkips[currentFrame]
        writeLe32(prefix, 0, blocks)
        writeLe32(prefix, 4, skip)

        target.sampleData(ParsableByteArray(prefix), prefix.size)
        val written = try {
            target.sampleData(input, size, true)
        } catch (_: EOFException) {
            0
        }
        if (written != size) return Extractor.RESULT_END_OF_INPUT
        target.sampleMetadata(
            timeUsOf(currentFrame),
            C.BUFFER_FLAG_KEY_FRAME,
            prefix.size + size,
            0,
            null,
        )
        currentFrame++
        return Extractor.RESULT_CONTINUE
    }

    private fun parse(input: ExtractorInput) {
        val descriptor = ByteArray(ApeHeader.PREFIX_BYTES)
        if (!input.readFully(descriptor, 0, descriptor.size, true)) {
            throw ParserException.createForMalformedContainer("Truncated APE header", null)
        }
        val version = (descriptor[4].toInt() and 0xFF) or
            ((descriptor[5].toInt() and 0xFF) shl 8)
        if (version !in ApeHeader.MIN_VERSION..ApeHeader.MAX_VERSION) {
            throw ParserException.createForUnsupportedContainerFeature(
                "APE version ${version / 1000}.${(version % 1000) / 10} is not supported",
            )
        }
        val descriptorBytes = le32(descriptor, 8)
        val headerBytes = le32(descriptor, 12)
        val seekTableBytes = le32(descriptor, 16)
        if (descriptorBytes < ApeHeader.PREFIX_BYTES || headerBytes < ApeHeader.HEADER_BYTES) {
            throw ParserException.createForMalformedContainer("Invalid APE header lengths", null)
        }
        if (descriptorBytes > ApeHeader.PREFIX_BYTES) {
            input.skipFully(descriptorBytes - ApeHeader.PREFIX_BYTES)
        }
        val headerBytesArray = ByteArray(ApeHeader.HEADER_BYTES)
        if (!input.readFully(headerBytesArray, 0, headerBytesArray.size, true)) {
            throw ParserException.createForMalformedContainer("Truncated APE header block", null)
        }
        val parsed = ApeHeader.parse(descriptor, headerBytesArray)
            ?: throw ParserException.createForMalformedContainer("Invalid APE header", null)
        header = parsed
        sampleRate = parsed.sampleRate
        blocksPerFrame = parsed.blocksPerFrame
        finalFrameBlocks = parsed.finalFrameBlocks

        if (seekTableBytes < parsed.totalFrames * 4) {
            throw ParserException.createForMalformedContainer(
                "APE seek table is shorter than its frame count",
                null,
            )
        }
        val rawPositions = LongArray(parsed.totalFrames)
        rawPositions[0] = parsed.firstFrame
        for (index in 0 until parsed.totalFrames) {
            if (!input.readFully(entry, 0, entry.size, true)) {
                throw ParserException.createForMalformedContainer("Truncated APE seek table", null)
            }
            if (index > 0) rawPositions[index] = le32Unsigned(entry, 0)
        }
        val remaining = seekTableBytes - parsed.totalFrames * 4
        if (remaining > 0) input.skipFully(remaining)
        if (parsed.wavHeaderBytes > 0) input.skipFully(parsed.wavHeaderBytes)

        for (index in 1 until rawPositions.size) {
            if (rawPositions[index] <= rawPositions[index - 1]) {
                throw ParserException.createForMalformedContainer(
                    "APE seek table is not monotonic",
                    null,
                )
            }
        }

        positions = LongArray(parsed.totalFrames)
        sizes = IntArray(parsed.totalFrames)
        frameSkips = IntArray(parsed.totalFrames)
        val fileLength = input.length
        for (index in 0 until parsed.totalFrames) {
            val end = if (index < parsed.totalFrames - 1) {
                rawPositions[index + 1]
            } else if (fileLength != C.LENGTH_UNSET.toLong() && fileLength > rawPositions[index]) {
                fileLength - parsed.wavTailBytes
            } else {
                rawPositions[index] + parsed.finalFrameBlocks.toLong() * 8L
            }
            val skip = ((rawPositions[index] - rawPositions[0]) and 3L).toInt()
            val start = rawPositions[index] - skip
            var size = (end - rawPositions[index]).toInt() + skip
            size = (size + 3) and -4
            if (start <= 0 || size <= 0) {
                throw ParserException.createForMalformedContainer("Invalid APE frame", null)
            }
            positions[index] = start
            sizes[index] = size
            frameSkips[index] = skip
        }

        val target = output.track(0, C.TRACK_TYPE_AUDIO)
        track = target
        target.format(
            Format.Builder()
                .setSampleMimeType(MIME_TYPE)
                .setSampleRate(parsed.sampleRate)
                .setChannelCount(parsed.channels)
                .setInitializationData(listOf(parsed.initializationData))
                .build(),
        )
        output.seekMap(ApeSeekMap())
        output.endTracks()
    }

    private fun timeUsOf(frame: Int): Long =
        if (sampleRate <= 0) 0L else frame.toLong() * blocksPerFrame * 1_000_000L / sampleRate

    private inner class ApeSeekMap : SeekMap {
        override fun isSeekable(): Boolean = true

        override fun getDurationUs(): Long = header?.durationUs ?: C.TIME_UNSET

        override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
            val frame = if (sampleRate <= 0 || blocksPerFrame <= 0) {
                0
            } else {
                (timeUs * sampleRate / 1_000_000L / blocksPerFrame).toInt()
                    .coerceIn(0, positions.lastIndex.coerceAtLeast(0))
            }
            val point = SeekPoint(positions.getOrElse(frame) { 0L }, timeUsOf(frame))
            return SeekMap.SeekPoints(point)
        }
    }

    private fun writeLe32(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value and 0xFF).toByte()
        bytes[offset + 1] = ((value shr 8) and 0xFF).toByte()
        bytes[offset + 2] = ((value shr 16) and 0xFF).toByte()
        bytes[offset + 3] = ((value shr 24) and 0xFF).toByte()
    }

    private fun le32(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)

    private fun le32Unsigned(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xFF) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFF) shl 24)

    companion object {
        const val MIME_TYPE = "audio/x-ape"
    }
}
