package com.example.zer0

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.MediaStore
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.StorageService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

class VoiceControlService : Service(), TextToSpeech.OnInitListener {

    private var model: Model? = null
    private var recognizer: Recognizer? = null
    private var audioRecord: AudioRecord? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private lateinit var voicePrintManager: VoicePrintManager

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    @Volatile
    private var isTtsSpeaking = false

    private val isListening = AtomicBoolean(false)
    private var listenThread: Thread? = null

    private val sampleRate = 16000
    private val ringBufferSize = sampleRate * 2 // 2 seconds ring buffer
    private val ringBuffer = ShortArray(ringBufferSize)
    private var ringIndex = 0
    private var lastLevelEmitMs = 0L

    private val channelId = "offline_voice_channel"
    private val alertChannelId = "siri_wake_channel"
    private val notificationId = 1
    private val wakeNotificationId = 2

    @Volatile
    private var isAwake = false
    private val handler = Handler(Looper.getMainLooper())
    private val commandTimeoutMs = 12000L

    private val jokes = listOf(
        "Why do programmers prefer dark mode? Because light attracts bugs.",
        "I told my phone a joke about Wi-Fi, but it didn't get the connection.",
        "Why was the smartphone wearing glasses? Because it lost its contacts."
    )

    private val sleepRunnable = Runnable {
        isAwake = false
        updateNotification("Say \"Hey Zero\" to wake...")
        sendGuiUpdate(
            heard = "",
            feedback = "Going to sleep. Say \"Hey Zero\" anytime.",
            status = "Sleeping",
            orbState = "IDLE",
            dismiss = true
        )
        Log.d("VoiceCommand", "Awake timeout -> back to sleep mode")
    }

    override fun onCreate() {
        super.onCreate()
        if (!hasRecordAudioPermission()) {
            Log.e("VoiceControl", "RECORD_AUDIO permission missing; stopping VoiceControlService.")
            stopSelf()
            return
        }
        voicePrintManager = VoicePrintManager(this)
        createNotificationChannels()
        val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else {
            0
        }
        ServiceCompat.startForeground(
            this,
            notificationId,
            buildNotification("Say \"Hey Zero\" to wake..."),
            fgType
        )
        acquireWakeLock()
        tts = TextToSpeech(this, this)
        initVoskModel()
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val res = tts?.setLanguage(Locale.US)
            ttsReady = res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
            tts?.setPitch(1.05f)
            tts?.setSpeechRate(1.05f)
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    isTtsSpeaking = true
                    if (isAwake) {
                        sendGuiUpdate(orbState = "SPEAKING", audioLevel = 0.65f)
                    }
                }

                override fun onDone(utteranceId: String?) {
                    handler.postDelayed({
                        isTtsSpeaking = false
                        if (isAwake) {
                            sendGuiUpdate(orbState = "LISTENING", audioLevel = 0.15f)
                        }
                    }, 350)
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    isTtsSpeaking = false
                }
            })
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (wakeLock == null || wakeLock?.isHeld == false) {
            acquireWakeLock()
        }
        if (model != null && !isListening.get()) {
            startListening()
        }

        when (intent?.action) {
            ACTION_MANUAL_WAKE -> {
                handler.post { activateAssistant() }
            }
            ACTION_SLEEP_ASSISTANT -> {
                handler.removeCallbacks(sleepRunnable)
                isAwake = false
                updateNotification("Say \"Hey Zero\" to wake...")
            }
            ACTION_RUN_COMMAND -> {
                val cmd = intent.getStringExtra(EXTRA_COMMAND_TEXT)
                if (!cmd.isNullOrBlank()) {
                    isAwake = true
                    handler.post { executeCommand(cmd.lowercase().trim()) }
                }
            }
        }
        return START_STICKY
    }

    @SuppressLint("WakelockTimeout")
    private fun acquireWakeLock() {
        // Foreground wake-word service intentionally keeps CPU awake while user keeps assistant active
        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "Zer0Voice::MicWakeLock"
        ).apply {
            acquire()
        }
    }

    private fun initVoskModel() {
        StorageService.unpack(
            this,
            "model-small-en-us-0.15",
            "model",
            { unpackedModel ->
                model = unpackedModel
                startListening()
            },
            { exception ->
                Log.e("VoiceControl", "Model unpack failed: ${exception.message}")
            }
        )
    }

    @SuppressLint("MissingPermission")
    private fun startListening() {
        val loadedModel = model ?: return
        if (isListening.get()) return

        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val bufferSize = maxOf(minBuf, 4096)

        audioRecord = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferSize
        )

        if (audioRecord?.state != AudioRecord.STATE_INITIALIZED) {
            Log.e("VoiceControl", "AudioRecord failed to initialize")
            return
        }

        recognizer = Recognizer(loadedModel, sampleRate.toFloat())
        isListening.set(true)
        audioRecord?.startRecording()

        listenThread = Thread {
            val readBuf = ShortArray(2048)
            while (isListening.get()) {
                val read = audioRecord?.read(readBuf, 0, readBuf.size) ?: -1
                if (read > 0) {
                    // Prevent Zer0 from hearing its own TTS response
                    if (isTtsSpeaking) continue

                    appendToRingBuffer(readBuf, read)
                    emitAudioLevelIfAwake(readBuf, read)

                    val rec = recognizer ?: continue
                    val isFinal = rec.acceptWaveForm(readBuf, read)
                    if (isFinal) {
                        parseVoiceText(rec.result, isPartial = false)
                    } else {
                        parseVoiceText(rec.partialResult, isPartial = true)
                    }
                }
            }
        }.apply { start() }

        Log.d("VoiceControl", "Started listening locally with Siri UI & speaker verification...")
    }

    private fun emitAudioLevelIfAwake(data: ShortArray, count: Int) {
        if (!isAwake) return
        val now = System.currentTimeMillis()
        if (now - lastLevelEmitMs < 65L) return
        lastLevelEmitMs = now

        var sumSq = 0.0
        for (i in 0 until count) {
            val s = data[i].toDouble()
            sumSq += s * s
        }
        val rms = sqrt(sumSq / count.coerceAtLeast(1))
        val normalized = ((rms - 120.0) / 3500.0).toFloat().coerceIn(0.12f, 1.0f)
        sendGuiUpdate(audioLevel = normalized)
    }

    private fun appendToRingBuffer(data: ShortArray, count: Int) {
        for (i in 0 until count) {
            ringBuffer[ringIndex] = data[i]
            ringIndex = (ringIndex + 1) % ringBufferSize
        }
    }

    private fun getRecentPcm(): ShortArray {
        val out = ShortArray(ringBufferSize)
        val firstPart = ringBufferSize - ringIndex
        System.arraycopy(ringBuffer, ringIndex, out, 0, firstPart)
        System.arraycopy(ringBuffer, 0, out, firstPart, ringIndex)
        return out
    }

    private fun extractText(jsonStr: String?, isPartial: Boolean): String {
        if (jsonStr.isNullOrBlank()) return ""
        val obj = JSONObject(jsonStr)
        val key = if (isPartial) "partial" else "text"
        return obj.optString(key, "").lowercase().trim()
    }

    private fun isWakeWord(text: String): Boolean {
        return text.contains("hey zero") ||
            text.contains("hey hero") ||
            text.contains("hey siro") ||
            text.contains("hey zorro") ||
            text.contains("a zero") ||
            text.contains("the zero") ||
            text == "zero"
    }

    private fun cleanCommandText(text: String): String {
        var clean = text
        val wakePhrases = listOf("hey zero", "hey hero", "hey siro", "hey zorro", "a zero", "the zero", "zero")
        for (phrase in wakePhrases) {
            clean = clean.replace(phrase, "")
        }
        return clean.trim()
    }

    private fun parseVoiceText(jsonStr: String?, isPartial: Boolean) {
        try {
            val text = extractText(jsonStr, isPartial)
            if (text.isEmpty()) return

            Log.d("VoiceCommand", "Heard (${if (isPartial) "partial" else "final"}): $text")

            if (!isAwake && isWakeWord(text)) {
                val recentAudio = getRecentPcm()
                if (voicePrintManager.isOwnerVoice(recentAudio, sampleRate)) {
                    handler.post { activateAssistant() }
                } else {
                    Log.d("VoiceCommand", "Wake word ignored: voice did not match owner")
                }
                return
            }

            if (isAwake) {
                if (isPartial) {
                    val cleanPartial = cleanCommandText(text)
                    if (cleanPartial.isNotEmpty()) {
                        sendGuiUpdate(heard = cleanPartial, status = "Hearing you...")
                    }
                } else {
                    val cleanCmd = cleanCommandText(text)
                    if (cleanCmd.isNotEmpty()) {
                        handler.post { executeCommand(cleanCmd) }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("VoiceCommand", "Parse error: ${e.message}")
        }
    }

    private fun activateAssistant() {
        isAwake = true
        resetSleepTimer()

        updateNotification("Listening... Say a command")
        Log.d("VoiceCommand", "Assistant AWAKENED for owner!")

        playSiriChime()
        wakeScreenOnly()
        openAssistantGUI("Go ahead, I'm listening...")
        speak("Uh-huh?")
    }

    private fun playSiriChime() {
        var toneGen: ToneGenerator? = null
        try {
            toneGen = ToneGenerator(AudioManager.STREAM_MUSIC, 75)
            toneGen.startTone(ToneGenerator.TONE_PROP_BEEP2, 160)
            handler.postDelayed({ toneGen.release() }, 250)
        } catch (e: Exception) {
            toneGen?.release()
            Log.w("VoiceCommand", "Chime failed: ${e.message}")
        }
    }

    private fun speak(text: String) {
        if (!ttsReady || text.isBlank()) return
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "zer0_${System.currentTimeMillis()}")
    }

    private fun openAssistantGUI(initialFeedback: String) {
        val intent = Intent(this, AssistantDialogActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(AssistantDialogActivity.EXTRA_FEEDBACK, initialFeedback)
            putExtra(AssistantDialogActivity.EXTRA_STATUS, "Listening")
        }

        val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if (km.isKeyguardLocked && !Settings.canDrawOverlays(this)) {
            showFullScreenWakeNotification(intent, initialFeedback)
        }
        try {
            startActivity(intent)
        } catch (e: Exception) {
            Log.w("VoiceCommand", "Direct activity start blocked, using fullScreenIntent: ${e.message}")
            showFullScreenWakeNotification(intent, initialFeedback)
        }
    }

    private fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun hasNotificationPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun showFullScreenWakeNotification(activityIntent: Intent, message: String) {
        if (!hasNotificationPermission()) return
        val fullScreenPendingIntent = PendingIntent.getActivity(
            this,
            100,
            activityIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, alertChannelId)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Zer0 Assistant")
            .setContentText(message)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setAutoCancel(true)
            .setFullScreenIntent(fullScreenPendingIntent, true)
            .build()

        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(wakeNotificationId, notification)
        handler.postDelayed({ manager.cancel(wakeNotificationId) }, 4000)
    }

    private fun sendGuiUpdate(
        heard: String = "",
        feedback: String = "",
        status: String = "",
        orbState: String = "",
        audioLevel: Float? = null,
        dismiss: Boolean = false
    ) {
        val intent = Intent(AssistantDialogActivity.ACTION_UPDATE_GUI).apply {
            setPackage(packageName)
            if (heard.isNotEmpty()) putExtra(AssistantDialogActivity.EXTRA_HEARD, heard)
            if (feedback.isNotEmpty()) putExtra(AssistantDialogActivity.EXTRA_FEEDBACK, feedback)
            if (status.isNotEmpty()) putExtra(AssistantDialogActivity.EXTRA_STATUS, status)
            if (orbState.isNotEmpty()) putExtra(AssistantDialogActivity.EXTRA_ORB_STATE, orbState)
            if (audioLevel != null) putExtra(AssistantDialogActivity.EXTRA_AUDIO_LEVEL, audioLevel)
            if (dismiss) putExtra(AssistantDialogActivity.EXTRA_DISMISS, true)
        }
        sendBroadcast(intent)
    }

    private fun resetSleepTimer() {
        handler.removeCallbacks(sleepRunnable)
        handler.postDelayed(sleepRunnable, commandTimeoutMs)
    }

    private fun respondAndStayAwake(heard: String, answer: String, status: String = "Listening") {
        resetSleepTimer()
        sendGuiUpdate(heard = heard, feedback = answer, status = status)
        speak(answer)
    }

    private fun respondAndFinish(heard: String, answer: String, status: String = "Done") {
        sendGuiUpdate(heard = heard, feedback = answer, status = status, dismiss = true)
        speak(answer)
        finishCommand()
    }

    private fun executeCommand(text: String) {
        when {
            text.contains("unlock phone") || text.contains("open lock") || text.contains("unlock") -> {
                sendGuiUpdate(heard = text, feedback = "Unlocking your phone...", status = "Unlocking")
                speak("Unlocking your phone.")
                wakeScreenAndSwipe()
                resetSleepTimer()
                handler.postDelayed({
                    sendGuiUpdate(heard = text, feedback = "Phone unlocked. What's next?", status = "Listening")
                }, 1200)
            }

            text.contains("lock screen") || text.contains("lock phone") || text.contains("lock device") -> {
                val locked = UnlockAccessibilityService.instance?.lockDeviceScreen() == true
                if (locked) {
                    respondAndFinish(text, "Locking your screen.", "Locked")
                } else {
                    respondAndStayAwake(text, "Please enable Accessibility service to lock the screen.")
                }
            }

            text.contains("go home") || text.contains("home screen") -> {
                UnlockAccessibilityService.instance?.performHome()
                respondAndFinish(text, "Going to the home screen.", "Home")
            }

            text.contains("go back") || text == "back" -> {
                UnlockAccessibilityService.instance?.performBack()
                respondAndStayAwake(text, "Going back.")
            }

            text.contains("notification") -> {
                UnlockAccessibilityService.instance?.openNotifications()
                respondAndFinish(text, "Opening notifications.", "Notifications")
            }

            text.contains("flashlight on") || text.contains("torch on") ||
                text.contains("turn on flashlight") || text.contains("turn on torch") -> {
                val ok = setFlashlight(true)
                val msg = if (ok) "Flashlight turned on." else "Could not turn on flashlight."
                respondAndStayAwake(text, msg)
            }

            text.contains("flashlight off") || text.contains("torch off") ||
                text.contains("turn off flashlight") || text.contains("turn off torch") -> {
                val ok = setFlashlight(false)
                val msg = if (ok) "Flashlight turned off." else "Could not turn off flashlight."
                respondAndStayAwake(text, msg)
            }

            text.contains("volume up") || text.contains("louder") || text.contains("increase volume") -> {
                adjustVolume(AudioManager.ADJUST_RAISE)
                respondAndStayAwake(text, "Turning the volume up.")
            }

            text.contains("volume down") || text.contains("quieter") || text.contains("decrease volume") -> {
                adjustVolume(AudioManager.ADJUST_LOWER)
                respondAndStayAwake(text, "Turning the volume down.")
            }

            text.contains("mute") || text.contains("silence") -> {
                adjustVolume(AudioManager.ADJUST_MUTE)
                respondAndStayAwake(text, "Audio muted.")
            }

            text.contains("time") -> {
                val timeStr = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date())
                respondAndStayAwake(text, "It's $timeStr.")
            }

            text.contains("date") || text.contains("what day") || text.contains("today") -> {
                val dateStr = SimpleDateFormat("EEEE, MMMM d", Locale.getDefault()).format(Date())
                respondAndStayAwake(text, "Today is $dateStr.")
            }

            text.contains("battery") || text.contains("charge") -> {
                respondAndStayAwake(text, getBatteryStatusText())
            }

            text.contains("who are you") || text.contains("your name") -> {
                respondAndStayAwake(text, "I'm Zer0, your personal offline voice assistant.")
            }

            text.contains("how are you") -> {
                respondAndStayAwake(text, "I'm doing great and ready to help!")
            }

            text == "hello" || text == "hi" || text.contains("good morning") || text.contains("good evening") -> {
                respondAndStayAwake(text, "Hello! What can I do for you?")
            }

            text.contains("thank") -> {
                respondAndFinish(text, "You're welcome!", "Done")
            }

            text.contains("joke") -> {
                respondAndStayAwake(text, jokes.random())
            }

            text.contains("cancel") || text.contains("dismiss") || text.contains("close") ||
                text.contains("never mind") || text == "bye" || text == "stop" -> {
                respondAndFinish(text, "Okay, talk to you later.", "Dismissed")
            }

            text.contains("open settings") || text == "settings" -> {
                wakeScreenAndSwipe()
                launchSystemIntent(Intent(Settings.ACTION_SETTINGS))
                respondAndFinish(text, "Opening Settings...", "Opening App")
            }

            text.contains("open camera") || text == "camera" -> {
                wakeScreenAndSwipe()
                val launched = launchAppByPackage("com.android.camera") ||
                    launchSystemIntent(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))
                val msg = if (launched) "Opening Camera..." else "Camera app not found."
                respondAndFinish(text, msg, "Camera")
            }

            text.contains("open whatsapp") || text == "whatsapp" -> {
                wakeScreenAndSwipe()
                val ok = launchAppByNameOrPackage("whatsapp", "com.whatsapp")
                respondAndFinish(text, if (ok) "Opening WhatsApp..." else "WhatsApp is not installed.", "WhatsApp")
            }

            text.contains("open youtube") || text == "youtube" -> {
                wakeScreenAndSwipe()
                val ok = launchAppByNameOrPackage("youtube", "com.google.android.youtube")
                respondAndFinish(text, if (ok) "Opening YouTube..." else "YouTube is not installed.", "YouTube")
            }

            text.startsWith("open ") -> {
                val appQuery = text.removePrefix("open ").trim()
                if (appQuery.isNotEmpty()) {
                    wakeScreenAndSwipe()
                    val ok = launchAppByNameOrPackage(appQuery, null)
                    if (ok) {
                        respondAndFinish(text, "Opening $appQuery...", "Opening App")
                    } else {
                        respondAndStayAwake(text, "I couldn't find an app named $appQuery.")
                    }
                }
            }

            else -> {
                respondAndStayAwake(text, "I didn't quite catch a command for \"$text\".")
            }
        }
    }

    private fun setFlashlight(enabled: Boolean): Boolean {
        return try {
            val cm = getSystemService(Context.CAMERA_SERVICE) as CameraManager
            for (id in cm.cameraIdList) {
                val hasFlash = cm.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                if (hasFlash) {
                    cm.setTorchMode(id, enabled)
                    return true
                }
            }
            false
        } catch (e: Exception) {
            Log.e("VoiceCommand", "Flashlight error: ${e.message}")
            false
        }
    }

    private fun adjustVolume(direction: Int) {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
    }

    private fun getBatteryStatusText(): String {
        val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val statusIntent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val status = statusIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        return if (isCharging) {
            "Your battery is at $level percent and charging."
        } else {
            "Your battery is at $level percent."
        }
    }

    private fun finishCommand() {
        handler.removeCallbacks(sleepRunnable)
        isAwake = false
        updateNotification("Say \"Hey Zero\" to wake...")
    }

    @Suppress("DEPRECATION")
    private fun wakeScreenOnly() {
        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        val screenWakeLock = powerManager.newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
            "Zer0Voice::ScreenWakeLock"
        )
        screenWakeLock.acquire(3000L)
    }

    private fun wakeScreenAndSwipe() {
        wakeScreenOnly()
        UnlockAccessibilityService.instance?.swipeUpToUnlock()
    }

    private fun launchSystemIntent(intent: Intent): Boolean {
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
            true
        } catch (e: Exception) {
            Log.w("VoiceCommand", "Intent launch failed: ${e.message}")
            false
        }
    }

    private fun launchAppByPackage(packageName: String): Boolean {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName) ?: return false
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(launchIntent)
        return true
    }

    private fun launchAppByNameOrPackage(appName: String, preferredPackage: String?): Boolean {
        if (!preferredPackage.isNullOrBlank() && launchAppByPackage(preferredPackage)) {
            return true
        }
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val apps = packageManager.queryIntentActivities(mainIntent, 0)
        val target = apps.firstOrNull {
            val label = it.loadLabel(packageManager).toString().lowercase()
            label.contains(appName)
        } ?: return false

        return launchAppByPackage(target.activityInfo.packageName)
    }

    private fun updateNotification(contentText: String) {
        if (!hasNotificationPermission()) return
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(notificationId, buildNotification(contentText))
    }

    private fun createNotificationChannels() {
        val manager = getSystemService(NotificationManager::class.java)
        val serviceChannel = NotificationChannel(
            channelId,
            "Offline Voice Control",
            NotificationManager.IMPORTANCE_LOW
        )
        manager.createNotificationChannel(serviceChannel)

        val alertChannel = NotificationChannel(
            alertChannelId,
            "Zer0 Siri Wake Popup",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            setSound(null, null)
        }
        manager.createNotificationChannel(alertChannel)
    }

    private fun buildNotification(contentText: String): Notification {
        return NotificationCompat.Builder(this, channelId)
            .setContentTitle("Zer0 Voice Assistant Active")
            .setContentText(contentText)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        isListening.set(false)
        listenThread?.interrupt()
        try {
            if (audioRecord?.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                audioRecord?.stop()
            }
        } catch (_: IllegalStateException) {
        }
        audioRecord?.release()
        recognizer?.close()
        tts?.stop()
        tts?.shutdown()
        handler.removeCallbacks(sleepRunnable)
        model?.close()
        if (wakeLock?.isHeld == true) {
            wakeLock?.release()
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_MANUAL_WAKE = "com.example.zer0.ACTION_MANUAL_WAKE"
        const val ACTION_SLEEP_ASSISTANT = "com.example.zer0.ACTION_SLEEP_ASSISTANT"
        const val ACTION_RUN_COMMAND = "com.example.zer0.ACTION_RUN_COMMAND"
        const val EXTRA_COMMAND_TEXT = "extra_command_text"
    }
}
