package com.example.zer0

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class AssistantDialogActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var tvHeardText: TextView
    private lateinit var tvFeedback: TextView
    private lateinit var siriOrb: SiriOrbView
    private lateinit var siriCard: View
    private val handler = Handler(Looper.getMainLooper())

    private val dismissRunnable = Runnable {
        closeWithSleep()
    }

    private val updateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            intent ?: return

            if (intent.hasExtra(EXTRA_AUDIO_LEVEL)) {
                val level = intent.getFloatExtra(EXTRA_AUDIO_LEVEL, 0.15f)
                siriOrb.setAudioLevel(level)
            }

            val orbState = intent.getStringExtra(EXTRA_ORB_STATE)
            if (!orbState.isNullOrBlank()) {
                when (orbState) {
                    "SPEAKING" -> siriOrb.setOrbState(SiriOrbView.State.SPEAKING)
                    "IDLE" -> siriOrb.setOrbState(SiriOrbView.State.IDLE)
                    else -> siriOrb.setOrbState(SiriOrbView.State.LISTENING)
                }
            }

            val heard = intent.getStringExtra(EXTRA_HEARD)
            val feedback = intent.getStringExtra(EXTRA_FEEDBACK)
            val status = intent.getStringExtra(EXTRA_STATUS)
            val hasTextUpdate = !heard.isNullOrBlank() || !feedback.isNullOrBlank() || !status.isNullOrBlank()

            if (!heard.isNullOrBlank()) {
                tvHeardText.text = "\"$heard\""
            }
            if (!feedback.isNullOrBlank()) {
                tvFeedback.text = feedback
            }
            if (!status.isNullOrBlank()) {
                tvStatus.text = status
            }

            if (hasTextUpdate || intent.hasExtra(EXTRA_DISMISS)) {
                val autoDismiss = intent.getBooleanExtra(EXTRA_DISMISS, false)
                handler.removeCallbacks(dismissRunnable)
                if (autoDismiss) {
                    handler.postDelayed(dismissRunnable, 2800)
                } else {
                    handler.postDelayed(dismissRunnable, 12000)
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
            val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
            km.requestDismissKeyguard(this, null)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            )
        }

        setContentView(R.layout.activity_assistant_dialog)

        tvStatus = findViewById(R.id.tvStatus)
        tvHeardText = findViewById(R.id.tvHeardText)
        tvFeedback = findViewById(R.id.tvFeedback)
        siriOrb = findViewById(R.id.siriOrb)
        siriCard = findViewById(R.id.siriCard)

        siriOrb.setOrbState(SiriOrbView.State.LISTENING)
        animateCardIn()
        applyIntentState(intent)

        setupSuggestionChip(R.id.chipTime, "what time is it")
        setupSuggestionChip(R.id.chipFlashlight, "flashlight on")
        setupSuggestionChip(R.id.chipBattery, "battery level")
        setupSuggestionChip(R.id.chipYouTube, "open youtube")

        ContextCompat.registerReceiver(
            this,
            updateReceiver,
            IntentFilter(ACTION_UPDATE_GUI),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        findViewById<View>(R.id.rootContainer).setOnClickListener {
            closeWithSleep()
        }

        siriOrb.setOnClickListener {
            handler.removeCallbacks(dismissRunnable)
            handler.postDelayed(dismissRunnable, 12000)
            tvStatus.text = "Listening"
            tvFeedback.text = "I'm listening..."
            siriOrb.setOrbState(SiriOrbView.State.LISTENING)
        }

        handler.postDelayed(dismissRunnable, 12000)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyIntentState(intent)
        handler.removeCallbacks(dismissRunnable)
        handler.postDelayed(dismissRunnable, 12000)
    }

    private fun applyIntentState(intent: Intent?) {
        val initialPrompt = intent?.getStringExtra(EXTRA_FEEDBACK) ?: "Go ahead, I'm listening..."
        val initialStatus = intent?.getStringExtra(EXTRA_STATUS) ?: "Listening"
        tvFeedback.text = initialPrompt
        tvStatus.text = initialStatus
        tvHeardText.text = "Say a command..."
        siriOrb.setOrbState(SiriOrbView.State.LISTENING)
    }

    private fun setupSuggestionChip(viewId: Int, command: String) {
        findViewById<TextView>(viewId).setOnClickListener {
            val serviceIntent = Intent(this, VoiceControlService::class.java).apply {
                action = VoiceControlService.ACTION_RUN_COMMAND
                putExtra(VoiceControlService.EXTRA_COMMAND_TEXT, command)
            }
            startService(serviceIntent)
        }
    }

    private fun animateCardIn() {
        siriCard.translationY = 180f
        siriCard.alpha = 0f
        siriCard.animate()
            .translationY(0f)
            .alpha(1f)
            .setDuration(260)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    private fun closeWithSleep() {
        val sleepIntent = Intent(this, VoiceControlService::class.java).apply {
            action = VoiceControlService.ACTION_SLEEP_ASSISTANT
        }
        startService(sleepIntent)
        finishAndRemoveTask()
    }

    override fun onDestroy() {
        handler.removeCallbacks(dismissRunnable)
        try {
            unregisterReceiver(updateReceiver)
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    companion object {
        const val ACTION_UPDATE_GUI = "com.example.zer0.ACTION_UPDATE_GUI"
        const val EXTRA_HEARD = "extra_heard"
        const val EXTRA_FEEDBACK = "extra_feedback"
        const val EXTRA_STATUS = "extra_status"
        const val EXTRA_DISMISS = "extra_dismiss"
        const val EXTRA_AUDIO_LEVEL = "extra_audio_level"
        const val EXTRA_ORB_STATE = "extra_orb_state"
    }
}
