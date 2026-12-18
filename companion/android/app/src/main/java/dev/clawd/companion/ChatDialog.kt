package dev.clawd.companion

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@Composable
internal fun ChatDialog(
    row: SessionRow,
    chat: LanChat,
    embedded: Boolean = false,
    onSyncChanged: (Long?) -> Unit = {},
    nowMillis: () -> Long = System::currentTimeMillis,
    close: () -> Unit,
) {
    val window = remember(chat, row.stableKey, row.chatEpoch, embedded) { QuoteWindow() }
    DisposableEffect(window) { onDispose { window.open = false } }
    fun dismiss() {
        window.open = false
        close()
    }
    val content: @Composable () -> Unit = {
        val view = LocalView.current
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        val quoteMarker = stringResource(R.string.chat_quote_marker)
        var quoteResult by remember { mutableStateOf<DraftInsertResult?>(null) }
        var pathEditor by remember { mutableStateOf<Any?>(null) }
        LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { pathEditor = null }
        val scope = rememberCoroutineScope()
        val colors = MaterialTheme.colorScheme
        val list = remember { LazyListState() }
        var reading by remember { mutableStateOf(ChatReading()) }
        var sync by remember { mutableStateOf(ChatSync()) }
        val reportSync by rememberUpdatedState(onSyncChanged)
        val clock by rememberUpdatedState(nowMillis)
        var resetVersion by remember { mutableIntStateOf(0) }
        var unavailable by remember { mutableStateOf(false) }
        var older by remember { mutableStateOf(false) }
        val operation = chat.pending(row)
        var outcome by remember { mutableStateOf("") }
        val receipt = if (operation != null) "unknown" else outcome.takeUnless { it == "unknown" }.orEmpty()
        var checking by remember { mutableStateOf(false) }
        var cleanupFailed by remember { mutableStateOf(false) }
        var sending by remember { mutableStateOf(false) }
        val draft = chat.drafts[row]
        val hasWriteAccess = row.chat == "write"
        val writable = hasWriteAccess && row.activity != "attention"
        val atEnd by remember { derivedStateOf { !list.canScrollBackward && !list.isScrollInProgress } }

        val canInsert = writable && messageId.matches(row.chatEpoch.orEmpty()) &&
            !sending && operation == null && !unavailable && reading.history != null
        val insertSession = remember(canInsert, view, lifecycle) { QuoteWindow() }
        DisposableEffect(insertSession) { onDispose { insertSession.open = false } }
        LaunchedEffect(canInsert) { if (!canInsert) pathEditor = null }

        fun insertAvailable() = window.open && insertSession.open && canInsert && !sending && !unavailable &&
            view.isShown && view.hasWindowFocus() && lifecycle.currentState == Lifecycle.State.RESUMED &&
            chat.pending(row) == null

        fun quote(message: LanMessage, index: Int) {
            if (!insertAvailable() || pathEditor != null || list.layoutInfo.visibleItemsInfo.none { it.key == message.id } ||
                reading.history?.messages?.singleOrNull { it.id == message.id } !== message) return
            quoteResult = if (reading.replaced(message)) DraftInsertResult.Unavailable
                else chat.insertCodeQuote(row, message, index, quoteMarker)
        }

        fun clear(error: Throwable? = null) {
            quoteResult = null
            pathEditor = null
            resetVersion++
            reading = ChatReading()
            sync = if (error != null) sync.failed(error) else ChatSync()
            reportSync(sync.lastSuccess)
            older = false
            unavailable = true
        }

        fun deliver(checkOnly: Boolean, abandon: Boolean = false) {
            if (sending || pathEditor != null) return
            quoteResult = null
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
                    if (reason != "busy" && reason != "storage") clear(e)
                    cleanupFailed = reason == "storage" && chat.pending(row) != null
                    outcome = when {
                        reason == "storage" -> "storage"
                        chat.pending(row) != null -> "unknown"
                        reason == "busy" && !checkOnly -> "busySend"
                        reason == "busy" -> "busy"
                        else -> "failed"
                    }
                } finally {
                    sending = false
                }
            }
        }

        fun showLatest() {
            reading = reading.latest()
            list.requestScrollToItem(0)
        }

        LaunchedEffect(atEnd, reading.pending) {
            if (atEnd && reading.pending != null) showLatest()
        }

        LaunchedEffect(Unit) {
            while (isActive) {
                val before = if (older) reading.history?.before else null
                val version = resetVersion
                try {
                    val page = chat.history(row, before)
                    if (version == resetVersion && (before == null || before == reading.history?.before)) {
                        val previous = reading.history
                        val follow = before == null && (previous == null || previous.messages.isEmpty() || atEnd)
                        reading = reading.receive(page, older = before != null, follow = follow)
                        if (before == null) {
                            val now = clock()
                            sync = sync.success(now)
                            reportSync(now)
                        }
                        unavailable = false
                        val changed = previous?.messages?.lastOrNull()?.id != page.messages.lastOrNull()?.id
                        if (follow && changed && page.messages.isNotEmpty()) list.requestScrollToItem(0)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // A stale cursor invalidates page data, but a failure still clears this reading state.
                    if (version == resetVersion) {
                        clear(e)
                        // Legacy hosts cannot prove grant continuity after an interrupted refresh.
                        if (row.chatEpoch == null) chat.drafts[row] = ""
                    }
                }
                if (before != null || reading.history?.before == null) older = false
                if (!older) delay(1500)
            }
        }

        Column(Modifier.fillMaxSize().background(colors.background).imePadding()) {
            Row(Modifier.fillMaxWidth().background(colors.surface).padding(vertical = 10.dp, horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = ::dismiss) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.live_chat_back))
                }
                Column(Modifier.weight(1f)) {
                    Text(row.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
                    Text(listOf(row.device, row.agent, row.project).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    ActivityLabel(row)
                    when {
                        row.activity == "interrupted" -> Text(
                            stringResource(R.string.live_chat_interrupted),
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                        )
                        row.activity == "attention" && !hasWriteAccess -> AttentionNote()
                    }
                    if (!sync.offline && sync.lastSuccess != null) ChatSyncLabel(sync)
                }
            }
            Column(Modifier.weight(1f).fillMaxWidth()) {
                val activity = reading.history?.activity.orEmpty()
                if (!unavailable && !sync.offline && activity.isNotEmpty()) {
                    key(row.stableKey, row.chatEpoch) { ChatToolActivity(activity) }
                }
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    val page = reading.history
                    when {
                        sync.offline -> ChatSyncLabel(sync)
                        unavailable -> Text(stringResource(R.string.live_chat_unavailable),
                            Modifier.padding(24.dp).testTag("chat-unavailable"))
                        page == null -> CircularProgressIndicator()
                        page.messages.isEmpty() -> Text(stringResource(R.string.live_chat_empty))
                        else -> {
                            LazyColumn(Modifier.fillMaxSize().testTag("chat-message-list"), state = list, reverseLayout = true,
                                verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.Bottom),
                                contentPadding = PaddingValues(16.dp)) {
                                // The two halves of a Claude turn may straddle a page boundary.
                                val ordered = if (row.agent == "claude-code") page.messages.sortedBy { it.at } else page.messages
                                items(ordered.asReversed(), key = { it.id }) { message ->
                                    MessageBubble(message, row.agent,
                                        onQuote = if (canInsert && pathEditor == null && message.role == "assistant" &&
                                            !message.truncated && !reading.replaced(message)) {
                                            { index -> quote(message, index) }
                                        } else null)
                                }
                                if (reading.limited) {
                                    item { ChatHistoryLimit() }
                                } else if (page.before != null) item {
                                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                        TextButton(onClick = { older = true }, enabled = !older,
                                            modifier = Modifier.testTag("chat-load-older")) {
                                            Text(stringResource(if (older) R.string.live_chat_loading else R.string.live_chat_older))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (!unavailable && reading.history?.messages?.isNotEmpty() == true) {
                    ChatLatestRow(
                        visible = list.canScrollBackward,
                        hasUpdates = reading.pending != null,
                        onClick = ::showLatest,
                    )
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
                            receipt == "busySend" -> R.string.live_chat_send_busy
                            receipt == "busy" -> R.string.live_chat_busy
                            else -> R.string.live_chat_failed
                        }), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        if (!sending && receipt == "unknown" && writable) {
                            TextButton(onClick = { deliver(true) }) { Text(stringResource(R.string.live_chat_check)) }
                        }
                    }
                }
                if (!sending && receipt == "unknown" && writable && reading.history != null) {
                    TextButton(onClick = { deliver(true, abandon = true) }) { Text(stringResource(R.string.live_chat_ack)) }
                }
                if (!hasWriteAccess) {
                    Text(stringResource(R.string.live_chat_read),
                        color = colors.primary, style = MaterialTheme.typography.labelLarge)
                } else if (!writable) {
                    Text(stringResource(R.string.live_chat_attention),
                        color = colors.primary, style = MaterialTheme.typography.labelLarge)
                } else if (reading.history != null && receipt != "unknown") {
                    quoteResult?.let { result ->
                        Text(stringResource(when (result) {
                            DraftInsertResult.Inserted -> R.string.chat_quote_inserted
                            DraftInsertResult.TooLong -> R.string.chat_quote_too_long
                            DraftInsertResult.Unavailable -> R.string.chat_quote_unavailable
                        }), Modifier.testTag("chat-quote-result").semantics { liveRegion = LiveRegionMode.Polite },
                            style = MaterialTheme.typography.labelSmall)
                    }
                    val editor = pathEditor
                    if (editor != null && canInsert) {
                        val label = stringResource(R.string.chat_path_marker)
                        key(editor) {
                            ProjectPathEditor(onCancel = { if (pathEditor === editor) pathEditor = null }) { path ->
                                if (pathEditor !== editor || !insertAvailable()) DraftInsertResult.Unavailable
                                else chat.insertProjectReference(row, path, label).also { result ->
                                    if (result == DraftInsertResult.Inserted) pathEditor = null
                                }
                            }
                        }
                    } else {
                        if (canInsert) {
                            TextButton(onClick = {
                                if (insertAvailable() && pathEditor == null) {
                                    quoteResult = null
                                    pathEditor = Any()
                                }
                            }, modifier = Modifier.testTag("chat-path-open")) { Text(stringResource(R.string.chat_path_open)) }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(draft, { quoteResult = null; chat.drafts[row] = it }, Modifier.weight(1f),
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
    }
    key(window, row.chat, row.agent, row.project) {
        if (embedded) content()
        else Dialog(onDismissRequest = ::dismiss, properties = DialogProperties(
            usePlatformDefaultWidth = false, securePolicy = SecureFlagPolicy.SecureOn
        ), content = content)
    }
}

@Composable
private fun ChatLatestRow(visible: Boolean, hasUpdates: Boolean, onClick: () -> Unit) {
    // Measure both labels so visibility or wrapping cannot move the reversed list's bottom edge.
    Layout(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp),
        content = {
            ChatLatestButton(hasUpdates = hasUpdates, onClick = onClick)
            Box(Modifier.clearAndSetSemantics {}) {
                ChatLatestButton(hasUpdates = !hasUpdates, onClick = {})
            }
        },
    ) { measurables, constraints ->
        val buttonConstraints = constraints.copy(minWidth = 0, minHeight = 0)
        val button = measurables[0].measure(buttonConstraints)
        val otherLabel = measurables[1].measure(buttonConstraints)
        val width = constraints.maxWidth
        val height = maxOf(button.height, otherLabel.height)
        layout(width, height) {
            if (visible) button.placeRelative((width - button.width) / 2, (height - button.height) / 2)
        }
    }
}

private class QuoteWindow { var open = true }

@Composable
private fun MessageBubble(message: LanMessage, agent: String, onQuote: ((Int) -> Unit)?) {
    val mine = message.role == "user"
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
        val time = localTimestamp(message.at).text
        Text((if (mine) stringResource(R.string.live_chat_user) else agent) + " · " + time,
            style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
        Spacer(Modifier.height(5.dp))
        Surface(shape = if (mine) RoundedCornerShape(18.dp, 4.dp, 18.dp, 18.dp)
            else RoundedCornerShape(4.dp, 18.dp, 18.dp, 18.dp),
            color = if (mine) colors.primaryContainer else colors.surface) {
            Column(Modifier.widthIn(max = 560.dp).padding(14.dp)) {
                if (message.truncated) Text(stringResource(R.string.live_chat_truncated),
                    style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                if (mine) {
                    Text(message.text, style = MaterialTheme.typography.bodyMedium, lineHeight = 23.sp)
                } else {
                    // Retire button semantics even if an edit leaves this particular block intact.
                    key(message.text, message.at, message.truncated, message.role) {
                        ChatMarkdownBody(remember { parseChatMarkdown(message.text) }, onQuote = onQuote)
                    }
                }
            }
        }
    }
}
