package com.serdarkavri.upchord.playback.audio

import android.util.Log
import com.serdarkavri.upchord.data.DebugLog

/**
 * Native Rust DSP bridge (`libupchord_dsp.so`).
 *
 * Accelerates:
 * 1) 4x oversampled 16-tap windowed-sinc true-peak detection
 * 2) Trapezoidal State-Variable Filter equalizer sub-blocks
 * 3) Stateful Audio Enhancer (AI Neural Clean & Punchy, Noise Reduction, De-Crackle/DC Blocker, Audio Booster)
 * 4) Real-time AI Track Forensics Analyzer (spectral & micro-dynamic AI content detector)
 *
 * Falls back transparently to Kotlin when the native library is absent (e.g. JVM unit tests).
 */
internal object RustDsp {
    private const val TAG = "RustDsp"

    val available: Boolean = runCatching {
        System.loadLibrary("upchord_dsp")
        true
    }.getOrElse { error ->
        Log.d(TAG, "libupchord_dsp unavailable, using Kotlin fallback: ${error.message}")
        DebugLog.d(TAG, "libupchord_dsp unavailable, using Kotlin fallback")
        false
    }

    val version: String? = if (available) {
        runCatching { nativeVersion() }.getOrNull().also { ver ->
            DebugLog.d(TAG, "libupchord_dsp loaded (${ver ?: "unknown"})")
        }
    } else {
        null
    }

    fun logHeaderLine(
        noiseReduction: Boolean,
        deCrackle: Boolean,
        boostDb: Int,
        aiCleanPunchy: Boolean = false,
        aiBlock: Boolean = false,
        liveSpectrum: Boolean = false,
        resampler: Boolean = false,
        karaoke: Boolean = false,
        crossfeed: Boolean = false,
        nightMode: Boolean = false,
        studioReverb: Boolean = false,
    ): String {
        val engine = if (available) (version ?: "native") else "kotlin-fallback"
        return "rustDsp: loaded=$available ($engine) | ai=$aiCleanPunchy | aiBlock=$aiBlock | spectrum=$liveSpectrum | resampler=$resampler | karaoke=$karaoke | crossfeed=$crossfeed | night=$nightMode | reverb=$studioReverb | nr=$noiseReduction | decrackle=$deCrackle | boost=+${boostDb}dB"
    }

    fun truePeakBlock(
        samples: FloatArray,
        frameCount: Int,
        channels: Int,
        outPeaks: FloatArray,
    ): Boolean {
        if (!available || frameCount <= 0 || channels <= 0) return false
        return nativeTruePeakBlock(samples, frameCount, channels, outPeaks)
    }

    @Suppress("LongParameterList")
    fun eqSvfSubBlock(
        samples: FloatArray,
        frameOffset: Int,
        subBlock: Int,
        channels: Int,
        totalSlots: Int,
        activeSlots: IntArray,
        activeCount: Int,
        coeffA1: FloatArray,
        coeffA2: FloatArray,
        coeffA3: FloatArray,
        mixInput: FloatArray,
        mixBand: FloatArray,
        mixLow: FloatArray,
        state: FloatArray,
        channelGain: FloatArray,
    ): Boolean {
        if (!available || subBlock <= 0 || channels <= 0) return false
        return nativeEqSvfSubBlock(
            samples, frameOffset, subBlock, channels, totalSlots,
            activeSlots, activeCount, coeffA1, coeffA2, coeffA3,
            mixInput, mixBand, mixLow, state, channelGain,
        )
    }

    fun createEnhancer(): Long = if (available) nativeEnhancerCreate() else 0L

    fun destroyEnhancer(handle: Long) {
        if (available && handle != 0L) nativeEnhancerDestroy(handle)
    }

    fun resetEnhancer(handle: Long, sampleRate: Int) {
        if (available && handle != 0L) nativeEnhancerReset(handle, sampleRate)
    }

    @Suppress("LongParameterList")
    fun processEnhancer(
        handle: Long,
        samples: FloatArray,
        frameCount: Int,
        channels: Int,
        noiseReduction: Boolean,
        deCrackle: Boolean,
        boostDb: Int,
        aiCleanPunchy: Boolean,
    ): Boolean {
        if (!available || handle == 0L || frameCount <= 0 || channels <= 0) return false
        return nativeEnhancerProcess(
            handle,
            samples,
            frameCount,
            channels,
            noiseReduction,
            deCrackle,
            boostDb,
            aiCleanPunchy,
        )
    }

    fun createAiDetector(): Long = if (available) nativeAiDetectorCreate() else 0L

    fun destroyAiDetector(handle: Long) {
        if (available && handle != 0L) nativeAiDetectorDestroy(handle)
    }

    fun resetAiDetector(handle: Long, sampleRate: Int) {
        if (available && handle != 0L) nativeAiDetectorReset(handle, sampleRate)
    }

    fun feedAiDetector(
        handle: Long,
        samples: FloatArray,
        frameCount: Int,
        channels: Int,
    ): Int {
        if (!available || handle == 0L || frameCount <= 0 || channels <= 0) return -1
        return nativeAiDetectorFeed(handle, samples, frameCount, channels)
    }

    /**
     * Feeds PCM into the Rust 1024-pt FFT AI & AI Cover forensics analyzer and writes:
     * `[0] = combinedScore`, `[1] = coverScore`, `[2] = genScore`, `[3] = vocalWindows`.
     */
    fun feedAiDetectorDetailed(
        handle: Long,
        samples: FloatArray,
        frameCount: Int,
        channels: Int,
        outMetrics: IntArray,
    ): Boolean {
        if (!available || handle == 0L || frameCount <= 0 || channels <= 0 || outMetrics.size < 4) return false
        return nativeAiDetectorFeedDetailed(handle, samples, frameCount, channels, outMetrics)
    }

    // ---- Live FFT Spectrum & Beat Energy ----

    fun createSpectrum(): Long = if (available) nativeSpectrumCreate() else 0L

    fun destroySpectrum(handle: Long) {
        if (available && handle != 0L) nativeSpectrumDestroy(handle)
    }

    fun resetSpectrum(handle: Long, sampleRate: Int) {
        if (available && handle != 0L) nativeSpectrumReset(handle, sampleRate)
    }

    fun feedSpectrum(
        handle: Long,
        samples: FloatArray,
        frameCount: Int,
        channels: Int,
        outBands: FloatArray,
    ): Boolean {
        if (!available || handle == 0L || frameCount <= 0 || channels <= 0 || outBands.size < RustSpectrumFeed.OUT_LENGTH) {
            return false
        }
        return nativeSpectrumFeed(handle, samples, frameCount, channels, outBands)
    }

    // ---- NEON SIMD 128-Tap Polyphase Resampler ----

    fun createResampler(
        inputRate: Int,
        outputRate: Int,
        channels: Int,
        maxInputFrames: Int,
    ): Long = if (available) nativeResamplerCreate(inputRate, outputRate, channels, maxInputFrames) else 0L

    fun destroyResampler(handle: Long) {
        if (available && handle != 0L) nativeResamplerDestroy(handle)
    }

    fun resetResampler(handle: Long) {
        if (available && handle != 0L) nativeResamplerReset(handle)
    }

    fun processResampler(
        handle: Long,
        inSamples: FloatArray,
        inFrames: Int,
        channels: Int,
        outSamples: FloatArray,
        outCapacityFrames: Int,
    ): Int {
        if (!available || handle == 0L || channels <= 0 || outCapacityFrames <= 0) return -1
        return nativeResamplerProcess(handle, inSamples, inFrames, channels, outSamples, outCapacityFrames)
    }

    fun flushResampler(
        handle: Long,
        channels: Int,
        outSamples: FloatArray,
        outCapacityFrames: Int,
    ): Int {
        if (!available || handle == 0L || channels <= 0 || outCapacityFrames <= 0) return -1
        return nativeResamplerFlush(handle, channels, outSamples, outCapacityFrames)
    }

    // ---- FFT Karaoke / Vocal Reducer ----

    fun createKaraoke(): Long = if (available) nativeKaraokeCreate() else 0L

    fun destroyKaraoke(handle: Long) {
        if (available && handle != 0L) nativeKaraokeDestroy(handle)
    }

    fun resetKaraoke(handle: Long, sampleRate: Int) {
        if (available && handle != 0L) nativeKaraokeReset(handle, sampleRate)
    }

    fun processKaraoke(
        handle: Long,
        samples: FloatArray,
        frameCount: Int,
        channels: Int,
    ): Boolean {
        if (!available || handle == 0L || frameCount <= 0 || channels < 2) return false
        return nativeKaraokeProcess(handle, samples, frameCount, channels)
    }

    // ---- Audiophile DSP (Crossfeed, Night Mode, Studio Reverb) ----

    fun createAudiophile(): Long = if (available) nativeAudiophileCreate() else 0L

    fun destroyAudiophile(handle: Long) {
        if (available && handle != 0L) nativeAudiophileDestroy(handle)
    }

    fun resetAudiophile(handle: Long, sampleRate: Int) {
        if (available && handle != 0L) nativeAudiophileReset(handle, sampleRate)
    }

    fun processAudiophile(
        handle: Long,
        samples: FloatArray,
        frameCount: Int,
        channels: Int,
        crossfeed: Boolean,
        nightMode: Boolean,
        studioReverb: Boolean,
    ): Boolean {
        if (!available || handle == 0L || frameCount <= 0 || channels <= 0) return false
        return nativeAudiophileProcess(handle, samples, frameCount, channels, crossfeed, nightMode, studioReverb)
    }

    fun encodeBeamPacket(
        videoId: String,
        title: String,
        artist: String,
        artworkUrl: String,
        positionMs: Long,
        localEndpoint: String = "",
    ): ByteArray? {
        if (available) {
            return runCatching {
                nativeBeamEncode(videoId, title, artist, artworkUrl, positionMs, localEndpoint)
            }.getOrNull()
        }
        val flags = if (localEndpoint.isBlank()) 0 else 1
        return "$flags\u001F$positionMs\u001F$videoId\u001F$title\u001F$artist\u001F$artworkUrl\u001F$localEndpoint"
            .toByteArray(Charsets.UTF_8)
    }

    fun decodeBeamPacket(packet: ByteArray): String? {
        if (packet.isEmpty()) return null
        if (available) {
            return runCatching { nativeBeamDecode(packet) }.getOrNull()
        }
        return packet.toString(Charsets.UTF_8)
    }

    @JvmStatic
    private external fun nativeTruePeakBlock(
        samples: FloatArray,
        frameCount: Int,
        channels: Int,
        outPeaks: FloatArray,
    ): Boolean

    @JvmStatic
    private external fun nativeEqSvfSubBlock(
        samples: FloatArray,
        frameOffset: Int,
        subBlock: Int,
        channels: Int,
        totalSlots: Int,
        activeSlots: IntArray,
        activeCount: Int,
        coeffA1: FloatArray,
        coeffA2: FloatArray,
        coeffA3: FloatArray,
        mixInput: FloatArray,
        mixBand: FloatArray,
        mixLow: FloatArray,
        state: FloatArray,
        channelGain: FloatArray,
    ): Boolean

    @JvmStatic
    private external fun nativeEnhancerCreate(): Long

    @JvmStatic
    private external fun nativeEnhancerDestroy(handle: Long)

    @JvmStatic
    private external fun nativeEnhancerReset(handle: Long, sampleRate: Int)

    @JvmStatic
    private external fun nativeEnhancerProcess(
        handle: Long,
        samples: FloatArray,
        frameCount: Int,
        channels: Int,
        noiseReduction: Boolean,
        deCrackle: Boolean,
        boostDb: Int,
        aiCleanPunchy: Boolean,
    ): Boolean

    @JvmStatic
    private external fun nativeAiDetectorCreate(): Long

    @JvmStatic
    private external fun nativeAiDetectorDestroy(handle: Long)

    @JvmStatic
    private external fun nativeAiDetectorReset(handle: Long, sampleRate: Int)

    @JvmStatic
    private external fun nativeAiDetectorFeed(
        handle: Long,
        samples: FloatArray,
        frameCount: Int,
        channels: Int,
    ): Int

    @JvmStatic
    private external fun nativeAiDetectorFeedDetailed(
        handle: Long,
        samples: FloatArray,
        frameCount: Int,
        channels: Int,
        outMetrics: IntArray,
    ): Boolean

    @JvmStatic
    private external fun nativeSpectrumCreate(): Long

    @JvmStatic
    private external fun nativeSpectrumDestroy(handle: Long)

    @JvmStatic
    private external fun nativeSpectrumReset(handle: Long, sampleRate: Int)

    @JvmStatic
    private external fun nativeSpectrumFeed(
        handle: Long,
        samples: FloatArray,
        frameCount: Int,
        channels: Int,
        outBands: FloatArray,
    ): Boolean

    @JvmStatic
    private external fun nativeResamplerCreate(
        inputRate: Int,
        outputRate: Int,
        channels: Int,
        maxInputFrames: Int,
    ): Long

    @JvmStatic
    private external fun nativeResamplerDestroy(handle: Long)

    @JvmStatic
    private external fun nativeResamplerReset(handle: Long)

    @JvmStatic
    private external fun nativeResamplerProcess(
        handle: Long,
        inSamples: FloatArray,
        inFrames: Int,
        channels: Int,
        outSamples: FloatArray,
        outCapacityFrames: Int,
    ): Int

    @JvmStatic
    private external fun nativeResamplerFlush(
        handle: Long,
        channels: Int,
        outSamples: FloatArray,
        outCapacityFrames: Int,
    ): Int

    @JvmStatic
    private external fun nativeKaraokeCreate(): Long

    @JvmStatic
    private external fun nativeKaraokeDestroy(handle: Long)

    @JvmStatic
    private external fun nativeKaraokeReset(handle: Long, sampleRate: Int)

    @JvmStatic
    private external fun nativeKaraokeProcess(
        handle: Long,
        samples: FloatArray,
        frameCount: Int,
        channels: Int,
    ): Boolean

    @JvmStatic
    private external fun nativeAudiophileCreate(): Long

    @JvmStatic
    private external fun nativeAudiophileDestroy(handle: Long)

    @JvmStatic
    private external fun nativeAudiophileReset(handle: Long, sampleRate: Int)

    @JvmStatic
    private external fun nativeAudiophileProcess(
        handle: Long,
        samples: FloatArray,
        frameCount: Int,
        channels: Int,
        crossfeed: Boolean,
        nightMode: Boolean,
        studioReverb: Boolean,
    ): Boolean


    fun aiLyricsTranscribeChunk(
        modelPath: String,
        samples: FloatArray,
        sampleRate: Int,
        channels: Int,
        chunkOffsetMs: Long,
        languageCode: String = "auto",
    ): String? {
        if (!available || samples.isEmpty() || modelPath.isBlank()) return null
        return runCatching {
            nativeAiLyricsTranscribeChunk(
                modelPath = modelPath,
                samples = samples,
                sampleRate = sampleRate,
                channels = channels,
                chunkOffsetMs = chunkOffsetMs,
                languageCode = languageCode,
            )
        }.getOrNull()
    }

    fun aiLyricsClearModel() {
        if (!available) return
        runCatching { nativeAiLyricsClearModel() }
    }

    @JvmStatic
    private external fun nativeBeamEncode(
        videoId: String,
        title: String,
        artist: String,
        artworkUrl: String,
        positionMs: Long,
        localEndpoint: String,
    ): ByteArray?

    @JvmStatic
    private external fun nativeBeamDecode(packet: ByteArray): String?



    data class ShazamMatch(
        val trackId: String,
        val offsetMs: Long,
        val score: Int,
        val confidence: Float,
    )

    fun shazamIndexTrack(
        trackId: String,
        samples: FloatArray,
        sampleRate: Int,
        channels: Int,
    ): Int {
        if (!available || trackId.isBlank() || samples.isEmpty()) return 0
        return runCatching {
            nativeShazamIndexTrack(trackId, samples, sampleRate, channels)
        }.getOrDefault(0)
    }

    fun shazamHasTrack(trackId: String): Boolean {
        if (!available || trackId.isBlank()) return false
        return runCatching { nativeShazamHasTrack(trackId) }.getOrDefault(false)
    }

    fun shazamMatchSnippet(
        samples: FloatArray,
        sampleRate: Int,
        channels: Int,
    ): ShazamMatch? {
        if (!available || samples.isEmpty()) return null
        val raw = runCatching {
            nativeShazamMatchSnippet(samples, sampleRate, channels)
        }.getOrNull() ?: return null
        val parts = raw.split('\t')
        if (parts.size < 4) return null
        return ShazamMatch(
            trackId = parts[0],
            offsetMs = parts[1].toLongOrNull() ?: 0L,
            score = parts[2].toIntOrNull() ?: 0,
            confidence = parts[3].toFloatOrNull() ?: 0f,
        )
    }

    fun shazamBuildSignature(
        samples: FloatArray,
        sampleRate: Int,
        channels: Int,
    ): String? {
        if (!available || samples.isEmpty()) return null
        return runCatching {
            nativeShazamBuildSignature(samples, sampleRate, channels)
        }.getOrNull()
    }

    fun shazamSaveIndex(path: String): Boolean {
        if (!available || path.isBlank()) return false
        return runCatching { nativeShazamSaveIndex(path) }.getOrDefault(false)
    }

    fun shazamLoadIndex(path: String): Int {
        if (!available || path.isBlank()) return -1
        return runCatching { nativeShazamLoadIndex(path) }.getOrDefault(-1)
    }

    fun shazamIndexCount(): Int {
        if (!available) return 0
        return runCatching { nativeShazamIndexCount() }.getOrDefault(0)
    }

    @JvmStatic
    private external fun nativeAiLyricsTranscribeChunk(
        modelPath: String,
        samples: FloatArray,
        sampleRate: Int,
        channels: Int,
        chunkOffsetMs: Long,
        languageCode: String,
    ): String?

    @JvmStatic
    private external fun nativeAiLyricsClearModel()


    @JvmStatic
    private external fun nativeShazamIndexTrack(
        trackId: String,
        samples: FloatArray,
        sampleRate: Int,
        channels: Int,
    ): Int

    @JvmStatic
    private external fun nativeShazamHasTrack(trackId: String): Boolean

    @JvmStatic
    private external fun nativeShazamMatchSnippet(
        samples: FloatArray,
        sampleRate: Int,
        channels: Int,
    ): String?

    @JvmStatic
    private external fun nativeShazamBuildSignature(
        samples: FloatArray,
        sampleRate: Int,
        channels: Int,
    ): String?

    @JvmStatic
    private external fun nativeShazamSaveIndex(path: String): Boolean

    @JvmStatic
    private external fun nativeShazamLoadIndex(path: String): Int

    @JvmStatic
    private external fun nativeShazamIndexCount(): Int

    @JvmStatic
    private external fun nativeVersion(): String
}
