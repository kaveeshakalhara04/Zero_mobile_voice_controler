package com.example.zer0

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.content.ContextCompat

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED ||
            intent.action == Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            val hasMic = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED

            val voicePrintManager = VoicePrintManager(context)
            if (hasMic && voicePrintManager.isEnrolled()) {
                Log.d("Zer0Boot", "Device booted and voice enrolled. Starting VoiceControlService...")
                val serviceIntent = Intent(context, VoiceControlService::class.java)
                try {
                    context.startForegroundService(serviceIntent)
                } catch (e: Exception) {
                    Log.e("Zer0Boot", "Could not start foreground service on boot: ${e.message}")
                }
            }
        }
    }
}
