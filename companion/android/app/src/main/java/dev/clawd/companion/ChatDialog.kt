package dev.clawd.companion

import android.Manifest
import android.content.pm.PackageManager
import android.view.ViewTreeObserver
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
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
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@Composable
@OptIn(ExperimentalLayoutApi::class)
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
        val context = LocalContext.current
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        val quoteMarker = stringResource(R.string.chat_quote_marker)
        val speech = LocalVoiceRecognizer.current
        val voiceAvailable = remember(context, speech) { speech.available(context) }
        var quoteResult by remember { mutableStateOf<DraftInsertResult?>(null) }
        var draftEditor by remember { mutableStateOf<DraftEditor?>(null) }
        var microphoneHelp by remember { mutableStateOf(false) }
        var requestingMicrophone by remember { mutableStateOf(false) }
        val requestMicrophone = if (voiceAvailable) {
            rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                requestingMicrophone = false
                if (window.open) microphoneHelp = !granted
            }
        } else null
        LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { draftEditor = null }
        val scope = rememberCoroutineScope()
        val colors = MaterialTheme.colorScheme
        val list = remember { LazyListState() }
        var reading by remember { mutableStateOf(ChatReading()) }
        var finding by remember { mutableStateOf(false) }
        LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { finding = false }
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

        val canInsert = !finding && writable && messageId.matches(row.chatEpoch.orEmpty()) &&
            !sending && operation == null && !unavailable && reading.history != null
        val insertSession = remember(canInsert, view, lifecycle) { QuoteWindow() }
        DisposableEffect(insertSession) { onDispose { insertSession.open = false } }
        LaunchedEffect(canInsert) {
            if (!canInsert) {
                draftEditor = null
                microphoneHelp = false
            }
        }

        fun insertAvailable() = window.open && insertSession.open && canInsert && !sending && !unavailable &&
            view.isShown && view.hasWindowFocus() && lifecycle.currentState == Lifecycle.State.RESUMED &&
            chat.pending(row) == null

        fun quote(message: LanMessage, index: Int) {
            if (!insertAvailable() || draftEditor != null || list.layoutInfo.visibleItemsInfo.none { it.key == message.id } ||
                reading.history?.messages?.singleOrNull { it.id == message.id } !== message) return
            quoteResult = if (reading.replaced(message)) DraftInsertResult.Unavailable
                else chat.insertCodeQuote(row, message, index, quoteMarker)
        }

        fun clear(error: Throwable? = null) {
            finding = false
            quoteResult = null
            draftEditor = null
            resetVersion++
            reading = ChatReading()
            sync = if (error != null) sync.failed(error) else ChatSync()
            reportSync(sync.lastSuccess)
            older = false
            unavailable = true
        }

        fun deliver(checkOnly: Boolean, abandon: Boolean = false) {
            if (sending || finding || draftEditor != null) return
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

        LaunchedEffect(atEnd, reading.pending, finding) {
            if (!finding && atEnd && reading.pending != null) showLatest()
        }

        LaunchedEffect(Unit) {
            while (isActive) {
                val before = if (older) reading.history?.before else null
                val version = resetVersion
                try {
                    val page = chat.history(row, before)
                    if (version == resetVersion && (before == null || before == reading.history?.before)) {
                        val previous = reading.history
                        val follow = before == null && (previous == null || previous.messages.isEmpty() || (!finding && atEnd))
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

        val messages = reading.history?.messages.orEmpty()
        val newestFirst = remember(messages, row.agent) {
            // The two halves of a Claude turn may straddle a page boundary.
            (if (row.agent == "claude-code") messages.sortedBy { it.at } else messages).asReversed()
        }
        var selectedHit by remember(finding) { mutableStateOf<String?>(null) }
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
                    if (chat.usesRelay(row)) Text(stringResource(R.string.live_chat_relay),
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
                if (messages.isNotEmpty() && !sending && operation == null && draftEditor == null) {
                    IconButton(onClick = { finding = !finding }, modifier = Modifier.testTag("chat-find")) {
                        Icon(if (finding) Icons.Default.Close else Icons.Default.Search,
                            stringResource(if (finding) R.string.browser_close else R.string.find_loaded))
                    }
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
                                items(newestFirst, key = { it.id }) { message ->
                                    if (message.id == selectedHit) {
                                        Text(stringResource(R.string.find_match), color = colors.primary,
                                            style = MaterialTheme.typography.labelMedium)
                                    }
                                    MessageBubble(message, row.agent,
                                        onQuote = if (canInsert && draftEditor == null && message.role == "assistant" &&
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
                if (!finding && !unavailable && reading.history?.messages?.isNotEmpty() == true) {
                    ChatLatestRow(
                        visible = list.canScrollBackward,
                        hasUpdates = reading.pending != null,
                        onClick = ::showLatest,
                    )
                }
            }
            if (finding) {
                ChatFindBar(newestFirst) { index ->
                    selectedHit = index?.let { newestFirst[it].id }
                    if (index != null) list.requestScrollToItem(index)
                }
            } else Column(Modifier.background(colors.surface).fillMaxWidth().padding(14.dp)) {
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
                    val editor = draftEditor
                    if (editor != null && canInsert) {
                        key(editor) {
                            fun current() = draftEditor === editor && insertAvailable()
                            fun cancel() { if (draftEditor === editor) draftEditor = null }
                            if (editor.kind == DraftEditorKind.Voice) {
                                DisposableEffect(view) {
                                    val tree = view.viewTreeObserver
                                    val listener = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
                                        if (!focused) cancel()
                                    }
                                    tree.addOnWindowFocusChangeListener(listener)
                                    onDispose { if (tree.isAlive) tree.removeOnWindowFocusChangeListener(listener) }
                                }
                                VoiceDraftEditor(::current, ::cancel) { text ->
                                    if (!current()) DraftInsertResult.Unavailable
                                    else chat.insertVoiceDraft(row, text).also { if (it == DraftInsertResult.Inserted) cancel() }
                                }
                            } else {
                                val label = stringResource(R.string.chat_path_marker)
                                ProjectPathEditor(onCancel = ::cancel) { path ->
                                    if (!current()) DraftInsertResult.Unavailable
                                    else chat.insertProjectReference(row, path, label).also {
                                        if (it == DraftInsertResult.Inserted) cancel()
                                    }
                                }
                            }
                        }
                    } else {
                        if (canInsert) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = {
                                    if (insertAvailable() && draftEditor == null) {
                                        quoteResult = null
                                        draftEditor = DraftEditor(DraftEditorKind.Path)
                                    }
                                }, modifier = Modifier.testTag("chat-path-open")) { Text(stringResource(R.string.chat_path_open)) }
                                if (requestMicrophone != null) {
                                    TextButton(onClick = {
                                        if (insertAvailable() && draftEditor == null && !requestingMicrophone) {
                                            microphoneHelp = false
                                            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                                                PackageManager.PERMISSION_GRANTED) {
                                                quoteResult = null
                                                draftEditor = DraftEditor(DraftEditorKind.Voice)
                                            } else {
                                                requestingMicrophone = true
                                                try {
                                                    requestMicrophone.launch(Manifest.permission.RECORD_AUDIO)
                                                } catch (_: RuntimeException) {
                                                    requestingMicrophone = false
                                                    microphoneHelp = true
                                                }
                                            }
                                        }
                                    }, enabled = !requestingMicrophone, modifier = Modifier.testTag("chat-voice-open")) {
                                        Text(stringResource(R.string.chat_voice_open))
                                    }
                                }
                            }
                            if (microphoneHelp) Text(stringResource(R.string.chat_voice_permission), style = MaterialTheme.typography.bodySmall)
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
private fun ChatFindBar(messages: List<LanMessage>, locate: (Int?) -> Unit) {
    var query by remember { mutableStateOf("") }
    val hits = remember(query, messages) {
        if (query.isBlank()) emptyList() else messages.indices.filter { messages[it].text.contains(query, ignoreCase = true) }
    }
    var position by remember(query, hits) { mutableIntStateOf(0) }
    LaunchedEffect(query, hits, position) { locate(hits.getOrNull(position)) }
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(horizontal = 12.dp)) {
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().testTag("chat-find-query"),
            singleLine = true, label = { Text(stringResource(R.string.find_loaded)) })
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.find_count, if (hits.isEmpty()) 0 else position + 1, hits.size),
                Modifier.weight(1f).testTag("chat-find-count"))
            IconButton(onClick = { position++ }, enabled = position < hits.lastIndex,
                modifier = Modifier.testTag("chat-find-older")) {
                Icon(Icons.Default.KeyboardArrowUp, stringResource(R.string.find_older))
            }
            IconButton(onClick = { position-- }, enabled = position > 0) {
                Icon(Icons.Default.KeyboardArrowDown, stringResource(R.string.find_newer))
            }
        }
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
private enum class DraftEditorKind { Path, Voice }
private class DraftEditor(val kind: DraftEditorKind)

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
