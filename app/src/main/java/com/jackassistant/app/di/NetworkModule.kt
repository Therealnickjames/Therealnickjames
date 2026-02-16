package com.jackassistant.app.di

import android.content.Context
import com.jackassistant.app.network.ConnectionManager
import com.jackassistant.app.network.NetworkManager
import com.jackassistant.app.security.KeystoreManager
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    @Provides
    @Singleton
    fun provideConnectionManager(
        @ApplicationContext context: Context,
        keystoreManager: KeystoreManager,
    ): ConnectionManager {
        return ConnectionManager(
            appContext = context,
            keystoreManager = keystoreManager,
        )
    }

    @Provides
    @Singleton
    fun provideOkHttpClient(connectionManager: ConnectionManager): OkHttpClient {
        return connectionManager.httpClient
    }

    @Provides
    @Singleton
    fun provideNetworkManager(
        @ApplicationContext context: Context,
        keystoreManager: KeystoreManager,
        okHttpClient: OkHttpClient,
    ): NetworkManager {
        return NetworkManager(
            context = context,
            keystoreManager = keystoreManager,
            okHttpClient = okHttpClient,
        )
    }
}
