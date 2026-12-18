package dev.clawd.companion

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
internal fun groupOrderLabel(order: GroupOrder): String = stringResource(
    when (order) {
        GroupOrder.DeviceAgentProject -> R.string.group_order_device_agent_project
        GroupOrder.DeviceProjectAgent -> R.string.group_order_device_project_agent
        GroupOrder.AgentDeviceProject -> R.string.group_order_agent_device_project
        GroupOrder.AgentProjectDevice -> R.string.group_order_agent_project_device
        GroupOrder.ProjectDeviceAgent -> R.string.group_order_project_device_agent
        GroupOrder.ProjectAgentDevice -> R.string.group_order_project_agent_device
    }
)

@Composable
internal fun GroupOrderPicker(preferences: Preferences) {
    var open by remember { mutableStateOf(false) }
    val current = preferences.groupOrder
    val title = stringResource(R.string.group_order_title)
    val colors = MaterialTheme.colorScheme

    Surface(shape = RoundedCornerShape(16.dp), color = colors.surface) {
        Row(
            Modifier.fillMaxWidth().testTag("group-order-picker")
                .clickable(role = Role.Button) { open = true }
                .heightIn(min = 56.dp).padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                Text(groupOrderLabel(current), style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                Text(stringResource(R.string.group_order_scope),
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            Icon(Icons.Default.KeyboardArrowDown, contentDescription = null, tint = colors.primary)
        }
    }
    if (!open) return

    SuppressForegroundNotices()
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.group_order_hint), color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 8.dp))
                Column(Modifier.selectableGroup()) {
                    GroupOrder.entries.forEach { option ->
                        val selected = option == current
                        Row(
                            Modifier.fillMaxWidth().testTag("group-order-${option.name}")
                                .selectable(selected, role = Role.RadioButton) {
                                    open = false
                                    if (!selected) preferences.chooseGroupOrder(option)
                                }
                                .heightIn(min = 52.dp).padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            RadioButton(selected = selected, onClick = null)
                            Text(groupOrderLabel(option), modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (selected) colors.primary else colors.onSurface,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { open = false }) { Text(stringResource(android.R.string.cancel)) }
        }
    )
}
