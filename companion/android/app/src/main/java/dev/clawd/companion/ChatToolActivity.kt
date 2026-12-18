package dev.clawd.companion

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

@Composable
internal fun ChatToolActivity(events: List<ChatToolEvent>) {
    var expanded by remember { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded }, modifier = Modifier.testTag("chat-tool-toggle")) {
        Text(stringResource(if (expanded) R.string.chat_tools_hide else R.string.chat_tools_show))
    }
    if (expanded) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 128.dp).verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp).testTag("chat-tool-content"),
        ) {
            events.asReversed().forEach { event ->
                val label = when (event.kind) {
                    ChatToolKind.Command -> R.string.chat_tool_command
                    ChatToolKind.Read -> R.string.chat_tool_read
                    ChatToolKind.Edit -> R.string.chat_tool_edit
                    ChatToolKind.Search -> R.string.chat_tool_search
                    ChatToolKind.Other -> R.string.chat_tool_other
                }
                Text(
                    stringResource(R.string.chat_tool_event, stringResource(label), localTimestamp(event.at).text),
                    modifier = Modifier.padding(bottom = 6.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}
