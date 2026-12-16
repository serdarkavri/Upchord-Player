package com.serdarkavri.upchord.ui.island

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent

/**
 * Lets the Dynamic Island be drawn *above* the status bar.
 *
 * An ordinary overlay window is always layered under the status bar, so when
 * the island opens, the clock and the notification icons draw over it. A window
 * of the accessibility-overlay type sits above them, which is the only way for the
 * island to cover that strip the way a phone's own island does.
 *
 * The service does nothing else: it asks for no events and reads no screen
 * content. It is optional; with it off, the island is a normal overlay.
 */
class IslandAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        DynamicIsland.onAccessibilityChanged(true)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        release()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        release()
        super.onDestroy()
    }

    private fun release() {
        if (instance === this) {
            instance = null
            DynamicIsland.onAccessibilityChanged(false)
        }
    }

    companion object {
        /** The connected service, while the listener has it switched on. */
        @Volatile
        var instance: IslandAccessibilityService? = null
            private set
    }
}
