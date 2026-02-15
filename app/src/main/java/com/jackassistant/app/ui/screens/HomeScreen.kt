package com.jackassistant.app.ui.screens

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.viewmodel.compose.viewModel
import com.jackassistant.app.R
import com.jackassistant.app.audio.AudioLevelEvent
import com.jackassistant.app.data.db.NoteEntity
import com.jackassistant.app.network.StreamingTokenEvent
import com.jackassistant.app.security.ApiServices
import com.jackassistant.app.security.KeystoreManager
import com.jackassistant.app.ui.components.StreamingTextBubble
import com.jackassistant.app.ui.components.VoiceOrbWaveform
import com.jackassistant.app.voice.VoiceInteractionManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.Flow

enum class AssistantStatus {
    IDLE,
    LISTENING,
    THINKING,
    SPEAKING
}

@Composable
fun HomeScreen(
    homeViewModel: HomeViewModel = viewModel(),
) {
    val voiceState by homeViewModel.voiceState.collectAsState()
    val recentNotes by homeViewModel.recentNotes.collectAsState()

    val assistantStatus = when (voiceState) {
        VoiceInteractionManager.State.Idle -> AssistantStatus.IDLE
        is VoiceInteractionManager.State.Listening -> AssistantStatus.LISTENING
        is VoiceInteractionManager.State.Thinking -> AssistantStatus.THINKING
        is VoiceInteractionManager.State.Speaking -> AssistantStatus.SPEAKING
        is VoiceInteractionManager.State.Error -> AssistantStatus.IDLE
    }

    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val fragmentActivity = activity as? FragmentActivity
    val keystoreManager = remember { KeystoreManager(context) }

    var showRationaleDialog by remember { mutableStateOf(false) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var showApiKeyDialog by remember { mutableStateOf(false) }
    var apiKeyDialogMessage by remember { mutableStateOf("") }

    var voiceSessionKey by remember { mutableStateOf(0) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            homeViewModel.startVoiceLoop(fragmentActivity)
        } else {
            val permanentlyDenied = activity?.let {
                !ActivityCompat.shouldShowRequestPermissionRationale(
                    it,
                    Manifest.permission.RECORD_AUDIO
                )
            } ?: false

            if (permanentlyDenied) showSettingsDialog = true
        }
    }

    fun requestMicPermission() {
        val shouldShowRationale = activity?.let {
            ActivityCompat.shouldShowRequestPermissionRationale(it, Manifest.permission.RECORD_AUDIO)
        } ?: false

        if (shouldShowRationale) {
            showRationaleDialog = true
        } else {
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    fun startWithPermissionCheck() {
        val missingOpenAi = runCatching { !keystoreManager.hasApiKey(ApiServices.OPENAI) }
            .getOrDefault(true)
        val missingAnthropic = runCatching { !keystoreManager.hasApiKey(ApiServices.ANTHROPIC) }
            .getOrDefault(true)

        val needsRepairOpenAi = keystoreManager.needsApiKeyRepair(ApiServices.OPENAI)
        val needsRepairAnthropic = keystoreManager.needsApiKeyRepair(ApiServices.ANTHROPIC)

        if (missingOpenAi || missingAnthropic || needsRepairOpenAi || needsRepairAnthropic) {
            apiKeyDialogMessage = when {
                needsRepairOpenAi || needsRepairAnthropic ->
                    "Saved API keys are not readable (keystore entry missing). Please go to Settings and re-enter your keys."
                else ->
                    "Missing API keys. Please go to Settings and add your OpenAI + Claude keys before using voice."
            }
            showApiKeyDialog = true
            return
        }

        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (granted) homeViewModel.startVoiceLoop(fragmentActivity) else requestMicPermission()
    }

    DisposableEffect(Unit) {
        onDispose {
            homeViewModel.stop()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        VoiceInteractionPanel(
            voiceState = voiceState,
            assistantStatus = assistantStatus,
            streamingTokenEvents = homeViewModel.streamingTokenEvents,
            audioLevelEvents = homeViewModel.audioLevelEvents,
            resetKey = voiceSessionKey,
            onStart = {
                voiceSessionKey += 1
                startWithPermissionCheck()
            },
            onStop = { homeViewModel.stop() },
            modifier = Modifier.fillMaxWidth(),
        )

        Text(
            text = stringResource(R.string.recent_interactions),
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onBackground
        )

        RecentInteractionsList(
            notes = recentNotes,
            modifier = Modifier.weight(1f),
        )
    }

    if (showRationaleDialog) {
        AlertDialog(
            onDismissRequest = { showRationaleDialog = false },
            title = { Text(text = stringResource(R.string.mic_permission_title)) },
            text = { Text(text = stringResource(R.string.mic_permission_rationale)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRationaleDialog = false
                        permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }
                ) { Text(text = stringResource(R.string.continue_label)) }
            },
            dismissButton = {
                TextButton(onClick = { showRationaleDialog = false }) {
                    Text(text = stringResource(R.string.not_now_label))
                }
            }
        )
    }

    if (showSettingsDialog) {
        AlertDialog(
            onDismissRequest = { showSettingsDialog = false },
            title = { Text(text = stringResource(R.string.mic_permission_denied_title)) },
            text = { Text(text = stringResource(R.string.mic_permission_denied_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showSettingsDialog = false
                        context.openAppSettings()
                    }
                ) { Text(text = stringResource(R.string.open_settings_label)) }
            },
            dismissButton = {
                TextButton(onClick = { showSettingsDialog = false }) {
                    Text(text = stringResource(R.string.not_now_label))
                }
            }
        )
    }

    if (showApiKeyDialog) {
        AlertDialog(
            onDismissRequest = { showApiKeyDialog = false },
            title = { Text(text = "API keys required") },
            text = { Text(text = apiKeyDialogMessage) },
            confirmButton = {
                TextButton(onClick = { showApiKeyDialog = false }) {
                    Text(text = "OK")
                }
            },
        )
    }
}

private fun Context.findActivity(): Activity? {
    var ctx = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}

private fun Context.openAppSettings() {
    val intent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts("package", packageName, null)
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    startActivity(intent)
}

@Composable
private fun VoiceInteractionPanel(
    voiceState: VoiceInteractionManager.State,
    assistantStatus: AssistantStatus,
    streamingTokenEvents: Flow<StreamingTokenEvent>,
    audioLevelEvents: Flow<AudioLevelEvent>,
    resetKey: Int,
    onStart: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val statusDesc = when (assistantStatus) {
        AssistantStatus.IDLE -> "Idle"
        AssistantStatus.LISTENING -> "Listening"
        AssistantStatus.THINKING -> "Thinking"
        AssistantStatus.SPEAKING -> "Speaking"
    }

    Card(
        modifier = modifier.semantics(mergeDescendants = true) {
            contentDescription = "Assistant"
            stateDescription = statusDesc
        },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = MaterialTheme.shapes.medium,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.voice_capture_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )

            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                VoiceOrbWaveform(
                    audioLevelEvents = audioLevelEvents,
                    status = assistantStatus,
                    modifier = Modifier.size(180.dp),
                )
            }

            val streamActive = assistantStatus == AssistantStatus.THINKING || assistantStatus == AssistantStatus.SPEAKING
            StreamingTextBubble(
                tokenEvents = streamingTokenEvents,
                active = streamActive,
                resetKey = resetKey,
            )

            when (voiceState) {
                is VoiceInteractionManager.State.Listening -> {
                    if (voiceState.partialTranscript.isNotBlank()) {
                        Text(
                            text = voiceState.partialTranscript,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                is VoiceInteractionManager.State.Thinking -> {
                    Text(
                        text = voiceState.finalTranscript,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                is VoiceInteractionManager.State.Speaking -> {
                    Text(
                        text = voiceState.finalTranscript,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                else -> Unit
            }

            when (voiceState) {
                VoiceInteractionManager.State.Idle -> {
                    Button(
                        onClick = onStart,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp),
                        shape = MaterialTheme.shapes.large,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                    ) {
                        Text(text = "Tap to speak")
                    }
                }

                is VoiceInteractionManager.State.Error -> {
                    Text(
                        text = voiceState.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                    Button(
                        onClick = onStart,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp),
                        shape = MaterialTheme.shapes.large,
                    ) {
                        Text(text = "Retry")
                    }
                }

                else -> {
                    FilledTonalButton(
                        onClick = onStop,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp),
                        shape = MaterialTheme.shapes.large,
                    ) {
                        Text(text = "Stop")
                    }
                }
            }
        }
    }
}

@Composable
fun RecentInteractionsList(
    notes: List<NoteEntity>,
    modifier: Modifier = Modifier
) {
    LazyColumn(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (notes.isEmpty()) {
            item {
                Text(
                    text = "No recent interactions",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        } else {
            items(notes, key = { it.id }) { note ->
                InteractionCard(note = note)
            }
        }
    }
}

@Composable
fun InteractionCard(
    note: NoteEntity,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = MaterialTheme.shapes.small,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = note.transcriptIn,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            Text(
                text = note.transcriptOut,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )

            Text(
                text = formatTimestamp(note.timestamp),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.outline
            )
        }
    }
}

private fun formatTimestamp(timestamp: Long): String {
    val formatter = SimpleDateFormat("MMM dd, HH:mm", Locale.getDefault())
    return formatter.format(Date(timestamp))
}
