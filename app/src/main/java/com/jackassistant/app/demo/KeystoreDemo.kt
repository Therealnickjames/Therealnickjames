package com.jackassistant.app.demo

import android.content.Context
import androidx.fragment.app.FragmentActivity
import com.jackassistant.app.security.ApiServices
import com.jackassistant.app.security.BiometricStatus
import com.jackassistant.app.security.KeystoreManager
import com.jackassistant.app.security.KeystoreResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Demonstration class to test KeystoreManager functionality
 */
class KeystoreDemo(private val context: Context) {
    
    private val keystoreManager = KeystoreManager(context)
    
    /**
     * Demonstrate storing and retrieving API keys
     */
    suspend fun demonstrateApiKeyStorage(activity: FragmentActivity? = null): DemoResult {
        return try {
            // Test data
            val testAnthropicKey = "test-anthropic-key-12345"
            val testOpenAiKey = "test-openai-key-67890"
            
            // Check biometric availability
            val biometricStatus = keystoreManager.isBiometricAvailable()
            val biometricMessage = when (biometricStatus) {
                BiometricStatus.Available -> "✅ Biometric authentication available"
                BiometricStatus.NoHardware -> "⚠️ No biometric hardware"
                BiometricStatus.HardwareUnavailable -> "⚠️ Biometric hardware unavailable"
                BiometricStatus.NoneEnrolled -> "⚠️ No biometric credentials enrolled"
                BiometricStatus.NotAvailable -> "❌ Biometric authentication not available"
            }
            
            val results = mutableListOf<String>()
            results.add("=== KeystoreManager Demo Results ===")
            results.add(biometricMessage)
            results.add("")
            
            // Store API keys
            results.add("📝 Storing API keys...")
            
            val storeAnthropicResult = keystoreManager.storeApiKey(
                service = ApiServices.ANTHROPIC,
                apiKey = testAnthropicKey,
                requireBiometric = biometricStatus == BiometricStatus.Available
            )
            
            when (storeAnthropicResult) {
                is KeystoreResult.Success -> results.add("✅ Anthropic API key stored successfully")
                is KeystoreResult.Error -> {
                    results.add("❌ Failed to store Anthropic key: ${storeAnthropicResult.message}")
                    return DemoResult.Error(results.joinToString("\n"))
                }
            }
            
            val storeOpenAiResult = keystoreManager.storeApiKey(
                service = ApiServices.OPENAI,
                apiKey = testOpenAiKey,
                requireBiometric = biometricStatus == BiometricStatus.Available
            )
            
            when (storeOpenAiResult) {
                is KeystoreResult.Success -> results.add("✅ OpenAI API key stored successfully")
                is KeystoreResult.Error -> {
                    results.add("❌ Failed to store OpenAI key: ${storeOpenAiResult.message}")
                    return DemoResult.Error(results.joinToString("\n"))
                }
            }
            
            results.add("")
            
            // Check if keys exist
            results.add("🔍 Checking stored keys...")
            results.add("Anthropic key exists: ${keystoreManager.hasApiKey(ApiServices.ANTHROPIC)}")
            results.add("OpenAI key exists: ${keystoreManager.hasApiKey(ApiServices.OPENAI)}")
            results.add("")
            
            // Retrieve API keys
            results.add("🔓 Retrieving API keys...")
            
            val retrieveAnthropicResult = keystoreManager.getApiKey(
                service = ApiServices.ANTHROPIC,
                activity = activity,
                promptTitle = "Demo Authentication",
                promptSubtitle = "Authenticate to retrieve Anthropic API key for demo"
            )
            
            when (retrieveAnthropicResult) {
                is KeystoreResult.Success -> {
                    val key = retrieveAnthropicResult.data
                    if (key == testAnthropicKey) {
                        results.add("✅ Anthropic API key retrieved and verified")
                    } else {
                        results.add("❌ Anthropic API key mismatch (stored vs retrieved)")
                        return DemoResult.Error(results.joinToString("\n"))
                    }
                }
                is KeystoreResult.Error -> {
                    results.add("❌ Failed to retrieve Anthropic key: ${retrieveAnthropicResult.message}")
                    return DemoResult.Error(results.joinToString("\n"))
                }
            }
            
            val retrieveOpenAiResult = keystoreManager.getApiKey(
                service = ApiServices.OPENAI,
                activity = activity,
                promptTitle = "Demo Authentication",
                promptSubtitle = "Authenticate to retrieve OpenAI API key for demo"
            )
            
            when (retrieveOpenAiResult) {
                is KeystoreResult.Success -> {
                    val key = retrieveOpenAiResult.data
                    if (key == testOpenAiKey) {
                        results.add("✅ OpenAI API key retrieved and verified")
                    } else {
                        results.add("❌ OpenAI API key mismatch (stored vs retrieved)")
                        return DemoResult.Error(results.joinToString("\n"))
                    }
                }
                is KeystoreResult.Error -> {
                    results.add("❌ Failed to retrieve OpenAI key: ${retrieveOpenAiResult.message}")
                    return DemoResult.Error(results.joinToString("\n"))
                }
            }
            
            results.add("")
            results.add("🧹 Cleaning up demo keys...")
            
            // Clean up test keys
            keystoreManager.removeApiKey(ApiServices.ANTHROPIC)
            keystoreManager.removeApiKey(ApiServices.OPENAI)
            
            results.add("✅ Demo keys removed")
            results.add("")
            results.add("🎉 All KeystoreManager tests passed!")
            
            DemoResult.Success(results.joinToString("\n"))
            
        } catch (e: Exception) {
            DemoResult.Error("Demo failed with exception: ${e.message}")
        }
    }
    
    /**
     * Run demo in background and call callback with results
     */
    fun runDemoAsync(
        activity: FragmentActivity? = null,
        onResult: (DemoResult) -> Unit
    ) {
        CoroutineScope(Dispatchers.IO).launch {
            val result = demonstrateApiKeyStorage(activity)
            withContext(Dispatchers.Main) {
                onResult(result)
            }
        }
    }
}

sealed class DemoResult {
    data class Success(val message: String) : DemoResult()
    data class Error(val error: String) : DemoResult()
}