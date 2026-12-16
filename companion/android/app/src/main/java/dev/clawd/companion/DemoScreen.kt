package dev.clawd.companion

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Accent = Color(0xFFD97757)
private val PanelShape = RoundedCornerShape(6.dp)

@Composable
internal fun DemoStatus.label(): String = stringResource(when (this) {
    DemoStatus.Pending -> R.string.demo_pending
    DemoStatus.Running -> R.string.demo_running
    DemoStatus.Queued -> R.string.demo_queued
    DemoStatus.Unknown -> R.string.demo_unknown
    DemoStatus.Handled -> R.string.demo_handled
    DemoStatus.ReadOnly -> R.string.demo_read_only
    DemoStatus.Offline -> R.string.demo_offline
    DemoStatus.Approved -> R.string.demo_approved
    DemoStatus.Denied -> R.string.demo_denied
})

@Composable
internal fun DemoStatus.tint(): Color {
    val dark = isSystemInDarkTheme()
    return when (this) {
        DemoStatus.Pending -> MaterialTheme.colorScheme.primary
        DemoStatus.Running, DemoStatus.Approved -> if (dark) Color(0xFF74D884) else Color(0xFF216C35)
        DemoStatus.Queued, DemoStatus.Unknown -> if (dark) Color(0xFFFFC756) else Color(0xFF775000)
        DemoStatus.Denied -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
}

@Composable
internal fun DemoStatusBadge(status: DemoStatus) {
    val tint = status.tint()
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(6.dp).background(tint))
        Text(status.label(), color = tint, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

internal fun DemoSession.identity() = "$computer · $environment · $agent"

@Composable
internal fun PixelMark() {
    Canvas(Modifier.size(24.dp)) {
        val unit = size.width / 12
        fun block(x: Int, y: Int, w: Int, h: Int) {
            drawRect(Accent, Offset(unit * x, unit * y), Size(unit * w, unit * h))
        }
        block(2, 1, 2, 2)
        block(8, 1, 2, 2)
        block(1, 3, 10, 2)
        block(1, 5, 2, 2)
        block(4, 5, 4, 2)
        block(9, 5, 2, 2)
        block(1, 7, 10, 2)
        block(2, 9, 3, 2)
        block(7, 9, 3, 2)
    }
}

@Composable
internal fun DemoScreen(demo: DemoRun, onExit: () -> Unit) {
    var state by demo.state
    var aggregate by demo.aggregate
    var searching by demo.searching
    var query by demo.query
    var collapsed by demo.collapsed
    var chatOnly by demo.chatOnly
    // Keep the list position while a phone displays only the detail pane.
    val scroll = remember { LazyListState() }
    fun closeSearch() {
        searching = false
        query = ""
        scroll.requestScrollToItem(0)
    }
    BackHandler {
        when {
            state.selected != null -> state = state.back()
            searching -> closeSearch()
            chatOnly -> chatOnly = false
            else -> onExit()
        }
    }
    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding()) {
            DemoBanner(onExit)
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val wide = maxWidth >= 840.dp
                val listWidth = (maxWidth * .4f).coerceAtMost(440.dp)
                Row(Modifier.fillMaxSize()) {
                    if (wide || state.selected == null) {
                        val pane = if (wide) Modifier.width(listWidth) else Modifier.fillMaxWidth()
                        Column(pane.fillMaxHeight()) {
                            DemoToolbar(
                                state, aggregate, searching, query, chatOnly,
                                onChatFilter = {
                                    state = state.back()
                                    chatOnly = !chatOnly
                                    collapsed = emptySet()
                                    scroll.requestScrollToItem(0)
                                },
                                onToggleSearch = { if (searching) closeSearch() else searching = true },
                                onQuery = {
                                    state = state.back()
                                    query = it
                                    scroll.requestScrollToItem(0)
                                },
                                onMode = { aggregate = it; scroll.requestScrollToItem(0) },
                            )
                            SessionList(demo, state, aggregate, query, scroll, collapsed,
                                toggle = { id -> collapsed = if (id in collapsed) collapsed - id else collapsed + id },
                                open = { state = state.open(it.target) })
                        }
                    }
                    if (wide) VerticalDivider()
                    if (wide || state.selected != null) {
                        Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                            if (state.selected == null) {
                                Column(Modifier.verticalScroll(rememberScrollState()).padding(32.dp)) {
                                    PixelMark()
                                    Spacer(Modifier.height(12.dp))
                                    Text(stringResource(R.string.demo_pick), style = MaterialTheme.typography.titleMedium)
                                    Text(stringResource(R.string.demo_pick_hint), color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            } else key(state.selected?.target) {
                                val opened = state
                                DemoDetail(demo, opened, { if (state === opened) state = it }, showBack = !wide)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DemoBanner(onExit: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().background(colors.secondaryContainer).drawBehind {
            val step = 8.dp.toPx()
            var y = -step
            while (y < size.height) {
                drawLine(Accent, Offset(0f, y + step), Offset(step, y), 3.dp.toPx())
                y += step
            }
        }.padding(start = 18.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.demo_banner), Modifier.weight(1f).padding(vertical = 6.dp),
            color = colors.onSecondaryContainer, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
        TextButton(onClick = onExit, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.demo_exit), color = colors.onSecondaryContainer)
        }
    }
}

@Composable
private fun DemoToolbar(
    state: DemoState, aggregate: Boolean, searching: Boolean, query: String, chatOnly: Boolean,
    onChatFilter: () -> Unit,
    onToggleSearch: () -> Unit, onQuery: (String) -> Unit, onMode: (Boolean) -> Unit,
) {
    Row(Modifier.padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (searching) {
            OutlinedTextField(value = query, onValueChange = onQuery, singleLine = true,
                modifier = Modifier.weight(1f), label = { Text(stringResource(R.string.demo_search)) })
        } else {
            PixelMark()
            Text(stringResource(R.string.demo_summary, state.sessions.size, state.pendingCount),
                Modifier.weight(1f).padding(start = 8.dp).semantics { heading() },
                fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            TextButton(onClick = onChatFilter, modifier = Modifier.testTag("chat-filter").heightIn(min = 48.dp)) {
                Text(stringResource(if (chatOnly) R.string.chat_show_all else R.string.chat_filter))
            }
        }
        IconButton(onClick = onToggleSearch, modifier = Modifier.size(48.dp)) {
            Icon(if (searching) Icons.Default.Close else Icons.Default.Search,
                stringResource(if (searching) R.string.demo_close_search else R.string.demo_search))
        }
    }
    Row(Modifier.padding(horizontal = 12.dp).selectableGroup()) {
        for (byStatus in listOf(false, true)) {
            val active = aggregate == byStatus
            val colors = MaterialTheme.colorScheme
            Box(Modifier.weight(1f).heightIn(min = 48.dp)
                .selectable(active, role = Role.Tab, onClick = { onMode(byStatus) })
                .drawBehind {
                    if (active) drawRect(Accent, Offset(0f, size.height - 3.dp.toPx()), Size(size.width, 3.dp.toPx()))
                }.padding(6.dp), contentAlignment = Alignment.Center) {
                Text(stringResource(if (byStatus) R.string.demo_aggregate else R.string.demo_grouped),
                    color = if (active) colors.primary else colors.onSurfaceVariant,
                    fontSize = 14.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
    HorizontalDivider()
}

@Composable
private fun SessionList(
    demo: DemoRun, state: DemoState, aggregate: Boolean, query: String, scroll: LazyListState,
    collapsed: Set<String>, toggle: (String) -> Unit, open: (DemoSession) -> Unit,
) {
    val filter = query.trim()
    val matching = state.aggregate.filter {
        if (demo.chatOnly.value && !it.chatCapable) return@filter false
        listOf(it.title, it.path, it.identity(), it.command.orEmpty()).any { text -> text.contains(filter, true) }
    }
    val (pending, other) = matching.partition { it.status == DemoStatus.Pending }
    val computers = state.groups.flatten().filter { it in other }.groupBy { it.target.computer }
    LazyColumn(
        state = scroll, modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (matching.isEmpty()) item {
            Text(stringResource(R.string.demo_no_matches), Modifier.padding(vertical = 24.dp))
        }
        if (pending.isNotEmpty()) {
            item(key = "pending") {
                Text(stringResource(R.string.demo_attention), Modifier.padding(top = 12.dp).semantics { heading() },
                    color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            }
            items(pending, key = { it.target.toString() }) { session ->
                SessionRow(demo, session, state.selected?.target == session.target) { open(session) }
            }
        }
        if (aggregate && other.isNotEmpty()) {
            item(key = "remaining") {
                Text(stringResource(R.string.demo_remaining), Modifier.padding(top = 12.dp).semantics { heading() },
                    fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            }
            items(other, key = { it.target.toString() }) { session ->
                SessionRow(demo, session, state.selected?.target == session.target) { open(session) }
            }
        } else for ((id, rows) in computers) {
            val closed = id in collapsed && filter.isEmpty()
            item(key = id) {
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .clickable(enabled = filter.isEmpty(), role = Role.Button) { toggle(id) },
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("${rows.first().computer} · ${rows.size}", Modifier.weight(1f).semantics { heading() },
                        fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    if (filter.isEmpty()) Icon(
                        if (closed) Icons.AutoMirrored.Filled.KeyboardArrowRight else Icons.Default.KeyboardArrowDown,
                        contentDescription = null)
                }
            }
            if (!closed) items(rows, key = { it.target.toString() }) { session ->
                SessionRow(demo, session, state.selected?.target == session.target) { open(session) }
            }
        }
    }
}

@Composable
private fun SessionRow(demo: DemoRun, session: DemoSession, active: Boolean, open: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val pending = session.status == DemoStatus.Pending
    val risk = if (session.dangerous) stringResource(R.string.demo_risk) else null
    val chat = demo.snapshot(session.target)
    val hint = when {
        !session.chatCapable -> null
        pending -> stringResource(R.string.chat_pending)
        chat?.enabled != true -> stringResource(R.string.chat_readonly)
        chat.messages.lastOrNull()?.status == ChatStatus.Unknown -> stringResource(R.string.chat_unknown)
        chat.messages.lastOrNull()?.status == ChatStatus.Queued -> stringResource(R.string.chat_queued)
        chat.draft.isNotEmpty() -> stringResource(R.string.chat_draft)
        else -> stringResource(R.string.chat_available)
    }
    val spoken = listOfNotNull(session.status.label(), session.computer, session.environment, session.path,
        session.agent, session.title, risk, session.command, hint).joinToString(", ")
    Surface(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = open)
            .clearAndSetSemantics { contentDescription = spoken; selected = active },
        shape = PanelShape, border = BorderStroke(1.dp, if (active) colors.primary else colors.outlineVariant),
        color = if (active) colors.secondaryContainer else colors.surface,
    ) {
        Column(Modifier.drawBehind {
            if (pending) drawRect(Accent, size = Size(3.dp.toPx(), size.height))
        }.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    DemoStatusBadge(session.status)
                    Text(session.title, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                }
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, modifier = Modifier.size(18.dp))
            }
            Text(session.identity(), fontSize = 12.sp, color = colors.onSurfaceVariant)
            Text(session.path, fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = colors.onSurfaceVariant)
            if (hint != null) Text(hint, fontSize = 12.sp, color = colors.primary)
            if (pending && session.command != null) {
                Spacer(Modifier.height(4.dp))
                if (risk != null) Text(risk, fontSize = 12.sp, color = colors.error)
                Text(session.command, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
            }
        }
    }
}
