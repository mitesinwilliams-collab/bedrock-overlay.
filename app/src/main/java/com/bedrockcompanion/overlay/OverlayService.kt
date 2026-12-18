package com.bedrockcompanion.overlay

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import kotlin.math.abs
import kotlin.math.roundToInt

class OverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private var bubbleView: TextView? = null
    private var menuView: ScrollView? = null
    private var crosshairView: View? = null
    private var hudView: TextView? = null
    private var hotbarBarView: LinearLayout? = null
    private var markerAView: TextView? = null
    private var markerBView: TextView? = null
    private val keyMarkerViews = mutableListOf<TextView>()
    private val floatingBtnViews = mutableMapOf<String, TextView>()
    private val floatingBtnParams = mutableMapOf<String, WindowManager.LayoutParams>()

    private lateinit var bubbleParams: WindowManager.LayoutParams
    private lateinit var menuParams: WindowManager.LayoutParams
    private lateinit var hotbarBarParams: WindowManager.LayoutParams
    private lateinit var markerAParams: WindowManager.LayoutParams
    private lateinit var markerBParams: WindowManager.LayoutParams

    private val handler = Handler(Looper.getMainLooper())
    private var sessionStartMs = 0L
    private var hudRunnable: Runnable? = null
    private var lastTapMs = 0L
    private var longPressRunnable: Runnable? = null
    private var stealthHidden = false
    private var autoHiddenByApp = false
    private var activeSlot = 1 // 1..9

    // Persisted UI state
    private var swapProfile = 1 // 1..3
    private var uiLocked = false
    private var autoHideOutsideMc = false
    private var compactMode = false
    private var barOpacityPct = 100 // 100, 75, 50, 30
    private var crosshairStyle = 0 // 0=Plus, 1=Dot, 2=Box, 3=Diamond
    private var crosshairColorIdx = 0
    private var crosshairSizeIdx = 1 // 0=S, 1=M, 2=L

    // Individual free-floating buttons (toggle each one ON/OFF separately and drag anywhere!)
    // Triple(id, label, colorHex)
    private val singleButtonDefs = listOf(
        Triple("key_space", "Space", "#3C8527"),
        Triple("key_shift", "Shift", "#4E6A85"),
        Triple("key_e", "E", "#7A5FA0"),
        Triple("key_atk", "Atk", "#9E463B"),
        Triple("key_use", "Use", "#3C8527"),
        Triple("key_t", "T", "#5A6B62"),
        Triple("act_swap", "Swap", "#3C8527"),
        Triple("act_drag", "Drag", "#5A6B62"),
        Triple("act_prev", "◀", "#2C3731"),
        Triple("act_next", "▶", "#2C3731")
    )

    // Key target dots for the 6 game-control buttons that tap Minecraft's own on-screen buttons
    private val gameKeys = listOf(
        Triple("key_space", "Space", "#3C8527"),
        Triple("key_shift", "Shift", "#4E6A85"),
        Triple("key_e", "E", "#7A5FA0"),
        Triple("key_atk", "Atk", "#9E463B"),
        Triple("key_use", "Use", "#3C8527"),
        Triple("key_t", "T", "#5A6B62")
    )

    private val crosshairStyles = listOf("Plus", "Dot", "Box", "Diamond")
    private val crosshairColors = listOf(
        "Green" to "#8EE070",
        "White" to "#FFFFFF",
        "Cyan" to "#4CE8FF",
        "Red" to "#FF5C5C"
    )
    private val crosshairSizes = listOf("S" to 20, "M" to 28, "L" to 40)
    private val opacitySteps = listOf(100, 75, 50, 30)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        sessionStartMs = System.currentTimeMillis()
        loadState()
        startForeground(101, buildNotification())
        createBubble()
        restoreFloatingButtons()

        GameActionAccessibilityService.onMinecraftVisibilityChanged = { isMinecraft ->
            handler.post {
                if (!autoHideOutsideMc) {
                    if (autoHiddenByApp) {
                        autoHiddenByApp = false
                        applyVisibilityState()
                    }
                } else {
                    autoHiddenByApp = !isMinecraft
                    applyVisibilityState()
                }
            }
        }
    }

    override fun onDestroy() {
        GameActionAccessibilityService.onMinecraftVisibilityChanged = null
        stopHudUpdates()
        longPressRunnable?.let { handler.removeCallbacks(it) }
        removeSafe(bubbleView)
        removeSafe(menuView)
        removeSafe(crosshairView)
        removeSafe(hudView)
        removeSafe(hotbarBarView)
        removeSafe(markerAView)
        removeSafe(markerBView)
        clearKeyMarkers()
        clearAllFloatingButtons()
        bubbleView = null
        menuView = null
        crosshairView = null
        hudView = null
        hotbarBarView = null
        markerAView = null
        markerBView = null
        super.onDestroy()
    }

    private fun removeSafe(view: View?) {
        if (view != null) {
            try {
                windowManager.removeView(view)
            } catch (_: Exception) {
            }
        }
    }

    private fun clearKeyMarkers() {
        for (v in keyMarkerViews) removeSafe(v)
        keyMarkerViews.clear()
    }

    private fun clearAllFloatingButtons() {
        for (v in floatingBtnViews.values) removeSafe(v)
        floatingBtnViews.clear()
        floatingBtnParams.clear()
    }

    private fun prefs() = getSharedPreferences("bedrock_client_prefs", Context.MODE_PRIVATE)

    private fun loadState() {
        val p = prefs()
        activeSlot = p.getInt("active_slot", 1).coerceIn(1, 9)
        swapProfile = p.getInt("swap_profile", 1).coerceIn(1, 3)
        uiLocked = p.getBoolean("ui_locked", false)
        autoHideOutsideMc = p.getBoolean("auto_hide_mc", false)
        compactMode = p.getBoolean("compact_mode", false)
        barOpacityPct = p.getInt("bar_opacity_pct", 100).takeIf { it in opacitySteps } ?: 100
        crosshairStyle = p.getInt("xhair_style", 0).coerceIn(0, crosshairStyles.lastIndex)
        crosshairColorIdx = p.getInt("xhair_color", 0).coerceIn(0, crosshairColors.lastIndex)
        crosshairSizeIdx = p.getInt("xhair_size", 1).coerceIn(0, crosshairSizes.lastIndex)
    }

    private fun applyVisibilityState() {
        val hideAll = stealthHidden || autoHiddenByApp
        val vis = if (hideAll) View.GONE else View.VISIBLE
        crosshairView?.visibility = vis
        hudView?.visibility = vis
        hotbarBarView?.visibility = vis
        markerAView?.visibility = vis
        markerBView?.visibility = vis
        for (v in keyMarkerViews) v.visibility = vis
        val baseAlpha = (barOpacityPct / 100f).coerceIn(0.3f, 1.0f)
        for (v in floatingBtnViews.values) {
            v.visibility = vis
            v.alpha = baseAlpha
        }
        if (hideAll && menuView != null) {
            removeSafe(menuView)
            menuView = null
        }
        bubbleView?.visibility = if (autoHiddenByApp) View.GONE else View.VISIBLE
        bubbleView?.alpha = if (stealthHidden) 0.35f else baseAlpha
        hotbarBarView?.alpha = baseAlpha
        hudView?.alpha = baseAlpha
    }

    // ---- Individual free-floating buttons (one by one, draggable anywhere) ----

    private fun isButtonEnabled(id: String): Boolean {
        return prefs().getBoolean("fbtn_on_$id", false)
    }

    private fun setButtonEnabled(id: String, enabled: Boolean) {
        prefs().edit().putBoolean("fbtn_on_$id", enabled).apply()
        if (enabled) {
            showSingleFloatingButton(id)
        } else {
            floatingBtnViews.remove(id)?.let { removeSafe(it) }
            floatingBtnParams.remove(id)
        }
    }

    private fun restoreFloatingButtons() {
        clearAllFloatingButtons()
        for ((id, _, _) in singleButtonDefs) {
            if (isButtonEnabled(id)) {
                showSingleFloatingButton(id)
            }
        }
        applyVisibilityState()
    }

    private fun showSingleFloatingButton(id: String) {
        if (floatingBtnViews.containsKey(id)) return
        val def = singleButtonDefs.firstOrNull { it.first == id } ?: return
        val idx = singleButtonDefs.indexOf(def)
        val (_, label, colorHex) = def

        val size = dp(if (compactMode) 42 else 52)
        val defaultX = dp(24 + (idx % 5) * 62)
        val defaultY = dp(160 + (idx / 5) * 62)
        val startX = prefs().getInt("fbtn_${id}_x", defaultX)
        val startY = prefs().getInt("fbtn_${id}_y", defaultY)

        val params = WindowManager.LayoutParams(
            size,
            size,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = startX
            y = startY
        }

        val bg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#CC111613"))
            setStroke(dp(2), Color.parseColor(if (uiLocked) "#E0703C" else colorHex))
        }

        val btn = TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = if (compactMode) 10f else 11f
            gravity = Gravity.CENTER
            background = bg
            elevation = 9f
            alpha = (barOpacityPct / 100f).coerceIn(0.3f, 1.0f)
        }

        var initX = 0
        var initY = 0
        var tx = 0f
        var ty = 0f
        var moved = false

        btn.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = params.x
                    initY = params.y
                    tx = event.rawX
                    ty = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - tx).roundToInt()
                    val dy = (event.rawY - ty).roundToInt()
                    if (!uiLocked && (abs(dx) > 8 || abs(dy) > 8)) {
                        moved = true
                        params.x = initX + dx
                        params.y = initY + dy
                        windowManager.updateViewLayout(btn, params)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (moved && !uiLocked) {
                        prefs().edit()
                            .putInt("fbtn_${id}_x", params.x)
                            .putInt("fbtn_${id}_y", params.y)
                            .apply()
                    } else if (!moved) {
                        runSingleButtonAction(id)
                    }
                    true
                }
                else -> false
            }
        }

        floatingBtnViews[id] = btn
        floatingBtnParams[id] = params
        windowManager.addView(btn, params)
    }

    private fun runSingleButtonAction(id: String) {
        when (id) {
            "act_swap" -> runInventorySwap()
            "act_drag" -> runInventoryDrag()
            "act_prev" -> switchHotbarSlot(-1)
            "act_next" -> switchHotbarSlot(1)
            else -> {
                val keyIdx = gameKeys.indexOfFirst { it.first == id }
                if (keyIdx >= 0) {
                    val (prefId, label, _) = gameKeys[keyIdx]
                    pressGameKey(prefId, label, keyIdx)
                }
            }
        }
    }

    // ---- Custom user-created command buttons (also single floating pills if added) ----

    private fun loadCustomButtons(): MutableList<Pair<String, String>> {
        val raw = prefs().getString("custom_buttons", "") ?: ""
        val list = mutableListOf<Pair<String, String>>()
        for (line in raw.lines()) {
            val parts = line.split("||", limit = 2)
            if (parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank()) {
                list.add(parts[0] to parts[1])
            }
        }
        return list
    }

    private fun saveCustomButtons(buttons: List<Pair<String, String>>) {
        val encoded = buttons.joinToString("\n") { (label, cmd) ->
            "${label.replace("||", " ").replace("\n", " ")}||${cmd.replace("||", " ").replace("\n", " ")}"
        }
        prefs().edit().putString("custom_buttons", encoded).apply()
    }

    private fun loadWaypoints(): MutableList<Triple<String, Int, Int>> {
        val raw = prefs().getString("waypoints", "") ?: ""
        val list = mutableListOf<Triple<String, Int, Int>>()
        for (line in raw.lines()) {
            val parts = line.split("||")
            if (parts.size == 3 && parts[0].isNotBlank()) {
                val x = parts[1].toIntOrNull() ?: 0
                val z = parts[2].toIntOrNull() ?: 0
                list.add(Triple(parts[0], x, z))
            }
        }
        return list
    }

    private fun saveWaypoints(list: List<Triple<String, Int, Int>>) {
        val encoded = list.joinToString("\n") { (name, x, z) ->
            "${name.replace("||", " ").replace("\n", " ")}||$x||$z"
        }
        prefs().edit().putString("waypoints", encoded).apply()
    }

    private fun refreshHotbarBar() {
        if (hotbarBarView != null) {
            removeSafe(hotbarBarView)
            hotbarBarView = null
            createHotbarBar()
            applyVisibilityState()
        }
    }

    private fun refreshCrosshair() {
        if (crosshairView != null) {
            removeSafe(crosshairView)
            crosshairView = null
            createCrosshair()
            applyVisibilityState()
        }
    }

    private fun profileKey(slot: String): String = "p${swapProfile}_$slot"

    private fun getMarkerCoords(slot: String, defaultX: Int, defaultY: Int): Pair<Float, Float> {
        val k = profileKey(slot)
        val x = prefs().getInt("${k}_x", defaultX).toFloat()
        val y = prefs().getInt("${k}_y", defaultY).toFloat()
        return x to y
    }

    private fun toggleUiLock() {
        uiLocked = !uiLocked
        prefs().edit().putBoolean("ui_locked", uiLocked).apply()
        restoreFloatingButtons()
        refreshHotbarBar()
        Toast.makeText(
            this,
            if (uiLocked) "Buttons LOCKED" else "Buttons UNLOCKED",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun cycleOpacity() {
        val idx = opacitySteps.indexOf(barOpacityPct)
        barOpacityPct = opacitySteps[(idx + 1) % opacitySteps.size]
        prefs().edit().putInt("bar_opacity_pct", barOpacityPct).apply()
        applyVisibilityState()
        Toast.makeText(this, "Opacity: ${barOpacityPct}%", Toast.LENGTH_SHORT).show()
    }

    private fun toggleCompactMode() {
        compactMode = !compactMode
        prefs().edit().putBoolean("compact_mode", compactMode).apply()
        restoreFloatingButtons()
        refreshHotbarBar()
        Toast.makeText(
            this,
            if (compactMode) "Compact Mode ON" else "Compact Mode OFF",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun toggleAutoHide() {
        autoHideOutsideMc = !autoHideOutsideMc
        prefs().edit().putBoolean("auto_hide_mc", autoHideOutsideMc).apply()
        if (!autoHideOutsideMc) {
            autoHiddenByApp = false
        }
        applyVisibilityState()
        Toast.makeText(
            this,
            if (autoHideOutsideMc) "Auto-Hide ON (needs Tap Service)" else "Auto-Hide OFF",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun requireAccessibility(): GameActionAccessibilityService? {
        val service = GameActionAccessibilityService.instance
        if (service == null) {
            Toast.makeText(
                this,
                "Enable Tap Service in Accessibility Settings first",
                Toast.LENGTH_SHORT
            ).show()
        }
        return service
    }

    private fun openAccessibilitySettings() {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
    }

    private fun openMagnificationSettings() {
        Toast.makeText(
            this,
            "Vision enhancements → Magnification → turn ON shortcut",
            Toast.LENGTH_LONG
        ).show()
        openAccessibilitySettings()
    }

    // ---- Key target calibration dots ----

    private fun defaultKeyPos(index: Int): Pair<Int, Int> {
        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat()
        val h = dm.heightPixels.toFloat()
        val xs = listOf(0.88f, 0.80f, 0.72f, 0.88f, 0.80f, 0.56f)
        val ys = listOf(0.78f, 0.78f, 0.90f, 0.60f, 0.60f, 0.08f)
        return (w * xs[index % xs.size]).roundToInt() to (h * ys[index % ys.size]).roundToInt()
    }

    private fun toggleKeyMarkers() {
        if (keyMarkerViews.isNotEmpty()) {
            clearKeyMarkers()
            Toast.makeText(this, "Key dots hidden (saved)", Toast.LENGTH_SHORT).show()
            return
        }

        val size = dp(36)
        gameKeys.forEachIndexed { idx, (prefId, label, colorHex) ->
            val (defX, defY) = defaultKeyPos(idx)
            val savedX = prefs().getInt("${prefId}_x", defX)
            val savedY = prefs().getInt("${prefId}_y", defY)
            val params = createMarkerParams(size, savedX - size / 2, savedY - size / 2)
            val tv = createMarkerView(label.take(3), colorHex, params, size, prefId)
            keyMarkerViews.add(tv)
            windowManager.addView(tv, params)
        }
        Toast.makeText(this, "Drag each dot over Minecraft's button, then hide", Toast.LENGTH_LONG).show()
    }

    private fun pressGameKey(prefId: String, label: String, index: Int) {
        val service = requireAccessibility() ?: return
        val (defX, defY) = defaultKeyPos(index)
        val tx = prefs().getInt("${prefId}_x", defX).toFloat()
        val ty = prefs().getInt("${prefId}_y", defY).toFloat()
        handler.postDelayed({
            service.tapAt(tx, ty, 90L)
        }, 70L)
    }

    private fun toggleMarkers() {
        if (markerAView != null || markerBView != null) {
            removeSafe(markerAView)
            removeSafe(markerBView)
            markerAView = null
            markerBView = null
            Toast.makeText(this, "P$swapProfile targets A/B hidden (saved)", Toast.LENGTH_SHORT).show()
            return
        }

        val dm = resources.displayMetrics
        val defAX = (dm.widthPixels * 0.40f).roundToInt()
        val defAY = (dm.heightPixels * 0.45f).roundToInt()
        val defBX = (dm.widthPixels * 0.60f).roundToInt()
        val defBY = (dm.heightPixels * 0.45f).roundToInt()

        val size = dp(38)
        val (axF, ayF) = getMarkerCoords("slot_a", defAX, defAY)
        val (bxF, byF) = getMarkerCoords("slot_b", defBX, defBY)

        markerAParams = createMarkerParams(size, axF.roundToInt() - size / 2, ayF.roundToInt() - size / 2)
        markerBParams = createMarkerParams(size, bxF.roundToInt() - size / 2, byF.roundToInt() - size / 2)

        markerAView = createMarkerView("A$swapProfile", "#E0703C", markerAParams, size, profileKey("slot_a"))
        markerBView = createMarkerView("B$swapProfile", "#3C8527", markerBParams, size, profileKey("slot_b"))

        windowManager.addView(markerAView, markerAParams)
        windowManager.addView(markerBView, markerBParams)
        Toast.makeText(this, "Drag A$swapProfile & B$swapProfile over two slots, then hide", Toast.LENGTH_SHORT).show()
    }

    private fun createMarkerParams(size: Int, startX: Int, startY: Int): WindowManager.LayoutParams {
        return WindowManager.LayoutParams(
            size,
            size,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = startX
            y = startY
        }
    }

    private fun createMarkerView(
        label: String,
        colorHex: String,
        params: WindowManager.LayoutParams,
        size: Int,
        prefKey: String
    ): TextView {
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#AA111613"))
            setStroke(dp(2), Color.parseColor(colorHex))
        }
        val tv = TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 10f
            gravity = Gravity.CENTER
            background = bg
            elevation = 10f
        }
        var initX = 0
        var initY = 0
        var tx = 0f
        var ty = 0f
        tv.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = params.x
                    initY = params.y
                    tx = event.rawX
                    ty = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initX + (event.rawX - tx).roundToInt()
                    params.y = initY + (event.rawY - ty).roundToInt()
                    windowManager.updateViewLayout(tv, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val rawX = event.rawX.roundToInt()
                    val rawY = event.rawY.roundToInt()
                    prefs().edit()
                        .putInt("${prefKey}_x", rawX)
                        .putInt("${prefKey}_y", rawY)
                        .apply()
                    Toast.makeText(this, "Saved $label ($rawX, $rawY)", Toast.LENGTH_SHORT).show()
                    true
                }
                else -> false
            }
        }
        return tv
    }

    private fun runInventorySwap() {
        val service = requireAccessibility() ?: return
        val dm = resources.displayMetrics
        val (ax, ay) = getMarkerCoords(
            "slot_a",
            (dm.widthPixels * 0.40f).roundToInt(),
            (dm.heightPixels * 0.45f).roundToInt()
        )
        val (bx, by) = getMarkerCoords(
            "slot_b",
            (dm.widthPixels * 0.60f).roundToInt(),
            (dm.heightPixels * 0.45f).roundToInt()
        )
        handler.postDelayed({
            service.swapSlots(ax, ay, bx, by)
        }, 70L)
    }

    private fun runInventoryDrag() {
        val service = requireAccessibility() ?: return
        val dm = resources.displayMetrics
        val (ax, ay) = getMarkerCoords(
            "slot_a",
            (dm.widthPixels * 0.40f).roundToInt(),
            (dm.heightPixels * 0.45f).roundToInt()
        )
        val (bx, by) = getMarkerCoords(
            "slot_b",
            (dm.widthPixels * 0.60f).roundToInt(),
            (dm.heightPixels * 0.45f).roundToInt()
        )
        handler.postDelayed({
            service.dragBetween(ax, ay, bx, by)
        }, 70L)
    }

    private fun switchHotbarSlot(delta: Int) {
        val next = ((activeSlot - 1 + delta + 9) % 9) + 1
        selectHotbarSlot(next)
    }

    private fun selectHotbarSlot(slot: Int) {
        val targetSlot = slot.coerceIn(1, 9)
        activeSlot = targetSlot
        prefs().edit().putInt("active_slot", activeSlot).apply()
        refreshHotbarBar()

        val service = requireAccessibility() ?: return
        val dm = resources.displayMetrics
        val screenW = dm.widthPixels.toFloat()
        val screenH = dm.heightPixels.toFloat()

        val savedWidthRatio = prefs().getFloat("hotbar_width_ratio", 0.56f).coerceIn(0.30f, 0.95f)
        val savedOffsetX = prefs().getInt("hotbar_tap_offset_x", 0).toFloat()
        val savedYFromBottom = prefs().getInt("hotbar_tap_y_bottom", dp(26)).toFloat()

        val barWidth = screenW * savedWidthRatio
        val barLeft = (screenW - barWidth) / 2f + savedOffsetX
        val slotWidth = barWidth / 9f
        val tapX = (barLeft + slotWidth * (targetSlot - 0.5f)).coerceIn(8f, screenW - 8f)
        val tapY = (screenH - savedYFromBottom).coerceIn(8f, screenH - 8f)

        handler.postDelayed({
            service.tapAt(tapX, tapY, 80L)
        }, 70L)
    }

    private fun buildNotification(): Notification {
        val channelId = "bedrock_overlay_channel"
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            channelId,
            "Bedrock Floating Menu",
            NotificationManager.IMPORTANCE_LOW
        )
        manager.createNotificationChannel(channel)

        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, channelId)
            .setContentTitle("Bedrock Client Overlay active")
            .setContentText("Tap MC to pick floating buttons • Hold for stealth.")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(openIntent)
            .build()
    }

    private fun overlayType(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).roundToInt()
    }

    private fun createBubble() {
        val size = dp(54)
        bubbleParams = WindowManager.LayoutParams(
            size,
            size,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs().getInt("bubble_x", dp(18))
            y = prefs().getInt("bubble_y", dp(180))
        }

        val circle = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#3C8527"))
            setStroke(dp(2), Color.parseColor("#8EE070"))
        }

        val bubble = TextView(this).apply {
            text = "MC"
            setTextColor(Color.WHITE)
            textSize = 14f
            gravity = Gravity.CENTER
            background = circle
            elevation = 8f
            alpha = (barOpacityPct / 100f).coerceIn(0.3f, 1.0f)
        }

        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false
        var longPressed = false

        bubble.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = bubbleParams.x
                    initialY = bubbleParams.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    longPressed = false
                    val lp = Runnable {
                        if (!moved) {
                            longPressed = true
                            toggleStealth()
                        }
                    }
                    longPressRunnable = lp
                    handler.postDelayed(lp, 600L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!uiLocked) {
                        val dx = (event.rawX - touchX).roundToInt()
                        val dy = (event.rawY - touchY).roundToInt()
                        if (abs(dx) > 8 || abs(dy) > 8) {
                            moved = true
                            longPressRunnable?.let { handler.removeCallbacks(it) }
                        }
                        bubbleParams.x = initialX + dx
                        bubbleParams.y = initialY + dy
                        windowManager.updateViewLayout(bubble, bubbleParams)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    longPressRunnable?.let { handler.removeCallbacks(it) }
                    if (moved && !uiLocked) {
                        prefs().edit()
                            .putInt("bubble_x", bubbleParams.x)
                            .putInt("bubble_y", bubbleParams.y)
                            .apply()
                    }
                    if (!moved && !longPressed) {
                        toggleMenu()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    longPressRunnable?.let { handler.removeCallbacks(it) }
                    true
                }
                else -> false
            }
        }

        bubbleView = bubble
        windowManager.addView(bubble, bubbleParams)
    }

    private fun toggleStealth() {
        stealthHidden = !stealthHidden
        applyVisibilityState()
        Toast.makeText(
            this,
            if (stealthHidden) "Stealth ON (hold MC again to restore)" else "Stealth OFF",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun toggleHotbarBar() {
        if (hotbarBarView != null) {
            removeSafe(hotbarBarView)
            hotbarBarView = null
            Toast.makeText(this, "Item Slots Bar OFF", Toast.LENGTH_SHORT).show()
            return
        }
        createHotbarBar()
        applyVisibilityState()
        Toast.makeText(this, "Item Slots Bar ON (drag ⋮⋮ above hotbar)", Toast.LENGTH_SHORT).show()
    }

    private fun makeBarButtonBg(bgHex: String = "#2C3731", strokeHex: String = "#52A535"): GradientDrawable {
        return GradientDrawable().apply {
            cornerRadius = dp(if (compactMode) 8 else 10).toFloat()
            setColor(Color.parseColor(bgHex))
            setStroke(dp(1), Color.parseColor(strokeHex))
        }
    }

    private fun createHotbarBar() {
        hotbarBarParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            x = prefs().getInt("hbar_x", 0)
            y = prefs().getInt("hbar_y", dp(128))
        }

        val barBg = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(Color.parseColor("#CC111613"))
            setStroke(dp(1), Color.parseColor(if (uiLocked) "#E0703C" else "#8EE070"))
        }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = barBg
            setPadding(dp(4), dp(4), dp(4), dp(4))
            alpha = (barOpacityPct / 100f).coerceIn(0.3f, 1.0f)
        }

        val handle = TextView(this).apply {
            text = if (uiLocked) "🔒" else "⋮⋮"
            setTextColor(Color.parseColor(if (uiLocked) "#E0703C" else "#93A398"))
            textSize = if (compactMode) 11f else 13f
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        var initX = 0
        var initY = 0
        var tx = 0f
        var ty = 0f
        handle.setOnTouchListener { _, event ->
            if (uiLocked) {
                if (event.action == MotionEvent.ACTION_UP) toggleUiLock()
                return@setOnTouchListener true
            }
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = hotbarBarParams.x
                    initY = hotbarBarParams.y
                    tx = event.rawX
                    ty = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    hotbarBarParams.x = initX + (event.rawX - tx).roundToInt()
                    hotbarBarParams.y = initY - (event.rawY - ty).roundToInt()
                    windowManager.updateViewLayout(bar, hotbarBarParams)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    prefs().edit()
                        .putInt("hbar_x", hotbarBarParams.x)
                        .putInt("hbar_y", hotbarBarParams.y)
                        .apply()
                    true
                }
                else -> false
            }
        }
        bar.addView(handle)

        val slotW = dp(if (compactMode) 25 else 30)
        val slotH = dp(if (compactMode) 28 else 34)
        for (slot in 1..9) {
            val selected = slot == activeSlot
            val btn = Button(this).apply {
                text = "$slot"
                textSize = if (compactMode) 9.5f else 11f
                setTextColor(Color.WHITE)
                isAllCaps = false
                background = makeBarButtonBg(
                    bgHex = if (selected) "#3C8527" else "#2C3731",
                    strokeHex = if (selected) "#8EE070" else "#52A535"
                )
                val lp = LinearLayout.LayoutParams(slotW, slotH)
                lp.setMargins(dp(2), 0, dp(2), 0)
                layoutParams = lp
                setPadding(0, 0, 0, 0)
                setOnClickListener { selectHotbarSlot(slot) }
            }
            bar.addView(btn)
        }

        hotbarBarView = bar
        windowManager.addView(bar, hotbarBarParams)
    }

    private fun toggleCrosshair() {
        if (crosshairView != null) {
            removeSafe(crosshairView)
            crosshairView = null
            Toast.makeText(this, "Crosshair OFF", Toast.LENGTH_SHORT).show()
            return
        }
        createCrosshair()
        Toast.makeText(this, "Crosshair ON (${crosshairStyles[crosshairStyle]})", Toast.LENGTH_SHORT).show()
    }

    private fun createCrosshair() {
        val sizeDp = crosshairSizes[crosshairSizeIdx].second
        val size = dp(sizeDp)
        val colorHex = crosshairColors[crosshairColorIdx].second
        val params = WindowManager.LayoutParams(
            size,
            size,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
        }

        val view = object : View(this) {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor(colorHex)
                strokeWidth = dp(2).toFloat()
                style = Paint.Style.STROKE
            }
            private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor(colorHex)
                style = Paint.Style.FILL
            }

            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                val cx = width / 2f
                val cy = height / 2f
                val half = (size / 2f) - dp(2)
                when (crosshairStyle) {
                    0 -> {
                        val gap = dp(3).toFloat()
                        canvas.drawLine(cx - half, cy, cx - gap, cy, paint)
                        canvas.drawLine(cx + gap, cy, cx + half, cy, paint)
                        canvas.drawLine(cx, cy - half, cx, cy - gap, paint)
                        canvas.drawLine(cx, cy + gap, cx, cy + half, paint)
                    }
                    1 -> canvas.drawCircle(cx, cy, dp(3).toFloat(), fillPaint)
                    2 -> {
                        val box = half * 0.65f
                        canvas.drawRect(cx - box, cy - box, cx + box, cy + box, paint)
                    }
                    else -> {
                        val d = half * 0.75f
                        val path = Path().apply {
                            moveTo(cx, cy - d)
                            lineTo(cx + d, cy)
                            lineTo(cx, cy + d)
                            lineTo(cx - d, cy)
                            close()
                        }
                        canvas.drawPath(path, paint)
                    }
                }
            }
        }

        crosshairView = view
        windowManager.addView(view, params)
    }

    private fun toggleHud() {
        if (hudView != null) {
            stopHudUpdates()
            removeSafe(hudView)
            hudView = null
            Toast.makeText(this, "Stats HUD OFF", Toast.LENGTH_SHORT).show()
            return
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(10)
        }

        val bg = GradientDrawable().apply {
            cornerRadius = dp(999).toFloat()
            setColor(Color.parseColor("#CC111613"))
            setStroke(dp(1), Color.parseColor("#52A535"))
        }

        val hud = TextView(this).apply {
            setTextColor(Color.parseColor("#EEF3EF"))
            textSize = 11f
            background = bg
            setPadding(dp(12), dp(5), dp(12), dp(5))
            alpha = (barOpacityPct / 100f).coerceIn(0.3f, 1.0f)
        }

        hudView = hud
        windowManager.addView(hud, params)
        startHudUpdates()
        Toast.makeText(this, "Stats HUD ON", Toast.LENGTH_SHORT).show()
    }

    private fun startHudUpdates() {
        stopHudUpdates()
        val runnable = object : Runnable {
            override fun run() {
                hudView?.text = buildHudText()
                handler.postDelayed(this, 2000L)
            }
        }
        hudRunnable = runnable
        handler.post(runnable)
    }

    private fun stopHudUpdates() {
        hudRunnable?.let { handler.removeCallbacks(it) }
        hudRunnable = null
    }

    private fun buildHudText(): String {
        val elapsedSec = (System.currentTimeMillis() - sessionStartMs) / 1000L
        val mins = elapsedSec / 60L
        val secs = elapsedSec % 60L
        val timer = String.format("%02d:%02d", mins, secs)

        val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val bat = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)

        val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)
        val freeMb = memInfo.availMem / (1024 * 1024)

        return "TIME $timer  •  BAT ${bat}%  •  RAM ${freeMb}MB free"
    }

    private fun toggleMenu() {
        if (menuView != null) {
            removeSafe(menuView)
            menuView = null
            return
        }

        menuParams = WindowManager.LayoutParams(
            dp(290),
            dp(485),
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
        }

        val bg = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            setColor(Color.parseColor("#EE1A201D"))
            setStroke(dp(1), Color.parseColor("#52A535"))
        }

        val scroll = ScrollView(this).apply { background = bg }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }

        panel.addView(TextView(this).apply {
            text = "Bedrock Client Menu"
            setTextColor(Color.WHITE)
            textSize = 15f
        })

        panel.addView(TextView(this).apply {
            text = "Tap any button below to place it alone on screen & drag it anywhere."
            setTextColor(Color.parseColor("#93A398"))
            textSize = 10f
            setPadding(0, dp(2), 0, dp(6))
        })

        // Service & Magnification
        val a11yOn = GameActionAccessibilityService.isEnabled()
        panel.addView(makeSectionLabel("Tap Service & Zoom"))
        val setupRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        setupRow.addView(makeSmallButton(
            if (a11yOn) "Tap Service: ON" else "Enable Tap Service",
            if (a11yOn) "#3C8527" else "#2C3731"
        ) {
            openAccessibilitySettings()
            toggleMenu()
        })
        setupRow.addView(makeSmallButton("Zoom Setup") {
            openMagnificationSettings()
            toggleMenu()
        })
        panel.addView(setupRow)

        // Pick single floating buttons (no long strip!)
        panel.addView(makeSectionLabel("Pick Floating Buttons (turn ON one by one)"))
        for (pair in singleButtonDefs.chunked(2)) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for ((id, label, colorHex) in pair) {
                val enabled = isButtonEnabled(id)
                row.addView(makeSmallButton(
                    if (enabled) "$label: ON" else "$label: OFF",
                    if (enabled) colorHex else "#2C3731"
                ) {
                    setButtonEnabled(id, !enabled)
                    toggleMenu()
                    toggleMenu()
                })
            }
            panel.addView(row)
        }

        val dotRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        dotRow.addView(makeSmallButton(
            if (keyMarkerViews.isNotEmpty()) "Hide Key Dots" else "Place Key Dots",
            if (keyMarkerViews.isNotEmpty()) "#E0703C" else "#2C3731"
        ) {
            toggleKeyMarkers()
            toggleMenu()
        })
        dotRow.addView(makeSmallButton("Hide All Buttons") {
            for ((id, _, _) in singleButtonDefs) setButtonEnabled(id, false)
            toggleMenu()
            toggleMenu()
        })
        panel.addView(dotRow)

        // Display, Lock, Opacity, Compact & Auto-Hide
        panel.addView(makeSectionLabel("Display & Lock"))
        val ctrlRow1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        ctrlRow1.addView(makeSmallButton(
            if (uiLocked) "Lock: ON" else "Lock: OFF",
            if (uiLocked) "#E0703C" else "#2C3731"
        ) {
            toggleUiLock()
            toggleMenu()
            toggleMenu()
        })
        ctrlRow1.addView(makeSmallButton("Opacity: ${barOpacityPct}%") {
            cycleOpacity()
            toggleMenu()
            toggleMenu()
        })
        panel.addView(ctrlRow1)

        val ctrlRow2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        ctrlRow2.addView(makeSmallButton(
            if (compactMode) "Compact: ON" else "Compact: OFF",
            if (compactMode) "#3C8527" else "#2C3731"
        ) {
            toggleCompactMode()
            toggleMenu()
            toggleMenu()
        })
        ctrlRow2.addView(makeSmallButton(
            if (autoHideOutsideMc) "Auto-Hide: ON" else "Auto-Hide: OFF",
            if (autoHideOutsideMc) "#3C8527" else "#2C3731"
        ) {
            toggleAutoHide()
            toggleMenu()
            toggleMenu()
        })
        panel.addView(ctrlRow2)

        // Inventory Swap / Drag Profiles
        panel.addView(makeSectionLabel("Inventory Swap / Drag (Profiles P1–P3)"))
        val profRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (p in 1..3) {
            profRow.addView(makeSmallButton(
                if (swapProfile == p) "P$p *" else "P$p",
                if (swapProfile == p) "#3C8527" else "#2C3731"
            ) {
                swapProfile = p
                prefs().edit().putInt("swap_profile", swapProfile).apply()
                toggleMenu()
                toggleMenu()
            })
        }
        panel.addView(profRow)

        val markerRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        markerRow.addView(makeSmallButton(
            if (markerAView != null) "Hide A/B" else "Place A/B",
            if (markerAView != null) "#3C8527" else "#2C3731"
        ) {
            toggleMarkers()
            toggleMenu()
        })
        markerRow.addView(makeSmallButton(
            if (hotbarBarView != null) "1–9 Bar: ON" else "1–9 Bar: OFF",
            if (hotbarBarView != null) "#3C8527" else "#2C3731"
        ) {
            toggleHotbarBar()
            toggleMenu()
        })
        panel.addView(markerRow)

        val invActionRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        invActionRow.addView(makeSmallButton("Swap P$swapProfile", "#3C8527") {
            toggleMenu()
            handler.postDelayed({ runInventorySwap() }, 180L)
        })
        invActionRow.addView(makeSmallButton("Drag P$swapProfile") {
            toggleMenu()
            handler.postDelayed({ runInventoryDrag() }, 180L)
        })
        panel.addView(invActionRow)

        // Client HUD & Custom Crosshair
        panel.addView(makeSectionLabel("Client HUD & Crosshair"))
        val hudRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        hudRow.addView(makeSmallButton(
            if (crosshairView != null) "Crosshair: ON" else "Crosshair: OFF",
            if (crosshairView != null) "#3C8527" else "#2C3731"
        ) {
            toggleCrosshair()
            toggleMenu()
            toggleMenu()
        })
        hudRow.addView(makeSmallButton(
            if (hudView != null) "Stats HUD: ON" else "Stats HUD: OFF",
            if (hudView != null) "#3C8527" else "#2C3731"
        ) {
            toggleHud()
            toggleMenu()
            toggleMenu()
        })
        panel.addView(hudRow)

        val xhairRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        xhairRow.addView(makeSmallButton("Style: ${crosshairStyles[crosshairStyle]}") {
            crosshairStyle = (crosshairStyle + 1) % crosshairStyles.size
            prefs().edit().putInt("xhair_style", crosshairStyle).apply()
            refreshCrosshair()
            toggleMenu()
            toggleMenu()
        })
        xhairRow.addView(makeSmallButton("Color: ${crosshairColors[crosshairColorIdx].first}") {
            crosshairColorIdx = (crosshairColorIdx + 1) % crosshairColors.size
            prefs().edit().putInt("xhair_color", crosshairColorIdx).apply()
            refreshCrosshair()
            toggleMenu()
            toggleMenu()
        })
        xhairRow.addView(makeSmallButton("Size: ${crosshairSizes[crosshairSizeIdx].first}") {
            crosshairSizeIdx = (crosshairSizeIdx + 1) % crosshairSizes.size
            prefs().edit().putInt("xhair_size", crosshairSizeIdx).apply()
            refreshCrosshair()
            toggleMenu()
            toggleMenu()
        })
        panel.addView(xhairRow)

        // Custom command buttons (tap inside menu to copy)
        panel.addView(makeSectionLabel("Custom Command Buttons"))
        val customNameInput = EditText(this).apply {
            hint = "Name (e.g. Hi)"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            textSize = 11f
            setSingleLine(true)
        }
        val customCmdInput = EditText(this).apply {
            hint = "Command (e.g. /say Hi)"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            textSize = 11f
            setSingleLine(true)
        }
        panel.addView(customNameInput)
        panel.addView(customCmdInput)

        val customBtnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        customBtnRow.addView(makeSmallButton("+ Save Cmd", "#3C8527") {
            val name = customNameInput.text.toString().trim()
            val cmd = customCmdInput.text.toString().trim()
            if (name.isEmpty() || cmd.isEmpty()) {
                Toast.makeText(this, "Enter both a name and command", Toast.LENGTH_SHORT).show()
                return@makeSmallButton
            }
            val list = loadCustomButtons()
            list.add(name to cmd)
            saveCustomButtons(list)
            Toast.makeText(this, "Saved '$name'", Toast.LENGTH_SHORT).show()
            toggleMenu()
            toggleMenu()
        })
        customBtnRow.addView(makeSmallButton("Clear All") {
            saveCustomButtons(emptyList())
            Toast.makeText(this, "Cleared", Toast.LENGTH_SHORT).show()
            toggleMenu()
            toggleMenu()
        })
        panel.addView(customBtnRow)

        loadCustomButtons().forEachIndexed { idx, (name, cmd) ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(makeSmallButton(name) { copyCmd(cmd, "$name: $cmd") })
            row.addView(Button(this).apply {
                text = "✕"
                textSize = 10f
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.parseColor("#5A2C2C"))
                layoutParams = LinearLayout.LayoutParams(dp(34), dp(36)).apply {
                    setMargins(dp(2), dp(3), dp(3), dp(3))
                }
                setOnClickListener {
                    val updated = loadCustomButtons()
                    if (idx in updated.indices) {
                        updated.removeAt(idx)
                        saveCustomButtons(updated)
                        toggleMenu()
                        toggleMenu()
                    }
                }
            })
            panel.addView(row)
        }

        // Hotbar Tap Calibration
        panel.addView(makeSectionLabel("Hotbar Tap Calibration"))
        val calRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        calRow.addView(makeSmallButton("W-") {
            val w = (prefs().getFloat("hotbar_width_ratio", 0.56f) - 0.04f).coerceIn(0.30f, 0.95f)
            prefs().edit().putFloat("hotbar_width_ratio", w).apply()
            Toast.makeText(this, "Hotbar width: ${(w * 100).roundToInt()}%", Toast.LENGTH_SHORT).show()
        })
        calRow.addView(makeSmallButton("W+") {
            val w = (prefs().getFloat("hotbar_width_ratio", 0.56f) + 0.04f).coerceIn(0.30f, 0.95f)
            prefs().edit().putFloat("hotbar_width_ratio", w).apply()
            Toast.makeText(this, "Hotbar width: ${(w * 100).roundToInt()}%", Toast.LENGTH_SHORT).show()
        })
        calRow.addView(makeSmallButton("Y-") {
            val y = (prefs().getInt("hotbar_tap_y_bottom", dp(26)) - dp(4)).coerceAtLeast(dp(8))
            prefs().edit().putInt("hotbar_tap_y_bottom", y).apply()
            Toast.makeText(this, "Tap Y closer to bottom", Toast.LENGTH_SHORT).show()
        })
        calRow.addView(makeSmallButton("Y+") {
            val y = (prefs().getInt("hotbar_tap_y_bottom", dp(26)) + dp(4)).coerceAtMost(dp(120))
            prefs().edit().putInt("hotbar_tap_y_bottom", y).apply()
            Toast.makeText(this, "Tap Y higher", Toast.LENGTH_SHORT).show()
        })
        panel.addView(calRow)

        // Multi-Waypoint Manager
        panel.addView(makeSectionLabel("Waypoints (Overworld + Nether ÷8)"))
        val wpNameInput = EditText(this).apply {
            hint = "Name (e.g. Village, Stronghold)"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            textSize = 11f
            setSingleLine(true)
        }
        panel.addView(wpNameInput)

        val wpCoordsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val wpXInput = EditText(this).apply {
            hint = "X"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val wpZInput = EditText(this).apply {
            hint = "Z"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        wpCoordsRow.addView(wpXInput)
        wpCoordsRow.addView(wpZInput)
        panel.addView(wpCoordsRow)

        val wpAddRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        wpAddRow.addView(makeSmallButton("+ Save Waypoint", "#3C8527") {
            val name = wpNameInput.text.toString().trim()
            val x = wpXInput.text.toString().trim().toIntOrNull()
            val z = wpZInput.text.toString().trim().toIntOrNull()
            if (name.isEmpty() || x == null || z == null) {
                Toast.makeText(this, "Enter name, X, and Z", Toast.LENGTH_SHORT).show()
                return@makeSmallButton
            }
            val list = loadWaypoints()
            list.add(Triple(name, x, z))
            saveWaypoints(list)
            Toast.makeText(this, "Saved '$name'!", Toast.LENGTH_SHORT).show()
            toggleMenu()
            toggleMenu()
        })
        wpAddRow.addView(makeSmallButton("Clear All") {
            saveWaypoints(emptyList())
            Toast.makeText(this, "Waypoints cleared", Toast.LENGTH_SHORT).show()
            toggleMenu()
            toggleMenu()
        })
        panel.addView(wpAddRow)

        loadWaypoints().forEachIndexed { idx, (name, x, z) ->
            val nx = x / 8
            val nz = z / 8
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(makeSmallButton("$name ($x,$z | N:$nx,$nz)") {
                copyCmd("/tp @s $x ~ $z", "$name copied (Nether: $nx ~ $nz)")
            })
            row.addView(Button(this).apply {
                text = "✕"
                textSize = 10f
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.parseColor("#5A2C2C"))
                layoutParams = LinearLayout.LayoutParams(dp(34), dp(36)).apply {
                    setMargins(dp(2), dp(3), dp(3), dp(3))
                }
                setOnClickListener {
                    val updated = loadWaypoints()
                    if (idx in updated.indices) {
                        updated.removeAt(idx)
                        saveWaypoints(updated)
                        toggleMenu()
                        toggleMenu()
                    }
                }
            })
            panel.addView(row)
        }

        // Portal calculator
        panel.addView(makeSectionLabel("Portal Calculator"))
        val rowCoords = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val inputX = EditText(this).apply {
            hint = "X"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val inputZ = EditText(this).apply {
            hint = "Z"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        rowCoords.addView(inputX)
        rowCoords.addView(inputZ)
        panel.addView(rowCoords)

        val calcRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        calcRow.addView(makeSmallButton("To Nether (÷8)") {
            val x = (inputX.text.toString().toIntOrNull() ?: 0) / 8
            val z = (inputZ.text.toString().toIntOrNull() ?: 0) / 8
            copyCmd("/tp @s $x ~ $z")
        })
        calcRow.addView(makeSmallButton("To Overworld (×8)") {
            val x = (inputX.text.toString().toIntOrNull() ?: 0) * 8
            val z = (inputZ.text.toString().toIntOrNull() ?: 0) * 8
            copyCmd("/tp @s $x ~ $z")
        })
        panel.addView(calcRow)

        // Quick Notes / Death Coords
        panel.addView(makeSectionLabel("Quick Notes / Death Coords"))
        val notesInput = EditText(this).apply {
            hint = "Save death coords, seed, reminders..."
            setText(prefs().getString("quick_notes", ""))
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            textSize = 11f
            minLines = 2
            maxLines = 4
            gravity = Gravity.TOP or Gravity.START
        }
        panel.addView(notesInput)

        val notesRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        notesRow.addView(makeSmallButton("Save Note", "#3C8527") {
            prefs().edit().putString("quick_notes", notesInput.text.toString()).apply()
            Toast.makeText(this, "Note saved!", Toast.LENGTH_SHORT).show()
        })
        notesRow.addView(makeSmallButton("Copy Note") {
            copyCmd(notesInput.text.toString(), "Note copied!")
        })
        notesRow.addView(makeSmallButton("Clear Note") {
            notesInput.setText("")
            prefs().edit().putString("quick_notes", "").apply()
            Toast.makeText(this, "Note cleared", Toast.LENGTH_SHORT).show()
        })
        panel.addView(notesRow)

        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        footer.addView(makeSmallButton("Open App") {
            val open = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(open)
            toggleMenu()
        })
        footer.addView(makeSmallButton("Hide") {
            toggleMenu()
        })
        panel.addView(footer)

        scroll.addView(panel)
        menuView = scroll
        windowManager.addView(scroll, menuParams)
    }

    private fun makeSectionLabel(title: String): TextView {
        return TextView(this).apply {
            text = title
            setTextColor(Color.parseColor("#8EE070"))
            textSize = 11f
            setPadding(dp(3), dp(8), 0, dp(2))
        }
    }

    private fun makeSmallButton(
        label: String,
        bgHex: String = "#2C3731",
        onClick: () -> Unit
    ): Button {
        return Button(this).apply {
            text = label
            textSize = 10f
            setTextColor(Color.WHITE)
            isAllCaps = false
            setBackgroundColor(Color.parseColor(bgHex))
            val lp = LinearLayout.LayoutParams(0, dp(36), 1f)
            lp.setMargins(dp(3), dp(3), dp(3), dp(3))
            layoutParams = lp
            setOnClickListener { onClick() }
        }
    }

    private fun copyCmd(cmd: String, toastText: String? = null) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Minecraft Command", cmd))
        Toast.makeText(this, toastText ?: "Copied: $cmd", Toast.LENGTH_SHORT).show()
    }
}
