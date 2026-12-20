package dev.clawd.companion

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
import androidx.compose.ui.text.input.TextFieldValue
import kotlinx.coroutines.flow.collect
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private fun BrowserGroup.descendants(): List<BrowserGroup> =
    listOf(this) + children.flatMap { it.descendants() }

/** A provider supplies both the snapshot and the way to open the exact selected row. */
internal class SessionFeed(
    val sessions: List<SessionRow>,
    val emptyHint: Int = R.string.browser_unpaired,
    val canMark: (SessionRow) -> Boolean = { true },
    val coverage: SessionCoverage? = null,
    val globalAttentionCount: Int = 0,
    val onOpen: (SessionRow) -> Unit,
)

// Owned by the tab host only. Search text may contain private project names.
internal class BrowserFilter {
    var search by mutableStateOf(false)
    var searchValue by mutableStateOf(TextFieldValue())
    var query: String
        get() = searchValue.text
        set(value) { searchValue = TextFieldValue(value) }
    var attentionOnly by mutableStateOf(false)
    var favoritesOnly by mutableStateOf(false)
    var activityFilter by mutableStateOf(ActivityFilter.All)
    internal var browsing = BrowserViews()
}

internal class BrowserViews {
    var order: GroupOrder? = null
    var steps: Boolean? = null
    var query: String? = null
    var attentionOnly: Boolean? = null
    var favoritesOnly = false
    var activityFilter = ActivityFilter.All
    var sort: SessionSort? = null
    val modes = BrowseMode.entries.associateWith { BrowserView() }
}

internal class BrowserView {
    var showProjects by mutableStateOf(false)
    var path by mutableStateOf(emptyList<String>())
    var expanded by mutableStateOf<Set<List<String>>?>(null)
    var previousPaths = emptySet<List<String>>()
    var anchor: BrowserAnchor? = null
    var anchorDensity: SessionDensity? = null
    var anchorParents = emptyList<String>()
}

private class BrowserItem(val key: String, val parents: List<String>, val content: @Composable () -> Unit)

private class BrowserMount {
    var active = false
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SessionBrowser(
    feed: SessionFeed?,
    preferences: Preferences,
    filters: BrowserFilter = remember { BrowserFilter() },
    marks: SessionMarks? = null,
    detailOpen: Boolean = false,
    onDevices: () -> Unit,
) {
    val sessions = feed?.sessions.orEmpty()
    val mode = preferences.mode
    val density = preferences.sessionDensity
    val steps = preferences.steps
    val order = preferences.groupOrder
    val search = filters.search
    val query = filters.query
    val attentionOnly = filters.attentionOnly
    val activityFilter = filters.activityFilter
    val favoritesOnly = marks != null && filters.favoritesOnly
    val sort = marks?.sort
    val views = remember(filters, order, steps, query, attentionOnly, favoritesOnly, activityFilter, sort) {
        filters.browsing.takeIf {
            it.order == order && it.steps == steps && it.query == query && it.attentionOnly == attentionOnly &&
                it.favoritesOnly == favoritesOnly && it.activityFilter == activityFilter && it.sort == sort
        } ?: BrowserViews().apply {
            this.order = order
            this.steps = steps
            this.query = query
            this.attentionOnly = attentionOnly
            this.favoritesOnly = favoritesOnly
            this.activityFilter = activityFilter
            this.sort = sort
            modes.getValue(BrowseMode.Both).showProjects =
                filters.browsing.modes.getValue(BrowseMode.Both).showProjects
        }
    }
    SideEffect { filters.browsing = views }
    val view = views.modes.getValue(mode)
    val showProjects = view.showProjects
    var focusSearch by remember { mutableStateOf(false) }
    val matches = remember(sessions, query) {
        matchingSessions(sessions, query)
    }
    val candidates = marks?.ordered(matches, favoritesOnly) ?: matches
    val ordered = candidates.filter { activityFilter.matches(it.activity) }
    val flagged = ordered.filter { it.needsAttention }
    val rows = if (attentionOnly) flagged else ordered
    // A callback belongs to this mount, even if the same filters and rows return later.
    val mount = remember { BrowserMount() }
    DisposableEffect(mount) {
        mount.active = true
        onDispose { mount.active = false }
    }
    val latestFeed by rememberUpdatedState(feed)
    val latestRows by rememberUpdatedState(rows)
    val latestMarks by rememberUpdatedState(marks)
    fun changeMark(row: SessionRow, expected: SessionMarks, favorite: Boolean) {
        if (!mount.active || latestMarks !== expected) return
        val current = latestRows.singleOrNull { it.stableKey == row.stableKey }
        if (current == null || current != row || latestFeed?.canMark?.invoke(current) != true) return
        if (favorite) expected.toggleFavorite(current) else expected.togglePinned(current)
    }
    val onOpen: (SessionRow) -> Unit = { row ->
        if (mount.active) {
            val current = latestRows.singleOrNull { it.stableKey == row.stableKey }
            if (current == row) latestFeed?.onOpen?.invoke(current)
        }
    }
    val groups = remember(rows, order) { sessionGroups(rows, order = order) }
    val all = remember(groups) { groups.flatMap { it.descendants() }.associateBy { it.path } }
    val activeFilterCount = listOf(query.isNotBlank(), attentionOnly, favoritesOnly,
        activityFilter != ActivityFilter.All).count { it }
    val filtering = activeFilterCount > 0
    val initialExpanded = if (filtering) all.keys else {
        val first = rows.firstOrNull()
        all.values.filter { it.rows.firstOrNull() == first }.map { it.path }.toSet()
    }
    val expanded = view.expanded?.let {
        it.intersect(all.keys) + if (filtering) (all.keys - view.previousPaths) else emptySet()
    } ?: initialExpanded
    val path = validBrowserPath(view.path, all.keys)
    SideEffect {
        view.previousPaths = all.keys.toSet()
        if (rows.isNotEmpty() || view.expanded != null) view.expanded = expanded
        if (view.path != path) view.path = path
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
    fun navigate(to: List<String>) {
        view.anchor = null
        view.anchorParents = emptyList()
        view.path = to
    }
    fun closeSearch() {
        filters.query = ""
        filters.search = false
    }
    fun clearFilters() {
        if (!mount.active) return
        closeSearch()
        filters.attentionOnly = false
        filters.favoritesOnly = false
        filters.activityFilter = ActivityFilter.All
    }
    BackHandler(!detailOpen && (search || attentionOnly || (browsing && steps && current != null))) {
        if (browsing && steps && current != null) navigate(path.dropLast(1))
        else if (search) closeSearch() else filters.attentionOnly = false
    }
    val entries = mutableListOf<BrowserItem>()
    fun item(key: String, parents: List<String> = emptyList(), content: @Composable () -> Unit) {
        entries.add(BrowserItem(key, parents, content))
    }
    fun parentKeys(path: List<String>) =
        (path.size downTo 1).map { BrowserKeys.group(order, path.take(it)) }
    run {
        item(key = "header") {
            BrowserBanner(
                count = rows.size,
                filtering = filtering,
                partialEmpty = feed?.coverage?.let { it.connecting + it.offline > 0 } == true && sessions.isEmpty(),
                onDevices = onDevices,
            )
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
                    IconButton(onClick = { if (search) closeSearch() else { focusSearch = true; filters.search = true } }) {
                        Icon(if (search) Icons.Default.Close else Icons.Default.Search,
                            stringResource(if (search) R.string.browser_close else R.string.browser_search))
                    }
                }
            }
            if (feed != null && (attentionOnly || sessions.any { it.needsAttention })) {
                FilterChip(selected = attentionOnly, onClick = { filters.attentionOnly = !attentionOnly },
                    label = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(if (filtering) R.string.activity_filter_scope else R.string.browser_all) + " · ")
                            Text(stringResource(R.string.browser_attention_count, flagged.size))
                        }
                    })
                if (attentionOnly) AttentionNote()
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
                                ActivityLabel(target)
                            }
                        }
                    }
                }
            }
            if (search) {
                val focus = remember { FocusRequester() }
                OutlinedTextField(filters.searchValue, { filters.searchValue = it }, Modifier.fillMaxWidth().focusRequester(focus),
                    singleLine = true, shape = RoundedCornerShape(16.dp),
                    trailingIcon = {
                        if (query.isNotEmpty()) IconButton(onClick = { filters.query = "" }) {
                            Icon(Icons.Default.Clear, stringResource(R.string.clear_query))
                        }
                    },
                    placeholder = { Text(stringResource(R.string.browser_search)) })
                LaunchedEffect(focusSearch) {
                    if (focusSearch) {
                        focus.requestFocus()
                        focusSearch = false
                    }
                }
            }
        }
        item(key = "activityFilter") {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActivityFilterPicker(activityFilter, candidates, attentionOnly) {
                    if (mount.active) filters.activityFilter = it
                }
                if (filtering && rows.isNotEmpty()) {
                    TextButton(onClick = ::clearFilters, modifier = Modifier.testTag("clear-active-filters")) {
                        Text(stringResource(R.string.browser_clear))
                    }
                }
            }
        }
        if (marks != null) {
            item(key = "marks") {
                SessionMarkControls(marks, favoritesOnly) {
                    if (mount.active && latestMarks === marks) filters.favoritesOnly = it
                }
            }
        }
        // Keep the same entry above the results even before pairing or expanding Both.
        if (mode != BrowseMode.Recent) {
            item(key = "groupOrder") { GroupOrderPicker(preferences) }
        }
        feed?.coverage?.let { coverage ->
            // Bind the action to this uninterrupted presentation, independently of the stable list key.
            val presentation = remember { BrowserMount() }
            DisposableEffect(presentation) {
                presentation.active = true
                onDispose { presentation.active = false }
            }
            // If the hint disappears while anchored on it, keep a nearby filter in view.
            val fallback = if (mode != BrowseMode.Recent) "groupOrder" else if (marks != null) "marks" else "activityFilter"
            item(key = "coverage", parents = listOf(fallback)) {
                SessionCoverageHint(coverage) {
                    if (mount.active && presentation.active && latestFeed?.coverage != null) onDevices()
                }
            }
        }
        if (feed == null || rows.isEmpty()) {
            item(key = "empty") {
                Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface,
                    RoundedCornerShape(22.dp)).padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(when {
                        sessions.isEmpty() -> feed?.emptyHint ?: R.string.browser_unpaired
                        attentionOnly && activeFilterCount > 1 && (feed?.globalAttentionCount ?: 0) > 0 ->
                            R.string.activity_filter_attention_hidden
                        activeFilterCount > 1 -> R.string.activity_filter_empty
                        attentionOnly -> R.string.browser_no_attention
                        else -> R.string.browser_none
                    }),
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(12.dp))
                    if (sessions.isEmpty()) {
                        FilledTonalButton(onClick = onDevices) { Text(stringResource(R.string.browser_devices)) }
                    }
                    if (sessions.isNotEmpty() || filtering) {
                        TextButton(onClick = ::clearFilters) {
                            Text(stringResource(R.string.browser_clear))
                        }
                    }
                }
            }
        } else {
            if (mode != BrowseMode.Projects) {
                for (row in if (mode == BrowseMode.Both) rows.take(3) else rows) {
                    item(BrowserKeys.recent(row)) { SessionEntry(row, true, density, onOpen, marks, ::changeMark) }
                }
            }
            if (mode == BrowseMode.Both) {
                item(key = "projects") {
                    GroupHeader(stringResource(R.string.browser_projects), rows.size, showProjects) {
                        view.showProjects = !showProjects
                    }
                }
            }
            if (browsing) {
                if (scopeLabels.isNotEmpty()) {
                    item(key = "scope") {
                        Text(scopeLabels.joinToString(" → "), Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                            style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                        if (path.size > 1) {
                            TextButton(onClick = { navigate(emptyList()) }, modifier = Modifier.testTag("browse-root")) {
                                Text(stringResource(R.string.browse_root))
                            }
                        }
                    }
                }
                item(key = "controls") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (!steps) {
                            val full = expanded.containsAll(all.keys)
                            TextButton(onClick = { view.expanded = if (full) emptySet() else all.keys.toSet() },
                                modifier = Modifier.weight(1f, fill = false)) {
                                Text(stringResource(if (full) R.string.browser_collapse else R.string.browser_expand))
                            }
                        } else if (current != null) {
                            TextButton(onClick = { navigate(path.dropLast(1)) }, modifier = Modifier.weight(1f)) {
                                Text(stringResource(R.string.browser_up) + " · " + current.label)
                            }
                        }
                        Spacer(Modifier.weight(0.2f))
                        TextButton(onClick = {
                            preferences.chooseSteps(!steps)
                            navigate(emptyList())
                        }) {
                            Text(stringResource(if (steps) R.string.browser_tree else R.string.browser_steps))
                        }
                    }
                }
                fun leaf(row: SessionRow, parent: List<String>, depth: Int) {
                    item(BrowserKeys.leaf(order, parent, row), parentKeys(parent)) {
                        BrowserIndent(depth) { SessionEntry(row, false, density, onOpen, marks, ::changeMark) }
                    }
                }
                fun tree(group: BrowserGroup, depth: Int) {
                    val open = group.path in expanded
                    item(BrowserKeys.group(order, group.path), parentKeys(group.path.dropLast(1))) {
                        BrowserIndent(depth) {
                            GroupHeader(group.label, group.rows.size, if (steps) null else open,
                                shared = (steps || !open) && group.rows.any { it.hasSharedReply }) {
                                if (steps) navigate(group.path)
                                else view.expanded = if (open) expanded - setOf(group.path) else expanded + setOf(group.path)
                            }
                        }
                    }
                    if (!steps && open) {
                        if (group.children.isEmpty()) group.rows.forEach { leaf(it, group.path, depth + 1) }
                        else group.children.forEach { tree(it, depth + 1) }
                    }
                }
                if (steps && current != null && current.children.isEmpty()) {
                    current.rows.forEach { leaf(it, current.path, 0) }
                } else {
                    (if (steps && current != null) current.children else groups).forEach { tree(it, 0) }
                }
            }
        }
    }

    val keys = entries.map { it.key }
    fun restoredPosition(): BrowserPosition {
        val anchor = view.anchor?.takeIf { it.key in keys }
            ?.let { if (view.anchorDensity == density) it else it.copy(offset = 0) }
            ?: view.anchorParents.firstOrNull { it in keys }?.let { BrowserAnchor(it, 0) }
        return resolveBrowserAnchor(anchor, keys)
    }

    // The first measure must use the saved position. Effects can run after a frame
    // has already drawn, which would briefly show the top on tab return.
    val scroll = remember(view, path, density) {
        val initial = restoredPosition()
        LazyListState(initial.index, initial.offset)
    }
    LaunchedEffect(scroll, keys) {
        val target = restoredPosition()
        // Stable item keys let LazyColumn follow a retained row during an active gesture.
        // A programmatic scroll here would cancel the user's drag or fling.
        if (!scroll.isScrollInProgress &&
            (scroll.firstVisibleItemIndex != target.index || scroll.firstVisibleItemScrollOffset != target.offset)
        ) {
            scroll.scrollToItem(target.index, target.offset)
        }
        snapshotFlow {
            val index = scroll.firstVisibleItemIndex
            val visible = scroll.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
            (visible?.key as? String)?.let { BrowserAnchor(it, scroll.firstVisibleItemScrollOffset) }
        }.collect { visible ->
            val entry = entries.firstOrNull { it.key == visible?.key }
            if (visible != null && entry != null) {
                view.anchor = visible
                view.anchorDensity = density
                view.anchorParents = entry.parents
            }
        }
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize().imePadding().testTag("session-browser-list"),
        state = scroll,
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        items(entries, key = { it.key }) { it.content() }
    }
}

@Composable
private fun BrowserIndent(depth: Int, content: @Composable () -> Unit) {
    val rail = MaterialTheme.colorScheme.outlineVariant
    Column(Modifier.fillMaxWidth().drawBehind {
        if (depth > 0) {
            val x = (depth * 16 - 8).dp.toPx()
            val middle = size.height / 2
            drawLine(rail, Offset(x, -9.dp.toPx()), Offset(x, middle), 1.dp.toPx())
            drawLine(rail, Offset(x, middle), Offset((depth * 16).dp.toPx(), middle), 1.dp.toPx())
        }
    }.padding(start = (depth * 16).dp)) { content() }
}

@Composable
private fun BrowserBanner(count: Int, filtering: Boolean, partialEmpty: Boolean, onDevices: () -> Unit) {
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
                Text(stringResource(if (filtering) R.string.activity_filter_scope else R.string.browser_all),
                    color = colors.primary, style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.height(4.dp))
                val headline = when {
                    filtering || count > 0 -> stringResource(R.string.browser_count, count)
                    partialEmpty -> stringResource(R.string.session_coverage_empty)
                    else -> stringResource(R.string.browser_empty)
                }
                Text(headline,
                    fontSize = 20.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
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
private fun SessionEntry(
    row: SessionRow, recent: Boolean, density: SessionDensity, onOpen: (SessionRow) -> Unit,
    marks: SessionMarks?, onMark: (SessionRow, SessionMarks, Boolean) -> Unit,
) {
    key(row.stableKey, row.chatEpoch, row.chat, row.hasSharedReply) {
        val colors = MaterialTheme.colorScheme
        Column(Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(15.dp))
            .background(if (recent) colors.surface else colors.primary.copy(alpha = .10f))) {
            SessionEntryContent(row, recent, density, onOpen)
            if (marks != null) {
                HorizontalDivider(Modifier.padding(horizontal = 14.dp))
                Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                    SessionMarkActions(
                        favorite = marks.favorite(row),
                        pinned = marks.pinned(row),
                        onFavorite = { onMark(row, marks, true) },
                        onPin = { onMark(row, marks, false) },
                    )
                }
            }
        }
    }
}

@Composable
private fun SessionEntryContent(row: SessionRow, recent: Boolean, density: SessionDensity, onOpen: (SessionRow) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth()
        .testTag(if (recent) "recent-session-row" else "grouped-session-row")
        .clickable { onOpen(row) }.heightIn(min = 48.dp)
        .padding(horizontal = 14.dp, vertical = if (density == SessionDensity.Compact) 6.dp else 14.dp)) {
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
            val time = localTimestamp(row.updatedAtMillis).text
            Text(time,
                style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
internal fun ActivityLabel(row: SessionRow) {
    val label = activityLabelId(row.activity) ?: return
    Text(stringResource(label), style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold, color = if (row.needsAttention) MaterialTheme.colorScheme.error
            else MaterialTheme.colorScheme.primary)
}

internal fun activityLabelId(activity: String?): Int? =
    when (activity) {
        "attention" -> R.string.browser_event_attention
        "interrupted" -> R.string.browser_event_interrupted
        "running" -> R.string.browser_event_running
        "done" -> R.string.browser_event_done
        "idle" -> R.string.browser_event_idle
        else -> null
    }


@Composable
internal fun AttentionNote() {
    Text(stringResource(R.string.browser_event_note), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}
