package dev.spy.automation

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import dev.spy.Spy

class AutomationService : AccessibilityService() {
    companion object {
        @Volatile
        var current: AutomationService? = null
            private set
    }

    // The platform rate limit is shared by all users of this accessibility connection.
    internal val captures = Captures(this)
    internal var recorder: GestureRecorder.Session? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        current = this
        Spy.serviceChanged()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        disconnect()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        disconnect()
        super.onDestroy()
    }

    private fun disconnect() {
        if (current === this) {
            if (Spy.recording) GestureRecorder.finish()
            current = null
            Spy.serviceChanged()
        }
    }

    // Query only on explicit user/script requests. Never collect accessibility event contents.
    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit
}
