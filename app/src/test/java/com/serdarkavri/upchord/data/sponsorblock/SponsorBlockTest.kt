package com.serdarkavri.upchord.data.sponsorblock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Reading SponsorBlock's hash-prefix answer and choosing what to skip.
 *
 * [answer] is a real `skipSegments/f1d9` response captured on 2026-12-13, cut
 * down to two of the 140 videos sharing the prefix, plus a mute entry and a
 * half-second segment added to check they are dropped.
 */
class SponsorBlockTest {

    private val answer = """
        [
          {"videoID": "-wIbOWDY53I", "segments": [
            {"category": "intro", "actionType": "skip", "segment": [0, 13.752],
             "videoDuration": 3471.421, "votes": 0}
          ]},
          {"videoID": "kJQP7kiw5Fk", "segments": [
            {"category": "music_offtopic", "actionType": "skip", "segment": [249.38, 281.521],
             "videoDuration": 281.521, "locked": 1, "votes": 4},
            {"category": "music_offtopic", "actionType": "skip", "segment": [0, 21.808434],
             "videoDuration": 282, "locked": 1, "votes": 41},
            {"category": "sponsor", "actionType": "mute", "segment": [100, 110],
             "videoDuration": 282},
            {"category": "selfpromo", "actionType": "skip", "segment": [150, 150.5],
             "videoDuration": 282}
          ]}
        ]
    """.trimIndent()

    @Test
    fun `the prefix is the first four hex digits of the id's SHA-256`() {
        assertEquals("f1d9", SponsorBlock.hashPrefix("kJQP7kiw5Fk"))
    }

    @Test
    fun `only the wanted video's skips are read, in playback order`() {
        val segments = SponsorBlock.parse(answer, "kJQP7kiw5Fk")
        assertEquals(listOf(0L to 21_808L, 249_380L to 281_521L), segments.map { it.startMs to it.endMs })
        assertEquals(listOf("music_offtopic", "music_offtopic"), segments.map { it.category })
        assertEquals(282_000L, segments[0].videoDurationMs)
    }

    @Test
    fun `a video missing from the answer has no segments`() {
        assertEquals(emptyList<SponsorBlock.Segment>(), SponsorBlock.parse(answer, "dQw4w9WgXcQ"))
    }

    @Test
    fun `the playhead inside a segment is skipped to its end`() {
        val segments = SponsorBlock.parse(answer, "kJQP7kiw5Fk")
        assertEquals(21_808L, SponsorBlock.segmentAt(segments, 3_000L, 281_600L)?.endMs)
        assertEquals(281_521L, SponsorBlock.segmentAt(segments, 250_000L, 281_600L)?.endMs)
        assertNull(SponsorBlock.segmentAt(segments, 21_808L, 281_600L))
        assertNull(SponsorBlock.segmentAt(segments, 120_000L, 281_600L))
    }

    @Test
    fun `segments drawn on a different cut of the video are ignored`() {
        val segments = SponsorBlock.parse(answer, "kJQP7kiw5Fk")
        // Ten seconds longer than any length the segments were submitted against.
        assertNull(SponsorBlock.segmentAt(segments, 3_000L, 292_000L))
        // Length not known yet: the segments are trusted.
        assertEquals(21_808L, SponsorBlock.segmentAt(segments, 3_000L, 0L)?.endMs)
    }
}
