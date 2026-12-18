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
    private var virtualBarView: LinearLayout? = null
    private var hotbarBarView: LinearLayout? = null
    private var gameKeysBarView: LinearLayout? = null
    private var markerAView: TextView? = null
    private var markerBView: TextView? = null
    private val keyMarkerViews = mutableListOf<TextView>()

    private lateinit var bubbleParams: WindowManager.LayoutParams
    private lateinit var menuParams: WindowManager.LayoutParams
    private lateinit var virtualBarParams: WindowManager.LayoutParams
    private lateinit var hotbarBarParams: WindowManager.LayoutParams
    private lateinit var gameKeysBarParams: WindowManager.LayoutParams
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

    // Persisted feature state
    private var swapProfile = 1 // 1..3
    private var uiLocked = false
    private var autoHideOutsideMc = false
    private var compactMode = false
    private var barOpacityPct = 100 // 100, 75, 50, 30
    private var crosshairStyle = 0 // 0=Plus, 1=Dot, 2=Box, 3=Diamond
    private var crosshairColorIdx = 0
    private var crosshairSizeIdx = 1 // 0=S, 1=M, 2=L

    // Java-style keyboard buttons mapped to calibrated Minecraft screen touch spots
    // Triple(prefId, keyLabel, colorHex)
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

    private val quickBindOptions = listOf(
        "Swap" to "__SWAP__",
        "Drag" to "__DRAG__",
        "Profile" to "__PROFILE__",
        "Prev Item" to "__PREV_ITEM__",
        "Next Item" to "__NEXT_ITEM__",
        "Slots" to "__HOTBAR__",
        "Keys" to "__KEYS__",
        "Lock" to "__LOCK__",
        "Magnify" to "__MAGNIFY__",
        "Crosshair" to "__CROSSHAIR__",
        "Stats HUD" to "__HUD__",
        "TP to Base" to "__BASE_TP__",
        "To Nether" to "__NETHER__",
        "To Overworld" to "__OVERWORLD__",
        "Menu" to "__MENU__",
        "Stealth" to "__STEALTH__"
    )

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        sessionStartMs = System.currentTimeMillis()
        loadState()
        startForeground(101, buildNotification())
        createBubble()
        createVirtualBar()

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
        removeSafe(virtualBarView)
        removeSafe(hotbarBarView)
        removeSafe(gameKeysBarView)
        removeSafe(markerAView)
        removeSafe(markerBView)
        clearKeyMarkers()
        bubbleView = null
        menuView = null
        crosshairView = null
        hudView = null
        virtualBarView = null
        hotbarBarView = null
        gameKeysBarView = null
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
        for (v in keyMarkerViews) {
            removeSafe(v)
        }
        keyMarkerViews.clear()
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
        virtualBarView?.visibility = vis
        hotbarBarView?.visibility = vis
        gameKeysBarView?.visibility = vis
        markerAView?.visibility = vis
        markerBView?.visibility = vis
        for (v in keyMarkerViews) {
            v.visibility = vis
        }
        if (hideAll && menuView != null) {
            removeSafe(menuView)
            menuView = null
        }
        val baseAlpha = (barOpacityPct / 100f).coerceIn(0.3f, 1.0f)
        bubbleView?.visibility = if (autoHiddenByApp) View.GONE else View.VISIBLE
        bubbleView?.alpha = if (stealthHidden) 0.35f else baseAlpha
        virtualBarView?.alpha = baseAlpha
        hotbarBarView?.alpha = baseAlpha
        gameKeysBarView?.alpha = baseAlpha
        hudView?.alpha = baseAlpha
    }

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

    private fun refreshVirtualBar() {
        if (virtualBarView != null) {
            removeSafe(virtualBarView)
            virtualBarView = null
        }
        createVirtualBar()
        applyVisibilityState()
    }

    private fun refreshHotbarBar() {
        if (hotbarBarView != null) {
            removeSafe(hotbarBarView)
            hotbarBarView = null
            createHotbarBar()
            applyVisibilityState()
        }
    }

    private fun refreshGameKeysBar() {
        if (gameKeysBarView != null) {
            removeSafe(gameKeysBarView)
            gameKeysBarView = null
            createGameKeysBar()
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

    private fun cycleSwapProfile() {
        swapProfile = (swapProfile % 3) + 1
        prefs().edit().putInt("swap_profile", swapProfile).apply()
        if (markerAView != null || markerBView != null) {
            removeSafe(markerAView)
            removeSafe(markerBView)
            markerAView = null
            markerBView = null
            toggleMarkers()
        }
        refreshVirtualBar()
        Toast.makeText(this, "Swap Profile: P$swapProfile", Toast.LENGTH_SHORT).show()
    }

    private fun toggleUiLock() {
        uiLocked = !uiLocked
        prefs().edit().putBoolean("ui_locked", uiLocked).apply()
        refreshVirtualBar()
        refreshHotbarBar()
        refreshGameKeysBar()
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
        refreshVirtualBar()
        refreshHotbarBar()
        refreshGameKeysBar()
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

    private fun getBindIndex(slot: Int): Int {
        val def = when (slot) {
            1 -> 0 // Swap
            2 -> 3 // Prev Item
            3 -> 4 // Next Item
            else -> 6 // Keys (Java-style Game Keys bar)
        }
        return prefs().getInt("bind_$slot", def).coerceIn(0, quickBindOptions.lastIndex)
    }

    private fun cycleBind(slot: Int) {
        val next = (getBindIndex(slot) + 1) % quickBindOptions.size
        prefs().edit().putInt("bind_$slot", next).apply()
        if (virtualBarView != null) {
            refreshVirtualBar()
        }
        val (label, _) = quickBindOptions[next]
        Toast.makeText(this, "B$slot → $label", Toast.LENGTH_SHORT).show()
    }

    private fun runBind(slot: Int) {
        val (label, action) = quickBindOptions[getBindIndex(slot)]
        val bxStr = prefs().getString("base_x", "0")?.ifEmpty { "0" } ?: "0"
        val bzStr = prefs().getString("base_z", "0")?.ifEmpty { "0" } ?: "0"
        when (action) {
            "__SWAP__" -> runInventorySwap()
            "__DRAG__" -> runInventoryDrag()
            "__PROFILE__" -> cycleSwapProfile()
            "__PREV_ITEM__" -> switchHotbarSlot(-1)
            "__NEXT_ITEM__" -> switchHotbarSlot(1)
            "__HOTBAR__" -> toggleHotbarBar()
            "__KEYS__" -> toggleGameKeysBar()
            "__LOCK__" -> toggleUiLock()
            "__MAGNIFY__" -> openMagnificationSettings()
            "__CROSSHAIR__" -> toggleCrosshair()
            "__HUD__" -> toggleHud()
            "__BASE_TP__" -> copyCmd("/tp @s $bxStr ~ $bzStr")
            "__NETHER__" -> {
                val x = (bxStr.toIntOrNull() ?: 0) / 8
                val z = (bzStr.toIntOrNull() ?: 0) / 8
                copyCmd("/tp @s $x ~ $z", "Nether: $x ~ $z (copied)")
            }
            "__OVERWORLD__" -> {
                val x = (bxStr.toIntOrNull() ?: 0) * 8
                val z = (bzStr.toIntOrNull() ?: 0) * 8
                copyCmd("/tp @s $x ~ $z", "Overworld: $x ~ $z (copied)")
            }
            "__MENU__" -> toggleMenu()
            "__STEALTH__" -> toggleStealth()
            else -> copyCmd(action, "B$slot ($label): $action")
        }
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
            "Vision enhancements → Magnification → turn ON shortcut for custom zoom",
            Toast.LENGTH_LONG
        ).show()
        openAccessibilitySettings()
    }

    // Java-style key target calibration dots
    private fun defaultKeyPos(index: Int): Pair<Int, Int> {
        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat()
        val h = dm.heightPixels.toFloat()
        val xs = listOf(0.88f, 0.80f, 0.72f, 0.88f, 0.80f, 0.50f)
        val ys = listOf(0.75f, 0.75f, 0.88f, 0.58f, 0.58f, 0.12f)
        return (w * xs[index % xs.size]).roundToInt() to (h * ys[index % ys.size]).roundToInt()
    }

    private fun toggleKeyMarkers() {
        if (keyMarkerViews.isNotEmpty()) {
            clearKeyMarkers()
            Toast.makeText(this, "Key targets hidden (saved)", Toast.LENGTH_SHORT).show()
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
        Toast.makeText(this, "Drag key dots over Minecraft buttons, then hide", Toast.LENGTH_LONG).show()
    }

    private fun pressGameKey(prefId: String, label: String, index: Int) {
        val service = requireAccessibility() ?: return
        val (defX, defY) = defaultKeyPos(index)
        val tx = prefs().getInt("${prefId}_x", defX).toFloat()
        val ty = prefs().getInt("${prefId}_y", defY).toFloat()
        service.tapAt(tx, ty, 75L)
        Toast.makeText(this, "Key: $label", Toast.LENGTH_SHORT).show()
    }

    private fun toggleGameKeysBar() {
        if (gameKeysBarView != null) {
            removeSafe(gameKeysBarView)
            gameKeysBarView = null
            Toast.makeText(this, "Game Keys Bar OFF", Toast.LENGTH_SHORT).show()
            return
        }
        createGameKeysBar()
        applyVisibilityState()
        Toast.makeText(this, "Game Keys Bar ON (drag ⋮⋮ to move)", Toast.LENGTH_SHORT).show()
    }

    private fun createGameKeysBar() {
        gameKeysBarParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            x = prefs().getInt("kbar_x", dp(10))
            y = prefs().getInt("kbar_y", 0)
        }

        val barBg = GradientDrawable().apply {
            cornerRadius = dp(if (compactMode) 12 else 14).toFloat()
            setColor(Color.parseColor("#CC111613"))
            setStroke(dp(1), Color.parseColor(if (uiLocked) "#E0703C" else "#8EE070"))
        }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = barBg
            val pad = dp(if (compactMode) 4 else 5)
            setPadding(pad, pad, pad, pad)
            alpha = (barOpacityPct / 100f).coerceIn(0.3f, 1.0f)
        }

        val handle = TextView(this).apply {
            text = if (uiLocked) "🔒" else "⋮⋮"
            setTextColor(Color.parseColor(if (uiLocked) "#E0703C" else "#93A398"))
            textSize = if (compactMode) 10f else 12f
            setPadding(dp(4), dp(2), dp(4), dp(4))
        }
        var initX = 0
        var initY = 0
        var tx = 0f
        var ty = 0f
        handle.setOnTouchListener { _, event ->
            if (uiLocked) {
                if (event.action == MotionEvent.ACTION_UP) {
                    toggleUiLock()
                }
                return@setOnTouchListener true
            }
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = gameKeysBarParams.x
                    initY = gameKeysBarParams.y
                    tx = event.rawX
                    ty = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    gameKeysBarParams.x = initX - (event.rawX - tx).roundToInt()
                    gameKeysBarParams.y = initY + (event.rawY - ty).roundToInt()
                    windowManager.updateViewLayout(bar, gameKeysBarParams)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    prefs().edit()
                        .putInt("kbar_x", gameKeysBarParams.x)
                        .putInt("kbar_y", gameKeysBarParams.y)
                        .apply()
                    true
                }
                else -> false
            }
        }
        bar.addView(handle)

        val keyW = dp(if (compactMode) 40 else 48)
        val keyH = dp(if (compactMode) 28 else 34)
        gameKeys.forEachIndexed { idx, (prefId, label, colorHex) ->
            val btn = Button(this).apply {
                text = label
                textSize = if (compactMode) 9f else 10f
                setTextColor(Color.WHITE)
                isAllCaps = false
                background = makeBarButtonBg(colorHex, "#8EE070")
                val lp = LinearLayout.LayoutParams(keyW, keyH)
                lp.setMargins(dp(2), dp(2), dp(2), dp(2))
                layoutParams = lp
                setPadding(0, 0, 0, 0)
                setOnClickListener { pressGameKey(prefId, label, idx) }
            }
            bar.addView(btn)
        }

        gameKeysBarView = bar
        windowManager.addView(bar, gameKeysBarParams)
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
                    val centerX = params.x + size / 2
                    val centerY = params.y + size / 2
                    prefs().edit()
                        .putInt("${prefKey}_x", centerX)
                        .putInt("${prefKey}_y", centerY)
                        .apply()
                    Toast.makeText(this, "Saved $label ($centerX, $centerY)", Toast.LENGTH_SHORT).show()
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
        service.swapSlots(ax, ay, bx, by)
        Toast.makeText(this, "P$swapProfile Swapped A ↔ B", Toast.LENGTH_SHORT).show()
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
        service.dragBetween(ax, ay, bx, by)
        Toast.makeText(this, "P$swapProfile Dragged A → B", Toast.LENGTH_SHORT).show()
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

        service.tapAt(tapX, tapY)
        Toast.makeText(this, "Slot $targetSlot", Toast.LENGTH_SHORT).show()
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
            .setContentText("Tap MC for menu • Double-tap for B1 • Hold for stealth.")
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
                        val now = System.currentTimeMillis()
                        if (now - lastTapMs < 320L) {
                            lastTapMs = 0L
                            runBind(1)
                        } else {
                            lastTapMs = now
                            handler.postDelayed({
                                if (lastTapMs == now) {
                                    toggleMenu()
                                }
                            }, 320L)
                        }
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

    private fun toggleVirtualBar() {
        if (virtualBarView != null) {
            removeSafe(virtualBarView)
            virtualBarView = null
            Toast.makeText(this, "Virtual Buttons OFF", Toast.LENGTH_SHORT).show()
            return
        }
        createVirtualBar()
        applyVisibilityState()
        Toast.makeText(this, "Virtual Buttons ON (drag to move)", Toast.LENGTH_SHORT).show()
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

    private fun shortBindLabel(label: String, action: String): String {
        return when (action) {
            "__PREV_ITEM__" -> "◀"
            "__NEXT_ITEM__" -> "▶"
            "__PROFILE__" -> "P$swapProfile"
            "__LOCK__" -> if (uiLocked) "🔒" else "🔓"
            else -> label.split(" ").first()
        }
    }

    private fun createVirtualBar() {
        virtualBarParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            x = prefs().getInt("vbar_x", 0)
            y = prefs().getInt("vbar_y", dp(78))
        }

        val barBg = GradientDrawable().apply {
            cornerRadius = dp(if (compactMode) 12 else 16).toFloat()
            setColor(Color.parseColor("#CC111613"))
            setStroke(dp(1), Color.parseColor(if (uiLocked) "#E0703C" else "#52A535"))
        }

        val pad = dp(if (compactMode) 4 else 6)
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = barBg
            setPadding(pad, pad, pad, pad)
            alpha = (barOpacityPct / 100f).coerceIn(0.3f, 1.0f)
        }

        val handle = TextView(this).apply {
            text = if (uiLocked) "🔒" else "⋮⋮"
            setTextColor(Color.parseColor(if (uiLocked) "#E0703C" else "#93A398"))
            textSize = if (compactMode) 11f else 14f
            setPadding(dp(if (compactMode) 4 else 8), dp(6), dp(if (compactMode) 4 else 8), dp(6))
        }
        var initX = 0
        var initY = 0
        var tx = 0f
        var ty = 0f
        handle.setOnTouchListener { _, event ->
            if (uiLocked) {
                if (event.action == MotionEvent.ACTION_UP) {
                    toggleUiLock()
                }
                return@setOnTouchListener true
            }
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = virtualBarParams.x
                    initY = virtualBarParams.y
                    tx = event.rawX
                    ty = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    virtualBarParams.x = initX + (event.rawX - tx).roundToInt()
                    virtualBarParams.y = initY - (event.rawY - ty).roundToInt()
                    windowManager.updateViewLayout(bar, virtualBarParams)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    prefs().edit()
                        .putInt("vbar_x", virtualBarParams.x)
                        .putInt("vbar_y", virtualBarParams.y)
                        .apply()
                    true
                }
                else -> false
            }
        }
        bar.addView(handle)

        val btnHeight = dp(if (compactMode) 30 else 38)
        val btnTextSize = if (compactMode) 9.5f else 11f
        val btnPadH = dp(if (compactMode) 6 else 10)

        for (slot in 1..4) {
            val (label, action) = quickBindOptions[getBindIndex(slot)]
            val btn = Button(this).apply {
                text = shortBindLabel(label, action)
                textSize = btnTextSize
                setTextColor(Color.WHITE)
                isAllCaps = false
                background = makeBarButtonBg("#2C3731", "#52A535")
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    btnHeight
                )
                lp.setMargins(dp(if (compactMode) 2 else 3), 0, dp(if (compactMode) 2 else 3), 0)
                layoutParams = lp
                setPadding(btnPadH, 0, btnPadH, 0)
                setOnClickListener { runBind(slot) }
                setOnLongClickListener {
                    cycleBind(slot)
                    true
                }
            }
            bar.addView(btn)
        }

        val customButtons = loadCustomButtons()
        customButtons.forEachIndexed { idx, (label, cmd) ->
            val btn = Button(this).apply {
                text = label
                textSize = btnTextSize
                setTextColor(Color.WHITE)
                isAllCaps = false
                background = makeBarButtonBg("#2C3731", "#8EE070")
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    btnHeight
                )
                lp.setMargins(dp(if (compactMode) 2 else 3), 0, dp(if (compactMode) 2 else 3), 0)
                layoutParams = lp
                setPadding(btnPadH, 0, btnPadH, 0)
                setOnClickListener { copyCmd(cmd, "$label: $cmd") }
                setOnLongClickListener {
                    val updated = loadCustomButtons()
                    if (idx in updated.indices) {
                        val removed = updated.removeAt(idx)
                        saveCustomButtons(updated)
                        Toast.makeText(this@OverlayService, "Removed '${removed.first}'", Toast.LENGTH_SHORT).show()
                        refreshVirtualBar()
                    }
                    true
                }
            }
            bar.addView(btn)
        }

        virtualBarView = bar
        windowManager.addView(bar, virtualBarParams)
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
            if (uiLocked) return@setOnTouchListener true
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
                    0 -> { // Plus
                        val gap = dp(3).toFloat()
                        canvas.drawLine(cx - half, cy, cx - gap, cy, paint)
                        canvas.drawLine(cx + gap, cy, cx + half, cy, paint)
                        canvas.drawLine(cx, cy - half, cx, cy - gap, paint)
                        canvas.drawLine(cx, cy + gap, cx, cy + half, paint)
                    }
                    1 -> { // Dot
                        canvas.drawCircle(cx, cy, dp(3).toFloat(), fillPaint)
                    }
                    2 -> { // Box
                        val box = half * 0.65f
                        canvas.drawRect(cx - box, cy - box, cx + box, cy + box, paint)
                    }
                    else -> { // Diamond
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
            text = "Double-tap MC = B1 • Hold MC = Stealth • Hold B1–B4 to change."
            setTextColor(Color.parseColor("#93A398"))
            textSize = 10f
            setPadding(0, dp(2), 0, dp(6))
        })

        // Accessibility & Magnification Setup
        val a11yOn = GameActionAccessibilityService.isEnabled()
        panel.addView(makeSectionLabel("Real Zoom & Tap Controls"))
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

        // Java-Style Game Key Buttons (Space, Shift, E, Atk, Use, T)
        panel.addView(makeSectionLabel("Game Key Buttons (Space, Shift, E, Atk, Use, T)"))
        val keysRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        keysRow.addView(makeSmallButton(
            if (gameKeysBarView != null) "Keys Bar: ON" else "Keys Bar: OFF",
            if (gameKeysBarView != null) "#3C8527" else "#2C3731"
        ) {
            toggleGameKeysBar()
            toggleMenu()
            toggleMenu()
        })
        keysRow.addView(makeSmallButton(
            if (keyMarkerViews.isNotEmpty()) "Hide Key Dots" else "Place Key Dots",
            if (keyMarkerViews.isNotEmpty()) "#E0703C" else "#2C3731"
        ) {
            toggleKeyMarkers()
            toggleMenu()
        })
        panel.addView(keysRow)

        // Display, Lock, Opacity, Compact & Auto-Hide
        panel.addView(makeSectionLabel("Display & Controls"))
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

        // Calibrated Inventory Swap / Drag Profiles
        panel.addView(makeSectionLabel("Inventory Swap / Drag (Profiles P1–P3)"))
        val profRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (p in 1..3) {
            profRow.addView(makeSmallButton(
                if (swapProfile == p) "P$p *" else "P$p",
                if (swapProfile == p) "#3C8527" else "#2C3731"
            ) {
                swapProfile = p
                prefs().edit().putInt("swap_profile", swapProfile).apply()
                refreshVirtualBar()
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
            if (hotbarBarView != null) "Item Slots: ON" else "Item Slots: OFF",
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

        // Client HUD & Custom Crosshair Picker
        panel.addView(makeSectionLabel("Client HUD & Custom Crosshair"))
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

        // Virtual Buttons toggle & bind pickers
        panel.addView(makeSectionLabel("Virtual Quick Buttons (hold B1-B4 to change)"))
        panel.addView(makeSmallButton(
            if (virtualBarView != null) "Virtual Buttons: ON" else "Virtual Buttons: OFF",
            if (virtualBarView != null) "#3C8527" else "#2C3731"
        ) {
            toggleVirtualBar()
            toggleMenu()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(36)
            ).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }
        })

        val bindRow1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (slot in 1..2) {
            val (label, _) = quickBindOptions[getBindIndex(slot)]
            bindRow1.addView(makeSmallButton("B$slot: ${label.split(" ").first()}") {
                cycleBind(slot)
                toggleMenu()
                toggleMenu()
            })
        }
        panel.addView(bindRow1)

        val bindRow2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (slot in 3..4) {
            val (label, _) = quickBindOptions[getBindIndex(slot)]
            bindRow2.addView(makeSmallButton("B$slot: ${label.split(" ").first()}") {
                cycleBind(slot)
                toggleMenu()
                toggleMenu()
            })
        }
        panel.addView(bindRow2)

        // Custom Virtual Button Creator
        panel.addView(makeSectionLabel("Custom Virtual Buttons (hold on bar to delete)"))
        val customNameInput = EditText(this).apply {
            hint = "Button name (e.g. Hi)"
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
        customBtnRow.addView(makeSmallButton("+ Add Button", "#3C8527") {
            val name = customNameInput.text.toString().trim()
            val cmd = customCmdInput.text.toString().trim()
            if (name.isEmpty() || cmd.isEmpty()) {
                Toast.makeText(this, "Enter both a name and command", Toast.LENGTH_SHORT).show()
                return@makeSmallButton
            }
            val list = loadCustomButtons()
            list.add(name to cmd)
            saveCustomButtons(list)
            customNameInput.setText("")
            customCmdInput.setText("")
            refreshVirtualBar()
            Toast.makeText(this, "Added button '$name'!", Toast.LENGTH_SHORT).show()
        })
        customBtnRow.addView(makeSmallButton("Clear Custom") {
            saveCustomButtons(emptyList())
            refreshVirtualBar()
            Toast.makeText(this, "Custom buttons cleared", Toast.LENGTH_SHORT).show()
        })
        panel.addView(customBtnRow)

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

        val waypoints = loadWaypoints()
        waypoints.forEachIndexed { idx, (name, x, z) ->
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

        // Saved Base Waypoint
        panel.addView(makeSectionLabel("Quick Base Waypoint"))
        val baseRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val baseX = EditText(this).apply {
            hint = "Base X"
            setText(prefs().getString("base_x", ""))
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val baseZ = EditText(this).apply {
            hint = "Base Z"
            setText(prefs().getString("base_z", ""))
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        baseRow.addView(baseX)
        baseRow.addView(baseZ)
        panel.addView(baseRow)

        val baseBtns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        baseBtns.addView(makeSmallButton("Save Base") {
            prefs().edit()
                .putString("base_x", baseX.text.toString().trim())
                .putString("base_z", baseZ.text.toString().trim())
                .apply()
            Toast.makeText(this, "Base saved!", Toast.LENGTH_SHORT).show()
        })
        baseBtns.addView(makeSmallButton("TP to Base", "#3C8527") {
            val bx = baseX.text.toString().trim().ifEmpty { "0" }
            val bz = baseZ.text.toString().trim().ifEmpty { "0" }
            copyCmd("/tp @s $bx ~ $bz")
        })
        panel.addView(baseBtns)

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

        // Quick Coords / Notes Scratchpad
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
