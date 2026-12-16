package com.serdarkavri.upchord.playback

import com.serdarkavri.upchord.playback.audio.AudioBlock
import kotlin.math.abs
import kotlin.math.exp

/**
 * Loudness normalization, applied inside one player's own DSP chain, plus the
 * peak limiter that keeps the result — and a crossfade built on it — from
 * clipping.
 *
 * ## Why per player, not a session effect
 *
 * This used to be a single platform `LoudnessEnhancer` on the audio session
 * both players share. One effect means one gain, so at every crossfade the
 * outgoing track was re-levelled to the *incoming* track's figure the moment
 * the blend began: a quiet-mastered song leaving was suddenly boosted, a loud
 * one suddenly ducked, for the whole length of the overlap. Here each player
 * carries its own track's gain, so the two sides of a blend are each levelled
 * for the song they are actually playing.
 *
 * ## Which track
 *
 * The gain is read lazily through [gainFor] on the audio thread rather than
 * pushed in as a number. A YouTube figure often resolves a few seconds after
 * the track starts (the substitute lookup wins the race), and a pushed value
 * needed a retry timer to pick it up; a lazy read picks it up on the next
 * block, glided rather than stepped.
 *
 * [mediaId] is the track this chain is processing. At a gapless boundary the
 * sink calls [onStreamBoundary], which promotes [nextMediaId] at the exact
 * sample the new track begins — the service's own track-change callback
 * fires when the track becomes *audible*, which is an AudioTrack buffer too
 * late for a chain that runs ahead of the speaker.
 *
 * ## The limiter
 *
 * Only engages when a positive normalization gain could push a track past
 * full scale, or while [holdLimiter] says an earlier stage — the equaliser,
 * whose make-up only takes back half of a boost — could have. Instant attack,
 * a smooth release, no lookahead — a peak catcher for the odd over, not a
 * mastering limiter, and never asked to do more than that.
 *
 * It is here rather than in the equaliser because this is the last stage:
 * an EQ boost that normalization then turns down was never an over, and
 * limiting it on the way through would have squashed it for nothing.
 *
 * ## Blend trim
 *
 * [setBlendTrim] is what the crossfade drives, and it is a plain gain, not a
 * lower limiter ceiling. Two tracks faded equal-power sum to more than either
 * alone — up to 1.41 at the midpoint — so a little headroom is taken off both
 * while they overlap. It was first done by limiting each side's peaks to
 * `1 / (inGain + outGain)`, which on modern masters (peaking near 0 dBFS
 * almost continuously) meant limiting both songs by 3 dB for the whole blend:
 * audible pumping and grit, heard as the two songs clashing. A smooth trim of
 * `1 / sqrt(inGain + outGain)` costs at most 1.5 dB at the midpoint, keeps
 * the sum's peaks within 1.19 — rare enough to leave to the mixer — and
 * changes no waveform's shape.
 */
class LoudnessProcessor {

    /** Linear gain for a media id: 1 when unknown or normalization is off. Must be thread-safe. */
    @Volatile
    var gainFor: (String) -> Float = { 1f }

    /** The track this chain is currently processing. */
    @Volatile
    var mediaId: String? = null

    /** The track that follows [mediaId] gaplessly on this player, if any. */
    @Volatile
    var nextMediaId: String? = null

    @Volatile
    private var trimTarget = 1f

    /**
     * Keeps the limiter running even with no gain of this stage's own to
     * apply. Set by [com.serdarkavri.upchord.playback.audio.DspChain] before every
     * block, on the audio thread, from whether the equaliser is shaping it.
     */
    var holdLimiter = false

    private var sampleRate = 0
    private var channelCount = 0
    private var currentGain = 1f
    private var currentTrim = 1f
    private val limiter = TruePeakLimiter()
    private var limiterPeaks = FloatArray(0)
    private var glideCoef = 1f

    /** Set by anything that breaks continuity, so the next block jumps rather than glides. */
    @Volatile
    private var snap = true

    /** Points this chain at a track, and the one after it. Called from the app thread. */
    fun track(mediaId: String?, nextMediaId: String?) {
        this.mediaId = mediaId
        this.nextMediaId = nextMediaId
    }

    /**
     * Headroom taken off this track while it overlaps another: 1 between
     * transitions, a little lower during one. Glided on the audio thread.
     */
    fun setBlendTrim(value: Float) {
        trimTarget = value.coerceIn(MIN_TRIM, 1f)
    }

    fun onStreamBoundary() {
        nextMediaId?.let { mediaId = it }
        snap = true
    }

    fun configure(sampleRate: Int, channelCount: Int) {
        this.sampleRate = sampleRate
        this.channelCount = channelCount
        glideCoef = coefficient(GLIDE_SECONDS, sampleRate)
        limiter.configure(sampleRate)
        if (limiterPeaks.size < DEFAULT_PEAK_FRAMES) limiterPeaks = FloatArray(DEFAULT_PEAK_FRAMES)
        snap = true
    }

    fun flush() {
        limiter.reset()
        snap = true
    }

    fun reset() {
        sampleRate = 0
        channelCount = 0
        limiter.reset()
        snap = true
    }

    fun process(block: AudioBlock) {
        val frames = block.frameCount
        val channels = channelCount
        if (frames == 0 || channels < 1 || sampleRate <= 0) return

        val targetGain = targetGain()
        val targetTrim = trimTarget
        if (snap) {
            currentGain = targetGain
            currentTrim = targetTrim
            snap = false
        }
        // Parked: nothing to scale and nothing that could clip. Returning before
        // touching a sample keeps the chain bit-exact while normalization is off
        // or the track happens to need no correction.
        //
        // The limiter only has to have *mostly* let go, not all the way: a
        // master that itself peaks a hair past the ceiling would otherwise hold
        // it a fraction under unity for the rest of the track, and the chain
        // would never be bit-exact again after the EQ or normalization was
        // switched off.
        if (!holdLimiter && targetGain == 1f && targetTrim >= 1f &&
            abs(currentGain - 1f) < SETTLED && currentTrim >= 1f - SETTLED &&
            limiter.reduction >= PARK_REDUCTION
        ) {
            currentGain = 1f
            currentTrim = 1f
            limiter.reset()
            return
        }

        val samples = block.samples
        // The reconstruction needs its neighbours still dry, so every peak is
        // taken before a single sample is scaled.
        if (limiterPeaks.size < frames) limiterPeaks = FloatArray(frames)
        limiter.peaksForBlock(samples, frames, channels, limiterPeaks)

        var gain = currentGain
        var trim = currentTrim
        var index = 0
        for (frame in 0 until frames) {
            gain += (targetGain - gain) * glideCoef
            trim += (targetTrim - trim) * glideCoef
            val scale = gain * trim
            // The peaks are the input's; this stage's gain is put on top, or a
            // +3 dB normalization would be invisible to the peak it creates.
            val applied = scale * limiter.gainFor(limiterPeaks[frame] * scale)
            for (channel in 0 until channels) {
                samples[index + channel] *= applied
            }
            index += channels
        }
        currentGain = gain
        currentTrim = trim
    }

    private fun targetGain(): Float = mediaId?.let { runCatching { gainFor(it) }.getOrNull() } ?: 1f

    private fun coefficient(seconds: Double, rate: Int): Float =
        if (rate <= 0) 1f else (1.0 - exp(-1.0 / (seconds * rate))).toFloat()

    companion object {
        /** Never let a trim request take more than 6 dB off a track. */
        private const val MIN_TRIM = 0.5f

        /** Time constant for gain and trim changes: long enough not to zipper. */
        private const val GLIDE_SECONDS = 0.04

        private const val SETTLED = 1e-4f

        /** Peaks for one block, allocated when the chain configures. */
        private const val DEFAULT_PEAK_FRAMES = 4_096

        /** Little enough reduction left (about 0.25 dB) to drop it outright when parking. */
        private const val PARK_REDUCTION = 0.97f
    }
}
