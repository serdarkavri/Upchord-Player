package com.serdarkavri.upchord.playback.audio

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Rational-ratio windowed-sinc resampling, block in and block out, with state.
 *
 * Same kernel as the limited-DAC path in `DacFormatConverter`: 64 zero
 * crossings, a Kaiser window at about 100 dB of stopband, and each phase
 * normalised so it passes DC at unity. That is the quality a phone can afford
 * per sample; the system mixer's own filter is the cheaper one this replaces.
 *
 * Output is not one frame in, one frame out. [process] may return fewer frames
 * for the first block — the filter is centred on the first input sample and
 * needs its window filled — and the caller carries the leftover to the next
 * block. [flush] drains the tail at end of stream.
 */
class StreamingResampler(
    inputRate: Int,
    outputRate: Int,
    private val channels: Int,
    maxInputFrames: Int,
    useRust: Boolean = false,
) {
    init {
        require(inputRate > 0 && outputRate > 0) { "Rates must be positive" }
        require(channels > 0) { "Channels must be positive" }
        require(maxInputFrames > 0) { "maxInputFrames must be positive" }
    }

    private var rustHandle: Long = if (useRust && RustDsp.available) {
        RustDsp.createResampler(inputRate, outputRate, channels, maxInputFrames)
    } else {
        0L
    }

    private val divisor = gcd(inputRate, outputRate)
    private val upFactor = outputRate / divisor
    private val downFactor = inputRate / divisor

    private val halfTaps = ceil(ZERO_CROSSINGS * max(1.0, downFactor.toDouble() / upFactor)).toInt()
    private val taps = halfTaps * 2
    private val table: FloatArray by lazy { buildTable() }

    /** Interleaved history; frames from [start] are the ones the next output reads. */
    private val history: FloatArray by lazy { FloatArray((taps + maxInputFrames + 8) * channels) }
    private var filled = halfTaps - 1
    private var start = 0
    private var phase = 0

    private val ready: Boolean get() = start + taps <= filled

    fun process(input: AudioBlock, output: AudioBlock): Int {
        output.reset(0)
        val handle = rustHandle
        if (handle != 0L) {
            val produced = RustDsp.processResampler(
                handle = handle,
                inSamples = input.samples,
                inFrames = input.frameCount,
                channels = channels,
                outSamples = output.samples,
                outCapacityFrames = output.capacityFrames,
            )
            if (produced >= 0) {
                output.reset(produced)
                return produced
            }
        }
        var out = 0

        // Anything the previous block could not fit goes first.
        while (ready && out < output.capacityFrames) {
            pull(output.samples, out * channels)
            out++
        }
        for (frame in 0 until input.frameCount) {
            append(input.samples, frame * channels)
            while (ready && out < output.capacityFrames) {
                pull(output.samples, out * channels)
                out++
            }
        }
        output.reset(out)
        return out
    }

    /** Pushes silence through the window and returns the frames still owed. */
    fun flush(output: AudioBlock): Int {
        output.reset(0)
        val handle = rustHandle
        if (handle != 0L) {
            val produced = RustDsp.flushResampler(
                handle = handle,
                channels = channels,
                outSamples = output.samples,
                outCapacityFrames = output.capacityFrames,
            )
            if (produced >= 0) {
                output.reset(produced)
                return produced
            }
        }
        var out = 0
        repeat(halfTaps + 1) {
            appendSilence()
            while (ready && out < output.capacityFrames) {
                pull(output.samples, out * channels)
                out++
            }
        }
        while (ready && out < output.capacityFrames) {
            pull(output.samples, out * channels)
            out++
        }
        output.reset(out)
        return out
    }

    fun reset() {
        val handle = rustHandle
        if (handle != 0L) {
            RustDsp.resetResampler(handle)
            return
        }
        history.fill(0f)
        filled = halfTaps - 1
        start = 0
        phase = 0
    }

    fun close() {
        val handle = rustHandle
        if (handle != 0L) {
            rustHandle = 0L
            RustDsp.destroyResampler(handle)
        }
    }

    private fun append(samples: FloatArray, offset: Int) {
        makeRoom()
        samples.copyInto(history, filled * channels, offset, offset + channels)
        filled++
    }

    private fun appendSilence() {
        makeRoom()
        history.fill(0f, filled * channels, (filled + 1) * channels)
        filled++
    }

    private fun makeRoom() {
        if ((filled + 1) * channels <= history.size) return
        history.copyInto(history, 0, start * channels, filled * channels)
        filled -= start
        start = 0
    }

    private fun pull(into: FloatArray, offset: Int) {
        val row = phase * taps
        for (channel in 0 until channels) {
            var sum = 0f
            var at = start * channels + channel
            for (tap in 0 until taps) {
                sum += table[row + tap] * history[at]
                at += channels
            }
            into[offset + channel] = sum
        }
        phase += downFactor
        start += phase / upFactor
        phase %= upFactor
    }

    private fun buildTable(): FloatArray {
        val result = DoubleArray(upFactor * taps)
        val cutoff = 0.5 * CUTOFF * min(1.0, upFactor.toDouble() / downFactor)
        val windowDivisor = besselI0(KAISER_BETA)
        for (row in 0 until upFactor) {
            val phaseOffset = row.toDouble() / upFactor
            var sum = 0.0
            for (tap in 0 until taps) {
                val distance = phaseOffset - (tap - (halfTaps - 1))
                val position = distance / halfTaps
                val window = besselI0(KAISER_BETA * sqrt(max(0.0, 1 - position * position))) / windowDivisor
                val value = sinc(2 * cutoff * distance) * window
                result[row * taps + tap] = value
                sum += value
            }
            for (tap in 0 until taps) result[row * taps + tap] /= sum
        }
        return FloatArray(result.size) { result[it].toFloat() }
    }

    private fun sinc(x: Double): Double = if (x == 0.0) 1.0 else sin(PI * x) / (PI * x)

    private fun besselI0(x: Double): Double {
        var sum = 1.0
        var term = 1.0
        var k = 1
        while (term > sum * 1e-12) {
            term *= (x / (2 * k)) * (x / (2 * k))
            sum += term
            k++
        }
        return sum
    }

    private fun gcd(a: Int, b: Int): Int {
        var x = a
        var y = b
        while (y != 0) {
            val next = x % y
            x = y
            y = next
        }
        return x
    }

    companion object {
        private const val ZERO_CROSSINGS = 64

        /** Puts the transition band just under the lower Nyquist. */
        private const val CUTOFF = 0.96

        /** About 100 dB of stopband. */
        private const val KAISER_BETA = 10.06
    }
}
