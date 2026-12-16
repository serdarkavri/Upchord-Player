package com.serdarkavri.upchord.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaSessionAuthorizationTest {

    @Test
    fun `own app and system media controllers are allowed`() {
        assertTrue(isControllerAllowed("com.serdarkavri.upchord", "com.serdarkavri.upchord", false, false, false))
        assertTrue(isControllerAllowed("com.android.systemui", "com.serdarkavri.upchord", false, false, false))
        assertTrue(isControllerAllowed("com.google.android.projection.gearhead", "com.serdarkavri.upchord", false, false, false))
    }

    @Test
    fun `automotive and trusted controllers keep working`() {
        assertTrue(isControllerAllowed("vendor.car", "com.serdarkavri.upchord", false, true, false))
        assertTrue(isControllerAllowed("vendor.companion", "com.serdarkavri.upchord", false, false, true))
        assertTrue(isControllerAllowed("vendor.trusted", "com.serdarkavri.upchord", true, false, false))
    }

    @Test
    fun `an unknown third-party app is rejected`() {
        assertFalse(isControllerAllowed("com.example.malware", "com.serdarkavri.upchord", false, false, false))
    }
}
