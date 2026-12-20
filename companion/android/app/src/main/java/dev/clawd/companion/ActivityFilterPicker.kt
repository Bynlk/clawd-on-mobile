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

private fun activityLabel(value: ActivityFilter): Int = when (value) {
    ActivityFilter.All -> R.string.activity_filter_all
    ActivityFilter.Running -> R.string.activity_filter_running
    ActivityFilter.Done -> R.string.activity_filter_done
    ActivityFilter.Idle -> R.string.activity_filter_idle
    ActivityFilter.Attention -> R.string.activity_filter_attention
    ActivityFilter.Interrupted -> R.string.activity_filter_interrupted
    ActivityFilter.Unavailable -> R.string.activity_filter_unavailable
}

@Composable
internal fun ActivityFilterPicker(
    selected: ActivityFilter,
    candidates: List<SessionRow>,
    attentionOnly: Boolean,
    onSelect: (ActivityFilter) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    OutlinedButton(
        onClick = { open = true },
        modifier = Modifier.testTag("activity-filter").heightIn(min = 48.dp),
    ) {
        Text(stringResource(R.string.activity_filter_current, stringResource(activityLabel(selected))))
    }
    if (open) {
        SuppressForegroundNotices()
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(stringResource(R.string.activity_filter_title)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        stringResource(R.string.activity_filter_hint),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                    Column(Modifier.selectableGroup()) {
                        ActivityFilter.entries.forEach { value ->
                            Row(
                                Modifier.fillMaxWidth().testTag("activity-filter-${value.name}")
                                    .selectable(value == selected, role = Role.RadioButton) {
                                        open = false
                                        if (value != selected) onSelect(value)
                                    }.heightIn(min = 48.dp).padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                RadioButton(selected = value == selected, onClick = null)
                                Text(stringResource(activityLabel(value)), modifier = Modifier.weight(1f))
                                val count = candidates.count { value.matches(it.activity) && (!attentionOnly || it.needsAttention) }
                                Text(count.toString(), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { open = false }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
}
