package dev.clawd.companion

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@Composable
internal fun ChatDialog(row: SessionRow, chat: LanChat, embedded: Boolean = false, close: () -> Unit) {
    val content: @Composable () -> Unit = {
        val scope = rememberCoroutineScope()
        val colors = MaterialTheme.colorScheme
        val list = rememberLazyListState()
        var history by remember { mutableStateOf<LanHistory?>(null) }
        var unavailable by remember { mutableStateOf(false) }
        var older by remember { mutableStateOf(false) }
        val operation = chat.pending(row)
        var outcome by remember { mutableStateOf("") }
        val receipt = if (operation != null) "unknown" else outcome.takeUnless { it == "unknown" }.orEmpty()
        var checking by remember { mutableStateOf(false) }
        var cleanupFailed by remember { mutableStateOf(false) }
        var sending by remember { mutableStateOf(false) }
        val draft = chat.drafts[row]
        val writable = row.chat == "write" && row.activity != "attention"
        val atEnd by remember { derivedStateOf { !list.canScrollBackward && !list.isScrollInProgress } }

        fun clear() {
            history = null
            unavailable = true
        }

        fun deliver(checkOnly: Boolean, abandon: Boolean = false) {
            if (sending) return
            sending = true
            checking = checkOnly
            cleanupFailed = false
            scope.launch {
                try {
                    outcome = when {
                        abandon -> { chat.acknowledge(row, requireNotNull(operation)); "" }
                        checkOnly -> chat.check(row)
                        else -> chat.submit(row)
                    }
                    if (outcome == "unknown" && !checkOnly) clear()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val reason = (e as? LanFailure)?.reason
                    if (reason != "busy" && reason != "storage") clear()
                    cleanupFailed = reason == "storage" && chat.pending(row) != null
                    outcome = when {
                        reason == "storage" -> "storage"
                        chat.pending(row) != null -> "unknown"
                        reason == "busy" -> "busy"
                        else -> "failed"
                    }
                } finally {
                    sending = false
                }
            }
        }

        LaunchedEffect(Unit) {
            while (isActive) {
                val before = if (older) history?.before else null
                try {
                    val page = chat.history(row, before)
                    val follow = atEnd && before == null
                    val changed = history?.messages?.lastOrNull()?.id != page.messages.lastOrNull()?.id
                    val previous = history
                    // If a burst has no overlap, keep the reader anchored until they return to the end.
                    val gap = before == null && page.before != null && previous != null &&
                        previous.messages.isNotEmpty() && previous.messages.none { it.id == page.messages.first().id }
                    if (!gap || follow) history = previous?.merge(page, before != null) ?: page
                    unavailable = false
                    if (follow && changed && page.messages.isNotEmpty()) list.requestScrollToItem(0)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    clear()
                    // Legacy hosts cannot prove grant continuity after an interrupted refresh.
                    if (row.chatEpoch == null) chat.drafts[row] = ""
                }
                if (before != null || history?.before == null) older = false
                if (!older) delay(1500)
            }
        }

        Column(Modifier.fillMaxSize().background(colors.background).imePadding()) {
            Row(Modifier.fillMaxWidth().background(colors.surface).padding(vertical = 10.dp, horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = close) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.live_chat_back))
                }
                Column(Modifier.weight(1f)) {
                    Text(row.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
                    Text(listOf(row.device, row.agent, row.project).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    ActivityLabel(row)
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                val page = history
                when {
                    unavailable -> Text(stringResource(R.string.live_chat_unavailable), Modifier.padding(24.dp))
                    page == null -> CircularProgressIndicator()
                    page.messages.isEmpty() -> Text(stringResource(R.string.live_chat_empty))
                    else -> {
                        LazyColumn(Modifier.fillMaxSize(), state = list, reverseLayout = true,
                            verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.Bottom),
                            contentPadding = PaddingValues(16.dp)) {
                            // The two halves of a Claude turn may straddle a page boundary.
                            val ordered = if (row.agent == "claude-code") page.messages.sortedBy { it.at } else page.messages
                            items(ordered.asReversed(), key = { it.id }) { message ->
                                MessageBubble(message, row.agent)
                            }
                            if (page.before != null) item {
                                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                    TextButton(onClick = { older = true }, enabled = !older) {
                                        Text(stringResource(if (older) R.string.live_chat_loading else R.string.live_chat_older))
                                    }
                                }
                            }
                        }
                        if (!atEnd && list.canScrollBackward) {
                            FilledTonalButton(onClick = { scope.launch { list.animateScrollToItem(0) } },
                                modifier = Modifier.align(Alignment.BottomCenter).padding(10.dp)) {
                                Text(stringResource(R.string.live_chat_latest))
                            }
                        }
                    }
                }
            }
            Column(Modifier.background(colors.surface).fillMaxWidth().padding(14.dp)) {
                if (sending || receipt.isNotEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(when {
                            sending && checking -> R.string.live_chat_checking
                            sending -> R.string.live_chat_pending
                            cleanupFailed && operation != null -> R.string.live_chat_cleanup
                            receipt == "storage" -> R.string.live_chat_storage
                            receipt == "queued" -> R.string.live_chat_queued
                            receipt == "unknown" -> R.string.live_chat_unknown
                            receipt == "busy" -> R.string.live_chat_busy
                            else -> R.string.live_chat_failed
                        }), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        if (!sending && receipt == "unknown" && writable) {
                            TextButton(onClick = { deliver(true) }) { Text(stringResource(R.string.live_chat_check)) }
                        }
                    }
                }
                if (!sending && receipt == "unknown" && writable && history != null) {
                    TextButton(onClick = { deliver(true, abandon = true) }) { Text(stringResource(R.string.live_chat_ack)) }
                }
                if (!writable) {
                    Text(stringResource(if (row.activity == "attention") R.string.live_chat_busy else R.string.live_chat_read),
                        color = colors.primary, style = MaterialTheme.typography.labelLarge)
                } else if (history != null && receipt != "unknown") {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(draft, { chat.drafts[row] = it }, Modifier.weight(1f),
                            enabled = !sending, shape = RoundedCornerShape(22.dp), maxLines = 4,
                            placeholder = { Text(stringResource(R.string.live_chat_message, row.agent)) })
                        FilledIconButton(onClick = { deliver(false) }, enabled = !sending && canSendText(draft),
                            modifier = Modifier.size(48.dp)) {
                            Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.live_chat_send))
                        }
                    }
                    if (draft.length >= 3600 || (draft.isNotBlank() && !canSendText(draft))) {
                        Text(stringResource(R.string.live_chat_limit, draft.length), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
    if (embedded) content()
    else Dialog(onDismissRequest = close, properties = DialogProperties(
        usePlatformDefaultWidth = false, securePolicy = SecureFlagPolicy.SecureOn
    ), content = content)
}

@Composable
private fun MessageBubble(message: LanMessage, agent: String) {
    val mine = message.role == "user"
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
        val time = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(message.at))
        Text((if (mine) stringResource(R.string.live_chat_user) else agent) + " · " + time,
            style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
        Spacer(Modifier.height(5.dp))
        Surface(shape = if (mine) RoundedCornerShape(18.dp, 4.dp, 18.dp, 18.dp)
            else RoundedCornerShape(4.dp, 18.dp, 18.dp, 18.dp),
            color = if (mine) colors.primaryContainer else colors.surface) {
            Column(Modifier.widthIn(max = 560.dp).padding(14.dp)) {
                if (message.truncated) Text(stringResource(R.string.live_chat_truncated),
                    style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                Text(message.text, style = MaterialTheme.typography.bodyMedium, lineHeight = 23.sp,
                    fontFamily = if (message.text.contains("```")) FontFamily.Monospace else FontFamily.Default)
            }
        }
    }
}
