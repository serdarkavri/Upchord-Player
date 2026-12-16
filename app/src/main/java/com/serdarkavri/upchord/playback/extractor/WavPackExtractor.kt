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
import androidx.media3.extractor.TrackOutput
import java.io.ByteArrayOutputStream
import java.io.EOFException

/**
 * WavPack blocks as a Media3 track.
 *
 * The decoder takes a whole block, header included, which is exactly what the
 * FFmpeg demuxer hands it — see `libavformat/wvdec.c`. So this extractor does
 * no packet framing of its own: it reads each `wvpk` block, groups the
 * multichannel blocks that end on [WavPackHeader.finalBlock], and passes the
 * bytes straight through to [TrackOutput].
 *
 * Seeking is not offered. WavPack's seek table is optional and lives in the
 * first block's metadata, and an unseekable correct stream beats a guessed
 * offset; Android will reopen the file from the start instead.
 */
@UnstableApi
class WavPackExtractor : Extractor {

    private lateinit var output: ExtractorOutput
    private var track: TrackOutput? = null
    private var started = false

    private var sampleRate = 0

    private val headerBytes = ByteArray(WavPackHeader.SIZE)
    private val pending = ByteArrayOutputStream()

    override fun sniff(input: ExtractorInput): Boolean {
        val header = ByteArray(WavPackHeader.SIZE)
        val read = try {
            input.peekFully(header, 0, header.size, true)
        } catch (_: EOFException) {
            false
        } finally {
            input.resetPeekPosition()
        }
        if (!read) return false
        return WavPackHeader.parse(header) != null
    }

    override fun init(output: ExtractorOutput) {
        this.output = output
    }

    override fun release() = Unit

    override fun seek(position: Long, timeUs: Long) {
        // The track and format were built from the first block and stay valid;
        // only a partially grouped block is dropped. Unseekable, so this is
        // reached only if the player restarts the source.
        pending.reset()
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        pending.reset()
        var firstBlockIndex = -1L

        while (true) {
            val haveHeader = try {
                input.readFully(headerBytes, 0, WavPackHeader.SIZE, true)
            } catch (_: EOFException) {
                false
            }
            if (!haveHeader) {
                return if (pending.size() > 0) emit(firstBlockIndex) else Extractor.RESULT_END_OF_INPUT
            }
            val header = WavPackHeader.parse(headerBytes)
                ?: throw ParserException.createForMalformedContainer(
                    "Invalid WavPack block header",
                    null,
                )
            if (header.blockBytes < WavPackHeader.SIZE + 8 || header.blockBytes > MAX_BLOCK_BYTES) {
                throw ParserException.createForMalformedContainer(
                    "Invalid WavPack block size ${header.blockBytes}",
                    null,
                )
            }
            if (header.blockSamples == 0L) {
                // A metadata-only block: its payload still has to be stepped
                // over, or the next header is read from inside it.
                val skip = header.blockBytes - WavPackHeader.SIZE
                if (skip > 0) {
                    try {
                        input.skipFully(skip)
                    } catch (_: EOFException) {
                        return if (pending.size() > 0) emit(firstBlockIndex) else Extractor.RESULT_END_OF_INPUT
                    }
                }
                continue
            }

            val block = ByteArray(header.blockBytes)
            headerBytes.copyInto(block)
            val payload = header.blockBytes - WavPackHeader.SIZE
            if (!input.readFully(block, WavPackHeader.SIZE, payload, true)) {
                return if (pending.size() > 0) emit(firstBlockIndex) else Extractor.RESULT_END_OF_INPUT
            }

            if (!started) configure(header, block)
            if (firstBlockIndex < 0) firstBlockIndex = header.blockIndex
            pending.write(block)
            if (header.finalBlock || pending.size() >= MAX_PENDING_BYTES) break
        }
        return emit(firstBlockIndex)
    }

    private fun configure(header: WavPackHeader, block: ByteArray) {
        val rate = header.sampleRateHz ?: metadataRate(block)
            ?: throw ParserException.createForMalformedContainer(
                "WavPack sample rate is missing",
                null,
            )
        val channelCount = when {
            header.mono -> 1
            !header.initialBlock || !header.finalBlock -> metadataChannels(block) ?: 2
            else -> 2
        }
        sampleRate = rate
        val target = output.track(0, C.TRACK_TYPE_AUDIO)
        track = target
        val version = byteArrayOf(
            (header.version and 0xFF).toByte(),
            ((header.version shr 8) and 0xFF).toByte(),
        )
        target.format(
            Format.Builder()
                .setSampleMimeType(MIME_TYPE)
                .setSampleRate(rate)
                .setChannelCount(channelCount)
                .setInitializationData(listOf(version))
                .build(),
        )
        val durationUs = if (header.totalSamples > 0 && header.totalSamples != 0xFFFFFFFFL) {
            header.totalSamples * 1_000_000L / rate
        } else {
            C.TIME_UNSET
        }
        output.seekMap(SeekMap.Unseekable(durationUs))
        output.endTracks()
        started = true
    }

    private fun emit(firstBlockIndex: Long): Int {
        val bytes = pending.toByteArray()
        pending.reset()
        if (bytes.isEmpty()) return Extractor.RESULT_END_OF_INPUT
        val target = track ?: return Extractor.RESULT_END_OF_INPUT
        target.sampleData(ParsableByteArray(bytes), bytes.size)
        val timeUs = if (firstBlockIndex >= 0 && sampleRate > 0) {
            firstBlockIndex * 1_000_000L / sampleRate
        } else {
            0L
        }
        target.sampleMetadata(timeUs, C.BUFFER_FLAG_KEY_FRAME, bytes.size, 0, null)
        return Extractor.RESULT_CONTINUE
    }

    /** The custom sample rate metadata block (`0x27`), when the flags table has none. */
    private fun metadataRate(block: ByteArray): Int? {
        var pos = WavPackHeader.SIZE
        while (pos + 2 <= block.size) {
            val id = block[pos].toInt() and 0xFF
            var size = if (id and 0x80 != 0) {
                if (pos + 4 > block.size) return null
                (block[pos + 1].toInt() and 0xFF) or
                    ((block[pos + 2].toInt() and 0xFF) shl 8) or
                    ((block[pos + 3].toInt() and 0xFF) shl 16)
            } else {
                block[pos + 1].toInt() and 0xFF
            }
            size = size shl 1
            if (id and 0x40 != 0) size--
            val header = if (id and 0x80 != 0) 4 else 2
            val data = pos + header
            if (size < 0 || data + size > block.size) return null
            if (id and 0x3F == 0x27 && size >= 3) {
                return (block[data].toInt() and 0xFF) or
                    ((block[data + 1].toInt() and 0xFF) shl 8) or
                    ((block[data + 2].toInt() and 0xFF) shl 16)
            }
            if (id and 0x40 != 0) pos = data + size + 1 else pos = data + size
        }
        return null
    }

    private fun metadataChannels(block: ByteArray): Int? {
        var pos = WavPackHeader.SIZE
        while (pos + 2 <= block.size) {
            val id = block[pos].toInt() and 0xFF
            var size = if (id and 0x80 != 0) {
                if (pos + 4 > block.size) return null
                (block[pos + 1].toInt() and 0xFF) or
                    ((block[pos + 2].toInt() and 0xFF) shl 8) or
                    ((block[pos + 3].toInt() and 0xFF) shl 16)
            } else {
                block[pos + 1].toInt() and 0xFF
            }
            size = size shl 1
            if (id and 0x40 != 0) size--
            val header = if (id and 0x80 != 0) 4 else 2
            val data = pos + header
            if (size < 1 || data + size > block.size) return null
            if (id and 0x3F == 0x0D) {
                return block[data].toInt() and 0xFF
            }
            if (id and 0x40 != 0) pos = data + size + 1 else pos = data + size
        }
        return null
    }

    companion object {
        const val MIME_TYPE = "audio/wavpack"

        private const val MAX_BLOCK_BYTES = 16 * 1024 * 1024
        private const val MAX_PENDING_BYTES = 32 * 1024 * 1024
    }
}
