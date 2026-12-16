package com.serdarkavri.upchord.playback

import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CancellationTest {
    @Test
    fun wrappedInterruptIsACancellation() {
        assertTrue(isCancellation(IOException("open failed", InterruptedIOException())))
    }

    @Test
    fun timeoutAndRefusalAreNot() {
        assertFalse(isCancellation(IOException("slow", SocketTimeoutException())))
        assertFalse(isCancellation(IOException("Response code: 403")))
    }
}
