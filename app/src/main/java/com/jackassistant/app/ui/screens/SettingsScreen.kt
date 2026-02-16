package com.jackassistant.app.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.fragment.app.FragmentActivity
import com.jackassistant.app.R
import com.jackassistant.app.audio.AudioConstants
import com.jackassistant.app.routing.RoutingSettings
import com.jackassistant.app.security.BiometricStatus
import com.jackassistant.app.security.KeystoreManager
import com.jackassistant.app.security.KeystoreResult
import com.jackassistant.app.security.getAnthropicApiKey
import com.jackassistant.app.security.getOpenAiApiKey
import com.jackassistant.app.security.saveAnthropicApiKey
import com.jackassistant.app.security.saveOpenAiApiKey
import com.jackassistant.app.voice.AssistantRuntimeSettings
import com.jackassistant.app.voice.LatencyTelemetry
import com.jackassistant.app.wakeword.WakeWordCalibration
import com.jackassistant.app.wakeword.WakeCalibrationWizard
import com.jackassistant.app.wakeword.WakeWordService
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.hilt.navigation.compose.hiltViewModel
import kotlinx.coroutines.delay
import kotlin.math.roundToInt
import java.util.Locale

@Composable
fun SettingsScreen(
    settingsViewModel: SettingsViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findFragmentActivity() }
    val keystoreManager = settingsViewModel.keystoreManager
    val coroutineScope = rememberCoroutineScope()

    val userPrefs = settingsViewModel.userPrefs
    val wakeCalibrationDefaults = remember { WakeWordCalibration.load(userPrefs) }
    // V0: biometric disabled — not properly implemented (CryptoObject binding missing)
    val requireBiometricForKeys = false

    var anthropicKey by remember { mutableStateOf("") }
    var openAiKey by remember { mutableStateOf("") }
    var anthropicKeyVisible by remember { mutableStateOf(false) }
    var openAiKeyVisible by remember { mutableStateOf(false) }

    var wakeWordSensitivity by remember {
        mutableFloatStateOf(wakeCalibrationDefaults.threshold)
    }
    var wakeWordSmoothingFrames by remember {
        mutableLongStateOf(wakeCalibrationDefaults.smoothingFrames.toLong())
    }
    var wakeWordRefractoryMs by remember {
        mutableLongStateOf(wakeCalibrationDefaults.refractoryMs)
    }
    var wakeWordCalibrationProfile by remember {
        mutableStateOf(wakeCalibrationDefaults.profile)
    }
    var silenceThresholdDbfs by remember {
        mutableFloatStateOf(userPrefs.getFloat("silence_threshold_dbfs", AudioConstants.DEFAULT_SILENCE_THRESHOLD_DBFS))
    }
    var assistantTtsVoice by remember {
        mutableStateOf(
            userPrefs.getString(
                AssistantRuntimeSettings.KEY_TTS_VOICE,
                AssistantRuntimeSettings.DEFAULT.ttsVoice,
            ) ?: AssistantRuntimeSettings.DEFAULT.ttsVoice,
        )
    }
    var assistantPersonality by remember {
        mutableStateOf(
            userPrefs.getString(
                AssistantRuntimeSettings.KEY_PERSONALITY,
                AssistantRuntimeSettings.DEFAULT.personality,
            ) ?: AssistantRuntimeSettings.DEFAULT.personality,
        )
    }
    var proactiveContextEnabled by remember {
        mutableStateOf(
            userPrefs.getBoolean(
                AssistantRuntimeSettings.KEY_PROACTIVE_CONTEXT_ENABLED,
                AssistantRuntimeSettings.DEFAULT.proactiveContextEnabled,
            )
        )
    }
    var offlineFastTtsFallbackEnabled by remember {
        mutableStateOf(
            userPrefs.getBoolean(
                AssistantRuntimeSettings.KEY_OFFLINE_FAST_TTS_FALLBACK_ENABLED,
                AssistantRuntimeSettings.DEFAULT.offlineFastTtsFallbackEnabled,
            )
        )
    }
    var offlineSttFallbackEnabled by remember {
        mutableStateOf(
            userPrefs.getBoolean(
                AssistantRuntimeSettings.KEY_OFFLINE_STT_FALLBACK_ENABLED,
                AssistantRuntimeSettings.DEFAULT.offlineSttFallbackEnabled,
            )
        )
    }
    var bargeInEarconEnabled by remember {
        mutableStateOf(
            userPrefs.getBoolean(
                AssistantRuntimeSettings.KEY_BARGE_IN_EARCON_ENABLED,
                AssistantRuntimeSettings.DEFAULT.bargeInEarconEnabled,
            )
        )
    }
    var notificationReadoutEnabled by remember {
        mutableStateOf(
            userPrefs.getBoolean(
                AssistantRuntimeSettings.KEY_NOTIFICATION_READOUT_ENABLED,
                AssistantRuntimeSettings.DEFAULT.notificationReadoutEnabled,
            )
        )
    }
    var calibrationInProgress by remember { mutableStateOf(false) }
    var calibrationSamples by remember { mutableStateOf(emptyList<Float>()) }
    var calibrationSuggestedThreshold by remember { mutableStateOf<Float?>(null) }
    var calibrationError by remember { mutableStateOf<String?>(null) }

    var fastPathMinConfidence by remember {
        mutableFloatStateOf(
            userPrefs.getFloat(
                RoutingSettings.KEY_FAST_PATH_MIN_CONFIDENCE,
                RoutingSettings.DEFAULT.fastPathMinConfidence,
            )
        )
    }
    var fastTimeEnabled by remember {
        mutableStateOf(
            userPrefs.getBoolean(RoutingSettings.KEY_FAST_TIME_ENABLED, RoutingSettings.DEFAULT.fastTimeEnabled)
        )
    }
    var fastDateEnabled by remember {
        mutableStateOf(
            userPrefs.getBoolean(RoutingSettings.KEY_FAST_DATE_ENABLED, RoutingSettings.DEFAULT.fastDateEnabled)
        )
    }
    var fastMathEnabled by remember {
        mutableStateOf(
            userPrefs.getBoolean(RoutingSettings.KEY_FAST_MATH_ENABLED, RoutingSettings.DEFAULT.fastMathEnabled)
        )
    }
    var fastWeatherEnabled by remember {
        mutableStateOf(
            userPrefs.getBoolean(RoutingSettings.KEY_FAST_WEATHER_ENABLED, RoutingSettings.DEFAULT.fastWeatherEnabled)
        )
    }
    var fastNoteReadbackEnabled by remember {
        mutableStateOf(
            userPrefs.getBoolean(
                RoutingSettings.KEY_FAST_NOTE_READBACK_ENABLED,
                RoutingSettings.DEFAULT.fastNoteReadbackEnabled,
            )
        )
    }

    var fastTimeConfidence by remember {
        mutableFloatStateOf(
            userPrefs.getFloat(RoutingSettings.KEY_FAST_TIME_CONFIDENCE, RoutingSettings.DEFAULT.fastTimeConfidence)
        )
    }
    var fastDateConfidence by remember {
        mutableFloatStateOf(
            userPrefs.getFloat(RoutingSettings.KEY_FAST_DATE_CONFIDENCE, RoutingSettings.DEFAULT.fastDateConfidence)
        )
    }
    var fastMathConfidence by remember {
        mutableFloatStateOf(
            userPrefs.getFloat(RoutingSettings.KEY_FAST_MATH_CONFIDENCE, RoutingSettings.DEFAULT.fastMathConfidence)
        )
    }
    var fastWeatherConfidence by remember {
        mutableFloatStateOf(
            userPrefs.getFloat(RoutingSettings.KEY_FAST_WEATHER_CONFIDENCE, RoutingSettings.DEFAULT.fastWeatherConfidence)
        )
    }
    var fastNoteReadbackConfidence by remember {
        mutableFloatStateOf(
            userPrefs.getFloat(
                RoutingSettings.KEY_FAST_NOTE_READBACK_CONFIDENCE,
                RoutingSettings.DEFAULT.fastNoteReadbackConfidence,
            )
        )
    }

    var complexPartialConfidence by remember {
        mutableFloatStateOf(
            userPrefs.getFloat(
                RoutingSettings.KEY_COMPLEX_PARTIAL_CONFIDENCE,
                RoutingSettings.DEFAULT.complexPartialConfidence,
            )
        )
    }
    var complexFinalConfidence by remember {
        mutableFloatStateOf(
            userPrefs.getFloat(
                RoutingSettings.KEY_COMPLEX_FINAL_CONFIDENCE,
                RoutingSettings.DEFAULT.complexFinalConfidence,
            )
        )
    }
    var defaultPartialConfidence by remember {
        mutableFloatStateOf(
            userPrefs.getFloat(
                RoutingSettings.KEY_DEFAULT_PARTIAL_CONFIDENCE,
                RoutingSettings.DEFAULT.defaultPartialConfidence,
            )
        )
    }
    var defaultFinalConfidence by remember {
        mutableFloatStateOf(
            userPrefs.getFloat(
                RoutingSettings.KEY_DEFAULT_FINAL_CONFIDENCE,
                RoutingSettings.DEFAULT.defaultFinalConfidence,
            )
        )
    }

    var prewarmOnUndecidedPartial by remember {
        mutableStateOf(
            userPrefs.getBoolean(
                RoutingSettings.KEY_PREWARM_ON_UNDECIDED_PARTIAL,
                RoutingSettings.DEFAULT.prewarmOnUndecidedPartial,
            )
        )
    }
    var prewarmOnComplex by remember {
        mutableStateOf(
            userPrefs.getBoolean(
                RoutingSettings.KEY_PREWARM_ON_COMPLEX,
                RoutingSettings.DEFAULT.prewarmOnComplex,
            )
        )
    }
    var adaptiveEndpointingEnabled by remember {
        mutableStateOf(
            userPrefs.getBoolean(
                RoutingSettings.KEY_ADAPTIVE_ENDPOINTING_ENABLED,
                RoutingSettings.DEFAULT.adaptiveEndpointingEnabled,
            )
        )
    }
    var endpointingHighConfidenceMin by remember {
        mutableFloatStateOf(
            userPrefs.getFloat(
                RoutingSettings.KEY_ENDPOINTING_HIGH_CONFIDENCE_MIN,
                RoutingSettings.DEFAULT.endpointingHighConfidenceMin,
            )
        )
    }
    var endpointingFastSilenceMs by remember {
        mutableLongStateOf(
            userPrefs.getLong(
                RoutingSettings.KEY_ENDPOINTING_FAST_SILENCE_MS,
                RoutingSettings.DEFAULT.endpointingFastSilenceMs,
            )
        )
    }
    var endpointingHighConfidenceSilenceMs by remember {
        mutableLongStateOf(
            userPrefs.getLong(
                RoutingSettings.KEY_ENDPOINTING_HIGH_CONFIDENCE_SILENCE_MS,
                RoutingSettings.DEFAULT.endpointingHighConfidenceSilenceMs,
            )
        )
    }
    var endpointingDefaultSilenceMs by remember {
        mutableLongStateOf(
            userPrefs.getLong(
                RoutingSettings.KEY_ENDPOINTING_DEFAULT_SILENCE_MS,
                RoutingSettings.DEFAULT.endpointingDefaultSilenceMs,
            )
        )
    }
    var fastSpeculativeEnabled by remember {
        mutableStateOf(
            userPrefs.getBoolean(
                RoutingSettings.KEY_FAST_SPECULATIVE_ENABLED,
                RoutingSettings.DEFAULT.fastSpeculativeEnabled,
            )
        )
    }
    var fastSpeculativeMinConfidence by remember {
        mutableFloatStateOf(
            userPrefs.getFloat(
                RoutingSettings.KEY_FAST_SPECULATIVE_MIN_CONFIDENCE,
                RoutingSettings.DEFAULT.fastSpeculativeMinConfidence,
            )
        )
    }
    var fastSpeculativeMinPartialChars by remember {
        mutableLongStateOf(
            userPrefs.getInt(
                RoutingSettings.KEY_FAST_SPECULATIVE_MIN_PARTIAL_CHARS,
                RoutingSettings.DEFAULT.fastSpeculativeMinPartialChars,
            ).toLong()
        )
    }

    var anthropicLoadError by remember { mutableStateOf<String?>(null) }
    var openAiLoadError by remember { mutableStateOf<String?>(null) }
    var saveError by remember { mutableStateOf<String?>(null) }
    var showSaveSuccess by remember { mutableStateOf(false) }
    var latencySnapshots by remember { mutableStateOf(emptyList<LatencyTelemetry.Snapshot>()) }

        // V0: force biometric off in prefs (clears any previous setting)
    LaunchedEffect(Unit) {
        userPrefs.edit().putBoolean("require_biometric_for_keys", false).apply()
    }

    // Load existing keys on first composition. Do NOT prompt biometrics automatically.
    LaunchedEffect(Unit) {
        anthropicLoadError = null
        openAiLoadError = null

        when (val res = keystoreManager.getAnthropicApiKey(activity = null)) {
            is KeystoreResult.Success -> anthropicKey = res.data
            is KeystoreResult.Error -> anthropicLoadError = res.message
        }

        when (val res = keystoreManager.getOpenAiApiKey(activity = null)) {
            is KeystoreResult.Success -> openAiKey = res.data
            is KeystoreResult.Error -> openAiLoadError = res.message
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            latencySnapshots = LatencyTelemetry.snapshots()
            delay(2000)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        Text(
            text = stringResource(R.string.settings_title),
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onBackground
        )

        SettingsSection(title = stringResource(R.string.api_keys_section)) {
            // V0: biometric toggle removed — not properly implemented

            if (anthropicLoadError != null) {
                Text(
                    text = "Claude key: ${anthropicLoadError}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            ApiKeyField(
                label = stringResource(R.string.anthropic_api_key),
                value = anthropicKey,
                onValueChange = { anthropicKey = it },
                isVisible = anthropicKeyVisible,
                onVisibilityToggle = { anthropicKeyVisible = !anthropicKeyVisible }
            )

            Spacer(modifier = Modifier.height(12.dp))

            if (openAiLoadError != null) {
                Text(
                    text = "OpenAI key: ${openAiLoadError}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            ApiKeyField(
                label = stringResource(R.string.openai_api_key),
                value = openAiKey,
                onValueChange = { openAiKey = it },
                isVisible = openAiKeyVisible,
                onVisibilityToggle = { openAiKeyVisible = !openAiKeyVisible }
            )

            // V0: biometric authenticate button removed
        }

        SettingsSection(title = stringResource(R.string.voice_settings)) {
            Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Assistant personalization",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )

                    LabeledDropdownSetting(
                        label = "TTS voice",
                        value = assistantTtsVoice,
                        options = AssistantRuntimeSettings.SUPPORTED_VOICES,
                        helper = "Choose the OpenAI voice used for spoken responses.",
                        onSelected = {
                            assistantTtsVoice = it
                            userPrefs.edit().putString(AssistantRuntimeSettings.KEY_TTS_VOICE, it).apply()
                        },
                    )

                    LabeledDropdownSetting(
                        label = "Personality",
                        value = assistantPersonality,
                        options = AssistantRuntimeSettings.SUPPORTED_PERSONALITIES,
                        helper = "Controls Jack's base response style.",
                        onSelected = {
                            assistantPersonality = it
                            userPrefs.edit().putString(AssistantRuntimeSettings.KEY_PERSONALITY, it).apply()
                        },
                    )

                    SettingSwitch(
                        title = "Inject local context",
                        subtitle = "Adds day/time/timezone/battery context to Claude prompts.",
                        checked = proactiveContextEnabled,
                        onCheckedChange = {
                            proactiveContextEnabled = it
                            userPrefs.edit().putBoolean(AssistantRuntimeSettings.KEY_PROACTIVE_CONTEXT_ENABLED, it).apply()
                        },
                    )

                    SettingSwitch(
                        title = "Offline TTS fallback for FAST responses",
                        subtitle = "Uses Android TextToSpeech when cloud TTS cannot be reached.",
                        checked = offlineFastTtsFallbackEnabled,
                        onCheckedChange = {
                            offlineFastTtsFallbackEnabled = it
                            userPrefs.edit().putBoolean(
                                AssistantRuntimeSettings.KEY_OFFLINE_FAST_TTS_FALLBACK_ENABLED,
                                it,
                            ).apply()
                        },
                    )

                    SettingSwitch(
                        title = "Offline STT fallback",
                        subtitle = "Uses Android offline speech recognition if realtime STT cannot start.",
                        checked = offlineSttFallbackEnabled,
                        onCheckedChange = {
                            offlineSttFallbackEnabled = it
                            userPrefs.edit().putBoolean(
                                AssistantRuntimeSettings.KEY_OFFLINE_STT_FALLBACK_ENABLED,
                                it,
                            ).apply()
                        },
                    )

                    SettingSwitch(
                        title = "Barge-in listening earcon",
                        subtitle = "Plays a short acknowledgement tone when interruption is accepted.",
                        checked = bargeInEarconEnabled,
                        onCheckedChange = {
                            bargeInEarconEnabled = it
                            userPrefs.edit().putBoolean(AssistantRuntimeSettings.KEY_BARGE_IN_EARCON_ENABLED, it).apply()
                        },
                    )

                    SettingSwitch(
                        title = "Read notifications on earbuds",
                        subtitle = "Speaks incoming notification previews when headset output is connected and notification access is granted.",
                        checked = notificationReadoutEnabled,
                        onCheckedChange = {
                            notificationReadoutEnabled = it
                            userPrefs.edit().putBoolean(AssistantRuntimeSettings.KEY_NOTIFICATION_READOUT_ENABLED, it).apply()
                        },
                    )
                }

                // Wake word detection threshold
                Column {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        ),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "Wake calibration wizard",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )

                            Text(
                                text = "Press start, then say \"Hey Jack\" five times. Jack will suggest a threshold from captured wake probabilities.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )

                            OutlinedButton(
                                onClick = {
                                    if (calibrationInProgress) return@OutlinedButton

                                    calibrationInProgress = true
                                    calibrationError = null
                                    calibrationSamples = emptyList()
                                    calibrationSuggestedThreshold = null

                                    coroutineScope.launch {
                                        try {
                                            val result = WakeCalibrationWizard.collectSamples(
                                                context = context,
                                                targetSamples = 5,
                                                timeoutMs = 45_000L,
                                            )
                                            calibrationSamples = result.samples
                                            calibrationSuggestedThreshold = result.suggestedThreshold
                                        } catch (t: Throwable) {
                                            calibrationError = t.message ?: "Calibration failed"
                                        } finally {
                                            calibrationInProgress = false
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                                enabled = !calibrationInProgress,
                                shape = MaterialTheme.shapes.large,
                            ) {
                                Text(
                                    text = if (calibrationInProgress) {
                                        "Calibrating… speak 'Hey Jack' five times"
                                    } else {
                                        "Start wake calibration"
                                    }
                                )
                            }

                            if (calibrationSamples.isNotEmpty()) {
                                Text(
                                    text = "Captured: " + calibrationSamples.joinToString(
                                        separator = ", ",
                                    ) { String.format(Locale.US, "%.2f", it) },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )

                                WakeCalibrationBars(
                                    samples = calibrationSamples,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }

                            calibrationSuggestedThreshold?.let { suggested ->
                                Text(
                                    text = "Suggested threshold: ${String.format(Locale.US, "%.2f", suggested)}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )

                                Text(
                                    text = wakeCalibrationGuidance(
                                        samples = calibrationSamples,
                                        suggestedThreshold = suggested,
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )

                                Button(
                                    onClick = {
                                        wakeWordCalibrationProfile = WakeWordCalibration.ProfileId.CUSTOM
                                        wakeWordSensitivity = suggested
                                        WakeWordCalibration.saveCustom(
                                            prefs = userPrefs,
                                            threshold = suggested,
                                            smoothingFrames = wakeWordSmoothingFrames.toInt(),
                                            refractoryMs = wakeWordRefractoryMs,
                                        )
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = MaterialTheme.shapes.large,
                                ) {
                                    Text(text = "Apply suggested threshold")
                                }
                            }

                            if (!calibrationError.isNullOrBlank()) {
                                Text(
                                    text = calibrationError ?: "Calibration failed",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    Text(
                        text = "Wake calibration preset",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "Apply R1/R2/R3 quickly. Manual slider changes switch to CUSTOM.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(
                            WakeWordCalibration.ProfileId.R1,
                            WakeWordCalibration.ProfileId.R2,
                            WakeWordCalibration.ProfileId.R3,
                        ).forEach { profile ->
                            val selected = wakeWordCalibrationProfile == profile
                            OutlinedButton(
                                onClick = {
                                    val p = WakeWordCalibration.preset(profile)
                                    wakeWordCalibrationProfile = profile
                                    wakeWordSensitivity = p.threshold
                                    wakeWordSmoothingFrames = p.smoothingFrames.toLong()
                                    wakeWordRefractoryMs = p.refractoryMs
                                    WakeWordCalibration.savePreset(userPrefs, profile)
                                },
                                modifier = Modifier.weight(1f),
                                shape = MaterialTheme.shapes.large,
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = if (selected) {
                                        MaterialTheme.colorScheme.primaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.surface
                                    }
                                ),
                            ) {
                                Text(text = profile.name)
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    Text(
                        text = "Active profile: ${wakeWordCalibrationProfile.name}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    Text(
                        text = stringResource(R.string.wake_word_sensitivity),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    Slider(
                        value = wakeWordSensitivity,
                        onValueChange = { wakeWordSensitivity = it },
                        onValueChangeFinished = {
                            wakeWordCalibrationProfile = WakeWordCalibration.ProfileId.CUSTOM
                            WakeWordCalibration.saveCustom(
                                prefs = userPrefs,
                                threshold = wakeWordSensitivity,
                                smoothingFrames = wakeWordSmoothingFrames.toInt(),
                                refractoryMs = wakeWordRefractoryMs,
                            )
                        },
                        valueRange = 0.1f..1.0f,
                        steps = 8
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Low",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.outline
                        )
                        Text(
                            text = String.format("%.2f", wakeWordSensitivity),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.outline
                        )
                        Text(
                            text = "High",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.outline
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    LabeledLongSlider(
                        label = "Wake smoothing frames",
                        helper = "Higher values reduce false triggers but can slightly increase trigger delay.",
                        value = wakeWordSmoothingFrames,
                        valueRange = 1L..16L,
                        onValueChange = { wakeWordSmoothingFrames = it },
                        onValueChangeFinished = {
                            wakeWordCalibrationProfile = WakeWordCalibration.ProfileId.CUSTOM
                            WakeWordCalibration.saveCustom(
                                prefs = userPrefs,
                                threshold = wakeWordSensitivity,
                                smoothingFrames = wakeWordSmoothingFrames.toInt(),
                                refractoryMs = wakeWordRefractoryMs,
                            )
                        },
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    LabeledLongSlider(
                        label = "Wake refractory (ms)",
                        helper = "Minimum cooldown between wake triggers.",
                        value = wakeWordRefractoryMs,
                        valueRange = 400L..4000L,
                        onValueChange = { wakeWordRefractoryMs = it },
                        onValueChangeFinished = {
                            wakeWordCalibrationProfile = WakeWordCalibration.ProfileId.CUSTOM
                            WakeWordCalibration.saveCustom(
                                prefs = userPrefs,
                                threshold = wakeWordSensitivity,
                                smoothingFrames = wakeWordSmoothingFrames.toInt(),
                                refractoryMs = wakeWordRefractoryMs,
                            )
                        },
                    )

                    Text(
                        text = "Wake calibration changes apply when WakeWordService restarts.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    OutlinedButton(
                        onClick = {
                            coroutineScope.launch {
                                WakeWordService.stopService(context)
                                delay(300)
                                WakeWordService.startService(context)
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp),
                        shape = MaterialTheme.shapes.large,
                    ) {
                        Text(text = "Restart wake service now")
                    }
                }

                // Silence threshold (Energy VAD)
                Column {
                    val silenceLabel = "${silenceThresholdDbfs.roundToInt()} dB"

                    Text(
                        text = "Silence threshold",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Adjust how sensitive the microphone is to background noise. Lower values pick up more sound.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    Slider(
                        value = silenceThresholdDbfs,
                        onValueChange = { silenceThresholdDbfs = it },
                        onValueChangeFinished = {
                            userPrefs.edit()
                                .putFloat("silence_threshold_dbfs", silenceThresholdDbfs)
                                .apply()
                        },
                        valueRange = -60f..-20f,
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "-60 dB",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.outline
                        )
                        Text(
                            text = silenceLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.outline
                        )
                        Text(
                            text = "-20 dB",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.outline
                        )
                    }
                }
            }
        }

        SettingsSection(title = "Routing & latency tuning") {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(
                    text = "These controls are intentionally granular. Changes apply immediately to new utterances.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                LabeledFloatSlider(
                    label = "FAST path minimum confidence",
                    helper = "If router confidence is below this, request falls back to FULL cloud path.",
                    value = fastPathMinConfidence,
                    valueRange = 0f..1f,
                    onValueChange = { fastPathMinConfidence = it },
                    onValueChangeFinished = {
                        userPrefs.edit().putFloat(RoutingSettings.KEY_FAST_PATH_MIN_CONFIDENCE, fastPathMinConfidence).apply()
                    },
                )

                SettingSwitch(
                    title = "FAST time intent enabled",
                    checked = fastTimeEnabled,
                    onCheckedChange = {
                        fastTimeEnabled = it
                        userPrefs.edit().putBoolean(RoutingSettings.KEY_FAST_TIME_ENABLED, it).apply()
                    }
                )
                SettingSwitch(
                    title = "FAST date intent enabled",
                    checked = fastDateEnabled,
                    onCheckedChange = {
                        fastDateEnabled = it
                        userPrefs.edit().putBoolean(RoutingSettings.KEY_FAST_DATE_ENABLED, it).apply()
                    }
                )
                SettingSwitch(
                    title = "FAST math intent enabled",
                    checked = fastMathEnabled,
                    onCheckedChange = {
                        fastMathEnabled = it
                        userPrefs.edit().putBoolean(RoutingSettings.KEY_FAST_MATH_ENABLED, it).apply()
                    }
                )
                SettingSwitch(
                    title = "FAST weather intent enabled",
                    checked = fastWeatherEnabled,
                    onCheckedChange = {
                        fastWeatherEnabled = it
                        userPrefs.edit().putBoolean(RoutingSettings.KEY_FAST_WEATHER_ENABLED, it).apply()
                    }
                )
                SettingSwitch(
                    title = "FAST note readback intent enabled",
                    checked = fastNoteReadbackEnabled,
                    onCheckedChange = {
                        fastNoteReadbackEnabled = it
                        userPrefs.edit().putBoolean(RoutingSettings.KEY_FAST_NOTE_READBACK_ENABLED, it).apply()
                    }
                )

                LabeledFloatSlider(
                    label = "FAST time confidence",
                    value = fastTimeConfidence,
                    valueRange = 0f..1f,
                    onValueChange = { fastTimeConfidence = it },
                    onValueChangeFinished = {
                        userPrefs.edit().putFloat(RoutingSettings.KEY_FAST_TIME_CONFIDENCE, fastTimeConfidence).apply()
                    },
                )
                LabeledFloatSlider(
                    label = "FAST date confidence",
                    value = fastDateConfidence,
                    valueRange = 0f..1f,
                    onValueChange = { fastDateConfidence = it },
                    onValueChangeFinished = {
                        userPrefs.edit().putFloat(RoutingSettings.KEY_FAST_DATE_CONFIDENCE, fastDateConfidence).apply()
                    },
                )
                LabeledFloatSlider(
                    label = "FAST math confidence",
                    value = fastMathConfidence,
                    valueRange = 0f..1f,
                    onValueChange = { fastMathConfidence = it },
                    onValueChangeFinished = {
                        userPrefs.edit().putFloat(RoutingSettings.KEY_FAST_MATH_CONFIDENCE, fastMathConfidence).apply()
                    },
                )
                LabeledFloatSlider(
                    label = "FAST weather confidence",
                    value = fastWeatherConfidence,
                    valueRange = 0f..1f,
                    onValueChange = { fastWeatherConfidence = it },
                    onValueChangeFinished = {
                        userPrefs.edit().putFloat(RoutingSettings.KEY_FAST_WEATHER_CONFIDENCE, fastWeatherConfidence).apply()
                    },
                )
                LabeledFloatSlider(
                    label = "FAST note readback confidence",
                    helper = "Controls confidence for local commands like 'read my notes from this morning'.",
                    value = fastNoteReadbackConfidence,
                    valueRange = 0f..1f,
                    onValueChange = { fastNoteReadbackConfidence = it },
                    onValueChangeFinished = {
                        userPrefs.edit()
                            .putFloat(RoutingSettings.KEY_FAST_NOTE_READBACK_CONFIDENCE, fastNoteReadbackConfidence)
                            .apply()
                    },
                )

                LabeledFloatSlider(
                    label = "Complex partial confidence",
                    helper = "Confidence assigned when complex intent is detected before final transcript.",
                    value = complexPartialConfidence,
                    valueRange = 0f..1f,
                    onValueChange = { complexPartialConfidence = it },
                    onValueChangeFinished = {
                        userPrefs.edit().putFloat(
                            RoutingSettings.KEY_COMPLEX_PARTIAL_CONFIDENCE,
                            complexPartialConfidence,
                        ).apply()
                    },
                )
                LabeledFloatSlider(
                    label = "Complex final confidence",
                    value = complexFinalConfidence,
                    valueRange = 0f..1f,
                    onValueChange = { complexFinalConfidence = it },
                    onValueChangeFinished = {
                        userPrefs.edit().putFloat(
                            RoutingSettings.KEY_COMPLEX_FINAL_CONFIDENCE,
                            complexFinalConfidence,
                        ).apply()
                    },
                )
                LabeledFloatSlider(
                    label = "Default partial confidence",
                    value = defaultPartialConfidence,
                    valueRange = 0f..1f,
                    onValueChange = { defaultPartialConfidence = it },
                    onValueChangeFinished = {
                        userPrefs.edit().putFloat(
                            RoutingSettings.KEY_DEFAULT_PARTIAL_CONFIDENCE,
                            defaultPartialConfidence,
                        ).apply()
                    },
                )
                LabeledFloatSlider(
                    label = "Default final confidence",
                    value = defaultFinalConfidence,
                    valueRange = 0f..1f,
                    onValueChange = { defaultFinalConfidence = it },
                    onValueChangeFinished = {
                        userPrefs.edit().putFloat(
                            RoutingSettings.KEY_DEFAULT_FINAL_CONFIDENCE,
                            defaultFinalConfidence,
                        ).apply()
                    },
                )

                SettingSwitch(
                    title = "Prewarm on undecided partials",
                    checked = prewarmOnUndecidedPartial,
                    onCheckedChange = {
                        prewarmOnUndecidedPartial = it
                        userPrefs.edit().putBoolean(RoutingSettings.KEY_PREWARM_ON_UNDECIDED_PARTIAL, it).apply()
                    }
                )
                SettingSwitch(
                    title = "Prewarm on complex intent",
                    checked = prewarmOnComplex,
                    onCheckedChange = {
                        prewarmOnComplex = it
                        userPrefs.edit().putBoolean(RoutingSettings.KEY_PREWARM_ON_COMPLEX, it).apply()
                    }
                )

                SettingSwitch(
                    title = "Adaptive endpointing",
                    checked = adaptiveEndpointingEnabled,
                    onCheckedChange = {
                        adaptiveEndpointingEnabled = it
                        userPrefs.edit().putBoolean(RoutingSettings.KEY_ADAPTIVE_ENDPOINTING_ENABLED, it).apply()
                    },
                    subtitle = "Dynamically shortens end-of-speech silence timeout for high-confidence requests.",
                )

                SettingSwitch(
                    title = "FAST speculative pre-synthesis",
                    checked = fastSpeculativeEnabled,
                    onCheckedChange = {
                        fastSpeculativeEnabled = it
                        userPrefs.edit().putBoolean(RoutingSettings.KEY_FAST_SPECULATIVE_ENABLED, it).apply()
                    },
                    subtitle = "Pre-synthesizes likely FAST responses from partial transcript and reuses them on final match.",
                )

                LabeledFloatSlider(
                    label = "Speculative FAST minimum confidence",
                    helper = "Speculation only starts when partial routing confidence is at or above this value.",
                    value = fastSpeculativeMinConfidence,
                    valueRange = 0f..1f,
                    onValueChange = { fastSpeculativeMinConfidence = it },
                    onValueChangeFinished = {
                        userPrefs.edit()
                            .putFloat(RoutingSettings.KEY_FAST_SPECULATIVE_MIN_CONFIDENCE, fastSpeculativeMinConfidence)
                            .apply()
                    },
                )

                LabeledLongSlider(
                    label = "Speculative minimum partial chars",
                    helper = "Minimum partial transcript length before speculative FAST synthesis starts.",
                    value = fastSpeculativeMinPartialChars,
                    valueRange = 4L..80L,
                    onValueChange = { fastSpeculativeMinPartialChars = it },
                    onValueChangeFinished = {
                        userPrefs.edit()
                            .putInt(
                                RoutingSettings.KEY_FAST_SPECULATIVE_MIN_PARTIAL_CHARS,
                                fastSpeculativeMinPartialChars.toInt(),
                            )
                            .apply()
                    },
                )

                LabeledFloatSlider(
                    label = "Endpointing high-confidence minimum",
                    helper = "When router confidence exceeds this, shorter endpointing can be used.",
                    value = endpointingHighConfidenceMin,
                    valueRange = 0f..1f,
                    onValueChange = { endpointingHighConfidenceMin = it },
                    onValueChangeFinished = {
                        userPrefs.edit()
                            .putFloat(RoutingSettings.KEY_ENDPOINTING_HIGH_CONFIDENCE_MIN, endpointingHighConfidenceMin)
                            .apply()
                    },
                )

                LabeledLongSlider(
                    label = "Endpointing silence (FAST)",
                    helper = "Used for confident FAST intents to reduce response start delay.",
                    value = endpointingFastSilenceMs,
                    valueRange = 300L..1500L,
                    onValueChange = { endpointingFastSilenceMs = it },
                    onValueChangeFinished = {
                        userPrefs.edit()
                            .putLong(RoutingSettings.KEY_ENDPOINTING_FAST_SILENCE_MS, endpointingFastSilenceMs)
                            .apply()
                    },
                )

                LabeledLongSlider(
                    label = "Endpointing silence (high confidence)",
                    value = endpointingHighConfidenceSilenceMs,
                    valueRange = 300L..1800L,
                    onValueChange = { endpointingHighConfidenceSilenceMs = it },
                    onValueChangeFinished = {
                        userPrefs.edit()
                            .putLong(
                                RoutingSettings.KEY_ENDPOINTING_HIGH_CONFIDENCE_SILENCE_MS,
                                endpointingHighConfidenceSilenceMs,
                            )
                            .apply()
                    },
                )

                LabeledLongSlider(
                    label = "Endpointing silence (default)",
                    helper = "Fallback silence timeout when confidence is low/uncertain.",
                    value = endpointingDefaultSilenceMs,
                    valueRange = 400L..2500L,
                    onValueChange = { endpointingDefaultSilenceMs = it },
                    onValueChangeFinished = {
                        userPrefs.edit()
                            .putLong(RoutingSettings.KEY_ENDPOINTING_DEFAULT_SILENCE_MS, endpointingDefaultSilenceMs)
                            .apply()
                    },
                )

                OutlinedButton(
                    onClick = {
                        val d = RoutingSettings.DEFAULT

                        fastPathMinConfidence = d.fastPathMinConfidence
                        fastTimeEnabled = d.fastTimeEnabled
                        fastDateEnabled = d.fastDateEnabled
                        fastMathEnabled = d.fastMathEnabled
                        fastWeatherEnabled = d.fastWeatherEnabled
                        fastNoteReadbackEnabled = d.fastNoteReadbackEnabled
                        fastTimeConfidence = d.fastTimeConfidence
                        fastDateConfidence = d.fastDateConfidence
                        fastMathConfidence = d.fastMathConfidence
                        fastWeatherConfidence = d.fastWeatherConfidence
                        fastNoteReadbackConfidence = d.fastNoteReadbackConfidence
                        complexPartialConfidence = d.complexPartialConfidence
                        complexFinalConfidence = d.complexFinalConfidence
                        defaultPartialConfidence = d.defaultPartialConfidence
                        defaultFinalConfidence = d.defaultFinalConfidence
                        prewarmOnUndecidedPartial = d.prewarmOnUndecidedPartial
                        prewarmOnComplex = d.prewarmOnComplex
                        adaptiveEndpointingEnabled = d.adaptiveEndpointingEnabled
                        endpointingHighConfidenceMin = d.endpointingHighConfidenceMin
                        endpointingFastSilenceMs = d.endpointingFastSilenceMs
                        endpointingHighConfidenceSilenceMs = d.endpointingHighConfidenceSilenceMs
                        endpointingDefaultSilenceMs = d.endpointingDefaultSilenceMs
                        fastSpeculativeEnabled = d.fastSpeculativeEnabled
                        fastSpeculativeMinConfidence = d.fastSpeculativeMinConfidence
                        fastSpeculativeMinPartialChars = d.fastSpeculativeMinPartialChars.toLong()

                        userPrefs.edit()
                            .putFloat(RoutingSettings.KEY_FAST_PATH_MIN_CONFIDENCE, d.fastPathMinConfidence)
                            .putBoolean(RoutingSettings.KEY_FAST_TIME_ENABLED, d.fastTimeEnabled)
                            .putBoolean(RoutingSettings.KEY_FAST_DATE_ENABLED, d.fastDateEnabled)
                            .putBoolean(RoutingSettings.KEY_FAST_MATH_ENABLED, d.fastMathEnabled)
                            .putBoolean(RoutingSettings.KEY_FAST_WEATHER_ENABLED, d.fastWeatherEnabled)
                            .putBoolean(RoutingSettings.KEY_FAST_NOTE_READBACK_ENABLED, d.fastNoteReadbackEnabled)
                            .putFloat(RoutingSettings.KEY_FAST_TIME_CONFIDENCE, d.fastTimeConfidence)
                            .putFloat(RoutingSettings.KEY_FAST_DATE_CONFIDENCE, d.fastDateConfidence)
                            .putFloat(RoutingSettings.KEY_FAST_MATH_CONFIDENCE, d.fastMathConfidence)
                            .putFloat(RoutingSettings.KEY_FAST_WEATHER_CONFIDENCE, d.fastWeatherConfidence)
                            .putFloat(
                                RoutingSettings.KEY_FAST_NOTE_READBACK_CONFIDENCE,
                                d.fastNoteReadbackConfidence,
                            )
                            .putFloat(RoutingSettings.KEY_COMPLEX_PARTIAL_CONFIDENCE, d.complexPartialConfidence)
                            .putFloat(RoutingSettings.KEY_COMPLEX_FINAL_CONFIDENCE, d.complexFinalConfidence)
                            .putFloat(RoutingSettings.KEY_DEFAULT_PARTIAL_CONFIDENCE, d.defaultPartialConfidence)
                            .putFloat(RoutingSettings.KEY_DEFAULT_FINAL_CONFIDENCE, d.defaultFinalConfidence)
                            .putBoolean(
                                RoutingSettings.KEY_PREWARM_ON_UNDECIDED_PARTIAL,
                                d.prewarmOnUndecidedPartial,
                            )
                            .putBoolean(RoutingSettings.KEY_PREWARM_ON_COMPLEX, d.prewarmOnComplex)
                            .putBoolean(RoutingSettings.KEY_ADAPTIVE_ENDPOINTING_ENABLED, d.adaptiveEndpointingEnabled)
                            .putFloat(
                                RoutingSettings.KEY_ENDPOINTING_HIGH_CONFIDENCE_MIN,
                                d.endpointingHighConfidenceMin,
                            )
                            .putLong(RoutingSettings.KEY_ENDPOINTING_FAST_SILENCE_MS, d.endpointingFastSilenceMs)
                            .putLong(
                                RoutingSettings.KEY_ENDPOINTING_HIGH_CONFIDENCE_SILENCE_MS,
                                d.endpointingHighConfidenceSilenceMs,
                            )
                            .putLong(RoutingSettings.KEY_ENDPOINTING_DEFAULT_SILENCE_MS, d.endpointingDefaultSilenceMs)
                            .putBoolean(RoutingSettings.KEY_FAST_SPECULATIVE_ENABLED, d.fastSpeculativeEnabled)
                            .putFloat(
                                RoutingSettings.KEY_FAST_SPECULATIVE_MIN_CONFIDENCE,
                                d.fastSpeculativeMinConfidence,
                            )
                            .putInt(
                                RoutingSettings.KEY_FAST_SPECULATIVE_MIN_PARTIAL_CHARS,
                                d.fastSpeculativeMinPartialChars,
                            )
                            .apply()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                    shape = MaterialTheme.shapes.large,
                ) {
                    Text(text = "Reset routing settings to defaults")
                }
            }
        }

        SettingsSection(title = "Latency debug") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Rolling p50/p90/p95 from live sessions (updates every ~2s).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                OutlinedButton(
                    onClick = {
                        LatencyTelemetry.resetAll()
                        latencySnapshots = LatencyTelemetry.snapshots()
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                ) {
                    Text(text = "Reset telemetry counters")
                }

                if (latencySnapshots.isEmpty()) {
                    Text(
                        text = "No latency samples yet. Trigger wake + one full turn.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    val metricOrder = mapOf(
                        "wake_to_listening_ms" to 0,
                        "turn_claude_first_delta_ms" to 1,
                        "turn_tts_first_byte_ms" to 2,
                        "turn_first_playback_ms" to 3,
                        "turn_total_ms" to 4,
                        "tool_execution_ms" to 5,
                        "tool_followup_claude_ms" to 6,
                        "tool_roundtrip_ms" to 7,
                        "tool_call_count" to 8,
                        "tool_rounds_per_turn" to 9,
                        "endpointing_mode_count_default" to 10,
                        "endpointing_mode_count_high_confidence" to 11,
                        "endpointing_mode_count_fast" to 12,
                    )

                    val metricLabels = mapOf(
                        "wake_to_listening_ms" to "Wake to listening",
                        "turn_claude_first_delta_ms" to "Claude first token",
                        "turn_tts_first_byte_ms" to "TTS first audio byte",
                        "turn_first_playback_ms" to "First playback start",
                        "turn_total_ms" to "Total turn",
                        "tool_execution_ms" to "Tool execution",
                        "tool_followup_claude_ms" to "Claude follow-up after tools",
                        "tool_roundtrip_ms" to "Tool round-trip total",
                        "tool_call_count" to "Tool calls per turn",
                        "tool_rounds_per_turn" to "Tool rounds per turn",
                        "endpointing_mode_count_default" to "Endpointing mode: default",
                        "endpointing_mode_count_high_confidence" to "Endpointing mode: high confidence",
                        "endpointing_mode_count_fast" to "Endpointing mode: fast",
                    )

                    val metricDescriptions = mapOf(
                        "wake_to_listening_ms" to "Time from wake detection to active listening state.",
                        "turn_claude_first_delta_ms" to "Delay from final transcript to first Claude token.",
                        "turn_tts_first_byte_ms" to "Delay from turn start to first TTS audio byte.",
                        "turn_first_playback_ms" to "Delay from turn start to first audible playback.",
                        "turn_total_ms" to "End-to-end user turn latency.",
                        "tool_execution_ms" to "Local tool execution time before follow-up response.",
                        "tool_followup_claude_ms" to "Claude follow-up latency after tool results are sent.",
                        "tool_roundtrip_ms" to "Total tool call round-trip latency in a turn.",
                        "tool_call_count" to "Number of tool calls requested in a turn.",
                        "tool_rounds_per_turn" to "How many tool-use loops were needed in a turn.",
                        "endpointing_mode_count_default" to "How often default endpointing mode is selected.",
                        "endpointing_mode_count_high_confidence" to "How often high-confidence endpointing mode is selected.",
                        "endpointing_mode_count_fast" to "How often fast endpointing mode is selected.",
                    )

                    latencySnapshots
                        .sortedWith(
                            compareBy<LatencyTelemetry.Snapshot>(
                                { metricOrder[it.metric] ?: Int.MAX_VALUE },
                                { it.metric }
                            )
                        )
                        .forEach { snapshot ->
                        val isCounterMetric =
                            snapshot.metric.startsWith("endpointing_mode_count_") ||
                                snapshot.metric == "tool_call_count" ||
                                snapshot.metric == "tool_rounds_per_turn"
                        val badgeLabel = if (isCounterMetric) "Count" else "Latency"
                        val badgeContainerColor = if (isCounterMetric) {
                            MaterialTheme.colorScheme.secondaryContainer
                        } else {
                            MaterialTheme.colorScheme.primaryContainer
                        }
                        val badgeTextColor = if (isCounterMetric) {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        } else {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        }

                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                            ),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = metricLabels[snapshot.metric] ?: snapshot.metric,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Surface(
                                        color = badgeContainerColor,
                                        contentColor = badgeTextColor,
                                        shape = RoundedCornerShape(999.dp),
                                    ) {
                                        Text(
                                            text = badgeLabel,
                                            style = MaterialTheme.typography.labelSmall,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                        )
                                    }
                                }
                                metricDescriptions[snapshot.metric]?.let { description ->
                                    Text(
                                        text = description,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (isCounterMetric) {
                                    Text(
                                        text = "count=${snapshot.totalCount}  window=${snapshot.sampleCount}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = "p50=${snapshot.p50Ms}  p90=${snapshot.p90Ms}  p95=${snapshot.p95Ms}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                } else {
                                    Text(
                                        text = "n=${snapshot.sampleCount} total=${snapshot.totalCount}  p50=${snapshot.p50Ms}ms  p90=${snapshot.p90Ms}ms  p95=${snapshot.p95Ms}ms",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = "min=${snapshot.minMs}ms  max=${snapshot.maxMs}ms",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (saveError != null) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
            ) {
                Text(
                    text = saveError ?: "",
                    modifier = Modifier.padding(16.dp),
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        }

        Button(
            onClick = {
                coroutineScope.launch {
                    saveError = null
                    showSaveSuccess = false

                    if (anthropicKey.isNotBlank()) {
                        when (val r = keystoreManager.saveAnthropicApiKey(
                            key = anthropicKey,
                            requireBiometric = requireBiometricForKeys,
                        )) {
                            is KeystoreResult.Success -> Unit
                            is KeystoreResult.Error -> saveError = r.message
                        }
                    }

                    if (saveError == null && openAiKey.isNotBlank()) {
                        when (val r = keystoreManager.saveOpenAiApiKey(
                            key = openAiKey,
                            requireBiometric = requireBiometricForKeys,
                        )) {
                            is KeystoreResult.Success -> Unit
                            is KeystoreResult.Error -> saveError = r.message
                        }
                    }

                    if (saveError == null) showSaveSuccess = true
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
            shape = MaterialTheme.shapes.large,
        ) {
            Text(text = stringResource(R.string.save))
        }

        if (showSaveSuccess) {
            LaunchedEffect(showSaveSuccess) {
                kotlinx.coroutines.delay(2000)
                showSaveSuccess = false
            }

            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer
                )
            ) {
                Text(
                    text = "Settings saved successfully",
                    modifier = Modifier.padding(16.dp),
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
        }
    }
}

private fun Context.findFragmentActivity(): FragmentActivity? {
    var ctx = this
    while (ctx is ContextWrapper) {
        if (ctx is FragmentActivity) return ctx
        ctx = ctx.baseContext
    }
    return null
}

@Composable
fun SettingsSection(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier.fillMaxWidth()
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(bottom = 12.dp)
        )
        content()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ApiKeyField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    isVisible: Boolean,
    onVisibilityToggle: () -> Unit,
    modifier: Modifier = Modifier
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        modifier = modifier.fillMaxWidth(),
        visualTransformation = if (isVisible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        trailingIcon = {
            IconButton(onClick = onVisibilityToggle) {
                Icon(
                    imageVector = if (isVisible) Icons.Filled.Visibility else Icons.Filled.VisibilityOff,
                    contentDescription = if (isVisible) "Hide API key" else "Show API key"
                )
            }
        },
        singleLine = true
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LabeledDropdownSetting(
    label: String,
    value: String,
    options: List<String>,
    onSelected: (String) -> Unit,
    helper: String? = null,
) {
    var expanded by remember { mutableStateOf(false) }

    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )

        if (!helper.isNullOrBlank()) {
            Text(
                text = helper,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        ExposedDropdownMenuBox(
            expanded = expanded,
            onExpandedChange = { expanded = !expanded },
        ) {
            OutlinedTextField(
                value = value.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString() },
                onValueChange = {},
                readOnly = true,
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                modifier = Modifier
                    .fillMaxWidth()
                    .menuAnchor(),
                singleLine = true,
            )

            ExposedDropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
            ) {
                options.forEach { option ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                option.replaceFirstChar {
                                    if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString()
                                }
                            )
                        },
                        onClick = {
                            onSelected(option)
                            expanded = false
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingSwitch(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    subtitle: String? = null,
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Switch(checked = checked, onCheckedChange = onCheckedChange)
        }
        if (!subtitle.isNullOrBlank()) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun LabeledFloatSlider(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    helper: String? = null,
) {
    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )

        if (!helper.isNullOrBlank()) {
            Text(
                text = helper,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Spacer(modifier = Modifier.height(4.dp))

        Slider(
            value = value,
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = valueRange,
        )

        Text(
            text = String.format("%.2f", value),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.outline,
        )
    }
}

@Composable
private fun LabeledLongSlider(
    label: String,
    value: Long,
    valueRange: LongRange,
    onValueChange: (Long) -> Unit,
    onValueChangeFinished: () -> Unit,
    helper: String? = null,
) {
    val min = valueRange.first.toFloat()
    val max = valueRange.last.toFloat()

    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )

        if (!helper.isNullOrBlank()) {
            Text(
                text = helper,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Spacer(modifier = Modifier.height(4.dp))

        Slider(
            value = value.toFloat().coerceIn(min, max),
            onValueChange = { onValueChange(it.roundToInt().toLong().coerceIn(valueRange.first, valueRange.last)) },
            onValueChangeFinished = onValueChangeFinished,
            valueRange = min..max,
        )

        Text(
            text = "${value} ms",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.outline,
        )
    }
}

@Composable
private fun WakeCalibrationBars(
    samples: List<Float>,
    modifier: Modifier = Modifier,
) {
    if (samples.isEmpty()) return

    val clamped = samples.map { it.coerceIn(0f, 1f) }

    Column(modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(78.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            clamped.forEach { value ->
                val h = (12f + (value * 60f)).dp
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(h)
                        .background(
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.75f),
                            shape = RoundedCornerShape(6.dp),
                        ),
                )
            }
        }

        val min = clamped.minOrNull() ?: 0f
        val max = clamped.maxOrNull() ?: 0f
        val median = clamped.sorted().let { sorted -> sorted[sorted.size / 2] }

        Text(
            text = "min=${String.format(Locale.US, "%.2f", min)}  median=${String.format(Locale.US, "%.2f", median)}  max=${String.format(Locale.US, "%.2f", max)}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun wakeCalibrationGuidance(
    samples: List<Float>,
    suggestedThreshold: Float,
): String {
    if (samples.isEmpty()) {
        return "No samples captured yet."
    }

    val min = samples.minOrNull() ?: suggestedThreshold
    val max = samples.maxOrNull() ?: suggestedThreshold
    val spread = (max - min).coerceAtLeast(0f)

    return when {
        max < 0.45f ->
            "Wake confidence is low. Move closer to mic, reduce noise, and repeat calibration."

        spread > 0.25f ->
            "Confidence varies a lot between tries. Use the suggested threshold and test in your usual environment."

        suggestedThreshold > 0.70f ->
            "Suggested threshold is high; this reduces false wakes but may require a clearer trigger phrase."

        suggestedThreshold < 0.45f ->
            "Suggested threshold is low; this improves sensitivity but may increase false positives in noisy rooms."

        else ->
            "Calibration looks stable. Apply suggested threshold, then verify with a few real wake attempts."
    }
}