package com.bedrockcompanion.overlay

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.view.accessibility.AccessibilityEvent

class GameActionAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Not needed for gesture dispatch
    }

    override fun onInterrupt() {
        // Not needed for gesture dispatch
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    fun tapAt(x: Float, y: Float, durationMs: Long = 55L): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder()
            .addStroke(stroke)
            .build()
        return dispatchGesture(gesture, null, null)
    }

    fun pinchZoom(centerX: Float, centerY: Float, zoomIn: Boolean): Boolean {
        val startOffset = if (zoomIn) 60f else 220f
        val endOffset = if (zoomIn) 220f else 60f

        val p1 = Path().apply {
            moveTo(centerX - startOffset, centerY)
            lineTo(centerX - endOffset, centerY)
        }
        val p2 = Path().apply {
            moveTo(centerX + startOffset, centerY)
            lineTo(centerX + endOffset, centerY)
        }

        val s1 = GestureDescription.StrokeDescription(p1, 0L, 180L)
        val s2 = GestureDescription.StrokeDescription(p2, 0L, 180L)
        val gesture = GestureDescription.Builder()
            .addStroke(s1)
            .addStroke(s2)
            .build()
        return dispatchGesture(gesture, null, null)
    }

    companion object {
        @Volatile
        var instance: GameActionAccessibilityService? = null
            private set

        fun isEnabled(): Boolean = instance != null
    }
}
