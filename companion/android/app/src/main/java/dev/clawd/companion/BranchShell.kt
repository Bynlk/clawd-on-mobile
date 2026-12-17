package dev.clawd.companion

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private enum class Tab(val label: Int) {
    Sessions(R.string.nav_sessions), Devices(R.string.devices), Me(R.string.nav_me)
}

// Keep the original grant in memory until dismissal. A snapshot can go straight
// from A to B without a visible offline or revoked interval.
internal class SessionSelection {
    private var clicked by mutableStateOf<SessionRow?>(null)

    private fun resolve(row: SessionRow, sessions: List<SessionRow>) =
        sessions.singleOrNull { it.deviceId == row.deviceId && it.id == row.id }
            ?.takeIf { it.chat == row.chat && it.chatEpoch == row.chatEpoch && it.agent == row.agent &&
                it.project == row.project && it.device == row.device }

    fun open(row: SessionRow, devices: List<LanDevice>) {
        clicked = resolve(row, visibleSessions(devices))
    }

    fun close() { clicked = null }

    fun resolve(sessions: List<SessionRow>) = clicked?.let { resolve(it, sessions) }

    @Composable
    fun current(sessions: List<SessionRow>): SessionRow? {
        val original = clicked ?: return null
        val selected = resolve(sessions)
        if (selected == null) SideEffect { if (clicked === original) close() }
        return selected
    }
}

@Composable
internal fun BranchApp(prefs: Preferences, lan: LanController) {
    var tab by rememberSaveable { mutableStateOf(Tab.Sessions) }
    val sessions = visibleSessions(lan.devices)
    val filters = remember { BrowserFilter() }
    val selection = remember { SessionSelection() }
    val selected = if (tab == Tab.Sessions) selection.current(sessions) else null
    fun selectTab(next: Tab) {
        if (next != Tab.Sessions) selection.close()
        tab = next
    }
    if (selected != null) {
        val lifecycle = (LocalActivityResultRegistryOwner.current as LifecycleOwner).lifecycle
        DisposableEffect(lifecycle) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_PAUSE) selection.close()
            }
            lifecycle.addObserver(observer)
            onDispose { lifecycle.removeObserver(observer) }
        }
        if (selected.chat != null) {
            key(selected.stableKey, selected.chatEpoch, selected.chat) { ChatDialog(selected, lan.chat, selection::close) }
        } else SessionInfo(selected, sharedReplyFor(selected, lan.devices), selection::close)
    }
    val pages = rememberSaveableStateHolder()
    BackHandler(tab != Tab.Sessions) { selectTab(Tab.Sessions) }
    Surface(color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Column(Modifier.widthIn(max = 760.dp).fillMaxWidth().weight(1f)) {
                Text(
                    if (tab == Tab.Sessions) "Clawd" else stringResource(tab.label),
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp).semantics { heading() },
                    fontSize = 27.sp, lineHeight = 35.sp, fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.6).sp
                )
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    when (tab) {
                        Tab.Sessions -> SessionBrowser(
                            feed = SessionFeed(
                                sessions,
                                emptySessionHint(lan.devices),
                                canMark = { row -> tab == Tab.Sessions && row in visibleSessions(lan.devices) },
                            ) {
                                if (tab == Tab.Sessions) selection.open(it, lan.devices)
                            },
                            preferences = prefs,
                            filters = filters,
                            marks = lan.marks,
                            onDevices = { selectTab(Tab.Devices) }
                        )
                        Tab.Devices -> pages.SaveableStateProvider(tab.name) {
                            DevicesPage(lan) { Glyph(Tab.Devices, MaterialTheme.colorScheme.primary, Modifier.size(38.dp)) }
                        }
                        Tab.Me -> pages.SaveableStateProvider(tab.name) { PreferencesPage(prefs) }
                    }
                }
            }
            BranchBar(tab, ::selectTab)
        }
    }
}

@Composable
private fun BranchBar(tab: Tab, select: (Tab) -> Unit) {
    Row(
        Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
            .widthIn(max = 322.dp).fillMaxWidth().clip(RoundedCornerShape(36.dp))
            .background(Color(0xFF202033)).padding(6.dp).selectableGroup()
    ) {
        Tab.entries.forEach { item ->
            val selected = tab == item
            val ink = if (selected) Color.White else Color(0xFFC5C5D7)
            Column(
                Modifier.weight(1f).heightIn(min = 54.dp).clip(RoundedCornerShape(28.dp))
                    .background(if (selected) Color(0xFF41415E) else Color.Transparent)
                    .testTag("tab-${item.name}")
                    .selectable(selected = selected, role = Role.Tab) { select(item) }.padding(vertical = 5.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center
            ) {
                Glyph(item, ink)
                Text(stringResource(item.label), fontSize = 12.sp, lineHeight = 18.sp, color = ink,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
            }
        }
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
