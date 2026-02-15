package com.jackassistant.app.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jackassistant.app.network.StreamingTokenEvent
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Week-1: streaming assistant text bubble.
 *
 * Aggregates token deltas into a single string, but only flushes to Compose state at ~30fps
 * to reduce recomposition load.
 */
@Composable
fun StreamingTextBubble(
    tokenEvents: Flow<StreamingTokenEvent>,
    active: Boolean,
    resetKey: Int,
    modifier: Modifier = Modifier,
) {
    var visibleText by remember(resetKey) { mutableStateOf("") }
    var isComplete by remember(resetKey) { mutableStateOf(true) }

    val bufferText = remember(resetKey) { MutableStateFlow("") }
    val bufferComplete = remember(resetKey) { MutableStateFlow(true) }

    LaunchedEffect(tokenEvents, resetKey) {
        val sb = StringBuilder()
        var currentMessageId: Long? = null
        var lastSequenceId: Int = -1

        tokenEvents.collect { e ->
            if (currentMessageId != e.messageId) {
                currentMessageId = e.messageId
                lastSequenceId = -1
                sb.clear()
            }

            // Guard against duplicates/out-of-order events.
            if (e.sequenceId <= lastSequenceId) return@collect
            lastSequenceId = e.sequenceId

            if (e.chunk != null) {
                sb.clear()
                sb.append(e.chunk)
            } else {
                sb.append(e.token)
            }

            bufferText.value = sb.toString()
            bufferComplete.value = e.isComplete
        }
    }

    LaunchedEffect(resetKey) {
        while (true) {
            delay(33)
            val next = bufferText.value
            val complete = bufferComplete.value
            if (next != visibleText) visibleText = next
            if (complete != isComplete) isComplete = complete
        }
    }

    val showBubble = active || visibleText.isNotBlank()
    if (!showBubble) return

    val cursor = if (active && !isComplete) "▍" else ""
    val text = (visibleText + cursor).ifBlank { cursor }

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = MaterialTheme.shapes.medium,
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 8,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
