package com.jackassistant.app

import android.app.Application
import androidx.room.Room
import com.jackassistant.app.data.repository.MarkdownNoteStore
import com.jackassistant.app.data.db.AppDatabase
import com.jackassistant.app.network.ConnectionManager
import com.jackassistant.app.network.NetworkManager
import com.jackassistant.app.security.KeystoreManager

class JackApplication : Application() {

    // TODO: Consider consolidating DB usage; AppDatabase also exposes a singleton accessor.
    val database by lazy {
        Room.databaseBuilder(
            applicationContext,
            AppDatabase::class.java,
            "jack_database",
        )
            .fallbackToDestructiveMigration()
            .build()
    }

    /** Single KeystoreManager instance (safe to share). */
    val keystoreManager by lazy { KeystoreManager(applicationContext) }

    /** Week-1: persistent connection hub (HTTP pools + OpenAI WS). */
    val connectionManager by lazy {
        ConnectionManager(
            appContext = applicationContext,
            keystoreManager = keystoreManager,
        )
    }

    /** NetworkManager backed by the shared OkHttp connection pool. */
    val networkManager by lazy {
        NetworkManager(
            context = applicationContext,
            keystoreManager = keystoreManager,
            okHttpClient = connectionManager.httpClient,
        )
    }

    /** Markdown smart filing store (topic folders + frontmatter + index). */
    val markdownNoteStore by lazy {
        MarkdownNoteStore(applicationContext)
    }

    override fun onCreate() {
        super.onCreate()

        // Week-1: pre-warm connection pools + open persistent sockets (best effort).
        // This runs without any UI prompt; if keys are missing, it will no-op.
        connectionManager.prewarm()
    }
}
