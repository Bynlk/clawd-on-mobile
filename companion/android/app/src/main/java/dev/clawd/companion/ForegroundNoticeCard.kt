package dev.clawd.companion

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
internal fun ForegroundNoticeCard(onOpen: () -> Unit, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("foreground-notice-card"),
        shape = RoundedCornerShape(16.dp),
        color = colors.secondaryContainer,
        contentColor = colors.onSecondaryContainer,
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.foreground_notice_message),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.titleSmall)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                FilledTonalButton(onClick = onOpen,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("foreground-notice-open")) {
                    Text(stringResource(R.string.foreground_notice_open))
                }
                TextButton(onClick = onDismiss,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("foreground-notice-dismiss"),
                    colors = ButtonDefaults.textButtonColors(contentColor = colors.onSecondaryContainer)) {
                    Text(stringResource(R.string.foreground_notice_dismiss))
                }
            }
        }
    }
}

@Composable
internal fun ForegroundNoticePreference(enabled: Boolean, onChange: (Boolean) -> Unit) {
    Surface(shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surface) {
        Row(
            Modifier.fillMaxWidth().testTag("foreground-notice-preference")
                .toggleable(value = enabled, role = Role.Switch, onValueChange = onChange)
                .heightIn(min = 48.dp).padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.foreground_notice_preference),
                    style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.foreground_notice_explanation),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = enabled, onCheckedChange = null)
        }
    }
}
