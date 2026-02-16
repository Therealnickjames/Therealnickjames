package com.jackassistant.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent

class JackMediaButtonReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MEDIA_BUTTON) return

        val keyEvent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
        } ?: return
        if (keyEvent.action != KeyEvent.ACTION_DOWN) return
        if (!isSupportedMediaKey(keyEvent.keyCode)) return

        if (JackStreamingService.isInteractionActive()) {
            return
        }

        val now = SystemClock.elapsedRealtime()
        val isLongPress = keyEvent.repeatCount >= MIN_LONG_PRESS_REPEAT_COUNT
        val isDoubleTap = now - lastTapElapsedRealtimeMs <= DOUBLE_TAP_WINDOW_MS

        if (isLongPress || isDoubleTap) {
            lastTapElapsedRealtimeMs = 0L
            Log.d(TAG, "Media button wake trigger accepted (longPress=$isLongPress, doubleTap=$isDoubleTap)")
            JackStreamingService.onWakeWordTriggered(
                context = context.applicationContext,
                probability = 1.0f,
            )
            if (isOrderedBroadcast) {
                abortBroadcast()
            }
            return
        }

        lastTapElapsedRealtimeMs = now
    }

    private fun isSupportedMediaKey(code: Int): Boolean {
        return code == KeyEvent.KEYCODE_HEADSETHOOK ||
            code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
    }

    private companion object {
        const val TAG = "JackMediaButtonReceiver"
        const val DOUBLE_TAP_WINDOW_MS = 650L
        const val MIN_LONG_PRESS_REPEAT_COUNT = 1

        @Volatile
        var lastTapElapsedRealtimeMs: Long = 0L
    }
}
