package dev.clawd.companion

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

private const val PAGE_SIZE = 5
private val Shape = RoundedCornerShape(6.dp)

@Composable
internal fun ChatPanel(demo: DemoRun, session: DemoSession, chat: ChatSnapshot) {
    val target = session.target
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        HorizontalDivider()
        Text(stringResource(R.string.chat_heading), Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleMedium)
        if (!chat.enabled) {
            Text(stringResource(R.string.chat_revoked), Modifier.testTag("chat-revoked"),
                color = colors.onSurfaceVariant)
            return@Column
        }
        val last = chat.messages.lastOrNull()
        var page by remember(target, chat.messages.size) { mutableIntStateOf(0) }
        val oldestPage = (chat.messages.size - 1).coerceAtLeast(0) / PAGE_SIZE
        val end = chat.messages.size - page * PAGE_SIZE
        val start = (end - PAGE_SIZE).coerceAtLeast(0)
        if (chat.messages.size > PAGE_SIZE) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = { page = (page + 1).coerceAtMost(oldestPage) }, enabled = start > 0) {
                    Text(stringResource(R.string.chat_older))
                }
                TextButton(onClick = { page = (page - 1).coerceAtLeast(0) }, enabled = page > 0) {
                    Text(stringResource(R.string.chat_newer))
                }
            }
        }
        for (message in chat.messages.subList(start, end)) {
            key(message.operationId) { MessagePair(message) }
        }
        if (page == 0) {
            Text(session.identity(), style = MaterialTheme.typography.labelLarge, color = colors.primary)
            Text(session.path, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            if (last != null && last.status != ChatStatus.Completed) {
                val unknown = last.status == ChatStatus.Unknown
                if (unknown) Text(stringResource(R.string.chat_no_retry), style = MaterialTheme.typography.bodySmall)
                Button(
                    onClick = { demo.resolve(target, last) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .testTag(if (unknown) "chat-recover" else "chat-complete"),
                    shape = Shape,
                ) {
                    Text(stringResource(if (unknown) R.string.chat_recover else R.string.chat_complete))
                }
            } else if (chat.full) {
                Text(stringResource(R.string.chat_full))
            } else {
                val focus = LocalFocusManager.current
                OutlinedTextField(
                    value = chat.draft,
                    onValueChange = { demo.edit(target, it) },
                    label = { Text(stringResource(R.string.chat_input)) },
                    modifier = Modifier.fillMaxWidth().testTag("chat-input"),
                    shape = Shape, maxLines = 5,
                    isError = chat.draft.isNotEmpty() && !chat.validDraft,
                )
                if (chat.draft.isNotEmpty() && !chat.validDraft) {
                    Text(stringResource(R.string.chat_invalid), color = colors.error,
                        style = MaterialTheme.typography.bodySmall)
                }
                fun submit(loseReceipt: Boolean) {
                    if (page != 0) return
                    focus.clearFocus()
                    demo.send(target, chat.draft, loseReceipt)
                }
                Button(
                    onClick = { submit(loseReceipt = false) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("chat-send"),
                    shape = Shape, enabled = chat.canSend,
                ) { Text(stringResource(R.string.chat_send)) }
                OutlinedButton(
                    onClick = { submit(loseReceipt = true) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("chat-lose"),
                    shape = Shape, enabled = chat.canSend,
                ) { Text(stringResource(R.string.chat_lose)) }
            }
        }
        TextButton(
            onClick = { demo.revoke(target) },
            modifier = Modifier.heightIn(min = 48.dp).testTag("chat-revoke"),
        ) { Text(stringResource(R.string.chat_revoke), color = colors.error) }
    }
}

@Composable
private fun ColumnScope.MessagePair(message: ChatMessage) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.align(Alignment.End).widthIn(max = 480.dp).padding(start = 24.dp),
        color = colors.secondaryContainer, shape = Shape,
    ) {
        Text(message.text, Modifier.padding(12.dp).testTag("chat-message"))
    }
    val status = when (message.status) {
        ChatStatus.Queued -> R.string.chat_queued
        ChatStatus.Unknown -> R.string.chat_unknown
        ChatStatus.Completed -> R.string.chat_done
    }
    Text(stringResource(status), Modifier.align(Alignment.End).semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
    message.reply?.let { reply ->
        Surface(
            modifier = Modifier.align(Alignment.Start).widthIn(max = 480.dp).padding(end = 24.dp),
            color = colors.surface, shape = Shape,
        ) {
            Text(reply, Modifier.padding(12.dp).testTag("chat-reply"))
        }
    }
}
