package com.harvest.clicky

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.harvest.clicky.settings.AppSettings

class MainActivity : AppCompatActivity() {

    private lateinit var settings: AppSettings
    private lateinit var statusText: TextView

    private val requestMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) toast("Microphone permission is required for push-to-talk")
        refreshStatus()
    }

    private val requestNotif = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        refreshStatus()
    }

    private val overlaySettingsLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        refreshStatus()
    }

    private val projectionLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK && result.data != null) {
            ClickyService.pendingProjectionResultCode = result.resultCode
            ClickyService.pendingProjectionData = result.data
            ContextCompat.startForegroundService(this, Intent(this, ClickyService::class.java))
            toast("Clicky is running — press-and-hold the floating dot to talk")
        } else {
            toast("Screen capture permission is required")
        }
        refreshStatus()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        settings = AppSettings(this)

        val inputAnthropic = findViewById<EditText>(R.id.inputAnthropicKey)
        val inputModel = findViewById<EditText>(R.id.inputClaudeModel)
        val inputElevenKey = findViewById<EditText>(R.id.inputElevenLabsKey)
        val inputVoiceId = findViewById<EditText>(R.id.inputElevenLabsVoiceId)
        val inputAssembly = findViewById<EditText>(R.id.inputAssemblyAiKey)
        statusText = findViewById(R.id.statusText)

        inputAnthropic.setText(settings.anthropicApiKey)
        inputModel.setText(settings.claudeModel)
        inputElevenKey.setText(settings.elevenLabsApiKey)
        inputVoiceId.setText(settings.elevenLabsVoiceId)
        inputAssembly.setText(settings.assemblyAiApiKey)

        findViewById<Button>(R.id.btnSave).setOnClickListener {
            settings.anthropicApiKey = inputAnthropic.text.toString().trim()
            settings.claudeModel = inputModel.text.toString().trim().ifBlank { "claude-sonnet-4-6" }
            settings.elevenLabsApiKey = inputElevenKey.text.toString().trim()
            settings.elevenLabsVoiceId = inputVoiceId.text.toString().trim().ifBlank { "21m00Tcm4TlvDq8ikWAM" }
            settings.assemblyAiApiKey = inputAssembly.text.toString().trim()
            toast("Settings saved")
            refreshStatus()
        }

        findViewById<Button>(R.id.btnOverlayPermission).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                overlaySettingsLauncher.launch(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                )
            } else {
                toast("Already granted")
            }
        }

        findViewById<Button>(R.id.btnMicPermission).setOnClickListener {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                requestMic.launch(Manifest.permission.RECORD_AUDIO)
            } else {
                toast("Already granted")
            }
        }

        findViewById<Button>(R.id.btnNotifPermission).setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                requestNotif.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                toast("Already granted")
            }
        }

        findViewById<Button>(R.id.btnAccessibilityPermission).setOnClickListener {
            if (!isAccessibilityServiceEnabled()) {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            } else {
                toast("Already granted")
            }
        }

        findViewById<Button>(R.id.btnStart).setOnClickListener { startClicky() }
        findViewById<Button>(R.id.btnStop).setOnClickListener {
            stopService(Intent(this, ClickyService::class.java))
            toast("Clicky stopped")
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun startClicky() {
        if (!settings.isComplete()) {
            toast("Fill in all four API fields and save first")
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            toast("Grant the overlay permission first")
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            toast("Grant the microphone permission first")
            return
        }

        val pm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projectionLauncher.launch(pm.createScreenCaptureIntent())
    }

    private fun refreshStatus() {
        val overlayOk = Settings.canDrawOverlays(this)
        val micOk = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val notifOk = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val accessibilityOk = isAccessibilityServiceEnabled()
        statusText.text = buildString {
            append(if (overlayOk) "✓ overlay  " else "✗ overlay  ")
            append(if (micOk) "✓ mic  " else "✗ mic  ")
            append(if (notifOk) "✓ notifications  " else "✗ notifications  ")
            append(if (accessibilityOk) "✓ accessibility (tap enabled)" else "○ accessibility (point-only)")
        }
    }

    private fun isAccessibilityServiceEnabled(): Boolean {
        val expected = "$packageName/${ClickyAccessibilityService::class.java.canonicalName}"
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
        return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
