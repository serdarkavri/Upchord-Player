package com.serdarkavri.upchord.playback.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class StreamingResamplerTest {

    private fun constant(frames: Int, left: Float, right: Float = left): AudioBlock {
        val block = AudioBlock(channelCount = 2, capacityFrames = frames)
        for (frame in 0 until frames) {
            block.samples[frame * 2] = left
            block.samples[frame * 2 + 1] = right
        }
        block.setFrameCount(frames)
        return block
    }

    @Test
    fun `dc passes at unity after the window fills`() {
        val resampler = StreamingResampler(44_100, 48_000, 2, 4_096)
        val output = AudioBlock(channelCount = 2, capacityFrames = 10_000)
        val collected = ArrayList<Float>()

        val block = constant(4_096, 0.5f)
        val frames = resampler.process(block, output)
        for (frame in 0 until frames) collected += output.samples[frame * 2]

        val tail = AudioBlock(channelCount = 2, capacityFrames = 512)
        val tailFrames = resampler.flush(tail)
        for (frame in 0 until tailFrames) collected += tail.samples[frame * 2]

        assertTrue(collected.size > 4_000)
        val settled = collected.subList(1_000, collected.size - 300)
        val average = settled.average().toFloat()
        assertEquals(0.5f, average, 0.002f)
    }

    @Test
    fun `the output frame count follows the ratio`() {
        val resampler = StreamingResampler(44_100, 48_000, 2, 1_024)
        val output = AudioBlock(channelCount = 2, capacityFrames = 2_200)
        var produced = 0
        val inputFrames = 44_100
        var left = inputFrames
        while (left > 0) {
            val frames = minOf(1_024, left)
            produced += resampler.process(constant(frames, 0.25f), output)
            left -= frames
        }
        val tail = AudioBlock(channelCount = 2, capacityFrames = 512)
        produced += resampler.flush(tail)

        assertEquals(48_000.0, produced.toDouble(), 200.0)
    }

    @Test
    fun `channels are resampled independently`() {
        val resampler = StreamingResampler(48_000, 44_100, 2, 2_048)
        val output = AudioBlock(channelCount = 2, capacityFrames = 4_200)
        val frames = resampler.process(constant(2_048, 0.5f, -0.5f), output)

        var checked = 0
        for (frame in 0 until frames) {
            // Skip the window filling at the head of the stream.
            if (frame < 200) continue
            if (abs(output.samples[frame * 2 + 1]) < 0.01f) continue
            assertEquals(0.5f, output.samples[frame * 2], 0.01f)
            assertEquals(-0.5f, output.samples[frame * 2 + 1], 0.01f)
            checked++
        }
        assertTrue(checked > 500)
    }
}
