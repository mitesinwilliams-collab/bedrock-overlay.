package com.bedrockcompanion.overlay

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var btnToggleOverlay: Button
    private var overlayRunning = false

    private val pickAddonLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            handOffToMinecraft(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusText = findViewById(R.id.statusText)
        btnToggleOverlay = findViewById(R.id.btnToggleOverlay)

        findViewById<Button>(R.id.btnLaunchMinecraft).setOnClickListener {
            launchMinecraft()
        }

        findViewById<Button>(R.id.btnGrantOverlay).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            } else {
                Toast.makeText(this, "Overlay permission already enabled!", Toast.LENGTH_SHORT).show()
            }
        }

        btnToggleOverlay.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Enable 'Display over other apps' first.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (overlayRunning) {
                stopService(Intent(this, OverlayService::class.java))
                overlayRunning = false
            } else {
                val serviceIntent = Intent(this, OverlayService::class.java)
                ContextCompat.startForegroundService(this, serviceIntent)
                overlayRunning = true
            }
            updateStatus()
        }

        findViewById<Button>(R.id.btnImportAddon).setOnClickListener {
            pickAddonLauncher.launch(arrayOf("*/*"))
        }

        updateStatus()
    }

    override fun onResume() {
        super.onResume()
        updateStatus()
    }

    private fun updateStatus() {
        val hasOverlay = Settings.canDrawOverlays(this)
        val installed = packageManager.getLaunchIntentForPackage("com.mojang.minecraftpe") != null
        val mcLabel = if (installed) "Minecraft detected" else "Minecraft not detected"
        val ovLabel = if (hasOverlay) "Overlay allowed" else "Overlay permission needed"
        statusText.text = "$mcLabel  •  $ovLabel"
        btnToggleOverlay.text = if (overlayRunning) {
            "Stop Floating In-Game Menu"
        } else {
            "2. Start Floating In-Game Menu"
        }
    }

    private fun launchMinecraft() {
        val launchIntent = packageManager.getLaunchIntentForPackage("com.mojang.minecraftpe")
        if (launchIntent != null) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(launchIntent)
            return
        }
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("minecraft://")))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "Minecraft Bedrock is not installed on this device.", Toast.LENGTH_LONG).show()
        }
    }

    private fun handOffToMinecraft(uri: Uri) {
        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "*/*")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            setPackage("com.mojang.minecraftpe")
        }
        try {
            startActivity(viewIntent)
        } catch (_: ActivityNotFoundException) {
            val chooser = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/octet-stream")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                startActivity(Intent.createChooser(chooser, "Open with Minecraft"))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(this, "Tap the file directly in your Files app to import.", Toast.LENGTH_LONG).show()
            }
        }
    }
}
