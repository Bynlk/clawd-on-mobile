package dev.clawd.companion

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

@Composable
internal fun PetSourcePicker(sources: PetSources, onChoose: (String?) -> Unit) {
    var activeDialog by remember { mutableStateOf<Any?>(null) }
    val latest by rememberUpdatedState(sources)
    val choose by rememberUpdatedState(onChoose)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) activeDialog = null
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            activeDialog = null
        }
    }
    val selected = sources.options.singleOrNull { it.token == sources.selected }
    val current = when {
        sources.selected == null -> stringResource(R.string.pet_source_all)
        selected != null -> selected.label
        else -> stringResource(R.string.pet_source_unavailable)
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedButton(onClick = {
            if (activeDialog == null && !latest.busy &&
                lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                activeDialog = Any()
            }
        }, enabled = !sources.busy,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("pet-source-entry")) {
            Column(Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.pet_source_title), style = MaterialTheme.typography.labelMedium)
                Text(current)
                if (selected != null) {
                    Text(stringResource(R.string.link_code, selected.code),
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        Text(stringResource(R.string.pet_source_hint), style = MaterialTheme.typography.bodySmall)
        if (sources.failed) {
            Text(stringResource(R.string.pet_source_failed), color = MaterialTheme.colorScheme.error)
        }
    }
    val dialog = activeDialog
    if (dialog != null) {
        fun dismiss() {
            if (activeDialog === dialog) activeDialog = null
        }
        fun select(token: String?) {
            if (activeDialog !== dialog || latest.busy ||
                !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
            if (token != null && latest.options.count { it.token == token } != 1) return
            dismiss()
            if (latest.failed || latest.selected != token) choose(token)
        }
        SuppressForegroundNotices()
        AlertDialog(
            onDismissRequest = ::dismiss,
            modifier = Modifier.testTag("pet-source-dialog"),
            title = { Text(stringResource(R.string.pet_source_dialog)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                    PetSourceOption(stringResource(R.string.pet_source_all), null,
                        sources.selected == null, "pet-source-all") { select(null) }
                    for (option in sources.options) {
                        PetSourceOption(option.label, option.code, sources.selected == option.token,
                            "pet-source-option") { select(option.token) }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = ::dismiss) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun PetSourceOption(
    label: String,
    code: String?,
    selected: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().testTag(tag)
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 48.dp).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(Modifier.weight(1f)) {
            Text(label)
            if (code != null) {
                Text(stringResource(R.string.link_code, code), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
