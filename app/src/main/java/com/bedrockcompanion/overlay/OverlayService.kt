package com.bedrockcompanion.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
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
    private lateinit var bubbleParams: WindowManager.LayoutParams
    private lateinit var menuParams: WindowManager.LayoutParams

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        startForeground(101, buildNotification())
        createBubble()
    }

    override fun onDestroy() {
        bubbleView?.let { windowManager.removeView(it) }
        menuView?.let { windowManager.removeView(it) }
        bubbleView = null
        menuView = null
        super.onDestroy()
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
            .setContentTitle("Bedrock Overlay active")
            .setContentText("Tap the floating green MC button while playing.")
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

        bubble.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = bubbleParams.x
                    initialY = bubbleParams.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).roundToInt()
                    val dy = (event.rawY - touchY).roundToInt()
                    if (abs(dx) > 8 || abs(dy) > 8) moved = true
                    bubbleParams.x = initialX + dx
                    bubbleParams.y = initialY + dy
                    windowManager.updateViewLayout(bubble, bubbleParams)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) toggleMenu()
                    true
                }
                else -> false
            }
        }

        bubbleView = bubble
        windowManager.addView(bubble, bubbleParams)
    }

    private fun toggleMenu() {
        if (menuView != null) {
            windowManager.removeView(menuView)
            menuView = null
            return
        }

        menuParams = WindowManager.LayoutParams(
            dp(275),
            dp(430),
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

        val scroll = ScrollView(this).apply {
            background = bg
        }

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }

        panel.addView(TextView(this).apply {
            text = "Bedrock Mod Menu"
            setTextColor(Color.WHITE)
            textSize = 15f
        })

        panel.addView(TextView(this).apply {
            text = "Turn Cheats ON in world settings, tap a button, then Paste in chat."
            setTextColor(Color.parseColor("#93A398"))
            textSize = 10f
            setPadding(0, dp(2), 0, dp(8))
        })

        // Portal calculator
        val rowCoords = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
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

        val resultView = TextView(this).apply {
            text = "Portal /tp helper"
            setTextColor(Color.parseColor("#8EE070"))
            textSize = 11f
            setPadding(0, dp(2), 0, dp(4))
        }

        val calcRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        calcRow.addView(makeSmallButton("To Nether") {
            val x = (inputX.text.toString().toIntOrNull() ?: 0) / 8
            val z = (inputZ.text.toString().toIntOrNull() ?: 0) / 8
            val cmd = "/tp @s $x ~ $z"
            resultView.text = "Copied: $cmd"
            copyCmd(cmd)
        })
        calcRow.addView(makeSmallButton("To Overworld") {
            val x = (inputX.text.toString().toIntOrNull() ?: 0) * 8
            val z = (inputZ.text.toString().toIntOrNull() ?: 0) * 8
            val cmd = "/tp @s $x ~ $z"
            resultView.text = "Copied: $cmd"
            copyCmd(cmd)
        })
        panel.addView(calcRow)
        panel.addView(resultView)

        panel.addView(makeSectionLabel("Game Modes & Cheats"))
        val modeCommands = listOf(
            "Creative" to "/gamemode creative",
            "Survival" to "/gamemode survival",
            "Keep Inventory" to "/gamerule keepinventory true",
            "Show Coords" to "/gamerule showcoordinates true",
            "Day Time" to "/time set day",
            "Clear Sky" to "/weather clear",
            "No Mob Grief" to "/gamerule mobgriefing false",
            "OP Sword" to "/give @s netherite_sword 1"
        )
        addButtonGrid(panel, modeCommands)

        panel.addView(makeSectionLabel("God Mode & Buffs"))
        val godCommands = listOf(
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
        )
        addButtonGrid(panel, godCommands, accentColor = "#3C8527")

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

    private fun copyCmd(cmd: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Minecraft Command", cmd))
        Toast.makeText(this, "Copied: $cmd", Toast.LENGTH_SHORT).show()
    }
}
