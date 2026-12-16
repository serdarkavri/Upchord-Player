package com.serdarkavri.upchord.data.settings

import com.serdarkavri.upchord.playback.AudioRouting
import com.serdarkavri.upchord.playback.EqLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceEqProfilesTest {

    @Test
    fun `device keys survive a reconnect and ignore case`() {
        assertEquals(
            "BLUETOOTH|wh-1000xm5",
            DeviceEqProfiles.keyOf(AudioRouting.Kind.BLUETOOTH, "  WH-1000XM5 "),
        )
        assertEquals("PHONE|default", DeviceEqProfiles.keyOf(AudioRouting.Kind.PHONE, "  "))
    }

    @Test
    fun `profiles round trip through the preference string`() {
        val profile = DeviceEqProfile(
            enabled = true,
            mode = EqualizerMode.MANUAL.name,
            toneX = 2,
            toneY = -1,
            focused = true,
            balance = 0.25f,
            bands = listOf(3f, 2f, 1f, 0f, -1f, -2f, -3f),
        )
        val encoded = DeviceEqProfiles.encode(mapOf("USB|dac" to profile))

        val decoded = DeviceEqProfiles.decode(encoded)

        assertEquals(profile, decoded["USB|dac"])
    }

    @Test
    fun `broken json reads as no profiles rather than failing`() {
        assertTrue(DeviceEqProfiles.decode("{not json").isEmpty())
        assertTrue(DeviceEqProfiles.decode(null).isEmpty())
    }

    @Test
    fun `an unknown mode falls back and bands are padded and clamped`() {
        val profile = DeviceEqProfile(mode = "SOMETHING_ELSE", bands = listOf(40f))

        assertEquals(EqualizerMode.DYNAMIC, profile.modeOrDefault())
        val bands = profile.clampedBands()
        assertEquals(EqLayout.MANUAL_COUNT, bands.size)
        assertEquals(EqLayout.MANUAL_RANGE_DB, bands.first())
        assertTrue(bands.drop(1).all { it == 0f })
    }
}
