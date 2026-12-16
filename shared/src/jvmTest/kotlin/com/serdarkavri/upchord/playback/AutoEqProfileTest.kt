package com.serdarkavri.upchord.playback

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AutoEqProfileTest {

    @Test
    fun `parametric profile becomes extra bands`() {
        val parsed = AutoEqProfile.parse(
            """
            # Sony WH-1000XM5
            Preamp: -6.0 dB
            Filter 1: ON LSC Fc 105 Hz Gain 4.0 dB Q 0.70
            Filter 2: ON PK Fc 1200 Hz Gain -2.5 dB Q 1.41
            Filter 3: ON HSC Fc 6000 Hz Gain -3.0 dB Q 0.70
            Filter 4: OFF PK Fc 3000 Hz Gain 9.0 dB Q 1.00
            """.trimIndent(),
        )

        assertNotNull(parsed)
        assertEquals("Sony WH-1000XM5", parsed.name)
        assertEquals(3, parsed.curve.extraBands.size)
        assertEquals(FilterKind.LOW_SHELF, parsed.curve.extraBands[0].kind)
        assertEquals(FilterKind.BELL, parsed.curve.extraBands[1].kind)
        assertEquals(FilterKind.HIGH_SHELF, parsed.curve.extraBands[2].kind)
        assertEquals(-2.5f, parsed.curve.extraBands[1].gainDb, 0.001f)
        assertEquals(105f, parsed.curve.extraBands[0].frequencyHz, 0.001f)
        assertTrue(parsed.curve.preampDb <= 0f)
    }

    @Test
    fun `a profile with more filters keeps the strongest ten`() {
        val filters = (1..15).joinToString("\n") { index ->
            "Filter $index: ON PK Fc ${100 * index} Hz Gain ${index - 8}.0 dB Q 1.00"
        }

        val parsed = AutoEqProfile.parse(filters)

        assertNotNull(parsed)
        assertEquals(MAX_EXTRA_BANDS, parsed.curve.extraBands.size)
        assertEquals(7f, abs(parsed.curve.extraBands.first().gainDb), 0.001f)
    }

    @Test
    fun `graphiceq folds its points into ten log bands`() {
        val parsed = AutoEqProfile.parse(
            "GraphicEQ: 20 -6.0; 100 -3.0; 1000 0.0; 5000 2.0; 20000 -4.0",
        )

        assertNotNull(parsed)
        assertEquals(MAX_EXTRA_BANDS, parsed.curve.extraBands.size)
        assertTrue(parsed.curve.extraBands.all { it.kind == FilterKind.BELL })
        assertTrue(parsed.curve.extraBands.all { it.frequencyHz in 20f..20_000f })
        assertTrue(parsed.curve.extraBands.all { it.gainDb in -15f..15f })
    }

    @Test
    fun `comma decimals are read`() {
        val parsed = AutoEqProfile.parse(
            "Filter 1: ON PK Fc 1,200 Hz Gain -2,5 dB Q 1,41",
        )

        assertNotNull(parsed)
        assertEquals(1200f, parsed.curve.extraBands.single().frequencyHz, 0.001f)
        assertEquals(-2.5f, parsed.curve.extraBands.single().gainDb, 0.001f)
    }

    @Test
    fun `text with no filters is not a profile`() {
        assertNull(AutoEqProfile.parse("this is not an AutoEq file"))
        assertNull(AutoEqProfile.parse(""))
    }
}
