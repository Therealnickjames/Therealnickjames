package com.jackassistant.app.service

import android.app.Notification
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.speech.tts.TextToSpeech
import com.jackassistant.app.voice.AssistantRuntimeSettings
import java.util.Locale

class NotificationReadoutService : NotificationListenerService() {

    private var tts: TextToSpeech? = null
    private var lastSpokenAtMs: Long = 0L

    override fun onCreate() {
        super.onCreate()
        tts = TextToSpeech(applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                try {
                    tts?.language = Locale.getDefault()
                } catch (_: Throwable) {
                }
            }
        }
    }

    override fun onDestroy() {
        try {
            tts?.stop()
        } catch (_: Throwable) {
        }
        try {
            tts?.shutdown()
        } catch (_: Throwable) {
        }
        tts = null
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        if (sbn.packageName == packageName) return

        val config = AssistantRuntimeSettings.load(AssistantRuntimeSettings.prefs(applicationContext))
        if (!config.notificationReadoutEnabled) return
        if (!isHeadsetConnected()) return

        val now = System.currentTimeMillis()
        if (now - lastSpokenAtMs < 2_000L) return

        val notification: Notification = sbn.notification ?: return
        val extras = notification.extras ?: return

        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().trim()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty().trim()
        if (title.isBlank() && text.isBlank()) return

        val spoken = buildString {
            append("Notification")
            if (title.isNotBlank()) {
                append(" from ")
                append(title)
            }
            if (text.isNotBlank()) {
                append(": ")
                append(text.take(180))
            }
        }

        lastSpokenAtMs = now
        try {
            tts?.speak(spoken, TextToSpeech.QUEUE_ADD, null, "notif-$now")
        } catch (_: Throwable) {
        }
    }

    private fun isHeadsetConnected(): Boolean {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val devices = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        return devices.any {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
        }
    }
}
