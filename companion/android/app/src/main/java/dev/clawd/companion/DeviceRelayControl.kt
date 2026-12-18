package dev.clawd.companion

import android.content.ContentResolver
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

private suspend fun readRelayFile(resolver: ContentResolver, uri: Uri): RelayImport {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT)
    val bytes = checkNotNull(resolver.openInputStream(uri)).use { input ->
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(1024)
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = input.read(buffer)
            if (count < 0) break
            require(count > 0 && output.size() + count <= 4096)
            output.write(buffer, 0, count)
        }
        output.toByteArray()
    }
    return parseRelayImport(bytes.decodeToString(throwOnInvalidSequence = true))
}

private class RelayProposal(val target: Any, val imported: RelayImport)

@Composable
internal fun DeviceRelayControl(lan: LanController, device: LanDevice, label: String,
    route: RelayPath?, active: () -> Boolean) {
    val id = device.id
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val pageActive by rememberUpdatedState(active)
    val scope = rememberCoroutineScope()
    var pickerTarget by remember(lan, id) { mutableStateOf<Any?>(null) }
    var reading by remember(lan, id) { mutableStateOf<Any?>(null) }
    var proposal by remember(lan, id) { mutableStateOf<RelayProposal?>(null) }
    var rejected by remember(lan, id) { mutableStateOf(false) }
    var pickupFailed by remember(lan, id) { mutableStateOf(false) }
    DisposableEffect(lifecycle, id) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                reading = null
                proposal = null
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            pickerTarget = null
            reading = null
            proposal = null
        }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val target = pickerTarget
        pickerTarget = null
        if (uri != null && target != null && pageActive() && lan.relayTarget(id) === target) {
            val operation = Any()
            reading = operation
            scope.launch {
                val imported = withContext(Dispatchers.IO) {
                    runCatching { readRelayFile(context.contentResolver, uri) }.getOrNull()
                }
                if (reading !== operation) return@launch
                reading = null
                if (pageActive() && lan.relayTarget(id) === target) {
                    if (imported?.desktopPin == id) proposal = RelayProposal(target, imported)
                    else rejected = true
                }
            }
        }
    }
    val target = lan.relayTarget(id)
    if (route != null) {
        Text(stringResource(if (route.temporary) R.string.device_relay_active else R.string.device_relay_remembered))
        OutlinedButton(onClick = {
            if (pageActive() && target != null && lan.relayTarget(id) === target) lan.disableRelay(id, target)
        }, enabled = target != null, modifier = Modifier.testTag("device-relay-stop")) {
            Text(stringResource(R.string.device_relay_stop))
        }
    } else if (target != null && device.status != LanStatus.Revoked) {
        if (device.status == LanStatus.Online && !device.relayed) {
            OutlinedButton(onClick = {
                if (pageActive() && lifecycle.currentState == Lifecycle.State.RESUMED && lan.relayTarget(id) === target &&
                    reading == null && pickerTarget == null && proposal == null
                ) {
                    rejected = false
                    pickupFailed = false
                    val operation = Any()
                    reading = operation
                    scope.launch {
                        val imported = lan.takeRelayProfile(id, target)
                        if (reading !== operation) return@launch
                        reading = null
                        if (pageActive() && lan.relayTarget(id) === target && lifecycle.currentState == Lifecycle.State.RESUMED) {
                            if (imported != null) proposal = RelayProposal(target, imported)
                            else pickupFailed = true
                        }
                    }
                }
            }, enabled = reading == null && pickerTarget == null && proposal == null, modifier = Modifier.testTag("device-relay-pickup")) {
                Text(stringResource(R.string.device_relay_pickup))
            }
            if (pickupFailed) Text(stringResource(R.string.device_relay_pickup_failed), color = MaterialTheme.colorScheme.error)
        }
        OutlinedButton(onClick = {
            if (pageActive() && lifecycle.currentState == Lifecycle.State.RESUMED && lan.relayTarget(id) === target &&
                reading == null && pickerTarget == null && proposal == null
            ) {
                rejected = false
                pickupFailed = false
                pickerTarget = target
                runCatching { launcher.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }
                    .onFailure { pickerTarget = null; rejected = true }
            }
        }, enabled = reading == null && pickerTarget == null && proposal == null, modifier = Modifier.testTag("device-relay-import")) {
            Text(stringResource(R.string.device_relay_import))
        }
    }
    if (rejected) Text(stringResource(R.string.device_relay_invalid), color = MaterialTheme.colorScheme.error)
    proposal?.let { candidate ->
        if (!pageActive() || target !== candidate.target || route != null) {
            SideEffect { if (proposal === candidate) proposal = null }
        } else {
            RelayConfirmation(label, device.code, candidate.imported.endpoint, onClose = {
                if (proposal === candidate) proposal = null
            }, onEnable = { remember ->
                if (proposal === candidate && pageActive() && lifecycle.currentState == Lifecycle.State.RESUMED) {
                    rejected = !lan.enableRelay(id, candidate.target, candidate.imported, remember)
                    proposal = null
                }
            })
        }
    }
}

@Composable
internal fun RelayConfirmation(
    label: String, code: String, endpoint: RelayEndpoint, onClose: () -> Unit, onEnable: (Boolean) -> Unit,
) {
    var rememberRoute by remember(endpoint) { mutableStateOf(false) }
    SuppressForegroundNotices()
    Dialog(onDismissRequest = onClose, properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)) {
        Surface(shape = MaterialTheme.shapes.large, modifier = Modifier.testTag("device-relay-review")) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.device_relay_confirm), style = MaterialTheme.typography.titleLarge)
                Text("$label · $code")
                Text(endpoint.authority)
                Text("SHA-256 · ${endpoint.pin}")
                Text(stringResource(R.string.device_relay_explanation))
                Row(Modifier.heightIn(min = 48.dp).testTag("device-relay-remember")
                    .toggleable(rememberRoute, role = Role.Checkbox, onValueChange = { rememberRoute = it }),
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = rememberRoute, onCheckedChange = null)
                    Text(stringResource(R.string.device_relay_remember), modifier = Modifier.weight(1f))
                }
                Button(onClick = { onEnable(rememberRoute) }, modifier = Modifier.testTag("device-relay-confirm")) {
                    Text(stringResource(R.string.device_relay_enable))
                }
                TextButton(onClick = onClose) { Text(stringResource(R.string.device_relay_cancel)) }
            }
        }
    }
}
