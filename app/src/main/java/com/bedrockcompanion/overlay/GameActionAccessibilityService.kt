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
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg == "com.bedrockcompanion.overlay" || pkg == "com.android.systemui") return
        val isMinecraft = pkg == "com.mojang.minecraftpe"
        onMinecraftVisibilityChanged?.invoke(isMinecraft)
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

    fun dragBetween(
        fromX: Float,
        fromY: Float,
        toX: Float,
        toY: Float,
        durationMs: Long = 260L
    ): Boolean {
        val path = Path().apply {
            moveTo(fromX, fromY)
            lineTo(toX, toY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder()
            .addStroke(stroke)
            .build()
        return dispatchGesture(gesture, null, null)
    }

    fun swapSlots(
        fromX: Float,
        fromY: Float,
        toX: Float,
        toY: Float,
        tapDurationMs: Long = 55L,
        gapMs: Long = 160L
    ): Boolean {
        val p1 = Path().apply { moveTo(fromX, fromY) }
        val p2 = Path().apply { moveTo(toX, toY) }
        val s1 = GestureDescription.StrokeDescription(p1, 0L, tapDurationMs)
        val s2 = GestureDescription.StrokeDescription(p2, tapDurationMs + gapMs, tapDurationMs)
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

        @Volatile
        var onMinecraftVisibilityChanged: ((Boolean) -> Unit)? = null

        fun isEnabled(): Boolean = instance != null
    }
}
