package dev.clawd.companion

import android.view.ViewTreeObserver

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy

private enum class Tab(val label: Int) {
    Sessions(R.string.nav_sessions), Devices(R.string.devices), Me(R.string.nav_me)
}

// Keep the original grant in memory until dismissal. A snapshot can go straight
// from A to B without a visible offline or revoked interval.
internal class SessionSelection {
    internal sealed interface Detail {
        class Grant(val row: SessionRow) : Detail {
            var lastSuccess by mutableStateOf<Long?>(null)
        }
        class Offline(val deviceId: String, val sync: ChatSync) : Detail
    }

    var detail by mutableStateOf<Detail?>(null)
        private set

    private fun resolve(row: SessionRow, sessions: List<SessionRow>) =
        sessions.singleOrNull { it.deviceId == row.deviceId && it.id == row.id }
            ?.takeIf { it.chat == row.chat && it.chatEpoch == row.chatEpoch && it.agent == row.agent &&
                it.project == row.project && it.device == row.device }

    fun open(row: SessionRow, devices: List<LanDevice>) {
        detail = resolve(row, visibleSessions(devices))?.let { Detail.Grant(it) }
    }

    fun close() { detail = null }

    fun close(expected: Detail) { if (detail === expected) close() }

    fun reportSync(expected: Detail.Grant, lastSuccess: Long?) {
        if (detail === expected) expected.lastSuccess = lastSuccess
    }

    fun resolve(sessions: List<SessionRow>) = (detail as? Detail.Grant)?.let { resolve(it.row, sessions) }

    private fun isTransportOffline(deviceId: String, devices: List<LanDevice>) =
        devices.singleOrNull { it.id == deviceId }?.let {
            it.status == LanStatus.Offline && it.transportLost
        } == true

    @Composable
    fun current(sessions: List<SessionRow>, devices: List<LanDevice> = emptyList()): SessionRow? {
        val original = detail ?: return null
        val selected = resolve(sessions)
        if (selected == null) {
            val offline = offline(devices)
            SideEffect { if (detail === original) detail = offline }
        }
        return selected
    }

    fun offline(devices: List<LanDevice>): Detail.Offline? = when (val original = detail) {
        is Detail.Grant -> if (original.row.chat != null && isTransportOffline(original.row.deviceId, devices)) {
            Detail.Offline(original.row.deviceId, ChatSync(original.lastSuccess, offline = true))
        } else null
        is Detail.Offline -> original.takeIf { isTransportOffline(it.deviceId, devices) }
        null -> null
    }
}

private val LocalNoticeModalBoundary = staticCompositionLocalOf<(Any, Boolean) -> Unit> { { _, _ -> } }

@Composable
internal fun SuppressForegroundNotices() {
    val boundary = LocalNoticeModalBoundary.current
    DisposableEffect(boundary) {
        val modal = Any()
        boundary(modal, true)
        onDispose { boundary(modal, false) }
    }
}

@Composable
internal fun BranchApp(prefs: Preferences, lan: LanController, decisionEntry: Any? = null, consume: (Any) -> Unit = {}) {
    var tab by rememberSaveable { mutableStateOf(Tab.Sessions) }
    val filters = remember { BrowserFilter() }
    val pages = rememberSaveableStateHolder()
    val activitySaveState = LocalSaveableStateRegistry.current
    val pairingLoad = lan.pairingLoad
    val devices = lan.devices
    val attentionCount = remember(devices) { navigationAttentionCount(devices) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var resumed by remember(lan, lifecycle) { mutableStateOf(false) }
    var protectedDetail by remember(lan) { mutableStateOf(false) }
    val hostView = LocalView.current
    var windowFocused by remember(hostView) { mutableStateOf(false) }
    val noticeModals = remember(lan) { mutableStateListOf<Any>() }
    fun canInteract() = resumed && windowFocused && !protectedDetail && noticeModals.isEmpty() &&
        lifecycle.currentState == Lifecycle.State.RESUMED
    fun updateNotices() = lan.setForegroundNotices(prefs.foregroundNotices && canInteract())
    val updateCurrentNotices by rememberUpdatedState(::updateNotices)
    val boundary: (Any, Boolean) -> Unit = remember(lan) {
        { modal, visible ->
            if (visible) noticeModals.add(modal) else noticeModals.remove(modal)
            updateCurrentNotices()
        }
    }
    DisposableEffect(hostView) {
        val tree = hostView.viewTreeObserver
        val listener = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
            windowFocused = focused
            updateCurrentNotices()
        }
        tree.addOnWindowFocusChangeListener(listener)
        listener.onWindowFocusChanged(hostView.hasWindowFocus())
        onDispose {
            val currentTree = if (tree.isAlive) tree else hostView.viewTreeObserver
            currentTree.removeOnWindowFocusChangeListener(listener)
            windowFocused = false
        }
    }
    DisposableEffect(lan, lifecycle, prefs) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> resumed = true
                Lifecycle.Event.ON_PAUSE -> resumed = false
                else -> return@LifecycleEventObserver
            }
            updateNotices()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            resumed = false
            lan.setForegroundNotices(false)
        }
    }
    fun selectTab(next: Tab) {
        if (tab == Tab.Devices && next != Tab.Devices && lan.error?.let(::canRetryPairingCode) == true) {
            lan.clearError()
        }
        tab = next
    }
    LaunchedEffect(decisionEntry, resumed) {
        if (decisionEntry != null && resumed) {
            consume(decisionEntry)
            // Never wait for a protected window to close and then navigate underneath it.
            if (!protectedDetail && noticeModals.isEmpty() && !lan.busy && lan.pending == null && lan.error == null &&
                lifecycle.currentState == Lifecycle.State.RESUMED
            ) selectTab(Tab.Devices)
        }
    }
    BackHandler(tab != Tab.Sessions) { selectTab(Tab.Sessions) }
    CompositionLocalProvider(LocalNoticeModalBoundary provides boundary) {
        Surface(color = MaterialTheme.colorScheme.background) {
            Column(
                Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.TopCenter) {
                    if (tab == Tab.Sessions) {
                        if (pairingLoad == PairingLoad.Ready) {
                            SessionWorkspace(prefs, { lan.devices }, lan.chat, filters, lan.marks,
                                active = { tab == Tab.Sessions && lan.pairingLoad == PairingLoad.Ready },
                                globalAttentionCount = attentionCount,
                                onProtectedChange = { protected ->
                                    if (protectedDetail != protected) {
                                        protectedDetail = protected
                                        updateNotices()
                                    }
                                },
                                onDevices = { selectTab(Tab.Devices) })
                        } else {
                            Column(Modifier.widthIn(max = 760.dp).fillMaxSize()) {
                                PageTitle("Clawd")
                                Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
                                    .padding(18.dp)) {
                                    PairingLoadCard(pairingLoad, lan::retryPairingLoad)
                                }
                            }
                        }
                    } else {
                        Column(Modifier.widthIn(max = 760.dp).fillMaxSize()) {
                            PageTitle(stringResource(tab.label))
                            pages.SaveableStateProvider(tab.name) {
                                if (tab == Tab.Devices) {
                                    DevicesPage(lan, pairingSaveState = activitySaveState, active = { tab == Tab.Devices }) {
                                        Glyph(Tab.Devices, MaterialTheme.colorScheme.primary, Modifier.size(38.dp))
                                    }
                                } else {
                                    PreferencesPage(
                                        prefs,
                                        diagnosticsSnapshot = { lan.pairingLoad to lan.devices },
                                        onDevices = { if (tab == Tab.Me) selectTab(Tab.Devices) },
                                        petSources = lan::petSources,
                                        choosePetSource = { token -> if (tab == Tab.Me) lan.choosePetSource(token) },
                                        onForegroundNoticeChange = { enabled ->
                                            if (tab == Tab.Me && canInteract() && prefs.foregroundNotices != enabled) {
                                                prefs.chooseForegroundNotices(enabled)
                                                updateNotices()
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
                val notice = lan.foregroundNotice
                if (notice != null && prefs.foregroundNotices && canInteract()) {
                    key(notice) {
                        Box(Modifier.widthIn(max = 760.dp).fillMaxWidth().padding(horizontal = 18.dp)) {
                            ForegroundNoticeCard(
                                onOpen = {
                                    if (canInteract() && lan.takeForegroundNotice(notice)) {
                                        filters.attentionOnly = true
                                        selectTab(Tab.Sessions)
                                    }
                                },
                                onDismiss = { if (canInteract()) lan.takeForegroundNotice(notice) },
                            )
                        }
                    }
                }
                BranchBar(tab, attentionCount, ::selectTab)
            }
        }
    }
}

@Composable
private fun PageTitle(title: String) {
    Text(title, modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp).semantics { heading() },
        fontSize = 27.sp, lineHeight = 35.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.6).sp)
}

@Composable
internal fun SessionWorkspace(
    prefs: Preferences,
    devices: () -> List<LanDevice>,
    chat: LanChat,
    filters: BrowserFilter = remember { BrowserFilter() },
    marks: SessionMarks? = null,
    active: () -> Boolean = { true },
    onProtectedChange: (Boolean) -> Unit = {},
    globalAttentionCount: Int? = null,
    onDevices: () -> Unit = {},
) {
    // Host insets have already been consumed. A breakpoint change discards the
    // selection and all old click handlers, but keeps the host's browser state.
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val wide = useSessionPanes(maxWidth.value.toInt())
        val selection = remember(wide) { SessionSelection() }
        val reportProtected by rememberUpdatedState(onProtectedChange)
        DisposableEffect(selection) {
            onDispose { reportProtected(false) }
        }
        val lifecycle = (LocalActivityResultRegistryOwner.current as LifecycleOwner).lifecycle
        var generation by remember { mutableIntStateOf(0) }
        DisposableEffect(lifecycle, selection) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_PAUSE) {
                    selection.close()
                    generation++
                }
            }
            lifecycle.addObserver(observer)
            onDispose { lifecycle.removeObserver(observer) }
        }
        val snapshot = devices()
        val sessions = visibleSessions(snapshot)
        val coverageClock = produceState(System.currentTimeMillis(), lifecycle, snapshot) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                if (snapshot.none { it.status == LanStatus.Online && it.allowed && it.summaryReadAtMillis != null }) {
                    return@repeatOnLifecycle
                }
                while (true) {
                    value = System.currentTimeMillis()
                    delay(5_000L)
                }
            }
        }.value
        val coverage = remember(snapshot, coverageClock) { sessionCoverage(snapshot, System.currentTimeMillis()) }
        val attentionCount = globalAttentionCount ?: remember(snapshot) { navigationAttentionCount(snapshot) }
        val opened = selection.detail
        SideEffect { reportProtected(opened != null) }
        val selected = selection.current(sessions, snapshot)
        val offline = selection.offline(snapshot)
        fun closeDetail() { if (opened != null) selection.close(opened) }
        val mounted = generation
        fun interactive() = mounted == generation && active() && lifecycle.currentState == Lifecycle.State.RESUMED
        val browser: @Composable () -> Unit = {
            key(mounted) {
                SessionBrowser(
                    feed = SessionFeed(sessions, emptySessionHint(snapshot),
                        canMark = { interactive() && it in visibleSessions(devices()) },
                        coverage = coverage,
                        globalAttentionCount = attentionCount,
                    ) {
                        if (interactive()) {
                            selection.open(it, devices())
                            if (selection.detail != null) reportProtected(true)
                        }
                    },
                    preferences = prefs, filters = filters, marks = marks,
                    detailOpen = selected != null || offline != null,
                    onDevices = { if (interactive()) onDevices() }
                )
            }
        }
        val detail: (@Composable () -> Unit)? = when {
            selected != null && opened is SessionSelection.Detail.Grant -> ({
                SecureSessionPane(onClose = ::closeDetail) {
                    SessionDetail(selected, opened, selection, snapshot, chat, embedded = true, close = ::closeDetail)
                }
            })
            offline != null -> ({ SessionOfflinePlaceholder(offline.sync, ::closeDetail) })
            else -> null
        }
        Column((if (wide) Modifier else Modifier.widthIn(max = 760.dp)).fillMaxSize()) {
            PageTitle("Clawd")
            Box(Modifier.fillMaxWidth().weight(1f)) {
                if (wide) {
                    SessionPanes(browser, detail)
                } else {
                    browser()
                    if (selected != null && opened is SessionSelection.Detail.Grant) {
                        SessionDetail(selected, opened, selection, snapshot, chat, embedded = false, close = ::closeDetail)
                    } else if (offline != null) {
                        Dialog(onDismissRequest = ::closeDetail,
                            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)) {
                            Surface(shape = RoundedCornerShape(22.dp)) {
                                SessionOfflinePlaceholder(offline.sync, ::closeDetail)
                            }
                        }
                    }
                }
            }
        }
        BackHandler(wide && (selected != null || offline != null), onBack = ::closeDetail)
    }
}

@Composable
private fun SessionDetail(
    row: SessionRow,
    grant: SessionSelection.Detail.Grant,
    selection: SessionSelection,
    devices: List<LanDevice>,
    chat: LanChat,
    embedded: Boolean,
    close: () -> Unit,
) {
    key(grant) {
        if (row.chat != null) {
            ChatDialog(row, chat, embedded, onSyncChanged = { selection.reportSync(grant, it) }, close = close)
        } else SessionInfo(row, sharedReplyFor(row, devices), embedded, close)
    }
}

@Composable
private fun SessionOfflinePlaceholder(sync: ChatSync, close: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(20.dp).testTag("session-offline-placeholder"),
        horizontalAlignment = Alignment.CenterHorizontally) {
        ChatSyncLabel(sync, detached = true)
        TextButton(onClick = close) { Text(stringResource(android.R.string.ok)) }
    }
}

@Composable
private fun BranchBar(tab: Tab, attentionCount: Int, select: (Tab) -> Unit) {
    Row(
        Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
            .widthIn(max = 322.dp).fillMaxWidth().clip(RoundedCornerShape(36.dp))
            .background(Color(0xFF202033)).padding(6.dp).selectableGroup()
    ) {
        Tab.entries.forEach { item ->
            val selected = tab == item
            val count = if (item == Tab.Sessions) attentionCount else 0
            val attentionSemantics = if (count > 0) {
                val description = stringResource(R.string.navigation_attention_state, count)
                Modifier.semantics { stateDescription = description }
            } else Modifier
            val ink = if (selected) Color.White else Color(0xFFC5C5D7)
            Column(
                Modifier.weight(1f).heightIn(min = 54.dp).clip(RoundedCornerShape(28.dp))
                    .background(if (selected) Color(0xFF41415E) else Color.Transparent)
                    .testTag("tab-${item.name}")
                    .then(attentionSemantics)
                    .selectable(selected = selected, role = Role.Tab) { select(item) }.padding(vertical = 5.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center
            ) {
                if (item == Tab.Sessions) NavigationAttentionBadge(count) { Glyph(item, ink) }
                else Glyph(item, ink)
                NavigationLabel(stringResource(item.label), selected, ink)
            }
        }
    }
}

@Composable
private fun NavigationLabel(label: String, selected: Boolean, color: Color) {
    val weight = if (selected) FontWeight.Bold else FontWeight.Medium
    val style = LocalTextStyle.current.copy(fontWeight = weight, lineHeight = 18.sp)
    val measurer = rememberTextMeasurer()
    val roundingMargin = with(LocalDensity.current) { 2.dp.roundToPx() }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 2.dp), contentAlignment = Alignment.Center) {
        // Leave room for pixel rounding between the probe and the final text layout.
        val probeWidth = (constraints.maxWidth - roundingMargin).coerceAtLeast(0)
        val fontSize = (48 downTo 24).firstOrNull { quarterSp ->
            !measurer.measure(
                AnnotatedString(label),
                style = style.copy(fontSize = (quarterSp / 4f).sp),
                softWrap = false,
                maxLines = 1,
                constraints = Constraints(maxWidth = probeWidth),
            ).hasVisualOverflow
        }?.let { (it / 4f).sp } ?: 6.sp
        Text(label, style = style.copy(fontSize = fontSize), color = color, softWrap = false, maxLines = 1)
    }
}

@Composable
private fun Glyph(item: Tab, color: Color, modifier: Modifier = Modifier.size(23.dp)) {
    Canvas(modifier) {
        val u = size.minDimension / 24
        val stroke = Stroke(1.7f * u)
        fun point(x: Int, y: Int) = Offset(x * u, y * u)
        fun rect(x: Int, y: Int, w: Int, h: Int) = drawRoundRect(color, point(x,y),
            Size(w*u,h*u), CornerRadius(2*u), style = stroke)
        fun line(x: Int, y: Int, a: Int, b: Int) = drawLine(color, point(x,y),point(a,b),stroke.width)
        when (item) {
            Tab.Sessions -> {
                rect(2,3,16,12); line(6,8,14,8); line(6,11,11,11)
                line(6,15,3,19); line(3,19,3,14)
                line(21,8,21,21); line(21,21,17,18); line(17,18,10,18)
            }
            Tab.Devices -> {
                rect(2,4,17,12); line(8,16,8,20); line(4,20,12,20)

                rect(14,9,8,12); line(17,18,19,18)
            }
            Tab.Me -> {
                drawCircle(color, 9.8f*u, point(12,12),style=stroke)
                drawCircle(color, 3.1f*u, point(12,9),style=stroke)
                drawArc(color, 192f, 156f, false, point(6,14),Size(12*u,12*u),style=stroke)
            }
        }
    }
}
