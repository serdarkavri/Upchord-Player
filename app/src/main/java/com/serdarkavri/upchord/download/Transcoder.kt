package com.serdarkavri.upchord.download

import android.content.Context
import android.media.MediaDataSource
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import com.serdarkavri.upchord.data.TrackLog
import com.serdarkavri.upchord.playback.smart.AudioDecoder
import de.sciss.jump3r.mp3.BitStream
import de.sciss.jump3r.mp3.GainAnalysis
import de.sciss.jump3r.mp3.ID3Tag
import de.sciss.jump3r.mp3.Lame
import de.sciss.jump3r.mp3.LameGlobalFlags
import de.sciss.jump3r.mp3.Parse
import de.sciss.jump3r.mp3.Presets
import de.sciss.jump3r.mp3.Quantize
import de.sciss.jump3r.mp3.QuantizePVT
import de.sciss.jump3r.mp3.Reservoir
import de.sciss.jump3r.mp3.Takehiro
import de.sciss.jump3r.mp3.VBRTag
import de.sciss.jump3r.mp3.Version
import de.sciss.jump3r.mpg.Common
import de.sciss.jump3r.mpg.Interface
import de.sciss.jump3r.mpg.MPGLib
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import kotlin.coroutines.resume

/**
 * Converts a finished download to the format the listener asked for.
 *
 * The transfer writes whatever the source served — `m4a`, `webm`, `flac` — and
 * this runs afterwards, over the committed file, so a failed conversion leaves
 * the download that already succeeded in place. M4A goes through Media3's
 * Transformer (the platform's own AAC encoder); MP3 through a pure-Java LAME
 * port, because Android has no MP3 encoder and the app's FFmpeg build is
 * decode-only on purpose — see `native/ffmpeg/build.sh`.
 */
internal object Transcoder {

    private const val MP3_BITRATE_KBPS = 192

    /**
     * MPEG-1 Layer III tops out at 48 kHz. A hi-res source above it is left
     * as it came rather than handed to an encoder that cannot take it; the
     * listener keeps a download that plays, in its original container.
     */
    private const val MP3_MAX_SAMPLE_RATE = 48_000

    /**
     * A converted copy of [source] in [format], in the app's cache, or null
     * when the conversion failed. The caller copies it into its own destination
     * and deletes it.
     */
    suspend fun transcode(context: Context, source: Uri, format: DownloadFormat): File? {
        if (!format.converts) return null
        val input = when (source.scheme) {
            "file" -> File(requireNotNull(source.path))
            else -> copyToCache(context, source) ?: return null
        }
        // Transformer's MP4 muxer keys off the path; `.mp4` is the extension
        // it is documented with, and `.m4a` is the same container copied out.
        val tempExtension = if (format == DownloadFormat.M4A) ".mp4" else ".${format.extension}"
        val output = File.createTempFile("upchord-${format.name.lowercase()}", tempExtension, context.cacheDir)
        return try {
            val converted = when (format) {
                DownloadFormat.M4A -> transcodeM4a(context, input, output)
                DownloadFormat.MP3 -> transcodeMp3(input, output)
                DownloadFormat.ORIGINAL -> false
            }
            if (converted) {
                output
            } else {
                output.delete()
                null
            }
        } catch (e: Exception) {
            TrackLog.w("Download", "conversion to ${format.name} failed", e)
            output.delete()
            null
        } finally {
            if (input.absolutePath.startsWith(context.cacheDir.absolutePath)) input.delete()
        }
    }

    private fun copyToCache(context: Context, source: Uri): File? = runCatching {
        val target = File.createTempFile("upchord-source", null, context.cacheDir)
        context.contentResolver.openInputStream(source)?.use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        } ?: error("could not open $source")
        target
    }.getOrNull()

    /**
     * Re-encodes [input] to AAC in an MP4 container. The MP4 muxer keys off
     * the path's extension, so the temp file is `.mp4` even though the
     * published download is `.m4a` — the two are the same container.
     */
    private suspend fun transcodeM4a(context: Context, input: File, output: File): Boolean =
        withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { continuation ->
                val transformer = Transformer.Builder(context)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            if (continuation.isActive) continuation.resume(true)
                        }

                        override fun onError(
                            composition: Composition,
                            exportResult: ExportResult,
                            exportException: ExportException,
                        ) {
                            TrackLog.w("Download", "M4A conversion failed", exportException)
                            if (continuation.isActive) continuation.resume(false)
                        }
                    })
                    .build()
                output.delete()
                val item = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(input)))
                    .setRemoveVideo(true)
                    .build()
                val sequence = EditedMediaItemSequence.Builder(listOf(item)).build()
                val started = runCatching {
                    transformer.start(Composition.Builder(listOf(sequence)).build(), output.path)
                }.isSuccess
                if (started) {
                    continuation.invokeOnCancellation {
                        Handler(Looper.getMainLooper()).post { transformer.cancel() }
                    }
                } else {
                    continuation.resume(false)
                }
            }
        }

    /**
     * Decodes [input] with the platform's own codec (the same one playback
     * uses) and feeds the samples to LAME. A whole track is a long encode, so
     * it runs on the download's own IO thread and holds one chunk at a time.
     */
    private fun transcodeMp3(input: File, output: File): Boolean {
        val source = FileMediaSource(input)
        return try {
            val duration = AudioDecoder.containerDurationSeconds(source) ?: return false
            output.outputStream().use { sink ->
                var encoder: LameMp3Encoder? = null
                try {
                    AudioDecoder.streamRegionStereo16(
                        source = source,
                        startSeconds = 0.0,
                        endSeconds = duration + 0.25,
                    ) { left, right, sampleRate ->
                        require(sampleRate <= MP3_MAX_SAMPLE_RATE) { "$sampleRate Hz is above what MP3 carries" }
                        val active = encoder ?: LameMp3Encoder(sampleRate, MP3_BITRATE_KBPS).also { encoder = it }
                        active.encode(left, right) { bytes, length -> sink.write(bytes, 0, length) }
                    } ?: return false
                    encoder?.flush { bytes, length -> sink.write(bytes, 0, length) }
                } finally {
                    encoder?.close()
                }
            }
            true
        } catch (e: Exception) {
            TrackLog.w("Download", "MP3 encoding failed", e)
            false
        } finally {
            runCatching { source.close() }
        }
    }

    /** The smallest `MediaDataSource` over a file, for [AudioDecoder]. */
    private class FileMediaSource(private val file: File) : MediaDataSource() {
        private val random = RandomAccessFile(file, "r")

        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            random.seek(position)
            return random.read(buffer, offset, size)
        }

        override fun getSize(): Long = random.length()

        override fun close() {
            random.close()
        }
    }

    /**
     * LAME set up the way its own wrapper does, minus `javax.sound.sampled`,
     * which Android does not have: the module graph is wired by hand and the
     * flags set directly. Interleaving is the caller's planar left/right pair,
     * scaled into the fixed-point range `lame_encode_buffer_int` expects.
     */
    private class LameMp3Encoder(sampleRate: Int, bitrateKbps: Int) {

        private val lame = Lame()
        private val flags: LameGlobalFlags

        init {
            val gain = GainAnalysis()
            val bitStream = BitStream()
            val presets = Presets()
            val quantizePvt = QuantizePVT()
            val quantize = Quantize()
            val vbrTag = VBRTag()
            val version = Version()
            val id3 = ID3Tag()
            val reservoir = Reservoir()
            val takehiro = Takehiro()
            val parse = Parse()
            val getAudio = de.sciss.jump3r.mp3.GetAudio()
            val mpg = MPGLib()
            val interface0 = Interface()
            val common = Common()

            lame.setModules(gain, bitStream, presets, quantizePvt, quantize, vbrTag, version, id3, mpg)
            bitStream.setModules(gain, mpg, version, vbrTag)
            id3.setModules(bitStream, version)
            presets.setModules(lame)
            quantize.setModules(bitStream, reservoir, quantizePvt, takehiro)
            quantizePvt.setModules(takehiro, reservoir, lame.enc.psy)
            reservoir.setModules(bitStream)
            takehiro.setModules(quantizePvt)
            vbrTag.setModules(lame, bitStream, version)
            parse.setModules(version, id3, presets)
            getAudio.setModules(parse, mpg)
            mpg.setModules(interface0, common)
            interface0.setModules(vbrTag, common)

            flags = lame.lame_init()
            flags.num_channels = 2
            flags.in_samplerate = sampleRate
            flags.brate = bitrateKbps
            flags.quality = 4
            id3.id3tag_init(flags)
            flags.write_id3tag_automatic = false
            lame.lame_init_params(flags)
        }

        fun encode(left: ShortArray, right: ShortArray, sink: (ByteArray, Int) -> Unit) {
            if (left.isEmpty()) return
            val leftInt = IntArray(left.size) { left[it].toInt() shl 16 }
            val rightInt = IntArray(right.size) { right[it].toInt() shl 16 }
            // LAME's own worst case: 1.25 bytes per sample plus one frame.
            val buffer = ByteArray(left.size * 5 / 4 + 7200)
            val written = lame.lame_encode_buffer_int(flags, leftInt, rightInt, left.size, buffer, 0, buffer.size)
            if (written > 0) sink(buffer, written)
        }

        fun flush(sink: (ByteArray, Int) -> Unit) {
            val buffer = ByteArray(7200)
            val written = lame.lame_encode_flush(flags, buffer, 0, buffer.size)
            if (written > 0) sink(buffer, written)
        }

        fun close() {
            runCatching { lame.lame_close(flags) }
        }
    }
}
