package com.serdarkavri.upchord.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class TruePeakLimiterTest {

    @Test
    fun `a quarter-rate tone with inter-sample overs is caught`() {
        // 12 kHz at 48 kHz with a 45 degree phase: every sample is 0.707, but
        // the reconstructed waveform reaches 1.0 between them.
        val frames = 256
        val samples = FloatArray(frames)
        for (n in 0 until frames) {
            samples[n] = sin(PI / 2.0 * n + PI / 4.0).toFloat()
        }
        val limiter = TruePeakLimiter()
        limiter.configure(48_000)

        val gain = limiter.gainFor(samples, frames, 1, 128)

        assertTrue("gain $gain", gain < 0.995f)
        assertEquals(0.985f, gain, 0.01f)
    }

    @Test
    fun `a quiet signal is left alone`() {
        val frames = 64
        val samples = FloatArray(frames) { 0.5f }
        val limiter = TruePeakLimiter()
        limiter.configure(48_000)

        assertEquals(1f, limiter.gainFor(samples, frames, 1, 3), 0f)
    }

    @Test
    fun `reset lets go of a reduction`() {
        val frames = 8
        val samples = FloatArray(frames) { 1f }
        val limiter = TruePeakLimiter()
        limiter.configure(48_000)
        assertTrue(limiter.gainFor(samples, frames, 1, 1) < 1f)

        limiter.reset()

        assertEquals(1f, limiter.reduction, 0f)
    }
}
