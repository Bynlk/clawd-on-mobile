package dev.clawd.companion

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date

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
            if (row.needsAttention) Text(stringResource(R.string.browser_event_note),
                style = MaterialTheme.typography.bodySmall)
            Text(stringResource(R.string.link_time, DateFormat.getDateTimeInstance().format(Date(row.updatedAtMillis))))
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
    val sentAt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(reply.updatedAtMillis))
    val expiresAt = DateFormat.getTimeInstance(DateFormat.MEDIUM).format(Date(reply.expires))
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
private fun DeviceCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable
internal fun DevicesPage(lan: LanController, icon: @Composable () -> Unit) {
    val state = lan.pairingLoad
    if (state != PairingLoad.Ready) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp)) {
            PairingLoadCard(state, lan::retryPairingLoad)
        }
        return
    }
    var forgetting by remember { mutableStateOf<String?>(null) }
    val labels = deviceLabels(lan.devices)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        lan.devices.forEach { device ->
            key(device.id) {
                DeviceCard {
                    DeviceStatus(device, labels.getValue(device.id))
                    Row {
                        if (device.status == LanStatus.Offline || device.status == LanStatus.Online) {
                            TextButton(enabled = !lan.busy, onClick = { lan.refresh() }) {
                                Text(stringResource(if (device.status == LanStatus.Offline) R.string.link_retry else R.string.link_refresh))
                            }
                        }
                        TextButton(enabled = !lan.busy, onClick = { forgetting = device.id }) {
                            Text(stringResource(R.string.link_remove), color = MaterialTheme.colorScheme.error)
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
            PairingInput(!lan.busy && lan.pending == null, lan::scan)
        }
    }
    lan.devices.firstOrNull { it.id == forgetting }?.let { device ->
        AlertDialog(onDismissRequest = { forgetting = null },
            title = { Text(stringResource(R.string.link_remove)) },
            text = {
                val label = labels.getValue(device.id)
                val target = if (label == device.name) "$label · ${device.host}" else label
                Text(target + "\n\n" + stringResource(R.string.link_forget))
            },
            confirmButton = {
                TextButton(onClick = { forgetting = null; lan.forget(device.id) }) {
                    Text(stringResource(R.string.link_remove), color = MaterialTheme.colorScheme.error)
                }
            }, dismissButton = {
                TextButton(onClick = { forgetting = null }) { Text(stringResource(android.R.string.cancel)) }
            })
    }
    lan.pending?.let { invite ->
        val existing = lan.devices.any { it.id == invite.pin }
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
    lan.error?.let { code ->
        AlertDialog(onDismissRequest = { lan.clearError() }, text = { Text(stringResource(errorMessage(code))) },
            confirmButton = { TextButton(onClick = { lan.clearError() }) { Text(stringResource(android.R.string.ok)) } })
    }
}

@Composable
internal fun DeviceStatus(device: LanDevice, label: String = device.name) {
    Text(label, style = MaterialTheme.typography.titleMedium)
    if (label == device.name) Text(device.host, style = MaterialTheme.typography.bodySmall)
    if (device.code.isNotBlank()) {
        Text(stringResource(R.string.link_code, device.code), fontFamily = FontFamily.Monospace)
    }
    Text(when (device.status) {
        LanStatus.Online -> if (device.allowed) stringResource(R.string.link_online, device.sessions.size)
            else stringResource(R.string.link_await)
        LanStatus.Connecting -> stringResource(R.string.link_connecting)
        LanStatus.Offline -> stringResource(R.string.link_offline)
        LanStatus.Revoked -> stringResource(R.string.link_revoked)
        LanStatus.Untrusted -> stringResource(R.string.link_untrusted)
    }, color = MaterialTheme.colorScheme.primary)
}
