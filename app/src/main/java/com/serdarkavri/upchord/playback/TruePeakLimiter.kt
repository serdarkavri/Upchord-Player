package com.serdarkavri.upchord.playback

import com.serdarkavri.upchord.playback.audio.RustDsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * The chain's last catch, looking between samples rather than only at them.
 *
 * A full-scale master can have its true peak in the gap between two samples:
 * a 44.1 kHz tone at a quarter of the sample rate, sampled at 45°, shows a
 * sample peak of 0.707 for a waveform that actually reaches 1.0. A limiter
 * that only reads |sample| therefore passes inter-sample overs, which a DAC's
 * reconstruction filter turns into clipping in the analogue domain.
 *
 * The waveform is reconstructed at four phases with a 16-tap windowed-sinc
 * interpolator — the same band-limited reconstruction a DAC performs, at a
 * fraction of its rate. That is accurate enough to catch an fs/4 tone, costs
 * around a hundred multiplies per frame, adds no latency and allocates
 * nothing.
 *
 * Instant attack, smooth release, channels linked: a peak catcher, not a
 * mastering limiter. [CEILING] matches [LoudnessProcessor]'s so float and
 * 16-bit paths round the same way.
 */
class TruePeakLimiter {

    private var releaseCoef = 1f

    var reduction: Float = 1f
        private set

    fun configure(sampleRate: Int) {
        releaseCoef = if (sampleRate <= 0) {
            1f
        } else {
            (1.0 - exp(-1.0 / (RELEASE_SECONDS * sampleRate))).toFloat()
        }
        reduction = 1f
    }

    fun reset() {
        reduction = 1f
    }

    /**
     * The reconstructed peak of frame [index], without changing the limiter's
     * state. Callers that apply a gain before this stage multiply the result by
     * that gain themselves.
     */
    fun peakFor(samples: FloatArray, frameCount: Int, channels: Int, index: Int): Float {
        if (frameCount <= 0 || channels <= 0) return 0f
        val last = frameCount - 1
        var peak = 0f
        for (channel in 0 until channels) {
            val sample = abs(samples[index * channels + channel])
            if (sample > peak) peak = sample
            for (phase in 1 until OVERSAMPLE) {
                val row = phase * TAPS
                var value = 0f
                for (tap in 0 until TAPS) {
                    val frame = (index + FIRST_TAP + tap).coerceIn(0, last)
                    value += TABLE[row + tap] * samples[frame * channels + channel]
                }
                val magnitude = abs(value)
                if (magnitude > peak) peak = magnitude
            }
        }
        return peak
    }

    /**
     * Reconstructs the true peak for every frame in [samples] and writes the
     * result into [outPeaks]. Uses the native Rust kernel on Android when
     * loaded, falling back to [peakFor] on JVM tests.
     */
    fun peaksForBlock(samples: FloatArray, frameCount: Int, channels: Int, outPeaks: FloatArray) {
        if (frameCount <= 0 || channels <= 0) return
        if (RustDsp.truePeakBlock(samples, frameCount, channels, outPeaks)) return
        for (frame in 0 until frameCount) {
            outPeaks[frame] = peakFor(samples, frameCount, channels, frame)
        }
    }

    /** The limiter's gain for an already-reconstructed peak. */
    fun gainFor(peak: Float): Float {
        val wanted = if (peak > CEILING) CEILING / peak else 1f
        reduction = if (wanted < reduction) wanted else reduction + (wanted - reduction) * releaseCoef
        return reduction
    }

    /**
     * What to multiply frame [index] by.
     *
     * [samples] is the interleaved block being processed. Frames outside it are
     * clamped to the nearest edge, so the last few frames of a block are judged
     * without the next block's first samples — a boundary the length of an
     * audio block makes inaudible.
     */
    fun gainFor(samples: FloatArray, frameCount: Int, channels: Int, index: Int): Float =
        gainFor(peakFor(samples, frameCount, channels, index))

    companion object {
        /** Just under full scale, matching `LoudnessProcessor` and `PeakLimiter`. */
        const val CEILING = 0.985f

        /** How quickly it lets go after a peak. */
        private const val RELEASE_SECONDS = 0.08

        /** Four phases between each pair of samples. */
        private const val OVERSAMPLE = 4

        /** Eight samples either side of the one being reconstructed. */
        private const val TAPS = 16
        private const val FIRST_TAP = -(TAPS / 2 - 1)

        /**
         * Interpolation coefficients, one row per phase, each phase normalised
         * to unity DC so the reconstruction changes a level only by what lies
         * between the samples.
         */
        private val TABLE: FloatArray = buildTable()

        private fun buildTable(): FloatArray {
            val table = DoubleArray(OVERSAMPLE * TAPS)
            for (phase in 0 until OVERSAMPLE) {
                val t = phase.toDouble() / OVERSAMPLE
                var sum = 0.0
                for (tap in 0 until TAPS) {
                    val k = FIRST_TAP + tap
                    val distance = t - k
                    val sinc = if (distance == 0.0) 1.0 else sin(PI * distance) / (PI * distance)
                    val window = 0.5 - 0.5 * cos(2.0 * PI * (tap + 0.5) / TAPS)
                    val coefficient = sinc * window
                    table[phase * TAPS + tap] = coefficient
                    sum += coefficient
                }
                for (tap in 0 until TAPS) table[phase * TAPS + tap] /= sum
            }
            return FloatArray(table.size) { table[it].toFloat() }
        }
    }
}
