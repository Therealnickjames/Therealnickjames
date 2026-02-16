package com.jackassistant.app.ui.screens

import android.app.Application
import android.content.SharedPreferences
import androidx.lifecycle.AndroidViewModel
import com.jackassistant.app.security.KeystoreManager
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    application: Application,
    val keystoreManager: KeystoreManager,
) : AndroidViewModel(application) {

    val userPrefs: SharedPreferences =
        application.getSharedPreferences("jack_user_settings", android.content.Context.MODE_PRIVATE)
}
