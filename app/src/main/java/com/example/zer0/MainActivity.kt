package com.example.zer0

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.net.toUri

class MainActivity : AppCompatActivity() {

    private lateinit var voicePrintManager: VoicePrintManager
    private lateinit var mainOrb: SiriOrbView
    private lateinit var tvVoiceStatus: TextView
    private lateinit var tvServiceBadge: TextView
    private lateinit var btnEnroll: Button
    private lateinit var btnReset: Button
    private lateinit var btnOverlay: Button
    private lateinit var btnAccessibility: Button
    private lateinit var btnBatteryOpt: Button
    private var pendingAction: (() -> Unit)? = null

    private val micPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                requestNotificationPermissionIfNeeded()
                pendingAction?.invoke()
            } else {
                Toast.makeText(this, "Microphone permission is required", Toast.LENGTH_SHORT).show()
            }
            pendingAction = null
        }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ -> }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        voicePrintManager = VoicePrintManager(this)
        mainOrb = findViewById(R.id.mainOrb)
        tvVoiceStatus = findViewById(R.id.tvVoiceStatus)
        tvServiceBadge = findViewById(R.id.tvServiceBadge)
        btnEnroll = findViewById(R.id.btnEnroll)
        btnReset = findViewById(R.id.btnReset)
        btnOverlay = findViewById(R.id.btnOverlay)
        btnAccessibility = findViewById(R.id.btnAccessibility)
        btnBatteryOpt = findViewById(R.id.btnBatteryOpt)

        mainOrb.setOrbState(SiriOrbView.State.IDLE)
        mainOrb.setOnClickListener {
            withMicPermission { triggerSiriManually() }
        }

        btnEnroll.setOnClickListener {
            withMicPermission { startVoiceEnrollment() }
        }

        btnReset.setOnClickListener {
            voicePrintManager.clearEnrollment()
            Toast.makeText(this, "Voice reset. You can now enroll again.", Toast.LENGTH_SHORT).show()
            refreshUI()
        }

        findViewById<Button>(R.id.btnTalkNow).setOnClickListener {
            withMicPermission { triggerSiriManually() }
        }

        btnOverlay.setOnClickListener {
            requestOverlayPermission()
        }

        btnAccessibility.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        btnBatteryOpt.setOnClickListener {
            requestIgnoreBatteryOptimizations()
        }

        refreshUI()

        if (voicePrintManager.isEnrolled()) {
            checkAndAutoStartService()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshUI()
    }

    private fun refreshUI() {
        val enrolled = voicePrintManager.isEnrolled()
        if (enrolled) {
            tvVoiceStatus.text = "Enrolled & Locked — Only YOUR voice wakes Zer0 (even when screen is locked)."
            btnEnroll.visibility = View.GONE
            btnReset.visibility = View.VISIBLE
            tvServiceBadge.text = "Active • Say \"Hey Zero\" or tap Orb"
            mainOrb.setOrbState(SiriOrbView.State.LISTENING)
        } else {
            tvVoiceStatus.text = "Not Enrolled — Enroll your voice once so Zer0 responds only to you."
            btnEnroll.visibility = View.VISIBLE
            btnEnroll.isEnabled = true
            btnEnroll.text = "Enroll My Voice (Say \"Hey Zero\")"
            btnReset.visibility = View.GONE
            tvServiceBadge.text = "Setup Required • Tap Enroll below"
            mainOrb.setOrbState(SiriOrbView.State.IDLE)
        }

        val overlayGranted = Settings.canDrawOverlays(this)
        btnOverlay.text = if (overlayGranted) {
            "Display Over Other Apps: Enabled ✓"
        } else {
            "Enable Display Over Other Apps (Required for Popup)"
        }

        val accEnabled = UnlockAccessibilityService.instance != null
        btnAccessibility.text = if (accEnabled) {
            "Accessibility Service: Enabled ✓"
        } else {
            "Enable Accessibility (Lock / Unlock / Home)"
        }

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        btnBatteryOpt.text = if (pm.isIgnoringBatteryOptimizations(packageName)) {
            "Background Running: Unrestricted ✓"
        } else {
            "Allow Background Running (No Battery Restriction)"
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun triggerSiriManually() {
        startVoiceService()
        val intent = Intent(this, VoiceControlService::class.java).apply {
            action = VoiceControlService.ACTION_MANUAL_WAKE
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
    }

    private fun requestOverlayPermission() {
        if (!Settings.canDrawOverlays(this)) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                "package:$packageName".toUri()
            )
            startActivity(intent)
        } else {
            Toast.makeText(this, "Display over other apps is already enabled", Toast.LENGTH_SHORT).show()
        }
    }

    private fun requestIgnoreBatteryOptimizations() {
        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!powerManager.isIgnoringBatteryOptimizations(packageName)) {
            try {
                @SuppressLint("BatteryLife")
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = "package:$packageName".toUri()
                }
                startActivity(intent)
            } catch (e: Exception) {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        } else {
            Toast.makeText(this, "Battery optimization is already disabled for Zer0", Toast.LENGTH_SHORT).show()
        }
    }

    private fun checkAndAutoStartService() {
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (granted) {
            startVoiceService()
        }
    }

    private fun withMicPermission(action: () -> Unit) {
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (granted) {
            action()
        } else {
            pendingAction = action
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    @SuppressLint("MissingPermission")
    private fun startVoiceEnrollment() {
        btnEnroll.isEnabled = false
        btnEnroll.text = "Listening... Say \"Hey Zero\" now (2s)"
        mainOrb.setOrbState(SiriOrbView.State.LISTENING)
        mainOrb.setAudioLevel(0.8f)

        Thread {
            val sampleRate = 16000
            val totalSamples = sampleRate * 2
            val buffer = ShortArray(totalSamples)
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )

            val recorder = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf, 4096)
            )

            var offset = 0
            if (recorder.state == AudioRecord.STATE_INITIALIZED) {
                recorder.startRecording()
                while (offset < totalSamples) {
                    val read = recorder.read(buffer, offset, totalSamples - offset)
                    if (read > 0) offset += read else break
                }
                recorder.stop()
            }
            recorder.release()

            val success = offset > 0 && voicePrintManager.enrollSamples(listOf(buffer), sampleRate)
            runOnUiThread {
                if (success) {
                    Toast.makeText(this, "Voice enrolled! Say \"Hey Zero\" anytime.", Toast.LENGTH_LONG).show()
                    startVoiceService()
                } else {
                    Toast.makeText(this, "Failed to record clear voice. Please try again.", Toast.LENGTH_SHORT).show()
                }
                refreshUI()
            }
        }.start()
    }

    private fun startVoiceService() {
        requestNotificationPermissionIfNeeded()
        val intent = Intent(this, VoiceControlService::class.java)
        startForegroundService(intent)
    }
}
