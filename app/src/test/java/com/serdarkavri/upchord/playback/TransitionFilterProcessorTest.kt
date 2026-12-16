package com.serdarkavri.upchord.playback

import com.serdarkavri.upchord.playback.audio.AudioBlock
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class TransitionFilterProcessorTest {

    private val sampleRate = 48_000
    private val frames = 4_096

    private fun tone(hz: Double, amplitude: Float = 0.5f): AudioBlock {
        val block = AudioBlock(channelCount = 2, capacityFrames = frames)
        for (frame in 0 until frames) {
            val value = amplitude * sin(2.0 * PI * hz * frame / sampleRate).toFloat()
            block.samples[frame * 2] = value
            block.samples[frame * 2 + 1] = value
        }
        block.setFrameCount(frames)
        return block
    }

    private fun rms(block: AudioBlock): Float {
        var sum = 0.0
        for (sample in block.samples) sum += sample.toDouble() * sample
        return kotlin.math.sqrt(sum / block.samples.size).toFloat()
    }

    @Test
    fun `an idle filter leaves the block bit exact`() {
        val processor = TransitionFilterProcessor().apply { configure(sampleRate, 2) }
        val block = tone(1_000.0)
        val before = block.samples.copyOf()

        processor.process(block)

        assertArrayEquals(before, block.samples, 0f)
    }

    @Test
    fun `the vocal duck takes six decibels out of the presence band`() {
        val processor = TransitionFilterProcessor().apply { configure(sampleRate, 2) }
        processor.setVocalDuck(-6f)
        // The dip glides over ~30 ms; process a few blocks and measure the last.
        repeat(4) { processor.process(tone(2_000.0)) }
        val settled = tone(2_000.0)
        processor.process(settled)

        val ratio = rms(settled) / rms(tone(2_000.0))
        assertEquals(0.501f, ratio, 0.06f)
    }

    @Test
    fun `the duck leaves the low end alone`() {
        val processor = TransitionFilterProcessor().apply { configure(sampleRate, 2) }
        processor.setVocalDuck(-6f)
        repeat(4) { processor.process(tone(200.0)) }
        val settled = tone(200.0)
        processor.process(settled)

        val ratio = rms(settled) / rms(tone(200.0))
        assertEquals(1f, ratio, 0.06f)
    }

    @Test
    fun `opening the filter removes the duck`() {
        val processor = TransitionFilterProcessor().apply { configure(sampleRate, 2) }
        processor.setVocalDuck(-9f)
        repeat(4) { processor.process(tone(2_000.0)) }
        processor.open()
        repeat(6) { processor.process(tone(2_000.0)) }
        val settled = tone(2_000.0)
        processor.process(settled)

        val ratio = rms(settled) / rms(tone(2_000.0))
        assertEquals(1f, ratio, 0.02f)
        assert(abs(ratio - 1f) < 0.02f)
    }
}
