package dev.clawd.companion

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun VoiceDraftEditor(
    isCurrent: () -> Boolean,
    onCancel: () -> Unit,
    onInsert: (String) -> DraftInsertResult,
) {
    val recognizer = LocalVoiceRecognizer.current
    val context = LocalContext.current.applicationContext
    val locale = LocalTimestampLocale.current ?: LocalConfiguration.current.timestampLocale()
    var result by remember { mutableStateOf<VoiceResult?>(null) }
    var insertError by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(Unit) {
        if (!isCurrent()) {
            onCancel()
            return@LaunchedEffect
        }
        val reply = CompletableDeferred<VoiceResult>()
        val session = try {
            recognizer.start(context, locale.toLanguageTag()) { reply.complete(it) }
        } catch (_: RuntimeException) {
            result = VoiceResult.Unavailable
            return@LaunchedEffect
        }
        val recognized = try {
            withTimeoutOrNull(20_000) { reply.await() } ?: VoiceResult.NoSpeech
        } finally {
            reply.cancel()
            runCatching { session.close() }
        }
        if (isCurrent()) result = recognized else onCancel()
    }

    val text = (result as? VoiceResult.Transcript)?.text
    val status = when (result) {
        null -> R.string.chat_voice_listening
        VoiceResult.NoSpeech -> R.string.chat_voice_no_speech
        VoiceResult.Unavailable -> R.string.chat_voice_unavailable
        VoiceResult.TooLong -> R.string.chat_voice_too_long
        is VoiceResult.Transcript -> R.string.chat_voice_review
    }
    Text(stringResource(status), Modifier.testTag("chat-voice-status"), style = MaterialTheme.typography.bodySmall)
    if (text != null) {
        Text(text, Modifier.heightIn(max = 120.dp).verticalScroll(rememberScrollState()).testTag("chat-voice-preview"))
    }
    insertError?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = onCancel, modifier = Modifier.testTag("chat-voice-cancel")) {
            Text(stringResource(R.string.chat_path_cancel))
        }
        if (text != null) {
            Button(onClick = {
                insertError = when (onInsert(text)) {
                    DraftInsertResult.Inserted -> null
                    DraftInsertResult.TooLong -> R.string.chat_voice_too_long
                    DraftInsertResult.Unavailable -> R.string.chat_voice_unavailable
                }
            }, modifier = Modifier.testTag("chat-voice-insert")) { Text(stringResource(R.string.chat_path_add)) }
        }
    }
}
