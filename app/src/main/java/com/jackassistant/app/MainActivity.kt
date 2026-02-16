package com.jackassistant.app

import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.graphics.Brush
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import com.jackassistant.app.ui.navigation.JackNavGraph
import com.jackassistant.app.ui.theme.JackAppTheme
import com.jackassistant.app.ui.theme.DarkBackground
import com.jackassistant.app.ui.theme.DarkSurface
import com.jackassistant.app.service.JackStreamingService
import com.jackassistant.app.wakeword.WakeWordService
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    
    companion object {
        private const val TAG = "MainActivity"
    }
    
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        // Handle wake word detection intent
        handleWakeWordIntent(intent)
        
        setContent {
            JackAppTheme {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            brush = Brush.verticalGradient(
                                colors = listOf(
                                    DarkBackground,
                                    DarkSurface,
                                    DarkBackground,
                                )
                            )
                        )
                ) {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = androidx.compose.ui.graphics.Color.Transparent
                    ) {
                        JackNavGraph()
                    }
                }
            }
        }
        
        // Start background voice services when app opens.
        startServicesIfNeeded()
    }
    
    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        intent?.let { handleWakeWordIntent(it) }
    }
    
    private fun handleWakeWordIntent(intent: Intent) {
        if (intent.getBooleanExtra("wake_word_detected", false)) {
            Log.i(TAG, "Wake word detected - bringing app to foreground")
            // Could trigger automatic voice recording here
            // For now, just log the detection
        } else if (intent.getBooleanExtra("speech_detected", false)) {
            Log.i(TAG, "Speech activity detected - fallback mode")
            // Could trigger automatic voice recording here
            // For now, just log the detection
        }
    }
    
    private fun startServicesIfNeeded() {
        try {
            JackStreamingService.start(this)
            WakeWordService.startService(this)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start background services", e)
        }
    }
    
    override fun onDestroy() {
        // Note: We don't stop the service here as it should continue running
        // in the background. Service management should be handled by user preference
        super.onDestroy()
    }
}