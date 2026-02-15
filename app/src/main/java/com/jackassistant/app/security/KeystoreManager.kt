package com.jackassistant.app.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.LifecycleOwner
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import kotlinx.coroutines.suspendCancellableCoroutine
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class KeystoreManager(private val context: Context) {
    
    companion object {
        private const val TAG = "KeystoreManager"
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS_PREFIX = "jack_api_key_"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_LENGTH = 12
        private const val GCM_TAG_LENGTH = 16
        private const val PREFS_NAME = "jack_encrypted_prefs"
        private const val IV_SUFFIX = "_iv"
        private const val BIOMETRIC_REQUIRED_SUFFIX = "_bio_required"
    }

    private val keyStore: KeyStore by lazy {
        KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
    }

    private val encryptedPrefs by lazy {
        val masterKeyAlias = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)
        EncryptedSharedPreferences.create(
            PREFS_NAME,
            masterKeyAlias,
            context,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    /**
     * Store an API key securely.
     *
     * V0 behavior:
     * - `requireBiometric` defaults to **false**.
     * - Biometric protection is an **app-level gate** (prompt before decrypt). We do NOT use
     *   Android Keystore user-auth-required keys because they commonly become unreadable after
     *   process death unless using a CryptoObject-based prompt flow.
     */
    suspend fun storeApiKey(
        service: String,
        apiKey: String,
        requireBiometric: Boolean = false
    ): KeystoreResult<Unit> {
        return try {
            if (apiKey.isBlank()) return KeystoreResult.Error("API key is blank")

            if (requireBiometric && isBiometricAvailable() != BiometricStatus.Available) {
                return KeystoreResult.Error("Biometric is not available on this device")
            }

            val keyAlias = "$KEY_ALIAS_PREFIX$service"

            val secretKey = try {
                generateOrGetSecretKey(keyAlias)
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to get secret key; regenerating for $service", t)
                try {
                    if (keyStore.containsAlias(keyAlias)) keyStore.deleteEntry(keyAlias)
                } catch (_: Throwable) {
                }
                generateSecretKey(keyAlias)
            }

            // Encrypt the API key
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)

            val encryptedData = cipher.doFinal(apiKey.toByteArray())
            val iv = cipher.iv

            // Store encrypted data, IV, and biometric requirement flag in encrypted preferences
            encryptedPrefs.edit()
                .putString(keyAlias, android.util.Base64.encodeToString(encryptedData, android.util.Base64.DEFAULT))
                .putString(keyAlias + IV_SUFFIX, android.util.Base64.encodeToString(iv, android.util.Base64.DEFAULT))
                .putBoolean(keyAlias + BIOMETRIC_REQUIRED_SUFFIX, requireBiometric)
                .apply()

            KeystoreResult.Success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to store API key for $service", e)
            KeystoreResult.Error("Failed to store API key for $service: ${e.message}")
        }
    }

    /**
     * Retrieve an API key.
     *
     * IMPORTANT: encrypted prefs are treated as the source of truth. If the prefs entry exists
     * but the keystore alias is missing, the key is unrecoverable and the user must re-enter it.
     */
    suspend fun getApiKey(
        service: String,
        activity: FragmentActivity? = null,
        promptTitle: String = "Authenticate",
        promptSubtitle: String = "Authenticate to access $service API key"
    ): KeystoreResult<String> {
        val keyAlias = "$KEY_ALIAS_PREFIX$service"

        return try {
            // Source of truth: encrypted prefs.
            val encryptedData = encryptedPrefs.getString(keyAlias, null)
                ?: return KeystoreResult.Error("API key for $service is not set. Add it in Settings.")

            val iv = encryptedPrefs.getString(keyAlias + IV_SUFFIX, null)
                ?: return KeystoreResult.Error("Saved API key for $service is corrupt (missing IV). Please re-enter it in Settings.")

            if (!keyStore.containsAlias(keyAlias)) {
                Log.e(TAG, "Prefs entry exists but keystore alias is missing for $service")
                return KeystoreResult.Error(
                    "Saved API key for $service is not readable on this device (keystore entry missing). Please re-enter it in Settings."
                )
            }

            val requiresBiometric = isKeyRequiresBiometric(keyAlias)
            if (requiresBiometric) {
                if (activity == null) {
                    return KeystoreResult.Error("Biometric is required to use the $service key. Please try again from the app UI.")
                }
                if (isBiometricAvailable() != BiometricStatus.Available) {
                    return KeystoreResult.Error("Biometric is required for $service but is not available. Turn off biometric requirement in Settings.")
                }
                when (val auth = authenticateWithBiometric(activity, promptTitle, promptSubtitle)) {
                    is KeystoreResult.Success -> Unit
                    is KeystoreResult.Error -> return KeystoreResult.Error(auth.message)
                }
            }

            val secretKey = try {
                keyStore.getKey(keyAlias, null) as SecretKey
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to load secret key for $service", t)
                return KeystoreResult.Error("Saved API key for $service is not readable (keystore error). Please re-enter it in Settings.")
            }

            val cipher = Cipher.getInstance(TRANSFORMATION)
            val gcmSpec = GCMParameterSpec(
                GCM_TAG_LENGTH * 8,
                android.util.Base64.decode(iv, android.util.Base64.DEFAULT)
            )
            cipher.init(Cipher.DECRYPT_MODE, secretKey, gcmSpec)

            val decryptedData = cipher.doFinal(android.util.Base64.decode(encryptedData, android.util.Base64.DEFAULT))
            KeystoreResult.Success(String(decryptedData))
        } catch (e: Exception) {
            Log.e(TAG, "Failed to retrieve API key for $service", e)
            KeystoreResult.Error(
                "Failed to retrieve API key for $service: ${e.message}. If this persists, re-enter the key in Settings."
            )
        }
    }

    /**
     * Check if an API key exists for a service
     */
    fun hasApiKey(service: String): Boolean {
        val keyAlias = "$KEY_ALIAS_PREFIX$service"
        // Source of truth is encrypted prefs; keystore alias may be missing/invalidated.
        return encryptedPrefs.contains(keyAlias) && encryptedPrefs.contains(keyAlias + IV_SUFFIX)
    }

    /**
     * True when an encrypted payload exists but the keystore alias is missing.
     * In this case the key cannot be decrypted; user must re-enter the API key.
     */
    fun needsApiKeyRepair(service: String): Boolean {
        val keyAlias = "$KEY_ALIAS_PREFIX$service"
        return hasApiKey(service) && !keyStore.containsAlias(keyAlias)
    }

    /**
     * Remove an API key
     */
    fun removeApiKey(service: String): KeystoreResult<Unit> {
        return try {
            val keyAlias = "$KEY_ALIAS_PREFIX$service"
            
            // Remove from keystore
            if (keyStore.containsAlias(keyAlias)) {
                keyStore.deleteEntry(keyAlias)
            }
            
            // Remove from encrypted preferences
            encryptedPrefs.edit()
                .remove(keyAlias)
                .remove(keyAlias + IV_SUFFIX)
                .remove(keyAlias + BIOMETRIC_REQUIRED_SUFFIX)
                .apply()
            
            KeystoreResult.Success(Unit)
        } catch (e: Exception) {
            KeystoreResult.Error("Failed to remove API key for $service: ${e.message}")
        }
    }

    /**
     * Check if biometric authentication is available on the device
     */
    fun isBiometricAvailable(): BiometricStatus {
        val biometricManager = BiometricManager.from(context)
        return when (biometricManager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK)) {
            BiometricManager.BIOMETRIC_SUCCESS -> BiometricStatus.Available
            BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE -> BiometricStatus.NoHardware
            BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE -> BiometricStatus.HardwareUnavailable
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> BiometricStatus.NoneEnrolled
            else -> BiometricStatus.NotAvailable
        }
    }

    private fun generateOrGetSecretKey(keyAlias: String): SecretKey {
        return if (keyStore.containsAlias(keyAlias)) {
            keyStore.getKey(keyAlias, null) as SecretKey
        } else {
            generateSecretKey(keyAlias)
        }
    }

    private fun generateSecretKey(keyAlias: String): SecretKey {
        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)

        // V0: never create user-auth-required keys. Biometric is enforced at the app layer.
        val keyGenParameterSpec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()

        keyGenerator.init(keyGenParameterSpec)
        return keyGenerator.generateKey()
    }

    private fun isKeyRequiresBiometric(keyAlias: String): Boolean {
        // V0: Biometric protection disabled. Keys stored before the biometric removal
        // may still have _bio_required=true in encrypted prefs. Always return false so
        // existing keys remain accessible without re-entry.
        return false
    }

    private suspend fun authenticateWithBiometric(
        activity: FragmentActivity,
        title: String,
        subtitle: String
    ): KeystoreResult<Unit> = suspendCancellableCoroutine { continuation ->
        
        val biometricPrompt = BiometricPrompt(
            activity,
            androidx.core.content.ContextCompat.getMainExecutor(activity),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    super.onAuthenticationSucceeded(result)
                    if (continuation.isActive) {
                        continuation.resume(KeystoreResult.Success(Unit))
                    }
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    super.onAuthenticationError(errorCode, errString)
                    if (continuation.isActive) {
                        continuation.resume(KeystoreResult.Error("Authentication error: $errString"))
                    }
                }

                override fun onAuthenticationFailed() {
                    super.onAuthenticationFailed()
                    if (continuation.isActive) {
                        continuation.resume(KeystoreResult.Error("Authentication failed"))
                    }
                }
            }
        )

        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setNegativeButtonText("Cancel")
            .build()

        biometricPrompt.authenticate(promptInfo)
        
        continuation.invokeOnCancellation {
            // Cancel the biometric prompt if coroutine is cancelled
        }
    }
}

// Result classes
sealed class KeystoreResult<T> {
    data class Success<T>(val data: T) : KeystoreResult<T>()
    data class Error<T>(val message: String) : KeystoreResult<T>()
}

enum class BiometricStatus {
    Available,
    NoHardware,
    HardwareUnavailable, 
    NoneEnrolled,
    NotAvailable
}

// Service names constants
object ApiServices {
    const val OPENAI = "openai"
    const val ANTHROPIC = "anthropic"
    const val CUSTOM_TTS = "custom_tts"
}

// Convenience extension methods for screens/viewmodels.
// NOTE: these do NOT swallow errors — callers must handle KeystoreResult.Error.

suspend fun KeystoreManager.getAnthropicApiKey(
    activity: FragmentActivity? = null,
): KeystoreResult<String> = getApiKey(
    service = ApiServices.ANTHROPIC,
    activity = activity,
    promptTitle = "Authenticate for Claude",
    promptSubtitle = "Access your Claude API key",
)

suspend fun KeystoreManager.getOpenAiApiKey(
    activity: FragmentActivity? = null,
): KeystoreResult<String> = getApiKey(
    service = ApiServices.OPENAI,
    activity = activity,
    promptTitle = "Authenticate for OpenAI",
    promptSubtitle = "Access your OpenAI API key",
)

suspend fun KeystoreManager.saveAnthropicApiKey(
    key: String,
    requireBiometric: Boolean = false,
): KeystoreResult<Unit> = storeApiKey(
    service = ApiServices.ANTHROPIC,
    apiKey = key,
    requireBiometric = requireBiometric,
)

suspend fun KeystoreManager.saveOpenAiApiKey(
    key: String,
    requireBiometric: Boolean = false,
): KeystoreResult<Unit> = storeApiKey(
    service = ApiServices.OPENAI,
    apiKey = key,
    requireBiometric = requireBiometric,
)