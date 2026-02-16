package com.jackassistant.app

import android.app.Application
import com.jackassistant.app.network.ConnectionManager
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class JackApplication : Application() {

    @Inject lateinit var connectionManager: ConnectionManager

    override fun onCreate() {
        super.onCreate()
        connectionManager.prewarm()
    }
}
