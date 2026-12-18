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
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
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

    private lateinit var bubbleParams: WindowManager.LayoutParams
    private lateinit var menuParams: WindowManager.LayoutParams
    private lateinit var virtualBarParams: WindowManager.LayoutParams

    private val handler = Handler(Looper.getMainLooper())
    private var sessionStartMs = 0L
    private var hudRunnable: Runnable? = null
    private var lastTapMs = 0L
    private var longPressRunnable: Runnable? = null
    private var stealthHidden = false

    private val quickBindOptions = listOf(
        "Creative" to "/gamemode creative",
        "Survival" to "/gamemode survival",
        "God Armor" to "/effect @s resistance 999999 255 true",
        "Instant Regen" to "/effect @s regeneration 999999 255 true",
        "Day Time" to "/time set day",
        "Clear Sky" to "/weather clear",
        "OP Sword" to "/give @s netherite_sword 1",
        "Full Heal" to "/effect @s instant_health 1 255 true",
        "Clear Effects" to "/effect @s clear",
        "Night Vision" to "/effect @s night_vision 999999 0 true",
        "TP to Base" to "__BASE_TP__",
        "Crosshair" to "__CROSSHAIR__",
        "Stats HUD" to "__HUD__"
    )

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        sessionStartMs = System.currentTimeMillis()
        startForeground(101, buildNotification())
        createBubble()
    }

    override fun onDestroy() {
        stopHudUpdates()
        longPressRunnable?.let { handler.removeCallbacks(it) }
        removeSafe(bubbleView)
        removeSafe(menuView)
        removeSafe(crosshairView)
        removeSafe(hudView)
        removeSafe(virtualBarView)
        bubbleView = null
        menuView = null
        crosshairView = null
        hudView = null
        virtualBarView = null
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

    private fun prefs() = getSharedPreferences("bedrock_client_prefs", Context.MODE_PRIVATE)

    private fun getBindIndex(slot: Int): Int {
        val def = when (slot) {
            1 -> 2 // God Armor
            2 -> 0 // Creative
            else -> 10 // TP to Base
        }
        return prefs().getInt("bind_$slot", def).coerceIn(0, quickBindOptions.lastIndex)
    }

    private fun cycleBind(slot: Int) {
        val next = (getBindIndex(slot) + 1) % quickBindOptions.size
        prefs().edit().putInt("bind_$slot", next).apply()
        if (virtualBarView != null) {
            removeSafe(virtualBarView)
            virtualBarView = null
            createVirtualBar()
        }
        val (label, _) = quickBindOptions[next]
        Toast.makeText(this, "B$slot → $label", Toast.LENGTH_SHORT).show()
    }

    private fun runBind(slot: Int) {
        val (label, action) = quickBindOptions[getBindIndex(slot)]
        when (action) {
            "__CROSSHAIR__" -> toggleCrosshair()
            "__HUD__" -> toggleHud()
            "__BASE_TP__" -> {
                val bx = prefs().getString("base_x", "0")?.ifEmpty { "0" } ?: "0"
                val bz = prefs().getString("base_z", "0")?.ifEmpty { "0" } ?: "0"
                copyCmd("/tp @s $bx ~ $bz")
            }
            else -> copyCmd(action, "B$slot ($label): $action")
        }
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
            x = dp(18)
            y = dp(180)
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
                    val dx = (event.rawX - touchX).roundToInt()
                    val dy = (event.rawY - touchY).roundToInt()
                    if (abs(dx) > 8 || abs(dy) > 8) {
                        moved = true
                        longPressRunnable?.let { handler.removeCallbacks(it) }
                    }
                    bubbleParams.x = initialX + dx
                    bubbleParams.y = initialY + dy
                    windowManager.updateViewLayout(bubble, bubbleParams)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    longPressRunnable?.let { handler.removeCallbacks(it) }
                    if (!moved && !longPressed) {
                        val now = System.currentTimeMillis()
                        if (now - lastTapMs < 320L) {
                            // Double-tap secret trigger: execute B1 instantly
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
        val vis = if (stealthHidden) View.GONE else View.VISIBLE
        crosshairView?.visibility = vis
        hudView?.visibility = vis
        virtualBarView?.visibility = vis
        if (stealthHidden && menuView != null) {
            removeSafe(menuView)
            menuView = null
        }
        bubbleView?.alpha = if (stealthHidden) 0.35f else 1.0f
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
        Toast.makeText(this, "Virtual Buttons ON (drag to move)", Toast.LENGTH_SHORT).show()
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
            y = dp(72)
        }

        val barBg = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(Color.parseColor("#CC111613"))
            setStroke(dp(1), Color.parseColor("#52A535"))
        }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = barBg
            setPadding(dp(6), dp(5), dp(6), dp(5))
        }

        // Drag handle
        val handle = TextView(this).apply {
            text = "⋮⋮"
            setTextColor(Color.parseColor("#93A398"))
            textSize = 13f
            setPadding(dp(6), dp(6), dp(8), dp(6))
        }
        var initX = 0
        var initY = 0
        var tx = 0f
        var ty = 0f
        handle.setOnTouchListener { _, event ->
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
                else -> false
            }
        }
        bar.addView(handle)

        for (slot in 1..3) {
            val (label, _) = quickBindOptions[getBindIndex(slot)]
            val shortLabel = label.split(" ").first()
            val btn = Button(this).apply {
                text = "B$slot:$shortLabel"
                textSize = 10f
                setTextColor(Color.WHITE)
                isAllCaps = false
                setBackgroundColor(Color.parseColor("#2C3731"))
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    dp(34)
                )
                lp.setMargins(dp(3), 0, dp(3), 0)
                layoutParams = lp
                setPadding(dp(8), 0, dp(8), 0)
                setOnClickListener { runBind(slot) }
                setOnLongClickListener {
                    cycleBind(slot)
                    true
                }
            }
            bar.addView(btn)
        }

        virtualBarView = bar
        windowManager.addView(bar, virtualBarParams)
    }

    private fun toggleCrosshair() {
        if (crosshairView != null) {
            removeSafe(crosshairView)
            crosshairView = null
            Toast.makeText(this, "Crosshair OFF", Toast.LENGTH_SHORT).show()
            return
        }

        val size = dp(28)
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
                color = Color.parseColor("#8EE070")
                strokeWidth = dp(2).toFloat()
            }

            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                val cx = width / 2f
                val cy = height / 2f
                val len = dp(8).toFloat()
                val gap = dp(3).toFloat()
                canvas.drawLine(cx - len, cy, cx - gap, cy, paint)
                canvas.drawLine(cx + gap, cy, cx + len, cy, paint)
                canvas.drawLine(cx, cy - len, cx, cy - gap, paint)
                canvas.drawLine(cx, cy + gap, cx, cy + len, paint)
            }
        }

        crosshairView = view
        windowManager.addView(view, params)
        Toast.makeText(this, "Crosshair ON", Toast.LENGTH_SHORT).show()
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
            dp(280),
            dp(465),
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
            text = "Secret gestures: Double-tap MC = run B1 • Hold MC = Stealth toggle."
            setTextColor(Color.parseColor("#93A398"))
            textSize = 10f
            setPadding(0, dp(2), 0, dp(6))
        })

        // Client HUD modules
        panel.addView(makeSectionLabel("Client HUD Modules"))
        val hudRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        hudRow.addView(makeSmallButton(
            if (crosshairView != null) "Crosshair: ON" else "Crosshair: OFF",
            if (crosshairView != null) "#3C8527" else "#2C3731"
        ) {
            toggleCrosshair()
            toggleMenu()
        })
        hudRow.addView(makeSmallButton(
            if (hudView != null) "Stats HUD: ON" else "Stats HUD: OFF",
            if (hudView != null) "#3C8527" else "#2C3731"
        ) {
            toggleHud()
            toggleMenu()
        })
        panel.addView(hudRow)

        // Virtual Buttons toggle & bind pickers
        panel.addView(makeSectionLabel("Virtual Quick Buttons (hold B1-B3 to change)"))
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

        val bindRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (slot in 1..3) {
            val (label, _) = quickBindOptions[getBindIndex(slot)]
            bindRow.addView(makeSmallButton("B$slot: ${label.split(" ").first()}") {
                cycleBind(slot)
                toggleMenu()
            })
        }
        panel.addView(bindRow)

        // Saved Base Waypoint
        panel.addView(makeSectionLabel("Base Waypoint"))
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

        panel.addView(makeSectionLabel("Game Modes & Cheats"))
        addButtonGrid(panel, listOf(
            "Creative" to "/gamemode creative",
            "Survival" to "/gamemode survival",
            "Keep Inventory" to "/gamerule keepinventory true",
            "Show Coords" to "/gamerule showcoordinates true",
            "Day Time" to "/time set day",
            "Clear Sky" to "/weather clear",
            "No Mob Grief" to "/gamerule mobgriefing false",
            "OP Sword" to "/give @s netherite_sword 1"
        ))

        panel.addView(makeSectionLabel("God Mode & Buffs"))
        addButtonGrid(panel, listOf(
            "God Armor (Res)" to "/effect @s resistance 999999 255 true",
            "Instant Regen" to "/effect @s regeneration 999999 255 true",
            "Fire Resist" to "/effect @s fire_resistance 999999 0 true",
            "Water Breath" to "/effect @s water_breathing 999999 0 true",
            "Super Strength" to "/effect @s strength 999999 5 true",
            "Speed Boost" to "/effect @s speed 999999 3 true",
            "Super Jump" to "/effect @s jump_boost 999999 3 true",
            "Night Vision" to "/effect @s night_vision 999999 0 true",
            "Clear Effects" to "/effect @s clear",
            "Full Heal" to "/effect @s instant_health 1 255 true"
        ), accentColor = "#3C8527")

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

    private fun addButtonGrid(
        parent: LinearLayout,
        items: List<Pair<String, String>>,
        accentColor: String = "#2C3731"
    ) {
        for (pair in items.chunked(2)) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for ((label, cmd) in pair) {
                row.addView(makeSmallButton(label, accentColor) {
                    copyCmd(cmd)
                })
            }
            parent.addView(row)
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
