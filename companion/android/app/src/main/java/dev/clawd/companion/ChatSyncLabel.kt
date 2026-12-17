package dev.clawd.companion

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp

@Composable
internal fun ChatSyncLabel(sync: ChatSync, modifier: Modifier = Modifier, detached: Boolean = false) {
    val lastSuccess = sync.lastSuccess
    if (lastSuccess == null && !sync.offline) return
    val style = MaterialTheme.typography.bodySmall
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Column(modifier.testTag("chat-sync-label"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (sync.offline) {
            Text(
                stringResource(if (detached) R.string.chat_sync_offline_detached else R.string.chat_sync_offline),
                style = style,
                color = color,
                modifier = Modifier.testTag("chat-sync-offline"),
            )
        }
        if (lastSuccess != null) {
            val timestamp = localTimestamp(lastSuccess)
            Text(
                stringResource(R.string.chat_sync_last_success, timestamp.date, timestamp.time),
                style = style.copy(lineBreak = LineBreak.Heading),
                color = color,
                modifier = Modifier.testTag("chat-sync-last-success"),
            )
        }
    }
}

@Composable
internal fun ChatHistoryLimit(modifier: Modifier = Modifier) {
    Text(
        stringResource(R.string.chat_history_reading_limit),
        modifier = modifier.testTag("chat-history-limit"),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
