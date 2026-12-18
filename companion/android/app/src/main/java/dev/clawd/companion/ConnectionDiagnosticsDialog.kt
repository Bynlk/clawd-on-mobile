package dev.clawd.companion

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

@Composable
internal fun ConnectionDiagnosticsEntry(onClick: () -> Unit) {
    OutlinedButton(onClick = onClick,
        modifier = Modifier.heightIn(min = 48.dp).testTag("diagnostics-entry")) {
        Text(stringResource(R.string.diagnostics_title))
    }
}

@Composable
internal fun ConnectionDiagnosticsDialog(
    report: ConnectionDiagnostics,
    onDismiss: () -> Unit,
    onDevices: () -> Unit,
) {
    SuppressForegroundNotices()
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("diagnostics-dialog"),
        title = { Text(stringResource(R.string.diagnostics_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val pairing = when (report.priority) {
                    ConnectionState.Loading -> R.string.diagnostics_loading
                    ConnectionState.LoadFailed -> R.string.diagnostics_failed
                    ConnectionState.Empty -> R.string.diagnostics_empty
                    else -> R.string.diagnostics_loaded
                }
                Text(stringResource(pairing), modifier = Modifier.testTag("diagnostics-pairing"))
                for (state in ConnectionState.entries) {
                    val count = report.counts[state] ?: continue
                    if (count <= 0) continue
                    val label = when (state) {
                        ConnectionState.Identity -> R.string.diagnostics_identity
                        ConnectionState.Revoked -> R.string.diagnostics_revoked
                        ConnectionState.Denied -> R.string.diagnostics_unauthorized
                        ConnectionState.SyncFailed -> R.string.diagnostics_sync
                        ConnectionState.Offline -> R.string.diagnostics_offline
                        ConnectionState.Connecting -> R.string.diagnostics_connecting
                        ConnectionState.Ready -> R.string.diagnostics_ready
                        else -> continue
                    }
                    Text(stringResource(label, count), modifier = Modifier.testTag("diagnostics-count-${state.name}"))
                }
                val next = when (report.priority) {
                    ConnectionState.Loading -> R.string.diagnostics_next_loading
                    ConnectionState.LoadFailed -> R.string.diagnostics_next_failed
                    ConnectionState.Empty -> R.string.diagnostics_next_empty
                    ConnectionState.Identity -> R.string.diagnostics_next_identity
                    ConnectionState.Revoked -> R.string.diagnostics_next_revoked
                    ConnectionState.Denied -> R.string.diagnostics_next_unauthorized
                    ConnectionState.SyncFailed -> R.string.diagnostics_next_sync
                    ConnectionState.Offline -> R.string.diagnostics_next_offline
                    ConnectionState.Connecting -> R.string.diagnostics_next_connecting
                    ConnectionState.Ready -> R.string.diagnostics_next_ready
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(stringResource(R.string.diagnostics_next_title),
                        style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(next), modifier = Modifier.testTag("diagnostics-next"),
                        style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDevices, modifier = Modifier.heightIn(min = 48.dp)
                .testTag("diagnostics-devices")) { Text(stringResource(R.string.diagnostics_devices)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)
                .testTag("diagnostics-close")) { Text(stringResource(R.string.diagnostics_close)) }
        },
    )
}
