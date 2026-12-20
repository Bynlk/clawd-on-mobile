package dev.clawd.companion

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay

private fun LanSession.activeReply(now: Long) =
    reply?.takeIf { it.sessionId == id && it.expires > now && it.text.isNotBlank() }

internal fun sharedReplyFor(row: SessionRow, devices: List<LanDevice>, now: Long = System.currentTimeMillis()): LanReply? =
    devices.singleOrNull { it.id == row.deviceId && it.status == LanStatus.Online && it.allowed }
        ?.sessions?.singleOrNull { it.id == row.id }?.activeReply(now)

// Compute labels before filtering offline devices or grouping by project. Two paired
// desktops can share a name and a LAN address on different networks. Display numbers
// follow local pairing order and are never used for routing or persisted as identity.
internal fun deviceLabels(devices: List<LanDevice>): Map<String, String> {
    val names = devices.groupingBy { it.name }.eachCount()
    val labels = devices.map { if (names[it.name] == 1) it.name else "${it.name} · ${it.host}" }
    val counts = labels.groupingBy { it }.eachCount()
    val reserved = labels.toMutableSet()
    return devices.mapIndexed { index, device ->
        val base = labels[index]
        var label = base
        if (counts.getValue(base) > 1) {
            label = "#${index + 1} · $base"
            while (!reserved.add(label)) label = "#$label"
        }
        device.id to label
    }.toMap()
}

internal fun visibleSessions(devices: List<LanDevice>, now: Long = System.currentTimeMillis()): List<SessionRow> {
    val labels = deviceLabels(devices)
    return devices
        .filter { it.status == LanStatus.Online && it.allowed }
        .flatMap { device ->
            val label = labels.getValue(device.id)
            device.sessions.map {
                SessionRow(it.id, device.id, label, it.agent, it.project, it.title, it.updatedAtMillis, it.activity,
                    hasSharedReply = it.activeReply(now) != null, chat = it.chat, chatEpoch = it.chatEpoch)
            }
        }
}

@Composable
internal fun SessionInfo(row: SessionRow, reply: LanReply? = null, embedded: Boolean = false, close: () -> Unit) {
    val deadline = reply?.expires
    var expired by remember(deadline) { mutableStateOf(false) }
    LaunchedEffect(deadline) {
        if (deadline != null) {
            delay((deadline - System.currentTimeMillis()).coerceAtLeast(0))
            expired = true
        }
    }
    val content: @Composable () -> Unit = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(row.title, style = MaterialTheme.typography.titleLarge)
            Text(row.device + " · " + row.agent)
            Text(row.project)
            ActivityLabel(row)
            if (row.needsAttention) AttentionNote()
            Text(stringResource(R.string.link_time, localTimestamp(row.updatedAtMillis, seconds = true).text))
            SessionTimeline(row)
            if (reply != null && reply.sessionId == row.id && !expired && reply.expires > System.currentTimeMillis()) {
                SharedReply(row.agent, reply)
            } else {
                Text(stringResource(R.string.link_privacy), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    val confirm: @Composable () -> Unit = {
        TextButton(onClick = close) { Text(stringResource(android.R.string.ok)) }
    }
    if (embedded) {
        Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text(stringResource(R.string.link_read), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                confirm()
            }
            Box(Modifier.weight(1f).fillMaxWidth()) { content() }
        }
    } else {
        AlertDialog(onDismissRequest = close, title = { Text(stringResource(R.string.link_read)) },
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            text = content, confirmButton = confirm)
    }
}

@Composable
private fun SharedReply(agent: String, reply: LanReply) {
    val colors = MaterialTheme.colorScheme
    val sentAt = localTimestamp(reply.updatedAtMillis).text
    val expiresAt = localTimestamp(reply.expires, seconds = true).time
    HorizontalDivider()
    Text(stringResource(R.string.reply_shared), style = MaterialTheme.typography.titleMedium,
        color = colors.primary, fontWeight = FontWeight.SemiBold)
    Text("$agent · $sentAt", style = MaterialTheme.typography.labelMedium)
    Text(stringResource(R.string.reply_expires, expiresAt), style = MaterialTheme.typography.bodySmall)
    Surface(shape = RoundedCornerShape(4.dp, 18.dp, 18.dp, 18.dp), color = colors.secondaryContainer) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (reply.truncated) Text(stringResource(R.string.reply_truncated),
                style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
            Text(reply.text, style = MaterialTheme.typography.bodyMedium, lineHeight = 23.sp)
        }
    }
}

private fun errorMessage(code: String) = when (code) {
    "invalid" -> R.string.link_invalid
    "expired" -> R.string.link_expired
    "revoked" -> R.string.link_revoked
    "busy" -> R.string.link_busy
    "version" -> R.string.link_version
    "untrusted" -> R.string.link_untrusted
    "storage" -> R.string.link_storage
    "forgetOffline" -> R.string.link_local
    else -> R.string.link_offline
}

@Composable
private fun DeviceCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier = modifier, shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

private class DeviceRemovalRequest(val deviceId: String, val target: Any, val route: RelayPath?)

@Composable
internal fun DevicesPage(
    lan: LanController,
    pairingSaveState: SaveableStateRegistry? = LocalSaveableStateRegistry.current,
    active: () -> Boolean = { true },
    icon: @Composable () -> Unit,
) {
    val state = lan.pairingLoad
    if (state != PairingLoad.Ready) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp)) {
            PairingLoadCard(state, lan::retryPairingLoad)
        }
        return
    }
    var forgetting by remember(lan) { mutableStateOf<DeviceRemovalRequest?>(null) }
    var questionTarget by remember(lan) { mutableStateOf<Triple<String, DecisionKind, LanController.QuestionAccess>?>(null) }
    val relayRoutes by lan.relayChanges.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lan, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                forgetting = null
                questionTarget = null
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            forgetting = null
            questionTarget = null
        }
    }
    val labels = deviceLabels(lan.devices)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        lan.devices.forEach { device ->
            key(device.id) {
                val route = relayRoutes[device.id]
                val relayed = route != null
                DeviceCard(Modifier.testTag("device-card")) {
                    DeviceStatus(device, labels.getValue(device.id), relayed)
                    DeviceActions(
                        status = device.status,
                        enabled = !lan.busy,
                        refresh = { if (!lan.busy) lan.refresh() },
                        remove = {
                            val target = lan.relayTarget(device.id)
                            if (active() && lifecycle.currentState == Lifecycle.State.RESUMED && target != null)
                                forgetting = DeviceRemovalRequest(device.id, target, lan.relayPath(device.id))
                        },
                    )
                    DeviceRelayControl(lan, device, labels.getValue(device.id), route, active = {
                        active() && forgetting == null && lan.pending == null &&
                            lan.error == null && questionTarget == null
                    })
                    val access = lan.questionAccess(device.id)
                    if (access != null) {
                        fun openRequest(kind: DecisionKind) {
                            if (active() && lifecycle.currentState == Lifecycle.State.RESUMED &&
                                forgetting == null && lan.pending == null && lan.error == null &&
                                questionTarget == null && lan.questionAccess(device.id) == access
                            ) questionTarget = Triple(device.id, kind, access)
                        }
                        OutlinedButton(onClick = { openRequest(DecisionKind.Question) }) {
                            Text(stringResource(R.string.mobile_questions_open))
                        }
                        if (!relayed) OutlinedButton(onClick = { openRequest(DecisionKind.ReadApproval) }) {
                            Text(stringResource(R.string.mobile_approvals_open))
                        }
                        OutlinedButton(onClick = { openRequest(DecisionKind.CommandApproval) }) {
                            Text(stringResource(R.string.mobile_command_approval_open))
                        }
                    }
                }
            }
        }
        DeviceCard {
            icon()
            Text(stringResource(if (lan.devices.isEmpty()) R.string.devices_title else R.string.link_add),
                style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.devices_body), color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (lan.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            // Restore external results across Activity recreation without parking them on a hidden tab.
            CompositionLocalProvider(LocalSaveableStateRegistry provides pairingSaveState) {
                PairingInput(!lan.busy && lan.pending == null, lan::scan, active = active) { ready, scan, pickImage ->
                    val error = lan.error
                    if (error != null && canRetryPairingCode(error)) {
                        PairingRetry(lan, error, ready, active, scan, pickImage)
                    }
                }
            }
        }
    }
    questionTarget?.let { request ->
        val (id, kind, access) = request
        if (!active() || lan.questionAccess(id) != access || forgetting != null || lan.pending != null || lan.error != null) {
            SideEffect { questionTarget = null }
        } else {
            PhoneQuestionDialog(lan, id, kind, active = {
                active() && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                    questionTarget === request && lan.questionAccess(id) == access
            }, onClose = { if (questionTarget === request) questionTarget = null })
        }
    }
    forgetting?.let { request ->
        val device = lan.devices.singleOrNull { it.id == request.deviceId }
        fun current() = active() && lifecycle.currentState == Lifecycle.State.RESUMED &&
            lan.relayTarget(request.deviceId) === request.target && lan.relayPath(request.deviceId) === request.route
        if (device == null || !current()) {
            SideEffect { if (forgetting === request) forgetting = null }
        } else {
            val label = labels.getValue(device.id)
            val target = if (label == device.name) "$label · ${device.host}" else label
            ForgetDeviceDialog(
                target = target,
                localOnly = request.route != null,
                enabled = !lan.busy,
                cancel = { if (forgetting === request) forgetting = null },
                confirm = {
                    if (forgetting === request && current() && lan.devices.count { it.id == request.deviceId } == 1) {
                        forgetting = null
                        lan.forget(request.deviceId, request.target)
                    }
                },
            )
        }
    }
    lan.pending?.let { invite ->
        val existing = lan.devices.any { it.id == invite.pin }
        SuppressForegroundNotices()
        Dialog(onDismissRequest = { if (!lan.busy) lan.cancel() }) {
            DeviceCard {
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.link_verify), style = MaterialTheme.typography.titleLarge)
                    Text(invite.name, style = MaterialTheme.typography.titleMedium)
                    Text(invite.host)
                    Text(stringResource(R.string.link_pin))
                    Text(invite.pin, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    Text(stringResource(if (existing) R.string.link_restore else R.string.link_scope))
                }
                Button(enabled = !lan.busy, onClick = { lan.confirm() }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(if (existing) R.string.link_reconnect else R.string.link_confirm))
                }
                TextButton(enabled = !lan.busy, onClick = { lan.cancel() }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(android.R.string.cancel))
                }
            }
        }
    }
    lan.error?.takeUnless(::canRetryPairingCode)?.let { code ->
        SuppressForegroundNotices()
        AlertDialog(onDismissRequest = { lan.clearError() }, text = { Text(stringResource(errorMessage(code))) },
            confirmButton = { TextButton(onClick = { lan.clearError() }) { Text(stringResource(android.R.string.ok)) } })
    }
}

private class PairingRetryPresentation {
    var active = false
}

@Composable
private fun PairingRetry(
    lan: LanController,
    error: String,
    ready: Boolean,
    active: () -> Boolean,
    scan: () -> Boolean,
    pickImage: () -> Boolean,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val presentation = remember(lan, error, lifecycle) { PairingRetryPresentation() }
    fun dismiss() {
        if (!presentation.active) return
        presentation.active = false
        if (active() && lan.error == error) lan.clearError()
    }
    DisposableEffect(presentation) {
        presentation.active = true
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) dismiss()
        }
        lifecycle.addObserver(observer)
        onDispose {
            presentation.active = false
            lifecycle.removeObserver(observer)
        }
    }

    fun retry(action: () -> Boolean) {
        if (presentation.active && active() && lifecycle.currentState == Lifecycle.State.RESUMED &&
            ready && lan.pairingLoad == PairingLoad.Ready && !lan.busy && lan.pending == null &&
            lan.error == error && action()
        ) {
            dismiss()
        }
    }
    PairingRetryDialog(error, onDismiss = ::dismiss, onScan = { retry(scan) }, onImage = { retry(pickImage) })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DeviceActions(
    status: LanStatus, enabled: Boolean, refresh: () -> Unit, remove: () -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (status == LanStatus.Offline || status == LanStatus.Online) {
            val retry = status == LanStatus.Offline
            TextButton(
                onClick = refresh, enabled = enabled,
                modifier = Modifier.testTag(if (retry) "device-retry" else "device-refresh").heightIn(min = 48.dp),
            ) {
                Text(stringResource(if (retry) R.string.link_retry else R.string.link_refresh))
            }
        }
        TextButton(
            onClick = remove, enabled = enabled,
            modifier = Modifier.testTag("device-remove").heightIn(min = 48.dp),
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
        ) {
            Text(stringResource(R.string.link_remove))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ForgetDeviceDialog(target: String, localOnly: Boolean, enabled: Boolean, cancel: () -> Unit, confirm: () -> Unit) {
    SuppressForegroundNotices()
    Dialog(onDismissRequest = cancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        DeviceCard(Modifier.widthIn(max = 480.dp).fillMaxWidth().padding(horizontal = 12.dp)
            .testTag("device-remove-dialog")) {
            Column(
                Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState())
                    .testTag("device-remove-details"),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(stringResource(R.string.link_remove), style = MaterialTheme.typography.titleLarge)
                Text(target, Modifier.testTag("device-remove-target"), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(if (localOnly) R.string.device_relay_forget else R.string.link_forget))
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                TextButton(onClick = cancel, modifier = Modifier.testTag("device-remove-cancel").heightIn(min = 48.dp)) {
                    Text(stringResource(android.R.string.cancel))
                }
                TextButton(
                    onClick = confirm, enabled = enabled,
                    modifier = Modifier.testTag("device-remove-confirm").heightIn(min = 48.dp),
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) {
                    Text(stringResource(R.string.link_remove))
                }
            }
        }
    }
}

@Composable
internal fun DeviceStatus(device: LanDevice, label: String = device.name, relayed: Boolean = false) {
    Text(label, style = MaterialTheme.typography.titleMedium)
    if (label == device.name) Text(device.host, style = MaterialTheme.typography.bodySmall)
    if (device.code.isNotBlank()) {
        Text(stringResource(R.string.link_code, device.code), fontFamily = FontFamily.Monospace)
    }
    Text(when (device.status) {
        LanStatus.Online -> if (device.allowed) stringResource(R.string.link_online, device.sessions.size)
            else stringResource(R.string.link_await)
        LanStatus.Connecting -> stringResource(R.string.link_connecting)
        LanStatus.Offline -> stringResource(if (relayed) R.string.device_relay_offline else R.string.link_offline)
        LanStatus.Revoked -> stringResource(R.string.link_revoked)
        LanStatus.Untrusted -> stringResource(R.string.link_untrusted)
    }, color = MaterialTheme.colorScheme.primary)
    SummaryReadLabel(device.summaryReadAtMillis)
}
