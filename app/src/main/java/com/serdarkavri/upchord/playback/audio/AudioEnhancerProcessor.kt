package com.serdarkavri.upchord.playback.audio

import com.serdarkavri.upchord.data.settings.AppSettings

/**
 * Rust-backed real-time audio enhancer, visualizer, karaoke, audiophile DSP,
 * and AI track forensics stage in [DspChain]:
 * - Read-only Rust AI Track Forensics tap (feeds [AiSongGuard] without modifying samples)
 * - Read-only Rust Live 1024-pt FFT Spectrum & Beat tap (feeds [RustSpectrumFeed])
 * - FFT Karaoke / Vocal Reducer (preserves `<220 Hz` bass and stereo instruments)
 * - AI Clean & Punchy: 48 kHz pure-Rust neural GRU denoiser (nnnoiseless) + punch/clarity
 * - Adaptive dual-band noise reduction, De-crackle/DC blocker, Audio Booster (0..+12 dB)
 * - Audiophile DSP: Bauer/Meier Headphone Crossfeed, Night Mode DRC, Studio FDN Reverb
 *
 * Self-bypasses without modifying any sample when all audio-shaping controls are off,
 * preserving UpChord's bit-exact passthrough guarantee.
 */
class AudioEnhancerProcessor : FloatAudioProcessor {
    private var handle: Long = 0L
    private var aiDetectorHandle: Long = 0L
    private var spectrumHandle: Long = 0L
    private var karaokeHandle: Long = 0L
    private var audiophileHandle: Long = 0L
    private val aiMetrics = IntArray(4)
    private val spectrumOut = FloatArray(RustSpectrumFeed.OUT_LENGTH)
    private var sampleRate: Int = 0
    private var channelCount: Int = 0

    var isActive: Boolean = false
        private set

    override fun configure(sampleRate: Int, channelCount: Int) {
        this.sampleRate = sampleRate
        this.channelCount = channelCount
        if (handle == 0L && RustDsp.available) {
            handle = RustDsp.createEnhancer()
        }
        RustDsp.resetEnhancer(handle, sampleRate)
        if (aiDetectorHandle != 0L) RustDsp.resetAiDetector(aiDetectorHandle, sampleRate)
        if (spectrumHandle != 0L) RustDsp.resetSpectrum(spectrumHandle, sampleRate)
        if (karaokeHandle != 0L) RustDsp.resetKaraoke(karaokeHandle, sampleRate)
        if (audiophileHandle != 0L) RustDsp.resetAudiophile(audiophileHandle, sampleRate)
    }

    /** Called on gapless track transition so AI forensics starts fresh for the incoming song. */
    fun onStreamBoundary() {
        if (aiDetectorHandle != 0L && sampleRate > 0) {
            RustDsp.resetAiDetector(aiDetectorHandle, sampleRate)
        }
    }

    override fun process(block: AudioBlock) {
        val frames = block.frameCount
        if (frames <= 0 || channelCount < 1 || sampleRate <= 0) return

        // 1) Read-only AI song forensics tap (runs before any DSP shaping, never mutates samples).
        if (AppSettings.rustAiBlockEnabled.value && RustDsp.available) {
            if (aiDetectorHandle == 0L) {
                aiDetectorHandle = RustDsp.createAiDetector()
                RustDsp.resetAiDetector(aiDetectorHandle, sampleRate)
            }
            if (RustDsp.feedAiDetectorDetailed(
                    handle = aiDetectorHandle,
                    samples = block.samples,
                    frameCount = frames,
                    channels = channelCount,
                    outMetrics = aiMetrics,
                )
            ) {
                AiSongGuard.publishAudioMetrics(
                    combined = aiMetrics[0],
                    cover = aiMetrics[1],
                    generative = aiMetrics[2],
                    vocalWindows = aiMetrics[3],
                )
            }
        }

        // 2) Read-only Live FFT Spectrum & Beat tap (never mutates samples).
        if (AppSettings.rustLiveSpectrum.value && RustDsp.available) {
            if (spectrumHandle == 0L) {
                spectrumHandle = RustDsp.createSpectrum()
                RustDsp.resetSpectrum(spectrumHandle, sampleRate)
            }
            if (RustDsp.feedSpectrum(spectrumHandle, block.samples, frames, channelCount, spectrumOut)) {
                RustSpectrumFeed.publish(spectrumOut)
            }
        }

        val nr = AppSettings.rustNoiseReduction.value
        val decrackle = AppSettings.rustDeCrackle.value
        val boostDb = AppSettings.rustAudioBoostDb.value.coerceIn(0, 12)
        val aiCleanPunchy = AppSettings.rustAiCleanPunchy.value
        val karaoke = AppSettings.rustKaraokeMode.value
        val crossfeed = AppSettings.rustCrossfeed.value
        val nightMode = AppSettings.rustNightMode.value
        val studioReverb = AppSettings.rustStudioReverb.value

        val enhancerOn = nr || decrackle || aiCleanPunchy || boostDb > 0
        val audiophileOn = crossfeed || nightMode || studioReverb

        if (!enhancerOn && !karaoke && !audiophileOn) {
            isActive = false
            return
        }
        isActive = true

        // 3) FFT Karaoke / Vocal Reducer (stereo only)
        if (karaoke && channelCount >= 2 && RustDsp.available) {
            if (karaokeHandle == 0L) {
                karaokeHandle = RustDsp.createKaraoke()
                RustDsp.resetKaraoke(karaokeHandle, sampleRate)
            }
            RustDsp.processKaraoke(karaokeHandle, block.samples, frames, channelCount)
        }

        // 4) Neural Denoise / Noise Reduction / De-Crackle / Audio Booster
        if (enhancerOn && RustDsp.available) {
            if (handle == 0L) {
                handle = RustDsp.createEnhancer()
                RustDsp.resetEnhancer(handle, sampleRate)
            }
            RustDsp.processEnhancer(
                handle = handle,
                samples = block.samples,
                frameCount = frames,
                channels = channelCount,
                noiseReduction = nr,
                deCrackle = decrackle,
                boostDb = boostDb,
                aiCleanPunchy = aiCleanPunchy,
            )
        }

        // 5) Audiophile DSP (Bauer Crossfeed, Night Mode DRC, Studio FDN Reverb)
        if (audiophileOn && RustDsp.available) {
            if (audiophileHandle == 0L) {
                audiophileHandle = RustDsp.createAudiophile()
                RustDsp.resetAudiophile(audiophileHandle, sampleRate)
            }
            RustDsp.processAudiophile(
                handle = audiophileHandle,
                samples = block.samples,
                frameCount = frames,
                channels = channelCount,
                crossfeed = crossfeed,
                nightMode = nightMode,
                studioReverb = studioReverb,
            )
        }
    }

    override fun flush() {
        RustDsp.resetEnhancer(handle, sampleRate)
        if (aiDetectorHandle != 0L) RustDsp.resetAiDetector(aiDetectorHandle, sampleRate)
        if (spectrumHandle != 0L) RustDsp.resetSpectrum(spectrumHandle, sampleRate)
        if (karaokeHandle != 0L) RustDsp.resetKaraoke(karaokeHandle, sampleRate)
        if (audiophileHandle != 0L) RustDsp.resetAudiophile(audiophileHandle, sampleRate)
        RustSpectrumFeed.reset()
    }

    override fun reset() {
        sampleRate = 0
        channelCount = 0
        isActive = false
        if (handle != 0L) {
            RustDsp.destroyEnhancer(handle)
            handle = 0L
        }
        if (aiDetectorHandle != 0L) {
            RustDsp.destroyAiDetector(aiDetectorHandle)
            aiDetectorHandle = 0L
        }
        if (spectrumHandle != 0L) {
            RustDsp.destroySpectrum(spectrumHandle)
            spectrumHandle = 0L
        }
        if (karaokeHandle != 0L) {
            RustDsp.destroyKaraoke(karaokeHandle)
            karaokeHandle = 0L
        }
        if (audiophileHandle != 0L) {
            RustDsp.destroyAudiophile(audiophileHandle)
            audiophileHandle = 0L
        }
        RustSpectrumFeed.reset()
    }
}
