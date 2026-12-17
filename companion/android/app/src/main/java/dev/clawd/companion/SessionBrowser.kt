package dev.clawd.companion

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.DateFormat
import java.util.Date

private fun BrowserGroup.descendants(): List<BrowserGroup> =
    listOf(this) + children.flatMap { it.descendants() }

/** A provider supplies both the snapshot and the way to open the exact selected row. */
internal class SessionFeed(
    val sessions: List<SessionRow>,
    val emptyHint: Int = R.string.browser_unpaired,
    val onOpen: (SessionRow) -> Unit,
)

// Owned by the tab host only. Search text may contain private project names.
internal class BrowserFilter {
    var search by mutableStateOf(false)
    var query by mutableStateOf("")
}

@Composable
internal fun SessionBrowser(
    feed: SessionFeed?,
    preferences: Preferences,
    filters: BrowserFilter = remember { BrowserFilter() },
    onDevices: () -> Unit,
) {
    val sessions = feed?.sessions.orEmpty()
    val mode = preferences.mode
    val steps = preferences.steps
    val order = preferences.groupOrder
    var showProjects by rememberSaveable { mutableStateOf(false) }
    val search = filters.search
    val query = filters.query
    var attentionOnly by rememberSaveable { mutableStateOf(false) }
    val matches = remember(sessions, query) { matchingSessions(sessions, query) }
    val flagged = remember(matches) { matches.filter { it.needsAttention } }
    val rows = if (attentionOnly) flagged else matches
    // An old pointer callback must not open a removed row or a replacement grant.
    val latestFeed by rememberUpdatedState(feed)
    val latestRows by rememberUpdatedState(rows)
    val onOpen: (SessionRow) -> Unit = { row ->
        val current = latestRows.singleOrNull { it.stableKey == row.stableKey }
        if (current != null && current == row) latestFeed?.onOpen?.invoke(current)
    }
    val groups = remember(rows, order) { sessionGroups(rows, order = order) }
    val all = remember(groups) { groups.flatMap { it.descendants() }.associateBy { it.path } }
    var expanded by remember(order, query, attentionOnly, rows.isEmpty()) {
        val first = rows.firstOrNull()
        mutableStateOf(if (query.isNotBlank() || attentionOnly) all.keys.toSet()
            else all.values.filter { it.rows.firstOrNull() == first }.map { it.path }.toSet())
    }
    var path by remember(order, query, attentionOnly) { mutableStateOf(emptyList<String>()) }
    // Preserve explicit collapses but open newly matching paths during a live filter.
    var previousPaths by remember(order, query, attentionOnly) { mutableStateOf(all.keys.toSet()) }
    LaunchedEffect(order, all.keys, query, attentionOnly) {
        val added = all.keys - previousPaths
        expanded = expanded.intersect(all.keys) +
            if (query.isNotBlank() || attentionOnly) added else emptySet()
        previousPaths = all.keys.toSet()
        if (path.isNotEmpty() && path !in all) path = emptyList()
    }
    val current = all[path]
    val browsing = mode == BrowseMode.Projects || (mode == BrowseMode.Both && showProjects)
    // Global attention is independent of the last selection. Inside a drill-down,
    // show the actual path instead of a shortcut to another machine.
    val scopeLabels = if (browsing && steps && current != null) {
        path.indices.map { all.getValue(path.take(it + 1)).label }
    } else emptyList()
    val shortcut = flagged.firstOrNull()?.takeIf { scopeLabels.isEmpty() }
    val latestShortcut by rememberUpdatedState(shortcut)
    val scroll = rememberLazyListState()
    LaunchedEffect(mode, order, query, steps, path, attentionOnly) { scroll.scrollToItem(0) }
    fun closeSearch() {
        filters.query = ""
        filters.search = false
    }
    BackHandler(search || attentionOnly || (browsing && steps && current != null)) {
        if (browsing && steps && current != null) path = path.dropLast(1)
        else if (search) closeSearch() else attentionOnly = false
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize().imePadding().testTag("session-browser-list"),
        state = scroll,
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        item {
            BrowserBanner(sessions.size, onDevices)
            Row(verticalAlignment = Alignment.CenterVertically) {
                BrowseMode.entries.forEach { option ->
                    val selected = mode == option
                    Column(
                        Modifier.selectable(selected, role = Role.Tab) {
                            preferences.chooseMode(option)
                        }.weight(1f, fill = false).widthIn(min = 60.dp).heightIn(min = 56.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(stringResource(option.label), fontSize = 15.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) MaterialTheme.colorScheme.onSurface
                                else MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(6.dp))
                        Box(Modifier.size(20.dp, 4.dp).background(
                            if (selected) MaterialTheme.colorScheme.primary else androidx.compose.ui.graphics.Color.Transparent,
                            RoundedCornerShape(4.dp)))
                    }
                }
                Spacer(Modifier.weight(1f))
                if (sessions.isNotEmpty() || search) {
                    IconButton(onClick = { if (search) closeSearch() else filters.search = true }) {
                        Icon(if (search) Icons.Default.Close else Icons.Default.Search,
                            stringResource(if (search) R.string.browser_close else R.string.browser_search))
                    }
                }
            }
            if (feed != null && (attentionOnly || sessions.any { it.needsAttention })) {
                FilterChip(selected = attentionOnly, onClick = { attentionOnly = !attentionOnly },
                    label = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.browser_all) + " · ")
                            Text(stringResource(R.string.browser_attention_count, flagged.size))
                        }
                    })
                shortcut?.let { target ->
                    key(target.stableKey, target.chatEpoch, target.chat, target.hasSharedReply) {
                        TextButton(
                            onClick = { if (latestShortcut == target) onOpen(target) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.textButtonColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant
                            ),
                        ) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(stringResource(R.string.browser_jump, target.title),
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                                SessionSource(target)
                            }
                        }
                    }
                }
            }
            if (search) {
                val focus = remember { FocusRequester() }
                OutlinedTextField(query, { filters.query = it }, Modifier.fillMaxWidth().focusRequester(focus),
                    singleLine = true, shape = RoundedCornerShape(16.dp),
                    placeholder = { Text(stringResource(R.string.browser_search)) })
                LaunchedEffect(Unit) { focus.requestFocus() }
            }
        }
        // Keep the same entry above the results even before pairing or expanding Both.
        if (mode != BrowseMode.Recent) {
            item(key = "groupOrder") { GroupOrderPicker(preferences) }
        }
        if (feed == null || rows.isEmpty()) {
            item {
                Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface,
                    RoundedCornerShape(22.dp)).padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(when {
                        sessions.isEmpty() -> feed?.emptyHint ?: R.string.browser_unpaired
                        attentionOnly && query.isBlank() -> R.string.browser_no_attention
                        else -> R.string.browser_none
                    }),
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(12.dp))
                    if (sessions.isEmpty()) {
                        FilledTonalButton(onClick = onDevices) { Text(stringResource(R.string.browser_devices)) }
                    } else {
                        TextButton(onClick = { closeSearch(); attentionOnly = false }) {
                            Text(stringResource(R.string.browser_clear))
                        }
                    }
                }
            }
        } else {
            if (mode != BrowseMode.Projects) {
                items(if (mode == BrowseMode.Both) rows.take(3) else rows, key = { "recent:" + it.stableKey }) { row ->
                    SessionEntry(row, true, onOpen)
                }
            }
            if (mode == BrowseMode.Both) {
                item {
                    GroupHeader(stringResource(R.string.browser_projects), rows.size, showProjects) {
                        showProjects = !showProjects
                    }
                }
            }
            if (browsing) {
                if (scopeLabels.isNotEmpty()) {
                    item(key = "scope") {
                        Text(scopeLabels.joinToString(" → "), Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                            style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                    }
                }
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (!steps) {
                            val full = expanded.containsAll(all.keys)
                            TextButton(onClick = { expanded = if (full) emptySet() else all.keys.toSet() },
                                modifier = Modifier.weight(1f, fill = false)) {
                                Text(stringResource(if (full) R.string.browser_collapse else R.string.browser_expand))
                            }
                        } else if (current != null) {
                            TextButton(onClick = { path = path.dropLast(1) }, modifier = Modifier.weight(1f)) {
                                Text(stringResource(R.string.browser_up) + " · " + current.label)
                            }
                        }
                        Spacer(Modifier.weight(0.2f))
                        TextButton(onClick = {
                            preferences.chooseSteps(!steps)
                            path = emptyList()
                        }) {
                            Text(stringResource(if (steps) R.string.browser_tree else R.string.browser_steps))
                        }
                    }
                }
                if (steps && current != null && current.children.isEmpty()) {
                    items(current.rows, key = { "step:" + order.name + ":" + it.stableKey }) { SessionEntry(it, false, onOpen) }
                } else {
                    items(if (steps && current != null) current.children else groups,
                        key = { ArrayList(listOf(order.name) + it.path) }) { group ->
                        Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface,
                            RoundedCornerShape(22.dp)).padding(12.dp)) {
                            TreeBranch(group, steps, expanded, { key ->
                                if (steps) path = key
                                else expanded = if (key in expanded) expanded.minusElement(key)
                                    else expanded.plusElement(key)
                            }, onOpen)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BrowserBanner(count: Int, onDevices: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(
        Brush.horizontalGradient(listOf(colors.primary.copy(alpha = .10f), colors.primary.copy(alpha = .19f))))
        .clickable(onClick = onDevices)) {
        Canvas(Modifier.align(Alignment.CenterEnd).size(128.dp, 104.dp)) {
            val tint = colors.primary.copy(alpha = .11f)
            drawCircle(tint, size.width * .57f, Offset(size.width * .7f, size.height * .79f))
            drawCircle(tint, size.width * .46f, style = Stroke(1.dp.toPx()))
        }
        Row(Modifier.padding(horizontal = 20.dp, vertical = 18.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.browser_all), color = colors.primary,
                    style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.height(4.dp))
                Text(if (count == 0) stringResource(R.string.browser_empty)
                    else stringResource(R.string.browser_count, count),
                    fontSize = 20.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun TreeBranch(
    group: BrowserGroup, steps: Boolean, expanded: Set<List<String>>,
    toggle: (List<String>) -> Unit, onOpen: (SessionRow) -> Unit,
) {
    val open = group.path in expanded
    GroupHeader(group.label, group.rows.size, if (steps) null else open,
        shared = (steps || !open) && group.rows.any { it.hasSharedReply }) { toggle(group.path) }
    if (open && !steps) {
        if (group.children.isEmpty()) {
            group.rows.forEachIndexed { index, row ->
                key(row.stableKey) {
                    Connector(index == group.rows.lastIndex, leaf = true) {
                        SessionEntry(row, false, onOpen)
                    }
                }
            }
        } else {
            group.children.forEachIndexed { index, child ->
                key(child.path) {
                    Connector(index == group.children.lastIndex, leaf = false) {
                        TreeBranch(child, false, expanded, toggle, onOpen)
                    }
                }
            }
        }
    }
}

// Keep the rail outside the clickable surface. The final elbow ends at the row, even when expanded.
@Composable
private fun Connector(last: Boolean, leaf: Boolean, content: @Composable () -> Unit) {
    val line = MaterialTheme.colorScheme.outlineVariant
    Column(Modifier.drawBehind {
        val x = 8.dp.toPx()
        val y = if (leaf) size.height / 2 else 24.dp.toPx()
        drawLine(line, Offset(x, 0f), Offset(x, if (last) y else size.height), 1.dp.toPx())
        drawLine(line, Offset(x, y), Offset(19.dp.toPx(), y), 1.dp.toPx())
    }.padding(start = 19.dp)) { content() }
}

@Composable
private fun GroupHeader(label: String, count: Int, open: Boolean?, shared: Boolean = false, onClick: () -> Unit) {
    val state = stringResource(if (open == true) R.string.browser_opened else R.string.browser_closed)
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp))
        .clickable(onClick = onClick).semantics { if (open != null) stateDescription = state }
        .padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, fontWeight = FontWeight.SemiBold)
            if (shared) Text(stringResource(R.string.reply_available), color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
        }
        Text(count.toString(), Modifier.padding(start = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelMedium)
        Spacer(Modifier.width(8.dp))
        Icon(if (open == true) Icons.Default.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
            null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SessionSource(row: SessionRow) {
    Text(listOf(row.device, row.agent, row.project).joinToString(" · "),
        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun SessionEntry(row: SessionRow, recent: Boolean, onOpen: (SessionRow) -> Unit) {
    key(row.stableKey, row.chatEpoch, row.chat, row.hasSharedReply) {
        SessionEntryContent(row, recent, onOpen)
    }
}

@Composable
private fun SessionEntryContent(row: SessionRow, recent: Boolean, onOpen: (SessionRow) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(15.dp))
        .testTag(if (recent) "recent-session-row" else "grouped-session-row")
        .background(if (recent) colors.surface else colors.primary.copy(alpha = .10f))
        .clickable { onOpen(row) }.heightIn(min = 48.dp).padding(14.dp)) {
        Text(row.title, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        SessionSource(row)

        Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            if (row.chat != null) {
                Text(stringResource(if (row.chat == "write") R.string.live_chat_write else R.string.live_chat_read),
                    style = MaterialTheme.typography.labelMedium, color = colors.primary)
            }
            if (row.hasSharedReply) {
                Text(stringResource(R.string.reply_shared),
                    Modifier.background(colors.secondaryContainer, RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    color = colors.onSecondaryContainer, style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold)
            }
            ActivityLabel(row)
            val time = remember(row.updatedAtMillis) {
                DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(row.updatedAtMillis))
            }
            Text(time,
                style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
internal fun ActivityLabel(row: SessionRow) {
    val label = when (row.activity) {
        "attention" -> R.string.browser_event_attention
        "interrupted" -> R.string.browser_event_interrupted
        "running" -> R.string.browser_event_running
        "done" -> R.string.browser_event_done
        "idle" -> R.string.browser_event_idle
        else -> return
    }
    Text(stringResource(label), style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold, color = if (row.needsAttention) MaterialTheme.colorScheme.error
            else MaterialTheme.colorScheme.primary)
}
