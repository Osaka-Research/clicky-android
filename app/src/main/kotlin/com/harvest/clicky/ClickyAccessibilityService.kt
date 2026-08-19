package com.harvest.clicky

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.util.Log
import android.view.accessibility.AccessibilityEvent

/**
 * Does no semantic tree reading — its only job is holding the permission to call
 * dispatchGesture() so ClickyService can turn a Claude-detected coordinate into a
 * real tap, not just a pointing dot. User must enable it once under
 * Settings > Accessibility (BIND_ACCESSIBILITY_SERVICE can't be granted any other way).
 */
class ClickyAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "ClickyAccessibility"
        var instance: ClickyAccessibilityService? = null
            private set
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Log.d(TAG, "Connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) { /* not used */ }

    override fun onInterrupt() { /* not used */ }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    /** Dispatches a synthetic tap at physical screen coordinates (x, y). */
    fun tapAt(x: Int, y: Int): Boolean {
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 60)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }
}
